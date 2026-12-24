package com.mihomo.tproxy.core

import com.mihomo.tproxy.model.GroupInfo
import com.mihomo.tproxy.model.NodeInfo
import com.mihomo.tproxy.model.ProxiesUiState
import com.mihomo.tproxy.model.ProxySettings

/**
 * Turns whatever the user imported (Clash YAML, share links, several
 * subscriptions) into a single mihomo config with our runtime overrides.
 */
object ConfigComposer {

    const val TARGET = "🚀 节点选择"
    const val AUTO = "♻️ 自动选择"
    const val FALLBACK = "🔯 故障转移"
    const val BALANCE = "⚖️ 负载均衡"
    const val AI = "🤖 AI"
    const val STREAM = "📺 流媒体"
    const val TELEGRAM = "✈️ Telegram"
    const val GAME = "🎮 游戏"
    const val APPLE = "🍎 Apple"
    const val MICROSOFT = "Ⓜ️ Microsoft"

    data class Node(val block: String, val name: String, val type: String, val server: String, val port: String) {
        val key: String get() = type + "|" + server + "|" + port + "|" + Yaml.field(block, "uuid") + Yaml.field(block, "password")
    }

    private data class Region(val label: String, val flag: String)

    private fun regionOf(name: String): Region? {
        val n = name.lowercase()
        fun has(vararg ks: String) = ks.any { n.contains(it) }
        return when {
            has("香港", "hong kong", "hk", "深港", "沪港") -> Region("香港", "🇭🇰")
            has("台湾", "台北", "taiwan", "tw", "新北") -> Region("台湾", "🇹🇼")
            has("日本", "东京", "大阪", "japan", "jp", "tokyo", "osaka") -> Region("日本", "🇯🇵")
            has("新加坡", "狮城", "singapore", "sg") -> Region("新加坡", "🇸🇬")
            has("美国", "洛杉矶", "圣何塞", "西雅图", "纽约", "united states", "usa", "us ", "los angeles") -> Region("美国", "🇺🇸")
            has("韩国", "首尔", "korea", "kr", "seoul") -> Region("韩国", "🇰🇷")
            has("英国", "伦敦", "united kingdom", "uk", "london") -> Region("英国", "🇬🇧")
            has("德国", "法兰克福", "germany", "de ") -> Region("德国", "🇩🇪")
            has("法国", "巴黎", "france", "fr ") -> Region("法国", "🇫🇷")
            has("荷兰", "阿姆斯特丹", "netherlands", "nl") -> Region("荷兰", "🇳🇱")
            has("加拿大", "canada", "ca ") -> Region("加拿大", "🇨🇦")
            has("澳大利亚", "悉尼", "australia", "au ") -> Region("澳大利亚", "🇦🇺")
            has("俄罗斯", "russia", "ru ") -> Region("俄罗斯", "🇷🇺")
            has("土耳其", "turkey", "tr ") -> Region("土耳其", "🇹🇷")
            has("印度", "india", "in ") -> Region("印度", "🇮🇳")
            has("马来西亚", "malaysia", "my ") -> Region("马来西亚", "🇲🇾")
            has("泰国", "thailand", "th ") -> Region("泰国", "🇹🇭")
            has("越南", "vietnam", "vn ") -> Region("越南", "🇻🇳")
            has("菲律宾", "philippines", "ph ") -> Region("菲律宾", "🇵🇭")
            has("印尼", "印度尼西亚", "indonesia", "id ") -> Region("印尼", "🇮🇩")
            has("阿根廷", "argentina") -> Region("阿根廷", "🇦🇷")
            has("巴西", "brazil") -> Region("巴西", "🇧🇷")
            has("迪拜", "dubai", "阿联酋") -> Region("阿联酋", "🇦🇪")
            has("瑞士", "swiss") -> Region("瑞士", "🇨🇭")
            has("瑞典", "sweden") -> Region("瑞典", "🇸🇪")
            has("波兰", "poland") -> Region("波兰", "🇵🇱")
            has("乌克兰", "ukraine") -> Region("乌克兰", "🇺🇦")
            has("中国", "回国", "china") -> Region("中国", "🇨🇳")
            else -> null
        }
    }

    // ---------------------------------------------------------------- header

    /**
     * System UIDs for Android tethering DNS proxy (AID_DNS_TETHER = 1052, dnsmasq)
     * and NetworkStack (AID_NETWORK_STACK = 1073). Excluding them from the TUN ensures
     * hotspot DNS queries bypass fake-ip hijack and return real IPs, while ctl.sh adds
     * an iif bypass rule so forwarded hotspot traffic uses Android's native tether route.
     */
    private val TETHER_EXCLUDE_UIDS = setOf(1052, 1073)

    private val PURE_IP_DOMESTIC_DNS = listOf("223.5.5.5", "119.29.29.29")
    private val PURE_IP_DIRECT_DNS = listOf(
        "https://223.5.5.5/dns-query",
        "https://1.12.12.12/dns-query",
        "223.5.5.5",
        "119.29.29.29"
    )
    private val DOMESTIC_POLICY_DNS = listOf("https://223.5.5.5/dns-query", "223.5.5.5", "119.29.29.29")

    /**
     * Pins built-in domestic resolvers to DIRECT so domestic DNS never loops through
     * a proxy in global mode or third-party rule sets, and disables AAAA lookups when
     * IPv6 proxy is off so IPv4-only links never dial unreachable IPv6 addresses.
     */
    private fun tagDomesticDns(servers: List<String>, ipv6: Boolean, pinDirect: Boolean): List<String> {
        val params = buildList {
            if (pinDirect) add("DIRECT")
            if (!ipv6) add("disable-ipv6=true")
        }
        if (params.isEmpty()) return servers
        val suffix = "#" + params.joinToString("&")
        return servers.map { s -> if ('#' in s) s else s + suffix }
    }

