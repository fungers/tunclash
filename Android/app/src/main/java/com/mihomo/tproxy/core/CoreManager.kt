package com.mihomo.tproxy.core

import android.content.Context
import com.mihomo.tproxy.model.ProxySettings
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Owns the on-device runtime: binary, geo databases, generated config, control
 * script and the boot hook. Everything privileged goes through RootShell.
 */
class CoreManager(private val ctx: Context) {

    companion object {
        const val DIR = "/data/adb/mihomo_tproxy"
        const val BIN = "$DIR/bin/mihomo"
        const val CONFIG = "$DIR/data/config.yaml"
        const val PROBE_CONFIG = "$DIR/data/probe.yaml"
        const val PROBE_PORT = 19090
        const val LOG = "$DIR/logs/core.log"
        const val CTL = "$DIR/ctl.sh"

        /**
         * One-step rollback slot kept around a core update in case the new build won't start.
         * It is gzip-compressed (61MB binary ≈ 13MB) and overwritten on every update, so the
         * on-disk cost is bounded no matter how many times the user updates.
         */
        const val BIN_PREV = "$DIR/bin/mihomo.prev.gz"
        const val VERSION_PREV = "$DIR/.version.prev"

        /** Last resort only: the real number is read from the binary or assets/core.version. */
        const val BUNDLED_FALLBACK = "1.19.36"

        const val BOOT_SCRIPT = "/data/adb/service.d/99-mihomo-tproxy.sh"

        private val VERSION_RE = Regex("""v?(\d+\.\d+\.\d+)""")
    }

