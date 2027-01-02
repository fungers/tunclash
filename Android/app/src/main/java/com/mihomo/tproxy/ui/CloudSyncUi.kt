package com.mihomo.tproxy.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mihomo.tproxy.model.CloudSyncAccount
import com.mihomo.tproxy.model.CloudSyncUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CloudLoginDialog(
    initialServerUrl: String = CloudSyncAccount.DEFAULT_CLOUD_SERVER_URL,
    syncing: Boolean = false,
    onDismiss: () -> Unit,
    onSubmit: (serverUrl: String, username: String, password: String) -> Unit
) {
    var serverUrl by remember(initialServerUrl) { mutableStateOf(initialServerUrl.ifBlank { CloudSyncAccount.DEFAULT_CLOUD_SERVER_URL }) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var showServerField by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = { if (!syncing) onDismiss() },
        title = { Text("登录云同步账号") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "登录后自动拉取云端订阅、节点和自定义规则；平时新增或修改节点也会自动同步到其他设备。",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("用户名") },
                    singleLine = true,
                    enabled = !syncing,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码") },
                    singleLine = true,
                    enabled = !syncing,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showPassword) "隐藏密码" else "显示密码"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                )
                if (showServerField) {
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("同步服务器地址") },
                        singleLine = true,
                        enabled = !syncing,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "服务器：${serverUrl.removePrefix("https://").removePrefix("http://")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant
                        )
                        TextButton(
                            onClick = { showServerField = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("修改地址", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(serverUrl, username, password) },
                enabled = !syncing && username.isNotBlank() && password.isNotBlank()
            ) {
                if (syncing) {
                    ExpressiveLoadingIndicator(modifier = Modifier.size(16.dp), color = cs.onPrimary)
                    Spacer(Modifier.width(8.dp))
                    Text("登录同步中…")
                } else {
                    Text("登录并同步")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !syncing) {
                Text("取消")
            }
        }
    )
}

