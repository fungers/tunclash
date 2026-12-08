package com.mihomo.tproxy.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WifiProtectedSetup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mihomo.tproxy.core.ConfigComposer
import com.mihomo.tproxy.model.CoreUiState
import com.mihomo.tproxy.model.OutboundIpState
import com.mihomo.tproxy.model.maskIpAddress
import com.mihomo.tproxy.vm.HomeViewModel
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun HomeScreen(
    vm: HomeViewModel,
    onOpenNodes: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenTest: () -> Unit = {},
    onOpenConnections: () -> Unit = {},
    onOpenApps: () -> Unit = {}
) {
    val state by vm.coreState.collectAsStateWithLifecycle()
    val proxies by vm.proxiesState.collectAsStateWithLifecycle()
    val outboundIp by vm.outboundIpState.collectAsStateWithLifecycle()
    val speedTest by vm.speedTestState.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val activeId by vm.activeId.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var showMore by remember { mutableStateOf(false) }
    var confirmResetTraffic by remember { mutableStateOf(false) }
    var maskIp by remember { mutableStateOf(false) }

    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val view = LocalView.current

    LaunchedEffect(Unit) {
        if (outboundIp.ip.isBlank() && !outboundIp.loading) {
            vm.checkOutboundIp()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(6.dp))

            // Top header: FhClash brand + status pill + quick live-logs shortcut
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "FhClash",
                    style = MaterialTheme.typography.headlineMedium,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(state)
                Spacer(Modifier.width(8.dp))
                FilledTonalIconButton(
                    onClick = onOpenLogs,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        Icons.Rounded.Terminal,
                        contentDescription = "打开内核日志",
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            // Root authorization prompt (only visible when Root is missing)
            AnimatedVisibility(
                visible = !state.rootOk && state.ready,
                enter = expandVertically(ExpressiveMotion.defaultSpatial()) + fadeIn(),
                exit = shrinkVertically(ExpressiveMotion.defaultSpatial()) + fadeOut()
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = cs.errorContainer
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "需要 Root 权限",
                                style = MaterialTheme.typography.titleMedium,
                                color = cs.onErrorContainer
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "通过 KernelSU / Magisk 运行 mihomo 内核，不占用系统 VPN",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onErrorContainer.copy(alpha = 0.85f)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Button(
                            onClick = { vm.retryRoot() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.error,
                                contentColor = cs.onError
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text("重新授权", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Unified Hero Card: Live Public IP + Runtime Status + Power Switch together (FlClash style)
            HeroIpPowerCard(
                state = state,
                ipState = outboundIp,
                masked = maskIp,
                onToggleMask = { maskIp = !maskIp },
                onRefreshIp = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    vm.checkOutboundIp()
                },
                onCopyIp = { ip ->
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Current IP", ip))
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    vm.emitMessage("已复制当前 IP：$ip")
                },
                onToggleProxy = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    vm.toggleProxy()
                }
            )

            Spacer(Modifier.height(10.dp))

            // Standalone Outbound Mode Card ("出站" + 规则 / 全局 / 直连 + 分应用快捷入口)
            OutboundModeCard(
                selectedMode = state.mode,
                paused = state.paused,
                perAppEnabled = settings.perAppEnabled,
                perAppWhitelist = settings.perAppWhitelist,
                perAppCount = settings.perAppPackages.size,
                onSelect = { vm.setMode(it) },
                onOpenApps = onOpenApps
            )

            Spacer(Modifier.height(10.dp))

            // Active Node Card
            val group = proxies.groups.firstOrNull { it.name == ConfigComposer.TARGET }
                ?: proxies.groups.firstOrNull { it.type == "Selector" && it.name != "GLOBAL" }
                ?: proxies.groups.firstOrNull()
            var current = group?.now ?: ""
            var guard = 0
            while (guard < 3) {
                val nested = proxies.groups.firstOrNull { it.name == current }
                if (nested == null || nested.now.isBlank() || nested.now == current) break
                current = nested.now
                guard++
            }
            val curNode = proxies.nodes.firstOrNull { it.name == current }
            val profileName = profiles.firstOrNull { it.id == activeId }?.name ?: "未选择配置"

            val nodeInteraction = remember { MutableInteractionSource() }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .expressivePressScale(nodeInteraction, pressedScale = 0.98f),
                shape = RoundedCornerShape(24.dp),
                color = cs.surfaceContainerLow
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = nodeInteraction,
                            indication = ripple(),
                            onClick = onOpenNodes
                        )
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val flagOverride = if (state.connected && state.mode != "direct" && outboundIp.countryCode.isNotBlank()) {
                        outboundIp.countryCode
                    } else {
                        ""
                    }
                    RegionAvatar(
                        name = current.ifBlank { "NET" },
                        selected = state.connected,
                        overrideCountryCode = flagOverride
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "当前节点",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant
                        )
                        Text(
                            text = current.ifBlank { "未选择节点" },
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${prettyName(profileName)} · ${proxies.nodes.size} 个节点",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (curNode != null) {
                        DelayBadge(curNode.delay)
                        Spacer(Modifier.width(4.dp))
                    }
                    Icon(
                        Icons.Rounded.ChevronRight,
                        contentDescription = "切换节点",
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Independent traffic + live connections/memory telemetry collector
            HomeTrafficSection(
                vm = vm,
                coreRunning = state.coreRunning,
                onRequestReset = { confirmResetTraffic = true },
                onOpenConnections = onOpenConnections
            )

            Spacer(Modifier.height(10.dp))

            // Quick Actions Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { if (speedTest.running) vm.cancelSpeedTest() else vm.speedTestAll() },
                    enabled = state.coreRunning || speedTest.running,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = RoundedCornerShape(18.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    if (speedTest.running || state.busy) {
                        ExpressiveLoadingIndicator(
                            modifier = Modifier.size(17.dp),
                            color = cs.onPrimary
                        )
                    } else {
                        Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(17.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when {
                            speedTest.running -> "${speedTest.done}/${speedTest.total} 取消"
                            else -> "一键测速"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1
                    )
                }

                FilledTonalButton(
                    onClick = onOpenTest,
                    enabled = state.coreRunning,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = RoundedCornerShape(18.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("平台检测", style = MaterialTheme.typography.labelLarge)
                }

                FilledTonalIconButton(
                    onClick = { showMore = !showMore },
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        if (showMore) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "更多操作"
                    )
                }
            }

            if (speedTest.running) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { speedTest.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = cs.primary,
                    trackColor = cs.surfaceContainerHighest
                )
                val summary = buildString {
                    append("测速中 ${speedTest.done}/${speedTest.total}")
                    if (speedTest.alive > 0) append(" · 可用 ${speedTest.alive}")
                    if (speedTest.fastestNode.isNotBlank()) {
                        append(" · 最快 ${speedTest.fastestDelay}ms")
                    }
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }

            AnimatedVisibility(
                visible = showMore,
                enter = expandVertically(ExpressiveMotion.defaultSpatial()) + fadeIn(),
                exit = shrinkVertically(ExpressiveMotion.defaultSpatial()) + fadeOut()
            ) {
                Column {
                    Spacer(Modifier.height(10.dp))
                    ExpressiveListGroup {
                        ExpressiveListItem(
                            title = "活跃连接",
                            subtitle = "查看实时连接、匹配规则与出口链路",
                            leadingIcon = Icons.Rounded.Hub,
                            position = ExpressiveItemPosition.FIRST,
                            enabled = state.coreRunning,
                            onClick = onOpenConnections
                        )
                        ExpressiveListItem(
                            title = "热重载配置",
                            subtitle = "重新生成并热加载 mihomo 配置",
                            leadingIcon = Icons.Rounded.Refresh,
                            position = ExpressiveItemPosition.MIDDLE,
                            enabled = state.rootOk,
                            onClick = { vm.applySettings(settings) }
                        )
                        ExpressiveListItem(
                            title = "内核日志",
                            subtitle = "查看实时连接与规则匹配流",
                            leadingIcon = Icons.Rounded.Terminal,
                            position = ExpressiveItemPosition.LAST,
                            onClick = onOpenLogs
                        )
                    }
                }
            }

            // Clearance for floating bottom sliding dock
            Spacer(Modifier.height(98.dp))
        }

        // Non-shifting floating auto-dismiss network handoff pill
        AnimatedVisibility(
            visible = state.lastNetworkEvent.isNotBlank() && state.coreRunning,
            enter = slideInVertically(ExpressiveMotion.fastSpatial()) { -it } + fadeIn(ExpressiveMotion.fastEffects()),
            exit = slideOutVertically(ExpressiveMotion.fastSpatial()) { -it } + fadeOut(ExpressiveMotion.fastEffects()),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = 6.dp, start = 20.dp, end = 20.dp)
        ) {
            Surface(
                onClick = { vm.dismissNetworkEvent() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp),
                shape = CircleShape,
                color = cs.inverseSurface,
                contentColor = cs.inverseOnSurface,
                shadowElevation = 6.dp,
                tonalElevation = 4.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        Icons.Rounded.WifiProtectedSetup,
                        contentDescription = null,
                        tint = cs.inversePrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = state.lastNetworkEvent,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = cs.inverseOnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    if (confirmResetTraffic) {
        AlertDialog(
            onDismissRequest = { confirmResetTraffic = false },
            title = { Text("清零累计流量？") },
            text = { Text("将清除本地记录的累计上传、下载总量与实时速率波形。", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                Button(onClick = {
                    confirmResetTraffic = false
                    vm.resetTrafficTotals()
                }) { Text("清零") }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetTraffic = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun HeroIpPowerCard(
    state: CoreUiState,
    ipState: OutboundIpState,
    masked: Boolean,
    onToggleMask: () -> Unit,
    onRefreshIp: () -> Unit,
    onCopyIp: (String) -> Unit,
    onToggleProxy: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val status = LocalStatusColors.current
    val busy = state.busy || state.installing != null
    val usingProxy = ipState.viaProxy && state.coreRunning
    val locText = listOf(ipState.country, ipState.city).filter { it.isNotBlank() }.joinToString(" · ")
    val orgText = listOf(ipState.isp, ipState.asn).filter { it.isNotBlank() }.joinToString(" · ")

    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.startedAt, state.coreRunning) {
        if (!state.coreRunning) return@LaunchedEffect
        while (true) {
            tick = System.currentTimeMillis()
            delay(1000)
        }
    }
    val uptime = if (state.startedAt > 0L && state.coreRunning) {
        val secs = ((tick - state.startedAt) / 1000L).coerceAtLeast(0L)
        String.format(Locale.US, "%02d:%02d:%02d", secs / 3600, (secs % 3600) / 60, secs % 60)
    } else {
        "--:--:--"
    }

    val (badgeText, badgeBg, badgeFg, dotColor) = when {
        !state.rootOk -> Quad("等待 Root", status.dangerContainer, status.onDangerContainer, status.danger)
        busy -> Quad("处理中", cs.primaryContainer, cs.onPrimaryContainer, cs.primary)
        state.connected -> Quad("运行中", status.okContainer, status.onOkContainer, status.ok)
        state.paused -> Quad("已暂停", status.warnContainer, status.onWarnContainer, status.warn)
        else -> Quad("未运行", cs.surfaceContainerHigh, cs.onSurfaceVariant, cs.outline)
    }

    val btnBg by animateColorAsState(
        targetValue = when {
            state.connected -> cs.primary
            state.paused -> status.warnContainer
            else -> cs.surfaceContainerHigh
        },
        animationSpec = ExpressiveMotion.defaultEffects(),
        label = "heroBtnBg"
    )
    val btnFg by animateColorAsState(
        targetValue = when {
            state.connected -> cs.onPrimary
            state.paused -> status.onWarnContainer
            else -> cs.primary
        },
        animationSpec = ExpressiveMotion.defaultEffects(),
        label = "heroBtnFg"
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = cs.surfaceContainerLow
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Transparent,
                            cs.primary.copy(alpha = if (state.connected) 0.11f else 0.05f)
                        )
                    )
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    // Status header row
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.MonitorHeart,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "状态",
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.onSurfaceVariant
                        )
                        Spacer(Modifier.width(8.dp))
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(badgeBg)
                                .padding(horizontal = 9.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeFg
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    // Country badge + Public IP + Eye / Refresh controls
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (ipState.loading && ipState.countryCode.isBlank()) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(cs.surfaceContainerHigh),
                                contentAlignment = Alignment.Center
                            ) {
                                ExpressiveLoadingIndicator(modifier = Modifier.size(15.dp), color = cs.primary)
                            }
                        } else {
                            RegionFlagAvatar(
                                code = ipState.countryCode.ifBlank { "NET" },
                                selected = usingProxy && ipState.countryCode.isNotBlank(),
                                size = 34.dp
                            )
                        }
                        Spacer(Modifier.width(9.dp))
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .then(
                                    if (ipState.ip.isNotBlank() && !masked) {
                                        Modifier.clickable { onCopyIp(ipState.ip) }
                                    } else {
                                        Modifier
                                    }
                                )
                        ) {
                            Text(
                                text = when {
                                    ipState.loading && ipState.ip.isBlank() -> "获取 IP 中…"
                                    ipState.error.isNotBlank() -> "IP 获取失败"
                                    ipState.ip.isBlank() -> "点刷新获取 IP"
                                    masked -> maskIpAddress(ipState.ip)
                                    else -> ipState.ip
                                },
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFeatureSettings = "tnum"
                                ),
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (ipState.ip.isNotBlank()) {
                            IconButton(onClick = onToggleMask, modifier = Modifier.size(28.dp)) {
                                Icon(
                                    if (masked) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                    contentDescription = if (masked) "显示 IP" else "隐藏 IP",
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = onRefreshIp,
                            enabled = !ipState.loading,
                            modifier = Modifier.size(28.dp)
                        ) {
                            if (ipState.loading && ipState.ip.isNotBlank()) {
                                ExpressiveLoadingIndicator(modifier = Modifier.size(14.dp), color = cs.primary)
                            } else {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = "刷新 IP",
                                    tint = cs.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    // Route & location tags
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TonalBadge(
                            if (usingProxy) "代理出口" else "直连网络",
                            if (usingProxy) cs.primaryContainer else cs.surfaceContainerHigh,
                            if (usingProxy) cs.onPrimaryContainer else cs.onSurfaceVariant
                        )
                        if (locText.isNotBlank()) {
                            TonalBadge(
                                locText,
                                cs.surfaceContainerHigh,
                                cs.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    // Bottom metadata row: Uptime + Organization
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Column {
                            Text(
                                text = "运行时长",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = uptime,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum"
                                ),
                                color = cs.onSurface
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "组织",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = orgText.ifBlank { if (state.coreRunning) "mihomo ${state.version.ifBlank { "ready" }}" else "—" },
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(Modifier.width(12.dp))

                // Right-side big power toggle button
                val btnInteraction = remember { MutableInteractionSource() }
                Surface(
                    modifier = Modifier
                        .size(68.dp)
                        .expressivePressScale(btnInteraction, pressedScale = 0.92f),
                    shape = CircleShape,
                    color = btnBg,
                    shadowElevation = if (state.connected) 6.dp else 0.dp
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = btnInteraction,
                                indication = ripple(color = btnFg),
                                enabled = !busy,
                                onClick = onToggleProxy
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (busy) {
                            ExpressiveLoadingIndicator(modifier = Modifier.size(26.dp), color = btnFg)
                        } else {
                            Icon(
                                imageVector = if (state.connected) Icons.Rounded.Stop else Icons.Rounded.PowerSettingsNew,
                                contentDescription = if (state.connected) "关闭代理" else "开启代理",
                                tint = btnFg,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OutboundModeCard(
    selectedMode: String,
    paused: Boolean,
    perAppEnabled: Boolean,
    perAppWhitelist: Boolean,
    perAppCount: Int,
    onSelect: (String) -> Unit,
    onOpenApps: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val perAppBadgeText = when {
        !perAppEnabled -> "全部应用"
        perAppWhitelist -> "仅 $perAppCount 个应用"
        else -> "排除 $perAppCount 个应用"
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = cs.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Rounded.Route,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "出站",
                    style = MaterialTheme.typography.titleMedium,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (perAppEnabled) cs.primaryContainer else cs.surfaceContainerHigh)
                        .clickable(onClick = onOpenApps)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Rounded.Apps,
                        contentDescription = null,
                        tint = if (perAppEnabled) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = perAppBadgeText,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = if (perAppEnabled) cs.onPrimaryContainer else cs.onSurfaceVariant
                    )
                    Icon(
                        Icons.Rounded.ChevronRight,
                        contentDescription = "分应用代理",
                        tint = if (perAppEnabled) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            ExpressiveModeBar(
                selectedMode = selectedMode,
                paused = paused,
                onSelect = onSelect
            )
        }
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

@Composable
private fun HomeTrafficSection(
    vm: HomeViewModel,
    coreRunning: Boolean,
    onRequestReset: () -> Unit,
    onOpenConnections: () -> Unit
) {
    val traffic by vm.trafficState.collectAsStateWithLifecycle()
    val connections by vm.connectionsState.collectAsStateWithLifecycle()
    TrafficSparklineCard(
        traffic = traffic,
        coreRunning = coreRunning,
        onResetTotals = onRequestReset,
        connectionsCount = connections.totalCount,
        memoryBytes = connections.memoryBytes,
        onOpenConnections = onOpenConnections
    )
}
