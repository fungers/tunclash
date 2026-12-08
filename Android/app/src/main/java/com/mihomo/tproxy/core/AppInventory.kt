package com.mihomo.tproxy.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Process
import android.os.UserHandle
import android.os.UserManager

/** Metadata for an Android user profile (owner 0, dual-app 999, work/multi-user 10/11/12...). */
data class AndroidUserProfile(
    val userId: Int,
    val rawName: String,
    val displayLabel: String
)

/** A concrete app instance in a specific Android user space (supports dual/triple/quad clones). */
data class AppInstance(
    val key: String,        // "pkg" for user 0 (legacy compat), "userId:pkg" for clones (e.g. "999:com.tencent.mm")
    val pkg: String,
    val userId: Int,
    val userLabel: String,  // "" for primary user 0, e.g. "分身 · 999", "工作空间 · 10", "多开 · 11"
    val label: String,
    val uid: Int,
    val system: Boolean
)

/**
 * Discovers installed apps across ALL Android users (owner + dual-app + work profiles + multi-users)
 * via Root `pm list users` / `pm list packages -U --user <id>`, and resolves exact Linux UIDs for
 * mihomo's `tun.include-uid` / `tun.exclude-uid`.
 */
object AppInventory {

    private const val PER_USER_RANGE = 100_000

    private val USER_LINE_RE = Regex("""UserInfo\{(\d+):([^:}]*):([^}]*)\}""")
    private val PKG_UID_RE = Regex("""^package:(\S+)\s+uid:(\d+)\s*$""")
    private val PKG_ONLY_RE = Regex("""^package:(\S+)\s*$""")

    /** Primary user 0 keeps bare package name for full backward compatibility with saved settings. */
    fun encodeKey(userId: Int, pkg: String): String {
        val clean = pkg.trim()
        return if (userId <= 0) clean else "$userId:$clean"
    }

    /** Parses "999:com.example.app" -> (999, "com.example.app"), and legacy "com.example.app" -> (0, "com.example.app"). */
    fun decodeKey(key: String): Pair<Int, String> {
        val trimmed = key.trim()
        val colon = trimmed.indexOf(':')
        if (colon > 0) {
            val uidPart = trimmed.substring(0, colon).toIntOrNull()
            val pkgPart = trimmed.substring(colon + 1).trim()
            if (uidPart != null && uidPart >= 0 && pkgPart.isNotEmpty()) {
                return uidPart to pkgPart
            }
        }
        return 0 to trimmed
    }

    internal fun formatUserLabel(userId: Int, rawName: String): String {
        if (userId <= 0) return ""
        val name = rawName.trim()
        val lower = name.lowercase()
        return when {
            userId == 999 || lower.contains("multiapp") || lower.contains("clone") ||
                lower.contains("dual") || lower.contains("xspace") || lower.contains("parallel") ||
                name.contains("分身") || name.contains("双开") -> "分身 · $userId"
            lower.contains("work") || lower.contains("island") || lower.contains("shelter") ||
                name.contains("工作") -> "工作空间 · $userId"
            name.isNotBlank() && !name.equals("user", ignoreCase = true) -> "$name · $userId"
            else -> "多开 · 用户$userId"
        }
    }

    internal fun parseUsers(output: String): List<AndroidUserProfile> {
        val result = LinkedHashMap<Int, AndroidUserProfile>()
        for (line in output.lineSequence()) {
            val m = USER_LINE_RE.find(line) ?: continue
            val id = m.groupValues[1].toIntOrNull() ?: continue
            val rawName = m.groupValues[2].trim()
            result[id] = AndroidUserProfile(
                userId = id,
                rawName = rawName,
                displayLabel = formatUserLabel(id, rawName)
            )
        }
        if (0 !in result) {
            result[0] = AndroidUserProfile(0, "Owner", "")
        }
        return result.values.sortedBy { it.userId }
    }

