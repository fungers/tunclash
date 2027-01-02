package com.mihomo.tproxy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mihomo.tproxy.model.Profile
import com.mihomo.tproxy.vm.SubsViewModel

@Composable
fun SubsScreen(
    vm: SubsViewModel,
    onAddClick: () -> Unit,
    onViewProfile: (String) -> Unit = {},
    onEditProfile: (String) -> Unit = {}
) {
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val activeId by vm.activeId.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val cloud by vm.cloudState.collectAsStateWithLifecycle()
    var showCloudLogin by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val fl = LocalFlClashColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(fl.page)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("订阅", style = MaterialTheme.typography.headlineMedium, color = cs.onSurface)
                Text(
                    when {
                        !cloud.loggedIn -> "订阅链接 · 节点分享 · Clash 配置"
                        cloud.serverReachable == true && cloud.latencyMs != null ->
                            "云同步：${cloud.username} · ${cloud.latencyMs}ms"
                        else -> "云同步：${cloud.username}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )
            }
            FilledTonalIconButton(
                onClick = {
                    if (cloud.loggedIn) vm.cloudSyncNow() else showCloudLogin = true
                },
                enabled = !cloud.syncing
            ) {
                if (cloud.syncing) {
                    ExpressiveLoadingIndicator(modifier = Modifier.size(18.dp), color = cs.onSecondaryContainer)
                } else {
                    Icon(
                        imageVector = if (cloud.loggedIn) Icons.Rounded.CloudSync else Icons.Rounded.CloudOff,
                        contentDescription = if (cloud.loggedIn) "同步云端配置" else "登录云同步",
                        tint = if (cloud.loggedIn) cs.primary else cs.onSecondaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            FilledTonalIconButton(onClick = { vm.updateAll() }, enabled = !busy) {
                if (busy) {
                    ExpressiveLoadingIndicator(modifier = Modifier.size(18.dp), color = cs.onSecondaryContainer)
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = "更新全部订阅", modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = onAddClick) {
                Icon(Icons.Rounded.Add, contentDescription = "添加订阅", modifier = Modifier.size(22.dp))
            }
        }

        Spacer(Modifier.height(14.dp))

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 108.dp)
        ) {
            if (profiles.isEmpty()) {
                item {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        EmptyStateCard(
                            icon = Icons.Rounded.CloudDownload,
                            title = "还没有订阅",
                            subtitle = "点击右上角 + 导入订阅链接或粘贴节点，或登录云同步账号自动拉取"
                        )
                        FilledTonalButton(
                            onClick = { if (cloud.loggedIn) vm.cloudSyncNow() else showCloudLogin = true },
                            enabled = !cloud.syncing
                        ) {
                            Icon(
                                if (cloud.loggedIn) Icons.Rounded.CloudSync else Icons.Rounded.CloudDone,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(if (cloud.loggedIn) "立即拉取云端配置" else "登录云同步账号")
                        }
                    }
                }
            }
            items(profiles, key = { it.id }) { p ->
                ProfileCard(
                    p = p,
                    active = p.id == activeId,
                    vm = vm,
                    onView = { onViewProfile(p.id) },
                    onEdit = { onEditProfile(p.id) }
                )
            }
        }
    }

    if (showCloudLogin) {
        CloudLoginDialog(
            initialServerUrl = cloud.serverUrl,
            syncing = cloud.syncing,
            onDismiss = { showCloudLogin = false },
            onSubmit = { url, user, pass ->
                vm.cloudLogin(url, user, pass) { ok, _ ->
                    if (ok) showCloudLogin = false
                }
            }
        )
    }
}

@Composable
private fun ProfileCard(
    p: Profile,
    active: Boolean,
    vm: SubsViewModel,
    onView: () -> Unit,
    onEdit: () -> Unit
) {
    var confirmDelete by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val fl = LocalFlClashColors.current
    val status = LocalStatusColors.current

    FlClashDashboardCard(
        cornerRadius = FlClashCorner.Card,
        containerColor = fl.card,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp)
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = prettyName(p.name),
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (active) {
                            Spacer(Modifier.width(8.dp))
                            TonalBadge(
                                text = "使用中",
                                containerColor = status.okContainer,
                                contentColor = status.onOkContainer
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = buildString {
                            append(kindLabel(p))
                            append(" · ")
                            append(p.nodeCount)
                            append(" 节点")
                            if (p.updatedAt > 0L) {
                                append(" · ")
                                append(fmtDate(p.updatedAt / 1000L))
                            }
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = cs.onSurfaceVariant
                    )
                }

                if (!active) {
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = { vm.activate(p.id) },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("启用", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (p.total > 0L) {
                Spacer(Modifier.height(12.dp))
                val used = p.upload + p.download
                val ratio = (used.toFloat() / p.total.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { ratio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(CircleShape),
                    color = if (ratio > 0.9f) status.danger else cs.primary,
                    trackColor = fl.inset,
                    strokeCap = StrokeCap.Round
                )
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        text = "${fmtBytes(used)} / ${fmtBytes(p.total)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    if (p.expire > 0L) {
                        Text(
                            text = "到期 ${fmtDate(p.expire)}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = cs.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Action row: View config, Edit config, Update (URL only), Delete
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ProfileActionChip(
                    icon = Icons.Rounded.Visibility,
                    label = "查看配置",
                    onClick = onView
                )
                ProfileActionChip(
                    icon = Icons.Rounded.Edit,
                    label = "编辑",
                    onClick = onEdit
                )
                Spacer(Modifier.weight(1f))
                if (p.kind == "url") {
                    IconButton(
                        onClick = { vm.updateProfile(p.id) },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = "更新订阅",
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                IconButton(
                    onClick = { confirmDelete = true },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = "删除订阅",
                        tint = status.danger,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除配置") },
            text = { Text("确定删除「${p.name}」吗？") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        vm.deleteProfile(p.id)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.error,
                        contentColor = cs.onError
                    )
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun ProfileActionChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val fl = LocalFlClashColors.current
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(fl.block)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = cs.primary,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurface
        )
    }
}

private fun kindLabel(p: Profile): String = when (p.kind) {
    "url" -> "订阅链接"
    "yaml" -> "Clash 配置"
    "links" -> "分享链接"
    else -> p.kind
}
