package com.mihomo.tproxy.data

import android.os.Build
import com.mihomo.tproxy.model.CloudSyncAccount
import com.mihomo.tproxy.model.CloudSyncUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates cloud authentication, automatic upload on local edits, automatic foreground pull
 * when another device updates the cloud, and manual upload/download actions.
 */
class CloudSyncRepository(
    private val settingsRepo: SettingsRepository,
    private val coreRepo: CoreRepository,
    private val api: CloudSyncApi = CloudSyncApi(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val syncMutex = Mutex()
    private var autoUploadJob: Job? = null
    @Volatile private var lastForegroundCheckMs = 0L

    private val _uiState = MutableStateFlow(toUiState(settingsRepo.cloudAccount.value))
    val uiState: StateFlow<CloudSyncUiState> = _uiState.asStateFlow()

    init {
        // Mirror persisted account changes into UI state.
        scope.launch {
            settingsRepo.cloudAccount.collect { acc ->
                _uiState.update { cur ->
                    toUiState(acc).copy(syncing = cur.syncing, lastError = cur.lastError)
                }
            }
        }
        // Debounced automatic upload whenever the user adds/edits/deletes profiles or synced settings locally.
        scope.launch {
            settingsRepo.localChangeSignal.drop(1).collect {
                val acc = settingsRepo.cloudAccount.value
                if (!acc.isLoggedIn || !acc.autoSync) return@collect
                autoUploadJob?.cancel()
                autoUploadJob = scope.launch {
                    delay(AUTO_UPLOAD_DEBOUNCE_MS)
                    syncInternal(mode = SyncMode.SMART_MERGE, silent = true)
                }
            }
        }
    }

    fun deviceDisplayName(): String {
        val brand = Build.BRAND.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return when {
            brand.isBlank() && model.isBlank() -> "Android 设备"
            model.startsWith(brand, ignoreCase = true) -> model
            else -> "$brand $model".trim()
        }
    }

    fun setAutoSync(enabled: Boolean) {
        settingsRepo.updateCloudAccount { it.copy(autoSync = enabled) }
        coreRepo.emitMessage(if (enabled) "已开启自动云同步" else "已关闭自动云同步（仍可手动同步）")
    }

    fun login(
        serverUrl: String,
        username: String,
        password: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val cleanUrl = serverUrl.trim().ifBlank { CloudSyncAccount.DEFAULT_CLOUD_SERVER_URL }
        val cleanUser = username.trim()
        if (cleanUser.isBlank() || password.isBlank()) {
            onResult(false, "请输入用户名和密码")
            return
        }
        scope.launch {
            _uiState.update { it.copy(syncing = true, lastError = "") }
            try {
                val normalized = api.normalizeBaseUrl(cleanUrl)
                val deviceId = settingsRepo.cloudAccount.value.deviceId
                val res = api.login(normalized, cleanUser, password, deviceId, deviceDisplayName())
                settingsRepo.updateCloudAccount {
                    it.copy(
                        serverUrl = normalized,
                        token = res.token,
                        username = res.username,
                        role = res.role,
                        deviceId = res.deviceId,
                        lastRevision = 0L
                    )
                }
                val syncMsg = syncInternalLocked(mode = SyncMode.SMART_MERGE, silent = true)
                val msg = "登录成功（${res.username}）· $syncMsg"
                coreRepo.emitMessage(msg)
                launch(Dispatchers.Main) { onResult(true, msg) }
            } catch (e: Throwable) {
                val err = e.message?.takeIf { it.isNotBlank() } ?: "登录失败"
                _uiState.update { it.copy(syncing = false, lastError = err) }
                coreRepo.emitMessage(err)
                launch(Dispatchers.Main) { onResult(false, err) }
            }
        }
    }

    fun logout() {
        autoUploadJob?.cancel()
        scope.launch {
            val acc = settingsRepo.cloudAccount.value
            if (acc.isLoggedIn) {
                api.logout(acc.serverUrl, acc.token)
            }
            settingsRepo.updateCloudAccount {
                it.copy(
                    token = "",
                    username = "",
                    role = "user",
                    lastRevision = 0L,
                    lastSyncAt = 0L,
                    lastSyncDevice = ""
                )
            }
            _uiState.update { it.copy(syncing = false, lastError = "") }
            coreRepo.emitMessage("已退出云同步账号（本机节点已保留）")
        }
    }

    /** Called when App enters foreground: lightweight version check, pulls only if cloud is newer. */
    fun onAppForeground() {
        val acc = settingsRepo.cloudAccount.value
        if (!acc.isLoggedIn || !acc.autoSync) return
        val now = System.currentTimeMillis()
        if (now - lastForegroundCheckMs < FOREGROUND_CHECK_COOLDOWN_MS) return
        lastForegroundCheckMs = now
        scope.launch {
            checkAndAutoPull()
        }
    }

    fun syncNow() {
        scope.launch { syncInternal(mode = SyncMode.SMART_MERGE, silent = false) }
    }

    fun uploadNow() {
        scope.launch { syncInternal(mode = SyncMode.FORCE_UPLOAD, silent = false) }
    }

    fun downloadNow(overwriteLocal: Boolean = false) {
        scope.launch {
            syncInternal(
                mode = if (overwriteLocal) SyncMode.OVERWRITE_LOCAL else SyncMode.SMART_MERGE,
                silent = false
            )
        }
    }

    private suspend fun checkAndAutoPull() {
        syncMutex.withLock {
            val acc = settingsRepo.cloudAccount.value
            if (!acc.isLoggedIn || !acc.autoSync) return
            try {
                val meta = api.fetchMeta(acc.serverUrl, acc.token)
                if (meta.revision > acc.lastRevision) {
                    _uiState.update { it.copy(syncing = true, lastError = "") }
                    val msg = syncInternalCore(acc, SyncMode.SMART_MERGE)
                    coreRepo.emitMessage("云端配置已自动同步 · $msg")
                }
            } catch (e: CloudApiException) {
                handleApiException(e, silent = true)
            } catch (_: Throwable) {
                // Silent background check: avoid noisy errors when offline.
            } finally {
                _uiState.update { it.copy(syncing = false) }
            }
        }
    }

    private enum class SyncMode { SMART_MERGE, FORCE_UPLOAD, OVERWRITE_LOCAL }

    private suspend fun syncInternal(mode: SyncMode, silent: Boolean) {
        syncMutex.withLock {
            val acc = settingsRepo.cloudAccount.value
            if (!acc.isLoggedIn) {
                if (!silent) coreRepo.emitMessage("请先登录云同步账号")
                return
            }
            _uiState.update { it.copy(syncing = true, lastError = "") }
            try {
                val summary = syncInternalCore(acc, mode)
                if (!silent) coreRepo.emitMessage(summary)
            } catch (e: CloudApiException) {
                handleApiException(e, silent)
            } catch (e: Throwable) {
                val err = e.message?.takeIf { it.isNotBlank() } ?: "同步失败"
                _uiState.update { it.copy(lastError = err) }
                if (!silent) coreRepo.emitMessage(err)
            } finally {
                _uiState.update { it.copy(syncing = false) }
            }
        }
    }

    private suspend fun syncInternalLocked(mode: SyncMode, silent: Boolean): String = syncMutex.withLock {
        val acc = settingsRepo.cloudAccount.value
        _uiState.update { it.copy(syncing = true, lastError = "") }
        return try {
            syncInternalCore(acc, mode)
        } finally {
            _uiState.update { it.copy(syncing = false) }
        }
    }

    private suspend fun syncInternalCore(acc: CloudSyncAccount, mode: SyncMode): String {
        val now = System.currentTimeMillis()
        when (mode) {
            SyncMode.FORCE_UPLOAD -> {
                val local = settingsRepo.buildLocalSyncSnapshot()
                val res = api.pushSnapshot(
                    serverUrl = acc.serverUrl,
                    token = acc.token,
                    snapshot = local,
                    baseRevision = acc.lastRevision,
                    force = true
                ) as CloudPushOutcome.Success
                settingsRepo.updateCloudAccount {
                    it.copy(
                        lastRevision = res.revision,
                        lastSyncAt = res.updatedAt,
                        lastSyncDevice = res.updatedByDevice
                    )
                }
                return "已上传 ${res.profileCount} 个配置到云端 (v${res.revision})"
            }

            SyncMode.OVERWRITE_LOCAL -> {
                val remote = api.pullSnapshot(acc.serverUrl, acc.token)
                val localChanged = settingsRepo.applyCloudSnapshot(remote)
                settingsRepo.updateCloudAccount {
                    it.copy(
                        lastRevision = remote.revision,
                        lastSyncAt = now,
                        lastSyncDevice = remote.updatedByDevice
                    )
                }
                if (localChanged) applySyncedChangesToCore()
                return "已从云端覆盖拉取 ${remote.profiles.size} 个配置 (v${remote.revision})"
            }

            SyncMode.SMART_MERGE -> {
                var remote = api.pullSnapshot(acc.serverUrl, acc.token)
                var attempts = 0
                while (attempts < 2) {
                    attempts++
                    val local = settingsRepo.buildLocalSyncSnapshot()
                    val merge = CloudSyncMerger.merge(local, remote, now)

                    if (merge.localChanged) {
                        settingsRepo.applyCloudSnapshot(merge.merged)
                        applySyncedChangesToCore()
                    }

                    if (!merge.remoteNeedsPush) {
                        settingsRepo.updateCloudAccount {
                            it.copy(
                                lastRevision = remote.revision,
                                lastSyncAt = now,
                                lastSyncDevice = remote.updatedByDevice
                            )
                        }
                        return if (merge.localChanged) {
                            "已同步云端 ${merge.merged.profiles.size} 个配置 (v${remote.revision})"
                        } else {
                            "云端已是最新 (${merge.merged.profiles.size} 个配置 · v${remote.revision})"
                        }
                    }

                    when (val pushed = api.pushSnapshot(
                        serverUrl = acc.serverUrl,
                        token = acc.token,
                        snapshot = merge.merged,
                        baseRevision = remote.revision,
                        force = false
                    )) {
                        is CloudPushOutcome.Success -> {
                            settingsRepo.updateCloudAccount {
                                it.copy(
                                    lastRevision = pushed.revision,
                                    lastSyncAt = pushed.updatedAt,
                                    lastSyncDevice = pushed.updatedByDevice
                                )
                            }
                            return if (merge.localChanged) {
                                "已双向合并同步 ${pushed.profileCount} 个配置 (v${pushed.revision})"
                            } else {
                                "已自动上传 ${pushed.profileCount} 个配置 (v${pushed.revision})"
                            }
                        }
                        is CloudPushOutcome.Conflict -> {
                            // Another device updated concurrently: re-merge against the fresh server snapshot.
                            remote = pushed.serverSnapshot
                        }
                    }
                }
                return "同步完成"
            }
        }
    }

    private suspend fun applySyncedChangesToCore() {
        val activeId = settingsRepo.activeId.value
        if (coreRepo.coreState.value.coreRunning) {
            if (activeId.isBlank()) {
                coreRepo.stopCore()
                coreRepo.refreshOfflineProxies(preserveDelays = false)
            } else {
                coreRepo.applySettingsSuspend(settingsRepo.settings.value)
            }
        } else {
            coreRepo.refreshOfflineProxies(preserveDelays = false)
        }
    }

    private fun handleApiException(e: CloudApiException, silent: Boolean) {
        if (e.unauthorized) {
            settingsRepo.updateCloudAccount {
                it.copy(token = "", lastRevision = 0L)
            }
            val msg = e.message.ifBlank { "云同步登录已失效，请重新登录" }
            _uiState.update { it.copy(lastError = msg) }
            coreRepo.emitMessage(msg)
        } else {
            val msg = e.message.ifBlank { "同步失败" }
            _uiState.update { it.copy(lastError = msg) }
            if (!silent) coreRepo.emitMessage(msg)
        }
    }

    private fun toUiState(acc: CloudSyncAccount): CloudSyncUiState = CloudSyncUiState(
        serverUrl = acc.serverUrl,
        loggedIn = acc.isLoggedIn,
        username = acc.username,
        role = acc.role,
        autoSync = acc.autoSync,
        lastRevision = acc.lastRevision,
        lastSyncAt = acc.lastSyncAt,
        lastSyncDevice = acc.lastSyncDevice
    )

    companion object {
        private const val AUTO_UPLOAD_DEBOUNCE_MS = 2000L
        private const val FOREGROUND_CHECK_COOLDOWN_MS = 15_000L
    }
}
