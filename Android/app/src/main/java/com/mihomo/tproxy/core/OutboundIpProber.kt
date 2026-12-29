package com.mihomo.tproxy.core

import com.mihomo.tproxy.model.OutboundIpState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal data class IpSourceSpec(
    val name: String,
    val url: String,
    val rich: Boolean,
    val parser: (String, Boolean) -> OutboundIpState?
)

/**
 * Staggered-race outbound IP prober inspired by FlClash / concord (`outbound_ip.rs`).
 *
 * Launches the first 2 endpoints concurrently, staggers fallback endpoints every [staggerMs],
 * cancels slower requests as soon as a complete answer arrives, and surfaces lightweight answers
 * (e.g. Cloudflare trace) immediately via [onPartial] while briefly waiting for rich Geo/ISP data.
 */
object OutboundIpProber {
    private const val CONNECT_TIMEOUT_MS = 2_500
    private const val READ_TIMEOUT_MS = 3_500
    private const val MAX_BODY_BYTES = 16 * 1024
    private const val INITIAL_PARALLEL = 2
    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    internal fun proxySources(): List<IpSourceSpec> = listOf(
        IpSourceSpec("cloudflare", "https://www.cloudflare.com/cdn-cgi/trace", rich = false, parser = ::parseCloudflareTrace),
        IpSourceSpec("ip.sb", "https://api.ip.sb/geoip", rich = true, parser = ::parseIpSb),
        IpSourceSpec("ipinfo", "https://ipinfo.io/json", rich = true, parser = ::parseIpInfo),
        IpSourceSpec("geojs", "https://get.geojs.io/v1/ip/geo.json", rich = true, parser = ::parseGeoJs),
        IpSourceSpec("ipwho", "https://ipwho.is/", rich = true, parser = ::parseIpWhoIs),
        IpSourceSpec("ident.me", "https://ident.me/json", rich = true, parser = ::parseIdentMe),
        IpSourceSpec("ipquery", "https://api.ipquery.io/?format=json", rich = true, parser = ::parseIpQuery),
        IpSourceSpec("country.is", "https://api.country.is/", rich = false, parser = ::parseCountryIs)
    )

    internal fun directSources(): List<IpSourceSpec> = listOf(
        IpSourceSpec("ipip.net", "https://myip.ipip.net/json", rich = true, parser = ::parseIpipNet),
        IpSourceSpec("baidu-qifu", "https://qifu-api.baidubce.com/ip/local/geo/v1/district", rich = true, parser = ::parseBaiduQifu),
        IpSourceSpec("cloudflare", "https://www.cloudflare.com/cdn-cgi/trace", rich = false, parser = ::parseCloudflareTrace),
        IpSourceSpec("ip.sb", "https://api.ip.sb/geoip", rich = true, parser = ::parseIpSb),
        IpSourceSpec("ipinfo", "https://ipinfo.io/json", rich = true, parser = ::parseIpInfo),
        IpSourceSpec("geojs", "https://get.geojs.io/v1/ip/geo.json", rich = true, parser = ::parseGeoJs),
        IpSourceSpec("ipwho", "https://ipwho.is/", rich = true, parser = ::parseIpWhoIs),
        IpSourceSpec("ident.me", "https://ident.me/json", rich = true, parser = ::parseIdentMe)
    )

