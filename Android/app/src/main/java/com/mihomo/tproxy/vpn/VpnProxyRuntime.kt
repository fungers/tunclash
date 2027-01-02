package com.mihomo.tproxy.vpn

import android.content.Context
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import com.mihomo.tproxy.core.CoreManager
import com.mihomo.tproxy.core.ProxyRuntime
import com.mihomo.tproxy.core.RuntimeBackend
import com.mihomo.tproxy.core.ShellResult
import com.mihomo.tproxy.model.ProxySettings
import com.mihomo.tproxy.vpn.bridge.vpncore.Vpncore
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Non-root [ProxyRuntime] backed by Android's [FhVpnService] and the embedded gomobile
 * Mihomo core (`:vpn-core`). All runtime files live in app-private storage (`filesDir/vpn_runtime`)
 * and never invoke RootShell or touch `/data/adb`.
 */
class VpnProxyRuntime(private val ctx: Context) : ProxyRuntime {

    override val backend: RuntimeBackend = RuntimeBackend.VPN

    private val baseDir: File by lazy { File(ctx.filesDir, "vpn_runtime").apply { mkdirs() } }
    private val dataDir: File by lazy { File(baseDir, "data").apply { mkdirs() } }
    private val logDir: File by lazy { File(baseDir, "logs").apply { mkdirs() } }
    private val runDir: File by lazy { File(baseDir, "run").apply { mkdirs() } }

    private val configFile: File get() = File(dataDir, "config.yaml")
    private val probeConfigFile: File get() = File(dataDir, "probe.yaml")
    private val logFile: File get() = File(logDir, "core.log")
    private val cleanStopFile: File get() = File(runDir, "clean_stop")
    private val pauseFile: File get() = File(runDir, "paused")
    private val secretFile: File get() = File(baseDir, "secret")

    override fun isAvailable(): Boolean = true

    override fun bundledVersion(): String = runCatching {
        Vpncore.coreVersion().ifBlank { readAssetCoreVersion() }
    }.getOrElse { readAssetCoreVersion() }

    private fun readAssetCoreVersion(): String = runCatching {
        ctx.assets.open("core.version").bufferedReader().use { it.readText() }.trim().removePrefix("v")
    }.getOrDefault(CoreManager.BUNDLED_FALLBACK).ifBlank { CoreManager.BUNDLED_FALLBACK }

    override fun installedVersion(): String = bundledVersion()

    override fun binaryExists(): Boolean = true

    override fun binaryVersion(): String? = bundledVersion()

    override fun wasStoppedManually(): Boolean = cleanStopFile.exists()

    override fun ensureInstalled(onStep: (String) -> Unit): Result<String> = runCatching {
        onStep("准备 VPN 运行目录")
        dataDir.mkdirs()
        logDir.mkdirs()
        runDir.mkdirs()
        onStep("准备 geo 数据库")
        copyAssetIfNeeded("geoip.metadb", File(dataDir, "geoip.metadb"))
        copyAssetIfNeeded("geosite.dat", File(dataDir, "geosite.dat"))
        val initErr = Vpncore.init(dataDir.absolutePath, Build.VERSION.SDK_INT)
        if (initErr.isNotBlank()) error("VPN 内核初始化失败：$initErr")
        VpnNetworkObserver.start(ctx)
        onStep("完成")
        "VPN 内核 ${bundledVersion()} 就绪"
    }

