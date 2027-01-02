package com.mihomo.tproxy

import android.content.Context
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.mihomo.tproxy.data.ProfileRepository
import com.mihomo.tproxy.data.SettingsRepository
import com.mihomo.tproxy.data.Store
import com.mihomo.tproxy.model.GroupInfo
import com.mihomo.tproxy.model.Profile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun migratesLegacySharedPreferencesIntoDataStore() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val legacy = Store(ctx)
        legacy.secret = "legacy-secret-99"
        legacy.settings = legacy.settings.copy(mode = "global", ipv6 = true, themeMode = "dark")
        legacy.paused = true
        legacy.saveTrafficTotals(1024L, 2048L)
        legacy.upsert(Profile(id = "p1", name = "Airport A", kind = "url", url = "https://example.com/sub", nodeCount = 12))
        legacy.activeId = "p1"

        val dsFile = File(tmp.newFolder(), "migrated.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(
            migrations = listOf(SharedPreferencesMigration(ctx, "mihomo_store")),
            produceFile = { dsFile }
        )
        val repo = SettingsRepository(ds, CoroutineScope(SupervisorJob() + Dispatchers.IO))

        assertEquals("legacy-secret-99", repo.secret)
        assertEquals("global", repo.settings.value.mode)
        assertTrue(repo.settings.value.ipv6)
        assertEquals("dark", repo.settings.value.themeMode)
        assertFalse(repo.settings.value.dynamicColor)
        assertTrue(repo.paused.value)
        assertEquals(1024L to 2048L, repo.trafficTotals.value)
        assertEquals("p1", repo.activeId.value)
        assertEquals(1, repo.profiles.value.size)
        assertEquals("Airport A", repo.profiles.value.first().name)

        // Mutations persist through DataStore
        assertEquals(false, repo.settings.value.overlayNetworkSwitch)
        repo.updateSettings(
            repo.settings.value.copy(
                dynamicColor = false,
                mode = "rule",
                overlayNetworkSwitch = true
            )
        )
        delay(150)
        assertEquals(false, repo.settings.value.dynamicColor)
        assertEquals("rule", repo.settings.value.mode)
        assertEquals(true, repo.settings.value.overlayNetworkSwitch)
    }

    @Test
    fun profileRepositorySavesEditsAndManagesAdSources() {
        val dsFile = File(tmp.newFolder(), "profiles.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(produceFile = { dsFile })
        val settingsRepo = SettingsRepository(ds, CoroutineScope(SupervisorJob() + Dispatchers.IO))
        val profileRepo = ProfileRepository(settingsRepo)

        val linkA = "trojan://pass@hk1.example.com:443?sni=hk1.example.com#HK1"
        val linkB = "trojan://pass@jp1.example.com:443?sni=jp1.example.com#JP1"
        val added = profileRepo.addProfile(linkA)
        assertTrue(added.isSuccess)
        assertTrue(profileRepo.addProfile(linkB).isSuccess)
        assertEquals(2, settingsRepo.profiles.value.size)

        val edited = profileRepo.saveProfileConfig(
            id = added.getOrThrow().id,
            name = "自定义节点组",
            url = "",
            content = "$linkA\n$linkB"
        )
        assertTrue(edited.isSuccess)
        assertEquals("自定义节点组", edited.getOrThrow().name)
        assertEquals(2, edited.getOrThrow().nodeCount)
        assertTrue(profileRepo.composeProfilePreview(added.getOrThrow().id).orEmpty().contains("HK1"))

        val adRes = profileRepo.addAdSource("https://example.com/ad.list", "classical", "text")
        assertTrue(adRes.isSuccess)
        assertEquals(1, settingsRepo.settings.value.adSources.size)
        profileRepo.removeAdSource(0)
        assertEquals(0, settingsRepo.settings.value.adSources.size)
    }

    @Test
    fun savesAndRemovesPerProfileNodeSelections() = runBlocking {
        val dsFile = File(tmp.newFolder(), "selections.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(produceFile = { dsFile })
        val repo = SettingsRepository(ds, CoroutineScope(SupervisorJob() + Dispatchers.IO))
        repo.upsertProfile(Profile(id = "sub1", name = "Sub 1", kind = "links"))
        repo.saveSelection("sub1", "🚀 节点选择", "🇯🇵 日本 01")
        repo.saveSelection("sub1", "GLOBAL", "🇯🇵 日本 01")
        delay(120)
        assertEquals(mapOf("🚀 节点选择" to "🇯🇵 日本 01", "GLOBAL" to "🇯🇵 日本 01"), repo.savedSelections("sub1"))

        val reloaded = SettingsRepository(ds, CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertEquals("🇯🇵 日本 01", reloaded.savedSelections("sub1")["🚀 节点选择"])

        reloaded.removeProfile("sub1")
        delay(120)
        assertTrue(reloaded.savedSelections("sub1").isEmpty())
    }

    @Test
    fun onlyConfirmedProfileSurvivesRapidSwitchAndRestart() = runBlocking {
        val file = File(tmp.newFolder(), "switch.preferences_pb")
        val store = PreferenceDataStoreFactory.create(produceFile = { file })
        val repo = SettingsRepository(store, this)
        repo.replaceProfiles(listOf("A", "B", "C").map { Profile(it, it, "links") })
        assertTrue(repo.finishProfileSwitch(repo.previewProfile("A"), success = true))
        val first = repo.previewProfile("B")
        val last = repo.previewProfile("C")
        assertFalse(repo.finishProfileSwitch(first, success = true))
        assertFalse(repo.finishProfileSwitch(first, success = false))
        assertEquals("C", repo.activeId.value)
        coroutineContext.job.children.toList().forEach { it.join() }
        assertEquals("A", SettingsRepository(store, this).activeId.value)
        assertTrue(repo.finishProfileSwitch(last, success = false))
        assertEquals("A", repo.activeId.value)
    }

    @Test
    fun deletedProfileCannotBeRestoredByLateSwitch() = runBlocking {
        val file = File(tmp.newFolder(), "delete.preferences_pb")
        val store = PreferenceDataStoreFactory.create(produceFile = { file })
        val repo = SettingsRepository(store, this)
        repo.replaceProfiles(listOf("A", "B").map { Profile(it, it, "links") })
        repo.finishProfileSwitch(repo.previewProfile("A"), success = true)
        val request = repo.previewProfile("B")
        repo.removeProfile("B")
        assertFalse(repo.finishProfileSwitch(request, success = true))
        assertEquals("A", repo.activeId.value)
        repo.removeProfile("A")
        coroutineContext.job.children.toList().forEach { it.join() }
        assertEquals("", SettingsRepository(store, this).activeId.value)
    }

    @Test
    fun missingOrInvalidControllerReplyKeepsLastConfirmedNode() = runBlocking {
        val file = File(tmp.newFolder(), "node.preferences_pb")
        val store = PreferenceDataStoreFactory.create(produceFile = { file })
        val repo = SettingsRepository(store, this)
        val group = GroupInfo("main", "Selector", "unknown", listOf("A", "B"))
        repo.saveSelection("sub", "main", "A")
        repo.rememberControllerSelection("sub", null)
        repo.rememberControllerSelection("sub", group)
        assertEquals("A", repo.savedSelections("sub")["main"])
        repo.rememberControllerSelection("sub", group.copy(now = "B"))
        assertEquals("B", repo.savedSelections("sub")["main"])
    }
}
