package com.mihomo.tproxy.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.content.ContextCompat
import com.mihomo.tproxy.MainActivity
import com.mihomo.tproxy.QuickTileService
import com.mihomo.tproxy.R
import com.mihomo.tproxy.appContainer
import com.mihomo.tproxy.model.ProxySettings
import com.mihomo.tproxy.vpn.bridge.vpncore.TunCallback
import com.mihomo.tproxy.vpn.bridge.vpncore.Vpncore
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Android VpnService hosting the embedded Mihomo TUN listener for non-root devices.
 * Runs in-process so it shares CoreRepository state without AIDL complexity, matching
 * FlClash v0.9.5's single-process foreground VpnService design.
 */
class FhVpnService : VpnService() {

    private val tunLock = Any()
    private val uidPackageCache = ConcurrentHashMap<Int, String>()
    private val connectivity by lazy {
        getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }

    @Volatile
    private var tunInterface: ParcelFileDescriptor? = null

    @Volatile
    private var lastNotifKey = ""

    private val tunCallback = object : TunCallback {
        override fun protect(fd: Int): Boolean = this@FhVpnService.protect(fd)

        override fun resolveUid(protocol: Int, source: String, target: String): Int {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1
            val src = parseSocketAddress(source) ?: return -1
            val dst = parseSocketAddress(target) ?: return -1
            return runCatching {
                connectivity?.getConnectionOwnerUid(protocol, src, dst) ?: -1
            }.getOrDefault(-1)
        }

        override fun resolvePackage(uid: Int): String {
            uidPackageCache[uid]?.let { return it }
            val pkg = runCatching {
                packageManager.getPackagesForUid(uid)?.firstOrNull().orEmpty()
            }.getOrDefault("")
            uidPackageCache.putIfAbsent(uid, pkg)
            return pkg
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance.set(this)
        VpnNetworkObserver.start(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForegroundNotification("FhClash", "正在启动系统 VPN…", paused = false)
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndTeardown(notifyExternal = false)
                return START_NOT_STICKY
            }
            ACTION_USER_STOP -> {
                stopAndTeardown(notifyExternal = true)
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                onTogglePauseListener?.invoke()
                return START_STICKY
            }
            ACTION_START -> {
                val req = pendingStartRequest.getAndSet(null)
                if (req != null) {
                    Thread({
                        val err = startCoreAndTun(req)
                        if (err != null) {
                            stopAndTeardown(notifyExternal = false)
                            req.complete(Result.failure(IllegalStateException(err)))
                        } else {
                            refreshNotification(req.settings.mode, paused = false, nodeName = "")
                            QuickTileService.requestRefresh(this@FhVpnService)
                            req.complete(Result.success(Unit))
                        }
                    }, "FhVpnService-start").start()
                } else if (!Vpncore.isTunRunning()) {
                    // Service restarted without an explicit start request; ask repo to restore.
                    runCatching { applicationContext.appContainer.coreRepo.startProxy() }
                }
                return START_STICKY
            }
            else -> {
                // Triggered by Android Always-on VPN.
                if (!Vpncore.isTunRunning()) {
                    runCatching { applicationContext.appContainer.coreRepo.startProxy() }
                }
                return START_STICKY
            }
        }
    }

    override fun onRevoke() {
        Log.w(TAG, "VPN permission revoked by system or another VPN app")
        stopAndTeardown(notifyExternal = true)
        super.onRevoke()
    }

    override fun onLowMemory() {
        runCatching { Vpncore.forceGC() }
        super.onLowMemory()
    }

    override fun onTrimMemory(level: Int) {
        if (level >= TRIM_MEMORY_BACKGROUND) {
            runCatching { Vpncore.forceGC() }
        }
        super.onTrimMemory(level)
    }

    override fun onDestroy() {
        activeInstance.compareAndSet(this, null)
        synchronized(tunLock) {
            teardownTunLocked()
        }
        QuickTileService.requestRefresh(this)
        super.onDestroy()
    }

