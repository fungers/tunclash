package com.mihomo.tproxy.core

import com.mihomo.tproxy.model.ProxySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppInventoryTest {

    @Test
    fun encodeAndDecodeKeysKeepPrimaryUserBackwardCompatible() {
        assertEquals("com.tencent.mm", AppInventory.encodeKey(0, "com.tencent.mm"))
        assertEquals("999:com.tencent.mm", AppInventory.encodeKey(999, "com.tencent.mm"))
        assertEquals("10:com.tencent.mm", AppInventory.encodeKey(10, "com.tencent.mm"))

        assertEquals(0 to "com.tencent.mm", AppInventory.decodeKey("com.tencent.mm"))
        assertEquals(999 to "com.tencent.mm", AppInventory.decodeKey("999:com.tencent.mm"))
        assertEquals(11 to "org.telegram.messenger", AppInventory.decodeKey("11:org.telegram.messenger"))
    }

    @Test
    fun parsesMultiUserProfilesAndPackageUidsForDualTripleQuadClones() {
        val usersOut = """
            Users:
            	UserInfo{0:机主:4c13} running
            	UserInfo{10:工作资料:1030} running
            	UserInfo{11:多开三号:10} running
            	UserInfo{999:MultiApp:4000010} running
        """.trimIndent()
        val users = AppInventory.parseUsers(usersOut)
        assertEquals(listOf(0, 10, 11, 999), users.map { it.userId })
        assertEquals("", users[0].displayLabel)
        assertTrue(users[1].displayLabel.contains("10"))
        assertTrue(users[2].displayLabel.contains("11"))
        assertTrue(users[3].displayLabel.contains("分身"))

        val pkgsOut = """
            package:com.tencent.mm uid:99910234
            package:org.telegram.messenger uid:99910305
        """.trimIndent()
        val map = AppInventory.parsePackagesWithUids(pkgsOut)
        assertEquals(99910234, map["com.tencent.mm"])
        assertEquals(99910305, map["org.telegram.messenger"])
    }

    @Test
    fun emptyWhitelistNeverFallsBackToGlobalCapture() {
        val s = ProxySettings(
            perAppEnabled = true,
            perAppWhitelist = true,
            perAppUids = emptySet()
        )
        val yaml = ConfigComposer.defaultConfig(s)
        assertTrue(yaml.contains("include-uid:"))
        assertTrue(yaml.contains("- 999999"))
        assertFalse(yaml.contains("exclude-uid:"))
    }

    @Test
    fun whitelistWritesPrimaryAndMultiUserCloneUids() {
        val s = ProxySettings(
            perAppEnabled = true,
            perAppWhitelist = true,
            tunStack = "mixed",
            perAppUids = setOf(10234, 99910234, 1010234, 1110234)
        )
        val yaml = ConfigComposer.defaultConfig(s)
        assertTrue(yaml.contains("stack: gvisor"))
        assertTrue(yaml.contains("include-uid:"))
        assertTrue(yaml.contains("- 10234"))
        assertTrue(yaml.contains("- 1010234"))
        assertTrue(yaml.contains("- 1110234"))
        assertTrue(yaml.contains("- 99910234"))
        assertFalse(yaml.contains("exclude-uid:"))

        val blacklistYaml = ConfigComposer.defaultConfig(s.copy(perAppWhitelist = false))
        assertTrue(blacklistYaml.contains("stack: mixed"))
    }

    @Test
    fun proxyPrioritySortsProxyLikelyAppsBeforeDomesticApps() {
        val wechat = AppInstance("com.tencent.mm", "com.tencent.mm", 0, "", "微信", 10100, false)
        val taobao = AppInstance("com.taobao.taobao", "com.taobao.taobao", 0, "", "淘宝", 10101, false)
        val unknown = AppInstance("com.example.notes", "com.example.notes", 0, "", "Notes", 10102, false)
        val telegram = AppInstance("org.telegram.messenger", "org.telegram.messenger", 0, "", "Telegram", 10103, false)
        val telegramClone = AppInstance("999:org.telegram.messenger", "org.telegram.messenger", 999, "分身 · 999", "Telegram", 99910103, false)
        val via = AppInstance("mark.via", "mark.via", 0, "", "Via", 10440, false)
        val chatgpt = AppInstance("com.openai.chatgpt", "com.openai.chatgpt", 0, "", "ChatGPT", 10104, false)
        val sysApp = AppInstance("com.android.settings", "com.android.settings", 0, "", "设置", 1000, true)

        val sorted = listOf(wechat, sysApp, taobao, unknown, telegramClone, via, telegram, chatgpt)
            .sortedWith(AppInventory.appPickerComparator(selected = setOf("mark.via")))

        assertEquals("mark.via", sorted[0].key) // selected always first
        assertEquals("com.openai.chatgpt", sorted[1].key)
        assertEquals("org.telegram.messenger", sorted[2].key)
        assertEquals("999:org.telegram.messenger", sorted[3].key)
        assertEquals("com.example.notes", sorted[4].key)
        assertTrue(sorted.indexOf(wechat) > sorted.indexOf(unknown))
        assertTrue(sorted.indexOf(taobao) > sorted.indexOf(unknown))
        assertEquals("com.android.settings", sorted.last().key)
    }
}