    private val stage: File by lazy {
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "stage").apply { mkdirs() }
    }

    fun ensureDirs(): Boolean =
        RootShell.exec("mkdir -p $DIR/bin $DIR/geo $DIR/config $DIR/logs $DIR/run $DIR/data && chmod 755 $DIR $DIR/bin").ok

    fun binaryExists(): Boolean = RootShell.exec("test -x " + BIN + " && echo yes", 8).out.contains("yes")

    fun installedVersion(): String {
        val r = RootShell.exec("cat $DIR/.version 2>/dev/null", 8)
        return r.out.trim()
    }

    fun wasStoppedManually(): Boolean = RootShell.exec("test -f $DIR/run/clean_stop", 5).ok

    /** 仅迁移上一版内置内核，沿用在线更新的架构、版本校验和回滚流程。 */
    fun upgradePreviousBundle(): Boolean {
        if (installedVersion().removePrefix("v") != "1.19.35" || binaryVersion() != "1.19.35") return true
        return runCatching {
            withBundledCore { installBinaryStream(it, bundledVersion()) }
        }.getOrDefault(false)
    }

    /**
     * Version of the core that shipped inside this APK. fetch-deps.sh writes
     * assets/core.version from the release it downloaded, so the app never has
     * to guess (or hardcode) which binary it is carrying.
     */
    fun bundledVersion(): String = runCatching {
        ctx.assets.open("core.version").bufferedReader().use { it.readText() }.trim().removePrefix("v")
    }.getOrDefault("").ifBlank { BUNDLED_FALLBACK }

    /** Version the installed binary reports; null when it cannot be executed. */
    fun binaryVersion(): String? {
        val out = RootShell.exec(BIN + " -v 2>/dev/null", 12).out
        return VERSION_RE.find(out)?.groupValues?.get(1)
    }

    fun installCore(onStep: (String) -> Unit): Result<String> {
        if (!RootShell.hasRoot()) return Result.failure(Exception("未获得 Root 权限"))
        onStep("准备目录")
        if (!ensureDirs()) return Result.failure(Exception("无法创建运行时目录"))
        if (!binaryExists()) {
            onStep("写入 mihomo 内核 (arm64)")
            if (!pushBundledCore("$DIR/bin/mihomo", 0b111101101)) return Result.failure(Exception("内核安装失败"))
        }
        onStep("写入 geo 数据库")
        pushAssetRaw("geoip.metadb", "$DIR/data/geoip.metadb", 0b110100100)
        pushAssetRaw("geosite.dat", "$DIR/data/geosite.dat", 0b110100100)
        onStep("写入控制脚本")
        if (!syncControlScript()) return Result.failure(Exception("控制脚本安装失败，请重试"))
        RootShell.exec("touch $LOG")
        val version = binaryVersion() ?: bundledVersion()
        RootShell.exec("printf '%s' '" + version + "' > $DIR/.version")
        onStep("完成")
        return Result.success("内核 " + version + " 就绪")
    }

    /**
     * Keeps `/data/adb/mihomo_tproxy/ctl.sh` aligned with the APK asset so upgrades
     * automatically pick up bug fixes and the root-side network watcher.
     */
    @Synchronized
    fun syncControlScript(): Boolean = runCatching {
        val ctl = ctx.assets.open("ctl.sh").readBytes()
        val expectedSha = sha256Hex(ctl)
        val remoteSha = RootShell.exec("sha256sum '$CTL' 2>/dev/null | cut -d' ' -f1", 8).out.trim()
        if (remoteSha.equals(expectedSha, ignoreCase = true)) return true
        // 验证候选脚本后再原子替换，运行中的内核只交接守护进程。
        val next = "$CTL.next"
        if (!pushBytes(next, ctl, 0b111101101)) return false
        val result = RootShell.exec(
            "test \"\$(sha256sum '$next' | cut -d' ' -f1)\" = '$expectedSha' && " +
                "sh -n '$next' && sh '$next' activate-script",
            25
        )
        result.ok && result.out.contains("script activated")
    }.getOrDefault(false)

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Staging file path for streaming a downloaded core .gz archive without heap spikes. */
    fun createUpdateStagingFile(): File = File(stage, "core.download.gz")

    /**
     * Replaces the core from a downloaded .gz file via streaming (avoids loading the full
     * archive into heap). The candidate is executed from a staging path before atomic rename,
     * so validation and I/O failures leave the installed core untouched.
     */
    fun installBinaryGzFile(gzFile: File, version: String): Boolean = runCatching {
        gzFile.inputStream().use { gz -> GZIPInputStream(gz).use { installBinaryStream(it, version) } }
    }.getOrDefault(false)

    private fun installBinaryStream(input: InputStream, version: String): Boolean {
        val candidate = File(stage, "core.update")
        try {
            val extracted = runCatching {
                candidate.outputStream().use { output -> input.copyTo(output) }
                true
            }.getOrDefault(false)
            if (!extracted || candidate.length() < 1_000_000L) return false
            val header = readElfHeader(candidate) ?: return false
            if (!isElf64Arm64(header)) return false
            val staged = BIN + ".new"
            val expected = version.trim().removePrefix("v")
            val real = runCatching {
                if (!pushFile(candidate, staged, 0b111101101)) return@runCatching null
                val out = RootShell.exec("'$staged' -v 2>/dev/null", 20)
                if (!out.ok) return@runCatching null
                VERSION_RE.find(out.out)?.groupValues?.get(1)
            }.getOrNull()
            if (real == null || (expected.isNotBlank() && real != expected)) {
                RootShell.exec("rm -f '$staged'", 8)
                return false
            }
            // A failed backup must not consume the only known-good rollback slot.
            if (binaryExists() && !backupInstalledCore()) {
                RootShell.exec("rm -f '$staged'", 8)
                return false
            }
            val installed = RootShell.exec("mv -f '$staged' '$BIN' && echo ok", 30)
            if (!installed.ok || !installed.out.contains("ok") || binaryVersion() != real) {
                RootShell.exec("rm -f '$staged'", 8)
                // mv may already have replaced the installed file; never leave a
                // mismatched binary behind merely because a later check failed.
                if (hasBackup()) restoreBackup()
                return false
            }
            val saved = RootShell.exec(
                "printf '%s' '" + real + "' > '" + DIR + "/.version.new' && " +
                    "mv -f '" + DIR + "/.version.new' '" + DIR + "/.version' && echo ok", 8
            )
            if (!saved.ok || !saved.out.contains("ok")) {
                if (hasBackup()) restoreBackup()
                return false
            }
            return true
        } finally {
            candidate.delete()
        }
    }

    private fun readElfHeader(file: File): ByteArray? = runCatching {
        val buf = ByteArray(64)
        var offset = 0
        file.inputStream().use { input ->
            while (offset < buf.size) {
                val n = input.read(buf, offset, buf.size - offset)
                if (n <= 0) break
                offset += n
            }
        }
        if (offset >= 64) buf else null
    }.getOrNull()

    internal fun isElf64Arm64(raw: ByteArray): Boolean {
        if (raw.size < 64) return false
        return raw[0] == 0x7f.toByte() && raw[1] == 'E'.code.toByte() &&
            raw[2] == 'L'.code.toByte() && raw[3] == 'F'.code.toByte() &&
            raw[4].toInt() == 2 && raw[5].toInt() == 1 &&
            // e_type ET_DYN/ET_EXEC, e_machine EM_AARCH64 (183), little endian.
            (raw[16].toInt() and 0xff).let { it == 2 || it == 3 } &&
            raw[17].toInt() == 0 && (raw[18].toInt() and 0xff) == 183 &&
            raw[19].toInt() == 0
    }

    /**
     * Copies the currently installed binary into the single rollback slot (gzip-compressed).
     * The slot always holds exactly one previous version, so repeated updates cannot pile up.
     */
    fun backupInstalledCore(): Boolean {
        if (!binaryExists()) return false
        // Refuse to spend the last free space on a rollback copy that may not fit.
        val freeKb = RootShell.exec("df -k $DIR 2>/dev/null | tail -n 1 | awk '{print \$4}'", 8)
            .out.trim().toLongOrNull() ?: -1L
        if (freeKb in 1..102400L) return false
        val r = RootShell.exec(
            "gzip -c $BIN > $BIN_PREV.tmp && mv -f $BIN_PREV.tmp $BIN_PREV && " +
                "(cp -f $DIR/.version $VERSION_PREV 2>/dev/null || true) && echo ok",
            90
        )
        return r.ok && r.out.contains("ok")
    }

    fun hasBackup(): Boolean = RootShell.exec("test -s $BIN_PREV && echo yes", 8).out.contains("yes")

    /** Restores the previous binary; returns true when the slot was applied. */
    fun restoreBackup(): Boolean {
        if (!hasBackup()) return false
        val r = RootShell.exec(
            "gunzip -c $BIN_PREV > $BIN.tmp && chmod 755 $BIN.tmp && mv -f $BIN.tmp $BIN && " +
                "([ ! -f $VERSION_PREV ] || (cp -f $VERSION_PREV $DIR/.version.restore && " +
                "mv -f $DIR/.version.restore $DIR/.version)) && echo ok",
            90
        )
        return r.ok && r.out.contains("ok") && binaryVersion() != null
    }

    /** Drops the rollback slot once the new core has proven it can start. */
    fun clearBackup() {
        RootShell.exec("rm -f $BIN_PREV $VERSION_PREV $DIR/bin/mihomo.prev", 8)
    }

    /** Runs "mihomo -t" so a broken subscription can never take the running core down. */
    fun validateConfig(yaml: String): Pair<Boolean, String> {
        if (!pushBytes(DIR + "/data/.validate.yaml", yaml.toByteArray(), 0b110100100)) {
            return false to "无法写入校验文件"
        }
        val r = RootShell.exec(BIN + " -t -d " + DIR + "/data -f " + DIR + "/data/.validate.yaml 2>&1", 45)
        val out = r.out.trim()
        val ok = out.contains("test is successful")
        return ok to out
    }

    fun writeConfig(yaml: String): Boolean {
        if (!pushBytes(CONFIG, yaml.toByteArray(), 0b110100100)) return false
        return true
    }

    fun writeProbeConfig(yaml: String): Boolean =
        pushBytes(PROBE_CONFIG, yaml.toByteArray(), 0b110100100)

    fun readConfig(): String = RootShell.exec("cat $CONFIG 2>/dev/null", 10).out

    /**
     * Reads a cached file under `$DIR/data/` (such as a `proxy-providers` file like
     * `./proxies/remote_provider.yml`) so offline node previews include provider nodes.
     */
    fun readDataFile(relativePath: String): String? {
        val clean = relativePath.trim().removePrefix("./").trimStart('/')
        if (clean.isBlank() || clean.contains("..") || clean.contains('\'') || clean.contains('\n')) return null
        val r = RootShell.exec("cat '$DIR/data/$clean' 2>/dev/null", 8)
        return r.out.takeIf { r.ok && it.isNotBlank() }
    }

    fun tailLog(): List<String> {
        // 限制单条超长记录造成的内存开销，当前文件为空时读取上次运行的日志。
        val result = RootShell.exec(
            "if [ -s '$LOG' ]; then tail -c 262144 '$LOG'; " +
                "elif [ -s '$LOG.old' ]; then tail -c 262144 '$LOG.old'; fi | tail -n 200",
            8
        )
        return if (result.ok) result.out.lines().filter { it.isNotBlank() } else emptyList()
    }

    fun portSummary(): String {
        val result = RootShell.exec("sh $CTL check-ports", 8)
        if (!result.ok) return "检测失败"
        return when (val ports = result.out.trim()) {
            "running" -> "本应用内核运行中"
            "available" -> "可用"
            else -> if (ports.startsWith("7890 ") || ports.startsWith("9090 ")) {
                "已占用：" + ports.replace("\n", "、")
            } else "未能确认"
        }
    }

    fun start(): ShellResult = RootShell.exec("sh $CTL start", 25)

    fun stop(): ShellResult = RootShell.exec("sh $CTL stop", 25)

    fun status(): Boolean = RootShell.exec("sh $CTL status", 10).out.contains("running")

    fun startProbe(): ShellResult = RootShell.exec("sh $CTL start-probe", 15)

    fun stopProbe(): ShellResult = RootShell.exec("sh $CTL stop-probe", 10)

    fun probeStatus(): Boolean = RootShell.exec("sh $CTL probe-status", 8).out.contains("running")

    /**
     * Real wall-clock start timestamp (ms) of the currently running Mihomo process,
     * derived from `core.pid`'s mtime so uptime survives app restarts.
     */
    fun coreStartEpochMs(): Long {
        val sec = RootShell.exec("stat -c %Y $DIR/run/core.pid 2>/dev/null", 8).out.trim().toLongOrNull()
        return if (sec != null && sec > 1_000_000_000L) sec * 1000L else 0L
    }

    /** Syncs the background handoff notification toggle with root-side `ctl.sh netwatch`. */
    fun syncNotifyFlag(enabled: Boolean) {
        if (enabled) {
            RootShell.exec("rm -f $DIR/no_net_notify", 8)
        } else {
            RootShell.exec("touch $DIR/no_net_notify", 8)
        }
    }

    fun setBootStart(enabled: Boolean, settings: ProxySettings): Boolean {
        if (!enabled) {
            RootShell.exec("rm -f $BOOT_SCRIPT " + DIR + "/auto_start")
            return true
        }
        pushBytes(DIR + "/auto_start", "1".toByteArray(), 0b110100100)
        val script = """
            #!/system/bin/sh
            # generated by Mihomo TProxy: wait for boot + live uplink, avoid racing module service.sh.
            MOD=/data/adb/modules/mihomo_tproxy
            if [ -f "${'$'}MOD/service.sh" ] && [ ! -f "${'$'}MOD/disable" ] && [ ! -f "${'$'}MOD/remove" ]; then
              exit 0
            fi
            n=0
            while [ ${'$'}n -lt 60 ]; do
              [ "${'$'}(getprop sys.boot_completed 2>/dev/null)" = "1" ] && break
              sleep 1
              n=${'$'}((n+1))
            done
            sleep 2
            n=0
            while [ ${'$'}n -lt 30 ]; do
              if ip -4 rule show 2>/dev/null | grep -qE '^31000:.*lookup|lookup (wlan0|wifi|rmnet|v4-rmnet|ccmni|wwan|pdp|eth|usb|rndis)'; then break; fi
              sleep 1
              n=${'$'}((n+1))
            done
            if sh $CTL status 2>/dev/null | grep -q running; then exit 0; fi
            n=0
            while [ ${'$'}n -lt 3 ]; do
              sh $CTL start
              sleep 2
              if sh $CTL status 2>/dev/null | grep -q running; then exit 0; fi
              sleep ${'$'}((3 * (n + 1)))
              n=${'$'}((n+1))
            done
            sh $CTL cleanup >/dev/null 2>&1
            exit 1
        """.trimIndent() + "\n"
        val ok = pushBytes(BOOT_SCRIPT, script.toByteArray(), 0b111101101)
        return ok
    }

    /** Re-applies TUN-scoped ip6tables rules after hot-reloading an IPv6 toggle change. */
    fun syncIpv6Rules(): Boolean = RootShell.exec("sh $CTL sync-ipv6", 15).ok

    /** Re-applies hotspot/tethering iif bypass rules after a config reload rebuilds TUN rules. */
    fun syncTetherBypass(): Boolean = RootShell.exec("sh $CTL sync-tether", 10).ok

    /** Verifies mihomo0 and policy routing table 2022 are intact after a hot reload. */
    fun isTunHealthy(): Boolean {
        val r = RootShell.exec(
            "ip link show mihomo0 >/dev/null 2>&1 && ip -4 rule show 2>/dev/null | grep -q 'lookup 2022' && echo ok",
            8
        )
        return r.ok && r.out.contains("ok")
    }

    /** Reads the controller secret currently on disk (config.yaml first, then $DIR/secret). */
    fun readRunningSecret(): String {
        val fromCfg = RootShell.exec(
            "sed -n 's/^secret:[[:space:]]*//p' '$CONFIG' 2>/dev/null | head -n 1 | tr -d \"\\\"'\\r\"",
            8
        ).out.trim()
        if (fromCfg.isNotBlank()) return fromCfg
        return RootShell.exec("cat '$DIR/secret' 2>/dev/null | tr -d \"\\r\\n\"", 8).out.trim()
    }

    /** Keeps $DIR/secret equal to the controller secret written into config.yaml. */
    fun pushSecret(secret: String): Boolean {
        if (secret.isBlank()) return false
        return pushBytes(DIR + "/secret", secret.toByteArray(), 0b110000000)
    }

    /** WebUI and module scripts share this flag, so both show the same pause state. */
    fun setPauseFlag(previousMode: String): Boolean =
        RootShell.exec(
            "mkdir -p $DIR/run && printf '%s' '" + previousMode + "' > $DIR/run/paused",
            8
        ).ok

    fun clearPauseFlag() {
        RootShell.exec("rm -f $DIR/run/paused", 8)
    }

    /**
     * Restores direct networking when no core is running but policy routing/TUN state
     * from a previous run is still installed. A crashed core leaves rules that drop
     * every packet, which looks exactly like "the phone has no network".
     */
    fun cleanupStaleRouting(): Boolean {
        if (status()) return false
        return RootShell.exec("sh $CTL cleanup", 15).ok
    }

    // ---------- privileged file push ----------

    /**
     * aapt decompresses assets whose name ends with .gz and drops the suffix at
     * package time, so the shipped APK contains "mihomo" even though the build
     * put "mihomo.gz" in src/main/assets. Try the gz spelling first and fall
     * back to the raw one instead of depending on aapt's behaviour.
     */
    private fun withBundledCore(block: (InputStream) -> Boolean): Boolean {
        val gz = runCatching { ctx.assets.open("mihomo.gz") }.getOrNull()
        if (gz == null) return ctx.assets.open("mihomo").use(block)
        return gz.use { GZIPInputStream(it).use(block) }
    }

    private fun pushBundledCore(dest: String, mode: Int): Boolean {
        val tmp = File(stage, "core.tmp")
        return try {
            runCatching {
                withBundledCore { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                    tmp.length() >= 1_000_000 && pushFile(tmp, dest, mode)
                }
            }.getOrDefault(false)
        } finally {
            tmp.delete()
        }
    }

    private fun pushAssetRaw(asset: String, dest: String, mode: Int): Boolean {
        val tmp = File(stage, File(asset).name)
        return try {
            runCatching {
                ctx.assets.open(asset).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                pushFile(tmp, dest, mode)
            }.getOrDefault(false)
        } finally {
            tmp.delete()
        }
    }

    private fun pushFile(src: File, dest: String, mode: Int): Boolean {
        val staged = src.absolutePath
        val oct = Integer.toOctalString(mode)
        val r = RootShell.exec(
            "mkdir -p \$(dirname '" + dest + "') && cp -f '" + staged + "' '" + dest + "' && chmod " + oct + " '" + dest + "'",
            90
        )
        if (r.ok && sizeOf(dest) == src.length()) return true
        return pushStdin(dest, src.readBytes(), mode)
    }

    fun pushBytes(dest: String, bytes: ByteArray, mode: Int = 0b110100100): Boolean {
        if (pushStdin(dest, bytes, mode) && sizeOf(dest) == bytes.size.toLong()) return true
        val f = File(stage, "upload.tmp")
        return try {
            runCatching { f.writeBytes(bytes); pushFile(f, dest, mode) }.getOrDefault(false)
        } finally {
            f.delete()
        }
    }

    private fun pushStdin(dest: String, bytes: ByteArray, mode: Int): Boolean {
        val oct = Integer.toOctalString(mode)
        val cmd = "mkdir -p \$(dirname '" + dest + "') && cat > '" + dest + "' && chmod " + oct + " '" + dest + "'"
        return RootShell.exec(cmd, 240, bytes).ok
    }

    private fun sizeOf(dest: String): Long =
        RootShell.exec("wc -c < '" + dest + "' 2>/dev/null", 10).out.trim().toLongOrNull() ?: -1L
}