    internal suspend fun probe(
        proxy: Proxy,
        viaProxy: Boolean,
        onPartial: ((OutboundIpState) -> Unit)? = null,
        staggerMs: Long = 500L,
        totalTimeoutMs: Long = 6_000L,
        enrichGraceMs: Long = 1_800L,
        sources: List<IpSourceSpec> = if (viaProxy) proxySources() else directSources(),
        fetcher: (suspend (IpSourceSpec) -> String?)? = null
    ): OutboundIpState = coroutineScope {
        if (sources.isEmpty()) {
            return@coroutineScope failureState(viaProxy)
        }
        val activeConns = ConcurrentHashMap.newKeySet<HttpURLConnection>()
        val results = Channel<Pair<IpSourceSpec, OutboundIpState?>>(Channel.UNLIMITED)
        val runningJobs = mutableListOf<Job>()
        val startedRich = mutableListOf<IpSourceSpec>()
        val inFlight = mutableSetOf<String>()
        var nextIdx = 0
        var activeCount = 0
        var fastPartial: OutboundIpState? = null
        var deadlineMs = System.currentTimeMillis() + totalTimeoutMs
        var nextStaggerMs = System.currentTimeMillis() + staggerMs

        val effectiveFetcher: suspend (IpSourceSpec) -> String? = fetcher ?: { spec ->
            withContext(Dispatchers.IO) {
                fetchText(spec.url, proxy, activeConns)
            }
        }

        fun launchSpec(spec: IpSourceSpec) {
            inFlight += spec.name
            if (spec.rich) startedRich += spec
            activeCount++
            val job = launch(Dispatchers.IO) {
                val parsed = runCatching {
                    val body = effectiveFetcher(spec)
                    if (body.isNullOrBlank()) null else spec.parser(body, viaProxy)
                }.getOrNull()
                results.trySend(spec to parsed)
            }
            runningJobs += job
        }

        fun launchNext(richOnly: Boolean): Boolean {
            while (nextIdx < sources.size) {
                val candidate = sources[nextIdx++]
                if (richOnly && !candidate.rich) continue
                launchSpec(candidate)
                return true
            }
            return false
        }

        fun hasMore(richOnly: Boolean): Boolean {
            for (i in nextIdx until sources.size) {
                if (!richOnly || sources[i].rich) return true
            }
            return false
        }

        try {
            repeat(INITIAL_PARALLEL.coerceAtMost(sources.size)) {
                launchNext(richOnly = false)
            }

            while (activeCount > 0) {
                val now = System.currentTimeMillis()
                val remaining = deadlineMs - now
                if (remaining <= 0L) break

                val richOnly = fastPartial != null
                val canStagger = hasMore(richOnly)
                val waitMs = if (canStagger) {
                    (nextStaggerMs - now).coerceIn(0L, remaining)
                } else {
                    remaining
                }

                val outcome = select<Pair<IpSourceSpec, OutboundIpState?>?> {
                    results.onReceive { it }
                    onTimeout(waitMs) { null }
                }

                if (outcome == null) {
                    val after = System.currentTimeMillis()
                    if (after >= deadlineMs) break
                    if (canStagger) {
                        launchNext(richOnly = fastPartial != null)
                        nextStaggerMs = after + staggerMs
                    }
                    continue
                }

                val (spec, candidate) = outcome
                activeCount--
                inFlight -= spec.name

                if (candidate != null && isValidPublicIp(candidate.ip)) {
                    val normalized = normalizeState(candidate, viaProxy)
                    if (hasRichGeo(normalized)) {
                        val merged = fastPartial?.let { mergeStates(normalized, it) } ?: normalized
                        return@coroutineScope merged.copy(loading = false, enriching = false, error = "")
                    }
                    if (fastPartial == null) {
                        val partial = normalized.copy(loading = false, enriching = true, error = "")
                        fastPartial = partial
                        onPartial?.invoke(partial)
                        val nowMs = System.currentTimeMillis()
                        deadlineMs = minOf(deadlineMs, nowMs + enrichGraceMs)
                        val richInFlight = inFlight.any { name -> startedRich.any { it.name == name } }
                        if (!richInFlight) {
                            launchNext(richOnly = true)
                            nextStaggerMs = nowMs + staggerMs
                        }
                    } else if (fastPartial.countryCode.isBlank() && normalized.countryCode.isNotBlank()) {
                        val upgraded = fastPartial.copy(
                            countryCode = normalized.countryCode,
                            country = normalized.country.ifBlank { fastPartial.country },
                            loading = false,
                            enriching = true
                        )
                        fastPartial = upgraded
                        onPartial?.invoke(upgraded)
                    }
                } else {
                    // Failed early: immediately advance queue instead of waiting for stagger tick.
                    if (launchNext(richOnly = fastPartial != null)) {
                        nextStaggerMs = System.currentTimeMillis() + staggerMs
                    }
                }
            }

            return@coroutineScope fastPartial?.copy(loading = false, enriching = false, error = "")
                ?: failureState(viaProxy)
        } finally {
            runningJobs.forEach { it.cancel() }
            activeConns.forEach { conn ->
                runCatching { conn.disconnect() }
            }
            activeConns.clear()
            results.close()
        }
    }

