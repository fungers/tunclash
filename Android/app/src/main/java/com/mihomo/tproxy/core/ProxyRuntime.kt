package com.mihomo.tproxy.core

import com.mihomo.tproxy.model.ProxySettings

enum class RuntimeBackend(val id: String) {
    ROOT("root"),
    VPN("vpn");

    companion object {
        fun fromId(raw: String): RuntimeBackend =
            if (raw.equals("vpn", ignoreCase = true)) VPN else ROOT
    }
}

/**
 * Resolves which backend should be active given device root capability and user preference.
 * - "auto" (default): ROOT when available, otherwise seamlessly falls back to Android VpnService.
 * - "vpn": explicitly runs in Android VpnService mode (also lets rooted users test VPN mode).
 * - "root": prefers ROOT when available; falls back to VPN only if root is missing.
 */
object RuntimeBackendResolver {
    const val PREF_AUTO = "auto"
    const val PREF_ROOT = "root"
    const val PREF_VPN = "vpn"

    fun resolve(hasRoot: Boolean, preference: String): RuntimeBackend = when (preference.lowercase()) {
        PREF_VPN -> RuntimeBackend.VPN
        PREF_ROOT -> if (hasRoot) RuntimeBackend.ROOT else RuntimeBackend.VPN
        else -> if (hasRoot) RuntimeBackend.ROOT else RuntimeBackend.VPN
    }
}

/**
 * Unified abstraction over the existing Root TUN runtime ([RootProxyRuntime]) and the new
 * non-root Android VpnService runtime ([com.mihomo.tproxy.vpn.VpnProxyRuntime]).
 *
 * Existing RootShell / CoreManager / ctl.sh files remain completely untouched behind
 * [RootProxyRuntime].
 */
interface ProxyRuntime {
    val backend: RuntimeBackend

    fun isAvailable(): Boolean
    fun bundledVersion(): String
    fun installedVersion(): String
    fun binaryExists(): Boolean
    fun binaryVersion(): String?
    fun wasStoppedManually(): Boolean

    fun ensureInstalled(onStep: (String) -> Unit): Result<String>
    fun upgradePreviousBundle(): Boolean

    fun validateConfig(yaml: String): Pair<Boolean, String>
    fun writeConfig(yaml: String): Boolean
    fun writeProbeConfig(yaml: String): Boolean
    fun readConfig(): String
    fun readDataFile(relativePath: String): String?
    fun configPath(): String

    fun tailLog(): List<String>
    fun portSummary(): String

    fun start(settings: ProxySettings): ShellResult
    fun stop(): ShellResult
    fun status(): Boolean

    fun startProbe(): ShellResult
    fun stopProbe(): ShellResult
    fun probeStatus(): Boolean

    fun coreStartEpochMs(): Long
    fun syncNotifyFlag(enabled: Boolean)
    fun setBootStart(enabled: Boolean, settings: ProxySettings): Boolean
    fun syncIpv6Rules(): Boolean
    fun syncTetherBypass(): Boolean
    fun isTunHealthy(): Boolean
    fun readRunningSecret(): String
    fun pushSecret(secret: String): Boolean
    fun setPauseFlag(previousMode: String): Boolean
    fun clearPauseFlag()
    fun cleanupStaleRouting(): Boolean

    fun rebuildTun(settings: ProxySettings): Boolean = false
    fun onNetworkSwitch() {}
    fun supportsInAppCoreUpdate(): Boolean
    fun supportsMultiUserPerApp(): Boolean
    fun extraDiagnosticRows(uplink: String, boundInterface: String, liveConfigAvailable: Boolean): List<Pair<String, String>>
}