@Composable
fun CloudSyncSettingsCard(
    state: CloudSyncUiState,
    isVpnMode: Boolean = false,
    onLoginClick: () -> Unit,
    onSyncNow: () -> Unit,
    onUploadNow: () -> Unit,
    onDownloadOverwrite: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onPingServer: () -> Unit = {},
    onOpenWeb: () -> Unit,
    onLogout: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val status = LocalStatusColors.current
    var confirmOverwrite by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }

    ExpressiveListGroup {
        if (!state.loggedIn) {
            ExpressiveListItem(
                title = "登录云同步账号",
                subtitle = if (isVpnMode) {
                    "无 Root VPN 模式 · 直连 ${state.serverUrl.removePrefix("https://")} 同步节点与规则"
                } else {
                    "对接 ${state.serverUrl.removePrefix("https://")} · 多设备自动同步节点与规则"
                },
                leadingIcon = Icons.Rounded.CloudOff,
                position = ExpressiveItemPosition.SINGLE,
                onClick = onLoginClick,
                trailing = {
                    FilledTonalButton(
                        onClick = onLoginClick,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("登录", style = MaterialTheme.typography.labelMedium)
                    }
                }
            )
        } else {
            val avatarBg = when {
                state.syncing -> cs.primaryContainer
                state.serverReachable == false -> cs.errorContainer
                else -> status.okContainer
            }
            val avatarFg = when {
                state.syncing -> cs.onPrimaryContainer
                state.serverReachable == false -> cs.onErrorContainer
                else -> status.onOkContainer
            }

            // 1. Account & server latency header card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = expressiveItemShape(ExpressiveItemPosition.FIRST),
                color = cs.surfaceContainerLow
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(avatarBg),
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.syncing) {
                                ExpressiveLoadingIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = avatarFg
                                )
                            } else {
                                Icon(
                                    imageVector = if (state.serverReachable == false) Icons.Rounded.CloudOff else Icons.Rounded.CloudDone,
                                    contentDescription = null,
                                    tint = avatarFg,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                        }

                        Spacer(Modifier.width(12.dp))

                        Column(Modifier.weight(1f)) {
                            Text(
                                text = state.username,
                                style = MaterialTheme.typography.titleMedium,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(4.dp))
                            ServerLatencyPill(
                                reachable = state.serverReachable,
                                latencyMs = state.latencyMs,
                                checking = state.checkingLatency,
                                onClick = onPingServer
                            )
                        }

                        IconButton(
                            onClick = onOpenWeb,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.Rounded.OpenInBrowser,
                                contentDescription = "打开网页端管理",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = { confirmLogout = true },
                            enabled = !state.syncing,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Logout,
                                contentDescription = "退出登录",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    val footerText = when {
                        state.syncing -> "正在同步云端配置…"
                        state.lastError.isNotBlank() -> state.lastError
                        state.lastSyncAt > 0L -> buildString {
                            append("上次同步 ")
                            append(fmtCloudTime(state.lastSyncAt))
                            if (state.lastSyncDevice.isNotBlank()) {
                                append(" · ")
                                append(state.lastSyncDevice)
                            }
                        }
                        else -> ""
                    }
                    if (footerText.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = footerText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.lastError.isNotBlank() && !state.syncing) cs.error else cs.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // 2. Auto-sync toggle (when ON, finishes the card cleanly with zero extra buttons)
            ExpressiveListItem(
                title = "自动云同步",
                subtitle = if (state.autoSync) {
                    if (isVpnMode) "已开启 · 改节点自动上传，切回自动拉取（不含分应用名单）"
                    else "已开启 · 改节点自动上传，切回自动同步并无缝生效"
                } else {
                    "已关闭 · 使用下方按钮手动同步或覆盖配置"
                },
                leadingIcon = Icons.Rounded.CloudSync,
                position = if (state.autoSync) ExpressiveItemPosition.LAST else ExpressiveItemPosition.MIDDLE,
                onClick = { onToggleAutoSync(!state.autoSync) },
                trailing = {
                    Switch(
                        checked = state.autoSync,
                        onCheckedChange = onToggleAutoSync,
                        thumbContent = if (state.autoSync) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        } else null
                    )
                }
            )

            // 3. Manual sync actions: shown ONLY when auto-sync is OFF
            AnimatedVisibility(
                visible = !state.autoSync,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = expressiveItemShape(ExpressiveItemPosition.LAST),
                    color = cs.surfaceContainerLow
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onSyncNow,
                                enabled = !state.syncing,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
                            ) {
                                Icon(Icons.Rounded.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("立即同步", style = MaterialTheme.typography.labelMedium)
                            }
                            FilledTonalButton(
                                onClick = onUploadNow,
                                enabled = !state.syncing,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
                            ) {
                                Icon(Icons.Rounded.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("上传本机", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        OutlinedButton(
                            onClick = { confirmOverwrite = true },
                            enabled = !state.syncing,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("云端覆盖本机", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }

    if (confirmOverwrite) {
        AlertDialog(
            onDismissRequest = { confirmOverwrite = false },
            title = { Text("用云端配置覆盖本机？") },
            text = { Text("本机的订阅列表、节点选择和同步设置会被云端最新配置替换；本机的「分应用代理名单」不会受影响。") },
            confirmButton = {
                Button(onClick = {
                    confirmOverwrite = false
                    onDownloadOverwrite()
                }) { Text("覆盖拉取") }
            },
            dismissButton = {
                TextButton(onClick = { confirmOverwrite = false }) { Text("取消") }
            }
        )
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("退出云同步账号？") },
            text = { Text("退出后会停止多设备自动同步，但当前手机上已有的订阅和节点会全部保留。") },
            confirmButton = {
                Button(onClick = {
                    confirmLogout = false
                    onLogout()
                }) { Text("退出登录") }
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun ServerLatencyPill(
    reachable: Boolean?,
    latencyMs: Long?,
    checking: Boolean,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val status = LocalStatusColors.current

    val (container, content, dotColor, label) = when {
        checking -> Quadruple(
            cs.surfaceContainerHighest,
            cs.onSurfaceVariant,
            cs.primary,
            "正在检测服务器延迟…"
        )
        reachable == true && latencyMs != null -> Quadruple(
            status.okContainer,
            status.onOkContainer,
            status.ok,
            "服务器连接成功 · ${latencyMs}ms"
        )
        reachable == true -> Quadruple(
            status.okContainer,
            status.onOkContainer,
            status.ok,
            "服务器连接成功"
        )
        reachable == false -> Quadruple(
            cs.errorContainer,
            cs.onErrorContainer,
            cs.error,
            "服务器连接失败 · 点此重试"
        )
        else -> Quadruple(
            cs.surfaceContainerHighest,
            cs.onSurfaceVariant,
            cs.onSurfaceVariant,
            "点击检测服务器延迟"
        )
    }

    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(container)
            .clickable(enabled = !checking, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

private fun fmtCloudTime(ts: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))
