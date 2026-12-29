package com.mihomo.tproxy.core

import com.mihomo.tproxy.model.OutboundIpState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class OutboundIpProberTest {

    @Test
    fun isValidPublicIpFiltersPrivateAndInvalidAddresses() {
        assertTrue(OutboundIpProber.isValidPublicIp("1.1.1.1"))
        assertTrue(OutboundIpProber.isValidPublicIp("103.84.216.18"))
        assertTrue(OutboundIpProber.isValidPublicIp("2001:4860:4860::8888"))

        assertFalse(OutboundIpProber.isValidPublicIp(""))
        assertFalse(OutboundIpProber.isValidPublicIp("not-an-ip"))
        assertFalse(OutboundIpProber.isValidPublicIp("127.0.0.1"))
        assertFalse(OutboundIpProber.isValidPublicIp("10.0.0.5"))
        assertFalse(OutboundIpProber.isValidPublicIp("172.16.0.1"))
        assertFalse(OutboundIpProber.isValidPublicIp("192.168.1.1"))
        assertFalse(OutboundIpProber.isValidPublicIp("100.64.0.1"))
        assertFalse(OutboundIpProber.isValidPublicIp("169.254.1.1"))
        assertFalse(OutboundIpProber.isValidPublicIp("0.0.0.0"))
        assertFalse(OutboundIpProber.isValidPublicIp("255.255.255.255"))
        assertFalse(OutboundIpProber.isValidPublicIp("::1"))
        assertFalse(OutboundIpProber.isValidPublicIp("fc00::1"))
        assertFalse(OutboundIpProber.isValidPublicIp("fe80::1"))
    }

    @Test
    fun parsersDecodeAllSupportedSources() {
        val cf = OutboundIpProber.parseCloudflareTrace("fl=123\nip=104.28.1.2\nloc=JP\n", true)
        assertNotNull(cf)
        assertEquals("104.28.1.2", cf!!.ip)
        assertEquals("JP", cf.countryCode)
        assertTrue(cf.viaProxy)

        val ipSb = OutboundIpProber.parseIpSb(
            """{"ip":"103.84.216.18","country_code":"jp","country":"Japan","city":"Tokyo","isp":"SoftBank","asn":17676}""",
            true
        )
        assertEquals("AS17676", ipSb?.asn)
        assertEquals("SoftBank", ipSb?.isp)
        assertEquals("Tokyo", ipSb?.city)

        val ipInfo = OutboundIpProber.parseIpInfo(
            """{"ip":"8.8.8.8","country":"US","city":"Mountain View","org":"AS15169 Google LLC"}""",
            true
        )
        assertEquals("AS15169", ipInfo?.asn)
        assertEquals("Google LLC", ipInfo?.isp)
        assertEquals("US", ipInfo?.countryCode)

        val geoJs = OutboundIpProber.parseGeoJs(
            """{"ip":"1.0.0.1","country_code":"AU","country":"Australia","city":"Sydney","organization_name":"Cloudflare, Inc.","asn":13335}""",
            true
        )
        assertEquals("AS13335", geoJs?.asn)
        assertEquals("Cloudflare, Inc.", geoJs?.isp)

        val ipWho = OutboundIpProber.parseIpWhoIs(
            """{"success":true,"ip":"9.9.9.9","country_code":"CH","country":"Switzerland","city":"Zurich","connection":{"asn":19281,"isp":"Quad9"}}""",
            true
        )
        assertEquals("AS19281", ipWho?.asn)
        assertEquals("Quad9", ipWho?.isp)
        assertNull(OutboundIpProber.parseIpWhoIs("""{"success":false,"ip":"9.9.9.9"}""", true))

        val identMe = OutboundIpProber.parseIdentMe(
            """{"ip":"45.11.22.33","cc":"DE","country":"Germany","city":"Frankfurt","aso":"Hetzner","asn":24940}""",
            true
        )
        assertEquals("DE", identMe?.countryCode)
        assertEquals("Hetzner", identMe?.isp)

        val ipQuery = OutboundIpProber.parseIpQuery(
            """{"ip":"203.0.113.10","location":{"country_code":"SG","country":"Singapore","city":"Singapore"},"isp":{"isp":"Singtel","asn":"AS7473"}}""",
            true
        )
        assertEquals("SG", ipQuery?.countryCode)
        assertEquals("AS7473", ipQuery?.asn)

        val countryIs = OutboundIpProber.parseCountryIs("""{"ip":"198.51.100.8","country":"gb"}""", true)
        assertEquals("GB", countryIs?.countryCode)

        val ipip = OutboundIpProber.parseIpipNet(
            """{"ret":"ok","data":{"ip":"223.5.5.5","location":["中国","浙江","杭州","","阿里云"]}}""",
            false
        )
        assertEquals("CN", ipip?.countryCode)
        assertEquals("杭州", ipip?.city)
        assertEquals("阿里云", ipip?.isp)

        val baidu = OutboundIpProber.parseBaiduQifu(
            """{"code":"Success","ip":"114.114.114.114","data":{"country":"中国","prov":"江苏","city":"南京","isp":"电信","areacode":"CN","asnumber":"4134"}}""",
            false
        )
        assertEquals("CN", baidu?.countryCode)
        assertEquals("南京", baidu?.city)
        assertEquals("电信", baidu?.isp)
        assertEquals("AS4134", baidu?.asn)
        assertNull(OutboundIpProber.parseBaiduQifu("""{"code":"Failed","ip":"114.114.114.114"}""", false))
    }

    @Test
    fun raceReturnsFastSecondSourceWithoutWaitingForSlowFirstSource() = runBlocking {
        val sources = listOf(
            IpSourceSpec("slow", "https://slow.invalid", rich = true, parser = OutboundIpProber::parseIpSb),
            IpSourceSpec("fast", "https://fast.invalid", rich = true, parser = OutboundIpProber::parseIpSb)
        )
        val start = System.currentTimeMillis()
        val result = OutboundIpProber.probe(
            proxy = Proxy.NO_PROXY,
            viaProxy = true,
            staggerMs = 500L,
            totalTimeoutMs = 3_000L,
            sources = sources
        ) { spec ->
            if (spec.name == "slow") {
                delay(2_500L)
                """{"ip":"1.1.1.1","country_code":"US","city":"SlowCity","isp":"SlowISP"}"""
            } else {
                delay(30L)
                """{"ip":"103.84.216.18","country_code":"JP","city":"Tokyo","isp":"SoftBank","asn":17676}"""
            }
        }
        val elapsed = System.currentTimeMillis() - start
        assertEquals("103.84.216.18", result.ip)
        assertEquals("SoftBank", result.isp)
        assertFalse(result.loading)
        assertFalse(result.enriching)
        assertTrue("Expected fast race finish, took ${elapsed}ms", elapsed < 800L)
    }

    @Test
    fun earlyFailureImmediatelyLaunchesFallbackSourceWithoutStaggerWait() = runBlocking {
        val launchedOrder = CopyOnWriteArrayList<String>()
        val sources = listOf(
            IpSourceSpec("fail1", "https://f1.invalid", rich = true, parser = OutboundIpProber::parseIpSb),
            IpSourceSpec("slow2", "https://s2.invalid", rich = true, parser = OutboundIpProber::parseIpSb),
            IpSourceSpec("ok3", "https://ok3.invalid", rich = true, parser = OutboundIpProber::parseIpSb)
        )
        val start = System.currentTimeMillis()
        val result = OutboundIpProber.probe(
            proxy = Proxy.NO_PROXY,
            viaProxy = true,
            staggerMs = 2_000L,
            totalTimeoutMs = 4_000L,
            sources = sources
        ) { spec ->
            launchedOrder += spec.name
            when (spec.name) {
                "fail1" -> null
                "slow2" -> {
                    delay(3_000L)
                    null
                }
                else -> {
                    delay(20L)
                    """{"ip":"8.8.8.8","country_code":"US","city":"NYC","isp":"Google"}"""
                }
            }
        }
        val elapsed = System.currentTimeMillis() - start
        assertEquals("8.8.8.8", result.ip)
        assertTrue(launchedOrder.contains("ok3"))
        assertTrue("Expected immediate fallback, took ${elapsed}ms", elapsed < 800L)
    }

    @Test
    fun lightweightAnswerTriggersOnPartialThenUpgradesToRichGeo() = runBlocking {
        val partials = CopyOnWriteArrayList<OutboundIpState>()
        val sources = listOf(
            IpSourceSpec("cf", "https://cf.invalid", rich = false, parser = OutboundIpProber::parseCloudflareTrace),
            IpSourceSpec("rich", "https://rich.invalid", rich = true, parser = OutboundIpProber::parseIpSb)
        )
        val result = OutboundIpProber.probe(
            proxy = Proxy.NO_PROXY,
            viaProxy = true,
            onPartial = { partials += it },
            staggerMs = 300L,
            totalTimeoutMs = 3_000L,
            enrichGraceMs = 1_500L,
            sources = sources
        ) { spec ->
            if (spec.name == "cf") {
                delay(20L)
                "ip=104.28.1.2\nloc=JP\n"
            } else {
                delay(180L)
                """{"ip":"104.28.1.2","country_code":"JP","city":"Tokyo","isp":"Cloudflare","asn":13335}"""
            }
        }
        assertEquals(1, partials.size)
        assertEquals("104.28.1.2", partials[0].ip)
        assertEquals("JP", partials[0].countryCode)
        assertTrue(partials[0].enriching)
        assertFalse(partials[0].loading)

        assertEquals("104.28.1.2", result.ip)
        assertEquals("Tokyo", result.city)
        assertEquals("Cloudflare", result.isp)
        assertEquals("AS13335", result.asn)
        assertFalse(result.enriching)
    }

    @Test
    fun lightweightAnswerCompletesGracefullyWhenRichSourcesTimeout() = runBlocking {
        val partials = AtomicInteger(0)
        val sources = listOf(
            IpSourceSpec("cf", "https://cf.invalid", rich = false, parser = OutboundIpProber::parseCloudflareTrace),
            IpSourceSpec("rich", "https://rich.invalid", rich = true, parser = OutboundIpProber::parseIpSb)
        )
        val start = System.currentTimeMillis()
        val result = OutboundIpProber.probe(
            proxy = Proxy.NO_PROXY,
            viaProxy = true,
            onPartial = { partials.incrementAndGet() },
            staggerMs = 200L,
            totalTimeoutMs = 5_000L,
            enrichGraceMs = 220L,
            sources = sources
        ) { spec ->
            if (spec.name == "cf") {
                delay(20L)
                "ip=1.1.1.1\nloc=US\n"
            } else {
                delay(3_000L)
                null
            }
        }
        val elapsed = System.currentTimeMillis() - start
        assertEquals(1, partials.get())
        assertEquals("1.1.1.1", result.ip)
        assertEquals("US", result.countryCode)
        assertEquals("", result.error)
        assertFalse(result.enriching)
        assertTrue("Expected enrich grace deadline, took ${elapsed}ms", elapsed < 900L)
    }

    @Test
    fun returnsErrorWhenAllSourcesFail() = runBlocking {
        val sources = listOf(
            IpSourceSpec("s1", "https://s1.invalid", rich = false, parser = OutboundIpProber::parseCloudflareTrace),
            IpSourceSpec("s2", "https://s2.invalid", rich = true, parser = OutboundIpProber::parseIpSb)
        )
        val result = OutboundIpProber.probe(
            proxy = Proxy.NO_PROXY,
            viaProxy = true,
            staggerMs = 50L,
            totalTimeoutMs = 500L,
            sources = sources
        ) { null }
        assertEquals("", result.ip)
        assertTrue(result.error.isNotBlank())
        assertTrue(result.viaProxy)
    }
}
