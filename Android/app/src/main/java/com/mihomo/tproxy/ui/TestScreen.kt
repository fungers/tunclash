package com.mihomo.tproxy.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mihomo.tproxy.model.OutboundIpState
import com.mihomo.tproxy.model.PlatformResult
import com.mihomo.tproxy.vm.TestViewModel

@Composable
fun TestScreen(vm: TestViewModel, onBack: () -> Unit) {
    val results by vm.platformsState.collectAsStateWithLifecycle()
    val ipState by vm.outboundIpState.collectAsStateWithLifecycle()
    val state by vm.coreState.collectAsStateWithLifecycle()
    val okCount = results.count { it.state == "ok" }
    val ready = results.count { it.state == "ok" || it.state == "fail" }
    val testing = results.any { it.state == "testing" }
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val view = LocalView.current

    LaunchedEffect(state.coreRunning, state.mode) {
        if (ipState.ip.isBlank() && !ipState.loading) {
            vm.checkOutboundIp()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("平台检测", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Text("当前出口 IP 与常用服务连通性", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(12.dp))

        // Outbound IP & geo/ISP card
        OutboundIpCard(
            ipState = ipState,
            coreRunning = state.coreRunning,
            onRefresh = {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                vm.checkOutboundIp(force = true)
            },
            onCopyIp = { ip ->
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Outbound IP", ip))
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                vm.emitMessage("已复制出口 IP：$ip")
            }
        )

        Spacer(Modifier.height(10.dp))

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = cs.primaryContainer
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = when {
                            !state.coreRunning -> "代理未运行"
                            testing -> "正在并行探测…"
                            ready == 0 -> "平台连通性探测"
                            else -> "$okCount / $ready 个平台可用"
                        },
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        color = cs.onPrimaryContainer
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (state.coreRunning) "经当前代理并行探测 10 个常用服务" else "请先回到首页开启代理",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Button(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        vm.testPlatforms()
                        vm.checkOutboundIp(force = true)
                    },
                    enabled = state.coreRunning && !testing,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    if (testing) {
                        ExpressiveLoadingIndicator(modifier = Modifier.size(16.dp), color = cs.onPrimary)
                    } else {
                        Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(5.dp))
                    Text("开始检测", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (results.isEmpty()) {
            EmptyStateCard(
                icon = Icons.Rounded.Public,
                title = "还没有检测结果",
                subtitle = "点击「开始检测」，并行验证 10 个常用平台连通性"
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 32.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(results, key = { it.name }) { r -> PlatformTile(r) }
            }
        }
    }
}

@Composable
internal fun OutboundIpCard(
    ipState: OutboundIpState,
    coreRunning: Boolean,
    onRefresh: () -> Unit,
    onCopyIp: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val locText = listOf(ipState.country, ipState.city).filter { it.isNotBlank() }.joinToString(" · ")
    val ispText = listOf(ipState.asn, ipState.isp).filter { it.isNotBlank() }.joinToString(" ")
    val usingProxy = ipState.viaProxy && coreRunning

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = cs.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val awaitingIp = ipState.loading && ipState.ip.isBlank()
            val failedNoIp = !ipState.loading && ipState.error.isNotBlank() && ipState.ip.isBlank()
            FlClashFlagGlobeBadge(
                code = ipState.countryCode,
                size = 44.dp,
                loading = ipState.loading,
                failed = failedNoIp,
                active = usingProxy && ipState.countryCode.isNotBlank(),
                onClick = onRefresh
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        when {
                            ipState.ip.isNotBlank() -> Modifier.clickable { onCopyIp(ipState.ip) }
                            failedNoIp || !ipState.loading -> Modifier.clickable { onRefresh() }
                            else -> Modifier
                        }
                    )
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "当前 IP",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant
                    )
                    Spacer(Modifier.width(6.dp))
                    TonalBadge(
                        if (usingProxy) "代理出口" else "直连网络",
                        if (usingProxy) cs.primaryContainer else cs.surfaceContainerHighest,
                        if (usingProxy) cs.onPrimaryContainer else cs.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(2.dp))
                if (awaitingIp) {
                    FlClashSkeletonText(
                        width = 132.dp,
                        height = 16.dp,
                        lineHeight = 22.dp
                    )
                } else {
                    Text(
                        text = when {
                            failedNoIp -> ipState.error
                            ipState.ip.isBlank() -> "点击右侧刷新获取 IP"
                            else -> ipState.ip
                        },
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = if (failedNoIp) cs.error else cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (locText.isNotBlank() || ispText.isNotBlank()) {
                    Text(
                        text = listOf(locText, ispText).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(
                onClick = onRefresh,
                enabled = !ipState.loading,
                modifier = Modifier.size(34.dp)
            ) {
                if (ipState.loading && ipState.ip.isNotBlank()) {
                    ExpressiveLoadingIndicator(modifier = Modifier.size(16.dp), color = cs.primary)
                } else {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = "刷新 IP",
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PlatformTile(r: PlatformResult) {
    val cs = MaterialTheme.colorScheme
    val status = LocalStatusColors.current
    val (label, dotColor) = when (r.state) {
        "ok" -> "可用 · ${r.ms} ms" to status.ok
        "fail" -> "不可用 / 超时" to status.danger
        "testing" -> "检测中…" to status.warn
        else -> "未检测" to cs.onSurfaceVariant
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = cs.surfaceContainerLow
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlatformIconBadge(iconKey = r.iconKey)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = r.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                when (r.state) {
                    "testing" -> ExpressiveLoadingIndicator(modifier = Modifier.size(16.dp), color = status.warn)
                    "ok", "fail" -> Box(
                        Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = dotColor
            )
        }
    }
}
