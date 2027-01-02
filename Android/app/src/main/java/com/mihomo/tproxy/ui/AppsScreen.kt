package com.mihomo.tproxy.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mihomo.tproxy.core.AppInstance
import com.mihomo.tproxy.core.AppInventory
import com.mihomo.tproxy.vm.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AppsScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var apps by remember { mutableStateOf<List<AppInstance>?>(null) }
    var query by remember { mutableStateOf("") }
    var hideSystem by remember { mutableStateOf(true) }
    var onlySelected by remember { mutableStateOf(false) }
    // -1 = all spaces, -2 = clones only (userId > 0), >= 0 = specific userId
    var userFilter by remember { mutableIntStateOf(-1) }

    val s by vm.settings.collectAsStateWithLifecycle()
    val core by vm.coreState.collectAsStateWithLifecycle()
    var enabled by remember(s.perAppEnabled) { mutableStateOf(s.perAppEnabled) }
    var whitelist by remember(s.perAppWhitelist) { mutableStateOf(s.perAppWhitelist) }
    var selected by remember(s.perAppPackages) { mutableStateOf(s.perAppPackages) }
    val cs = MaterialTheme.colorScheme

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { AppInventory.loadAllApps(ctx) }
    }

    fun saveAndExit() {
        val changed = selected != s.perAppPackages || enabled != s.perAppEnabled || whitelist != s.perAppWhitelist
        if (changed) {
            vm.applySettings(
                s.copy(
                    perAppEnabled = enabled,
                    perAppWhitelist = whitelist,
                    perAppPackages = selected
                )
            )
        }
        onBack()
    }

    BackHandler { saveAndExit() }

    val subtitle = when {
        !enabled -> if (core.isVpnMode) "全部应用走代理（系统 VPN 模式）" else "全部应用走代理（未启用分应用）"
        whitelist -> "白名单：仅选中的 ${selected.size} 个应用走代理，其余完全直连"
        else -> "黑名单：选中的 ${selected.size} 个应用直连，其余走代理"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = { saveAndExit() }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("分应用代理", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { saveAndExit() },
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text("保存", style = MaterialTheme.typography.labelLarge)
            }
        }

        Spacer(Modifier.height(10.dp))

        // Direct 3-way per-app mode selector: Whitelist / Blacklist / All apps
        PerAppModeSelector(
            enabled = enabled,
            whitelist = whitelist,
            onSelect = { nextEnabled, nextWhitelist ->
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                enabled = nextEnabled
                whitelist = nextWhitelist
            }
        )

        Spacer(Modifier.height(10.dp))

        TextField(
            value = query,
            onValueChange = { query = it },
            placeholder = {
                Text(
                    if (core.isVpnMode) "搜索应用名或包名" else "搜索应用名、包名、分身或 UID",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(19.dp)) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = "清除", modifier = Modifier.size(18.dp))
                    }
                }
            },
            singleLine = true,
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = cs.surfaceContainerHigh,
                unfocusedContainerColor = cs.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(8.dp))

        val list = apps
        val cloneCount = remember(list, hideSystem, selected) {
            list?.count { it.userId > 0 && (!hideSystem || !it.system || selected.contains(it.key)) } ?: 0
        }
        val extraUsers = remember(list) {
            list.orEmpty()
                .filter { it.userId > 0 }
                .distinctBy { it.userId }
                .sortedBy { it.userId }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = hideSystem,
                onClick = { hideSystem = !hideSystem },
                label = { Text("隐藏系统应用") },
                shape = CircleShape
            )
            FilterChip(
                selected = onlySelected,
                onClick = { onlySelected = !onlySelected },
                label = { Text("仅看已选 (${selected.size})") },
                shape = CircleShape
            )
            if (extraUsers.isNotEmpty()) {
                FilterChip(
                    selected = userFilter == -2,
                    onClick = { userFilter = if (userFilter == -2) -1 else -2 },
                    label = { Text("分身/多开 ($cloneCount)") },
                    shape = CircleShape
                )
                extraUsers.forEach { u ->
                    FilterChip(
                        selected = userFilter == u.userId,
                        onClick = { userFilter = if (userFilter == u.userId) -1 else u.userId },
                        label = { Text(u.userLabel.ifBlank { "用户 ${u.userId}" }) },
                        shape = CircleShape
                    )
                }
            }
            if (selected.isNotEmpty()) {
                FilterChip(
                    selected = false,
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        selected = emptySet()
                    },
                    label = { Text("清空已选") },
                    shape = CircleShape
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        if (list == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ExpressiveLoadingIndicator(modifier = Modifier.size(36.dp), color = cs.primary)
                    Spacer(Modifier.height(10.dp))
                    Text("正在扫描主空间与多开/分身应用…", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }
        } else {
            val filtered = remember(list, query, selected, hideSystem, onlySelected, userFilter) {
                list.asSequence()
                    .filter { !hideSystem || !it.system || selected.contains(it.key) }
                    .filter { !onlySelected || selected.contains(it.key) }
                    .filter {
                        when (userFilter) {
                            -1 -> true
                            -2 -> it.userId > 0
                            else -> it.userId == userFilter
                        }
                    }
                    .filter {
                        query.isBlank() ||
                            it.label.contains(query, true) ||
                            it.pkg.contains(query, true) ||
                            it.userLabel.contains(query, true) ||
                            it.uid.toString().contains(query) ||
                            (it.userId > 0 && it.userId.toString() == query.trim())
                    }
                    .sortedWith(AppInventory.appPickerComparator(selected))
                    .toList()
            }
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 32.dp)
            ) {
                items(filtered, key = { it.key }) { app ->
                    val checked = selected.contains(app.key)
                    val isClone = app.userId > 0
                    val corner by animateDpAsState(
                        targetValue = if (checked) 20.dp else 16.dp,
                        animationSpec = ExpressiveMotion.fastSpatial(),
                        label = "appCorner"
                    )
                    val bg by animateColorAsState(
                        targetValue = if (checked) cs.primaryContainer else cs.surfaceContainerLow,
                        animationSpec = ExpressiveMotion.fastEffects(),
                        label = "appBg"
                    )
                    val fg by animateColorAsState(
                        targetValue = if (checked) cs.onPrimaryContainer else cs.onSurface,
                        animationSpec = ExpressiveMotion.fastEffects(),
                        label = "appFg"
                    )
                    val iconBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = app.key) {
                        value = withContext(Dispatchers.IO) {
                            AppInventory.loadAppIconBitmap(ctx, app.pkg, app.userId)?.asImageBitmap()
                        }
                    }
                    val interaction = remember { MutableInteractionSource() }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .expressivePressScale(interaction, 0.98f),
                        shape = RoundedCornerShape(corner),
                        color = bg,
                        border = if (checked) BorderStroke(1.2.dp, cs.primary.copy(alpha = 0.65f)) else null
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = interaction,
                                    indication = ripple(color = fg)
                                ) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    val next = if (checked) selected - app.key else selected + app.key
                                    selected = next
                                    // Picking an app while per-app was off defaults cleanly to whitelist mode
                                    if (!enabled && next.isNotEmpty()) {
                                        enabled = true
                                        whitelist = true
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(40.dp)) {
                                if (iconBitmap != null) {
                                    Image(
                                        bitmap = iconBitmap!!,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (checked) cs.primary else cs.surfaceContainerHigh),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = app.label.take(1).uppercase(),
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                            color = if (checked) cs.onPrimary else cs.onSurfaceVariant
                                        )
                                    }
                                }
                                if (isClone) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(cs.primary),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Rounded.ContentCopy,
                                            contentDescription = "分身",
                                            tint = cs.onPrimary,
                                            modifier = Modifier.size(9.dp)
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = fg,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isClone) {
                                        Spacer(Modifier.width(6.dp))
                                        TonalBadge(
                                            app.userLabel.ifBlank { "用户 ${app.userId}" },
                                            cs.tertiaryContainer,
                                            cs.onTertiaryContainer
                                        )
                                    }
                                }
                                Text(
                                    text = "${app.pkg} · UID ${app.uid}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = if (checked) fg.copy(alpha = 0.78f) else cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(if (checked) cs.primary else cs.surfaceContainerHighest),
                                contentAlignment = Alignment.Center
                            ) {
                                if (checked) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = cs.onPrimary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PerAppModeSelector(
    enabled: Boolean,
    whitelist: Boolean,
    onSelect: (enabled: Boolean, whitelist: Boolean) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val activeIdx = when {
        !enabled -> 2
        whitelist -> 0
        else -> 1
    }
    val options = remember {
        listOf(
            Triple("仅选中走代理", true, true),
            Triple("仅选中直连", true, false),
            Triple("全部应用", false, false)
        )
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = cs.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            options.forEachIndexed { idx, (label, nextEn, nextWl) ->
                val selected = idx == activeIdx
                val bg by animateColorAsState(
                    targetValue = if (selected) cs.primary else Color.Transparent,
                    animationSpec = ExpressiveMotion.fastEffects(),
                    label = "perAppBg$idx"
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) cs.onPrimary else cs.onSurfaceVariant,
                    animationSpec = ExpressiveMotion.fastEffects(),
                    label = "perAppFg$idx"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(bg)
                        .clickable { onSelect(nextEn, nextWl) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = fg,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