    private fun copyAssetIfNeeded(assetName: String, dest: File) {
        val assetLen = runCatching {
            ctx.assets.openFd(assetName).use { it.length }
        }.getOrDefault(-1L)
        if (dest.exists() && dest.length() > 0L && (assetLen <= 0L || dest.length() == assetLen)) {
            return
        }
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        ctx.assets.open(assetName).use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    override fun upgradePreviousBundle(): Boolean = true

    override fun validateConfig(yaml: String): Pair<Boolean, String> {
        dataDir.mkdirs()
        val err = runCatching { Vpncore.validateConfig(dataDir.absolutePath, yaml) }
            .getOrElse { it.message ?: "配置校验异常" }
        return if (err.isBlank()) true to "test is successful" else false to err
    }

    override fun writeConfig(yaml: String): Boolean = runCatching {
        dataDir.mkdirs()
        val tmp = File(dataDir, "config.yaml.tmp")
        tmp.writeText(yaml, Charsets.UTF_8)
        if (!tmp.renameTo(configFile)) {
            configFile.writeText(yaml, Charsets.UTF_8)
            tmp.delete()
        }
        true
    }.getOrDefault(false)

    override fun writeProbeConfig(yaml: String): Boolean = runCatching {
        dataDir.mkdirs()
        probeConfigFile.writeText(yaml, Charsets.UTF_8)
        true
    }.getOrDefault(false)

    override fun readConfig(): String = runCatching {
        if (configFile.exists()) configFile.readText(Charsets.UTF_8) else ""
    }.getOrDefault("")

    override fun readDataFile(relativePath: String): String? {
        val clean = relativePath.trim().removePrefix("./").trimStart('/')
        if (clean.isBlank() || clean.contains("..") || clean.contains('\n')) return null
        val target = File(dataDir, clean)
        val canonicalBase = runCatching { dataDir.canonicalPath }.getOrNull() ?: return null
        val canonicalTarget = runCatching { target.canonicalPath }.getOrNull() ?: return null
        if (!canonicalTarget.startsWith(canonicalBase)) return null
        return runCatching {
            if (target.isFile && target.length() > 0L) target.readText(Charsets.UTF_8) else null
        }.getOrNull()
    }

    override fun configPath(): String = configFile.absolutePath

    override fun tailLog(): List<String> {
        val source = when {
            logFile.exists() && logFile.length() > 0L -> logFile
            File(logDir, "core.log.old").let { it.exists() && it.length() > 0L } -> File(logDir, "core.log.old")
            else -> return emptyList()
        }
        return runCatching {
            val maxBytes = 262_144L
            val text = RandomAccessFile(source, "r").use { raf ->
                val len = raf.length()
                val start = (len - maxBytes).coerceAtLeast(0L)
                raf.seek(start)
                val buf = ByteArray((len - start).toInt())
                raf.readFully(buf)
                String(buf, Charsets.UTF_8)
            }
            text.lines().filter { it.isNotBlank() }.takeLast(200)
        }.getOrDefault(emptyList())
    }

    override fun portSummary(): String {
        if (status()) return "本应用内核运行中"
        val occupied = listOf(7890, 9090).filter { isLocalPortInUse(it) }
        return if (occupied.isEmpty()) "可用" else "已占用：" + occupied.joinToString("、")
    }

    private fun isLocalPortInUse(port: Int): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 150)
            true
        }
    }.getOrDefault(false)

    override fun start(settings: ProxySettings): ShellResult {
        if (VpnService.prepare(ctx) != null) {
            return ShellResult(1, "vpn_permission_required", "需要授予系统 VPN 权限")
        }
        val occupied = listOf(7890, 9090).filter { isLocalPortInUse(it) }
        if (occupied.isNotEmpty()) {
            val ports = occupied.joinToString("、")
            return ShellResult(1, "port_conflict:$ports", "本地端口 $ports 已被其他应用占用")
        }
        cleanStopFile.delete()
        val result = FhVpnService.startAndWait(
            ctx = ctx,
            homeDir = dataDir.absolutePath,
            configPath = configFile.absolutePath,
            logPath = logFile.absolutePath,
            settings = settings
        )
        return if (result.isSuccess) {
            ShellResult(0, "started", "")
        } else {
            ShellResult(1, "", result.exceptionOrNull()?.message ?: "启动系统 VPN 失败")
        }
    }

    override fun stop(): ShellResult {
        runCatching { cleanStopFile.writeText("1") }
        FhVpnService.stop(ctx)
        return ShellResult(0, "stopped", "")
    }

    override fun status(): Boolean = runCatching {
        Vpncore.isCoreRunning() && Vpncore.isTunRunning()
    }.getOrDefault(false)

    override fun startProbe(): ShellResult {
        if (status()) return ShellResult(0, "main running", "")
        if (!probeConfigFile.exists()) return ShellResult(1, "", "缺少测速配置")
        val err = runCatching {
            Vpncore.init(dataDir.absolutePath, Build.VERSION.SDK_INT)
            Vpncore.startProbe(dataDir.absolutePath, probeConfigFile.absolutePath)
        }.getOrElse { it.message ?: "启动测速引擎失败" }
        return if (err.isBlank()) ShellResult(0, "probe started", "") else ShellResult(1, "", err)
    }

    override fun stopProbe(): ShellResult {
        runCatching { Vpncore.stopProbe() }
        return ShellResult(0, "probe stopped", "")
    }

    override fun probeStatus(): Boolean = runCatching {
        Vpncore.isProbeRunning()
    }.getOrDefault(false)

    override fun coreStartEpochMs(): Long = runCatching {
        Vpncore.startedAtMs()
    }.getOrDefault(0L)

    override fun syncNotifyFlag(enabled: Boolean) {
        // Non-root mode handles notifications inside the app process directly.
    }

    override fun setBootStart(enabled: Boolean, settings: ProxySettings): Boolean = true

    override fun syncIpv6Rules(): Boolean = true

    override fun syncTetherBypass(): Boolean = true

    override fun isTunHealthy(): Boolean = runCatching { Vpncore.isTunRunning() }.getOrDefault(false)

    override fun readRunningSecret(): String = runCatching {
        if (secretFile.exists()) secretFile.readText(Charsets.UTF_8).trim() else ""
    }.getOrDefault("")

    override fun pushSecret(secret: String): Boolean = runCatching {
        if (secret.isBlank()) return false
        baseDir.mkdirs()
        secretFile.writeText(secret, Charsets.UTF_8)
        true
    }.getOrDefault(false)

    override fun setPauseFlag(previousMode: String): Boolean = runCatching {
        runDir.mkdirs()
        pauseFile.writeText(previousMode, Charsets.UTF_8)
        true
    }.getOrDefault(false)

    override fun clearPauseFlag() {
        runCatching { pauseFile.delete() }
    }

    override fun cleanupStaleRouting(): Boolean = true

    override fun rebuildTun(settings: ProxySettings): Boolean = FhVpnService.rebuildActiveTun(settings)

    override fun onNetworkSwitch() {
        VpnNetworkObserver.forceRefresh()
    }

    override fun supportsInAppCoreUpdate(): Boolean = false

    override fun supportsMultiUserPerApp(): Boolean = false

    override fun extraDiagnosticRows(
        uplink: String,
        boundInterface: String,
        liveConfigAvailable: Boolean
    ): List<Pair<String, String>> {
        val permGranted = runCatching { VpnService.prepare(ctx) == null }.getOrDefault(false)
        val batteryIgnored = runCatching {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: false
        }.getOrDefault(false)
        val physicalUplink = uplink.ifBlank { VpnNetworkObserver.currentPhysicalUplink() }
        val logKb = if (logFile.exists()) logFile.length() / 1024L else 0L
        return buildList {
            add("运行模式" to "系统 VPN 模式（无需 Root）")
            add("系统 VPN 授权" to if (permGranted) "已授权" else "待首次开启时授权")
            add("后台电池优化" to if (batteryIgnored) "已设为无限制（后台更稳）" else "受系统限制（锁屏易断连，建议关闭优化）")
            add("局域网直连绕过" to if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) "系统级路由排除（Android 13+）" else "内核规则直连")
            add("内置 VPN 内核" to bundledVersion())
            add("内核状态" to when {
                liveConfigAvailable && status() -> "运行中（API 与 TUN 正常）"
                status() -> "运行中"
                else -> "未运行"
            })
            add("TCP 端口 7890 / 9090" to portSummary())
            add("底层物理网络" to physicalUplink.ifBlank { "-" })
            add("防回环机制" to "VpnService.protect + SocketHook")
            add("运行目录" to baseDir.absolutePath)
            add("内核日志大小" to "${logKb} KB")
        }
    }
}