    private fun dnsServers(s: ProxySettings): List<String> {
        val primary = when (s.dnsPreset) {
            "google" -> listOf("https://8.8.8.8/dns-query", "8.8.8.8")
            "cf" -> listOf("https://1.1.1.1/dns-query", "1.1.1.1")
            "custom" -> s.customDns.split(",", "\n").map { it.trim() }.filter { it.isNotBlank() }
                .ifEmpty { tagDomesticDns(listOf("https://223.5.5.5/dns-query"), s.ipv6, pinDirect = true) }
            else -> tagDomesticDns(
                listOf("https://223.5.5.5/dns-query", "https://1.12.12.12/dns-query"),
                s.ipv6,
                pinDirect = true
            )
        }
        val domesticFallback = tagDomesticDns(DOMESTIC_POLICY_DNS, s.ipv6, pinDirect = true)
        return (primary + domesticFallback).distinct()
    }

    private fun header(s: ProxySettings, uplinkInterface: String = ""): String {
        val dns = dnsServers(s)
        val b = StringBuilder()
        // Marker read by module/gen.sh: the WebUI must not silently drop App rules.
        b.append("# managed-by: tunclash-app\n")
        b.append("mixed-port: 7890\n")
        b.append("allow-lan: false\n")
        b.append("bind-address: 127.0.0.1\n")
        if (uplinkInterface.isNotBlank()) {
            // Pin the validated physical uplink from millisecond 0 so PUT /configs reloads
            // never drop interface-name to "" and trigger a 10s DNS resolution stall.
            b.append("interface-name: ").append(Yaml.quote(uplinkInterface)).append("\n")
        }
        val cfgMode = when (s.mode) {
            "global", "direct" -> s.mode
            else -> "rule"
        }
        b.append("mode: ").append(cfgMode).append("\n")
        b.append("log-level: ").append(s.logLevel).append("\n")
        // Keep top-level ipv6: true so sing-tun always installs IPv6 TUN routes & ip -6 rules
        // for proxied/whitelisted apps; otherwise on dual-stack 5G networks, app IPv6 traffic
        // bypasses mihomo0 completely and stalls directly against the firewall. When s.ipv6 is
        // false, dns.ipv6 stays false (+ #disable-ipv6=true on domestic DNS to avoid AAAA storms)
        // and ip6tables -o mihomo0 REJECT + IP-CIDR6,::/0,REJECT immediately bounce app IPv6 to
        // IPv4 without touching IMS/VoLTE.
        b.append("ipv6: true\n")
        // Bit 24 (0x1000000) sits cleanly above Android Netd's fwmark bits (0..19) and below
        // ADBlocker's marks (bits 26..27); paired with ctl.sh pref 8920 bypass it guarantees
        // mihomo's own sockets never loop back into mihomo0 even while offline / switching.
        b.append("routing-mark: 16777216\n")
        b.append("unified-delay: true\n")
        b.append("tcp-concurrent: true\n")
        b.append("keep-alive-idle: 15\n")
        b.append("keep-alive-interval: 15\n")
        b.append("find-process-mode: always\n")
        b.append("external-controller: 127.0.0.1:9090\n")
        b.append("secret: ").append(Yaml.quote(s.secret)).append("\n")
        b.append("geodata-mode: false\n")
        b.append("geo-auto-update: false\n")
        val useRedirHost = s.perAppEnabled
        b.append("profile:\n  store-selected: true\n  store-fake-ip: ").append(!useRedirHost).append("\n")
        b.append("sniffer:\n")
        b.append("  enable: true\n")
        b.append("  force-dns-mapping: true\n")
        b.append("  parse-pure-ip: true\n")
        b.append("  override-destination: true\n")
        b.append("  sniff:\n")
        b.append("    TLS:\n      ports: [443, 8443]\n")
        b.append("    HTTP:\n      ports: [80, 8080-8880]\n")
        b.append("    QUIC:\n      ports: [443, 8443]\n")
        b.append("tun:\n")
        b.append("  enable: true\n")
        // On Android, sing-tun's `include-uid` rule emits `uidrange 0-<min-1> goto 9010`,
        // which bypasses UID 0 (mihomo's own system TCP stack listener) and breaks all TCP
        // handshakes under `mixed`/`system` stacks. Force `gvisor` (full user-space TCP+UDP)
        // in whitelist mode so selected apps & multi-user clones work reliably while
        // unselected apps stay completely outside the TUN.
        val effectiveStack = if (s.perAppEnabled && s.perAppWhitelist) "gvisor" else s.tunStack
        b.append("  stack: ").append(effectiveStack).append("\n")
        b.append("  device: mihomo0\n")
        b.append("  ipv6: true\n")
        b.append("  auto-route: true\n")
        // App NetworkMonitor + ctl.sh netwatch pin the live Android default uplink explicitly;
        // sing-tun's built-in netlink monitor misreads Android Netd policy routing and flips
        // onto IPv6-only VoLTE/IMS interfaces (rmnet_data0/1/2), cancelling in-flight DNS/TCP.
        b.append("  auto-detect-interface: false\n")
        b.append("  dns-hijack:\n    - any:53\n")
        if (s.perAppEnabled && s.perAppWhitelist) {
            b.append("  include-uid:\n")
            // When whitelist mode is enabled with no apps selected yet, pin an unused sentinel UID
            // instead of falling back to global capture so non-selected apps stay completely direct.
            val uids = s.perAppUids.ifEmpty { setOf(999999) }
            uids.sorted().forEach { b.append("    - ").append(it).append("\n") }
        } else {
            val excluded = if (s.perAppEnabled && !s.perAppWhitelist) {
                TETHER_EXCLUDE_UIDS + s.perAppUids
            } else {
                TETHER_EXCLUDE_UIDS
            }
            b.append("  exclude-uid:\n")
            excluded.sorted().forEach { b.append("    - ").append(it).append("\n") }
        }
        b.append("  mtu: ").append(s.mtu).append("\n")
        b.append("dns:\n")
        b.append("  enable: true\n")
        b.append("  listen: 127.0.0.1:1053\n")
        b.append("  ipv6: ").append(s.ipv6).append("\n")
        if (useRedirHost) {
            // Root TUN shares Android netd's global DNS cache across ALL apps (no per-VPN netId).
            // In per-app mode (whitelist or blacklist), fake-ip (198.18.0.x) poisons netd so
            // unselected apps dial 198.18.0.x directly into a cellular blackhole. Use redir-host
            // plus polluted-answer fallback over the active proxy so every app gets real IPs.
            b.append("  enhanced-mode: redir-host\n")
            b.append("  respect-rules: true\n")
        } else {
            // fake-ip lets blocked/foreign domains resolve in 0ms and be resolved remotely
            // on the proxy node without DNS deadlock or pollution; hotspot clients bypass
            // TUN via exclude-uid (1052/1073) so they always get real IPs and stay online.
            b.append("  enhanced-mode: fake-ip\n")
            b.append("  fake-ip-range: 198.18.0.1/16\n")
            b.append("  respect-rules: false\n")
            b.append("  fake-ip-filter:\n")
            listOf(
                "geosite:cn", "geosite:private",
                "*.lan", "*.local", "*.localdomain", "localhost.ptlogin2.qq.com",
                "+.msftconnecttest.com", "+.msftncsi.com", "time.*.com", "ntp.*.com",
                "+.srv.nintendo.net", "+.stun.playstation.net", "xbox.*.microsoft.com",
                "+.battlenet.com.cn", "+.wotgame.cn", "+.stun.*"
            ).forEach { b.append("    - ").append(Yaml.quote(it)).append("\n") }
        }
        val pureIpDns = tagDomesticDns(PURE_IP_DOMESTIC_DNS, s.ipv6, pinDirect = false)
        val pureIpDirectDns = tagDomesticDns(PURE_IP_DIRECT_DNS, s.ipv6, pinDirect = false)
        b.append("  default-nameserver:\n")
        pureIpDns.forEach { b.append("    - ").append(Yaml.quote(it)).append("\n") }
        // Pure-IP DoH (TCP/443) + pure-IP UDP avoids DoH bootstrap recursion AND survives
        // cellular networks that drop plaintext UDP/53 packets to public resolvers.
        b.append("  proxy-server-nameserver:\n")
        pureIpDirectDns.forEach { b.append("    - ").append(Yaml.quote(it)).append("\n") }
        b.append("  direct-nameserver:\n")
        pureIpDirectDns.forEach { b.append("    - ").append(Yaml.quote(it)).append("\n") }
        b.append("  direct-nameserver-follow-policy: false\n")
        b.append("  nameserver:\n")
        dns.forEach { b.append("    - ").append(Yaml.quote(it)).append("\n") }
        if (useRedirHost) {
            val fallbackDns = tagDomesticDns(
                listOf("https://1.1.1.1/dns-query", "https://8.8.8.8/dns-query"),
                s.ipv6,
                pinDirect = false
            )
            b.append("  fallback:\n")
            fallbackDns.forEach { b.append("    - ").append(Yaml.quote(it)).append("\n") }
            b.append("  fallback-filter:\n")
            b.append("    geoip: true\n")
            b.append("    geoip-code: CN\n")
            b.append("    geosite:\n")
            b.append("      - gfw\n")
            b.append("    ipcidr:\n")
            b.append("      - 240.0.0.0/4\n")
            b.append("      - 0.0.0.0/32\n")
        }
        val cnPolicyDns = tagDomesticDns(DOMESTIC_POLICY_DNS, s.ipv6, pinDirect = true)
            .joinToString(", ") { Yaml.quote(it) }
        b.append("  nameserver-policy:\n")
        b.append("    \"geosite:cn,private\": [").append(cnPolicyDns).append("]\n")
        return b.toString()
    }