    /** Parses `pm list packages -U --user <id>` output -> map of packageName to exact Linux UID. */
    internal fun parsePackagesWithUids(output: String): Map<String, Int> {
        val map = LinkedHashMap<String, Int>()
        for (line in output.lineSequence()) {
            val m = PKG_UID_RE.matchEntire(line.trim()) ?: continue
            val uid = m.groupValues[2].toIntOrNull() ?: continue
            map[m.groupValues[1]] = uid
        }
        return map
    }

    /** Parses `pm list packages -3 --user <id>` output -> set of third-party package names. */
    internal fun parsePackageSet(output: String): Set<String> {
        val set = HashSet<String>()
        for (line in output.lineSequence()) {
            val m = PKG_ONLY_RE.matchEntire(line.trim()) ?: continue
            set += m.groupValues[1]
        }
        return set
    }

    /** Lists all Android user profiles on the device (falls back to user 0 when root is unavailable). */
    fun listUsers(): List<AndroidUserProfile> {
        if (!RootShell.hasRoot()) {
            return listOf(AndroidUserProfile(0, "Owner", ""))
        }
        val res = RootShell.exec("pm list users 2>/dev/null || dumpsys user 2>/dev/null | grep 'UserInfo{'", 8)
        return parseUsers(res.out)
    }

    /**
     * Loads all apps across primary user 0 and every secondary / dual / work / multi-user space.
     * Primary user labels & icons are loaded natively via PackageManager and reused for clones;
     * clone-only apps (e.g. inside Island / work profile) fall back to LauncherApps or package name.
     */
    fun loadAllApps(ctx: Context): List<AppInstance> {
        val pm = ctx.packageManager
        val selfPkg = ctx.packageName
        val primaryApps = runCatching {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
        }.getOrDefault(emptyList())

        val primaryMeta = HashMap<String, ApplicationInfo>(primaryApps.size)
        val primaryLabels = HashMap<String, String>(primaryApps.size)
        val instances = ArrayList<AppInstance>(primaryApps.size + 32)

        for (ai in primaryApps) {
            primaryMeta[ai.packageName] = ai
            val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName)
            primaryLabels[ai.packageName] = label
            if (ai.packageName == selfPkg) continue
            instances += AppInstance(
                key = encodeKey(0, ai.packageName),
                pkg = ai.packageName,
                userId = 0,
                userLabel = "",
                label = label,
                uid = ai.uid,
                system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            )
        }

        val users = listUsers().filter { it.userId != 0 }
        if (users.isNotEmpty() && RootShell.hasRoot()) {
            val launcherApps = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            val userManager = ctx.getSystemService(Context.USER_SERVICE) as? UserManager
            val handlesByUserId = runCatching {
                userManager?.userProfiles.orEmpty().associateBy { handle ->
                    handle.hashCode() // fallback key; overridden below if UserManager serial matches
                }
            }.getOrDefault(emptyMap())
            // Map visible UserHandle -> userId reliably via toString() ("UserHandle{10}")
            val handleMap = runCatching {
                val m = HashMap<Int, UserHandle>()
                userManager?.userProfiles.orEmpty().forEach { h ->
                    val id = Regex("""UserHandle\{(\d+)\}""").find(h.toString())?.groupValues?.get(1)?.toIntOrNull()
                    if (id != null) m[id] = h
                }
                m
            }.getOrDefault(emptyMap())
            @Suppress("UNUSED_VARIABLE")
            val unused = handlesByUserId

            for (u in users) {
                val allRes = RootShell.exec("pm list packages -U --user ${u.userId} 2>/dev/null", 10)
                val pkgUids = parsePackagesWithUids(allRes.out)
                if (pkgUids.isEmpty()) continue
                val thirdPartyRes = RootShell.exec("pm list packages -3 --user ${u.userId} 2>/dev/null", 8)
                val thirdParty = parsePackageSet(thirdPartyRes.out)
                val userHandle = handleMap[u.userId]

                for ((pkg, uid) in pkgUids) {
                    if (pkg == selfPkg) continue
                    val primaryInfo = primaryMeta[pkg]
                    val isSystem = if (thirdParty.isNotEmpty()) {
                        pkg !in thirdParty
                    } else if (primaryInfo != null) {
                        (primaryInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    } else {
                        false
                    }
                    val label = primaryLabels[pkg]
                        ?: resolveProfileLabel(pm, launcherApps, userHandle, pkg)
                        ?: pkg
                    instances += AppInstance(
                        key = encodeKey(u.userId, pkg),
                        pkg = pkg,
                        userId = u.userId,
                        userLabel = u.displayLabel,
                        label = label,
                        uid = uid,
                        system = isSystem
                    )
                }
            }
        }

        return instances
            .distinctBy { it.key }
            .sortedWith(compareBy<AppInstance>({ it.label.lowercase() }, { it.userId }))
    }

