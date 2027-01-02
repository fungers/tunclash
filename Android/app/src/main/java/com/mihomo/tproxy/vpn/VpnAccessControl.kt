package com.mihomo.tproxy.vpn

import com.mihomo.tproxy.core.AppInventory
import com.mihomo.tproxy.model.ProxySettings

/**
 * Resolves Android VpnService package access-control lists from [ProxySettings].
 *
 * Android VpnService only filters packages in the current user space (userId == 0) and
 * forbids mixing allowed and disallowed lists on the same Builder.
 */
data class VpnAccessPlan(
    val allowedPackages: Set<String> = emptySet(),
    val disallowedPackages: Set<String> = emptySet()
)

object VpnAccessControl {

    fun buildPlan(settings: ProxySettings, selfPackageName: String): VpnAccessPlan {
        if (!settings.perAppEnabled) {
            return VpnAccessPlan(disallowedPackages = setOf(selfPackageName))
        }
        val primaryPackages = settings.perAppPackages
            .mapNotNull { key ->
                val (userId, pkg) = AppInventory.decodeKey(key)
                if (userId == 0 && pkg.isNotBlank()) pkg else null
            }
            .toSet()

        return if (settings.perAppWhitelist) {
            // Android VpnService treats an empty allowed list as "capture every app".
            // When whitelist mode is on with no apps picked yet, restrict the tunnel solely to
            // selfPackageName (whose outbound sockets are protected by VpnService.protect) so all
            // other apps stay completely direct.
            val targets = (primaryPackages - selfPackageName)
            if (targets.isEmpty()) {
                VpnAccessPlan(allowedPackages = setOf(selfPackageName))
            } else {
                VpnAccessPlan(allowedPackages = targets)
            }
        } else {
            VpnAccessPlan(disallowedPackages = primaryPackages + selfPackageName)
        }
    }
}
