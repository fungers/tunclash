package com.mihomo.tproxy.model

/**
 * Persistent cloud sync account & state stored in DataStore.
 */
data class CloudSyncAccount(
    val serverUrl: String = DEFAULT_CLOUD_SERVER_URL,
    val token: String = "",
    val username: String = "",
    val role: String = "user",
    val deviceId: String = "",
    val autoSync: Boolean = true,
    val lastRevision: Long = 0L,
    val lastSyncAt: Long = 0L,
    val lastSyncDevice: String = ""
) {
    val isLoggedIn: Boolean get() = token.isNotBlank() && username.isNotBlank()

    companion object {
        const val DEFAULT_CLOUD_SERVER_URL = "https://diwx.cn/clash"
    }
}

/**
 * UI-facing state for cloud login & sync status cards.
 */
data class CloudSyncUiState(
    val serverUrl: String = CloudSyncAccount.DEFAULT_CLOUD_SERVER_URL,
    val loggedIn: Boolean = false,
    val username: String = "",
    val role: String = "user",
    val autoSync: Boolean = true,
    val syncing: Boolean = false,
    val lastRevision: Long = 0L,
    val lastSyncAt: Long = 0L,
    val lastSyncDevice: String = "",
    val lastError: String = "",
    val serverReachable: Boolean? = null,
    val latencyMs: Long? = null,
    val checkingLatency: Boolean = false
)

/**
 * Cross-device synced subset of ProxySettings.
 * Explicitly excludes per-app proxy lists (perAppEnabled, perAppWhitelist, perAppPackages, perAppUids)
 * and device-local controller secret so each phone keeps its own app list.
 */
data class SyncedProxySettings(
    val themeMode: String = "system",
    val mode: String = "rule",
    val rulePreset: String = "smart",
    val dnsPreset: String = "cn",
    val customDns: String = "",
    val ipv6: Boolean = false,
    val tunStack: String = "mixed",
    val mtu: Int = 9000,
    val logLevel: String = "info",
    val adBlock: Boolean = false,
    val adSources: List<RuleSource> = emptyList(),
    val adUpdateHours: Int = 24,
    val skipTlsVerify: Boolean = false,
    val notifyNetworkSwitch: Boolean = true,
    val overlayNetworkSwitch: Boolean = false,
    val wifiPolicyEnabled: Boolean = false,
    val wifiPolicyMode: String = "blacklist",
    val wifiBlacklist: String = "",
    val wifiWhitelist: String = "",
    val proxyOnNonWifi: Boolean = true,
    val nonWifiMode: String = "",
    val customRulesTop: String = "",
    val customRulesBottom: String = "",
    val bootStart: Boolean = false
) {
    /**
     * Applies cloud-synced settings onto [local].
     * Always preserves device-local per-app lists, controller secret, and [ProxySettings.proxyBackend].
     * When [preserveVpnLocalFields] is true (non-root VPN mode), also keeps local [ProxySettings.bootStart]
     * untouched and avoids applying root-only "system" TUN stack onto VPN devices.
     */
    fun applyOnto(local: ProxySettings, preserveVpnLocalFields: Boolean = false): ProxySettings {
        val resolvedTunStack = if (preserveVpnLocalFields && tunStack.equals("system", ignoreCase = true)) {
            if (local.tunStack.equals("system", ignoreCase = true)) "gvisor" else local.tunStack
        } else {
            tunStack
        }
        val resolvedBootStart = if (preserveVpnLocalFields) local.bootStart else bootStart
        return local.copy(
            themeMode = themeMode,
            mode = mode,
            rulePreset = rulePreset,
            dnsPreset = dnsPreset,
            customDns = customDns,
            ipv6 = ipv6,
            tunStack = resolvedTunStack,
            mtu = mtu,
            logLevel = logLevel,
            adBlock = adBlock,
            adSources = adSources,
            adUpdateHours = adUpdateHours,
            skipTlsVerify = skipTlsVerify,
            notifyNetworkSwitch = notifyNetworkSwitch,
            overlayNetworkSwitch = overlayNetworkSwitch,
            wifiPolicyEnabled = wifiPolicyEnabled,
            wifiPolicyMode = wifiPolicyMode,
            wifiBlacklist = wifiBlacklist,
            wifiWhitelist = wifiWhitelist,
            proxyOnNonWifi = proxyOnNonWifi,
            nonWifiMode = nonWifiMode,
            customRulesTop = customRulesTop,
            customRulesBottom = customRulesBottom,
            bootStart = resolvedBootStart
        )
    }

    companion object {
        fun from(s: ProxySettings): SyncedProxySettings = SyncedProxySettings(
            themeMode = s.themeMode,
            mode = s.mode,
            rulePreset = s.rulePreset,
            dnsPreset = s.dnsPreset,
            customDns = s.customDns,
            ipv6 = s.ipv6,
            tunStack = s.tunStack,
            mtu = s.mtu,
            logLevel = s.logLevel,
            adBlock = s.adBlock,
            adSources = s.adSources,
            adUpdateHours = s.adUpdateHours,
            skipTlsVerify = s.skipTlsVerify,
            notifyNetworkSwitch = s.notifyNetworkSwitch,
            overlayNetworkSwitch = s.overlayNetworkSwitch,
            wifiPolicyEnabled = s.wifiPolicyEnabled,
            wifiPolicyMode = s.wifiPolicyMode,
            wifiBlacklist = s.wifiBlacklist,
            wifiWhitelist = s.wifiWhitelist,
            proxyOnNonWifi = s.proxyOnNonWifi,
            nonWifiMode = s.nonWifiMode,
            customRulesTop = s.customRulesTop,
            customRulesBottom = s.customRulesBottom,
            bootStart = s.bootStart
        )
    }
}

/**
 * Full cross-device sync snapshot exchanged with diwx.cn/clash/api/sync/{pull,push}.
 */
data class CloudSyncSnapshot(
    val revision: Long = 0L,
    val updatedAt: Long = 0L,
    val updatedByDevice: String = "",
    val profiles: List<Profile> = emptyList(),
    val deletedProfiles: Map<String, Long> = emptyMap(),
    val activeId: String = "",
    val activeUpdatedAt: Long = 0L,
    val selectedNodes: Map<String, Map<String, String>> = emptyMap(),
    val selectionsUpdatedAt: Long = 0L,
    val settings: SyncedProxySettings? = null,
    val settingsUpdatedAt: Long = 0L
)

data class CloudSyncMeta(
    val revision: Long,
    val updatedAt: Long,
    val updatedByDevice: String,
    val profileCount: Int
)

data class CloudLoginResult(
    val token: String,
    val expiresAt: Long,
    val deviceId: String,
    val username: String,
    val role: String
)