    private fun resolveProfileLabel(
        pm: PackageManager,
        launcherApps: LauncherApps?,
        handle: UserHandle?,
        pkg: String
    ): String? {
        if (launcherApps != null && handle != null) {
            val ai = runCatching { launcherApps.getApplicationInfo(pkg, 0, handle) }.getOrNull()
            if (ai != null) {
                val l = runCatching { ai.loadLabel(pm).toString() }.getOrNull()
                if (!l.isNullOrBlank()) return l
            }
        }
        return null
    }

    fun loadAppIconBitmap(ctx: Context, pkg: String, userId: Int = 0, sizePx: Int = 96): Bitmap? = runCatching {
        val pm = ctx.packageManager
        val drawable = runCatching { pm.getApplicationIcon(pkg) }.getOrNull() ?: run {
            if (userId > 0) {
                val um = ctx.getSystemService(Context.USER_SERVICE) as? UserManager
                val la = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
                val handle = um?.userProfiles.orEmpty().firstOrNull {
                    Regex("""UserHandle\{(\d+)\}""").find(it.toString())?.groupValues?.get(1)?.toIntOrNull() == userId
                }
                if (handle != null && la != null) {
                    la.getApplicationInfo(pkg, 0, handle)?.loadIcon(pm)
                } else null
            } else null
        } ?: return null
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        bmp
    }.getOrNull()

    /**
     * Resolves a set of saved per-app keys ("com.foo" or "999:com.foo") to exact Linux UIDs.
     * Supports owner user 0 as well as arbitrary dual/triple/quad user profiles.
     */
    fun resolveUids(ctx: Context, keys: Set<String>): Set<Int> {
        if (keys.isEmpty()) return emptySet()
        val pm = ctx.packageManager
        val decoded = keys.map(::decodeKey)
        val secondaryUsers = decoded.map { it.first }.filter { it > 0 }.toSet()

        // Query authoritative UIDs for any referenced secondary users in one batch per user
        val userPkgUidMaps = HashMap<Int, Map<String, Int>>()
        if (secondaryUsers.isNotEmpty() && RootShell.hasRoot()) {
            for (uId in secondaryUsers) {
                val res = RootShell.exec("pm list packages -U --user $uId 2>/dev/null", 8)
                val parsed = parsePackagesWithUids(res.out)
                if (parsed.isNotEmpty()) userPkgUidMaps[uId] = parsed
            }
        }

        val uids = HashSet<Int>(keys.size)
        for ((userId, pkg) in decoded) {
            if (pkg.isBlank()) continue
            if (userId == 0) {
                val uid = runCatching { pm.getApplicationInfo(pkg, 0).uid }.getOrNull()
                if (uid != null) uids += uid
            } else {
                val exact = userPkgUidMaps[userId]?.get(pkg)
                if (exact != null) {
                    uids += exact
                } else {
                    // Android deterministic cross-user UID formula: userId * 100000 + appId
                    val baseUid = runCatching { pm.getApplicationInfo(pkg, 0).uid }.getOrNull()
                    if (baseUid != null) {
                        val appId = baseUid % PER_USER_RANGE
                        uids += userId * PER_USER_RANGE + appId
                    }
                }
            }
        }
        // Never accidentally capture our own process UID in case something stale was stored
        uids.remove(Process.myUid())
        return uids
    }
}
