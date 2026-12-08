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
}
