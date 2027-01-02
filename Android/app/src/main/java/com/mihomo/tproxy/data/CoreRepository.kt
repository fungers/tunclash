package com.mihomo.tproxy.data

import android.app.Application
import android.content.Intent
import android.net.VpnService
import com.mihomo.tproxy.BuildConfig
import com.mihomo.tproxy.HandoffNotifier
import com.mihomo.tproxy.HandoffOverlay
import com.mihomo.tproxy.core.AppInventory
import com.mihomo.tproxy.core.BackgroundKeepAlive
import com.mihomo.tproxy.core.ConfigComposer
import com.mihomo.tproxy.core.CoreManager
import com.mihomo.tproxy.core.CoreUpdater
import com.mihomo.tproxy.core.MihomoApi
import com.mihomo.tproxy.core.NetworkMonitor
import com.mihomo.tproxy.core.NetworkRecovery
import com.mihomo.tproxy.core.OutboundIpProber
import com.mihomo.tproxy.core.ProxyRuntime
import com.mihomo.tproxy.core.RootProxyRuntime
import com.mihomo.tproxy.core.RuntimeBackend
import com.mihomo.tproxy.core.RuntimeBackendResolver
import com.mihomo.tproxy.core.WifiPolicy
import com.mihomo.tproxy.core.RootShell
import com.mihomo.tproxy.vpn.FhVpnService
import com.mihomo.tproxy.vpn.VpnNetworkObserver
import com.mihomo.tproxy.vpn.VpnPermissionCoordinator
import com.mihomo.tproxy.vpn.VpnProxyRuntime
import com.mihomo.tproxy.vpn.VpnStartGuard
import com.mihomo.tproxy.model.ConnectionsUiState
import com.mihomo.tproxy.model.CoreUiState
import com.mihomo.tproxy.model.DiagnosticsUiState
import com.mihomo.tproxy.model.GroupInfo
import com.mihomo.tproxy.model.NodeInfo
import com.mihomo.tproxy.model.OutboundIpState
import com.mihomo.tproxy.model.PlatformResult
import com.mihomo.tproxy.model.PlatformTarget
import com.mihomo.tproxy.model.ProxiesUiState
import com.mihomo.tproxy.model.ProxySettings
import com.mihomo.tproxy.model.SpeedTestState
import com.mihomo.tproxy.model.TrafficSample
import com.mihomo.tproxy.model.TrafficUiState
import com.mihomo.tproxy.model.UpdateUiState
import com.mihomo.tproxy.model.formatNetworkSwitchBanner
import com.mihomo.tproxy.model.parseConnectionsSnapshot
import com.mihomo.tproxy.model.resolvePauseState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Single source of truth for Mihomo runtime control, local controller HTTP calls,
 * live traffic/log streams, platform checks, updates, and network handoff recovery.
 */
