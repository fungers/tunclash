package com.mihomo.tproxy

import com.mihomo.tproxy.core.ConfigComposer
import com.mihomo.tproxy.core.ShareLinks
import com.mihomo.tproxy.model.ProxySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class ConfigComposerTest {

    private val settings = ProxySettings(secret = "testsecret123")

    private val clashSub = """
proxies:
  - name: "HK 香港 01"
    type: ss
    server: hk1.example.com
    port: 443
    cipher: aes-256-gcm
    password: "pass1"
    udp: true
  - name: "JP 日本 01"
    type: vmess
    server: jp1.example.com
    port: 443
    uuid: 11111111-2222-3333-4444-555555555555
    alterId: 0
    cipher: auto
    tls: true
    network: ws
    ws-opts:
      path: "/ws"
      headers:
        Host: jp1.example.com
proxy-groups:
  - name: "PROXY"
    type: select
    proxies:
      - "HK 香港 01"
      - "JP 日本 01"
rules:
  - GEOIP,CN,DIRECT
  - MATCH,PROXY
""".trimIndent()

    private fun vmessLink(name: String, host: String, port: Int): String {
        val json = """{"v":"2","ps":"$name","add":"$host","port":"$port","id":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee","aid":"0","scy":"auto","net":"ws","type":"none","host":"$host","path":"/ray","tls":"tls","sni":"$host"}"""
        return "vmess://" + Base64.getEncoder().encodeToString(json.toByteArray())
    }

    private val links = listOf(
        vmessLink("🇸🇬 新加坡 01", "sg1.example.com", 443),
        "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@us1.example.com:443?encryption=none&security=reality&sni=www.microsoft.com&fp=chrome&pbk=abc123&sid=01&type=tcp&flow=xtls-rprx-vision#%F0%9F%87%BA%F0%9F%87%B8%20%E7%BE%8E%E5%9B%BD%2001",
        "trojan://mypassword@hk2.example.com:443?sni=hk2.example.com&type=ws&path=%2Ftrojan#HK2",
        "ss://" + Base64.getEncoder().encodeToString("aes-128-gcm:sspass".toByteArray()) + "@jp2.example.com:8388#JP2",
        "hysteria2://hypass@hy.example.com:443?sni=hy.example.com&insecure=1#HY2"
    ).joinToString("\n")

    @Test
    fun clashConfigKeepsProviderRulesAndOverridesRuntime() {
        val out = ConfigComposer.compose(clashSub, settings)
        assertTrue(out.contains("tun:"))
        assertTrue(out.contains("external-controller: 127.0.0.1:9090"))
        assertTrue(out.contains("listen: 127.0.0.1:1053"))
        assertFalse(out.contains("listen: 0.0.0.0:1053"))
        assertTrue(out.contains("GEOIP,CN,DIRECT"))
        assertTrue(out.contains("MATCH,PROXY"))
        assertEquals(1, Regex("(?m)^rules:").findAll(out).count())
        assertEquals(2, ConfigComposer.nodeCount(clashSub))
        dump("01-clash.yaml", out)
    }

    @Test
    fun shareLinksProduceUsableConfig() {
        val out = ConfigComposer.compose(links, settings)
        assertTrue(out.contains("proxy-groups:"))
        assertTrue(out.contains("新加坡"))
        assertTrue(out.contains("美国"))
        assertTrue(out.contains("keep-alive-idle: 15"))
        assertTrue(out.contains("keep-alive-interval: 15"))
        assertTrue(out.contains("direct-nameserver:"))
        assertTrue(out.contains("timeout: 2000"))
        assertTrue(out.contains("max-failed-times: 3"))
        assertTrue(out.contains("MATCH," + ConfigComposer.TARGET))
        assertEquals(5, ConfigComposer.nodeCount(links))
        dump("02-links.yaml", out)
    }

    @Test
    fun mergeDeduplicatesAndGroupsByRegion() {
        val merged = ConfigComposer.merge(listOf(clashSub, links), settings)
        assertEquals(7, ConfigComposer.nodeCount(merged))
        val again = ConfigComposer.merge(listOf(clashSub, links, links), settings)
        assertEquals(7, ConfigComposer.nodeCount(again))
        assertTrue(again.contains("🇸🇬 新加坡") || again.contains("新加坡"))
        dump("03-merge.yaml", merged)
    }

    @Test
    fun perAppBlacklistUsesExcludeUid() {
        // per-app is enforced by the tun device (uid lists), never by rewriting rules
        val s = settings.copy(perAppEnabled = true, perAppWhitelist = false, perAppUids = setOf(10086, 10087))
        val out = ConfigComposer.compose(clashSub, s)
        assertTrue(out.contains("exclude-uid:"))
        assertTrue(out.contains("    - 10086"))
        assertTrue(out.contains("    - 10087"))
        assertFalse(out.contains("PROCESS-NAME"))
        assertTrue(out.contains("MATCH,PROXY"))
        assertTrue(out.contains("enhanced-mode: redir-host"))
        assertTrue(out.contains("respect-rules: true"))
        assertTrue(out.contains("store-fake-ip: false"))
        assertTrue(out.contains("fallback:"))
        assertTrue(out.contains("https://1.1.1.1/dns-query"))
        assertTrue(out.contains("https://8.8.8.8/dns-query"))
        assertTrue(out.contains("fallback-filter:"))
        assertFalse(out.contains("enhanced-mode: fake-ip"))
        dump("04-perapp.yaml", out)
    }

    @Test
    fun perAppWhitelistUsesIncludeUidAndKeepsProviderRules() {
        val s = settings.copy(
            perAppEnabled = true,
            perAppWhitelist = true,
            perAppPackages = setOf("org.telegram.messenger", "com.android.chrome"),
            perAppUids = setOf(10086, 10087)
        )
        val out = ConfigComposer.compose(clashSub, s)
        assertTrue(out.contains("include-uid:"))
        assertTrue(out.contains("    - 10086"))
        assertTrue(out.contains("    - 10087"))
        assertFalse(out.contains("MATCH,DIRECT"))
        assertTrue(out.contains("GEOIP,CN,DIRECT"))
        assertTrue(out.contains("MATCH,PROXY"))
        assertTrue(out.contains("enhanced-mode: redir-host"))
        assertTrue(out.contains("respect-rules: true"))
        assertTrue(out.contains("store-fake-ip: false"))
        assertFalse(out.contains("enhanced-mode: fake-ip"))
        dump("05-whitelist.yaml", out)
    }

    @Test
    fun inlineRulesAndDirectHeaderAreHandledCleanly() {
        val inline = """
proxies:
  - name: "HK 01"
    type: ss
    server: hk1.example.com
    port: 443
    cipher: aes-256-gcm
    password: "pass1"
proxy-groups:
  - name: "PROXY"
    type: select
    proxies:
      - "HK 01"
rules: []
""".trimIndent()
        val out = ConfigComposer.compose(inline, settings.copy(mode = "direct", adBlock = true))
        assertEquals(1, Regex("(?m)^rules:").findAll(out).count())
        assertTrue(out.contains("mode: direct"))
        assertTrue(out.contains("GEOSITE,category-ads-all,REJECT"))
    }

    @Test
    fun adBlockRule() {
        val out = ConfigComposer.compose(clashSub, settings.copy(adBlock = true))
        assertTrue(out.contains("GEOSITE,category-ads-all,REJECT"))
        dump("06-adblock.yaml", out)
    }

    @Test
    fun expandBase64Subscription() {
        val raw = Base64.getEncoder().encodeToString(links.toByteArray())
        val expanded = ShareLinks.expand(raw)
        assertEquals(5, ConfigComposer.nodeCount(expanded))
    }

    @Test
    fun flowStyleSubscription() {
        val flow = """
proxies:
    - { name: '🇭🇰香港 01 | 高级专线', type: vless, server: hk1.example.com, port: 443, uuid: 1111, udp: true, tls: true, servername: update.microsoft.com }
    - { name: '🇯🇵日本 01 | 高级专线', type: trojan, server: jp1.example.com, port: 443, password: pwd, sni: jp1.example.com }
    - { name: '🇸🇬新加坡 01', type: ss, server: sg1.example.com, port: 8388, cipher: aes-128-gcm, password: p2 }
proxy-groups:
    - { name: '🚀 节点选择', type: select, proxies: ['🇭🇰香港 01 | 高级专线', '🇯🇵日本 01 | 高级专线', '🇸🇬新加坡 01'] }
rules:
    - MATCH,🚀 节点选择
""".trimIndent()
        assertEquals(3, ConfigComposer.nodeCount(flow))
        val out = ConfigComposer.compose(flow, settings)
        assertTrue(out.contains("hk1.example.com"))
        assertTrue(out.contains("name: '🚀 节点选择'"))
        assertTrue(out.contains("MATCH,🚀 节点选择"))
        dump("07-flow.yaml", out)
    }

    @Test
    fun brokenEscapeNamesAreNormalized() {
        val cfg = """
proxies:
    - { name: "US\\_节点 01", type: ss, server: a.example.com, port: 443, cipher: aes-128-gcm, password: p }
    - { name: "US\\_节点 02", type: ss, server: b.example.com, port: 443, cipher: aes-128-gcm, password: p }
rules:
    - MATCH,DIRECT
""".trimIndent()
        assertEquals(2, ConfigComposer.nodeCount(cfg))
        val out = ConfigComposer.merge(listOf(cfg), settings)
        assertTrue(!out.contains("\\_"))
        assertTrue(out.contains("US_节点 01"))
        dump("08-escape.yaml", out)
    }

    @Test
    fun debugEachLink() {
        links.lines().forEachIndexed { i, l ->
            val n = com.mihomo.tproxy.core.ShareLinks.toBlocks(l).size
            println("LINK" + i + " -> " + n + " : " + l.take(48))
        }
    }

    @Test
    fun stripsDuplicateSnifferAndBomFromSubscription() {
        val subWithSniffer = "\uFEFF" + """
mixed-port: 7890
sniffer:
  enable: true
  sniff:
    TLS:
      ports: [443]
proxies:
  - name: "HK 01"
    type: ss
    server: hk.example.com
    port: 8388
    cipher: aes-256-gcm
    password: pass
    alpn:
      - h2
      - http/1.1
proxy-groups:
  - name: "PROXY"
    type: select
    proxies:
      - "HK 01"
rules:
  - MATCH,PROXY
""".trimIndent()
        val out = ConfigComposer.compose(subWithSniffer, settings.copy(ipv6 = false))
        assertEquals(1, Regex("(?m)^sniffer:").findAll(out).count())
        assertEquals(1, Regex("(?m)^mixed-port:").findAll(out).count())
        assertTrue(out.contains("enhanced-mode: fake-ip"))
        assertTrue(out.contains("respect-rules: false"))
        assertTrue(out.contains("exclude-uid:"))
        assertTrue(out.contains("    - 1052"))
        assertTrue(out.contains("    - 1073"))
        assertTrue(out.contains("\"geosite:cn\""))
        assertFalse(out.contains("\"geosite:geolocation-!cn\""))
        assertFalse(out.contains("dns.google"))
        assertFalse(out.contains("cloudflare-dns.com"))
        assertTrue(out.contains("IP-CIDR6,::/0,REJECT"))
        assertEquals(1, ConfigComposer.nodeCount(subWithSniffer))
    }

    @Test
    fun dollarInFlowNameAndNon443ShareLinksArePreserved() {
        val flow = """
proxies:
  - { name: '🇺🇸 美国 $1/月', type: vless, server: a.example.com, port: 8443, uuid: 1111, grpc-opts: { grpc-service-name: "my-svc" } }
""".trimIndent()
        val merged = ConfigComposer.merge(listOf(flow), settings)
        assertTrue(merged.contains("\$1/月"))
        assertTrue(merged.contains("grpc-service-name: \"my-svc\""))

        val non443 = "vless://11111111-2222-3333-4444-555555555555@us.example.com:8443?security=tls&sni=us.example.com#US8443"
        val out = ConfigComposer.compose(non443, settings)
        assertTrue(out.contains("port: 8443"))
    }

    @Test
    fun parseProxiesPreviewSupportsBlockFlowInlineAndSavedSelections() {
        val yaml = """
proxies:
  - name: "🇭🇰 香港 01"
    type: vless
    server: hk1.example.com
    port: 443
    udp: true
  - { name: "🇯🇵 日本 01", type: hysteria2, server: jp1.example.com, port: 443, password: p }
  - { name: "🇺🇸 美国 01", type: ss, server: us1.example.com, port: 8388, cipher: aes-128-gcm, password: p }
proxy-groups:
  - name: "🚀 节点选择"
    type: select
    proxies:
      - "♻️ 自动选择"
      - "🇭🇰 香港 01"
      - "🇯🇵 日本 01"
      - "🇺🇸 美国 01"
  - { name: "♻️ 自动选择", type: url-test, proxies: ["🇭🇰 香港 01", "🇯🇵 日本 01"] }
  - name: "🇭🇰 香港"
    type: url-test
    include-all: true
    filter: "(?i)香港|hk"
rules:
  - MATCH,🚀 节点选择
""".trimIndent()
        val preview = ConfigComposer.parseProxiesPreview(
            yaml = yaml,
            savedSelections = mapOf("🚀 节点选择" to "🇯🇵 日本 01"),
            previousDelays = mapOf("🇯🇵 日本 01" to (88 to true))
        )
        assertEquals(3, preview.nodes.size)
        assertEquals("Vless", preview.nodes[0].type)
        assertTrue(preview.nodes[0].udp)
        assertEquals("Hysteria2", preview.nodes[1].type)
        assertTrue(preview.nodes[1].udp)
        assertEquals(88, preview.nodes[1].delay)
        assertEquals("Shadowsocks", preview.nodes[2].type)

        assertEquals(3, preview.groups.size)
        val main = preview.groups.first { it.name == "🚀 节点选择" }
        assertEquals("Selector", main.type)
        assertEquals("🇯🇵 日本 01", main.now)
        assertEquals(4, main.nodes.size)

        val auto = preview.groups.first { it.name == "♻️ 自动选择" }
        assertEquals("URLTest", auto.type)
        assertEquals(listOf("🇭🇰 香港 01", "🇯🇵 日本 01"), auto.nodes)

        val hk = preview.groups.first { it.name == "🇭🇰 香港" }
        assertEquals(listOf("🇭🇰 香港 01"), hk.nodes)
    }

    @Test
    fun parseProxiesPreviewResolvesProxyProvidersAndJsonFlowItems() {
        val yaml = """
proxy-providers:
  remote_provider: { type: http, path: ./proxies/remote_provider.yml, url: "https://example.com/sub" }
proxies:
  - { name: "🇭🇰 香港直连", type: vless, server: hk.example.com, port: 443, udp: true }
proxy-groups:
  - { type: select, name: "🚀 节点选择", use: [remote_provider], proxies: ["🇭🇰 香港直连"] }
rules:
  - MATCH,🚀 节点选择
""".trimIndent()
        val providerFile = """
proxies:
  - {"name":"新加坡01 AWS","type":"vless","server":"sg.example.com","port":32100,"udp":true}
  - {"type":"trojan","name":"🇯🇵 日本01丨专线B","server":"jp.example.com","port":443,"udp":true}
""".trimIndent()
        val preview = ConfigComposer.parseProxiesPreview(
            yaml = yaml,
            savedSelections = mapOf("🚀 节点选择" to "🇯🇵 日本01丨专线B"),
            providerResolver = { path -> if (path == "./proxies/remote_provider.yml") providerFile else null }
        )
        assertEquals(3, preview.nodes.size)
        assertTrue(preview.nodes.any { it.name == "新加坡01 AWS" && it.type == "Vless" && it.udp })
        assertTrue(preview.nodes.any { it.name == "🇯🇵 日本01丨专线B" && it.type == "Trojan" })
        val main = preview.groups.first { it.name == "🚀 节点选择" }
        assertEquals("🇯🇵 日本01丨专线B", main.now)
        assertEquals(listOf("🇭🇰 香港直连", "新加坡01 AWS", "🇯🇵 日本01丨专线B"), main.nodes)
    }

    @Test
    fun composeEmbedsUplinkInterfaceTamesLazyProbesAndUsesPureIpProxyDns() {
        val raw = """
proxy-providers:
  remote_provider: { type: http, path: ./proxies/remote_provider.yml, url: "https://example.com/sub", health-check: { enable: true, url: "https://www.gstatic.com/generate_204", interval: 300 } }
proxies:
  - { name: "HK 01", type: vless, server: hk.example.com, port: 443, uuid: 1111 }
proxy-groups:
  - { name: "🚀 节点选择", type: select, proxies: ["⚡ 自动选择", "HK 01"] }
  - { name: "⚡ 自动选择", type: url-test, proxies: ["HK 01"], interval: 300, lazy: false }
rules:
  - MATCH,🚀 节点选择
""".trimIndent()
        val out = ConfigComposer.compose(raw, settings.copy(ipv6 = false), uplinkInterface = "rmnet_data3")
        assertTrue(out.contains("interface-name: \"rmnet_data3\""))
        assertTrue(out.contains("stack: gvisor"))
        assertTrue(out.contains("ipv6: true"))
        assertTrue(out.contains("store-fake-ip: true"))
        val dnsSection = out.substringAfter("dns:").substringBefore("proxies:")
        assertTrue(dnsSection.contains("enhanced-mode: fake-ip"))
        assertTrue(dnsSection.contains("respect-rules: false"))
        assertTrue(dnsSection.contains("ipv6: false"))
        assertTrue(dnsSection.contains("https://223.5.5.5/dns-query#DIRECT&disable-ipv6=true"))
        assertTrue(dnsSection.contains("https://1.12.12.12/dns-query#DIRECT&disable-ipv6=true"))
        assertFalse(dnsSection.contains("dns.alidns.com"))
        assertFalse(dnsSection.contains("doh.pub"))
        assertFalse(out.contains("lazy: false"))
        assertTrue(out.contains("lazy: true"))
        assertTrue(out.contains("health-check: { enable: true, url: \"https://www.gstatic.com/generate_204\", interval: 300 , lazy: true }"))
        val psnSection = out.substringAfter("proxy-server-nameserver:").substringBefore("direct-nameserver:")
        assertFalse(psnSection.contains("dns.alidns.com"))
        assertFalse(psnSection.contains("doh.pub"))
        assertTrue(psnSection.contains("https://223.5.5.5/dns-query#disable-ipv6=true"))
        assertTrue(psnSection.contains("https://1.12.12.12/dns-query#disable-ipv6=true"))
        assertTrue(psnSection.contains("223.5.5.5#disable-ipv6=true"))
        val directDnsSection = out.substringAfter("direct-nameserver:").substringBefore("direct-nameserver-follow-policy:")
        assertFalse(directDnsSection.contains("dns.alidns.com"))
        assertFalse(directDnsSection.contains("doh.pub"))
        assertTrue(directDnsSection.contains("https://223.5.5.5/dns-query#disable-ipv6=true"))
        assertTrue(directDnsSection.contains("https://1.12.12.12/dns-query#disable-ipv6=true"))
        assertTrue(directDnsSection.contains("223.5.5.5#disable-ipv6=true"))
        assertTrue(out.contains("routing-mark: 16777216"))
        assertTrue(out.contains("auto-detect-interface: false"))
        assertTrue(out.contains("find-process-mode: always"))
        assertTrue(out.contains("223.5.5.5#DIRECT&disable-ipv6=true"))
    }

    @Test
    fun stripsDocumentDelimitersAndExtraManagedKeys() {
        val raw = """
---
authentication:
  - "user:pass"
iptables:
  enable: false
proxies:
  - { name: "HK 01", type: ss, server: hk.example.com, port: 443, cipher: aes-128-gcm, password: p }
rules:
  - MATCH,DIRECT
...
""".trimIndent()
        val out = ConfigComposer.compose(raw, settings.copy(ipv6 = true))
        assertFalse(out.contains("authentication:"))
        assertFalse(out.contains("iptables:"))
        assertFalse(out.lines().any { it.trim() == "---" || it.trim() == "..." })
        assertTrue(out.contains("223.5.5.5#DIRECT"))
        assertFalse(out.contains("disable-ipv6=true"))
    }

    @Test
    fun toProbeConfigDisablesTunAndUsesIsolatedControllerPort() {
        val base = ConfigComposer.compose(links, settings)
        val probe = ConfigComposer.toProbeConfig(base, settings, controllerPort = 19090, dnsPort = 11053)
        assertTrue(probe.contains("external-controller: 127.0.0.1:19090"))
        assertTrue(probe.contains("tun:\n  enable: false"))
        assertTrue(probe.contains("store-selected: false"))
        assertTrue(probe.contains("listen: 127.0.0.1:11053"))
        assertFalse(probe.contains("mixed-port:"))
        assertFalse(probe.contains("mihomo0"))
        assertTrue(probe.contains("proxies:"))
    }

    @Test
    fun thirdPartySubscriptionAlwaysInjectsPrivateLanDirectRules() {
        val out = ConfigComposer.compose(clashSub, settings)
        assertTrue(out.contains("DOMAIN-SUFFIX,lan,DIRECT"))
        assertTrue(out.contains("DOMAIN-SUFFIX,local,DIRECT"))
        assertTrue(out.contains("IP-CIDR,192.168.0.0/16,DIRECT,no-resolve"))
        assertTrue(out.contains("IP-CIDR,10.0.0.0/8,DIRECT,no-resolve"))
        assertTrue(out.contains("IP-CIDR,172.16.0.0/12,DIRECT,no-resolve"))
        assertTrue(out.contains("IP-CIDR,100.64.0.0/10,DIRECT,no-resolve"))
        assertTrue(out.indexOf("IP-CIDR,192.168.0.0/16,DIRECT,no-resolve") < out.indexOf("MATCH,PROXY"))
    }

    private fun dump(name: String, content: String) {
        val dir = File("build/test-configs").apply { mkdirs() }
        File(dir, name).writeText(content)
    }
}