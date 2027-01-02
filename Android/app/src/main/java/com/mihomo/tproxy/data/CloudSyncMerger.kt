package com.mihomo.tproxy.data

import com.mihomo.tproxy.model.CloudSyncSnapshot
import com.mihomo.tproxy.model.Profile

/**
 * Result of a deterministic two-way merge between local state and remote cloud snapshot.
 */
data class CloudMergeResult(
    val merged: CloudSyncSnapshot,
    val localChanged: Boolean,
    val remoteNeedsPush: Boolean
)

/**
 * Pure, deterministic multi-device merge engine.
 *
 * Strategy:
 * - Profiles are merged by ID (with URL deduplication for same subscription URL added on two phones).
 * - Deletions propagate via tombstones (deletedAt >= profile.updatedAt removes the profile).
 * - Active profile, selected nodes, and synced settings pick the fresher side by timestamp,
 *   while a brand-new phone (empty local profiles & zero timestamps) adopts the cloud cleanly.
 */
object CloudSyncMerger {
    private const val TOMBSTONE_RETENTION_MS = 30L * 24L * 3600L * 1000L

    fun merge(
        local: CloudSyncSnapshot,
        remote: CloudSyncSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): CloudMergeResult {
        val cutoff = (nowMs - TOMBSTONE_RETENTION_MS).coerceAtLeast(0L)

        // 1. Merge deletion tombstones (keep latest deletion time per ID).
        val mergedDeleted = LinkedHashMap<String, Long>()
        (local.deletedProfiles.keys + remote.deletedProfiles.keys).forEach { id ->
            val ts = maxOf(local.deletedProfiles[id] ?: 0L, remote.deletedProfiles[id] ?: 0L)
            if (ts >= cutoff) mergedDeleted[id] = ts
        }

        // 2. Merge profiles by ID, preserving remote order first then local-only additions.
        val localById = local.profiles.associateBy { it.id }
        val remoteById = remote.profiles.associateBy { it.id }
        val orderedIds = LinkedHashSet<String>().apply {
            remote.profiles.forEach { add(it.id) }
            local.profiles.forEach { add(it.id) }
        }

        val byIdCandidates = ArrayList<Profile>()
        for (id in orderedIds) {
            val lp = localById[id]
            val rp = remoteById[id]
            val deletedAt = mergedDeleted[id] ?: 0L
            val winner = when {
                lp != null && rp != null -> if (lp.updatedAt > rp.updatedAt) lp else rp
                lp != null -> lp
                rp != null -> rp
                else -> null
            } ?: continue

            if (deletedAt > 0L && deletedAt >= winner.updatedAt) {
                continue
            }
            // If profile was recreated/edited after tombstone, clear stale tombstone.
            if (deletedAt > 0L && winner.updatedAt > deletedAt) {
                mergedDeleted.remove(id)
            }
            byIdCandidates.add(winner)
        }

        // 3. Deduplicate URL subscriptions with identical URLs created on different phones.
        val mergedProfiles = ArrayList<Profile>(byIdCandidates.size)
        val urlIndex = HashMap<String, Int>()
        val remappedIds = HashMap<String, String>()
        for (p in byIdCandidates) {
            val key = if (p.kind == "url" && p.url.isNotBlank()) p.url.trim() else ""
            if (key.isEmpty()) {
                mergedProfiles.add(p)
                continue
            }
            val existingIdx = urlIndex[key]
            if (existingIdx == null) {
                urlIndex[key] = mergedProfiles.size
                mergedProfiles.add(p)
            } else {
                val existing = mergedProfiles[existingIdx]
                if (p.updatedAt > existing.updatedAt) {
                    remappedIds[existing.id] = p.id
                    mergedProfiles[existingIdx] = p
                } else {
                    remappedIds[p.id] = existing.id
                }
            }
        }
        val validIds = mergedProfiles.map { it.id }.toSet()

        fun resolveId(raw: String): String {
            if (raw.isBlank()) return ""
            val mapped = remappedIds[raw] ?: raw
            return if (mapped in validIds) mapped else ""
        }

        // 4. Merge activeId.
        val localWasEmpty = local.profiles.isEmpty() && local.activeUpdatedAt == 0L
        val remoteWasEmpty = remote.revision == 0L && remote.profiles.isEmpty()
        val (rawActiveId, mergedActiveAt) = when {
            remoteWasEmpty -> local.activeId to local.activeUpdatedAt
            localWasEmpty -> remote.activeId to remote.activeUpdatedAt
            local.activeUpdatedAt > remote.activeUpdatedAt -> local.activeId to local.activeUpdatedAt
            else -> remote.activeId to remote.activeUpdatedAt
        }
        val mergedActiveId = resolveId(rawActiveId).ifBlank {
            resolveId(remote.activeId).ifBlank {
                resolveId(local.activeId).ifBlank { mergedProfiles.firstOrNull()?.id.orEmpty() }
            }
        }

        // 5. Merge selectedNodes per profile.
        val preferLocalSel = remoteWasEmpty || (!localWasEmpty && local.selectionsUpdatedAt > remote.selectionsUpdatedAt)
        val mergedSelections = LinkedHashMap<String, Map<String, String>>()
        val allSelPids = LinkedHashSet<String>().apply {
            remote.selectedNodes.keys.forEach { add(resolveId(it)) }
            local.selectedNodes.keys.forEach { add(resolveId(it)) }
        }.filter { it.isNotBlank() && it in validIds }

        for (pid in allSelPids) {
            val lMap = local.selectedNodes[pid].orEmpty()
            val rMap = remote.selectedNodes[pid].orEmpty()
            val combined = LinkedHashMap<String, String>()
            if (preferLocalSel) {
                combined.putAll(rMap)
                combined.putAll(lMap)
            } else {
                combined.putAll(lMap)
                combined.putAll(rMap)
            }
            if (combined.isNotEmpty()) mergedSelections[pid] = combined
        }
        val mergedSelAt = maxOf(local.selectionsUpdatedAt, remote.selectionsUpdatedAt)

        // 6. Merge synced settings (per-app settings are never inside SyncedProxySettings).
        val (mergedSettings, mergedSettingsAt) = when {
            remote.settings == null -> local.settings to local.settingsUpdatedAt
            local.settings == null -> remote.settings to remote.settingsUpdatedAt
            remoteWasEmpty -> local.settings to local.settingsUpdatedAt
            local.settingsUpdatedAt == 0L && remote.settingsUpdatedAt > 0L ->
                remote.settings to remote.settingsUpdatedAt
            local.settingsUpdatedAt > remote.settingsUpdatedAt ->
                local.settings to local.settingsUpdatedAt
            else -> remote.settings to remote.settingsUpdatedAt
        }

        val merged = CloudSyncSnapshot(
            revision = remote.revision,
            updatedAt = maxOf(local.updatedAt, remote.updatedAt),
            updatedByDevice = remote.updatedByDevice,
            profiles = mergedProfiles,
            deletedProfiles = mergedDeleted,
            activeId = mergedActiveId,
            activeUpdatedAt = mergedActiveAt,
            selectedNodes = mergedSelections,
            selectionsUpdatedAt = mergedSelAt,
            settings = mergedSettings,
            settingsUpdatedAt = mergedSettingsAt
        )

        val localChanged = !sameContent(local, merged)
        val remoteNeedsPush = remoteWasEmpty || !sameContent(remote, merged)

        return CloudMergeResult(
            merged = merged,
            localChanged = localChanged,
            remoteNeedsPush = remoteNeedsPush
        )
    }

    private fun sameContent(a: CloudSyncSnapshot, b: CloudSyncSnapshot): Boolean {
        if (a.activeId != b.activeId) return false
        if (a.selectedNodes != b.selectedNodes) return false
        if (a.settings != b.settings) return false
        if (a.deletedProfiles != b.deletedProfiles) return false
        if (a.profiles.size != b.profiles.size) return false
        val aMap = a.profiles.associateBy { it.id }
        val bMap = b.profiles.associateBy { it.id }
        return aMap == bMap
    }
}
