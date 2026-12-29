package com.mihomo.tproxy.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mihomo.tproxy.vm.SubsViewModel

/**
 * Full-screen subscription configuration viewer & editor.
 * - View mode: inspect raw subscription content or final composed mihomo YAML, search lines, copy all.
 * - Edit mode: edit profile name, URL (for URL profiles), and full raw YAML/links with save + live reload.
 */
@Composable
fun ProfileEditorScreen(
    vm: SubsViewModel,
    profileId: String,
    startEditing: Boolean,
    onBack: () -> Unit
) {
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val activeId by vm.activeId.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val profile = profiles.firstOrNull { it.id == profileId }

    val cs = MaterialTheme.colorScheme
    val fl = LocalFlClashColors.current
    val ctx = LocalContext.current
    val view = LocalView.current

    if (profile == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    var editing by remember(profileId) { mutableStateOf(startEditing) }
    var viewComposed by remember(profileId) { mutableStateOf(false) }
    var searchQuery by remember(profileId) { mutableStateOf("") }
    var nameDraft by remember(profile.id, profile.updatedAt) { mutableStateOf(profile.name) }
    var urlDraft by remember(profile.id, profile.updatedAt) { mutableStateOf(profile.url) }
    var contentDraft by remember(profile.id, profile.updatedAt) { mutableStateOf(profile.content) }
    var errorMsg by remember(profileId) { mutableStateOf("") }
    var showDiscardDialog by remember { mutableStateOf(false) }

    val hasUnsavedChanges = editing && (
        nameDraft.trim() != profile.name ||
            urlDraft.trim() != profile.url ||
            contentDraft != profile.content
        )

    fun requestExit() {
        if (hasUnsavedChanges) {
            showDiscardDialog = true
        } else {
            onBack()
        }
    }

    BackHandler { requestExit() }

    val composedYaml = remember(profile.id, profile.content, profile.updatedAt, viewComposed) {
        if (viewComposed) vm.composedConfigFor(profile.id) else ""
    }
    val displayedText = if (viewComposed) composedYaml else profile.content

    val allLines = remember(displayedText) {
        displayedText.lines().mapIndexed { index, line -> (index + 1) to line }
    }
    val filteredLines = remember(allLines, searchQuery) {
        val q = searchQuery.trim()
        if (q.isBlank()) allLines else allLines.filter { it.second.contains(q, ignoreCase = true) }
    }

    val active = profile.id == activeId

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(fl.page)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(8.dp))

        // Top bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalIconButton(
                onClick = { requestExit() },
                modifier = Modifier.size(40.dp)
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (editing) "编辑配置" else prettyName(profile.name),
                    style = MaterialTheme.typography.titleLarge,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(if (editing) "修改后保存" else if (viewComposed) "生效配置（只读预览）" else "原始配置")
                        if (active) append(" · 使用中")
                        append(" · ")
                        append(if (editing) "${contentDraft.lines().size} 行" else "${allLines.size} 行")
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (editing) {
                FilledTonalIconButton(
                    onClick = {
                        if (hasUnsavedChanges) {
                            showDiscardDialog = true
                        } else {
                            editing = false
                            errorMsg = ""
                        }
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.Rounded.Visibility, contentDescription = "切换到查看模式", modifier = Modifier.size(19.dp))
                }
                Spacer(Modifier.width(8.dp))
                FilledIconButton(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        errorMsg = ""
                        vm.saveProfileEdit(
                            id = profile.id,
                            name = nameDraft,
                            url = urlDraft,
                            content = contentDraft
                        ) { ok, msg ->
                            if (ok) {
                                editing = false
                            } else {
                                errorMsg = msg
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.size(40.dp)
                ) {
                    if (busy) {
                        ExpressiveLoadingIndicator(modifier = Modifier.size(18.dp), color = cs.onPrimary)
                    } else {
                        Icon(Icons.Rounded.Check, contentDescription = "保存配置", modifier = Modifier.size(20.dp))
                    }
                }
            } else {
                FilledTonalIconButton(
                    onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText(profile.name, displayedText))
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        vm.emitMessage(if (viewComposed) "已复制生效配置" else "已复制原始配置")
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "复制配置", modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                FilledIconButton(
                    onClick = {
                        nameDraft = profile.name
                        urlDraft = profile.url
                        contentDraft = profile.content
                        errorMsg = ""
                        editing = true
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = "编辑配置", modifier = Modifier.size(19.dp))
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (editing) {
            // Metadata editor card
            FlClashDashboardCard(
                cornerRadius = 24.dp,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Column(Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = { nameDraft = it },
                        label = { Text("配置名称") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (profile.kind == "url") {
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = urlDraft,
                            onValueChange = { urlDraft = it },
                            label = { Text("订阅链接") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (errorMsg.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = errorMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Monospace YAML editor container
            FlClashDashboardCard(
                modifier = Modifier.weight(1f),
                cornerRadius = 26.dp,
                contentPadding = PaddingValues(14.dp)
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "配置内容（YAML / 节点链接）",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        if (hasUnsavedChanges) {
                            TonalBadge(
                                text = "未保存",
                                containerColor = LocalStatusColors.current.warnContainer,
                                contentColor = LocalStatusColors.current.onWarnContainer
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(16.dp))
                            .background(fl.block)
                            .padding(12.dp)
                    ) {
                        val vScroll = rememberScrollState()
                        val hScroll = rememberScrollState()
                        BasicTextField(
                            value = contentDraft,
                            onValueChange = { contentDraft = it },
                            textStyle = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.5.sp,
                                lineHeight = 19.sp,
                                color = cs.onSurface
                            ),
                            cursorBrush = SolidColor(cs.primary),
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(vScroll)
                                .horizontalScroll(hScroll)
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        } else {
            // Mode switch pill: Raw subscription vs Final composed mihomo YAML
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(fl.card)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ViewTabPill(
                    label = "原始配置",
                    selected = !viewComposed,
                    modifier = Modifier.weight(1f),
                    onClick = { viewComposed = false }
                )
                ViewTabPill(
                    label = "生效配置（合成后）",
                    selected = viewComposed,
                    modifier = Modifier.weight(1f),
                    onClick = { viewComposed = true }
                )
            }

            Spacer(Modifier.height(10.dp))

            // Search bar inside config
            TextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        "搜索节点、规则或字段…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                },
                leadingIcon = {
                    Icon(
                        Icons.Rounded.Search,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(19.dp)
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "${filteredLines.size}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = cs.primary
                            )
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "清除搜索", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                },
                singleLine = true,
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = fl.card,
                    unfocusedContainerColor = fl.card,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(10.dp))

            // Line-numbered scrollable code viewer
            FlClashDashboardCard(
                modifier = Modifier.weight(1f),
                cornerRadius = 26.dp,
                contentPadding = PaddingValues(vertical = 12.dp, horizontal = 10.dp)
            ) {
                if (filteredLines.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (searchQuery.isNotBlank()) "未找到包含「$searchQuery」的配置行" else "配置内容为空",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant
                        )
                    }
                } else {
                    SelectionContainer {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 16.dp)
                        ) {
                            itemsIndexed(
                                items = filteredLines,
                                key = { idx, item -> "${item.first}_$idx" }
                            ) { _, (lineNo, text) ->
                                val trimmed = text.trimStart()
                                val lineColor = when {
                                    trimmed.startsWith("#") -> cs.onSurfaceVariant.copy(alpha = 0.72f)
                                    trimmed.startsWith("proxies:") ||
                                        trimmed.startsWith("proxy-groups:") ||
                                        trimmed.startsWith("rules:") ||
                                        trimmed.startsWith("dns:") ||
                                        trimmed.startsWith("tun:") -> cs.primary
                                    else -> cs.onSurface
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp, vertical = 1.5.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = lineNo.toString().padStart(4, ' '),
                                        style = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.5.sp,
                                            lineHeight = 18.sp,
                                            fontFeatureSettings = "tnum"
                                        ),
                                        color = cs.onSurfaceVariant.copy(alpha = 0.55f),
                                        modifier = Modifier.width(38.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = text.ifEmpty { " " },
                                        style = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            lineHeight = 18.sp,
                                            fontWeight = if (lineColor == cs.primary) FontWeight.SemiBold else FontWeight.Normal
                                        ),
                                        color = lineColor,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("放弃未保存修改？") },
            text = { Text("当前对「${profile.name}」的修改尚未保存，确定放弃吗？") },
            confirmButton = {
                Button(onClick = {
                    showDiscardDialog = false
                    nameDraft = profile.name
                    urlDraft = profile.url
                    contentDraft = profile.content
                    errorMsg = ""
                    editing = false
                    onBack()
                }) { Text("放弃") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) { Text("继续编辑") }
            }
        )
    }
}

@Composable
private fun ViewTabPill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(if (selected) cs.primary else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) cs.onPrimary else cs.onSurfaceVariant,
            maxLines = 1
        )
    }
}
