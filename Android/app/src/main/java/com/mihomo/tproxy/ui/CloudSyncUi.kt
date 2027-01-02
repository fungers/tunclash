package com.mihomo.tproxy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
    onLoginClick: () -> Unit,
    onSyncNow: () -> Unit,
    onUploadNow: () -> Unit,
    onDownloadOverwrite: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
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
                subtitle = "对接 ${state.serverUrl.removePrefix("https://")}，多设备自动同步订阅、节点与规则",
                leadingIcon = Icons.Rounded.CloudOff,
                position = ExpressiveItemPosition.SINGLE,
                onClick = onLoginClick,
                trailing = {
                    FilledTonalButton(
                        onClick = onLoginClick,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text("登录")
                    }
                }
            )
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = expressiveItemShape(ExpressiveItemPosition.FIRST),
                color = cs.surfaceContainerLow
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (state.syncing) Icons.Rounded.CloudSync else Icons.Rounded.CloudDone,
                            contentDescription = null,
                            tint = if (state.syncing) cs.primary else status.ok,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    state.username,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = cs.onSurface
                                )
                                Spacer(Modifier.width(8.dp))
                                TonalBadge(
                                    text = "v${state.lastRevision}",
                                    containerColor = status.okContainer,
                                    contentColor = status.onOkContainer
                                )
                            }
                            Text(
                                text = buildString {
                                    if (state.syncing) {
                                        append("正在同步云端配置…")
                                    } else if (state.lastSyncAt > 0L) {
                                        append("上次同步：${fmtCloudTime(state.lastSyncAt)}")
                                        if (state.lastSyncDevice.isNotBlank()) {
                                            append(" · ${state.lastSyncDevice}")
                                        }
                                    } else {
                                        append("已连接 ${state.serverUrl.removePrefix("https://")}")
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = onOpenWeb) {
                            Icon(
                                Icons.Rounded.OpenInBrowser,
                                contentDescription = "打开网页端管理",
                                tint = cs.onSurfaceVariant
                            )
                        }
                    }

                    if (state.lastError.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            state.lastError,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onSyncNow,
                            enabled = !state.syncing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("立即同步", style = MaterialTheme.typography.labelMedium)
                        }
                        FilledTonalButton(
                            onClick = onUploadNow,
                            enabled = !state.syncing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("上传本机", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { confirmOverwrite = true },
                            enabled = !state.syncing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("云端覆盖本机", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { confirmLogout = true },
                            enabled = !state.syncing,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("退出", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            ExpressiveListItem(
                title = "自动云同步",
                subtitle = "新增/修改节点自动上传，切回应用自动拉取云端更新（不含分应用名单）",
                leadingIcon = Icons.Rounded.CloudSync,
                position = ExpressiveItemPosition.LAST,
                onClick = { onToggleAutoSync(!state.autoSync) },
                trailing = {
                    Switch(
                        checked = state.autoSync,
                        onCheckedChange = onToggleAutoSync
                    )
                }
            )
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

private fun fmtCloudTime(ts: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))
