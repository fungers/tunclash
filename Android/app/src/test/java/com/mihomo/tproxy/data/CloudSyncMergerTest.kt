package com.mihomo.tproxy.data

import com.mihomo.tproxy.model.CloudSyncSnapshot
import com.mihomo.tproxy.model.Profile
import com.mihomo.tproxy.model.ProxySettings
import com.mihomo.tproxy.model.SyncedProxySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncMergerTest {

    @Test
    fun newDeviceAdoptsCloudSnapshotCleanly() {
        val remoteProfile = Profile(
            id = "p1",
            name = "主力订阅",
            kind = "url",
            url = "https://example.com/sub",
            content = "proxies:\n  - {name: HK, type: ss}",
            updatedAt = 2_000L,
            nodeCount = 1
        )
        val remote = CloudSyncSnapshot(
            revision = 3L,
            updatedAt = 2_000L,
            profiles = listOf(remoteProfile),
            activeId = "p1",
            activeUpdatedAt = 2_000L,
            selectedNodes = mapOf("p1" to mapOf("Proxy" to "HK")),
            selectionsUpdatedAt = 2_000L,
            settings = SyncedProxySettings(mode = "global", customRulesTop = "DOMAIN,a.com,DIRECT"),
            settingsUpdatedAt = 2_000L
        )
        val local = CloudSyncSnapshot(
            revision = 0L,
            profiles = emptyList(),
            activeId = "",
            activeUpdatedAt = 0L,
            settings = SyncedProxySettings(),
            settingsUpdatedAt = 0L
        )

        val res = CloudSyncMerger.merge(local, remote, nowMs = 3_000L)
        assertTrue(res.localChanged)
        assertFalse(res.remoteNeedsPush)
        assertEquals(listOf(remoteProfile), res.merged.profiles)
        assertEquals("p1", res.merged.activeId)
        assertEquals("HK", res.merged.selectedNodes["p1"]?.get("Proxy"))
        assertEquals("global", res.merged.settings?.mode)
        assertEquals("DOMAIN,a.com,DIRECT", res.merged.settings?.customRulesTop)
    }

    @Test
    fun mergesDistinctProfilesAndDeduplicatesSameSubscriptionUrl() {
        val pLocalOnly = Profile(id = "l1", name = "本地节点", kind = "links", content = "ss://a", updatedAt = 1_500L)
        val pLocalDup = Profile(id = "dupA", name = "机场旧", kind = "url", url = "https://sub.test/1", content = "old", updatedAt = 1_000L)
        val pRemoteDup = Profile(id = "dupB", name = "机场新", kind = "url", url = "https://sub.test/1", content = "new", updatedAt = 3_000L)

        val local = CloudSyncSnapshot(
            profiles = listOf(pLocalOnly, pLocalDup),
            activeId = "dupA",
            activeUpdatedAt = 1_000L
        )
        val remote = CloudSyncSnapshot(
            revision = 2L,
            profiles = listOf(pRemoteDup),
            activeId = "dupB",
            activeUpdatedAt = 3_000L
        )

        val res = CloudSyncMerger.merge(local, remote, nowMs = 4_000L)
        assertTrue(res.localChanged)
        assertTrue(res.remoteNeedsPush)
        assertEquals(2, res.merged.profiles.size)
        assertEquals(setOf("l1", "dupB"), res.merged.profiles.map { it.id }.toSet())
        assertEquals("dupB", res.merged.activeId)
    }

    @Test
    fun deletionTombstoneRemovesProfileOnOtherDevice() {
        val p1 = Profile(id = "p1", name = "旧节点", kind = "links", content = "ss://1", updatedAt = 1_000L)
        val p2 = Profile(id = "p2", name = "保留节点", kind = "links", content = "ss://2", updatedAt = 1_000L)

        val local = CloudSyncSnapshot(
            profiles = listOf(p1, p2),
            activeId = "p1",
            activeUpdatedAt = 1_000L
        )
        val remote = CloudSyncSnapshot(
            revision = 4L,
            profiles = listOf(p2),
            deletedProfiles = mapOf("p1" to 2_500L),
            activeId = "p2",
            activeUpdatedAt = 2_500L
        )

        val res = CloudSyncMerger.merge(local, remote, nowMs = 3_000L)
        assertTrue(res.localChanged)
        assertEquals(listOf("p2"), res.merged.profiles.map { it.id })
        assertEquals("p2", res.merged.activeId)
    }

    @Test
    fun syncedSettingsPreservePerAppAndLocalSecret() {
        val local = ProxySettings(
            mode = "rule",
            perAppEnabled = true,
            perAppWhitelist = true,
            perAppPackages = setOf("com.example.app"),
            secret = "my-local-secret"
        )
        val synced = SyncedProxySettings(
            mode = "global",
            adBlock = true,
            customRulesTop = "DOMAIN-SUFFIX,openai.com,Proxy"
        )
        val applied = synced.applyOnto(local)
        assertEquals("global", applied.mode)
        assertTrue(applied.adBlock)
        assertEquals("DOMAIN-SUFFIX,openai.com,Proxy", applied.customRulesTop)
        // Per-app & secret must remain untouched!
        assertTrue(applied.perAppEnabled)
        assertTrue(applied.perAppWhitelist)
        assertEquals(setOf("com.example.app"), applied.perAppPackages)
        assertEquals("my-local-secret", applied.secret)
    }

    @Test
    fun vpnModePreservesBackendBootStartAndCompatibleTunStack() {
        val localVpn = ProxySettings(
            mode = "rule",
            tunStack = "gvisor",
            bootStart = false,
            proxyBackend = "vpn",
            perAppEnabled = true,
            perAppWhitelist = true,
            perAppPackages = setOf("0:com.android.chrome"),
            secret = "vpn-local-secret"
        )
        val cloudFromRoot = SyncedProxySettings(
            mode = "global",
            tunStack = "system",
            bootStart = true,
            adBlock = true,
            customRulesTop = "DOMAIN,example.com,DIRECT"
        )

        val appliedVpn = cloudFromRoot.applyOnto(localVpn, preserveVpnLocalFields = true)
        assertEquals("global", appliedVpn.mode)
        assertTrue(appliedVpn.adBlock)
        assertEquals("DOMAIN,example.com,DIRECT", appliedVpn.customRulesTop)
        // Non-root VPN device keeps its own backend, bootStart, compatible TUN stack, per-app, and secret
        assertEquals("vpn", appliedVpn.proxyBackend)
        assertFalse(appliedVpn.bootStart)
        assertEquals("gvisor", appliedVpn.tunStack)
        assertTrue(appliedVpn.perAppEnabled)
        assertEquals(setOf("0:com.android.chrome"), appliedVpn.perAppPackages)
        assertEquals("vpn-local-secret", appliedVpn.secret)

        // Root mode (preserveVpnLocalFields = false) keeps original behavior untouched
        val appliedRoot = cloudFromRoot.applyOnto(localVpn.copy(proxyBackend = "root"), preserveVpnLocalFields = false)
        assertEquals("root", appliedRoot.proxyBackend)
        assertTrue(appliedRoot.bootStart)
        assertEquals("system", appliedRoot.tunStack)
    }

    @Test
    fun snapshotJsonRoundTripPreservesAllFields() {
        val original = CloudSyncSnapshot(
            revision = 5L,
            updatedAt = 9_999L,
            updatedByDevice = "Pixel 9",
            profiles = listOf(
                Profile(id = "a1", name = "测试", kind = "yaml", content = "proxies: []", updatedAt = 8_000L, nodeCount = 3)
            ),
            deletedProfiles = mapOf("old1" to 7_000L),
            activeId = "a1",
            activeUpdatedAt = 8_000L,
            selectedNodes = mapOf("a1" to mapOf("Proxy" to "JP-1")),
            selectionsUpdatedAt = 8_500L,
            settings = SyncedProxySettings(mode = "rule", dnsPreset = "google", customRulesBottom = "MATCH,DIRECT"),
            settingsUpdatedAt = 8_600L
        )
        val json = CloudSyncApi.encodeSnapshot(original).apply {
            put("revision", original.revision)
            put("updatedAt", original.updatedAt)
            put("updatedByDevice", original.updatedByDevice)
        }
        val decoded = CloudSyncApi.decodeSnapshot(json)
        assertEquals(original, decoded)
    }
}
