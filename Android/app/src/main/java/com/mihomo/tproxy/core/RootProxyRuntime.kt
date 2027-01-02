package com.mihomo.tproxy.core

import com.mihomo.tproxy.model.ProxySettings

/**
 * Thin delegation wrapper around the untouched [CoreManager] and [RootShell].
 * Preserves 100% of the existing Root transparent-proxy behavior.
 */
class RootProxyRuntime(val core: CoreManager) : ProxyRuntime {

    override val backend: RuntimeBackend = RuntimeBackend.ROOT

    override fun isAvailable(): Boolean = RootShell.hasRoot()

    override fun bundledVersion(): String = core.bundledVersion()

    override fun installedVersion(): String = core.installedVersion()

    override fun binaryExists(): Boolean = core.binaryExists()

    override fun binaryVersion(): String? = core.binaryVersion()

    override fun wasStoppedManually(): Boolean = core.wasStoppedManually()

    override fun ensureInstalled(onStep: (String) -> Unit): Result<String> {
        val installed = core.installedVersion()
        if (installed.isNotBlank() && core.binaryExists()) {
            return if (core.syncControlScript()) {
                Result.success("内核 $installed 就绪")
            } else {
                Result.failure(Exception("守护脚本更新失败，请重新打开应用重试"))
            }
        }
        return core.installCore(onStep)
    }

    override fun upgradePreviousBundle(): Boolean = core.upgradePreviousBundle()

    override fun validateConfig(yaml: String): Pair<Boolean, String> = core.validateConfig(yaml)

    override fun writeConfig(yaml: String): Boolean = core.writeConfig(yaml)

    override fun writeProbeConfig(yaml: String): Boolean = core.writeProbeConfig(yaml)

    override fun readConfig(): String = core.readConfig()

    override fun readDataFile(relativePath: String): String? = core.readDataFile(relativePath)

    override fun configPath(): String = CoreManager.CONFIG

    override fun tailLog(): List<String> = core.tailLog()

    override fun portSummary(): String = core.portSummary()

    override fun start(settings: ProxySettings): ShellResult = core.start()

    override fun stop(): ShellResult = core.stop()

    override fun status(): Boolean = core.status()

    override fun startProbe(): ShellResult = core.startProbe()

    override fun stopProbe(): ShellResult = core.stopProbe()

    override fun probeStatus(): Boolean = core.probeStatus()

    override fun coreStartEpochMs(): Long = core.coreStartEpochMs()

    override fun syncNotifyFlag(enabled: Boolean) = core.syncNotifyFlag(enabled)

    override fun setBootStart(enabled: Boolean, settings: ProxySettings): Boolean =
        core.setBootStart(enabled, settings)

    override fun syncIpv6Rules(): Boolean = core.syncIpv6Rules()

    override fun syncTetherBypass(): Boolean = core.syncTetherBypass()

    override fun isTunHealthy(): Boolean = core.isTunHealthy()

    override fun readRunningSecret(): String = core.readRunningSecret()

    override fun pushSecret(secret: String): Boolean = core.pushSecret(secret)

    override fun setPauseFlag(previousMode: String): Boolean = core.setPauseFlag(previousMode)

    override fun clearPauseFlag() = core.clearPauseFlag()

    override fun cleanupStaleRouting(): Boolean = core.cleanupStaleRouting()

    override fun supportsInAppCoreUpdate(): Boolean = true

    override fun supportsMultiUserPerApp(): Boolean = true

    override fun extraDiagnosticRows(
        uplink: String,
        boundInterface: String,
        liveConfigAvailable: Boolean
    ): List<Pair<String, String>> {
        val dir = CoreManager.DIR
        val sh = RootShell.exec(
            "D=" + dir + "; " +
                "echo core=\$(cat \$D/.version 2>/dev/null); " +
                "echo running=\$(sh \$D/ctl.sh status 2>/dev/null); " +
                "echo rules=\$(ip rule show 2>/dev/null | grep -c 'lookup 2022'); " +
                "echo routes=\$(ip route show table 2022 2>/dev/null | wc -l | tr -d ' '); " +
                "echo tun=\$(ip -o link show 2>/dev/null | cut -d: -f2 | cut -d@ -f1 | grep -E '^(tun|utun|wg|sing)' | tr '\\n' ','); " +
                "echo logkb=\$(( \$(wc -c < \$D/logs/core.log 2>/dev/null || echo 0) / 1024 )); " +
                "echo backup=\$(test -s \$D/bin/mihomo.prev.gz && echo yes || echo no); " +
                "echo ctl=\$(sha256sum \$D/ctl.sh 2>/dev/null | cut -c1-12)",
            25
        ).out
        val kv = sh.lines().mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) null else line.substring(0, i) to line.substring(i + 1).trim()
        }.toMap()
        return buildList {
            add("运行模式" to "Root 透明代理（无 VPN 槽位）")
            add("内核版本" to kv["core"].orEmpty().ifBlank { core.installedVersion().ifBlank { "-" } })
            add("内核状态" to if (liveConfigAvailable) "运行中（API 正常）" else kv["running"].orEmpty().ifBlank { "未运行" })
            add("TCP 端口 7890 / 9090" to core.portSummary())
            add("内置内核" to bundledVersion())
            add("Android 当前网络" to uplink.ifBlank { "-" })
            add("内核绑定网卡" to boundInterface.ifBlank { "未绑定（依赖自动探测）" })
            add("策略规则数（table 2022）" to kv["rules"].orEmpty())
            add("路由数（table 2022）" to kv["routes"].orEmpty())
            add("其它 TUN 设备" to kv["tun"].orEmpty().ifBlank { "无" })
            add("内核日志大小" to (kv["logkb"]?.toLongOrNull()?.let { "${it} KB" } ?: "-"))
            add("回滚备份" to if (kv["backup"] == "yes") "已保留" else "无")
            add("ctl.sh 校验值" to kv["ctl"].orEmpty())
        }
    }
}
