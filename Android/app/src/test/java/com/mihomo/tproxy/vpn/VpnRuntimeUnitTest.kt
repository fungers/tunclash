package com.mihomo.tproxy.vpn

import com.mihomo.tproxy.core.ConfigComposer
import com.mihomo.tproxy.core.RuntimeBackend
import com.mihomo.tproxy.core.RuntimeBackendResolver
import com.mihomo.tproxy.model.CoreUiState
import com.mihomo.tproxy.model.Profile
import com.mihomo.tproxy.model.ProxySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnRuntimeUnitTest {

    private val sampleProfile = """
        proxies:
          - name: HK-01
            type: ss
            server: 1.2.3.4
            port: 443
            cipher: aes-128-gcm
            password: pass
        proxy-groups:
          - name: 🚀 节点选择
            type: select
            proxies:
              - HK-01
        rules:
          - MATCH,🚀 节点选择
    """.trimIndent()

    @Test
    fun configComposer_vpnModeDisablesKernelTunAndOmitsInterfaceName() {
        val settings = ProxySettings(
            mode = "rule",
            ipv6 = false,
            perAppEnabled = true,
            perAppWhitelist = true,
            perAppPackages = setOf("com.android.chrome"),
            perAppUids = setOf(10234),
            secret = "test-sec"
        )
        val yaml = ConfigComposer.compose(sampleProfile, settings, uplinkInterface = "wlan0", vpnMode = true)
        assertTrue("VPN YAML must set tun.enable: false", yaml.contains("tun:\n  enable: false\n"))
        assertFalse("VPN YAML must not pin interface-name", yaml.contains("interface-name:"))
        assertFalse("VPN YAML must not enable auto-route", yaml.contains("auto-route: true"))
        assertFalse("VPN YAML must not emit device: mihomo0", yaml.contains("device: mihomo0"))
        assertTrue("VPN YAML must keep local controller", yaml.contains("external-controller: 127.0.0.1:9090"))
        assertTrue("VPN YAML must keep mixed-port", yaml.contains("mixed-port: 7890"))
        assertTrue("VPN YAML must keep strict process finding", yaml.contains("find-process-mode: strict"))
        assertTrue("VPN YAML must keep IPv6 reject rule when ipv6=false", yaml.contains("IP-CIDR6,::/0,REJECT"))
    }

    @Test
    fun configComposer_rootModeOutputRemainsByteIdenticalToDefault() {
        val settings = ProxySettings(
            mode = "rule",
            ipv6 = false,
            perAppEnabled = true,
            perAppWhitelist = false,
            perAppUids = setOf(10100),
            secret = "root-sec"
        )
        val defaultOut = ConfigComposer.compose(sampleProfile, settings, uplinkInterface = "rmnet_data2")
        val explicitRootOut = ConfigComposer.compose(sampleProfile, settings, uplinkInterface = "rmnet_data2", vpnMode = false)
        assertEquals(defaultOut, explicitRootOut)
        assertTrue(explicitRootOut.contains("tun:\n  enable: true\n"))
        assertTrue(explicitRootOut.contains("interface-name: \"rmnet_data2\""))
        assertTrue(explicitRootOut.contains("device: mihomo0"))
    }

    @Test
    fun runtimeBackendResolver_autoAndManualSwitching() {
        assertEquals(RuntimeBackend.ROOT, RuntimeBackendResolver.resolve(hasRoot = true, preference = "auto"))
        assertEquals(RuntimeBackend.VPN, RuntimeBackendResolver.resolve(hasRoot = false, preference = "auto"))
        assertEquals(RuntimeBackend.VPN, RuntimeBackendResolver.resolve(hasRoot = true, preference = "vpn"))
        assertEquals(RuntimeBackend.VPN, RuntimeBackendResolver.resolve(hasRoot = false, preference = "vpn"))
        assertEquals(RuntimeBackend.ROOT, RuntimeBackendResolver.resolve(hasRoot = true, preference = "root"))
        assertEquals(RuntimeBackend.VPN, RuntimeBackendResolver.resolve(hasRoot = false, preference = "root"))
    }

    @Test
    fun coreUiState_canRunInVpnModeWithoutRoot() {
        val vpnState = CoreUiState(ready = true, rootOk = false, activeBackend = "vpn")
        assertTrue(vpnState.isVpnMode)
        assertTrue(vpnState.canRun)

        val rootMissingState = CoreUiState(ready = true, rootOk = false, activeBackend = "root")
        assertFalse(rootMissingState.isVpnMode)
        assertFalse(rootMissingState.canRun)

        val rootOkState = CoreUiState(ready = true, rootOk = true, activeBackend = "root")
        assertFalse(rootOkState.isVpnMode)
        assertTrue(rootOkState.canRun)
    }

    @Test
    fun vpnAccessControl_allAppsDisallowsSelfOnly() {
        val plan = VpnAccessControl.buildPlan(
            ProxySettings(perAppEnabled = false),
            selfPackageName = "com.mihomo.tproxy"
        )
        assertTrue(plan.allowedPackages.isEmpty())
        assertEquals(setOf("com.mihomo.tproxy"), plan.disallowedPackages)
    }

    @Test
    fun vpnAccessControl_whitelistFiltersMultiUserKeysAndHandlesEmptyListSafely() {
        val withClones = VpnAccessControl.buildPlan(
            ProxySettings(
                perAppEnabled = true,
                perAppWhitelist = true,
                perAppPackages = setOf("com.android.chrome", "999:com.tencent.mm", "com.mihomo.tproxy")
            ),
            selfPackageName = "com.mihomo.tproxy"
        )
        assertEquals(setOf("com.android.chrome"), withClones.allowedPackages)
        assertTrue(withClones.disallowedPackages.isEmpty())

        // Empty whitelist must NOT fall back to capturing every app.
        val emptyWhitelist = VpnAccessControl.buildPlan(
            ProxySettings(perAppEnabled = true, perAppWhitelist = true, perAppPackages = emptySet()),
            selfPackageName = "com.mihomo.tproxy"
        )
        assertEquals(setOf("com.mihomo.tproxy"), emptyWhitelist.allowedPackages)
        assertTrue(emptyWhitelist.disallowedPackages.isEmpty())
    }

    @Test
    fun vpnAccessControl_blacklistAlwaysExcludesSelfAndFiltersClones() {
        val plan = VpnAccessControl.buildPlan(
            ProxySettings(
                perAppEnabled = true,
                perAppWhitelist = false,
                perAppPackages = setOf("com.tencent.mm", "10:com.example.work")
            ),
            selfPackageName = "com.mihomo.tproxy"
        )
        assertTrue(plan.allowedPackages.isEmpty())
        assertEquals(setOf("com.tencent.mm", "com.mihomo.tproxy"), plan.disallowedPackages)
    }

    @Test
    fun vpnServiceHelpers_parseIpv4Ipv6AndNormalizeStack() {
        val v4 = FhVpnService.parseSocketAddress("198.18.0.1:54321")
        assertNotNull(v4)
        assertEquals(54321, v4?.port)

        val v6 = FhVpnService.parseSocketAddress("[fdfe:dcba:9876::1]:443")
        assertNotNull(v6)
        assertEquals(443, v6?.port)

        assertNull(FhVpnService.parseSocketAddress("invalid"))
        assertEquals("gvisor", FhVpnService.normalizeVpnStack("unknown"))
        assertEquals("mixed", FhVpnService.normalizeVpnStack("Mixed"))
        assertEquals("system", FhVpnService.normalizeVpnStack("system"))
    }

    @Test
    fun vpnStartGuard_blocksEmptyOrNodeLessProfilesAndAutoSelectsValidOne() {
        val noProfiles = VpnStartGuard.checkProfiles(emptyList(), "")
        assertTrue(noProfiles is VpnStartGuard.CheckResult.Blocked)

        val emptyProfile = Profile(id = "p0", name = "空配置", kind = "yaml", content = "rules:\n  - MATCH,DIRECT", nodeCount = 0)
        val blockedEmpty = VpnStartGuard.checkProfiles(listOf(emptyProfile), "p0")
        assertTrue(blockedEmpty is VpnStartGuard.CheckResult.Blocked)

        val validProfile = Profile(id = "p1", name = "主力订阅", kind = "url", content = sampleProfile, nodeCount = 1)
        assertEquals(
            VpnStartGuard.CheckResult.AutoSelectProfile("p1"),
            VpnStartGuard.checkProfiles(listOf(emptyProfile, validProfile), "")
        )
        assertEquals(
            VpnStartGuard.CheckResult.Ready,
            VpnStartGuard.checkProfiles(listOf(validProfile), "p1")
        )

        val providerOnly = Profile(
            id = "p2",
            name = "Provider 订阅",
            kind = "yaml",
            content = "proxy-providers:\n  airport:\n    type: http\n    url: https://example.com/p.yaml\n",
            nodeCount = 0
        )
        assertEquals(
            VpnStartGuard.CheckResult.Ready,
            VpnStartGuard.checkProfiles(listOf(providerOnly), "p2")
        )
    }

    @Test
    fun vpnNotificationFormatting_reflectsModePauseAndNode() {
        assertEquals("FhClash · 规则模式", FhVpnService.formatNotificationTitle("rule", paused = false))
        assertEquals("FhClash · 全局代理", FhVpnService.formatNotificationTitle("global", paused = false))
        assertEquals("FhClash · 已暂停（直连）", FhVpnService.formatNotificationTitle("rule", paused = true))

        assertEquals("当前节点：HK-01", FhVpnService.formatNotificationBody("rule", paused = false, nodeName = "HK-01"))
        assertEquals("系统 VPN 运行中", FhVpnService.formatNotificationBody("rule", paused = false, nodeName = ""))
        assertEquals("当前全部流量直连", FhVpnService.formatNotificationBody("direct", paused = false, nodeName = "HK-01"))
        assertTrue(FhVpnService.formatNotificationBody("rule", paused = true, nodeName = "HK-01").contains("恢复"))
    }

    @Test
    fun vpnLocalBypassCidrs_neverExcludeFakeIpRange() {
        val v4 = FhVpnService.LOCAL_BYPASS_CIDRS_V4
        assertTrue(v4.any { it.first == "192.168.0.0" && it.second == 16 })
        assertTrue(v4.any { it.first == "10.0.0.0" && it.second == 8 })
        assertFalse("Must never exclude mihomo fake-ip 198.18.0.0/15", v4.any { it.first.startsWith("198.18.") })
    }
}
