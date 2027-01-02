package com.mihomo.tproxy

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.mihomo.tproxy.vpn.VpnPermissionActivity
import com.mihomo.tproxy.vpn.VpnPermissionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Quick Settings tile: one tap to start or completely stop the proxy core.
 * - Root mode: keeps the exact original zero-su toggle behavior untouched.
 * - VPN mode: guards against empty profiles and uses official startActivityAndCollapse
 *   for first-time system VPN consent so Android 10–16 BAL restrictions never block the dialog.
 */
class QuickTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        refreshTile()
    }

    override fun onClick() {
        val container = applicationContext.appContainer
        val repo = container.coreRepo
        if (repo.isVpnBackend && !repo.isProxyRunning) {
            if (!repo.ensureVpnProfileReadyOrNotify(openPrompt = false)) {
                val openImport = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(EXTRA_OPEN_ADD_PROFILE, true)
                }
                launchAndCollapse(openImport, reqCode = 9061)
                return
            }
            if (runCatching { VpnService.prepare(this) != null }.getOrDefault(false)) {
                VpnPermissionCoordinator.setPendingCallback { granted ->
                    if (granted) {
                        repo.startProxy { refreshTile() }
                    } else {
                        repo.emitMessage("未授予系统 VPN 权限，无法开启代理")
                        refreshTile()
                    }
                }
                val consentIntent = Intent(this, VpnPermissionActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                }
                launchAndCollapse(consentIntent, reqCode = 9062)
                return
            }
        }
        repo.toggleProxy {
            refreshTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launchAndCollapse(intent: Intent, reqCode: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            runCatching { startActivityAndCollapse(pi) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { startActivityAndCollapse(intent) }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshTile() {
        scope.launch {
            val container = applicationContext.appContainer
            val running = runCatching {
                container.coreRepo.isProxyRunning
            }.getOrDefault(false)
            val paused = running && container.settingsRepo.paused.value
            val vpnMode = container.coreRepo.isVpnBackend
            withContext(Dispatchers.Main) {
                qsTile?.let { tile ->
                    tile.state = if (running && !paused) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    tile.label = "FhClash"
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        tile.subtitle = when {
                            !running -> if (vpnMode) "VPN 已关闭" else "已关闭"
                            paused -> "已暂停"
                            else -> if (vpnMode) "VPN 已连接" else "已连接"
                        }
                    }
                    tile.updateTile()
                }
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_ADD_PROFILE = "open_add_profile"

        fun requestRefresh(ctx: Context) {
            runCatching {
                requestListeningState(
                    ctx.applicationContext,
                    ComponentName(ctx.applicationContext, QuickTileService::class.java)
                )
            }
        }
    }
}
