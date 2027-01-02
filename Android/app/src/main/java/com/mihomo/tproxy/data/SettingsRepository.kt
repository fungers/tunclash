package com.mihomo.tproxy.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mihomo.tproxy.model.CloudSyncAccount
import com.mihomo.tproxy.model.CloudSyncSnapshot
import com.mihomo.tproxy.model.GroupInfo
import com.mihomo.tproxy.model.Profile
import com.mihomo.tproxy.model.ProxySettings
import com.mihomo.tproxy.model.RuleSource
import com.mihomo.tproxy.model.SyncedProxySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val Context.tunClashDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "mihomo_prefs",
    produceMigrations = { ctx -> listOf(SharedPreferencesMigration(ctx, "mihomo_store")) }
)

/**
 * DataStore-backed persistence for settings, subscriptions, pause state, controller secret,
 * and cumulative traffic totals. Automatically migrates legacy `mihomo_store` SharedPreferences
 * on first launch so existing users keep every subscription and preference intact.
 */
class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    constructor(ctx: Context) : this(ctx.applicationContext.tunClashDataStore)

    private val writeLock = Any()

    private val _secret = MutableStateFlow("")
    val secret: String get() = _secret.value

    private val _settings = MutableStateFlow(ProxySettings())
    val settings: StateFlow<ProxySettings> = _settings.asStateFlow()

    private val _profiles = MutableStateFlow<List<Profile>>(emptyList())
    val profiles: StateFlow<List<Profile>> = _profiles.asStateFlow()

    @Volatile private var confirmedActiveId = ""
    @Volatile var profileRequest = 0L
        private set
    private val _activeId = MutableStateFlow("")
    val activeId: StateFlow<String> = _activeId.asStateFlow()

    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    private val _trafficTotals = MutableStateFlow(0L to 0L)
    val trafficTotals: StateFlow<Pair<Long, Long>> = _trafficTotals.asStateFlow()

    private val _selectedNodes = MutableStateFlow<Map<String, Map<String, String>>>(emptyMap())
    val selectedNodes: StateFlow<Map<String, Map<String, String>>> = _selectedNodes.asStateFlow()

    private val _cloudAccount = MutableStateFlow(CloudSyncAccount())
    val cloudAccount: StateFlow<CloudSyncAccount> = _cloudAccount.asStateFlow()

    /** Increments ONLY on local user edits to syncable fields (never on cloud pull or per-app edits). */
    private val _localChangeSignal = MutableStateFlow(0L)
    val localChangeSignal: StateFlow<Long> = _localChangeSignal.asStateFlow()

    @Volatile private var deletedProfiles: Map<String, Long> = emptyMap()
    @Volatile private var activeUpdatedAt: Long = 0L
    @Volatile private var selectionsUpdatedAt: Long = 0L
    @Volatile private var settingsUpdatedAt: Long = 0L

    init {
        val initial = runBlocking(Dispatchers.IO) { dataStore.data.first() }
        hydrate(initial)
    }

    private fun hydrate(prefs: Preferences) {
        var sec = prefs[KEY_SECRET].orEmpty()
        if (sec.isBlank()) {
            sec = UUID.randomUUID().toString().replace("-", "").substring(0, 16)
            scope.launch { dataStore.edit { it[KEY_SECRET] = sec } }
        }
        _secret.value = sec
        _settings.value = decodeSettings(prefs[KEY_SETTINGS].orEmpty(), sec)
        val loadedProfiles = decodeProfiles(prefs[KEY_PROFILES].orEmpty())
        _profiles.value = loadedProfiles
        val storedActive = prefs[KEY_ACTIVE].orEmpty()
        _activeId.value = if (loadedProfiles.any { it.id == storedActive }) storedActive else ""
        confirmedActiveId = _activeId.value
        _paused.value = prefs[KEY_PAUSED] ?: false
        _trafficTotals.value = (prefs[KEY_UP_TOTAL] ?: 0L).coerceAtLeast(0L) to
            (prefs[KEY_DOWN_TOTAL] ?: 0L).coerceAtLeast(0L)
        _selectedNodes.value = decodeSelections(prefs[KEY_SELECTIONS].orEmpty())
        deletedProfiles = decodeDeletedProfiles(prefs[KEY_DELETED_PROFILES].orEmpty())
        activeUpdatedAt = prefs[KEY_ACTIVE_UPDATED_AT] ?: 0L
        selectionsUpdatedAt = prefs[KEY_SELECTIONS_UPDATED_AT] ?: 0L
        settingsUpdatedAt = prefs[KEY_SETTINGS_UPDATED_AT] ?: 0L

        var acc = decodeCloudAccount(prefs[KEY_CLOUD_ACCOUNT].orEmpty())
        if (acc.deviceId.isBlank()) {
            acc = acc.copy(deviceId = "android-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
            scope.launch { dataStore.edit { it[KEY_CLOUD_ACCOUNT] = encodeCloudAccount(acc) } }
        }
        _cloudAccount.value = acc
    }

    fun updateSettings(next: ProxySettings) {
        val normalized = if (next.secret.isBlank()) next.copy(secret = secret) else next
        var syncableChanged = false
        synchronized(writeLock) {
            val prevSynced = SyncedProxySettings.from(_settings.value)
            val nextSynced = SyncedProxySettings.from(normalized)
            syncableChanged = prevSynced != nextSynced
            _settings.value = normalized
            if (syncableChanged) {
                settingsUpdatedAt = System.currentTimeMillis()
            }
        }
        val setAt = settingsUpdatedAt
        scope.launch {
            dataStore.edit {
                it[KEY_SETTINGS] = encodeSettings(_settings.value)
                if (syncableChanged) it[KEY_SETTINGS_UPDATED_AT] = setAt
            }
        }
        if (syncableChanged) notifyLocalSyncChange()
    }

    fun setSecret(newSecret: String) {
        val clean = newSecret.trim()
        if (clean.isBlank()) return
        synchronized(writeLock) {
            if (_secret.value == clean) return
            _secret.value = clean
            _settings.value = _settings.value.copy(secret = clean)
        }
        scope.launch {
            dataStore.edit {
                it[KEY_SECRET] = _secret.value
                it[KEY_SETTINGS] = encodeSettings(_settings.value)
            }
        }
    }

    fun setPaused(paused: Boolean) {
        synchronized(writeLock) {
            if (_paused.value == paused) return
            _paused.value = paused
        }
        scope.launch { dataStore.edit { it[KEY_PAUSED] = paused } }
    }

    // 列表可立即预览，只有确认生效的订阅才能成为下次启动和失败回退的目标。
    fun previewProfile(id: String): Long = synchronized(writeLock) {
        profileRequest++
        _activeId.value = id
        profileRequest
    }

    fun finishProfileSwitch(request: Long, success: Boolean): Boolean {
        var changed = false
        synchronized(writeLock) {
            if (request != profileRequest) return false
            if (success) {
                changed = confirmedActiveId != _activeId.value
                confirmedActiveId = _activeId.value
                if (changed) activeUpdatedAt = System.currentTimeMillis()
            } else {
                _activeId.value = confirmedActiveId
            }
        }
        if (success) {
            val activeAt = activeUpdatedAt
            scope.launch {
                dataStore.edit {
                    it[KEY_ACTIVE] = confirmedActiveId
                    if (changed) it[KEY_ACTIVE_UPDATED_AT] = activeAt
                }
            }
            if (changed) notifyLocalSyncChange()
        }
        return true
    }

    fun profile(id: String): Profile? = _profiles.value.firstOrNull { it.id == id }

    fun replaceProfiles(list: List<Profile>) {
        val copy = list.toList()
        synchronized(writeLock) {
            _profiles.value = copy
        }
        scope.launch {
            dataStore.edit { it[KEY_PROFILES] = encodeProfiles(_profiles.value) }
        }
    }

    fun upsertProfile(p: Profile) {
        var tombstoneRemoved = false
        synchronized(writeLock) {
            val list = _profiles.value.toMutableList()
            val idx = list.indexOfFirst { it.id == p.id }
            if (idx >= 0) list[idx] = p else list.add(p)
            _profiles.value = list.toList()
            if (deletedProfiles.containsKey(p.id)) {
                deletedProfiles = deletedProfiles - p.id
                tombstoneRemoved = true
            }
        }
        scope.launch {
            // A slow earlier write must not persist a stale concurrent snapshot.
            dataStore.edit {
                it[KEY_PROFILES] = encodeProfiles(_profiles.value)
                if (tombstoneRemoved) it[KEY_DELETED_PROFILES] = encodeDeletedProfiles(deletedProfiles)
            }
        }
        notifyLocalSyncChange()
    }

    fun removeProfile(id: String) {
        val now = System.currentTimeMillis()
        synchronized(writeLock) {
            _profiles.value = _profiles.value.filterNot { it.id == id }
            deletedProfiles = deletedProfiles + (id to now)
            if (confirmedActiveId == id) {
                confirmedActiveId = ""
                activeUpdatedAt = now
            }
            if (_activeId.value == id) {
                profileRequest++
                _activeId.value = confirmedActiveId
            }
            if (_selectedNodes.value.containsKey(id)) {
                _selectedNodes.value = _selectedNodes.value - id
                selectionsUpdatedAt = now
            }
        }
        scope.launch {
            dataStore.edit {
                it[KEY_PROFILES] = encodeProfiles(_profiles.value)
                it[KEY_DELETED_PROFILES] = encodeDeletedProfiles(deletedProfiles)
                it[KEY_ACTIVE] = confirmedActiveId
                it[KEY_ACTIVE_UPDATED_AT] = activeUpdatedAt
                it[KEY_SELECTIONS] = encodeSelections(_selectedNodes.value)
                it[KEY_SELECTIONS_UPDATED_AT] = selectionsUpdatedAt
            }
        }
        notifyLocalSyncChange()
    }

    fun savedSelections(profileId: String): Map<String, String> =
        if (profileId.isBlank()) emptyMap() else _selectedNodes.value[profileId].orEmpty()

    // 请求超时时内核仍可能已完成切换，只接受本轮控制器返回的有效成员。
    internal fun rememberControllerSelection(profileId: String, group: GroupInfo?) {
        if (group == null || group.type != "Selector" || group.now !in group.nodes) return
        saveSelection(profileId, group.name, group.now)
    }

    fun saveSelection(profileId: String, group: String, node: String) {
        if (profileId.isBlank() || group.isBlank() || node.isBlank()) return
        val now = System.currentTimeMillis()
        synchronized(writeLock) {
            val current = _selectedNodes.value[profileId].orEmpty()
            if (current[group] == node) return
            val nextForProfile = current + (group to node)
            _selectedNodes.value = _selectedNodes.value + (profileId to nextForProfile)
            selectionsUpdatedAt = now
        }
        scope.launch {
            dataStore.edit {
                it[KEY_SELECTIONS] = encodeSelections(_selectedNodes.value)
                it[KEY_SELECTIONS_UPDATED_AT] = selectionsUpdatedAt
            }
        }
        notifyLocalSyncChange()
    }

    fun updateCloudAccount(transform: (CloudSyncAccount) -> CloudSyncAccount) {
        val next = synchronized(writeLock) {
            transform(_cloudAccount.value).also { _cloudAccount.value = it }
        }
        scope.launch {
            dataStore.edit { it[KEY_CLOUD_ACCOUNT] = encodeCloudAccount(next) }
        }
    }

    fun buildLocalSyncSnapshot(): CloudSyncSnapshot = synchronized(writeLock) {
        CloudSyncSnapshot(
            revision = _cloudAccount.value.lastRevision,
            updatedAt = maxOf(
                activeUpdatedAt,
                selectionsUpdatedAt,
                settingsUpdatedAt,
                _profiles.value.maxOfOrNull { it.updatedAt } ?: 0L
            ),
            profiles = _profiles.value.toList(),
            deletedProfiles = deletedProfiles.toMap(),
            activeId = _activeId.value,
            activeUpdatedAt = activeUpdatedAt,
            selectedNodes = _selectedNodes.value.mapValues { it.value.toMap() },
            selectionsUpdatedAt = selectionsUpdatedAt,
            settings = SyncedProxySettings.from(_settings.value),
            settingsUpdatedAt = settingsUpdatedAt
        )
    }

    /**
     * Applies a merged cloud snapshot into local storage WITHOUT triggering localChangeSignal.
     * Strictly preserves device-local per-app proxy settings, proxyBackend, and controller secret.
     */
    fun applyCloudSnapshot(
        snapshot: CloudSyncSnapshot,
        preserveVpnLocalFields: Boolean = false
    ): Boolean {
        val changed = synchronized(writeLock) {
            val prevProfiles = _profiles.value
            val prevActive = _activeId.value
            val prevSelections = _selectedNodes.value
            val prevSettings = _settings.value

            val nextProfiles = snapshot.profiles.toList()
            val validIds = nextProfiles.map { it.id }.toSet()
            val nextActive = snapshot.activeId.takeIf { it in validIds }
                ?: nextProfiles.firstOrNull()?.id.orEmpty()
            val nextSelections = snapshot.selectedNodes.filterKeys { it in validIds }
            val nextSettings = snapshot.settings?.applyOnto(
                prevSettings,
                preserveVpnLocalFields = preserveVpnLocalFields
            ) ?: prevSettings

            _profiles.value = nextProfiles
            deletedProfiles = snapshot.deletedProfiles.toMap()
            profileRequest++
            _activeId.value = nextActive
            confirmedActiveId = nextActive
            activeUpdatedAt = snapshot.activeUpdatedAt
            _selectedNodes.value = nextSelections
            selectionsUpdatedAt = snapshot.selectionsUpdatedAt
            _settings.value = nextSettings
            settingsUpdatedAt = snapshot.settingsUpdatedAt

            prevProfiles != nextProfiles ||
                prevActive != nextActive ||
                prevSelections != nextSelections ||
                prevSettings != nextSettings
        }
        scope.launch {
            dataStore.edit {
                it[KEY_PROFILES] = encodeProfiles(_profiles.value)
                it[KEY_DELETED_PROFILES] = encodeDeletedProfiles(deletedProfiles)
                it[KEY_ACTIVE] = confirmedActiveId
                it[KEY_ACTIVE_UPDATED_AT] = activeUpdatedAt
                it[KEY_SELECTIONS] = encodeSelections(_selectedNodes.value)
                it[KEY_SELECTIONS_UPDATED_AT] = selectionsUpdatedAt
                it[KEY_SETTINGS] = encodeSettings(_settings.value)
                it[KEY_SETTINGS_UPDATED_AT] = settingsUpdatedAt
            }
        }
        return changed
    }

    private fun notifyLocalSyncChange() {
        _localChangeSignal.value = _localChangeSignal.value + 1L
    }

    fun saveTrafficTotals(up: Long, down: Long) {
        val safeUp = up.coerceAtLeast(0L)
        val safeDown = down.coerceAtLeast(0L)
        _trafficTotals.value = safeUp to safeDown
        scope.launch {
            dataStore.edit {
                it[KEY_UP_TOTAL] = safeUp
                it[KEY_DOWN_TOTAL] = safeDown
            }
        }
    }

    fun resetTrafficTotals() {
        saveTrafficTotals(0L, 0L)
    }

    fun newId(): String = UUID.randomUUID().toString().substring(0, 8)

    companion object {
        private val KEY_SETTINGS = stringPreferencesKey("settings")
        private val KEY_PROFILES = stringPreferencesKey("profiles")
        private val KEY_ACTIVE = stringPreferencesKey("active")
        private val KEY_SECRET = stringPreferencesKey("secret")
        private val KEY_PAUSED = booleanPreferencesKey("paused")
        private val KEY_UP_TOTAL = longPreferencesKey("traffic_up_total")
        private val KEY_DOWN_TOTAL = longPreferencesKey("traffic_down_total")
        private val KEY_SELECTIONS = stringPreferencesKey("selected_nodes")
        private val KEY_DELETED_PROFILES = stringPreferencesKey("deleted_profiles")
        private val KEY_ACTIVE_UPDATED_AT = longPreferencesKey("active_updated_at")
        private val KEY_SELECTIONS_UPDATED_AT = longPreferencesKey("selections_updated_at")
        private val KEY_SETTINGS_UPDATED_AT = longPreferencesKey("settings_updated_at")
        private val KEY_CLOUD_ACCOUNT = stringPreferencesKey("cloud_account")

        internal fun decodeSettings(raw: String, secret: String): ProxySettings {
            val j = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()
            return ProxySettings(
                themeMode = j.optString("themeMode", "system"),
                dynamicColor = j.optBoolean("dynamicColor", false),
                mode = j.optString("mode", "rule"),
                rulePreset = j.optString("rulePreset", "smart"),
                dnsPreset = j.optString("dnsPreset", "cn"),
                customDns = j.optString("customDns", ""),
                ipv6 = j.optBoolean("ipv6", false),
                tunStack = j.optString("tunStack", "mixed"),
                mtu = j.optInt("mtu", 9000),
                logLevel = j.optString("logLevel", "info"),
                perAppEnabled = j.optBoolean("perAppEnabled", false),
                perAppWhitelist = j.optBoolean("perAppWhitelist", false),
                perAppPackages = j.optJSONArray("perAppPackages")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }.toSet()
                } ?: emptySet(),
                adBlock = j.optBoolean("adBlock", false),
                adUpdateHours = j.optInt("adUpdateHours", 24),
                skipTlsVerify = j.optBoolean("skipTlsVerify", false),
                notifyNetworkSwitch = j.optBoolean("notifyNetworkSwitch", true),
                overlayNetworkSwitch = j.optBoolean("overlayNetworkSwitch", false),
                adSources = j.optJSONArray("adSources")?.let { a ->
                    (0 until a.length()).mapNotNull { i ->
                        val o = a.optJSONObject(i) ?: return@mapNotNull null
                        RuleSource(
                            o.optString("name"),
                            o.optString("url"),
                            o.optString("behavior", "domain"),
                            o.optString("format", "yaml"),
                            o.optInt("count", -1),
                            o.optLong("updatedAt", 0L)
                        )
                    }
                } ?: emptyList(),
                bootStart = j.optBoolean("bootStart", false),
                wifiPolicyEnabled = j.optBoolean("wifiPolicyEnabled", false),
                wifiPolicyMode = j.optString("wifiPolicyMode", "blacklist"),
                wifiBlacklist = j.optString("wifiBlacklist", ""),
                wifiWhitelist = j.optString("wifiWhitelist", ""),
                proxyOnNonWifi = j.optBoolean("proxyOnNonWifi", true),
                nonWifiMode = j.optString("nonWifiMode", ""),
                customRulesTop = j.optString("customRulesTop", ""),
                customRulesBottom = j.optString("customRulesBottom", ""),
                proxyBackend = j.optString("proxyBackend", "auto"),
                secret = secret
            )
        }

        internal fun encodeSettings(v: ProxySettings): String {
            val j = JSONObject()
            j.put("themeMode", v.themeMode)
            j.put("dynamicColor", v.dynamicColor)
            j.put("mode", v.mode)
            j.put("rulePreset", v.rulePreset)
            j.put("dnsPreset", v.dnsPreset)
            j.put("customDns", v.customDns)
            j.put("ipv6", v.ipv6)
            j.put("tunStack", v.tunStack)
            j.put("mtu", v.mtu)
            j.put("logLevel", v.logLevel)
            j.put("perAppEnabled", v.perAppEnabled)
            j.put("perAppWhitelist", v.perAppWhitelist)
            j.put("perAppPackages", JSONArray(v.perAppPackages.toList()))
            j.put("adBlock", v.adBlock)
            j.put("adUpdateHours", v.adUpdateHours)
            j.put("skipTlsVerify", v.skipTlsVerify)
            j.put("notifyNetworkSwitch", v.notifyNetworkSwitch)
            j.put("overlayNetworkSwitch", v.overlayNetworkSwitch)
            j.put("adSources", JSONArray().apply {
                v.adSources.forEach { s ->
                    put(JSONObject().apply {
                        put("name", s.name); put("url", s.url)
                        put("behavior", s.behavior); put("format", s.format)
                        put("count", s.count); put("updatedAt", s.updatedAt)
                    })
                }
            })
            j.put("bootStart", v.bootStart)
            j.put("wifiPolicyEnabled", v.wifiPolicyEnabled)
            j.put("wifiPolicyMode", v.wifiPolicyMode)
            j.put("wifiBlacklist", v.wifiBlacklist)
            j.put("wifiWhitelist", v.wifiWhitelist)
            j.put("proxyOnNonWifi", v.proxyOnNonWifi)
            j.put("nonWifiMode", v.nonWifiMode)
            j.put("customRulesTop", v.customRulesTop)
            j.put("customRulesBottom", v.customRulesBottom)
            j.put("proxyBackend", v.proxyBackend)
            return j.toString()
        }

        internal fun decodeProfiles(raw: String): List<Profile> {
            val arr = runCatching { JSONArray(raw.ifBlank { "[]" }) }.getOrNull() ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                runCatching {
                    val o = arr.getJSONObject(i)
                    val kind = o.optString("kind")
                    if (kind == "merge") return@mapNotNull null
                    Profile(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        kind = kind,
                        url = o.optString("url", ""),
                        content = o.optString("content", ""),
                        updatedAt = o.optLong("updatedAt", 0),
                        upload = o.optLong("upload", 0),
                        download = o.optLong("download", 0),
                        total = o.optLong("total", 0),
                        expire = o.optLong("expire", 0),
                        nodeCount = o.optInt("nodeCount", 0)
                    )
                }.getOrNull()
            }
        }

        internal fun encodeProfiles(list: List<Profile>): String {
            val arr = JSONArray()
            list.forEach { p ->
                val o = JSONObject()
                o.put("id", p.id); o.put("name", p.name); o.put("kind", p.kind)
                o.put("url", p.url); o.put("content", p.content)
                o.put("updatedAt", p.updatedAt); o.put("upload", p.upload)
                o.put("download", p.download); o.put("total", p.total)
                o.put("expire", p.expire); o.put("nodeCount", p.nodeCount)
                arr.put(o)
            }
            return arr.toString()
        }

        internal fun decodeSelections(raw: String): Map<String, Map<String, String>> {
            val root = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrNull() ?: return emptyMap()
            val out = LinkedHashMap<String, Map<String, String>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val pid = keys.next()
                val obj = root.optJSONObject(pid) ?: continue
                val map = LinkedHashMap<String, String>()
                val gKeys = obj.keys()
                while (gKeys.hasNext()) {
                    val g = gKeys.next()
                    val n = obj.optString(g)
                    if (g.isNotBlank() && n.isNotBlank()) map[g] = n
                }
                if (map.isNotEmpty()) out[pid] = map
            }
            return out
        }

        internal fun encodeSelections(map: Map<String, Map<String, String>>): String {
            val root = JSONObject()
            map.forEach { (pid, groups) ->
                if (pid.isBlank() || groups.isEmpty()) return@forEach
                val obj = JSONObject()
                groups.forEach { (g, n) ->
                    if (g.isNotBlank() && n.isNotBlank()) obj.put(g, n)
                }
                if (obj.length() > 0) root.put(pid, obj)
            }
            return root.toString()
        }

        internal fun decodeDeletedProfiles(raw: String): Map<String, Long> {
            val obj = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrNull() ?: return emptyMap()
            val out = LinkedHashMap<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optLong(k, 0L)
                if (k.isNotBlank() && v > 0L) out[k] = v
            }
            return out
        }

        internal fun encodeDeletedProfiles(map: Map<String, Long>): String {
            val obj = JSONObject()
            map.forEach { (k, v) ->
                if (k.isNotBlank() && v > 0L) obj.put(k, v)
            }
            return obj.toString()
        }

        internal fun decodeCloudAccount(raw: String): CloudSyncAccount {
            val j = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()
            return CloudSyncAccount(
                serverUrl = j.optString("serverUrl", CloudSyncAccount.DEFAULT_CLOUD_SERVER_URL)
                    .ifBlank { CloudSyncAccount.DEFAULT_CLOUD_SERVER_URL },
                token = j.optString("token", ""),
                username = j.optString("username", ""),
                role = j.optString("role", "user"),
                deviceId = j.optString("deviceId", ""),
                autoSync = j.optBoolean("autoSync", true),
                lastRevision = j.optLong("lastRevision", 0L),
                lastSyncAt = j.optLong("lastSyncAt", 0L),
                lastSyncDevice = j.optString("lastSyncDevice", "")
            )
        }

        internal fun encodeCloudAccount(acc: CloudSyncAccount): String = JSONObject().apply {
            put("serverUrl", acc.serverUrl)
            put("token", acc.token)
            put("username", acc.username)
            put("role", acc.role)
            put("deviceId", acc.deviceId)
            put("autoSync", acc.autoSync)
            put("lastRevision", acc.lastRevision)
            put("lastSyncAt", acc.lastSyncAt)
            put("lastSyncDevice", acc.lastSyncDevice)
        }.toString()
    }
}