    private fun startCoreAndTun(req: StartRequest): String? {
        val initErr = runCatching { Vpncore.init(req.homeDir, Build.VERSION.SDK_INT) }
            .getOrElse { return "初始化 VPN 内核失败：${it.message}" }
        if (initErr.isNotBlank()) return "初始化 VPN 内核失败：$initErr"

        val startErr = runCatching { Vpncore.startCore(req.homeDir, req.configPath, req.logPath) }
            .getOrElse { return "启动内核失败：${it.message}" }
        if (startErr.isNotBlank()) return "启动内核失败：$startErr"

        val tunErr = attachTun(req.settings)
        if (tunErr != null) {
            runCatching { Vpncore.stopCore() }
            return tunErr
        }
        return null
    }

    internal fun rebuildTun(settings: ProxySettings): Boolean {
        val err = attachTun(settings)
        if (err != null) {
            Log.e(TAG, "Failed to rebuild TUN: $err")
            return false
        }
        return true
    }

    internal fun refreshNotification(mode: String, paused: Boolean, nodeName: String) {
        val title = formatNotificationTitle(mode, paused)
        val body = formatNotificationBody(mode, paused, nodeName)
        val key = "$title|$body|$paused"
        if (key == lastNotifKey) return
        lastNotifKey = key
        updateForegroundNotification(title, body, paused)
    }

    private fun attachTun(settings: ProxySettings): String? = synchronized(tunLock) {
        val preferredStack = normalizeVpnStack(settings.tunStack)
        val firstErr = attachTunWithStackLocked(settings, preferredStack)
        if (firstErr == null || preferredStack == "gvisor") {
            return firstErr
        }
        // Fallback to gvisor automatically when a device rejects system/mixed TUN stack in VPN mode.
        Log.w(TAG, "TUN stack '$preferredStack' failed ($firstErr); falling back to gvisor")
        return attachTunWithStackLocked(settings, "gvisor")
    }

    private fun attachTunWithStackLocked(settings: ProxySettings, stack: String): String? {
        teardownTunLocked()

        val plan = VpnAccessControl.buildPlan(settings, packageName)
        val mtu = settings.mtu.coerceIn(1280, 9000)
        var ipv6Added = false

        val pfd = try {
            Builder().apply {
                setSession("FhClash")
                setMtu(mtu)
                setBlocking(false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setMetered(false)
                }
                allowBypass()

                addAddress(IPV4_ADDRESS, IPV4_PREFIX)
                addRoute(NET_ANY_V4, 0)
                addDnsServer(IPV4_DNS)

                // On Android 13+, exclude LAN/private subnets natively so casting (DLNA/AirPlay),
                // local NAS, and router admin panels bypass the VPN tunnel with zero latency.
                // Never exclude 198.18.0.0/15 (Fake-IP & virtual DNS).
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    LOCAL_BYPASS_CIDRS_V4.forEach { (addr, prefix) ->
                        runCatching { excludeRoute(IpPrefix(InetAddress.getByName(addr), prefix)) }
                    }
                }

                // Keep IPv6 tunnel bound so IP-CIDR6,::/0,REJECT prevents leaks when IPv6 is off,
                // mirroring Root TUN behavior while never touching carrier IMS/VoLTE interfaces.
                try {
                    addAddress(IPV6_ADDRESS, IPV6_PREFIX)
                    addRoute(NET_ANY_V6, 0)
                    addDnsServer(IPV6_DNS)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        LOCAL_BYPASS_CIDRS_V6.forEach { (addr, prefix) ->
                            runCatching { excludeRoute(IpPrefix(InetAddress.getByName(addr), prefix)) }
                        }
                    }
                    ipv6Added = true
                } catch (e: Exception) {
                    Log.w(TAG, "IPv6 VPN address unsupported on this device: ${e.message}")
                }

                plan.allowedPackages.forEach { pkg ->
                    try {
                        addAllowedApplication(pkg)
                    } catch (_: PackageManager.NameNotFoundException) {
                        Log.w(TAG, "Skipped uninstalled allowed package: $pkg")
                    }
                }
                plan.disallowedPackages.forEach { pkg ->
                    try {
                        addDisallowedApplication(pkg)
                    } catch (_: PackageManager.NameNotFoundException) {
                        Log.w(TAG, "Skipped uninstalled disallowed package: $pkg")
                    }
                }

                val openApp = PendingIntent.getActivity(
                    this@FhVpnService,
                    0,
                    Intent(this@FhVpnService, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                setConfigureIntent(openApp)
            }.establish()
        } catch (e: Exception) {
            return "建立系统 VPN 通道失败：${e.message}"
        } ?: return "系统拒绝建立 VPN 通道，请重新授权"

        val detachedFd = pfd.detachFd()
        val addressCsv = buildString {
            append("$IPV4_ADDRESS/$IPV4_PREFIX")
            if (ipv6Added) {
                append(",$IPV6_ADDRESS/$IPV6_PREFIX")
            }
        }
        val started = runCatching {
            Vpncore.startTun(detachedFd, tunCallback, stack, addressCsv, NET_ANY_V4, mtu)
        }.getOrDefault(false)

        if (!started) {
            return "Mihomo 无法接管 VPN 虚拟网卡"
        }
        tunInterface = null
        return null
    }

