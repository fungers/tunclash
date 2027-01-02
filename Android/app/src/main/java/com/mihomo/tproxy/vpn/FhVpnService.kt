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
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.content.ContextCompat
import com.mihomo.tproxy.MainActivity
import com.mihomo.tproxy.R
import com.mihomo.tproxy.appContainer
import com.mihomo.tproxy.model.ProxySettings
import com.mihomo.tproxy.vpn.bridge.vpncore.TunCallback
import com.mihomo.tproxy.vpn.bridge.vpncore.Vpncore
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
        ensureForegroundNotification("正在启动系统 VPN…")
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndTeardown(notifyExternal = false)
                return START_NOT_STICKY
            }
            ACTION_USER_STOP -> {
                stopAndTeardown(notifyExternal = true)
                return START_NOT_STICKY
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
                            updateForegroundNotification("系统 VPN 运行中")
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
        updateForegroundNotification("系统 VPN 运行中")
        return true
    }

    private fun attachTun(settings: ProxySettings): String? = synchronized(tunLock) {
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

                // Keep IPv6 tunnel bound so IP-CIDR6,::/0,REJECT prevents leaks when IPv6 is off,
                // mirroring Root TUN behavior while never touching carrier IMS/VoLTE interfaces.
                try {
                    addAddress(IPV6_ADDRESS, IPV6_PREFIX)
                    addRoute(NET_ANY_V6, 0)
                    addDnsServer(IPV6_DNS)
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
        val stack = normalizeVpnStack(settings.tunStack)
        val started = runCatching {
            Vpncore.startTun(detachedFd, tunCallback, stack, addressCsv, NET_ANY_V4, mtu)
        }.getOrDefault(false)

        if (!started) {
            return "Mihomo 无法接管 VPN 虚拟网卡"
        }
        tunInterface = null
        null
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
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (notifyExternal) {
            onExternalStopListener?.invoke()
        }
    }

    private fun ensureForegroundNotification(text: String) {
        ensureNotificationChannel()
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateForegroundNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureNotificationChannel()
        runCatching { nm.notify(NOTIF_ID, buildNotification(text)) }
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

    private fun buildNotification(text: String): Notification {
        val openPi = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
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
            .setContentTitle("FhClash")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "断开代理", stopPi).build())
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

        // Matches mihomo's fake-ip pool (198.18.0.1/16) and FlClash v0.9.5 defaults.
        private const val IPV4_ADDRESS = "198.18.0.1"
        private const val IPV4_PREFIX = 30
        private const val IPV4_DNS = "198.18.0.2"
        private const val IPV6_ADDRESS = "fdfe:dcba:9876::1"
        private const val IPV6_PREFIX = 126
        private const val IPV6_DNS = "fdfe:dcba:9876::2"
        private const val NET_ANY_V4 = "0.0.0.0"
        private const val NET_ANY_V6 = "::"

        private val activeInstance = AtomicReference<FhVpnService?>(null)
        private val pendingStartRequest = AtomicReference<StartRequest?>(null)

        @Volatile
        var onExternalStopListener: (() -> Unit)? = null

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
