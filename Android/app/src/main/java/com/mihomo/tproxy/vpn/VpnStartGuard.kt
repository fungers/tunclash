package com.mihomo.tproxy.vpn

import com.mihomo.tproxy.core.ConfigComposer
import com.mihomo.tproxy.model.Profile

/**
 * Pure validation utilities exclusively for non-root VpnService UX.
 */
object VpnStartGuard {

    sealed interface CheckResult {
        data object Ready : CheckResult
        data class AutoSelectProfile(val profileId: String) : CheckResult
        data class Blocked(val reason: String) : CheckResult
    }

    /** Returns true when a profile actually contains runnable proxy nodes or proxy-providers. */
    fun hasUsableNodes(profile: Profile?): Boolean {
        if (profile == null) return false
        val content = profile.content.trim()
        if (content.isBlank()) return false
        if (profile.nodeCount > 0) return true
        if (content.contains("proxy-providers:")) return true
        return ConfigComposer.nodeCount(content) > 0
    }

    /**
     * Prevents non-root users from spinning up an empty VpnService tunnel when no usable
     * subscription/nodes exist. If the active ID is blank but a valid profile is already
     * imported, suggests auto-selecting the first usable profile.
     */
    fun checkProfiles(profiles: List<Profile>, activeId: String): CheckResult {
        if (profiles.isEmpty()) {
            return CheckResult.Blocked("请先导入订阅或节点后再开启系统 VPN")
        }
        val active = profiles.firstOrNull { it.id == activeId }
        if (hasUsableNodes(active)) {
            return CheckResult.Ready
        }
        val fallback = profiles.firstOrNull { hasUsableNodes(it) }
        if (fallback != null && active == null) {
            return CheckResult.AutoSelectProfile(fallback.id)
        }
        return if (active != null) {
            CheckResult.Blocked("当前订阅「${active.name}」没有可用节点，请更新订阅或切换配置")
        } else {
            CheckResult.Blocked("当前没有包含可用节点的订阅，请先导入或更新订阅")
        }
    }
}