    private fun fetchText(
        url: String,
        proxy: Proxy,
        activeConns: MutableSet<HttpURLConnection>
    ): String? {
        val c = runCatching { URL(url).openConnection(proxy) as HttpURLConnection }.getOrNull() ?: return null
        c.connectTimeout = CONNECT_TIMEOUT_MS
        c.readTimeout = READ_TIMEOUT_MS
        c.useCaches = false
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", BROWSER_UA)
        c.setRequestProperty("Accept", "application/json, text/plain, */*")
        // Force a fresh socket so HttpURLConnection never pins requests to a previously selected proxy node.
        c.setRequestProperty("Connection", "close")
        activeConns += c
        return try {
            if (c.responseCode !in 200..299) return null
            c.inputStream.use { input ->
                val buf = ByteArray(1024)
                val out = java.io.ByteArrayOutputStream()
                var total = 0
                while (total < MAX_BODY_BYTES) {
                    val read = input.read(buf, 0, minOf(buf.size, MAX_BODY_BYTES - total))
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toString(Charsets.UTF_8.name())
            }
        } catch (_: Exception) {
            null
        } finally {
            activeConns -= c
            runCatching { c.disconnect() }
        }
    }

    private fun failureState(viaProxy: Boolean) = OutboundIpState(
        viaProxy = viaProxy,
        error = if (viaProxy) "出口 IP 探测失败，请检查当前节点" else "当前网络 IP 探测失败"
    )

    private fun hasRichGeo(state: OutboundIpState): Boolean =
        state.isp.isNotBlank() || state.asn.isNotBlank() || state.city.isNotBlank()

    private fun mergeStates(rich: OutboundIpState, partial: OutboundIpState): OutboundIpState =
        rich.copy(
            countryCode = rich.countryCode.ifBlank { partial.countryCode },
            country = rich.country.ifBlank { partial.country },
            city = rich.city.ifBlank { partial.city },
            isp = rich.isp.ifBlank { partial.isp },
            asn = rich.asn.ifBlank { partial.asn }
        )

    private fun normalizeState(state: OutboundIpState, viaProxy: Boolean): OutboundIpState {
        val cc = state.countryCode.trim().uppercase(Locale.US).takeIf {
            it.length == 2 && it[0] in 'A'..'Z' && it[1] in 'A'..'Z'
        }.orEmpty()
        val country = state.country.trim().ifBlank { countryNameFromIso(cc) }
        return state.copy(
            ip = state.ip.trim(),
            countryCode = cc,
            country = country,
            city = state.city.trim(),
            isp = state.isp.trim(),
            asn = state.asn.trim(),
            viaProxy = viaProxy
        )
    }

    internal fun countryNameFromIso(code: String): String {
        val cc = code.trim().uppercase(Locale.US)
        if (cc.length != 2 || cc[0] !in 'A'..'Z' || cc[1] !in 'A'..'Z') return ""
        return runCatching { Locale("", cc).getDisplayCountry(Locale.SIMPLIFIED_CHINESE) }
            .getOrDefault("")
            .takeUnless { it.equals(cc, ignoreCase = true) }
            .orEmpty()
    }

    internal fun isValidPublicIp(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 45) return false
        val isIpLiteral = text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == '.' || it == ':' }
        if (!isIpLiteral || (!text.contains('.') && !text.contains(':'))) return false
        val addr = runCatching { InetAddress.getByName(text) }.getOrNull() ?: return false
        return when (addr) {
            is Inet4Address -> {
                if (addr.isAnyLocalAddress ||
                    addr.isLoopbackAddress ||
                    addr.isMulticastAddress ||
                    addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress
                ) return false
                val b = addr.address
                val first = b[0].toInt() and 0xFF
                val second = b[1].toInt() and 0xFF
                // Exclude broadcast (255.255.255.255), CGNAT (100.64.0.0/10), and 0.x.x.x
                if (first == 0 || first == 255) return false
                if (first == 100 && second in 64..127) return false
                true
            }
            is Inet6Address -> {
                if (addr.isAnyLocalAddress ||
                    addr.isLoopbackAddress ||
                    addr.isMulticastAddress ||
                    addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress
                ) return false
                val first = addr.address[0].toInt() and 0xFF
                // Exclude IPv6 Unique Local Address (fc00::/7)
                if ((first and 0xFE) == 0xFC) return false
                true
            }
            else -> false
        }
    }

    internal fun parseCloudflareTrace(body: String, viaProxy: Boolean): OutboundIpState? = runCatching {
        val map = HashMap<String, String>(16)
        body.lineSequence().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) {
                map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
            }
        }
        val ip = map["ip"].orEmpty()
        if (!isValidPublicIp(ip)) return null
        val cc = map["loc"].orEmpty().uppercase(Locale.US)
        OutboundIpState(
            ip = ip,
            countryCode = cc,
            country = countryNameFromIso(cc),
            viaProxy = viaProxy
        )
    }.getOrNull()

    internal fun parseIpSb(body: String, viaProxy: Boolean): OutboundIpState? = runCatching {
        val j = JSONObject(body)
        val ip = j.optString("ip")
        if (!isValidPublicIp(ip)) return null
        val cc = j.optString("country_code").uppercase(Locale.US)
        val asnNum = j.optInt("asn", 0)
        OutboundIpState(
            ip = ip,
            countryCode = cc,
            country = j.optString("country").ifBlank { countryNameFromIso(cc) },
            city = j.optString("city"),
            isp = j.optString("isp").ifBlank { j.optString("organization") },
            asn = if (asnNum > 0) "AS$asnNum" else "",
            viaProxy = viaProxy
        )
    }.getOrNull()

    internal fun parseIpInfo(body: String, viaProxy: Boolean): OutboundIpState? = runCatching {
        val j = JSONObject(body)
        val ip = j.optString("ip")
        if (!isValidPublicIp(ip)) return null
        val cc = j.optString("country").uppercase(Locale.US)
        val org = j.optString("org")
        val asn = org.substringBefore(" ", "").takeIf { it.startsWith("AS") }.orEmpty()
        val isp = if (asn.isNotEmpty()) org.removePrefix(asn).trim() else org
        OutboundIpState(
            ip = ip,
            countryCode = cc,
            country = countryNameFromIso(cc).ifBlank { cc },
            city = j.optString("city"),
            isp = isp,
            asn = asn,
            viaProxy = viaProxy
        )
    }.getOrNull()

    internal fun parseGeoJs(body: String, viaProxy: Boolean): OutboundIpState? = runCatching {
        val j = JSONObject(body)
        val ip = j.optString("ip")
        if (!isValidPublicIp(ip)) return null
        val cc = j.optString("country_code").uppercase(Locale.US)
        val asnRaw = j.optString("asn").trim()
        val asn = when {
            asnRaw.startsWith("AS", ignoreCase = true) -> asnRaw.uppercase(Locale.US)
            asnRaw.toIntOrNull()?.let { it > 0 } == true -> "AS$asnRaw"
            else -> ""
        }
        OutboundIpState(
            ip = ip,
            countryCode = cc,
            country = j.optString("country").ifBlank { countryNameFromIso(cc) },
            city = j.optString("city"),
            isp = j.optString("organization_name").ifBlank { j.optString("organization") },
            asn = asn,
            viaProxy = viaProxy
        )
    }.getOrNull()

    internal fun parseIpWhoIs(body: String, viaProxy: Boolean): OutboundIpState? = runCatching {
        val j = JSONObject(body)
        if (!j.optBoolean("success", true)) return null
        val ip = j.optString("ip")
        if (!isValidPublicIp(ip)) return null
        val cc = j.optString("country_code").uppercase(Locale.US)
        val conn = j.optJSONObject("connection")
        val asnNum = conn?.optInt("asn", 0) ?: 0
        OutboundIpState(
            ip = ip,
            countryCode = cc,
            country = j.optString("country").ifBlank { countryNameFromIso(cc) },
            city = j.optString("city"),
            isp = conn?.optString("isp").orEmpty().ifBlank { conn?.optString("org").orEmpty() },
            asn = if (asnNum > 0) "AS$asnNum" else "",
            viaProxy = viaProxy
        )
    }.getOrNull()

    internal fun parseIdentMe(body: String, viaProxy: Boolean): OutboundIpState? = runCatching {
        val j = JSONObject(body)
        val ip = j.optString("ip")
        if (!isValidPublicIp(ip)) return null
        val cc = j.optString("cc").uppercase(Locale.US)
        val asnNum = j.optInt("asn", 0)
        OutboundIpState(
            ip = ip,
            countryCode = cc,
            country = j.optString("country").ifBlank { countryNameFromIso(cc) },
            city = j.optString("city"),
            isp = j.optString("aso"),
            asn = if (asnNum > 0) "AS$asnNum" else "",
            viaProxy = viaProxy
        )
    }.getOrNull()

    internal fun parseIpQuery(body: String, viaProxy: Boolean): OutboundIpState? = runCatching {
        val j = JSONObject(body)
        val ip = j.optString("ip")
        if (!isValidPublicIp(ip)) return null
        val loc = j.optJSONObject("location")
        val ispObj = j.optJSONObject("isp")
        val cc = loc?.optString("country_code").orEmpty().uppercase(Locale.US)
        val asnRaw = ispObj?.optString("asn").orEmpty().trim()
        val asn = when {
            asnRaw.startsWith("AS", ignoreCase = true) -> asnRaw.uppercase(Locale.US)
            asnRaw.toIntOrNull()?.let { it > 0 } == true -> "AS$asnRaw"
            else -> ""
        }
        OutboundIpState(
            ip = ip,
            countryCode = cc,
            country = loc?.optString("country").orEmpty().ifBlank { countryNameFromIso(cc) },
            city = loc?.optString("city").orEmpty(),
            isp = ispObj?.optString("isp").orEmpty().ifBlank { ispObj?.optString("org").orEmpty() },
            asn = asn,
            viaProxy = viaProxy
        )
    }.getOrNull()

    internal fun parseCountryIs(body: String, viaProxy: Boolean): OutboundIpState? = runCatching {
        val j = JSONObject(body)
        val ip = j.optString("ip")
        if (!isValidPublicIp(ip)) return null
        val cc = j.optString("country").uppercase(Locale.US)
        OutboundIpState(
            ip = ip,
            countryCode = cc,
            country = countryNameFromIso(cc),
            viaProxy = viaProxy
        )
    }.getOrNull()

    internal fun parseIpipNet(body: String, viaProxy: Boolean): OutboundIpState? = runCatching {
        val j = JSONObject(body)
        val data = j.optJSONObject("data") ?: return null
        val ip = data.optString("ip")
        if (!isValidPublicIp(ip)) return null
        val loc = data.optJSONArray("location")
        val country = loc?.optString(0).orEmpty()
        val region = loc?.optString(1).orEmpty()
        val city = loc?.optString(2).orEmpty().ifBlank { region }
        val isp = loc?.optString(4).orEmpty()
        val cc = if (country.contains("中国") || country.equals("China", true)) "CN" else ""
        OutboundIpState(
            ip = ip,
            countryCode = cc,
            country = country,
            city = city,
            isp = isp,
            asn = "",
            viaProxy = viaProxy
        )
    }.getOrNull()

    internal fun parseBaiduQifu(body: String, viaProxy: Boolean): OutboundIpState? = runCatching {
        val j = JSONObject(body)
        if (!j.optString("code").equals("Success", ignoreCase = true)) return null
        val ip = j.optString("ip")
        if (!isValidPublicIp(ip)) return null
        val data = j.optJSONObject("data") ?: return null
        val country = data.optString("country")
        val areaCode = data.optString("areacode").trim().uppercase(Locale.US)
        val cc = when {
            areaCode.length == 2 && areaCode[0] in 'A'..'Z' && areaCode[1] in 'A'..'Z' -> areaCode
            country.contains("中国") || country.equals("China", true) -> "CN"
            else -> ""
        }
        val city = data.optString("city").ifBlank { data.optString("prov") }
        val isp = data.optString("isp").ifBlank { data.optString("owner") }
        val asnRaw = data.optString("asnumber").trim()
        val asn = when {
            asnRaw.startsWith("AS", ignoreCase = true) -> asnRaw.uppercase(Locale.US)
            asnRaw.toIntOrNull()?.let { it > 0 } == true -> "AS$asnRaw"
            else -> ""
        }
        OutboundIpState(
            ip = ip,
            countryCode = cc,
            country = country.ifBlank { countryNameFromIso(cc) },
            city = city,
            isp = isp,
            asn = asn,
            viaProxy = viaProxy
        )
    }.getOrNull()
}
