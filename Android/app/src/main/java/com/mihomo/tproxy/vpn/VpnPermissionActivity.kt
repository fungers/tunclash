package com.mihomo.tproxy.vpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import java.util.concurrent.atomic.AtomicReference

/**
 * Translucent helper activity that requests Android VpnService user consent when proxy
 * activation starts from non-Activity entry points (Quick Settings tile, Tasker broadcast,
 * or deep link) or as a unified consent bridge.
 */
class VpnPermissionActivity : Activity() {

    private var delivered = false

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prepare = runCatching { VpnService.prepare(this) }.getOrNull()
        if (prepare == null) {
            finishWithResult(true)
            return
        }
        try {
            startActivityForResult(prepare, REQ_VPN_CONSENT)
        } catch (_: Exception) {
            finishWithResult(false)
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN_CONSENT) {
            finishWithResult(resultCode == RESULT_OK)
        }
    }

    override fun onDestroy() {
        if (!delivered) {
            VpnPermissionCoordinator.deliver(false)
        }
        super.onDestroy()
    }

    private fun finishWithResult(granted: Boolean) {
        if (!delivered) {
            delivered = true
            VpnPermissionCoordinator.deliver(granted)
        }
        if (!isFinishing && !isDestroyed) finish()
    }

    companion object {
        private const val REQ_VPN_CONSENT = 9051

        fun launch(context: Context) {
            val intent = Intent(context, VpnPermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            }
            context.startActivity(intent)
        }
    }
}

object VpnPermissionCoordinator {
    private val pendingCallback = AtomicReference<((Boolean) -> Unit)?>(null)

    fun setPendingCallback(onResult: (Boolean) -> Unit) {
        pendingCallback.set(onResult)
    }

    fun request(context: Context, onResult: (Boolean) -> Unit) {
        pendingCallback.set(onResult)
        runCatching { VpnPermissionActivity.launch(context) }.onFailure {
            deliver(false)
        }
    }

    fun deliver(granted: Boolean) {
        pendingCallback.getAndSet(null)?.invoke(granted)
    }
}