    // ---------------------------------------------------------------- rules

    private fun adProviderRules(s: ProxySettings): List<String> =
        if (!s.adBlock || s.adSources.isEmpty()) emptyList()
        else s.adSources.indices.map { "RULE-SET,tc_ad" + it + ",REJECT" }

    private fun providerBlock(s: ProxySettings, indent: String = "  "): String {
        if (!s.adBlock || s.adSources.isEmpty()) return ""
        val sub = indent + "  "
        val b = StringBuilder("rule-providers:\n")
        s.adSources.forEachIndexed { i, src ->
            b.append(indent).append("tc_ad").append(i).append(":\n")
            b.append(sub).append("type: http\n")
            b.append(sub).append("behavior: ").append(src.behavior).append("\n")
            b.append(sub).append("format: ").append(src.format).append("\n")
            b.append(sub).append("url: ").append(Yaml.quote(src.url)).append("\n")
            b.append(sub).append("path: ./tc_ad").append(i).append(".yaml\n")
            b.append(sub).append("interval: ").append(s.adUpdateHours.coerceIn(1, 168) * 3600).append("\n")
        }
        return b.toString()
    }

    /** Adds (or merges into) a top level rule-providers: key. */
    private fun withProviders(text: String, s: ProxySettings): String {
        if (!s.adBlock || s.adSources.isEmpty()) return text
        val lines = text.lines().toMutableList()
        val inlineIdx = lines.indexOfFirst { it.matches(Regex("^rule-providers:\\s*\\{\\s*\\}\\s*(?:#.*)?$")) }
        if (inlineIdx >= 0) {
            val entries = providerBlock(s, "  ").removePrefix("rule-providers:\n").trimEnd()
            lines[inlineIdx] = "rule-providers:"
            lines.add(inlineIdx + 1, entries)
            return lines.joinToString("\n")
        }
        val idx = lines.indexOfFirst { it.matches(Regex("^rule-providers:\\s*(?:#.*)?$")) }
        return if (idx >= 0) {
            var indent = "  "
            for (i in idx + 1 until lines.size) {
                val l = lines[i]
                if (l.isBlank() || l.trimStart().startsWith("#")) continue
                if (!l.startsWith(" ") && !l.startsWith("\t")) break
                val m = Regex("""^([ \t]+)\S""").find(l)
                if (m != null) { indent = m.groupValues[1]; break }
            }
            val entries = providerBlock(s, indent).removePrefix("rule-providers:\n").trimEnd()
            lines.add(idx + 1, entries)
            lines.joinToString("\n")
        } else {
            text.trimEnd() + "\n\n" + providerBlock(s)
        }
    }

    private fun adRules(s: ProxySettings): List<String> =
        if (!s.adBlock) emptyList()
        else listOf("GEOSITE,category-ads-all,REJECT", "DOMAIN-KEYWORD,adservice,REJECT")

