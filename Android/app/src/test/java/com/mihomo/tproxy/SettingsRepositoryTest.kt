package com.mihomo.tproxy

import android.content.Context
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.mihomo.tproxy.data.ProfileRepository
import com.mihomo.tproxy.data.SettingsRepository
import com.mihomo.tproxy.data.Store
import com.mihomo.tproxy.model.Profile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
        repo.updateSettings(repo.settings.value.copy(dynamicColor = false, mode = "rule"))
        delay(150)
        assertEquals(false, repo.settings.value.dynamicColor)
        assertEquals("rule", repo.settings.value.mode)
    }

    @Test
    fun profileRepositoryMergesDeduplicatesAndManagesAdSources() {
        val dsFile = File(tmp.newFolder(), "profiles.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(produceFile = { dsFile })
        val settingsRepo = SettingsRepository(ds, CoroutineScope(SupervisorJob() + Dispatchers.IO))
        val profileRepo = ProfileRepository(settingsRepo)

        val linkA = "trojan://pass@hk1.example.com:443?sni=hk1.example.com#HK1"
        val linkB = "trojan://pass@jp1.example.com:443?sni=jp1.example.com#JP1"
        assertTrue(profileRepo.addProfile(linkA).isSuccess)
        assertTrue(profileRepo.addProfile(linkB).isSuccess)
        assertEquals(2, settingsRepo.profiles.value.size)

        val merged = profileRepo.mergeAll()
        assertTrue(merged.isSuccess)
        assertEquals(2, merged.getOrThrow().first.nodeCount)
        assertEquals(2, merged.getOrThrow().second)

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
        repo.flushWrites()
        assertEquals(mapOf("🚀 节点选择" to "🇯🇵 日本 01", "GLOBAL" to "🇯🇵 日本 01"), repo.savedSelections("sub1"))

        val reloaded = SettingsRepository(ds, CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertEquals("🇯🇵 日本 01", reloaded.savedSelections("sub1")["🚀 节点选择"])

        reloaded.removeProfile("sub1")
        reloaded.flushWrites()
        assertTrue(reloaded.savedSelections("sub1").isEmpty())
    }

    @Test
    fun migratesLegacyMixedStackOnceToGvisorThenRespectsManualChoice() = runBlocking {
        val dsFile = File(tmp.newFolder(), "migrate_stack.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(produceFile = { dsFile })
        val keySettings = androidx.datastore.preferences.core.stringPreferencesKey("settings")
        ds.updateData { prefs ->
            prefs.toMutablePreferences().apply {
                this[keySettings] = """{"tunStack":"mixed","mode":"rule"}"""
            }
        }

        val migratedRepo = SettingsRepository(ds, CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertEquals("gvisor", migratedRepo.settings.value.tunStack)
        migratedRepo.flushWrites()

        // After one-time migration, manually choosing mixed must persist across reloads.
        migratedRepo.updateSettings(migratedRepo.settings.value.copy(tunStack = "mixed"))
        migratedRepo.flushWrites()

        val reloadedRepo = SettingsRepository(ds, CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertEquals("mixed", reloadedRepo.settings.value.tunStack)
    }
}