class CoreRepository(
    private val app: Application,
    private val settingsRepo: SettingsRepository,
    private val profileRepo: ProfileRepository,
    val core: CoreManager = CoreManager(app),
    val api: MihomoApi = MihomoApi(settingsRepo.secret)
) {
    val appContext: android.content.Context get() = app

    private val rootRuntime: RootProxyRuntime = RootProxyRuntime(core)
    private val vpnRuntime: VpnProxyRuntime = VpnProxyRuntime(app)

    @Volatile
    private var activeRuntime: ProxyRuntime = rootRuntime

    val isVpnBackend: Boolean get() = activeRuntime.backend == RuntimeBackend.VPN
    val isProxyRunning: Boolean get() = activeRuntime.status()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val bundledCoreVersion: String get() = activeRuntime.bundledVersion()

    private val _coreState = MutableStateFlow(
        CoreUiState(
            mode = settingsRepo.settings.value.mode,
            paused = settingsRepo.paused.value
        )
    )
    val coreState: StateFlow<CoreUiState> = _coreState.asStateFlow()

    private val _proxiesState = MutableStateFlow(ProxiesUiState())
    val proxiesState: StateFlow<ProxiesUiState> = _proxiesState.asStateFlow()

    private val _trafficState = MutableStateFlow(
        settingsRepo.trafficTotals.value.let { (up, down) ->
            TrafficUiState(upTotal = up, downTotal = down)
        }
    )
    val trafficState: StateFlow<TrafficUiState> = _trafficState.asStateFlow()

    private val _logsState = MutableStateFlow<List<String>>(emptyList())
    val logsState: StateFlow<List<String>> = _logsState.asStateFlow()

    private val _platformsState = MutableStateFlow<List<PlatformResult>>(emptyList())
    val platformsState: StateFlow<List<PlatformResult>> = _platformsState.asStateFlow()

    private val _connectionsState = MutableStateFlow(ConnectionsUiState())
    val connectionsState: StateFlow<ConnectionsUiState> = _connectionsState.asStateFlow()

    private val _outboundIpState = MutableStateFlow(OutboundIpState())
    val outboundIpState: StateFlow<OutboundIpState> = _outboundIpState.asStateFlow()

    private val _testingNodes = MutableStateFlow<Set<String>>(emptySet())
    val testingNodes: StateFlow<Set<String>> = _testingNodes.asStateFlow()

    private val _speedTestState = MutableStateFlow(SpeedTestState())
    val speedTestState: StateFlow<SpeedTestState> = _speedTestState.asStateFlow()

    private val _diagnosticsState = MutableStateFlow(DiagnosticsUiState())
    val diagnosticsState: StateFlow<DiagnosticsUiState> = _diagnosticsState.asStateFlow()

    private val _updateState = MutableStateFlow(UpdateUiState())
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /** Emits system VpnService.prepare() consent intents when foreground UI should prompt the user. */
    private val _vpnConsentRequests = MutableSharedFlow<Intent>(extraBufferCapacity = 4)
    val vpnConsentRequests: SharedFlow<Intent> = _vpnConsentRequests.asSharedFlow()

    /** Emits when a non-root user tries to enable VPN before importing any runnable subscription. */
    private val _addProfileRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val addProfileRequests: SharedFlow<Unit> = _addProfileRequests.asSharedFlow()

    @Volatile
    private var pendingVpnStartAction: (() -> Unit)? = null

    companion object {
        /** Parallel latency probes; keeps the controller and the network from being flooded. */
        private const val SPEED_TEST_CONCURRENCY = 10
        /** Per-node probe deadline, well under the old all-in-one 8s group round. */
        private const val SPEED_TEST_TIMEOUT_MS = 4000
        /** Foreground status poll interval (was 3s). */
        private const val POLL_STATUS_MS = 5000L
        /** Every N status polls also refresh proxies + connections (was every 2). */
        private const val POLL_HEAVY_EVERY = 3
        /** Reuse a successful update check for an hour. */
        private const val APP_UPDATE_TTL_MS = 60L * 60L * 1000L
        /** Auto-stop the zero-TUN probe core after idle so closed proxy uses zero background RAM/CPU. */
        private const val PROBE_IDLE_MS = 30_000L
        /** Reuse a resolved outbound IP for the same route/node for 5 minutes unless force-refreshed. */
        private const val IP_CACHE_TTL_MS = 5 * 60_000L
    }

    private data class CachedOutboundIp(
        val state: OutboundIpState,
        val updatedAtMs: Long
    )

    private val probeApi: MihomoApi = MihomoApi(settingsRepo.secret, CoreManager.PROBE_PORT)

    private val engineMutex = Mutex()
    private val handoffMutex = Mutex()
    private val logBufferLock = Any()
    private val logRingBuffer = ArrayDeque<String>(400)
    private var logsCleared = false
    @Volatile
    private var logDirty = false

    @Volatile
    private var isForeground = false

    /** True while we stop the core on purpose, so a planned stop is not reported as a crash. */
    @Volatile
    private var expectingStop = false

    /**
     * A manual mode choice wins over the Wi-Fi policy until the network changes or the
     * policy itself is edited. Without this, picking "global" on a blacklisted Wi-Fi
     * would be silently reverted on the next policy application.
     */
    @Volatile
    private var manualModeOverride = false

    @Volatile
    private var lastTrafficPersistMs = 0L

    @Volatile
    private var lastIpNodeKey = ""

    @Volatile
    private var lastIpProbeMs = 0L

    private val ipCheckSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val outboundIpCache = ConcurrentHashMap<String, CachedOutboundIp>()
    private val pendingSelections = ConcurrentHashMap<String, Long>()
    private val connectionCleanupSlots = Semaphore(4)
    private val updateMutex = Mutex()
    private val selectionSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val profileSwitchLock = Any()

    /** timestamp -> latest version string ("" means up to date) of the last successful check. */
    @Volatile
    private var lastAppUpdateCheck: Pair<Long, String>? = null

    @Volatile
    private var lastHandledInterface = ""

    @Volatile
    private var probeConfigDigest = ""

    private var trafficJob: Job? = null
    private var logJob: Job? = null
    private var pollJob: Job? = null
    private var ipCheckJob: Job? = null
    private val speedTests = SpeedTestSession(scope)
    private var probeIdleJob: Job? = null
    private var networkBannerJob: Job? = null

    private val networkMonitor = NetworkMonitor(app, scope) { snap ->
        handleNetworkSwitch(snap)
    }

    private val platformTargets = listOf(
        PlatformTarget("Google", "google", "https://www.google.com/generate_204"),
        PlatformTarget("YouTube", "youtube", "https://www.youtube.com/generate_204"),
        PlatformTarget("ChatGPT", "chatgpt", "https://chatgpt.com/cdn-cgi/trace"),
        PlatformTarget("GitHub", "github", "https://github.com/favicon.ico"),
        PlatformTarget("Netflix", "netflix", "https://www.netflix.com/"),
        PlatformTarget("Telegram", "telegram", "https://telegram.org/"),
        PlatformTarget("X / Twitter", "x", "https://x.com/"),
        PlatformTarget("Spotify", "spotify", "https://open.spotify.com/"),
        PlatformTarget("Instagram", "instagram", "https://www.instagram.com/"),
        PlatformTarget("百度（直连）", "baidu", "https://www.baidu.com", direct = true)
    )

    init {
        FhVpnService.onExternalStopListener = {
            scope.launch { handleExternalVpnStop() }
        }
        FhVpnService.onTogglePauseListener = {
            scope.launch {
                if (isVpnBackend && activeRuntime.status()) {
                    if (settingsRepo.paused.value) resumeProxy() else pauseProxy()
                }
            }
        }
        VpnNetworkObserver.onPhysicalNetworkSwitched = { snapshot ->
            scope.launch {
                if (isVpnBackend) handleNetworkSwitch(snapshot)
            }
        }
        networkMonitor.start()
        scope.launch { bootstrap() }
    }

    fun emitMessage(msg: String) {
        _messages.tryEmit(msg)
    }

    fun setForeground(active: Boolean) {
        if (isForeground == active) return
        isForeground = active
        if (active) {
            if (_coreState.value.ready) {
                scope.launch {
                    if (_coreState.value.canRun) {
                        refreshStatus(light = _coreState.value.coreRunning)
                        startPolling()
                        startStreams()
                    }
                    val cur = _outboundIpState.value
                    if (!cur.loading && (cur.ip.isBlank() || System.currentTimeMillis() - lastIpProbeMs > 60_000L)) {
                        checkOutboundIp()
                    }
                }
            }
        } else {
            stopBackgroundLoops()
            persistTrafficNow()
            if (!_coreState.value.coreRunning && !speedTests.active && _testingNodes.value.isEmpty()) {
                scope.launch { stopProbeSafely() }
            }
        }
    }

    private fun stopBackgroundLoops() {
        pollJob?.cancel(); pollJob = null
        trafficJob?.cancel(); trafficJob = null
        logJob?.cancel(); logJob = null
    }

    private fun persistTrafficNow() {
        val t = _trafficState.value
        settingsRepo.saveTrafficTotals(t.upTotal, t.downTotal)
        lastTrafficPersistMs = System.currentTimeMillis()
    }

    fun resetTrafficTotals() {
        settingsRepo.resetTrafficTotals()
        _trafficState.update { it.copy(upTotal = 0L, downTotal = 0L, history = emptyList()) }
        emitMessage("累计流量已清零")
    }

    private fun selectRuntime(hasRoot: Boolean, preference: String = settingsRepo.settings.value.proxyBackend): ProxyRuntime {
        val backend = RuntimeBackendResolver.resolve(hasRoot, preference)
        val chosen = if (backend == RuntimeBackend.ROOT) rootRuntime else vpnRuntime
        activeRuntime = chosen
        return chosen
    }

    private suspend fun handleExternalVpnStop() = engineMutex.withLock {
        if (!isVpnBackend) return@withLock
        if (!_coreState.value.coreRunning) return@withLock
        speedTests.cancel { _speedTestState.value = SpeedTestState() }
        probeIdleJob?.cancel()
        probeIdleJob = null
        probeConfigDigest = ""
        settingsRepo.setPaused(false)
        activeRuntime.clearPauseFlag()
        persistTrafficNow()
        trafficJob?.cancel(); trafficJob = null
        _trafficState.update { it.copy(upSpeed = 0L, downSpeed = 0L) }
        if (_proxiesState.value.groups.isEmpty()) {
            loadOfflineProxies(preserveDelays = true)
        }
        _connectionsState.value = ConnectionsUiState()
        lastIpNodeKey = ""
        lastIpProbeMs = 0L
        _coreState.update {
            it.copy(
                coreRunning = false,
                paused = false,
                startedAt = 0L,
                lastNetworkEvent = "",
                mode = settingsRepo.settings.value.mode
            )
        }
        emitMessage("系统 VPN 已断开")
        checkOutboundIp(delayMs = 100L, reset = true)
    }

    /** Called by MainActivity or VpnPermissionActivity after the system VPN consent dialog closes. */
    fun onVpnConsentResult(granted: Boolean) {
        val resume = pendingVpnStartAction
        pendingVpnStartAction = null
        if (!granted) {
            emitMessage("未授予系统 VPN 权限，无法开启代理")
            resume?.invoke()
            return
        }
        startProxy(onComplete = resume ?: {})
    }

    /**
     * Checks whether VPN mode has a runnable subscription before requesting VPN consent or
     * starting an empty tunnel. Never affects Root mode.
     */
    fun ensureVpnProfileReadyOrNotify(openPrompt: Boolean = true): Boolean {
        if (!isVpnBackend) return true
        return when (val check = VpnStartGuard.checkProfiles(settingsRepo.profiles.value, settingsRepo.activeId.value)) {
            VpnStartGuard.CheckResult.Ready -> true
            is VpnStartGuard.CheckResult.AutoSelectProfile -> {
                val seq = synchronized(profileSwitchLock) { settingsRepo.previewProfile(check.profileId) }
                settingsRepo.finishProfileSwitch(seq, success = true)
                loadOfflineProxies(preserveDelays = false)
                true
            }
            is VpnStartGuard.CheckResult.Blocked -> {
                emitMessage(check.reason)
                if (openPrompt && settingsRepo.profiles.value.isEmpty()) {
                    _addProfileRequests.tryEmit(Unit)
                }
                false
            }
        }
    }

    private fun syncVpnNotification() {
        if (!isVpnBackend || !_coreState.value.coreRunning) return
        val st = _coreState.value
        val leaf = resolveActiveLeafNode(_proxiesState.value.groups)
        FhVpnService.updateRuntimeStatus(st.mode, st.paused, leaf)
    }

    private fun requestVpnConsentIfNeeded(onComplete: () -> Unit): Boolean {
        if (!isVpnBackend) return false
        val prepareIntent = runCatching { VpnService.prepare(app) }.getOrNull() ?: return false
        pendingVpnStartAction = onComplete
        if (isForeground && _vpnConsentRequests.tryEmit(prepareIntent)) {
            return true
        }
        VpnPermissionCoordinator.request(app) { granted ->
            onVpnConsentResult(granted)
        }
        return true
    }

    private suspend fun bootstrap() {
        profileRepo.refreshNodeCounts()
        // Populate node/group list immediately from the active subscription even before root/core checks.
        loadOfflineProxies(preserveDelays = false)
        val root = RootShell.hasRoot()
        val rt = selectRuntime(root)
        _coreState.update {
            it.copy(
                rootOk = root,
                activeBackend = rt.backend.id,
                ready = true
            )
        }
        if (rt.backend == RuntimeBackend.ROOT) {
            // A previous run may have died mid-flight (crash, update, force-stop), leaving
            // policy rules behind while nothing is listening: clean up before starting.
            if (!rt.status()) {
                rt.cleanupStaleRouting()
            } else if (api.version() == null) {
                // Core may have been started by the Magisk/KSU module with its own secret.
                val diskSecret = rt.readRunningSecret()
                if (diskSecret.isNotBlank() && diskSecret != api.secret) {
                    api.secret = diskSecret
                    probeApi.secret = diskSecret
                    if (api.version() != null) {
                        settingsRepo.setSecret(diskSecret)
                    } else {
                        api.secret = settingsRepo.secret
                        probeApi.secret = settingsRepo.secret
                    }
                }
            }
        }
        if (!ensureInstalled()) {
            checkOutboundIp()
            return
        }
        val bootSettings = settingsRepo.settings.value
        rt.syncNotifyFlag(bootSettings.notifyNetworkSwitch || bootSettings.overlayNetworkSwitch)
        lastHandledInterface = NetworkRecovery.currentUplinkInterface(app)
        refreshStatus()
        checkOutboundIp()
        if (isForeground) {
            startStreams()
            startPolling()
        }
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            var tick = 0
            while (isActive && isForeground) {
                // Status only: cheap loopback probes. Full proxy/connection refresh runs on a
                // slower cadence below so an idle foreground screen doesn't wake the radio.
                delay(POLL_STATUS_MS)
                if (!isForeground) break
                refreshStatus(light = true)
                tick++
                if (tick % POLL_HEAVY_EVERY == 0 && _coreState.value.coreRunning) {
                    refreshConnections()
                    refreshProxies()
                }
            }
        }
    }

    @Synchronized
    private fun ensureInstalled(): Boolean {
        val rt = activeRuntime
        if (rt.backend == RuntimeBackend.ROOT) {
            val installed = rt.installedVersion()
            if (installed.isNotBlank() && rt.binaryExists()) {
                val res = rt.ensureInstalled {}
                if (res.isFailure) {
                    emitMessage(res.exceptionOrNull()?.message ?: "守护脚本更新失败，请重新打开应用重试")
                    return false
                }
                return true
            }
        }
        _coreState.update {
            it.copy(installing = if (rt.backend == RuntimeBackend.VPN) "准备 VPN 内核…" else "安装内核…")
        }
        val r = rt.ensureInstalled { step -> _coreState.update { it.copy(installing = step) } }
        _coreState.update { it.copy(installing = null) }
        if (r.isFailure) {
            emitMessage(r.exceptionOrNull()?.message ?: "内核安装失败")
            return false
        }
        return true
    }

    fun retryRoot() {
        scope.launch {
            engineMutex.withLock {
                RootShell.invalidate()
                _coreState.update { it.copy(installing = "检查 Root 权限…") }
                val ok = RootShell.hasRoot()
                _coreState.update { it.copy(installing = null) }
                if (!ok) {
                    val rt = selectRuntime(false)
                    _coreState.update { it.copy(rootOk = false, activeBackend = rt.backend.id) }
                    emitMessage("未检测到 Root 权限，已保持系统 VPN 模式")
                    return@withLock
                }
                val wasVpnRunning = isVpnBackend && activeRuntime.status()
                if (wasVpnRunning) {
                    stopCoreInternal("已停止系统 VPN，准备切换 Root 模式")
                }
                val rt = selectRuntime(true)
                _coreState.update { it.copy(rootOk = true, activeBackend = rt.backend.id) }
                if (ensureInstalled()) {
                    refreshStatus()
                    if (isForeground) {
                        startStreams()
                        startPolling()
                    }
                    emitMessage(
                        if (rt.backend == RuntimeBackend.ROOT) "已获得 Root 权限，已切换为 Root 透明代理"
                        else "已获得 Root 权限（当前设置为强制系统 VPN 模式）"
                    )
                }
            }
        }
    }

    fun setProxyBackend(preference: String) {
        scope.launch {
            engineMutex.withLock {
                val normalized = when (preference.lowercase()) {
                    RuntimeBackendResolver.PREF_VPN -> RuntimeBackendResolver.PREF_VPN
                    RuntimeBackendResolver.PREF_ROOT -> RuntimeBackendResolver.PREF_ROOT
                    else -> RuntimeBackendResolver.PREF_AUTO
                }
                val hasRoot = RootShell.hasRoot()
                val target = RuntimeBackendResolver.resolve(hasRoot, normalized)
                val changedBackend = target != activeRuntime.backend
                if (changedBackend && activeRuntime.status()) {
                    stopCoreInternal("已停止当前代理，正在切换运行模式")
                }
                if (changedBackend) {
                    cancelOfflineProbeLocked()
                }
                settingsRepo.updateSettings(settingsRepo.settings.value.copy(proxyBackend = normalized))
                val rt = selectRuntime(hasRoot, normalized)
                _coreState.update { it.copy(rootOk = hasRoot, activeBackend = rt.backend.id) }
                if (ensureInstalled()) {
                    refreshStatus()
                    if (isForeground) {
                        startStreams()
                        startPolling()
                    }
                }
                emitMessage(
                    when (rt.backend) {
                        RuntimeBackend.ROOT -> "已切换为 Root 透明代理（无 VPN 槽位）"
                        RuntimeBackend.VPN -> if (!hasRoot && normalized == RuntimeBackendResolver.PREF_ROOT) {
                            "未检测到 Root 权限，当前使用系统 VPN 模式"
                        } else {
                            "已切换为系统 VPN 模式（无需 Root）"
                        }
                    }
                )
            }
        }
    }

    fun dismissNetworkEvent() {
        networkBannerJob?.cancel()
        networkBannerJob = null
        _coreState.update { it.copy(lastNetworkEvent = "") }
    }

    /** 旧回调只能恢复原出口，切换到其他网络时由新回调接管。 */
    private suspend fun recoverUplink(uplink: String, startedAt: Long): Boolean {
        for (waitMs in listOf(400L, 800L, 1600L, 2400L, 3200L)) {
            delay(waitMs)
            if (_coreState.value.startedAt != startedAt || currentValidUplink() != uplink) return false
            if (api.configs()?.optString("interface-name") == uplink) return true
            if (api.setInterfaceName(uplink)) {
                api.closeAllConnections()
                api.flushDnsCache()
                return true
            }
        }
        stopProxyForSafety(uplink, startedAt)
        return false
    }

    /**
     * Last resort when the proxy cannot be recovered after a network change: stop it so
     * policy routing is removed and the phone falls back to normal direct networking.
     */
    private suspend fun stopProxyForSafety(uplink: String, startedAt: Long) = engineMutex.withLock {
        val state = _coreState.value
        if (!state.coreRunning || state.paused || state.startedAt != startedAt || startedAt <= 0L) return@withLock
        val config = api.configs() ?: return@withLock
        if (config.optString("interface-name") == uplink || currentValidUplink() != uplink) return@withLock
        expectingStop = true
        try {
            core.stop()
        } finally {
            expectingStop = false
        }
        core.clearPauseFlag()
        core.cleanupStaleRouting()
        probeIdleJob?.cancel()
        probeIdleJob = null
        probeConfigDigest = ""
        _trafficState.update { it.copy(upSpeed = 0L, downSpeed = 0L) }
        if (_proxiesState.value.groups.isEmpty()) loadOfflineProxies(preserveDelays = true)
        _connectionsState.value = ConnectionsUiState()
        _coreState.update {
            it.copy(coreRunning = false, paused = false, startedAt = 0L, lastNetworkEvent = "")
        }
        val msg = "网络切换后代理无法恢复 · 已停止代理并恢复直连"
        emitMessage(msg)
        if (!isForeground && !(HandoffNotifier.canPostPromoted(app) && HandoffNotifier.hasPermission(app)) && HandoffOverlay.canDraw(app)) {
            HandoffOverlay.show(app, msg, critical = true)
        }
        HandoffNotifier.show(app, msg, critical = true)
        checkOutboundIp(delayMs = 300L)
    }

    private fun enrichSnapshot(snapshot: com.mihomo.tproxy.core.NetworkSnapshot): com.mihomo.tproxy.core.NetworkSnapshot {
        if (snapshot.transportLabel != "Wi-Fi" || !snapshot.ssid.isNullOrBlank()) return snapshot
        if (!settingsRepo.settings.value.wifiPolicyEnabled) return snapshot
        val rootSsid = NetworkRecovery.readRootWifiSsid(snapshot.interfaceName)
        return if (rootSsid.isNullOrBlank()) snapshot else snapshot.copy(ssid = rootSsid)
    }

    private suspend fun handleNetworkSwitch(snapshot: com.mihomo.tproxy.core.NetworkSnapshot) = handoffMutex.withLock {
        if (isVpnBackend) {
            // While VpnService is active, registerDefaultNetworkCallback reports the VPN network
            // itself as generic "网络"; real physical Wi-Fi <-> 5G events come from VpnNetworkObserver.
            if (snapshot.transportLabel == "网络") return@withLock
            processVpnNetworkSwitch(snapshot)
            return@withLock
        }
        val iface = snapshot.interfaceName
        if (!iface.matches(Regex("[a-zA-Z0-9_.:-]+")) || currentValidUplink() != iface) return@withLock
        processNetworkSwitch(snapshot)
    }

    private suspend fun processVpnNetworkSwitch(snapshot: com.mihomo.tproxy.core.NetworkSnapshot) {
        manualModeOverride = false
        val effectiveSnapshot = enrichSnapshot(snapshot)
        val transportLabel = effectiveSnapshot.transportLabel
        if (!_coreState.value.coreRunning && !activeRuntime.status()) {
            checkOutboundIp()
            return
        }
        val t0 = System.nanoTime()
        activeRuntime.onNetworkSwitch()
        engineMutex.withLock {
            if (!activeRuntime.status()) return@withLock
            val liveCfg = api.configs()
            val liveMode = liveCfg?.optString("mode")
            val proxies = api.proxies()?.optJSONObject("proxies")
            if (liveMode != "direct" && proxies != null &&
                NetworkRecovery.isStatefulTransport(NetworkRecovery.activeLeafType(proxies))
            ) {
                if (api.softReloadConfig(activeRuntime.configPath()) && !liveMode.isNullOrBlank()) {
                    api.setMode(liveMode)
                }
            }
            api.closeAllConnections()
            api.flushDnsCache()
        }
        applyNetworkPolicy(effectiveSnapshot)
        refreshProxies()
        refreshConnections()
        val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
        val msg = formatNetworkSwitchBanner(transportLabel, elapsedMs) + " · 已恢复"
        HandoffNotifier.clearStoppedAlert(app)
        if (isForeground) {
            _coreState.update { it.copy(lastNetworkEvent = msg) }
            networkBannerJob?.cancel()
            networkBannerJob = scope.launch {
                delay(3500L)
                _coreState.update { if (it.lastNetworkEvent == msg) it.copy(lastNetworkEvent = "") else it }
            }
        } else {
            val curSettings = settingsRepo.settings.value
            if (curSettings.notifyNetworkSwitch || curSettings.overlayNetworkSwitch) {
                val useNativeIsland = HandoffNotifier.canPostPromoted(app) && HandoffNotifier.hasPermission(app)
                if (useNativeIsland) {
                    HandoffNotifier.show(app, msg)
                } else if (!HandoffOverlay.show(app, msg)) {
                    HandoffNotifier.show(app, msg)
                }
            }
        }
        clearOutboundIpCache()
        checkOutboundIp(force = true)
    }

    private suspend fun processNetworkSwitch(snapshot: com.mihomo.tproxy.core.NetworkSnapshot) {
        // A new network is a fresh context: let the Wi-Fi policy take over again.
        manualModeOverride = false
        val effectiveSnapshot = enrichSnapshot(snapshot)
        val transportLabel = effectiveSnapshot.transportLabel
        val interfaceName = effectiveSnapshot.interfaceName
        if (!_coreState.value.coreRunning && !core.status()) {
            checkOutboundIp()
            return
        }
        // Same physical interface (e.g. Wi-Fi AP switch / DHCP renew / brief drop) still
        // invalidates existing TCP/UDP sockets even though interface-name did not change.
        val sameInterfaceChange = interfaceName.isNotBlank() && interfaceName == lastHandledInterface
        val startedAt = _coreState.value.startedAt
        val command = "sh ${CoreManager.CTL} claim-handoff $interfaceName"
        var claim = RootShell.exec(command, 4).out.trim()
        for (waitMs in listOf(250L, 500L, 1000L)) {
            if (claim != "busy") break
            delay(waitMs)
            if (currentValidUplink() != interfaceName || _coreState.value.startedAt != startedAt) return
            claim = RootShell.exec(command, 4).out.trim()
        }
        if (claim == "handled" || claim == "busy") {
            if (claim == "handled") lastHandledInterface = interfaceName
            applyNetworkPolicy(effectiveSnapshot)
            clearOutboundIpCache()
            checkOutboundIp(force = true)
            return
        }
        val token = claim.toLongOrNull()
        var completed = false
        val res = try {
            val result = engineMutex.withLock {
                if (currentValidUplink() != interfaceName || _coreState.value.startedAt != startedAt) return
                NetworkRecovery.recover(
                    api = api,
                    transportLabel = transportLabel,
                    interfaceName = interfaceName,
                    forceFlush = sameInterfaceChange,
                    softReloadPath = CoreManager.CONFIG
                )
            }
            if (!result.alreadyHandled && !result.reboundInterface && !recoverUplink(interfaceName, startedAt)) return
            completed = true
            result
        } finally {
            if (token != null) {
                val target = if (completed) "root" else ""
                RootShell.exec("sh ${CoreManager.CTL} finish-handoff $token $target", 4)
            }
        }
        if (currentValidUplink() != interfaceName || _coreState.value.startedAt != startedAt) return
        lastHandledInterface = interfaceName
        applyNetworkPolicy(effectiveSnapshot)
        refreshProxies()
        refreshConnections()
        // If root-side ctl.sh netwatch already rebound & notified while frozen, avoid duplicates.
        if (res.alreadyHandled) return
        val msg = when {
            res.probedGroups > 0 -> formatNetworkSwitchBanner(transportLabel, res.elapsedMs) + " · 已恢复"
            else -> "已切换至$transportLabel · 出口已重绑"
        }
        // Only reached after the core recovered / is healthy: drop any old stopped alert.
        HandoffNotifier.clearStoppedAlert(app)
        if (isForeground) {
            _coreState.update { it.copy(lastNetworkEvent = msg) }
            networkBannerJob?.cancel()
            networkBannerJob = scope.launch {
                delay(3500L)
                _coreState.update { if (it.lastNetworkEvent == msg) it.copy(lastNetworkEvent = "") else it }
            }
        } else {
            val curSettings = settingsRepo.settings.value
            if (curSettings.notifyNetworkSwitch || curSettings.overlayNetworkSwitch) {
                val useNativeIsland = HandoffNotifier.canPostPromoted(app) && HandoffNotifier.hasPermission(app)
                if (useNativeIsland) {
                    HandoffNotifier.show(app, msg)
                } else if (!HandoffOverlay.show(app, msg)) {
                    HandoffNotifier.show(app, msg)
                }
            }
        }
        clearOutboundIpCache()
        checkOutboundIp(force = true)
    }

    fun setHandoffAlertEnabled(enabled: Boolean) {
        scope.launch {
            val next = settingsRepo.settings.value.copy(
                notifyNetworkSwitch = enabled,
                overlayNetworkSwitch = false
            )
            settingsRepo.updateSettings(next)
            activeRuntime.syncNotifyFlag(enabled)
            emitMessage(if (enabled) "已开启后台切网提醒" else "已关闭后台切网提醒")
        }
    }

    fun setNotifyNetworkSwitch(enabled: Boolean) = setHandoffAlertEnabled(enabled)

    fun setOverlayNetworkSwitch(enabled: Boolean) = setHandoffAlertEnabled(enabled)

    fun boostBackgroundKeepAlive(includeDeviceIdle: Boolean = false, onDone: (Boolean) -> Unit = {}) {
        scope.launch {
            val ok = BackgroundKeepAlive.applyRootBackgroundAllow(app, includeDeviceIdle = includeDeviceIdle)
            onDone(ok)
        }
    }

    fun refreshStatus(light: Boolean = false) {
        val rt = activeRuntime
        val running = rt.status()
        val apiVersion = if (running) api.version() else null
        val previous = _coreState.value
        val version = when {
            apiVersion != null -> apiVersion.removePrefix("v")
            light && !previous.coreRunning && !running && previous.version.isNotBlank() -> previous.version
            else -> rt.binaryVersion() ?: rt.installedVersion().removePrefix("v")
        }
        val savedMode = settingsRepo.settings.value.mode
        val liveConfig = if (running) api.configs() else null
        val coreMode = liveConfig?.optString("mode") ?: savedMode
        val (paused, effectiveMode) = resolvePauseState(running, coreMode, savedMode, settingsRepo.paused.value)
        if (settingsRepo.paused.value != paused) {
            settingsRepo.setPaused(paused)
        }
        val wasRunning = previous.coreRunning
        if (running) {
            HandoffNotifier.clearStoppedAlert(app)
        }
        if (wasRunning && !running && !expectingStop && !rt.wasStoppedManually()) {
            // The TUN device disappears with the process, but its policy rules do not.
            // Left alone they blackhole every packet, so restore direct networking.
            rt.cleanupStaleRouting()
            emitMessage(if (rt.backend == RuntimeBackend.VPN) "系统 VPN 已断开" else "内核异常退出，已恢复直连")
            val crashMsg = if (rt.backend == RuntimeBackend.VPN) {
                "系统 VPN 已断开 · 可重新开启代理"
            } else {
                "内核异常退出 · 已恢复直连，可重新开启代理"
            }
            if (!isForeground && !(HandoffNotifier.canPostPromoted(app) && HandoffNotifier.hasPermission(app)) && HandoffOverlay.canDraw(app)) {
                HandoffOverlay.show(app, crashMsg, critical = true)
            }
            HandoffNotifier.show(app, crashMsg, critical = true)
        }
        val startedAt = when {
            !running -> 0L
            _coreState.value.startedAt > 0L -> _coreState.value.startedAt
            else -> rt.coreStartEpochMs().takeIf { it > 0L } ?: System.currentTimeMillis()
        }
        if (!running) {
            trafficJob?.cancel(); trafficJob = null
            _trafficState.update { it.copy(upSpeed = 0L, downSpeed = 0L) }
            _connectionsState.value = ConnectionsUiState()
        }
        _coreState.update {
            it.copy(
                activeBackend = rt.backend.id,
                coreRunning = running,
                version = version,
                mode = effectiveMode,
                paused = paused,
                startedAt = startedAt
            )
        }
        if (running && rt.backend == RuntimeBackend.ROOT) ensureUplinkBound(liveConfig)
        if (previous.useProxyForIp != _coreState.value.useProxyForIp) {
            checkOutboundIp(delayMs = 80L)
        }
        if (running && !wasRunning && isForeground) startStreams()
        if (running && (!light || !wasRunning)) {
            refreshProxies()
            refreshConnections()
        }
    }

    /**
     * Pins mihomo's outbound interface to Android's current default network.
     *
     * On Android 14+/HyperOS a root TUN can make mihomo's `auto-detect-interface` come back
     * empty ("Auto detect interface ... get empty name"), after which every dial fails with
     * "no such device" and DNS stops resolving - the proxy then looks alive while nothing
     * works. Android always knows the live uplink; pin it through the controller instead.
     */
    private fun ensureUplinkBound(liveConfig: org.json.JSONObject?) {
        val uplink = NetworkRecovery.currentUplinkInterface(app)
        if (!NetworkRecovery.isPhysicalUplink(uplink)) return
        if (liveConfig?.optString("interface-name").orEmpty() == uplink) return
        api.setInterfaceName(uplink)
    }

    /** Returns the current validated internet-capable physical uplink (never IMS/VoLTE), or "". */
    private fun currentValidUplink(): String {
        val uplink = NetworkRecovery.currentUplinkInterface(app)
        return if (NetworkRecovery.isPhysicalUplink(uplink)) uplink else ""
    }

    /** Same, but without relying on a controller config snapshot (used right after start/reload). */
    private fun bindPhysicalUplink(): Boolean {
        val uplink = currentValidUplink()
        if (uplink.isBlank()) return false
        return api.setInterfaceName(uplink)
    }

    private fun resolveUids(packages: Set<String>): Set<Int> =
        AppInventory.resolveUids(app, packages)

    private fun writeValidated(yaml: String): Boolean {
        val rt = activeRuntime
        val (ok, out) = rt.validateConfig(yaml)
        if (!ok) {
            val line = out.lines().firstOrNull { it.contains("fatal", true) || it.contains("error", true) }
                ?: out.lines().lastOrNull { it.isNotBlank() } ?: ""
            val clean = line.substringAfter("msg=", line).trim().trim('"')
            emitMessage("配置校验未通过：" + clean.take(120))
            return false
        }
        if (!rt.writeConfig(yaml)) {
            emitMessage("写入配置失败")
            return false
        }
        // WebUI / module scripts read this file for controller auth.
        rt.pushSecret(settingsRepo.secret)
        return true
    }

    /**
     * Policy override for a snapshot, or null when it must not override anything.
     * An unknown transport is not evidence of cellular, so it keeps the saved mode.
     */
    private fun policyOverride(snapshot: com.mihomo.tproxy.core.NetworkSnapshot): String? {
        if (snapshot.transportLabel == "网络") return null
        return WifiPolicy.resolve(
            snapshot.transportLabel == "Wi-Fi", snapshot.ssid, settingsRepo.settings.value
        )
    }

    private fun currentNetworkSnapshotForPolicy(): com.mihomo.tproxy.core.NetworkSnapshot? =
        if (isVpnBackend) {
            VpnNetworkObserver.currentPhysicalSnapshot() ?: networkMonitor.currentSnapshot()
        } else {
            networkMonitor.currentSnapshot()
        }

    private fun desiredMode(): String {
        if (manualModeOverride) return settingsRepo.settings.value.mode
        val override = currentNetworkSnapshotForPolicy()?.let(::enrichSnapshot)?.let(::policyOverride)
        return override ?: settingsRepo.settings.value.mode
    }

    private fun applyNetworkPolicy(snapshot: com.mihomo.tproxy.core.NetworkSnapshot) {
        if (settingsRepo.paused.value || manualModeOverride) return
        // null means no policy override (including an unreadable SSID): restore the
        // user's saved default rather than keeping the previous network's override.
        val mode = policyOverride(snapshot) ?: settingsRepo.settings.value.mode
        if (api.setMode(mode)) {
            _coreState.update { it.copy(mode = mode, paused = false) }
            syncVpnNotification()
        }
    }

    private fun applyCurrentNetworkPolicy() {
        currentNetworkSnapshotForPolicy()?.let(::enrichSnapshot)?.let(::applyNetworkPolicy)
    }

    /**
     * Persists Wi-Fi / scenario policy fields without rewriting config.yaml or
     * triggering a disruptive Mihomo hot reload (these fields do not affect YAML).
     */
    fun updateWifiPolicy(s: ProxySettings) {
        scope.launch {
            manualModeOverride = false
            settingsRepo.updateSettings(s)
            if (activeRuntime.status()) {
                applyCurrentNetworkPolicy()
            }
            emitMessage("场景策略已更新")
        }
    }

    /** Must be called while holding [engineMutex]. */
    private suspend fun startEngineLocked(upgradeBundle: Boolean = true): Boolean {
        val rt = activeRuntime
        val vpn = rt.backend == RuntimeBackend.VPN
        if (!rt.status()) {
            cancelOfflineProbeLocked()
            if (!vpn && upgradeBundle && !rt.upgradePreviousBundle()) {
                emitMessage("内置内核升级失败，请检查存储空间和 Root 权限")
                return false
            }
            val uplink = if (vpn) "" else currentValidUplink()
            val yaml = profileRepo.composeActive(::resolveUids, uplinkInterface = uplink, vpnMode = vpn)
            if (!writeValidated(yaml)) return false
            synchronized(logBufferLock) { logsCleared = false }
            val r = rt.start(settingsRepo.settings.value)
            if (!r.ok) {
                val conflict = r.out.lineSequence().firstOrNull { it.startsWith("port_conflict:") }
                if (conflict != null) {
                    emitMessage("端口已被占用：" + conflict.substringAfter(':') + "，请关闭冲突服务后重试")
                } else {
                    emitMessage("启动失败: " + r.message)
                }
                return false
            }
            if (!vpn && r.out.contains("watcher start failed")) emitMessage("网络守护启动失败，请重启代理")
            var liveVersion: String? = null
            val pollCount = if (vpn) 60 else 40
            val pollStepMs = if (vpn) 40L else 120L
            for (i in 0 until pollCount) {
                liveVersion = api.version()
                if (liveVersion != null) break
                delay(pollStepMs)
            }
            if (liveVersion == null) {
                emitMessage("内核未响应，请查看日志")
                // It may have created the TUN and rules before failing to answer; stop
                // so the device keeps working on direct networking.
                expectingStop = true
                try { rt.stop() } finally { expectingStop = false }
                return false
            }
            settingsRepo.setPaused(false)
            rt.clearPauseFlag()
            HandoffNotifier.clearStoppedAlert(app)
            if (!vpn) {
                // Bind the live uplink before anything dials; see ensureUplinkBound().
                bindPhysicalUplink()
                lastHandledInterface = NetworkRecovery.currentUplinkInterface(app)
            }
            val mode = desiredMode()
            applySavedSelectionsTo(api, settingsRepo.activeId.value, mode)
            api.setMode(mode)
            // 先发布运行状态，再探测出口，避免启动时沿用直连 IP 和国旗。
            _coreState.update {
                it.copy(
                    activeBackend = rt.backend.id,
                    coreRunning = true,
                    startedAt = System.currentTimeMillis(),
                    paused = false,
                    mode = mode,
                    version = liveVersion.removePrefix("v")
                )
            }
            lastIpNodeKey = ""
            checkOutboundIp(delayMs = 80L, reset = true)
            if (isForeground) startStreams()
            refreshProxies()
            refreshConnections()
            syncVpnNotification()
            return true
        }
        return true
    }

    /** Idempotent automation entry: start/resume must never accidentally pause a live core. */
    fun startProxy(onComplete: () -> Unit = {}) {
        scope.launch {
            var deferredConsent = false
            engineMutex.withLock {
                _coreState.update { it.copy(busy = true) }
                try {
                    val rt = activeRuntime
                    if (rt.backend == RuntimeBackend.ROOT && !RootShell.hasRoot()) {
                        emitMessage("未获得 Root 权限，请先打开应用授权")
                        return@withLock
                    }
                    if (rt.backend == RuntimeBackend.VPN && !ensureVpnProfileReadyOrNotify(openPrompt = true)) {
                        return@withLock
                    }
                    if (!ensureInstalled()) return@withLock
                    val running = rt.status()
                    if (!running) {
                        if (requestVpnConsentIfNeeded(onComplete)) {
                            deferredConsent = true
                            return@withLock
                        }
                        startEngineLocked()
                    } else if (settingsRepo.paused.value) {
                        if (api.setMode(desiredMode())) {
                            settingsRepo.setPaused(false)
                            rt.clearPauseFlag()
                        }
                    }
                    refreshStatus(light = true)
                    syncVpnNotification()
                } finally {
                    _coreState.update { it.copy(busy = false) }
                    if (!deferredConsent) onComplete()
                }
            }
        }
    }

    /** Idempotent pause: only changes a running, unpaused proxy to direct mode. */
    fun pauseProxy(onComplete: () -> Unit = {}) {
        scope.launch {
            engineMutex.withLock {
                try {
                    val rt = activeRuntime
                    val running = rt.status()
                    if (running && !settingsRepo.paused.value && api.setMode("direct")) {
                        api.closeAllConnections()
                        settingsRepo.setPaused(true)
                        rt.setPauseFlag(settingsRepo.settings.value.mode)
                    }
                    refreshStatus(light = true)
                    syncVpnNotification()
                } finally {
                    onComplete()
                }
            }
        }
    }

    fun resumeProxy(onComplete: () -> Unit = {}) = startProxy(onComplete)

    private fun stopCoreInternal(message: String) {
        val rt = activeRuntime
        expectingStop = true
        try {
            speedTests.cancel { _speedTestState.value = SpeedTestState() }
            probeIdleJob?.cancel()
            probeIdleJob = null
            probeConfigDigest = ""
            settingsRepo.setPaused(false)
            rt.clearPauseFlag()
            persistTrafficNow()
            rt.stop()
            HandoffNotifier.clearStoppedAlert(app)
            _trafficState.update { it.copy(upSpeed = 0L, downSpeed = 0L) }
            // Keep the node/group list visible (and retain delays) after stopping the proxy.
            if (_proxiesState.value.groups.isEmpty()) {
                loadOfflineProxies(preserveDelays = true)
            }
            _connectionsState.value = ConnectionsUiState()
            lastIpNodeKey = ""
            lastIpProbeMs = 0L
            _coreState.update {
                it.copy(
                    coreRunning = false,
                    paused = false,
                    startedAt = 0L,
                    lastNetworkEvent = "",
                    mode = settingsRepo.settings.value.mode
                )
            }
            emitMessage(message)
            checkOutboundIp(delayMs = 80L, reset = true)
        } finally {
            expectingStop = false
        }
    }

    /** Unified power switch: starts the core when stopped, or stops it cleanly when running. */
    fun toggleProxy(onComplete: () -> Unit = {}) {
        scope.launch {
            var deferredConsent = false
            engineMutex.withLock {
                _coreState.update { it.copy(busy = true) }
                try {
                    val rt = activeRuntime
                    val running = rt.status()
                    if (!running) {
                        if (rt.backend == RuntimeBackend.ROOT && !RootShell.hasRoot()) {
                            emitMessage("未获得 Root 权限，请先打开应用授权")
                            return@withLock
                        }
                        if (rt.backend == RuntimeBackend.VPN && !ensureVpnProfileReadyOrNotify(openPrompt = true)) {
                            return@withLock
                        }
                        if (!ensureInstalled()) return@withLock
                        if (requestVpnConsentIfNeeded(onComplete)) {
                            deferredConsent = true
                            return@withLock
                        }
                        settingsRepo.setPaused(false)
                        rt.clearPauseFlag()
                        if (startEngineLocked()) {
                            emitMessage(if (rt.backend == RuntimeBackend.VPN) "系统 VPN 代理已开启" else "代理已开启")
                        }
                        refreshStatus(light = true)
                        syncVpnNotification()
                    } else {
                        stopCoreInternal("代理已关闭")
                    }
                } finally {
                    _coreState.update { it.copy(busy = false) }
                    if (!deferredConsent) onComplete()
                }
            }
        }
    }

    fun stopCore(onComplete: () -> Unit = {}) {
        scope.launch {
            engineMutex.withLock {
                _coreState.update { it.copy(busy = true) }
                try {
                    stopCoreInternal("内核已停止")
                } finally {
                    _coreState.update { it.copy(busy = false) }
                    onComplete()
                }
            }
        }
    }

    fun restartCore() {
        scope.launch {
            engineMutex.withLock {
                val rt = activeRuntime
                _coreState.update { it.copy(busy = true) }
                expectingStop = true
                try {
                    settingsRepo.setPaused(false)
                    rt.clearPauseFlag()
                    rt.stop()
                } finally {
                    expectingStop = false
                }
                try {
                    delay(300)
                    clearOutboundIpCache()
                    if (rt.backend == RuntimeBackend.VPN && !ensureVpnProfileReadyOrNotify(openPrompt = true)) {
                        return@withLock
                    }
                    if (requestVpnConsentIfNeeded {}) {
                        return@withLock
                    }
                    if (startEngineLocked()) emitMessage("已重启") else emitMessage("重启失败")
                    refreshStatus()
                    syncVpnNotification()
                } finally {
                    _coreState.update { it.copy(busy = false) }
                }
            }
        }
    }

    fun setMode(mode: String, onComplete: () -> Unit = {}) {
        scope.launch {
            try {
                val rt = activeRuntime
                manualModeOverride = true
                settingsRepo.setPaused(false)
                rt.clearPauseFlag()
                val next = settingsRepo.settings.value.copy(mode = mode)
                settingsRepo.updateSettings(next)
                if (rt.status()) {
                    if (mode == "global") {
                        val groups = _proxiesState.value.groups
                        val globalGroup = groups.firstOrNull { it.name == "GLOBAL" }
                        if (globalGroup != null &&
                            (globalGroup.now.isBlank() ||
                                globalGroup.now.equals("DIRECT", ignoreCase = true) ||
                                globalGroup.now.equals("REJECT", ignoreCase = true))
                        ) {
                            val preferred = activeMainGroupName().takeIf { it in globalGroup.nodes }
                                ?: resolveActiveLeafNode(groups).takeIf { it.isNotBlank() && it in globalGroup.nodes }
                            if (preferred != null) api.select("GLOBAL", preferred)
                        }
                    }
                    api.setMode(mode)
                    api.closeAllConnections()
                }
                _coreState.update { it.copy(mode = mode, paused = false) }
                syncVpnNotification()
                lastIpNodeKey = ""
                emitMessage(
                    when (mode) {
                        "global" -> "全局代理"
                        "direct" -> "全局直连"
                        else -> "规则模式"
                    }
                )
                checkOutboundIp(delayMs = 60L, reset = true)
            } finally {
                onComplete()
            }
        }
    }

    private fun previousConfigRestore(previous: String): Boolean {
        if (previous.isBlank()) return false
        return activeRuntime.writeConfig(previous)
    }

    fun applySettings(s: ProxySettings, onComplete: (Boolean) -> Unit = {}) {
        scope.launch {
            val saved = applySettingsSuspend(s)
            onComplete(saved)
        }
    }

    suspend fun applySettingsSuspend(s: ProxySettings): Boolean = engineMutex.withLock {
        val rt = activeRuntime
        val vpn = rt.backend == RuntimeBackend.VPN
        val prevSettings = settingsRepo.settings.value
        if (prevSettings.wifiPolicyEnabled != s.wifiPolicyEnabled ||
            prevSettings.wifiPolicyMode != s.wifiPolicyMode ||
            prevSettings.wifiBlacklist != s.wifiBlacklist ||
            prevSettings.wifiWhitelist != s.wifiWhitelist ||
            prevSettings.proxyOnNonWifi != s.proxyOnNonWifi ||
            prevSettings.nonWifiMode != s.nonWifiMode
        ) manualModeOverride = false
        val running = rt.status()
        val previous = if (running) rt.readConfig() else ""
        // Without an installed core there is nothing to validate against; settings
        // must still be savable before the first install.
        if (!running && !rt.binaryExists()) {
            settingsRepo.updateSettings(s)
            emitMessage("设置已保存")
            return@withLock true
        }
        // Validate the candidate itself. Persisting first would allow a bad rule
        // or broken profile to poison the next cold start even after a rollback.
        val uplink = if (vpn) "" else currentValidUplink()
        val yaml = profileRepo.composeActive(s, ::resolveUids, uplinkInterface = uplink, vpnMode = vpn)
        if (!writeValidated(yaml)) return@withLock false
        if (!running) {
            settingsRepo.updateSettings(s)
            probeConfigDigest = ""
            loadOfflineProxies(preserveDelays = true)
            emitMessage("设置已保存，启动内核后生效")
            return@withLock true
        }
        val tunChanged = prevSettings.perAppEnabled != s.perAppEnabled ||
            prevSettings.perAppWhitelist != s.perAppWhitelist ||
            prevSettings.perAppPackages != s.perAppPackages ||
            prevSettings.tunStack != s.tunStack ||
            prevSettings.mtu != s.mtu ||
            prevSettings.ipv6 != s.ipv6
        if (api.reloadConfig(rt.configPath())) {
            settingsRepo.updateSettings(s)
            if (vpn) {
                if (tunChanged && !rt.rebuildTun(s)) {
                    expectingStop = true
                    try { rt.stop() } finally { expectingStop = false }
                    delay(200)
                    if (!startEngineLocked()) {
                        emitMessage("配置已保存，但 VPN 重建失败，请手动重新开启代理")
                        return@withLock true
                    }
                    emitMessage("配置已重建 VPN 生效")
                    return@withLock true
                }
                api.closeAllConnections()
                api.flushDnsCache()
                clearOutboundIpCache()
                if (settingsRepo.paused.value) api.setMode("direct") else applyCurrentNetworkPolicy()
                emitMessage(if (tunChanged) "VPN 通道已更新生效" else "配置已热重载")
                return@withLock true
            }
            // Wait for sing-tun to finish recreating mihomo0 before PATCH /configs;
            // patching mid-init can tear down the TUN adapter permanently.
            delay(1200)
            if (tunChanged && !rt.isTunHealthy()) {
                // Rare hot-reload TUN tear-down recovery: perform a clean cold restart so
                // per-app apps (such as browsers) never stall on broken policy rules.
                expectingStop = true
                try { rt.stop() } finally { expectingStop = false }
                delay(300)
                if (!startEngineLocked()) {
                    emitMessage("配置已保存，但内核重启失败，请手动重启代理")
                    return@withLock true
                }
                emitMessage("配置已重启生效")
                return@withLock true
            }
            if (prevSettings.ipv6 != s.ipv6) rt.syncIpv6Rules()
            rt.syncTetherBypass()
            bindPhysicalUplink()
            api.closeAllConnections()
            api.flushDnsCache()
            clearOutboundIpCache()
            if (settingsRepo.paused.value) api.setMode("direct") else applyCurrentNetworkPolicy()
            emitMessage("配置已热重载")
            return@withLock true
        }
        // Keep the running and persisted configuration aligned. The new settings
        // are committed only after a successful hot reload, never merely queued.
        val recovered = previousConfigRestore(previous) && api.reloadConfig(rt.configPath())
        if (recovered && !vpn) {
            delay(1200)
            rt.syncTetherBypass()
            bindPhysicalUplink()
        }
        emitMessage(
            if (recovered) "热重载失败，修改未保存；已恢复上一份可用配置"
            else "热重载失败，修改未保存；请重启内核后再试"
        )
        false
    }

    /**
     * Root-only helper called after cloud sync updates local profiles, selections, or settings.
     * Minimizes disruption: skips core reload when only UI/non-active data changed, replays
     * selector node choices directly when only node selections changed, and performs a full
     * validated hot-reload (with TUN health check, IPv6/tether/uplink sync, bootStart script
     * sync, and node selection replay) only when active runtime config actually changed.
     */
    suspend fun applyCloudSyncInRootMode(
        prevSettings: ProxySettings,
        nextSettings: ProxySettings,
        activeConfigChanged: Boolean,
        selectionsChanged: Boolean
    ) {
        if (isVpnBackend) return
        if (!_coreState.value.ready || !_coreState.value.rootOk) {
            return
        }
        val rt = activeRuntime
        if (prevSettings.bootStart != nextSettings.bootStart) {
            rt.setBootStart(nextSettings.bootStart, nextSettings)
        }
        val activeId = settingsRepo.activeId.value
        val running = _coreState.value.coreRunning || rt.status()
        if (!running) {
            if (activeConfigChanged || selectionsChanged) {
                refreshOfflineProxies(preserveDelays = false)
            }
            return
        }
        if (activeId.isBlank()) {
            stopCore()
            refreshOfflineProxies(preserveDelays = false)
            return
        }
        val runtimeSettingsChanged = prevSettings.mode != nextSettings.mode ||
            prevSettings.rulePreset != nextSettings.rulePreset ||
            prevSettings.dnsPreset != nextSettings.dnsPreset ||
            prevSettings.customDns != nextSettings.customDns ||
            prevSettings.ipv6 != nextSettings.ipv6 ||
            prevSettings.tunStack != nextSettings.tunStack ||
            prevSettings.mtu != nextSettings.mtu ||
            prevSettings.logLevel != nextSettings.logLevel ||
            prevSettings.adBlock != nextSettings.adBlock ||
            prevSettings.adSources != nextSettings.adSources ||
            prevSettings.adUpdateHours != nextSettings.adUpdateHours ||
            prevSettings.customRulesTop != nextSettings.customRulesTop ||
            prevSettings.customRulesBottom != nextSettings.customRulesBottom
        val policyChanged = prevSettings.wifiPolicyEnabled != nextSettings.wifiPolicyEnabled ||
            prevSettings.wifiPolicyMode != nextSettings.wifiPolicyMode ||
            prevSettings.wifiBlacklist != nextSettings.wifiBlacklist ||
            prevSettings.wifiWhitelist != nextSettings.wifiWhitelist ||
            prevSettings.proxyOnNonWifi != nextSettings.proxyOnNonWifi ||
            prevSettings.nonWifiMode != nextSettings.nonWifiMode

        // Fast path: only node selections or Wi-Fi policy changed — zero core reload, zero disconnects.
        if (!activeConfigChanged && !runtimeSettingsChanged) {
            if (policyChanged) {
                manualModeOverride = false
                if (!settingsRepo.paused.value) applyCurrentNetworkPolicy()
            }
            if (selectionsChanged) {
                applySavedSelectionsTo(api, activeId, nextSettings.mode)
                clearOutboundIpCache()
                refreshProxies()
            }
            return
        }

        engineMutex.withLock {
            if (activeRuntime.backend != RuntimeBackend.ROOT) return@withLock
            if (!rt.status()) {
                probeConfigDigest = ""
                loadOfflineProxies(preserveDelays = false)
                return@withLock
            }
            if (policyChanged) manualModeOverride = false
            val previousYaml = rt.readConfig()
            val uplink = currentValidUplink()
            val yaml = profileRepo.composeActive(nextSettings, ::resolveUids, uplinkInterface = uplink, vpnMode = false)
            if (!writeValidated(yaml)) {
                emitMessage("云端配置未通过校验，当前代理保持不变")
                return@withLock
            }
            val tunChanged = prevSettings.tunStack != nextSettings.tunStack ||
                prevSettings.mtu != nextSettings.mtu ||
                prevSettings.ipv6 != nextSettings.ipv6
            if (api.reloadConfig(rt.configPath())) {
                delay(1200)
                if (tunChanged && !rt.isTunHealthy()) {
                    expectingStop = true
                    try { rt.stop() } finally { expectingStop = false }
                    delay(300)
                    if (!startEngineLocked()) {
                        emitMessage("云端配置已保存，但内核重启失败，请手动重启代理")
                        return@withLock
                    }
                } else {
                    if (prevSettings.ipv6 != nextSettings.ipv6) rt.syncIpv6Rules()
                    rt.syncTetherBypass()
                    bindPhysicalUplink()
                    applySavedSelectionsTo(api, activeId, nextSettings.mode)
                    api.closeAllConnections()
                    api.flushDnsCache()
                    clearOutboundIpCache()
                    if (settingsRepo.paused.value) api.setMode("direct") else applyCurrentNetworkPolicy()
                }
                refreshProxies()
                return@withLock
            }
            if (previousYaml.isNotBlank() && previousConfigRestore(previousYaml) && api.reloadConfig(rt.configPath())) {
                delay(1200)
                rt.syncTetherBypass()
                bindPhysicalUplink()
            }
            emitMessage("云端配置已拉取，但内核热重载未生效，请手动重启代理")
        }
    }

    /**
     * Non-root VPN-only helper called after cloud sync updates local profiles, selections, or settings.
     * Root devices never enter this method and keep their existing code path completely untouched.
     */
    suspend fun applyCloudSyncInVpnMode(
        prevSettings: ProxySettings,
        nextSettings: ProxySettings
    ) {
        if (!isVpnBackend) return
        if (!_coreState.value.ready) {
            return
        }
        val activeId = settingsRepo.activeId.value
        val running = _coreState.value.coreRunning || activeRuntime.status()
        if (!running) {
            refreshOfflineProxies(preserveDelays = false)
            return
        }
        if (activeId.isBlank()) {
            stopCore()
            refreshOfflineProxies(preserveDelays = false)
            return
        }
        engineMutex.withLock {
            val rt = activeRuntime
            if (rt.backend != RuntimeBackend.VPN) return@withLock
            if (!rt.status()) {
                probeConfigDigest = ""
                loadOfflineProxies(preserveDelays = false)
                return@withLock
            }
            val previousYaml = rt.readConfig()
            val yaml = profileRepo.composeActive(nextSettings, ::resolveUids, uplinkInterface = "", vpnMode = true)
            if (!writeValidated(yaml)) {
                emitMessage("云端配置未通过 VPN 校验，当前连接保持不变")
                return@withLock
            }
            val tunChanged = prevSettings.tunStack != nextSettings.tunStack ||
                prevSettings.mtu != nextSettings.mtu ||
                prevSettings.ipv6 != nextSettings.ipv6
            if (api.reloadConfig(rt.configPath())) {
                if (tunChanged && !rt.rebuildTun(nextSettings)) {
                    expectingStop = true
                    try { rt.stop() } finally { expectingStop = false }
                    delay(200)
                    if (!startEngineLocked()) {
                        emitMessage("云端配置已保存，但 VPN 通道重建失败，请手动重新开启代理")
                        return@withLock
                    }
                }
                applySavedSelectionsTo(api, activeId, nextSettings.mode)
                api.closeAllConnections()
                api.flushDnsCache()
                clearOutboundIpCache()
                if (settingsRepo.paused.value) api.setMode("direct") else applyCurrentNetworkPolicy()
                refreshProxies()
                return@withLock
            }
            // Reload failed: restore previous running YAML so active VPN stays healthy.
            if (previousYaml.isNotBlank()) {
                previousConfigRestore(previousYaml)
                api.reloadConfig(rt.configPath())
            }
            emitMessage("云端配置已拉取，但 VPN 热重载未生效，请手动重开代理")
        }
    }

    fun setBootStart(enabled: Boolean) {
        scope.launch {
            val next = settingsRepo.settings.value.copy(bootStart = enabled)
            settingsRepo.updateSettings(next)
            activeRuntime.setBootStart(enabled, next)
            emitMessage(if (enabled) "已设置开机自启" else "已关闭开机自启")
        }
    }

    fun refreshOfflineProxies(preserveDelays: Boolean = true) {
        scope.launch {
            if (_coreState.value.coreRunning || activeRuntime.status()) {
                refreshProxies()
            } else {
                probeConfigDigest = ""
                loadOfflineProxies(preserveDelays = preserveDelays)
            }
        }
    }

    private fun loadOfflineProxies(preserveDelays: Boolean = true) {
        val previewSeq = settingsRepo.profileRequest
        val activeId = settingsRepo.activeId.value
        val activeProfile = settingsRepo.profile(activeId)
        if (activeId.isBlank() || activeProfile == null) {
            _proxiesState.value = ProxiesUiState()
            return
        }
        val prevDelays = if (preserveDelays) {
            _proxiesState.value.nodes.associate { it.name to (it.delay to it.alive) }
        } else {
            emptyMap()
        }
        val rt = activeRuntime
        val yaml = profileRepo.composeActive(settingsRepo.settings.value, { emptySet() }, vpnMode = rt.backend == RuntimeBackend.VPN)
        val saved = settingsRepo.savedSelections(activeId)
        val preview = ConfigComposer.parseProxiesPreview(
            yaml = yaml,
            savedSelections = saved,
            previousDelays = prevDelays,
            providerResolver = { rel -> rt.readDataFile(rel) }
        )
        synchronized(profileSwitchLock) {
            if (settingsRepo.profileRequest == previewSeq && settingsRepo.activeId.value == activeId) {
                _proxiesState.value = preview
            }
        }
    }

    private fun cancelOfflineProbeLocked() {
        probeIdleJob?.cancel()
        probeIdleJob = null
        if (speedTests.active && !_coreState.value.coreRunning) {
            speedTests.cancel { _speedTestState.value = SpeedTestState() }
        }
        if (probeConfigDigest.isNotBlank() || probeApi.version() != null) {
            activeRuntime.stopProbe()
        }
        probeConfigDigest = ""
    }

    private suspend fun stopProbeSafely() = engineMutex.withLock {
        probeIdleJob?.cancel()
        probeIdleJob = null
        if (probeConfigDigest.isNotBlank() || probeApi.version() != null) {
            activeRuntime.stopProbe()
        }
        probeConfigDigest = ""
    }

    private fun scheduleProbeIdleShutdown() {
        probeIdleJob?.cancel()
        probeIdleJob = scope.launch {
            delay(if (isForeground) PROBE_IDLE_MS else 1500L)
            if (!_coreState.value.coreRunning && !speedTests.active && _testingNodes.value.isEmpty()) {
                stopProbeSafely()
            }
        }
    }

    /**
     * Returns `(api, isProbe)`: uses the running proxy core when active, or spins up a
     * zero-TUN controller-only mihomo instance on port 19090 for real all-protocol probing
     * while the proxy is off (automatically stopped on idle or background).
     */
    private suspend fun ensureSpeedTestApi(): Pair<MihomoApi, Boolean>? {
        val rt = activeRuntime
        val vpn = rt.backend == RuntimeBackend.VPN
        if (rt.status() && api.version() != null) return api to false
        if (!vpn && !RootShell.hasRoot()) {
            emitMessage("需要 Root 权限才能测速")
            return null
        }
        if (!ensureInstalled()) return null
        probeIdleJob?.cancel()
        probeIdleJob = null
        val settings = settingsRepo.settings.value
        val uplink = if (vpn) "" else currentValidUplink()
        val rawYaml = profileRepo.composeActive(settings, { emptySet() }, uplinkInterface = uplink, vpnMode = vpn)
        val probeYaml = ConfigComposer.toProbeConfig(
            rawYaml,
            settings,
            CoreManager.PROBE_PORT,
            uplinkInterface = uplink
        )
        val digest = "${rt.backend.id}:${settingsRepo.activeId.value}:${uplink}:${probeYaml.length}:${probeYaml.hashCode()}"
        probeApi.secret = api.secret.ifBlank { settingsRepo.secret }
        if (probeApi.version() != null && probeConfigDigest == digest) {
            if (!vpn) {
                val curUp = NetworkRecovery.currentUplinkInterface(app)
                if (NetworkRecovery.isPhysicalUplink(curUp)) probeApi.setInterfaceName(curUp)
            }
            return probeApi to true
        }
        return engineMutex.withLock {
            if (rt.status() && api.version() != null) return@withLock api to false
            if (probeApi.version() != null && probeConfigDigest == digest) {
                if (!vpn) {
                    val curUp = NetworkRecovery.currentUplinkInterface(app)
                    if (NetworkRecovery.isPhysicalUplink(curUp)) probeApi.setInterfaceName(curUp)
                }
                return@withLock probeApi to true
            }
            rt.stopProbe()
            if (!rt.writeProbeConfig(probeYaml)) {
                emitMessage("写入测速配置失败")
                return@withLock null
            }
            val started = rt.startProbe()
            if (!started.ok) {
                emitMessage("测速引擎启动失败：" + started.message)
                return@withLock null
            }
            var ready = false
            for (i in 0 until 35) {
                if (probeApi.version() != null) { ready = true; break }
                delay(80)
            }
            if (!ready) {
                rt.stopProbe()
                emitMessage("测速引擎未响应，请稍后重试")
                return@withLock null
            }
            if (!vpn) {
                val curUp = NetworkRecovery.currentUplinkInterface(app)
                if (NetworkRecovery.isPhysicalUplink(curUp)) probeApi.setInterfaceName(curUp)
            }
            probeConfigDigest = digest
            probeApi to true
        }
    }

    /** Replays user-chosen offline/persisted group selections onto a freshly started or reloaded core. */
    private fun applySavedSelectionsTo(targetApi: MihomoApi, profileId: String, mode: String = settingsRepo.settings.value.mode) {
        val saved = settingsRepo.savedSelections(profileId)
        if (saved.isEmpty()) return
        val live = targetApi.proxies()?.optJSONObject("proxies") ?: return
        saved.forEach { (groupName, nodeName) ->
            val obj = live.optJSONObject(groupName) ?: return@forEach
            if (!obj.optString("type").equals("Selector", ignoreCase = true)) return@forEach
            val all = obj.optJSONArray("all") ?: return@forEach
            var found = false
            for (i in 0 until all.length()) {
                if (all.optString(i) == nodeName) {
                    found = true
                    break
                }
            }
            if (found) targetApi.select(groupName, nodeName)
        }
        if (mode == "global") {
            val globalObj = live.optJSONObject("GLOBAL") ?: return
            val all = globalObj.optJSONArray("all") ?: return
            val globalMembers = (0 until all.length()).map { all.optString(it) }
            val desiredGlobal = saved["GLOBAL"]?.takeIf { it in globalMembers }
                ?: saved[ConfigComposer.TARGET]?.takeIf { it in globalMembers }
                ?: saved.values.firstOrNull { it in globalMembers }
            if (desiredGlobal != null) targetApi.select("GLOBAL", desiredGlobal)
        }
    }

    fun activateProfile(id: String) {
        val switchSeq = synchronized(profileSwitchLock) {
            settingsRepo.previewProfile(id)
        }
        speedTests.cancel { _speedTestState.value = SpeedTestState() }
        // Update active profile & node list immediately so switching subscriptions is instant in UI.
        scope.launch {
            loadOfflineProxies(preserveDelays = false)
            val name = settingsRepo.profile(id)?.name ?: ""
            // Debounce rapid back-and-forth subscription taps while running so the core only
            // reloads once for the user's final choice instead of stacking multiple reloads/DNS bursts.
            if (_coreState.value.coreRunning || activeRuntime.status()) {
                delay(400L)
                if (switchSeq != settingsRepo.profileRequest) return@launch
            }
            engineMutex.withLock {
                if (switchSeq != settingsRepo.profileRequest) return@withLock
                val rt = activeRuntime
                val vpn = rt.backend == RuntimeBackend.VPN
                cancelOfflineProbeLocked()
                val running = rt.status()
                if (!running) {
                    if (!settingsRepo.finishProfileSwitch(switchSeq, success = true)) return@withLock
                    loadOfflineProxies(preserveDelays = false)
                    emitMessage("已切换到「$name」· ${_proxiesState.value.nodes.size} 个节点")
                    return@withLock
                }
                _coreState.update { it.copy(busy = true) }
                try {
                    val uplink = if (vpn) "" else currentValidUplink()
                    val yaml = profileRepo.composeActive(::resolveUids, uplinkInterface = uplink, vpnMode = vpn)
                    if (switchSeq != settingsRepo.profileRequest) return@withLock
                    if (!writeValidated(yaml)) {
                        if (!settingsRepo.finishProfileSwitch(switchSeq, success = false)) return@withLock
                        loadOfflineProxies(preserveDelays = false)
                        emitMessage("切换失败：新配置未通过校验，已保留原配置")
                        return@withLock
                    }
                    if (switchSeq != settingsRepo.profileRequest) return@withLock
                    val reloaded = api.reloadConfig(rt.configPath())
                    if (reloaded && !vpn) {
                        // Give sing-tun / providers time to settle before touching /configs again;
                        // patching mid-init causes interface-name/TUN races and DNS stalls.
                        delay(1000L)
                    }
                    if (switchSeq != settingsRepo.profileRequest) return@withLock
                    if (!reloaded || !rt.isTunHealthy()) {
                        expectingStop = true
                        try { rt.stop() } finally { expectingStop = false }
                        delay(300)
                        if (!startEngineLocked()) {
                            if (!settingsRepo.finishProfileSwitch(switchSeq, success = false)) return@withLock
                            loadOfflineProxies(preserveDelays = false)
                            emitMessage("切换失败：内核重启失败")
                            return@withLock
                        }
                    } else {
                        settingsRepo.setPaused(false)
                        rt.clearPauseFlag()
                        if (!vpn) rt.syncTetherBypass()
                        val liveCfg = api.configs()
                        if (!vpn && uplink.isNotBlank() && liveCfg?.optString("interface-name").orEmpty() != uplink) {
                            api.setInterfaceName(uplink)
                        }
                        val mode = desiredMode()
                        applySavedSelectionsTo(api, id, mode)
                        api.closeAllConnections()
                        val modeApplied = if (liveCfg?.optString("mode") == mode) true else api.setMode(mode)
                        if (modeApplied) _coreState.update { it.copy(mode = mode, paused = false) }
                    }
                    lastIpNodeKey = ""
                    clearOutboundIpCache()
                    if (settingsRepo.finishProfileSwitch(switchSeq, success = true)) {
                        checkOutboundIp(delayMs = 80L, reset = true)
                        refreshProxies(expectedProfileSeq = switchSeq)
                        emitMessage("已切换到「$name」· ${_proxiesState.value.nodes.size} 个节点")
                    }
                } finally {
                    _coreState.update { it.copy(busy = false) }
                }
            }
        }
    }

    fun refreshProxies(
        expectedSelectionSeq: Long? = null,
        expectedProfileSeq: Long? = null
    ): ProxiesUiState? {
        val startSelSeq = expectedSelectionSeq ?: selectionSeq.get()
        val startProfSeq = expectedProfileSeq ?: settingsRepo.profileRequest
        val j = api.proxies()?.optJSONObject("proxies")
        if (j == null) {
            if (_proxiesState.value.groups.isEmpty() && settingsRepo.activeId.value.isNotBlank()) {
                loadOfflineProxies(preserveDelays = true)
            }
            return null
        }
        if (selectionSeq.get() != startSelSeq || settingsRepo.profileRequest != startProfSeq) return null
        val parsed = parseControllerProxiesJson(j)
        if (selectionSeq.get() != startSelSeq || settingsRepo.profileRequest != startProfSeq) return null
        _proxiesState.value = parsed
        syncVpnNotification()
        maybeCalibrateOutboundIp()
        return parsed
    }

    private fun parseControllerProxiesJson(
        j: JSONObject,
        overrideSelections: Map<String, String> = emptyMap(),
        fallbackDelays: Map<String, Pair<Int, Boolean>> = emptyMap()
    ): ProxiesUiState {
        val groups = mutableListOf<GroupInfo>()
        val nodes = mutableListOf<NodeInfo>()
        val it = j.keys()
        while (it.hasNext()) {
            val name = it.next()
            val o = j.optJSONObject(name) ?: continue
            val type = o.optString("type")
            val all = o.optJSONArray("all")
            if (all != null) {
                val members = (0 until all.length()).map { i -> all.optString(i) }
                val rawNow = o.optString("now")
                val chosen = overrideSelections[name]?.takeIf { it in members } ?: rawNow
                groups += GroupInfo(name = name, type = type, now = chosen, nodes = members)
            } else {
                val history = o.optJSONArray("history")
                var d = 0
                var alive = o.optBoolean("alive", true)
                if (history != null && history.length() > 0) {
                    val last = history.optJSONObject(history.length() - 1)
                    d = last?.optInt("delay", 0) ?: 0
                    alive = d > 0
                } else {
                    fallbackDelays[name]?.let { (fd, fa) ->
                        d = fd
                        alive = fa
                    }
                }
                nodes += NodeInfo(name = name, type = type, delay = d, alive = alive, udp = o.optBoolean("udp", false))
            }
        }
        val order = { g: GroupInfo ->
            when {
                g.name == ConfigComposer.TARGET -> 0
                g.name == "GLOBAL" -> 9
                g.type == "Selector" -> 1
                g.name == ConfigComposer.AUTO -> 2
                else -> 3
            }
        }
        return ProxiesUiState(groups = groups.sortedBy(order), nodes = nodes)
    }

    private fun resolveActiveLeafNode(groups: List<GroupInfo>): String {
        val group = groups.firstOrNull { it.name == ConfigComposer.TARGET }
            ?: groups.firstOrNull { it.type == "Selector" && it.name != "GLOBAL" }
            ?: groups.firstOrNull()
        var current = group?.now ?: ""
        var guard = 0
        while (guard < 3) {
            val nested = groups.firstOrNull { it.name == current }
            if (nested == null || nested.now.isBlank() || nested.now == current) break
            current = nested.now
            guard++
        }
        return current
    }

    private fun maybeCalibrateOutboundIp() {
        val st = _coreState.value
        if (!isForeground || !st.connected || st.mode == "direct") return
        val leaf = resolveActiveLeafNode(_proxiesState.value.groups)
        if (leaf.isBlank() || leaf.equals("DIRECT", ignoreCase = true)) return
        val now = System.currentTimeMillis()
        val sameNode = leaf == lastIpNodeKey
        if (sameNode && (_outboundIpState.value.countryCode.isNotBlank() || now - lastIpProbeMs < 15_000L)) {
            return
        }
        if (_outboundIpState.value.loading) return
        lastIpNodeKey = leaf
        lastIpProbeMs = now
        checkOutboundIp()
    }

    @Synchronized
    fun selectNode(group: String, node: String) {
        val groups = _proxiesState.value.groups
        val clickedGroup = groups.firstOrNull { it.name == group }
        var targetGroup = group
        val targetNode = node
        // Clicking a concrete node inside a non-Selector group (e.g. a region URLTest group)
        // routes the selection to the main Selector group when available instead of failing.
        if (clickedGroup != null && clickedGroup.type != "Selector") {
            val main = groups.firstOrNull { it.name == activeMainGroupName() && it.type == "Selector" }
            if (main != null && targetNode in main.nodes) {
                targetGroup = main.name
            } else {
                emitMessage("「$group」为自动策略组，无法手动指定")
                return
            }
        }

        val seq = selectionSeq.incrementAndGet()
        pendingSelections[targetGroup] = seq
        val profileSeq = settingsRepo.profileRequest
        val activeId = settingsRepo.activeId.value
        val isGlobalMode = _coreState.value.mode == "global"
        val globalGroup = groups.firstOrNull { it.name == "GLOBAL" }
        val globalTarget = if (isGlobalMode && targetGroup != "GLOBAL" && globalGroup != null) {
            targetNode.takeIf { it in globalGroup.nodes }
                ?: targetGroup.takeIf { it in globalGroup.nodes }
        } else {
            null
        }

        // 离线选择需要在下次启动前可用。在线只预览，等待控制器确认后再写入。
        fun saveRequested() {
            settingsRepo.saveSelection(activeId, targetGroup, targetNode)
            if (globalTarget != null && seq == selectionSeq.get()) {
                settingsRepo.saveSelection(activeId, "GLOBAL", globalTarget)
            }
        }
        val offline = !_coreState.value.coreRunning
        if (offline) saveRequested()
        _proxiesState.update { st ->
            st.copy(groups = st.groups.map { g ->
                when {
                    g.name == targetGroup -> g.copy(now = targetNode)
                    globalTarget != null && g.name == "GLOBAL" -> g.copy(now = globalTarget)
                    else -> g
                }
            })
        }

        fun current() = pendingSelections[targetGroup] == seq && settingsRepo.profileRequest == profileSeq &&
            settingsRepo.activeId.value == activeId

        scope.launch {
            try {
                // 先合并同一组的连续点击，再串行修改内核；不同策略组各自保留选择。
                delay(100)
                if (!current()) return@launch
                val affected = setOfNotNull(targetGroup, globalTarget?.let { "GLOBAL" })
                val oldIds = if (_coreState.value.coreRunning) api.proxyConnectionIds(affected) else emptySet()
                val ok = engineMutex.withLock {
                    if (!current()) return@launch
                    if (!_coreState.value.coreRunning && !activeRuntime.status()) {
                        synchronized(this@CoreRepository) {
                            if (!offline && current()) saveRequested()
                        }
                        emitMessage("已选择：$targetNode（开启代理后生效）")
                        return@launch
                    }
                    fun selectAndSave(groupName: String, nodeName: String): Boolean {
                        if (!api.select(groupName, nodeName)) return false
                        synchronized(this@CoreRepository) {
                            if (!current() || (groupName == "GLOBAL" && seq != selectionSeq.get())) return false
                            settingsRepo.saveSelection(activeId, groupName, nodeName)
                        }
                        return true
                    }
                    val selected = selectAndSave(targetGroup, targetNode)
                    if (selected && globalTarget != null && seq == selectionSeq.get()) {
                        selectAndSave("GLOBAL", globalTarget)
                    } else selected
                }
                if (!current()) return@launch
                if (ok) closeOldProxyConnections(oldIds)
                if (seq != selectionSeq.get()) return@launch
                lastIpNodeKey = ""
                checkOutboundIp(delayMs = 40L, reset = true)
                delay(60)
                if (!current()) return@launch
                val live = refreshProxies(expectedSelectionSeq = seq, expectedProfileSeq = profileSeq)
                if (!current()) return@launch
                if (!ok) {
                    synchronized(this@CoreRepository) {
                        if (!current() || seq != selectionSeq.get()) return@launch
                        for (groupName in affected) {
                            val actual = live?.groups?.firstOrNull { it.name == groupName }
                            settingsRepo.rememberControllerSelection(activeId, actual)
                        }
                    }
                }
                emitMessage(if (ok) "已切换：$targetNode" else "切换失败：$targetNode")
            } finally {
                pendingSelections.remove(targetGroup, seq)
            }
        }
    }

    private fun closeOldProxyConnections(ids: Set<String>) {
        if (ids.isEmpty()) return
        scope.launch {
            ids.chunked(4).forEach { batch ->
                batch.map { id ->
                    async { connectionCleanupSlots.withPermit { api.closeConnection(id) } }
                }.awaitAll()
            }
        }
    }

    /** Returns the active main selector group name for third-party or generated configs. */
    fun activeMainGroupName(): String {
        val groups = _proxiesState.value.groups
        groups.firstOrNull { it.name == ConfigComposer.TARGET }?.let { return it.name }
        groups.firstOrNull { it.type == "Selector" && it.name != "GLOBAL" }?.let { return it.name }
        val active = settingsRepo.profile(settingsRepo.activeId.value)
        if (active != null && active.content.isNotBlank()) {
            ConfigComposer.mainTarget(active.content)?.let { return it }
        }
        return ConfigComposer.TARGET
    }

    fun speedTestAll() {
        speedTests.start { owner ->
            if (_proxiesState.value.groups.isEmpty()) refreshProxies()
            val group = _proxiesState.value.groups.firstOrNull { it.name == ConfigComposer.TARGET }
                ?: _proxiesState.value.groups.firstOrNull { it.type == "Selector" && it.name != "GLOBAL" }
            if (group == null) {
                emitMessage("还没有可测速的策略组，请先导入订阅")
                return@start
            }
            runSpeedTest(owner, group.name, autoSelectBest = true)
        }
    }

    fun speedTestGroup(groupName: String, autoSelectBest: Boolean = false) {
        speedTests.start { owner -> runSpeedTest(owner, groupName, autoSelectBest) }
    }

    /** Persist a custom rule and atomically validate/reload the composed config. */
    fun settingsSnapshot(): com.mihomo.tproxy.model.ProxySettings = settingsRepo.settings.value

    fun saveCustomRule(rule: com.mihomo.tproxy.model.EffectiveRule, onComplete: (Boolean) -> Unit = {}) {
        val s = settingsRepo.settings.value
        val line = rule.storageLine
        val top = s.customRulesTop.lineSequence().filter { it.isNotBlank() && it != line }.toList()
        val bottom = s.customRulesBottom.lineSequence().filter { it.isNotBlank() && it != line }.toList()
        val next = if (rule.position == com.mihomo.tproxy.model.CustomRulePosition.BOTTOM) {
            s.copy(customRulesTop = top.joinToString("\n"), customRulesBottom = (bottom + line).joinToString("\n"))
        } else {
            s.copy(customRulesTop = (listOf(line) + top).joinToString("\n"), customRulesBottom = bottom.joinToString("\n"))
        }
        applySettings(next, onComplete)
    }

    fun deleteCustomRule(rule: com.mihomo.tproxy.model.EffectiveRule, onComplete: (Boolean) -> Unit = {}) {
        val s = settingsRepo.settings.value
        val line = rule.storageLine
        val next = s.copy(
            customRulesTop = s.customRulesTop.lineSequence().filter { it.isNotBlank() && it != line }.toList().joinToString("\n"),
            customRulesBottom = s.customRulesBottom.lineSequence().filter { it.isNotBlank() && it != line }.toList().joinToString("\n")
        )
        applySettings(next, onComplete)
    }

    /**
     * Collects the facts that actually matter when the proxy "looks running but nothing works":
     * bound interface vs Android's uplink, leftover policy rules, foreign TUN devices, log size.
     */
    fun refreshDiagnostics() {
        scope.launch {
            _diagnosticsState.update { it.copy(loading = true) }
            val rt = activeRuntime
            val uplink = NetworkRecovery.currentUplinkInterface(app)
            val running = rt.status()
            val liveCfg = if (running) api.configs() else null
            val bound = liveCfg?.optString("interface-name").orEmpty()
            val curSettings = settingsRepo.settings.value
            val handoffOn = curSettings.notifyNetworkSwitch || curSettings.overlayNetworkSwitch
            val batteryRow = "后台电池策略" to if (BackgroundKeepAlive.isIgnoringBatteryOptimizations(app)) {
                "无限制（推荐）"
            } else {
                "受系统省电限制（建议设为无限制）"
            }
            val handoffRow = "切网提醒通道" to when {
                !handoffOn -> "已关闭"
                HandoffNotifier.canPostPromoted(app) && HandoffNotifier.hasPermission(app) ->
                    "自动适配 · 系统流体云 / 灵动岛"
                HandoffNotifier.canPostPromoted(app) ->
                    "待授予系统通知权限"
                BackgroundKeepAlive.canDrawOverlays(app) ->
                    "自动适配 · 跨应用悬浮胶囊"
                HandoffNotifier.hasPermission(app) ->
                    "系统轻通知（授予悬浮窗可升级顶部胶囊）"
                else -> "缺少通知 / 悬浮窗权限"
            }
            val rows = buildList {
                add("应用版本" to BuildConfig.VERSION_NAME)
                addAll(rt.extraDiagnosticRows(uplink, bound, liveCfg != null))
                add(batteryRow)
                add(handoffRow)
            }
            _diagnosticsState.update { DiagnosticsUiState(loading = false, rows = rows, loadedAt = System.currentTimeMillis()) }
        }
    }

    fun exportDiagnosticsReport(onReady: (String) -> Unit) {
        val s = _diagnosticsState.value
        val text = buildString {
            appendLine("FhClash 诊断报告")
            appendLine("生成时间: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            s.rows.forEach { (k, v) -> appendLine("$k: $v") }
        }
        scope.launch {
            withContext(Dispatchers.Main) { onReady(text) }
        }
    }

    fun cancelSpeedTest() {
        if (!speedTests.active) return
        speedTests.cancel { _speedTestState.value = SpeedTestState() }
        emitMessage("已取消测速")
    }

    /**
     * Resolves a policy group into its real leaf nodes.
     *
     * mihomo's `/group/{name}/delay` recurses into nested groups (选择组 → 自动选择 → 地区组 …),
     * so one click used to re-test the same nodes several times over and could blow the whole
     * round's deadline. Walking the tree here lets us test each leaf exactly once and show
     * real progress.
     */
    internal fun leafNodesOf(groupName: String): List<String> {
        val groups = _proxiesState.value.groups.associateBy { it.name }
        val leaves = LinkedHashSet<String>()
        val guard = HashSet<String>()
        fun walk(name: String, depth: Int) {
            if (depth > 4 || !guard.add(name)) return
            val nested = groups[name]
            if (nested == null) {
                if (name.isNotBlank() && !ConfigComposer.isJunkNode(name)) leaves += name
            } else {
                nested.nodes.forEach { walk(it, depth + 1) }
            }
        }
        walk(groupName, 0)
        return leaves.filter { it != "DIRECT" && it != "REJECT" && it != "GLOBAL" }
    }

    /** Tests [groupName]'s leaf nodes in parallel (bounded), reporting progress as it goes. */
    private suspend fun runSpeedTest(owner: Job, groupName: String, autoSelectBest: Boolean) = coroutineScope {
        if (groupName.isBlank()) {
            emitMessage("请先选择要测速的策略组")
            return@coroutineScope
        }
        if (_proxiesState.value.groups.isEmpty()) refreshProxies()
        val selectionAtStart = selectionSeq.get()
        val initialTargets = leafNodesOf(groupName)
        speedTests.publish(owner) {
            _speedTestState.value = SpeedTestState(running = true, groupName = groupName, total = initialTargets.size)
        }
        val probePair = ensureSpeedTestApi()
        if (probePair == null) {
            speedTests.publish(owner) { _speedTestState.value = SpeedTestState() }
            return@coroutineScope
        }
        val (testApi, isProbe) = probePair
        if (isProbe) {
            testApi.proxies()?.optJSONObject("proxies")?.let { live ->
                val saved = settingsRepo.savedSelections(settingsRepo.activeId.value)
                val prevDelays = _proxiesState.value.nodes.associate { it.name to (it.delay to it.alive) }
                val synced = parseControllerProxiesJson(live, overrideSelections = saved, fallbackDelays = prevDelays)
                if (synced.nodes.size > _proxiesState.value.nodes.size || _proxiesState.value.nodes.isEmpty()) {
                    speedTests.publish(owner) { _proxiesState.value = synced }
                }
            }
        }
        val targets = leafNodesOf(groupName)
        if (targets.isEmpty()) {
            speedTests.publish(owner) { _speedTestState.value = SpeedTestState() }
            if (isProbe) scheduleProbeIdleShutdown()
            emitMessage("策略组「$groupName」里没有可测速的节点")
            return@coroutineScope
        }
        speedTests.publish(owner) {
            _speedTestState.value = SpeedTestState(running = true, groupName = groupName, total = targets.size)
        }
        val delays = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val pendingNodeUpdates = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val bestLock = Any()
        var doneCount = 0
        var fastestNode = ""
        var fastestDelay = 0
        val semaphore = Semaphore(SPEED_TEST_CONCURRENCY)
        val startedAt = System.currentTimeMillis()

        fun flushPendingNodes() {
            if (pendingNodeUpdates.isEmpty()) return
            val batch = HashMap<String, Int>()
            val it = pendingNodeUpdates.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                batch[entry.key] = entry.value
                it.remove()
            }
            if (batch.isEmpty()) return
            speedTests.publish(owner) {
                _proxiesState.update { st ->
                    st.copy(nodes = st.nodes.map { n ->
                        val d = batch[n.name]
                        if (d != null) n.copy(delay = d, alive = d > 0) else n
                    })
                }
            }
        }

        val flusher = launch {
            while (isActive) {
                delay(150L)
                flushPendingNodes()
            }
        }
        try {
            targets.map { node ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val ms = testApi.delay(node, timeoutMs = SPEED_TEST_TIMEOUT_MS)
                        if (!owner.isActive) return@withPermit
                        if (ms > 0) delays[node] = ms
                        pendingNodeUpdates[node] = if (ms > 0) ms else 0
                        val progress = synchronized(bestLock) {
                            doneCount++
                            if (ms > 0 && (fastestDelay == 0 || ms < fastestDelay)) {
                                fastestDelay = ms
                                fastestNode = node
                            }
                            Triple(doneCount, fastestNode, fastestDelay)
                        }
                        speedTests.publish(owner) {
                            _speedTestState.update {
                                it.copy(
                                    done = progress.first,
                                    alive = delays.size,
                                    fastestNode = progress.second,
                                    fastestDelay = progress.third
                                )
                            }
                        }
                    }
                }
            }.awaitAll()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } finally {
            flusher.cancel()
            flushPendingNodes()
            if (isProbe) scheduleProbeIdleShutdown()
        }
        if (!isActive) return@coroutineScope
        val best = delays.minByOrNull { it.value }
        speedTests.publish(owner) {
            _speedTestState.value = SpeedTestState(
                running = false,
                groupName = groupName,
                done = targets.size,
                total = targets.size,
                alive = delays.size,
                fastestNode = best?.key.orEmpty(),
                fastestDelay = best?.value ?: 0
            )
        }
        val elapsedSec = ((System.currentTimeMillis() - startedAt) / 1000.0)
        if (best == null) {
            emitMessage("全部节点超时（${"%.1f".format(elapsedSec)}s），请检查订阅或网络")
            return@coroutineScope
        }
        if (autoSelectBest) {
            val oldIds = if (isProbe) emptySet() else api.proxyConnectionIds(setOf(groupName))
            val selected = engineMutex.withLock {
                if (!owner.isActive) return@coroutineScope
                if (selectionSeq.get() != selectionAtStart || pendingSelections.isNotEmpty()) {
                    emitMessage("测速完成，已保留手动选择的节点")
                    return@coroutineScope
                }
                selectBestInGroup(groupName, best.key, !isProbe, selectionAtStart, owner)
            }
            if (!owner.isActive) return@coroutineScope
            if (selected) {
                if (!isProbe) {
                    closeOldProxyConnections(oldIds)
                    lastIpNodeKey = ""
                    delay(120)
                    refreshProxies()
                    checkOutboundIp(delayMs = 100L)
                    emitMessage("已自动选择最快节点：${best.key} · ${best.value}ms")
                } else {
                    emitMessage("已选最快节点：${best.key} · ${best.value}ms（开启代理后生效）")
                }
            } else {
                emitMessage("测速完成：最快 ${best.key} · ${best.value}ms（当前策略组无法直接切换）")
            }
        } else {
            emitMessage("测速完成：${delays.size}/${targets.size} 可用 · 最快 ${best.value}ms")
        }
    }

    /** Selects [leafNode] directly in [groupName] or via its containing child group when nested. */
    private fun selectBestInGroup(
        groupName: String,
        leafNode: String,
        liveCore: Boolean,
        expectedSeq: Long,
        owner: Job
    ): Boolean {
        val activeId = settingsRepo.activeId.value
        val groups = _proxiesState.value.groups.associateBy { it.name }
        val group = groups[groupName]
        fun applyPair(g: String, n: String): Boolean {
            if (!owner.isActive || selectionSeq.get() != expectedSeq || (liveCore && !api.select(g, n))) return false
            synchronized(this@CoreRepository) {
                if (!owner.isActive || selectionSeq.get() != expectedSeq) return false
                settingsRepo.saveSelection(activeId, g, n)
                _proxiesState.update { st ->
                    st.copy(groups = st.groups.map { item -> if (item.name == g) item.copy(now = n) else item })
                }
            }
            return true
        }
        if (group == null) return applyPair(groupName, leafNode)
        if (leafNode in group.nodes) {
            return applyPair(groupName, leafNode)
        }
        for (member in group.nodes) {
            val child = groups[member] ?: continue
            if (leafNode in child.nodes) {
                return if (child.type == "Selector") {
                    applyPair(child.name, leafNode) && applyPair(groupName, child.name)
                } else {
                    applyPair(groupName, child.name)
                }
            }
        }
        return false
    }

    fun testSingleNode(nodeName: String) {
        if (nodeName.isBlank() || nodeName in _testingNodes.value) return
        scope.launch {
            _testingNodes.update { it + nodeName }
            var usedProbe = false
            try {
                val pair = ensureSpeedTestApi() ?: return@launch
                val testApi = pair.first
                usedProbe = pair.second
                val d = testApi.delay(nodeName, timeoutMs = 3000)
                _proxiesState.update { st ->
                    st.copy(nodes = st.nodes.map { n ->
                        if (n.name == nodeName) n.copy(delay = d, alive = d > 0) else n
                    })
                }
                if (d > 0) emitMessage("$nodeName · ${d}ms") else emitMessage("$nodeName 超时")
            } finally {
                _testingNodes.update { it - nodeName }
                if (usedProbe) scheduleProbeIdleShutdown()
            }
        }
    }

    fun refreshConnections() {
        val j = api.connections() ?: return
        val fallbackMem = if (j.optLong("memory", 0L) > 0L) 0L else {
            _connectionsState.value.memoryBytes.takeIf { it > 0L } ?: api.memoryInUseBytes()
        }
        _connectionsState.value = parseConnectionsSnapshot(j, fallbackMem)
    }

    fun closeConnection(id: String) {
        scope.launch {
            if (api.closeConnection(id)) {
                refreshConnections()
                emitMessage("已断开连接")
            }
        }
    }

    fun closeAllConnections() {
        scope.launch {
            if (api.closeAllConnections()) {
                refreshConnections()
                emitMessage("已断开全部活跃连接")
            }
        }
    }

    private fun currentIpCacheKey(useProxy: Boolean): String =
        if (!useProxy) {
            "direct"
        } else {
            "proxy|${_coreState.value.mode}|${resolveActiveLeafNode(_proxiesState.value.groups)}"
        }

    private fun clearOutboundIpCache() {
        outboundIpCache.clear()
    }

    fun checkOutboundIp(delayMs: Long = 0L, reset: Boolean = false, force: Boolean = false) {
        val (seq, useProxy, hit) = synchronized(ipCheckSeq) {
            val useProxy = _coreState.value.useProxyForIp
            val cacheKey = currentIpCacheKey(useProxy)
            val now = System.currentTimeMillis()
            val cached = if (!force) {
                outboundIpCache[cacheKey]?.takeIf { now - it.updatedAtMs < IP_CACHE_TTL_MS }
            } else {
                null
            }
            ipCheckJob?.cancel()
            val nextSeq = ipCheckSeq.incrementAndGet()
            if (cached != null) {
                lastIpProbeMs = now
                _outboundIpState.value = cached.state.copy(loading = false, enriching = false, error = "")
                Triple(nextSeq, useProxy, true)
            } else {
                _outboundIpState.update { current ->
                    if (reset || current.viaProxy != useProxy) {
                        OutboundIpState(loading = true, viaProxy = useProxy)
                    } else {
                        current.copy(loading = true, enriching = false, error = "")
                    }
                }
                Triple(nextSeq, useProxy, false)
            }
        }
        if (hit) return

        val job = scope.launch(Dispatchers.IO) {
            if (delayMs > 0L) delay(delayMs)
            if (seq != ipCheckSeq.get()) return@launch
            val proxy = if (useProxy) {
                Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 7890))
            } else {
                Proxy.NO_PROXY
            }
            val result = OutboundIpProber.probe(
                proxy = proxy,
                viaProxy = useProxy,
                onPartial = { partial ->
                    synchronized(ipCheckSeq) {
                        if (seq == ipCheckSeq.get()) {
                            _outboundIpState.value = partial
                        }
                    }
                }
            )
            synchronized(ipCheckSeq) {
                if (seq != ipCheckSeq.get()) return@launch
                val now = System.currentTimeMillis()
                lastIpProbeMs = now
                _outboundIpState.value = result
                if (result.ip.isNotBlank() && result.error.isBlank()) {
                    outboundIpCache[currentIpCacheKey(useProxy)] = CachedOutboundIp(result, now)
                }
            }
        }
        synchronized(ipCheckSeq) {
            if (seq == ipCheckSeq.get()) {
                ipCheckJob = job
            } else {
                job.cancel()
            }
        }
    }

    fun testPlatforms() {
        scope.launch {
            if (!_coreState.value.coreRunning) {
                emitMessage("请先开启代理再检测")
                return@launch
            }
            _platformsState.value = platformTargets.map {
                PlatformResult(it.name, it.iconKey, hostOf(it.url), "testing")
            }
            val jobs = platformTargets.map { t ->
                scope.launch {
                    val start = System.currentTimeMillis()
                    var ok = false
                    try {
                        val url = URL(t.url)
                        val conn = (if (t.direct) {
                            url.openConnection()
                        } else {
                            url.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 7890)))
                        }) as HttpURLConnection
                        conn.connectTimeout = 6000
                        conn.readTimeout = 8000
                        conn.instanceFollowRedirects = false
                        conn.requestMethod = "GET"
                        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
                        val code = conn.responseCode
                        conn.disconnect()
                        ok = code in 200..499
                    } catch (_: Exception) {
                        ok = false
                    }
                    val ms = System.currentTimeMillis() - start
                    _platformsState.update { list ->
                        list.map { r ->
                            if (r.name == t.name) r.copy(state = if (ok) "ok" else "fail", ms = ms) else r
                        }
                    }
                }
            }
            jobs.forEach { it.join() }
            val okCount = _platformsState.value.count { it.state == "ok" }
            emitMessage("检测完成：$okCount/${platformTargets.size} 可用")
        }
    }

    private fun hostOf(url: String): String = runCatching { URL(url).host }.getOrDefault(url)

    fun checkCoreUpdate() {
        scope.launch {
            if (!activeRuntime.supportsInAppCoreUpdate()) {
                emitMessage("系统 VPN 模式使用应用内置内核（${activeRuntime.bundledVersion()}），随应用升级自动更新")
                return@launch
            }
            val running = _coreState.value.coreRunning
            emitMessage("正在检查更新…")
            val rel = CoreUpdater.check(running)
            if (rel == null) {
                emitMessage("未能获取完整的内核版本和校验信息，请稍后重试")
                return@launch
            }
            val current = core.binaryVersion() ?: core.installedVersion().ifBlank { core.bundledVersion() }
            if (CoreUpdater.isNewer(rel.version, current)) {
                _updateState.update {
                    it.copy(
                        coreUpdateVersion = rel.version,
                        coreUpdateUrl = rel.url,
                        coreUpdateSize = rel.size,
                        coreUpdateSha256 = rel.sha256
                    )
                }
                emitMessage("发现新内核 ${rel.version}")
            } else {
                _updateState.update { it.copy(coreUpdateVersion = "", coreUpdateUrl = "", coreUpdateSize = 0L, coreUpdateSha256 = "") }
                emitMessage("已是最新版本 $current")
            }
        }
    }

    private suspend fun stopEngineAndWait(): Boolean {
        core.stop()
        repeat(30) {
            if (!core.status()) return true
            delay(100)
        }
        return !core.status()
    }

    fun updateCore() {
        if (!activeRuntime.supportsInAppCoreUpdate()) {
            emitMessage("系统 VPN 模式内置内核随应用升级更新")
            return
        }
        // 从同一次检查中读取版本、地址、长度和摘要，避免并发检查时混用。
        val release = _updateState.value
        val url = release.coreUpdateUrl
        val version = release.coreUpdateVersion
        if (url.isBlank() || version.isBlank() || release.coreUpdateSha256.isBlank()) return
        scope.launch {
            if (!updateMutex.tryLock()) return@launch
            try {
                if (_updateState.value.coreUpdateVersion != version) return@launch
                _updateState.update { it.copy(updatingCore = true, coreUpdateProgress = 0) }
                val gzFile = core.createUpdateStagingFile()
                try {
                    val downloaded = CoreUpdater.downloadToFile(
                        url = url,
                        dest = gzFile,
                        useProxy = _coreState.value.coreRunning,
                        expectedSize = release.coreUpdateSize,
                        expectedSha256 = release.coreUpdateSha256,
                        onProgress = { p -> _updateState.update { it.copy(coreUpdateProgress = p) } }
                    )
                    if (!downloaded) {
                        emitMessage("内核下载或校验失败，已保留原内核，请稍后重试")
                        return@launch
                    }
                    // 仅安装和回滚需要独占内核。下载期间用户可以随时启停代理。
                    engineMutex.withLock {
                        if (_updateState.value.coreUpdateSha256 != release.coreUpdateSha256) return@withLock
                        val wasRunning = core.status()
                        if (wasRunning && settingsRepo.paused.value) {
                            emitMessage("代理已暂停，请恢复或关闭代理后再更新内核")
                            return@withLock
                        }
                        if (!wasRunning) cancelOfflineProbeLocked()
                        emitMessage("正在安装 $version")
                        if (!core.installBinaryGzFile(gzFile, version)) {
                            emitMessage("安装失败（校验或写入内核失败）")
                            return@withLock
                        }
                        if (!wasRunning) {
                            _coreState.update { it.copy(version = version.removePrefix("v")) }
                            finishCoreUpdate(version)
                            return@withLock
                        }
                        expectingStop = true
                        val stopped = try { stopEngineAndWait() } finally { expectingStop = false }
                        if (!stopped) {
                            if (core.restoreBackup()) {
                                emitMessage("旧内核未能停止，已恢复原内核；本次更新未生效")
                            } else {
                                emitMessage("旧内核未能停止，恢复原内核文件失败，请在设置中检查内核")
                            }
                            return@withLock
                        }
                        val expected = version.removePrefix("v")
                        if (startEngineLocked(upgradeBundle = false) && core.binaryVersion() == expected) {
                            core.clearBackup()
                            finishCoreUpdate(version)
                        } else if (core.restoreBackup()) {
                            emitMessage("新内核启动失败，正在回滚…")
                            expectingStop = true
                            val rollbackStopped = try { stopEngineAndWait() } finally { expectingStop = false }
                            if (rollbackStopped && startEngineLocked(upgradeBundle = false)) {
                                emitMessage("已回滚到上一个可用内核")
                            } else {
                                emitMessage("回滚后仍启动失败，请在设置里重新安装内核")
                            }
                        } else {
                            emitMessage("新内核启动失败，备份不可用或恢复失败，请查看日志")
                        }
                    }
                } finally {
                    gzFile.delete()
                }
            } finally {
                _updateState.update { it.copy(updatingCore = false) }
                updateMutex.unlock()
            }
        }
    }

    private fun finishCoreUpdate(version: String) {
        _updateState.update {
            it.copy(coreUpdateVersion = "", coreUpdateUrl = "", coreUpdateSize = 0L, coreUpdateSha256 = "")
        }
        emitMessage("内核已更新到 $version")
    }

    fun checkAppUpdate() {
        // GitHub allows 60 anonymous API calls/hour and the proxy path can be slow; reuse a
        // recent answer instead of hammering the endpoint on every settings visit.
        val cached = lastAppUpdateCheck
        if (cached != null && System.currentTimeMillis() - cached.first < APP_UPDATE_TTL_MS &&
            _updateState.value.appUpdateVersion == cached.second
        ) {
            emitMessage(
                if (cached.second.isBlank()) "已是最新版本 v${BuildConfig.VERSION_NAME}"
                else "发现新版本 v${cached.second}（缓存结果）"
            )
            return
        }
        emitMessage("正在检查更新…")
        scope.launch {
            val current = BuildConfig.VERSION_NAME
            val rel = CoreUpdater.latestRelease("fungers/tunclash", true)
                ?: CoreUpdater.latestRelease("fungers/tunclash", false)
            if (rel != null) {
                val latest = rel.tag.trim().removePrefix("v")
                val hasNewer = CoreUpdater.isNewer(latest, current)
                lastAppUpdateCheck = System.currentTimeMillis() to if (hasNewer) latest else ""
                if (!hasNewer) {
                    _updateState.update {
                        it.copy(appUpdateChecked = true, appUpdateLatest = current, appUpdateVersion = "", appUpdateError = "")
                    }
                    emitMessage("已是最新版本 v$current")
                } else {
                    _updateState.update {
                        it.copy(
                            appUpdateChecked = true,
                            appUpdateLatest = "",
                            appUpdateVersion = latest,
                            appUpdateNotes = rel.notes,
                            appUpdateUrl = rel.apkUrl,
                            appUpdateError = ""
                        )
                    }
                }
                return@launch
            }
            val tag = CoreUpdater.tagFromRedirect("fungers/tunclash", true)
                ?: CoreUpdater.tagFromRedirect("fungers/tunclash", false)
            if (tag != null) {
                val latest = tag.trim().removePrefix("v")
                val hasNewer = CoreUpdater.isNewer(latest, current)
                lastAppUpdateCheck = System.currentTimeMillis() to if (hasNewer) latest else ""
                if (!hasNewer) {
                    _updateState.update {
                        it.copy(appUpdateChecked = true, appUpdateLatest = current, appUpdateVersion = "", appUpdateError = "")
                    }
                    emitMessage("已是最新版本 v$current")
                } else {
                    _updateState.update {
                        it.copy(
                            appUpdateChecked = true,
                            appUpdateLatest = "",
                            appUpdateVersion = latest,
                            appUpdateNotes = "",
                            appUpdateUrl = "",
                            appUpdateError = ""
                        )
                    }
                }
            } else {
                _updateState.update { it.copy(appUpdateChecked = true, appUpdateError = "检查失败，请检查网络") }
                emitMessage("检查更新失败，请检查网络后重试")
            }
        }
    }

    fun dismissAppUpdate() {
        _updateState.update { it.copy(appUpdateVersion = "") }
    }

    private fun startStreams() {
        if (!isForeground) return
        if (_coreState.value.coreRunning && trafficJob?.isActive != true) {
            trafficJob = scope.launch {
                while (isActive && isForeground) {
                    if (api.version() != null) {
                        api.stream("/traffic") { line ->
                            if (!isForeground) return@stream false
                            runCatching {
                                val o = JSONObject(line)
                                val up = o.optLong("up", 0)
                                val down = o.optLong("down", 0)
                                val sample = TrafficSample(up = up, down = down)
                                _trafficState.update {
                                    val nextHistory = (it.history + sample).takeLast(40)
                                    it.copy(
                                        upSpeed = up,
                                        downSpeed = down,
                                        upTotal = it.upTotal + up,
                                        downTotal = it.downTotal + down,
                                        history = nextHistory
                                    )
                                }
                                val now = System.currentTimeMillis()
                                if (now - lastTrafficPersistMs >= 15_000L) {
                                    persistTrafficNow()
                                }
                            }
                            isForeground
                        }
                    }
                    delay(1500)
                }
            }
        }
        if (logJob?.isActive != true) {
            logJob = scope.launch {
                _logsState.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { visible ->
                    if (visible) {
                        _coreState.map { it.coreRunning }.distinctUntilChanged().collectLatest { running ->
                            loadLogHistory()
                            if (running) collectLogs()
                        }
                    }
                }
            }
        }
    }

    private suspend fun loadLogHistory() {
        synchronized(logBufferLock) { if (logsCleared) return }
        val lines = activeRuntime.tailLog()
        if (lines.isEmpty() || !kotlinx.coroutines.currentCoroutineContext().isActive) return
        synchronized(logBufferLock) {
            if (logsCleared) return
            logRingBuffer.clear()
            logRingBuffer.addAll(lines)
            logDirty = false
            _logsState.value = lines
        }
    }

    private suspend fun collectLogs() = kotlinx.coroutines.coroutineScope {
        launch {
            while (isActive && isForeground) {
                delay(150)
                if (logDirty) {
                    synchronized(logBufferLock) {
                        logDirty = false
                        _logsState.value = logRingBuffer.toList()
                    }
                }
            }
        }
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        while (isActive && isForeground) {
            if (api.version() != null) {
                api.stream("/logs?level=" + settingsRepo.settings.value.logLevel) { line ->
                    if (!isForeground) return@stream false
                    runCatching {
                        val o = JSONObject(line)
                        val payload = o.optString("payload")
                        val level = o.optString("type", "info").lowercase(Locale.US)
                        if (payload.isNotBlank()) {
                            val entry = "${timeFmt.format(Date())}|$level|$payload"
                            synchronized(logBufferLock) {
                                if (logRingBuffer.size >= 400) logRingBuffer.removeFirst()
                                logRingBuffer.addLast(entry)
                                logDirty = true
                            }
                        }
                    }
                    isForeground
                }
            }
            delay(1500)
        }
    }

    fun clearLogs() {
        synchronized(logBufferLock) {
            logRingBuffer.clear()
            logsCleared = true
            logDirty = false
            _logsState.value = emptyList()
        }
    }
}
