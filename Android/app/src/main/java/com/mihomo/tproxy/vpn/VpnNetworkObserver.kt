package com.mihomo.tproxy.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.mihomo.tproxy.vpn.bridge.vpncore.Vpncore
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Watches real physical (non-VPN) Android networks and pushes their DNS servers into the
 * embedded mihomo core, modeled after FlClash v0.9.5's NetworkObserver.
 */
object VpnNetworkObserver {

    private const val TAG = "FhVpnNetObs"
    private const val DNS_PORT = 53
    private const val DEBOUNCE_MS = 200L

    private data class PhysicalNetworkInfo(
        @Volatile var losingUntilMs: Long = 0L,
        @Volatile var dnsServers: List<InetAddress> = emptyList()
    ) {
        val penalty: Int get() = if (losingUntilMs > System.currentTimeMillis()) 10 else 0
    }

    private val lock = Any()
    private val networks = ConcurrentHashMap<Network, PhysicalNetworkInfo>()
    private val handlerThread by lazy {
        HandlerThread("FhVpnNetObs").apply { start() }
    }
    private val handler by lazy { Handler(handlerThread.looper) }

    @Volatile private var connectivity: ConnectivityManager? = null
    @Volatile private var started = false
    @Volatile private var lastDnsCsv = ""
    @Volatile private var currentPhysical: Network? = null

    private val updateTask = Runnable { syncDnsAndNetwork() }

    private val request: NetworkRequest by lazy {
        NetworkRequest.Builder().apply {
            addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                addCapability(NetworkCapabilities.NET_CAPABILITY_FOREGROUND)
            }
        }.build()
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networks[network] = PhysicalNetworkInfo()
            scheduleSync()
        }

        override fun onLosing(network: Network, maxMsToLive: Int) {
            val info = networks[network] ?: return
            info.losingUntilMs = System.currentTimeMillis() + maxMsToLive
            scheduleSync()
            if (maxMsToLive > 0) {
                handler.postDelayed({
                    if (networks.containsKey(network)) syncDnsAndNetwork()
                }, maxMsToLive.toLong() + 50L)
            }
        }

        override fun onLost(network: Network) {
            networks.remove(network)
            scheduleSync()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            networks.computeIfAbsent(network) { PhysicalNetworkInfo() }.dnsServers =
                linkProperties.dnsServers
            scheduleSync()
        }
    }

    fun start(ctx: Context) {
        synchronized(lock) {
            if (started) return
            val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return
            connectivity = cm
            runCatching {
                cm.registerNetworkCallback(request, callback)
                started = true
            }.onFailure {
                Log.w(TAG, "Failed to register VPN physical network observer: ${it.message}")
            }
        }
    }

    fun currentPhysicalUplink(): String {
        val cm = connectivity ?: return ""
        val best = networks.entries.minByOrNull(::priorityOf)?.key ?: return ""
        return runCatching { cm.getLinkProperties(best)?.interfaceName.orEmpty() }.getOrDefault("")
    }

    fun forceRefresh() {
        handler.post { syncDnsAndNetwork(forceReset = true) }
    }

    private fun scheduleSync() {
        handler.removeCallbacks(updateTask)
        handler.postDelayed(updateTask, DEBOUNCE_MS)
    }

    private fun priorityOf(entry: Map.Entry<Network, PhysicalNetworkInfo>): Int {
        val caps = runCatching { connectivity?.getNetworkCapabilities(entry.key) }.getOrNull()
        val base = when {
            caps == null -> 100
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> 90
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 0
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 1
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_USB) -> 2
            caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> 3
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 4
            else -> 20
        }
        return base + entry.value.penalty
    }

    private fun syncDnsAndNetwork(forceReset: Boolean = false) {
        val preferred = networks.entries.minByOrNull(::priorityOf)
        val dnsCsv = preferred?.value?.dnsServers.orEmpty()
            .mapNotNull { addr ->
                when (addr) {
                    is Inet6Address -> "[${addr.hostAddress}]:$DNS_PORT"
                    is Inet4Address -> "${addr.hostAddress}:$DNS_PORT"
                    else -> null
                }
            }
            .distinct()
            .joinToString(",")

        if (dnsCsv != lastDnsCsv) {
            lastDnsCsv = dnsCsv
            runCatching { Vpncore.updateSystemDns(dnsCsv) }
        }

        val nextNetwork = preferred?.key
        val changed = currentPhysical != null && nextNetwork != null && currentPhysical != nextNetwork
        if (nextNetwork != null) {
            currentPhysical = nextNetwork
        }
        if ((changed || forceReset) && runCatching { Vpncore.isCoreRunning() }.getOrDefault(false)) {
            runCatching { Vpncore.resetNetwork() }
        }
    }
}