    /**
     * Built-in Play download CDNs. They must stay before the ad rule sets:
     * a rule update must never be able to classify these as ads and stall
     * downloads. They follow the selected proxy group.
     */
    private fun playCdnRules(target: String): List<String> = listOf(
        "DOMAIN-SUFFIX,xn--ngstr-lra8j.com,$target",
        "DOMAIN-SUFFIX,gvt1.com,$target",
        "DOMAIN-SUFFIX,gvt2.com,$target",
        "DOMAIN,dl.google.com,$target"
    )

    private fun rulesFor(
        s: ProxySettings,
        target: String,
        includeDirect: Boolean = true,
        knownGroups: Set<String>? = null
    ): List<String> {
        val rules = mutableListOf<String>()
        rules += customRules(s.customRulesTop, target, knownGroups)
        rules += playCdnRules(target)
        rules += adProviderRules(s)
        rules += adRules(s)
        // IPv6 off means "reject IPv6 inside the tunnel", not "block IPv6 in
        // the system": IMS/VoLTE uses an IPv6-only PDN and must stay untouched.
        if (!s.ipv6) rules += "IP-CIDR6,::/0,REJECT"
        if (includeDirect) {
            rules += privateDirectRules()
        }
        when (s.rulePreset) {
            "global" -> {
                rules += customRules(s.customRulesBottom, target, knownGroups)
                rules += "MATCH," + target
            }
            "direct" -> {
                rules += customRules(s.customRulesBottom, target, knownGroups)
                rules += "MATCH,DIRECT"
            }
            else -> {
                // domain based first: domestic DNS answers for blocked domains are often polluted,
                // so GEOIP,CN alone would send google/youtube DIRECT.
                rules += "DOMAIN-SUFFIX,clientservices.googleapis.com," + target + ""
                rules += "DOMAIN-SUFFIX,services.googleapis.cn," + target + ""
                rules += "DOMAIN-SUFFIX,googleusercontent.com," + target + ""
                rules += "DOMAIN-SUFFIX,ggpht.com," + target + ""
                // Business groups use the bundled geosite data, so no remote
                // rule-provider is required and Play CDN rules stay above them.
                rules += "GEOSITE,openai," + AI
                rules += "GEOIP,openai," + AI
                rules += "GEOSITE,anthropic," + AI
                rules += "DOMAIN-SUFFIX,claude.ai," + AI
                rules += "DOMAIN-SUFFIX,gemini.google.com," + AI
                rules += "DOMAIN-SUFFIX,bard.google.com," + AI
                rules += "DOMAIN-SUFFIX,aistudio.google.com," + AI
                rules += "DOMAIN-SUFFIX,generativelanguage.googleapis.com," + AI
                rules += "GEOSITE,netflix," + STREAM
                rules += "GEOIP,netflix," + STREAM
                rules += "GEOSITE,disney," + STREAM
                rules += "GEOIP,disney," + STREAM
                rules += "GEOSITE,youtube," + STREAM
                rules += "GEOSITE,spotify," + STREAM
                rules += "DOMAIN-SUFFIX,primevideo.com," + STREAM
                rules += "DOMAIN-SUFFIX,amazonvideo.com," + STREAM
                rules += "GEOSITE,telegram," + TELEGRAM
                rules += "GEOIP,telegram," + TELEGRAM
                rules += "GEOSITE,steam," + GAME
                rules += "GEOSITE,epicgames," + GAME
                rules += "GEOSITE,apple," + APPLE
                rules += "GEOSITE,microsoft," + MICROSOFT
                rules += "GEOSITE,geolocation-!cn," + target
                rules += "DOMAIN-SUFFIX,cn,DIRECT"
                rules += "GEOSITE,cn,DIRECT"
                rules += "GEOIP,CN,DIRECT"
                rules += customRules(s.customRulesBottom, target, knownGroups)
                rules += "MATCH," + target
            }
        }
        return rules
    }

    private fun rulesBlock(s: ProxySettings, target: String, knownGroups: Set<String>? = null): String {
        val b = StringBuilder("rules:\n")
        rulesFor(s, target, knownGroups = knownGroups).forEach { b.append("  - ").append(it).append("\n") }
        return b.toString()
    }

    // ---------------------------------------------------------------- nodes

    private fun nodesOf(raw: String): List<Node> {
        val blocks = if (ShareLinks.looksLikeLinks(raw)) ShareLinks.toBlocks(raw) else Yaml.proxyBlocks(raw)
        return blocks.mapNotNull { block ->
            val name = Yaml.field(block, "name").ifBlank { return@mapNotNull null }
            Node(
                block = block,
                name = name,
                type = Yaml.field(block, "type"),
                server = Yaml.field(block, "server"),
                port = Yaml.field(block, "port")
            )
        }
    }

    /** The proxy group a config's final MATCH rule points to (falls back to the first selector). */
    fun mainTarget(text: String): String? {
        for (line in text.lines()) {
            val t = line.trim()
            if (!t.startsWith("-")) continue
            val rule = Yaml.unquote(t.removePrefix("-").trim())
            if (rule.startsWith("MATCH,", ignoreCase = true)) {
                val name = rule.substringAfter(',').trim()
                if (name.isNotBlank()) return name
            }
        }
        val groups = text.substringAfter("proxy-groups:", "")
        val g = Regex("""(?m)^\s*-\s*name:\s*(.+?)\s*$""").find(groups) ?: return null
        return Yaml.unquote(g.groupValues[1]).ifBlank { null }
    }

    private val JUNK = listOf("剩余流量", "距离下次重置", "套餐到期", "到期时间", "官网", "客服", "超时请重启", "订阅", "过期")
    fun isJunkNode(name: String): Boolean = JUNK.any { name.contains(it) }

