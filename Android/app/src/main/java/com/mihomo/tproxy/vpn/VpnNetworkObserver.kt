package com.mihomo.tproxy.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.mihomo.tproxy.core.NetworkMonitor
import com.mihomo.tproxy.core.NetworkSnapshot
import com.mihomo.tproxy.core.addressFingerprint
import com.mihomo.tproxy.vpn.bridge.vpncore.Vpncore
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Watches real physical (non-VPN) Android networks and pushes their DNS servers into the
 * embedded mihomo core, modeled after FlClash v0.9.5's NetworkObserver.
 *
 * When Android's VpnService is active, [ConnectivityManager.registerDefaultNetworkCallback]
 * reports the VPN transport instead of underlying Wi-Fi <-> Cellular transitions. Observing
 * `NET_CAPABILITY_NOT_VPN` networks directly ensures VPN mode still gets instant handoff
 * recovery, handoff alerts, and Wi-Fi SSID policy automation.
 */
object VpnNetworkObserver {

    private const val TAG = "FhVpnNetObs"
    private const val DNS_PORT = 53
    private const val DEBOUNCE_MS = 250L

    private data class PhysicalNetworkInfo(
        @Volatile var losingUntilMs: Long = 0L,
        @Volatile var dnsServers: List<InetAddress> = emptyList(),
        @Volatile var linkProperties: LinkProperties? = null,
        @Volatile var capabilities: NetworkCapabilities? = null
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
    @Volatile private var wifiManager: WifiManager? = null
    @Volatile private var started = false
    @Volatile private var lastDnsCsv = ""
    @Volatile private var currentPhysical: Network? = null
    @Volatile private var lastFingerprint: String? = null

    /** Invoked on physical network transitions (Wi-Fi <-> 5G / SSID / IP changes) while VPN is active. */
    @Volatile
    var onPhysicalNetworkSwitched: ((NetworkSnapshot) -> Unit)? = null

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

    private fun createCallback(): ConnectivityManager.NetworkCallback {
        val impl = object {
            fun available(network: Network) {
                val cm = connectivity
                networks[network] = PhysicalNetworkInfo(
                    linkProperties = runCatching { cm?.getLinkProperties(network) }.getOrNull(),
                    capabilities = runCatching { cm?.getNetworkCapabilities(network) }.getOrNull()
                )
                scheduleSync()
            }

            fun losing(network: Network, maxMsToLive: Int) {
                val info = networks[network] ?: return
                info.losingUntilMs = System.currentTimeMillis() + maxMsToLive
                scheduleSync()
                if (maxMsToLive > 0) {
                    handler.postDelayed({
                        if (networks.containsKey(network)) syncDnsAndNetwork()
                    }, maxMsToLive.toLong() + 50L)
                }
            }

            fun lost(network: Network) {
                networks.remove(network)
                if (currentPhysical == network) {
                    currentPhysical = null
                    lastFingerprint = LOST_SENTINEL
                }
                scheduleSync()
            }

            fun capabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                networks.computeIfAbsent(network) { PhysicalNetworkInfo() }.capabilities = caps
                scheduleSync()
            }

            fun linkPropertiesChanged(network: Network, lp: LinkProperties) {
                val info = networks.computeIfAbsent(network) { PhysicalNetworkInfo() }
                info.dnsServers = lp.dnsServers
                info.linkProperties = lp
                scheduleSync()
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onAvailable(network: Network) = impl.available(network)
                override fun onLosing(network: Network, maxMsToLive: Int) = impl.losing(network, maxMsToLive)
                override fun onLost(network: Network) = impl.lost(network)
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                    impl.capabilitiesChanged(network, caps)
                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) =
                    impl.linkPropertiesChanged(network, lp)
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = impl.available(network)
                override fun onLosing(network: Network, maxMsToLive: Int) = impl.losing(network, maxMsToLive)
                override fun onLost(network: Network) = impl.lost(network)
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                    impl.capabilitiesChanged(network, caps)
                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) =
                    impl.linkPropertiesChanged(network, lp)
            }
        }
    }

    private val callback: ConnectivityManager.NetworkCallback by lazy { createCallback() }

    @Suppress("MissingPermission")
    fun start(ctx: Context) {
        synchronized(lock) {
            if (started) return
            val appCtx = ctx.applicationContext
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            connectivity = cm
            wifiManager = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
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

    /** Returns the current non-VPN physical network snapshot for Wi-Fi policy evaluation. */
    fun currentPhysicalSnapshot(): NetworkSnapshot? {
        val entry = networks.entries.minByOrNull(::priorityOf) ?: return null
        return buildSnapshot(entry.key, entry.value)
    }

    /**
     * Returns the best active non-VPN physical [Network] so cloud sync requests in non-root
     * VPN mode bypass the local VPN tunnel and never stall when proxy nodes are down or reloading.
     */
    fun currentPhysicalNetwork(ctx: Context? = null): Network? {
        currentPhysical?.let { net ->
            if (networks.containsKey(net)) return net
        }
        networks.entries.minByOrNull(::priorityOf)?.key?.let { return it }
        val cm = connectivity
            ?: ctx?.applicationContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        return runCatching {
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }
        }.getOrNull()
    }

    fun forceRefresh() {
        handler.post { syncDnsAndNetwork(forceReset = true) }
    }

    private fun scheduleSync() {
        handler.removeCallbacks(updateTask)
        handler.postDelayed(updateTask, DEBOUNCE_MS)
    }

    private fun priorityOf(entry: Map.Entry<Network, PhysicalNetworkInfo>): Int {
        val caps = entry.value.capabilities
            ?: runCatching { connectivity?.getNetworkCapabilities(entry.key) }.getOrNull()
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

    private fun buildSnapshot(network: Network, info: PhysicalNetworkInfo): NetworkSnapshot {
        val cm = connectivity
        val caps = info.capabilities ?: runCatching { cm?.getNetworkCapabilities(network) }.getOrNull()
        val lp = info.linkProperties ?: runCatching { cm?.getLinkProperties(network) }.getOrNull()
        val label = NetworkMonitor.transportLabel(caps)
        val iface = lp?.interfaceName.orEmpty()
        val addrs = addressFingerprint(lp?.linkAddresses.orEmpty().mapNotNull { it.address })
        val ssid = extractSsid(caps)
        val fp = "${network.networkHandle}|$label|$iface|$addrs|${ssid.orEmpty()}"
        return NetworkSnapshot(
            fingerprint = fp,
            transportLabel = label,
            interfaceName = iface,
            ssid = ssid
        )
    }

    private fun extractSsid(caps: NetworkCapabilities?): String? {
        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return null
        return runCatching {
            val fromCaps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (caps.transportInfo as? WifiInfo)?.ssid?.cleanSsid()
            } else {
                null
            }
            @Suppress("DEPRECATION")
            fromCaps ?: wifiManager?.connectionInfo?.ssid?.cleanSsid()
        }.getOrNull()
    }

    private fun String.cleanSsid(): String? =
        takeUnless { it == WifiManager.UNKNOWN_SSID || it.isBlank() }
            ?.removeSurrounding("\"")
            ?.takeUnless { it.isBlank() }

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

        val nextEntry = preferred ?: return
        val nextNetwork = nextEntry.key
        val snapshot = buildSnapshot(nextNetwork, nextEntry.value)
        val prevFp = lastFingerprint
        val networkChanged = prevFp != null && prevFp != snapshot.fingerprint
        lastFingerprint = snapshot.fingerprint
        currentPhysical = nextNetwork

        val coreAlive = runCatching { Vpncore.isCoreRunning() }.getOrDefault(false)
        if ((networkChanged || forceReset) && coreAlive) {
            runCatching { Vpncore.resetNetwork() }
        }
        if (networkChanged && !forceReset) {
            onPhysicalNetworkSwitched?.invoke(snapshot)
        }
    }

    private const val LOST_SENTINEL = "__vpn_physical_lost__"
}
