package com.mihomo.tproxy.data

import com.mihomo.tproxy.model.CloudLoginResult
import com.mihomo.tproxy.model.CloudSyncMeta
import com.mihomo.tproxy.model.CloudSyncSnapshot
import com.mihomo.tproxy.model.Profile
import com.mihomo.tproxy.model.RuleSource
import com.mihomo.tproxy.model.SyncedProxySettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

sealed class CloudPushOutcome {
    data class Success(
        val revision: Long,
        val updatedAt: Long,
        val updatedByDevice: String,
        val profileCount: Int
    ) : CloudPushOutcome()

    data class Conflict(val serverSnapshot: CloudSyncSnapshot) : CloudPushOutcome()
}

class CloudApiException(
    val statusCode: Int,
    override val message: String,
    val unauthorized: Boolean = statusCode == 401 || statusCode == 403
) : Exception(message)

/**
 * HTTP JSON client for FhClash Cloud Sync backend (https://diwx.cn/clash/api/...).
 */
class CloudSyncApi(
    private val connectTimeoutMs: Int = 12_000,
    private val readTimeoutMs: Int = 20_000,
    private val connectionOpener: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) {
    fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        require(trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            "服务器地址必须以 http:// 或 https:// 开头"
        }
        return trimmed
    }

    private fun apiUrl(serverUrl: String, route: String): URL {
        val base = normalizeBaseUrl(serverUrl)
        val cleanRoute = if (route.startsWith("/")) route else "/$route"
        return URL("$base/api$cleanRoute")
    }

    fun pingServer(serverUrl: String): Long {
        val startNs = System.nanoTime()
        request(serverUrl, "/health", "GET", token = "")
        return ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
    }

    fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceId: String,
        deviceName: String
    ): CloudLoginResult {
        val payload = JSONObject().apply {
            put("username", username.trim())
            put("password", password)
            put("deviceId", deviceId)
            put("deviceName", deviceName)
            put("platform", "android")
        }
        val (_, json) = request(serverUrl, "/auth/login", "POST", token = "", body = payload)
        val data = json.getJSONObject("data")
        val user = data.getJSONObject("user")
        return CloudLoginResult(
            token = data.getString("token"),
            expiresAt = data.optLong("expiresAt", 0L),
            deviceId = data.optString("deviceId", deviceId),
            username = user.getString("username"),
            role = user.optString("role", "user")
        )
    }

    fun logout(serverUrl: String, token: String) {
        if (token.isBlank()) return
        runCatching {
            request(serverUrl, "/auth/logout", "POST", token = token, body = JSONObject())
        }
    }

    fun fetchMeta(serverUrl: String, token: String): CloudSyncMeta {
        val (_, json) = request(serverUrl, "/sync/meta", "GET", token = token)
        val data = json.getJSONObject("data")
        return CloudSyncMeta(
            revision = data.optLong("revision", 0L),
            updatedAt = data.optLong("updatedAt", 0L),
            updatedByDevice = data.optString("updatedByDevice", ""),
            profileCount = data.optInt("profileCount", 0)
        )
    }

    fun pullSnapshot(serverUrl: String, token: String): CloudSyncSnapshot {
        val (_, json) = request(serverUrl, "/sync/pull", "GET", token = token)
        return decodeSnapshot(json.getJSONObject("data"))
    }

    fun pushSnapshot(
        serverUrl: String,
        token: String,
        snapshot: CloudSyncSnapshot,
        baseRevision: Long,
        force: Boolean = false
    ): CloudPushOutcome {
        val payload = encodeSnapshot(snapshot).apply {
            put("baseRevision", baseRevision)
            put("force", force)
        }
        val (code, json) = requestRaw(serverUrl, "/sync/push", "POST", token = token, body = payload)
        if (code == 409) {
            val serverObj = json.optJSONObject("serverSnapshot")
            if (serverObj != null) {
                return CloudPushOutcome.Conflict(decodeSnapshot(serverObj))
            }
        }
        if (code !in 200..299 || !json.optBoolean("ok", false)) {
            val err = json.optString("error").ifBlank { "上传失败 (HTTP $code)" }
            throw CloudApiException(code, err)
        }
        val data = json.getJSONObject("data")
        return CloudPushOutcome.Success(
            revision = data.optLong("revision", baseRevision + 1),
            updatedAt = data.optLong("updatedAt", System.currentTimeMillis()),
            updatedByDevice = data.optString("updatedByDevice", ""),
            profileCount = data.optInt("profileCount", snapshot.profiles.size)
        )
    }

    private fun request(
        serverUrl: String,
        route: String,
        method: String,
        token: String,
        body: JSONObject? = null
    ): Pair<Int, JSONObject> {
        val (code, json) = requestRaw(serverUrl, route, method, token, body)
        if (code !in 200..299 || !json.optBoolean("ok", false)) {
            val err = json.optString("error").ifBlank { "请求失败 (HTTP $code)" }
            throw CloudApiException(code, err)
        }
        return code to json
    }

    private fun requestRaw(
        serverUrl: String,
        route: String,
        method: String,
        token: String,
        body: JSONObject?
    ): Pair<Int, JSONObject> {
        val maxAttempts = if (method.equals("GET", ignoreCase = true)) 2 else 1
        var lastError: CloudApiException? = null
        for (attempt in 1..maxAttempts) {
            try {
                return requestRawOnce(serverUrl, route, method, token, body)
            } catch (e: CloudApiException) {
                lastError = e
                if (e.statusCode != 0 || attempt >= maxAttempts) throw e
                runCatching { Thread.sleep(350L) }
            }
        }
        throw lastError ?: CloudApiException(0, "连接同步服务器失败", unauthorized = false)
    }

    private fun requestRawOnce(
        serverUrl: String,
        route: String,
        method: String,
        token: String,
        body: JSONObject?
    ): Pair<Int, JSONObject> {
        val url = apiUrl(serverUrl, route)
        val conn = connectionOpener(url).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "FhClash-Android/CloudSync")
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("X-Auth-Token", token)
            }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.toString("UTF-8")
            }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
                ?: JSONObject().put("ok", false).put("error", "服务器响应异常 (HTTP $code)")
            return code to json
        } catch (e: CloudApiException) {
            throw e
        } catch (e: Throwable) {
            throw CloudApiException(0, "连接同步服务器失败：${e.message ?: e.javaClass.simpleName}", unauthorized = false)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    companion object {
        fun encodeSnapshot(s: CloudSyncSnapshot): JSONObject = JSONObject().apply {
            put("profiles", JSONArray().apply {
                s.profiles.forEach { p ->
                    put(JSONObject().apply {
                        put("id", p.id)
                        put("name", p.name)
                        put("kind", p.kind)
                        put("url", p.url)
                        put("content", p.content)
                        put("updatedAt", p.updatedAt)
                        put("upload", p.upload)
                        put("download", p.download)
                        put("total", p.total)
                        put("expire", p.expire)
                        put("nodeCount", p.nodeCount)
                    })
                }
            })
            put("deletedProfiles", JSONObject().apply {
                s.deletedProfiles.forEach { (id, ts) -> put(id, ts) }
            })
            put("activeId", s.activeId)
            put("activeUpdatedAt", s.activeUpdatedAt)
            put("selectedNodes", JSONObject().apply {
                s.selectedNodes.forEach { (pid, groups) ->
                    val gObj = JSONObject()
                    groups.forEach { (g, n) -> gObj.put(g, n) }
                    put(pid, gObj)
                }
            })
            put("selectionsUpdatedAt", s.selectionsUpdatedAt)
            put("settings", s.settings?.let { encodeSyncedSettings(it) } ?: JSONObject())
            put("settingsUpdatedAt", s.settingsUpdatedAt)
        }

        fun decodeSnapshot(o: JSONObject): CloudSyncSnapshot {
            val profilesArr = o.optJSONArray("profiles")
            val profiles = if (profilesArr != null) {
                (0 until profilesArr.length()).mapNotNull { i ->
                    val item = profilesArr.optJSONObject(i) ?: return@mapNotNull null
                    val id = item.optString("id")
                    if (id.isBlank()) return@mapNotNull null
                    Profile(
                        id = id,
                        name = item.optString("name", "未命名配置"),
                        kind = item.optString("kind", "yaml"),
                        url = item.optString("url", ""),
                        content = item.optString("content", ""),
                        updatedAt = item.optLong("updatedAt", 0L),
                        upload = item.optLong("upload", 0L),
                        download = item.optLong("download", 0L),
                        total = item.optLong("total", 0L),
                        expire = item.optLong("expire", 0L),
                        nodeCount = item.optInt("nodeCount", 0)
                    )
                }
            } else emptyList()

            val deleted = LinkedHashMap<String, Long>()
            o.optJSONObject("deletedProfiles")?.let { dObj ->
                val keys = dObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = dObj.optLong(k, 0L)
                    if (k.isNotBlank() && v > 0L) deleted[k] = v
                }
            }

            val selections = LinkedHashMap<String, Map<String, String>>()
            o.optJSONObject("selectedNodes")?.let { sObj ->
                val pKeys = sObj.keys()
                while (pKeys.hasNext()) {
                    val pid = pKeys.next()
                    val gObj = sObj.optJSONObject(pid) ?: continue
                    val map = LinkedHashMap<String, String>()
                    val gKeys = gObj.keys()
                    while (gKeys.hasNext()) {
                        val g = gKeys.next()
                        val n = gObj.optString(g)
                        if (g.isNotBlank() && n.isNotBlank()) map[g] = n
                    }
                    if (map.isNotEmpty()) selections[pid] = map
                }
            }

            val settingsObj = o.optJSONObject("settings")
            val settings = if (settingsObj != null && settingsObj.length() > 0) {
                decodeSyncedSettings(settingsObj)
            } else null

            return CloudSyncSnapshot(
                revision = o.optLong("revision", 0L),
                updatedAt = o.optLong("updatedAt", 0L),
                updatedByDevice = o.optString("updatedByDevice", ""),
                profiles = profiles,
                deletedProfiles = deleted,
                activeId = o.optString("activeId", ""),
                activeUpdatedAt = o.optLong("activeUpdatedAt", 0L),
                selectedNodes = selections,
                selectionsUpdatedAt = o.optLong("selectionsUpdatedAt", 0L),
                settings = settings,
                settingsUpdatedAt = o.optLong("settingsUpdatedAt", 0L)
            )
        }

        fun encodeSyncedSettings(v: SyncedProxySettings): JSONObject = JSONObject().apply {
            put("themeMode", v.themeMode)
            put("mode", v.mode)
            put("rulePreset", v.rulePreset)
            put("dnsPreset", v.dnsPreset)
            put("customDns", v.customDns)
            put("ipv6", v.ipv6)
            put("tunStack", v.tunStack)
            put("mtu", v.mtu)
            put("logLevel", v.logLevel)
            put("adBlock", v.adBlock)
            put("adUpdateHours", v.adUpdateHours)
            put("skipTlsVerify", v.skipTlsVerify)
            put("notifyNetworkSwitch", v.notifyNetworkSwitch)
            put("overlayNetworkSwitch", v.overlayNetworkSwitch)
            put("adSources", JSONArray().apply {
                v.adSources.forEach { s ->
                    put(JSONObject().apply {
                        put("name", s.name)
                        put("url", s.url)
                        put("behavior", s.behavior)
                        put("format", s.format)
                        put("count", s.count)
                        put("updatedAt", s.updatedAt)
                    })
                }
            })
            put("bootStart", v.bootStart)
            put("wifiPolicyEnabled", v.wifiPolicyEnabled)
            put("wifiPolicyMode", v.wifiPolicyMode)
            put("wifiBlacklist", v.wifiBlacklist)
            put("wifiWhitelist", v.wifiWhitelist)
            put("proxyOnNonWifi", v.proxyOnNonWifi)
            put("nonWifiMode", v.nonWifiMode)
            put("customRulesTop", v.customRulesTop)
            put("customRulesBottom", v.customRulesBottom)
        }

        fun decodeSyncedSettings(j: JSONObject): SyncedProxySettings = SyncedProxySettings(
            themeMode = j.optString("themeMode", "system"),
            mode = j.optString("mode", "rule"),
            rulePreset = j.optString("rulePreset", "smart"),
            dnsPreset = j.optString("dnsPreset", "cn"),
            customDns = j.optString("customDns", ""),
            ipv6 = j.optBoolean("ipv6", false),
            tunStack = j.optString("tunStack", "mixed"),
            mtu = j.optInt("mtu", 9000),
            logLevel = j.optString("logLevel", "info"),
            adBlock = j.optBoolean("adBlock", false),
            adUpdateHours = j.optInt("adUpdateHours", 24),
            skipTlsVerify = j.optBoolean("skipTlsVerify", false),
            notifyNetworkSwitch = j.optBoolean("notifyNetworkSwitch", true),
            overlayNetworkSwitch = j.optBoolean("overlayNetworkSwitch", false),
            adSources = j.optJSONArray("adSources")?.let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val o = a.optJSONObject(i) ?: return@mapNotNull null
                    RuleSource(
                        name = o.optString("name"),
                        url = o.optString("url"),
                        behavior = o.optString("behavior", "domain"),
                        format = o.optString("format", "yaml"),
                        count = o.optInt("count", -1),
                        updatedAt = o.optLong("updatedAt", 0L)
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
            customRulesBottom = j.optString("customRulesBottom", "")
        )
    }
}