    private val nodeCountCache = object : LinkedHashMap<String, Int>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > 64
    }

    fun nodeCount(raw: String): Int {
        if (raw.isBlank()) return 0
        val key = contentDigest(raw)
        synchronized(nodeCountCache) {
            nodeCountCache[key]?.let { return it }
        }
        val count = nodesOf(raw).size
        synchronized(nodeCountCache) {
            nodeCountCache[key] = count
        }
        return count
    }

    private fun contentDigest(raw: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val bytes = md.digest(raw.toByteArray(Charsets.UTF_8))
        val hex = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hex[i * 2] = digits[v ushr 4]
            hex[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hex)
    }

    /** Deduplicate identical servers and resolve display name collisions. */
    private fun dedupe(all: List<Node>): List<Node> {
        val byKey = LinkedHashMap<String, Node>()
        val usedNames = HashSet<String>()
        for (n in all) {
            if (byKey.containsKey(n.key)) continue
            val base = Yaml.safeName(n.name)
            var finalName = base
            var i = 2
            while (!usedNames.add(finalName)) {
                finalName = base + " (" + i + ")"
                i++
            }
            byKey[n.key] = n.copy(name = finalName, block = Yaml.rename(n.block, finalName))
        }
        return byKey.values.toList()
    }

    private fun groupsFor(nodes: List<Node>, s: ProxySettings): String {
        val names = nodes.map { it.name }
        val regions = LinkedHashMap<String, MutableList<String>>()
        nodes.forEach { n ->
            val r = regionOf(n.name)
            if (r != null) regions.getOrPut(r.flag + " " + r.label) { mutableListOf() }.add(n.name)
        }
        val b = StringBuilder("proxy-groups:\n")
        fun q(s0: String) = Yaml.quote(s0)
        fun list(items: List<String>, indent: String = "      ") {
            items.forEach { b.append(indent).append("- ").append(q(it)).append("\n") }
        }
        // main selector
        b.append("  - name: ").append(q(TARGET)).append("\n    type: select\n    proxies:\n")
        list(listOf(AUTO, FALLBACK, BALANCE) + regions.keys.toList() + names)
        // url-test
        b.append("  - name: ").append(q(AUTO)).append("\n    type: url-test\n")
        b.append("    url: http://www.gstatic.com/generate_204\n    interval: 120\n    timeout: 2000\n    max-failed-times: 3\n    tolerance: 50\n")
        b.append("    lazy: true\n    proxies:\n")
        list(names)
        // fallback
        b.append("  - name: ").append(q(FALLBACK)).append("\n    type: fallback\n")
        b.append("    url: http://www.gstatic.com/generate_204\n    interval: 120\n    timeout: 2000\n    max-failed-times: 3\n    lazy: true\n")
        b.append("    proxies:\n")
        list(names)
        // load balance
        b.append("  - name: ").append(q(BALANCE)).append("\n    type: load-balance\n")
        b.append("    url: http://www.gstatic.com/generate_204\n    interval: 120\n    timeout: 2000\n    max-failed-times: 3\n    strategy: consistent-hashing\n")
        b.append("    lazy: true\n    proxies:\n")
        list(names)
        // region groups
        regions.forEach { (label, members) ->
            b.append("  - name: ").append(q(label)).append("\n    type: url-test\n")
            b.append("    url: http://www.gstatic.com/generate_204\n    interval: 120\n    timeout: 2000\n    max-failed-times: 3\n    tolerance: 50\n")
            b.append("    lazy: true\n    proxies:\n")
            list(members)
        }
        // Business groups: select groups switch instantly; their members use the
        // same url-test/fallback groups, so a network change only re-tests those.
        val base = listOf(TARGET, AUTO, FALLBACK, BALANCE) + regions.keys.toList()
        fun service(name: String, proxies: List<String>) {
            b.append("  - name: ").append(q(name)).append("\n    type: select\n    proxies:\n")
            list(proxies)
        }
        service(AI, base)
        service(STREAM, base)
        service(TELEGRAM, base)
        service(GAME, listOf("DIRECT") + base)
        service(APPLE, listOf("DIRECT") + base)
        service(MICROSOFT, listOf("DIRECT") + base)
        return b.toString()
    }

    private val BUILTIN_POLICIES = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE")

    private fun groupNamesIn(yaml: String): Set<String> {
        val section = yaml.substringAfter("proxy-groups:", "")
        if (section.isBlank()) return emptySet()
        val end = Regex("""(?m)^[A-Za-z0-9_-]+:""").find(section)?.range?.first ?: section.length
        val body = section.substring(0, end)
        return Regex("""(?m)^\s*-\s*(?:\{\s*)?name:\s*([^,\n}]+)""")
            .findAll(body)
            .map { Yaml.unquote(it.groupValues[1].substringBefore(" #").trim()) }
            .filter { it.isNotBlank() }
            .toSet()
    }

    private fun customRules(
        raw: String,
        fallbackTarget: String? = null,
        knownGroups: Set<String>? = null
    ): List<String> = raw.lineSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .map { line -> remapMissingRuleTarget(line, fallbackTarget, knownGroups) }
        .toList()

    /**
     * Prevents saved custom rules from breaking validation when switching between
     * profiles that use different main selector group names (e.g. "Proxy" vs "🚀 节点选择").
     */
    private fun remapMissingRuleTarget(
        line: String,
        fallbackTarget: String?,
        knownGroups: Set<String>?
    ): String {
        if (fallbackTarget.isNullOrBlank() || knownGroups.isNullOrEmpty()) return line
        val parts = line.split(',')
        if (parts.size < 3) return line
        val type = parts[0].trim()
        if (type.equals("MATCH", ignoreCase = true)) return line
        val policy = parts[2].trim()
        if (policy.isBlank() || policy.uppercase() in BUILTIN_POLICIES || policy in knownGroups) return line
        return buildString {
            append(parts[0]).append(',').append(parts[1]).append(',').append(fallbackTarget)
            for (i in 3 until parts.size) append(',').append(parts[i])
        }
    }

    /**
     * Switches eager `lazy: false` probes (and inline provider health-checks without an explicit
     * `lazy` setting) to `lazy: true` so switching large subscriptions does not flood cellular
     * DNS/NAT with hundreds of simultaneous health-check lookups on reload.
     */
    private fun tameBackgroundProbes(yaml: String): String {
        var out = yaml.replace(Regex("""\blazy:[ \t]*false\b"""), "lazy: true")
        out = out.replace(
            Regex("""(health-check:[ \t]*\{)([^}]*)(\})""")
        ) { m ->
            val body = m.groupValues[2]
            if (Regex("""\blazy\s*:""").containsMatchIn(body)) m.value
            else "${m.groupValues[1]}$body, lazy: true ${m.groupValues[3]}"
        }
        return out
    }

    // ---------------------------------------------------------------- public

    private fun buildConfig(rawNodes: List<Node>, s: ProxySettings, uplinkInterface: String = ""): String {
        val nodes = dedupe(rawNodes)
        val b = StringBuilder()
        b.append(header(s, uplinkInterface)).append("\n")
        if (nodes.isEmpty()) {
            b.append("proxies: []\nproxy-groups: []\n")
            b.append("rules:\n  - MATCH,DIRECT\n")
            return b.toString()
        }
        b.append("proxies:\n")
        nodes.forEach { b.append(it.block).append("\n") }
        val groupsYaml = groupsFor(nodes, s)
        b.append(groupsYaml)
        if (s.adBlock && s.adSources.isNotEmpty()) b.append(providerBlock(s))
        val knownGroups = groupNamesIn(groupsYaml) + nodes.map { it.name }
        b.append(rulesBlock(s, TARGET, knownGroups))
        return b.toString()
    }

    fun defaultConfig(s: ProxySettings, uplinkInterface: String = ""): String =
        buildConfig(emptyList(), s, uplinkInterface)

    /** One profile -> runnable config. Imported configs keep their own rules. */
    private fun privateDirectRules(): List<String> = listOf(
        "DOMAIN-SUFFIX,lan,DIRECT",
        "DOMAIN-SUFFIX,local,DIRECT",
        "IP-CIDR,127.0.0.0/8,DIRECT,no-resolve",
        "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve",
        "IP-CIDR,172.16.0.0/12,DIRECT,no-resolve",
        "IP-CIDR,192.168.0.0/16,DIRECT,no-resolve",
        "IP-CIDR,100.64.0.0/10,DIRECT,no-resolve",
        "IP-CIDR,169.254.0.0/16,DIRECT,no-resolve",
        "IP-CIDR,224.0.0.0/4,DIRECT,no-resolve"
    )

    fun compose(raw: String, s: ProxySettings, uplinkInterface: String = ""): String {
        val text = ShareLinks.expand(raw)
        val isLinks = ShareLinks.looksLikeLinks(text)
        val nodes = nodesOf(text)
        if (isLinks) return buildConfig(nodes, s, uplinkInterface)
        if (!Yaml.hasProxies(text) && nodes.isEmpty()) {
            // Provider-only configs still need the same managed rule pipeline. Keeping
            // the original nodes/providers does not make custom or ad rules optional.
            var stripped = tameBackgroundProbes(withProviders(Yaml.stripManaged(text).trim(), s))
            val target = mainTarget(stripped)
            val knownGroups = groupNamesIn(stripped)
            val ipv6Rule = if (!s.ipv6) listOf("IP-CIDR6,::/0,REJECT") else emptyList()
            val top = customRules(s.customRulesTop, target, knownGroups) + adProviderRules(s) + adRules(s) + ipv6Rule + privateDirectRules()
            if (top.isNotEmpty()) stripped = Yaml.insertRules(stripped, top)
            val bottom = customRules(s.customRulesBottom, target, knownGroups)
            if (bottom.isNotEmpty()) stripped = Yaml.appendRules(stripped, bottom)
            return header(s, uplinkInterface) + "\n" + stripped + "\n"
        }
        if (nodes.isEmpty()) return buildConfig(emptyList(), s, uplinkInterface)
        val hasGroups = Regex("(?m)^proxy-groups:").containsMatchIn(text)
        if (!hasGroups) {
            // no strategy groups: rebuild from parsed nodes so names stay consistent
            return buildConfig(nodes, s, uplinkInterface)
        }
        var stripped = tameBackgroundProbes(withProviders(Yaml.stripManaged(text).trim(), s))
        val smart = mutableListOf<String>()
        val target = mainTarget(stripped)
        val knownGroups = groupNamesIn(stripped) + nodes.map { it.name }
        val playCdn = if (target != null) playCdnRules(target) else emptyList()
        if (target != null) {
            smart += "DOMAIN-SUFFIX,clientservices.googleapis.com," + target
            smart += "DOMAIN-SUFFIX,services.googleapis.cn," + target
            smart += "DOMAIN-SUFFIX,googleusercontent.com," + target
            smart += "DOMAIN-SUFFIX,ggpht.com," + target
            if (s.rulePreset == "smart") {
                smart += "GEOSITE,geolocation-!cn," + target
                smart += "GEOSITE,cn,DIRECT"
            }
        }
        val ipv6Rule = if (!s.ipv6) listOf("IP-CIDR6,::/0,REJECT") else emptyList()
        val extraRules = customRules(s.customRulesTop, target, knownGroups) + playCdn + adProviderRules(s) + adRules(s) + ipv6Rule + privateDirectRules() + smart
        if (extraRules.isNotEmpty()) stripped = Yaml.insertRules(stripped, extraRules)
        val bottom = customRules(s.customRulesBottom, target, knownGroups)
        if (bottom.isNotEmpty()) stripped = Yaml.appendRules(stripped, bottom)
        return header(s, uplinkInterface) + "\n" + stripped + "\n"
    }

    /** Merge every source into one deduplicated config with region groups. */
    fun merge(sources: List<String>, s: ProxySettings, uplinkInterface: String = ""): String {
        val keys = s.mergeFilter.split(",", "，", " ", "\n")
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val all = sources.filter { it.isNotBlank() }
            .flatMap { nodesOf(ShareLinks.expand(it)) }
            .filterNot { isJunkNode(it.name) }
            .filterNot { node -> keys.any { node.name.contains(it, ignoreCase = true) } }
        return buildConfig(all, s, uplinkInterface)
    }

    // ---------------------------------------------------------------- offline preview & probe config

    private val UDP_DEFAULT_PROTOCOLS = setOf("hysteria", "hysteria2", "hy2", "tuic", "wireguard")

    private fun displayProxyType(raw: String): String = when (raw.trim().lowercase()) {
        "ss", "shadowsocks" -> "Shadowsocks"
        "ssr", "shadowsocksr" -> "ShadowsocksR"
        "vmess" -> "VMess"
        "vless" -> "Vless"
        "trojan" -> "Trojan"
        "hysteria" -> "Hysteria"
        "hysteria2", "hy2" -> "Hysteria2"
        "tuic" -> "Tuic"
        "anytls" -> "AnyTLS"
        "wireguard", "wg" -> "WireGuard"
        "socks5" -> "Socks5"
        "http" -> "Http"
        "snell" -> "Snell"
        "mieru" -> "Mieru"
        "ssh" -> "SSH"
        "" -> "Proxy"
        else -> raw.trim().replaceFirstChar { it.uppercase() }
    }

    private fun displayGroupType(raw: String): String = when (raw.trim().lowercase()) {
        "select" -> "Selector"
        "url-test" -> "URLTest"
        "fallback" -> "Fallback"
        "load-balance" -> "LoadBalance"
        "relay" -> "Relay"
        else -> raw.trim().ifBlank { "Selector" }
    }

    private fun parseInlineList(raw: String): List<String> {
        val trimmed = raw.trim()
        val inner = if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            return emptyList()
        }
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var quote = ' '
        for (c in inner) {
            if (quote != ' ') {
                if (c == quote) quote = ' ' else sb.append(c)
            } else when (c) {
                '\'', '"' -> quote = c
                ',' -> {
                    val v = Yaml.unquote(sb.toString().trim())
                    if (v.isNotBlank()) out += v
                    sb.setLength(0)
                }
                else -> sb.append(c)
            }
        }
        val tail = Yaml.unquote(sb.toString().trim())
        if (tail.isNotBlank()) out += tail
        return out
    }

    private fun parseProviderPaths(yaml: String): Map<String, String> {
        val lines = yaml.removePrefix("\uFEFF").lines()
        val start = lines.indexOfFirst { it.matches(Regex("""^proxy-providers:\s*(?:#.*)?$""")) }
        if (start < 0) return emptyMap()
        val out = LinkedHashMap<String, String>()
        var currentName = ""
        var providerIndent: Int? = null
        for (i in start + 1 until lines.size) {
            val line = lines[i]
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            if (!line.startsWith(" ") && !line.startsWith("\t")) break
            val indent = line.takeWhile { it == ' ' || it == '\t' }.length
            val trimmed = line.trimStart()
            if (providerIndent == null || indent <= providerIndent) {
                val colon = trimmed.indexOf(':')
                if (colon <= 0) continue
                providerIndent = indent
                currentName = Yaml.unquote(trimmed.substring(0, colon).trim())
                val rest = trimmed.substring(colon + 1).trim()
                if (rest.startsWith("{")) {
                    val pathVal = Yaml.flowFields("- $rest")?.get("path")
                    if (!pathVal.isNullOrBlank()) out[currentName] = Yaml.unquote(pathVal)
                }
            } else if (currentName.isNotBlank() && trimmed.startsWith("path:")) {
                val pathVal = Yaml.unquote(trimmed.removePrefix("path:").substringBefore(" #").trim())
                if (pathVal.isNotBlank()) out[currentName] = pathVal
            }
        }
        return out
    }

    private fun parseGroupUseProviders(block: String): List<String> {
        if (Yaml.isFlow(block)) {
            val raw = Yaml.flowFields(block)?.get("use") ?: return emptyList()
            return parseInlineList(raw)
        }
        val lines = block.lines()
        val idx = lines.indexOfFirst { it.trimStart().matches(Regex("""^use:\s*.*$""")) }
        if (idx < 0) return emptyList()
        val after = lines[idx].substringAfter("use:").substringBefore(" #").trim()
        if (after.startsWith("[")) return parseInlineList(after)
        val out = mutableListOf<String>()
        val keyIndent = lines[idx].takeWhile { it == ' ' || it == '\t' }.length
        for (i in idx + 1 until lines.size) {
            val line = lines[i]
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            val indent = line.takeWhile { it == ' ' || it == '\t' }.length
            val trimmed = line.trimStart()
            if (indent <= keyIndent && !trimmed.startsWith("-")) break
            if (trimmed.startsWith("-")) {
                val item = Yaml.unquote(trimmed.removePrefix("-").substringBefore(" #").trim())
                if (item.isNotBlank()) out += item
            }
        }
        return out
    }

    private fun parseGroupMembers(
        block: String,
        allNodeNames: List<String>,
        providerNodesByName: Map<String, List<String>>
    ): List<String> {
        val explicit = mutableListOf<String>()
        if (Yaml.isFlow(block)) {
            val fields = Yaml.flowFields(block).orEmpty()
            fields["proxies"]?.let { explicit += parseInlineList(it) }
        } else {
            val lines = block.lines()
            val idx = lines.indexOfFirst { it.trimStart().matches(Regex("""^proxies:\s*.*$""")) }
            if (idx >= 0) {
                val after = lines[idx].substringAfter("proxies:").substringBefore(" #").trim()
                if (after.startsWith("[")) {
                    explicit += parseInlineList(after)
                } else {
                    val keyIndent = lines[idx].takeWhile { it == ' ' || it == '\t' }.length
                    for (i in idx + 1 until lines.size) {
                        val line = lines[i]
                        if (line.isBlank() || line.trimStart().startsWith("#")) continue
                        val indent = line.takeWhile { it == ' ' || it == '\t' }.length
                        val trimmed = line.trimStart()
                        if (indent <= keyIndent && !trimmed.startsWith("-")) break
                        if (trimmed.startsWith("-")) {
                            val item = Yaml.unquote(trimmed.removePrefix("-").substringBefore(" #").trim())
                            if (item.isNotBlank()) explicit += item
                        }
                    }
                }
            }
        }

        val usedProviders = parseGroupUseProviders(block)
        val fromProviders = if (usedProviders.isEmpty()) {
            emptyList()
        } else {
            usedProviders.flatMap { providerNodesByName[it].orEmpty() }
        }

        val includeAll = Yaml.field(block, "include-all").equals("true", ignoreCase = true) ||
            Yaml.field(block, "include-all-proxies").equals("true", ignoreCase = true)
        if (!includeAll && fromProviders.isEmpty()) return explicit.distinct()

        val filterPattern = Yaml.field(block, "filter").takeIf { it.isNotBlank() }?.let {
            runCatching { Regex(it) }.getOrNull()
        }
        val excludePattern = Yaml.field(block, "exclude-filter").takeIf { it.isNotBlank() }?.let {
            runCatching { Regex(it) }.getOrNull()
        }
        fun matchesFilter(name: String): Boolean =
            (filterPattern == null || filterPattern.containsMatchIn(name)) &&
                (excludePattern == null || !excludePattern.containsMatchIn(name))

        val dynamic = buildList {
            if (includeAll) addAll(allNodeNames.filter(::matchesFilter))
            if (fromProviders.isNotEmpty()) addAll(fromProviders.filter(::matchesFilter))
        }
        return (explicit + dynamic).distinct()
    }

    private fun parseNodeInfosFromBlocks(
        blocks: List<String>,
        previousDelays: Map<String, Pair<Int, Boolean>>
    ): List<NodeInfo> = blocks.mapNotNull { block ->
        val name = Yaml.field(block, "name").ifBlank { return@mapNotNull null }
        val rawType = Yaml.field(block, "type")
        val udpField = Yaml.field(block, "udp")
        val udp = when {
            udpField.equals("true", ignoreCase = true) -> true
            udpField.equals("false", ignoreCase = true) -> false
            else -> rawType.trim().lowercase() in UDP_DEFAULT_PROTOCOLS
        }
        val prev = previousDelays[name]
        NodeInfo(
            name = name,
            type = displayProxyType(rawType),
            delay = prev?.first ?: 0,
            alive = prev?.second ?: true,
            udp = udp
        )
    }

    /**
     * Parses a composed Mihomo YAML into [ProxiesUiState] completely in memory so the UI can
     * display nodes/groups immediately when the proxy is stopped or right as the user switches
     * subscriptions, without waiting for the core to start or hot-reload.
     */
    fun parseProxiesPreview(
        yaml: String,
        savedSelections: Map<String, String> = emptyMap(),
        previousDelays: Map<String, Pair<Int, Boolean>> = emptyMap(),
        providerResolver: (String) -> String? = { null }
    ): ProxiesUiState {
        val inlineNodes = parseNodeInfosFromBlocks(Yaml.proxyBlocks(yaml), previousDelays)
        val nodeByName = LinkedHashMap<String, NodeInfo>()
        inlineNodes.forEach { nodeByName.putIfAbsent(it.name, it) }

        val providerNodesByName = LinkedHashMap<String, List<String>>()
        val providerPaths = parseProviderPaths(yaml)
        providerPaths.forEach { (providerName, relPath) ->
            val rawProvider = providerResolver(relPath) ?: return@forEach
            val expanded = ShareLinks.expand(rawProvider)
            val blocks = if (ShareLinks.looksLikeLinks(expanded)) {
                ShareLinks.toBlocks(expanded)
            } else {
                Yaml.proxyBlocks(expanded)
            }
            val parsed = parseNodeInfosFromBlocks(blocks, previousDelays)
            providerNodesByName[providerName] = parsed.map { it.name }.distinct()
            parsed.forEach { nodeByName.putIfAbsent(it.name, it) }
        }

        val nodes = nodeByName.values.toList()
        val allNodeNames = nodes.map { it.name }
        val groups = Yaml.groupBlocks(yaml).mapNotNull { block ->
            val name = Yaml.field(block, "name").ifBlank { return@mapNotNull null }
            val type = displayGroupType(Yaml.field(block, "type"))
            val members = parseGroupMembers(block, allNodeNames, providerNodesByName)
            val saved = savedSelections[name]?.takeIf { it in members }
            val now = saved
                ?: members.firstOrNull { !isJunkNode(it) }
                ?: members.firstOrNull().orEmpty()
            GroupInfo(name = name, type = type, now = now, nodes = members)
        }
        val order = { g: GroupInfo ->
            when {
                g.name == TARGET -> 0
                g.name == "GLOBAL" -> 9
                g.type == "Selector" -> 1
                g.name == AUTO -> 2
                else -> 3
            }
        }
        return ProxiesUiState(groups = groups.sortedBy(order), nodes = nodes)
    }

    /**
     * Converts a runnable config into a zero-TUN, zero-routing controller-only config for
     * on-demand latency probing while the transparent proxy is turned off.
     */
    fun toProbeConfig(
        yaml: String,
        s: ProxySettings,
        controllerPort: Int = 19090,
        dnsPort: Int = 11053,
        uplinkInterface: String = ""
    ): String {
        val stripped = tameBackgroundProbes(Yaml.stripManaged(yaml).trim())
        val b = StringBuilder()
        b.append("# managed-by: tunclash-probe\n")
        b.append("allow-lan: false\n")
        b.append("bind-address: 127.0.0.1\n")
        if (uplinkInterface.isNotBlank()) {
            b.append("interface-name: ").append(Yaml.quote(uplinkInterface)).append("\n")
        }
        b.append("mode: rule\n")
        b.append("log-level: warning\n")
        b.append("ipv6: ").append(s.ipv6).append("\n")
        b.append("unified-delay: true\n")
        b.append("tcp-concurrent: true\n")
        b.append("find-process-mode: off\n")
        b.append("external-controller: 127.0.0.1:").append(controllerPort).append("\n")
        b.append("secret: ").append(Yaml.quote(s.secret)).append("\n")
        b.append("geodata-mode: false\n")
        b.append("geo-auto-update: false\n")
        b.append("profile:\n  store-selected: false\n  store-fake-ip: false\n")
        b.append("tun:\n  enable: false\n")
        b.append("dns:\n")
        b.append("  enable: true\n")
        b.append("  listen: 127.0.0.1:").append(dnsPort).append("\n")
        b.append("  ipv6: ").append(s.ipv6).append("\n")
        b.append("  enhanced-mode: normal\n")
        b.append("  default-nameserver:\n    - 223.5.5.5\n    - 119.29.29.29\n")
        b.append("  proxy-server-nameserver:\n    - \"https://223.5.5.5/dns-query\"\n    - \"https://1.12.12.12/dns-query\"\n    - 223.5.5.5\n    - 119.29.29.29\n")
        b.append("  nameserver:\n    - \"https://223.5.5.5/dns-query\"\n    - \"https://1.12.12.12/dns-query\"\n    - 223.5.5.5\n    - 119.29.29.29\n")
        b.append("\n").append(stripped).append("\n")
        return b.toString()
    }
}