    private fun teardownTunLocked() {
        runCatching { Vpncore.stopTun() }
        runCatching { tunInterface?.close() }
        tunInterface = null
    }

    private fun stopAndTeardown(notifyExternal: Boolean) {
        synchronized(tunLock) {
            teardownTunLocked()
        }
        runCatching { Vpncore.stopCore() }
        lastNotifKey = ""
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        QuickTileService.requestRefresh(this)
        if (notifyExternal) {
            onExternalStopListener?.invoke()
        }
    }

    private fun ensureForegroundNotification(title: String, body: String, paused: Boolean) {
        ensureNotificationChannel()
        val notif = buildNotification(title, body, paused)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateForegroundNotification(title: String, body: String, paused: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureNotificationChannel()
        runCatching { nm.notify(NOTIF_ID, buildNotification(title, body, paused)) }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "VPN 运行状态",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "系统 VPN 代理运行时常驻通知，保持后台连接不被系统回收"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(title: String, body: String, paused: Boolean): Notification {
        val openPi = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pausePi = PendingIntent.getService(
            this,
            12,
            Intent(this, FhVpnService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this,
            11,
            Intent(this, FhVpnService::class.java).setAction(ACTION_USER_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, if (paused) "恢复代理" else "暂停", pausePi).build())
            .addAction(Notification.Action.Builder(null, "断开", stopPi).build())
            .build()
    }

    private class StartRequest(
        val homeDir: String,
        val configPath: String,
        val logPath: String,
        val settings: ProxySettings
    ) {
        private val latch = CountDownLatch(1)
        @Volatile
        private var outcome: Result<Unit> = Result.failure(IllegalStateException("VPN 启动超时"))

        fun complete(result: Result<Unit>) {
            outcome = result
            latch.countDown()
        }

        fun await(timeoutMs: Long): Result<Unit> {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            return outcome
        }
    }

    companion object {
        private const val TAG = "FhVpnService"
        private const val CHANNEL_ID = "vpn_service_status"
        private const val NOTIF_ID = 1041

        private const val ACTION_START = "com.mihomo.tproxy.vpn.ACTION_START"
        private const val ACTION_STOP = "com.mihomo.tproxy.vpn.ACTION_STOP"
        private const val ACTION_USER_STOP = "com.mihomo.tproxy.vpn.ACTION_USER_STOP"
        private const val ACTION_TOGGLE_PAUSE = "com.mihomo.tproxy.vpn.ACTION_TOGGLE_PAUSE"

        // Matches mihomo's fake-ip pool (198.18.0.1/16) and FlClash v0.9.5 defaults.
        private const val IPV4_ADDRESS = "198.18.0.1"
        private const val IPV4_PREFIX = 30
        private const val IPV4_DNS = "198.18.0.2"
        private const val IPV6_ADDRESS = "fdfe:dcba:9876::1"
        private const val IPV6_PREFIX = 126
        private const val IPV6_DNS = "fdfe:dcba:9876::2"
        private const val NET_ANY_V4 = "0.0.0.0"
        private const val NET_ANY_V6 = "::"

        internal val LOCAL_BYPASS_CIDRS_V4: List<Pair<String, Int>> = listOf(
            "10.0.0.0" to 8,
            "100.64.0.0" to 10,
            "127.0.0.0" to 8,
            "169.254.0.0" to 16,
            "172.16.0.0" to 12,
            "192.168.0.0" to 16,
            "224.0.0.0" to 4,
            "255.255.255.255" to 32
        )

        internal val LOCAL_BYPASS_CIDRS_V6: List<Pair<String, Int>> = listOf(
            "fc00::" to 7,
            "fe80::" to 10,
            "ff00::" to 8
        )

        private val activeInstance = AtomicReference<FhVpnService?>(null)
        private val pendingStartRequest = AtomicReference<StartRequest?>(null)

        @Volatile
        var onExternalStopListener: (() -> Unit)? = null

        @Volatile
        var onTogglePauseListener: (() -> Unit)? = null

        internal fun formatNotificationTitle(mode: String, paused: Boolean): String {
            if (paused) return "FhClash · 已暂停（直连）"
            val label = when (mode.lowercase()) {
                "global" -> "全局代理"
                "direct" -> "全局直连"
                else -> "规则模式"
            }
            return "FhClash · $label"
        }

        internal fun formatNotificationBody(mode: String, paused: Boolean, nodeName: String): String {
            if (paused) return "已临时直连，点击“恢复代理”继续"
            if (mode.equals("direct", ignoreCase = true)) return "当前全部流量直连"
            val clean = nodeName.trim()
            return if (clean.isNotBlank() && !clean.equals("DIRECT", ignoreCase = true)) {
                "当前节点：$clean"
            } else {
                "系统 VPN 运行中"
            }
        }

        internal fun normalizeVpnStack(raw: String): String = when (raw.trim().lowercase()) {
            "gvisor", "mixed", "system" -> raw.trim().lowercase()
            else -> "gvisor"
        }

        internal fun parseSocketAddress(raw: String): InetSocketAddress? {
            val s = raw.trim()
            if (s.isEmpty()) return null
            return runCatching {
                if (s.startsWith("[")) {
                    val end = s.indexOf(']')
                    if (end <= 1 || end + 2 > s.length || s[end + 1] != ':') return null
                    val host = s.substring(1, end)
                    val port = s.substring(end + 2).toInt()
                    InetSocketAddress(host, port)
                } else {
                    val idx = s.lastIndexOf(':')
                    if (idx <= 0 || idx + 1 >= s.length) return null
                    val host = s.substring(0, idx)
                    val port = s.substring(idx + 1).toInt()
                    InetSocketAddress(host, port)
                }
            }.getOrNull()
        }

        fun updateRuntimeStatus(mode: String, paused: Boolean, nodeName: String) {
            activeInstance.get()?.refreshNotification(mode, paused, nodeName)
        }

        fun startAndWait(
            ctx: Context,
            homeDir: String,
            configPath: String,
            logPath: String,
            settings: ProxySettings,
            timeoutMs: Long = 15_000L
        ): Result<Unit> {
            val req = StartRequest(homeDir, configPath, logPath, settings)
            pendingStartRequest.set(req)
            val intent = Intent(ctx, FhVpnService::class.java).setAction(ACTION_START)
            try {
                ContextCompat.startForegroundService(ctx, intent)
            } catch (e: Exception) {
                pendingStartRequest.compareAndSet(req, null)
                return Result.failure(IllegalStateException("无法拉起系统 VPN 服务：${e.message}"))
            }
            return req.await(timeoutMs)
        }

        fun rebuildActiveTun(settings: ProxySettings): Boolean {
            val service = activeInstance.get() ?: return false
            return service.rebuildTun(settings)
        }

        fun stop(ctx: Context) {
            pendingStartRequest.set(null)
            val service = activeInstance.get()
            if (service != null) {
                service.stopAndTeardown(notifyExternal = false)
            } else {
                runCatching { Vpncore.stopCore() }
                runCatching { ctx.stopService(Intent(ctx, FhVpnService::class.java)) }
            }
        }
    }
}
