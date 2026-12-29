package com.mihomo.tproxy

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.WifiProtectedSetup
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mihomo.tproxy.model.CoreUiState
import com.mihomo.tproxy.model.TrafficSample
import com.mihomo.tproxy.model.TrafficUiState
import com.mihomo.tproxy.ui.DelayBadge
import com.mihomo.tproxy.ui.ExpressiveModeBar
import com.mihomo.tproxy.ui.FlClashBloomStartToggle
import com.mihomo.tproxy.ui.FlClashCorner
import com.mihomo.tproxy.ui.FlClashDashboardCard
import com.mihomo.tproxy.ui.FlClashFlagGlobeBadge
import com.mihomo.tproxy.ui.FlClashGlowBackdrop
import com.mihomo.tproxy.ui.FlClashSkeletonPill
import com.mihomo.tproxy.ui.FlClashSkeletonText
import com.mihomo.tproxy.ui.GlobeMotion
import com.mihomo.tproxy.ui.LocalFlClashColors
import com.mihomo.tproxy.ui.LocalStatusColors
import com.mihomo.tproxy.ui.RegionAvatar
import com.mihomo.tproxy.ui.StatusPill
import com.mihomo.tproxy.ui.TonalBadge
import com.mihomo.tproxy.ui.TrafficSparklineCard
import com.mihomo.tproxy.ui.TunClashTheme
import com.mihomo.tproxy.ui.regionCodeOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExpressiveUiTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun expressiveHeroModeBarAndSparklineRenderAndHandleClicks() {
        var selectedMode = "rule"
        var selectedTab = 0

        rule.setContent {
            TunClashTheme(darkTheme = true, dynamicColor = false) {
                Column {
                    StatusPill(CoreUiState(ready = true, rootOk = true, coreRunning = true, mode = "rule"))
                    ExpressiveModeBar(
                        selectedMode = selectedMode,
                        paused = false,
                        onSelect = { selectedMode = it }
                    )
                    TrafficSparklineCard(
                        traffic = TrafficUiState(
                            upSpeed = 51200,
                            downSpeed = 1048576,
                            upTotal = 2048000,
                            downTotal = 104857600,
                            history = List(12) { i -> TrafficSample(up = i * 4096L, down = i * 65536L) }
                        ),
                        coreRunning = true,
                        onResetTotals = {},
                        connectionsCount = 18,
                        memoryBytes = 25_165_824L,
                        onOpenConnections = {}
                    )
                    ExpressiveNavBar(tab = selectedTab, onSelect = { selectedTab = it })
                }
            }
        }

        rule.onNodeWithText("运行中").assertIsDisplayed()

        rule.onNodeWithText("直连").assertIsDisplayed().performClick()
        assertEquals("direct", selectedMode)

        rule.onNodeWithText("节点").assertIsDisplayed().performClick()
        assertEquals(1, selectedTab)

        rule.onNodeWithText("活跃连接 18").assertIsDisplayed()
    }

    @Test
    fun lightThemePausedStateRendersCleanly() {
        rule.setContent {
            TunClashTheme(darkTheme = false, dynamicColor = false) {
                StatusPill(CoreUiState(ready = true, rootOk = true, coreRunning = true, paused = true, mode = "direct"))
            }
        }
        rule.onNodeWithText("已暂停").assertIsDisplayed()
    }

    @Test
    fun globeMotionStartsAtZeroAndConverges() {
        assertEquals(0f, GlobeMotion.turn(0f), 0.001f)
        assertEquals(0f, GlobeMotion.swell(0f), 0.001f)
        val endSec = GlobeMotion.DURATION_MS / 1000f
        assertTrue("turn should settle near 1", kotlin.math.abs(GlobeMotion.turn(endSec) - 1f) < 0.05f)
        assertTrue("swell should settle near 0", kotlin.math.abs(GlobeMotion.swell(endSec)) < 0.08f)
    }

    @Test
    fun bloomStartToggleAndFlagGlobeHandleStateChanges() {
        var running by mutableStateOf(false)
        var country by mutableStateOf("CN")

        rule.setContent {
            TunClashTheme(darkTheme = false, dynamicColor = false) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FlClashFlagGlobeBadge(
                        code = country,
                        size = 46.dp,
                        loading = false,
                        active = running,
                        onClick = { country = if (country == "CN") "JP" else "CN" }
                    )
                    FlClashBloomStartToggle(
                        running = running,
                        paused = false,
                        busy = false,
                        size = 90.dp,
                        onClick = { running = !running }
                    )
                }
            }
        }

        rule.onNodeWithContentDescription("开启代理").assertIsDisplayed().performClick()
        assertTrue(running)
        rule.onNodeWithContentDescription("关闭代理").assertIsDisplayed()

        rule.onNodeWithContentDescription("刷新出口 IP").assertIsDisplayed().performClick()
        assertEquals("JP", country)
        rule.waitForIdle()
    }

    @Test
    fun flagGlobeLoadingStatesRenderCleanly() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            TunClashTheme(darkTheme = false, dynamicColor = false) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FlClashFlagGlobeBadge(code = "", size = 46.dp, loading = true, active = false)
                    FlClashFlagGlobeBadge(code = "JP", size = 46.dp, loading = true, active = true)
                    FlClashFlagGlobeBadge(code = "", size = 46.dp, loading = false, failed = true, active = false)
                }
            }
        }
        rule.mainClock.advanceTimeBy(450)
        rule.runOnIdle {}
    }

    @Test
    fun renderIpLoadingStatesWhenEnabled() {
        val outDir = System.getenv("TUNCLASH_DUMP_PREVIEWS")?.takeIf { it.isNotBlank() } ?: return
        File(outDir).mkdirs()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            TunClashTheme(darkTheme = false, dynamicColor = false) {
                val cs = MaterialTheme.colorScheme
                val fl = LocalFlClashColors.current
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(fl.page)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text("IP 加载状态对比（FlClash 风格）", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)

                    // 1. 首次加载：呼吸骨架圆 + 骨架文字（无蓝色四叶草遮盖）
                    IpStatePreviewCard(label = "1. 首次加载（骨架占位）") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FlClashFlagGlobeBadge(code = "", size = 46.dp, loading = true, active = false)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                FlClashSkeletonText(width = 136.dp, height = 18.dp, lineHeight = 23.dp)
                                Spacer(Modifier.height(5.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TonalBadge("代理出口", cs.primaryContainer, cs.onPrimaryContainer)
                                    FlClashSkeletonPill(width = 62.dp, height = 22.dp)
                                }
                            }
                        }
                    }

                    // 2. 已有国旗刷新中：清晰国旗 + 外圈空心细弧环
                    IpStatePreviewCard(label = "2. 刷新中（外圈空心细环）") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FlClashFlagGlobeBadge(code = "JP", size = 46.dp, loading = true, active = true)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "103.84.216.18",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 18.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum"
                                    ),
                                    color = cs.onSurface
                                )
                                Spacer(Modifier.height(5.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TonalBadge("代理出口", cs.primaryContainer, cs.onPrimaryContainer)
                                    TonalBadge("日本 · Tokyo", fl.block, cs.onSurfaceVariant)
                                }
                            }
                        }
                    }

                    // 3. 极速 IP 先出，富信息后台补齐
                    IpStatePreviewCard(label = "3. 极速出 IP（信息补齐中）") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FlClashFlagGlobeBadge(code = "JP", size = 46.dp, loading = false, active = true)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "104.28.1.2",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 18.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum"
                                    ),
                                    color = cs.onSurface
                                )
                                Spacer(Modifier.height(5.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TonalBadge("代理出口", cs.primaryContainer, cs.onPrimaryContainer)
                                    FlClashSkeletonPill(width = 56.dp, height = 22.dp)
                                }
                            }
                        }
                    }

                    // 4. 加载失败：干净地球图标 + 错误提示
                    IpStatePreviewCard(label = "4. 获取失败（点击重试）") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FlClashFlagGlobeBadge(code = "", size = 46.dp, loading = false, failed = true, active = false)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "IP 获取失败",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 18.5.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = cs.error
                                )
                                Spacer(Modifier.height(5.dp))
                                Text("点击左侧图标重试", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(620)
        rule.runOnUiThread {
            val view: View = rule.activity.window.decorView.rootView
            val bmp = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            view.draw(canvas)
            FileOutputStream(File(outDir, "ip_loading_states.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Composable
    private fun IpStatePreviewCard(label: String, content: @Composable () -> Unit) {
        val cs = MaterialTheme.colorScheme
        FlClashDashboardCard(
            cornerRadius = FlClashCorner.Card,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                content()
            }
        }
    }

    @Test
    fun regionCodeMapsCommonAirportNames() {
        assertEquals("HK", regionCodeOf("🇭🇰 香港 01"))
        assertEquals("JP", regionCodeOf("Tokyo JP 02"))
        assertEquals("SG", regionCodeOf("狮城高速"))
        assertEquals("US", regionCodeOf("洛杉矶 GIA"))
        assertEquals("US", regionCodeOf("🇺🇸美·盐湖城|专线-DS1"))
        assertEquals("AUTO", regionCodeOf("♻️ 自动选择"))
    }

    @Test
    fun renderHomePreviewSnapshotsWhenEnabled() {
        val outDir = System.getenv("TUNCLASH_DUMP_PREVIEWS")?.takeIf { it.isNotBlank() } ?: return
        File(outDir).mkdirs()
        renderHomePreview(dark = true, outFile = File(outDir, "home_expressive_dark.png"))
    }

    @Test
    fun renderLightHomePreviewSnapshotWhenEnabled() {
        val outDir = System.getenv("TUNCLASH_DUMP_PREVIEWS")?.takeIf { it.isNotBlank() } ?: return
        File(outDir).mkdirs()
        renderHomePreview(dark = false, outFile = File(outDir, "home_expressive_light.png"))
    }

    @Test
    fun renderIconShowcaseWhenEnabled() {
        val outDir = System.getenv("TUNCLASH_DUMP_PREVIEWS")?.takeIf { it.isNotBlank() } ?: return
        File(outDir).mkdirs()
        val ctx = rule.activity
        val bg = ctx.getDrawable(R.drawable.ic_launcher_background)!!
        val fg = ctx.getDrawable(R.drawable.ic_launcher_foreground)!!
        val mono = ctx.getDrawable(R.drawable.ic_launcher_monochrome)!!
        val tile = ctx.getDrawable(R.drawable.ic_tile)!!

        // Compose a crisp 960x360 showcase: Squircle | Circle | Material You Themed | QuickTile
        val sheet = Bitmap.createBitmap(960, 360, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(0xFFF2F5F3.toInt())

        fun drawAdaptive(cx: Float, cy: Float, size: Float, cornerRadius: Float) {
            // Adaptive icons display the center 72/108 (2/3) of the 108dp canvas
            val full = (size * 1.5f).toInt()
            val iconBmp = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888)
            val ic = Canvas(iconBmp)
            bg.setBounds(0, 0, full, full); bg.draw(ic)
            fg.setBounds(0, 0, full, full); fg.draw(ic)

            val save = c.save()
            val left = cx - size / 2f
            val top = cy - size / 2f
            val clipPath = android.graphics.Path().apply {
                addRoundRect(left, top, left + size, top + size, cornerRadius, cornerRadius, android.graphics.Path.Direction.CW)
            }
            c.clipPath(clipPath)
            val crop = (full - size) / 2f
            c.drawBitmap(iconBmp, left - crop, top - crop, null)
            c.restoreToCount(save)
        }

        // 1. HyperOS / Xiaomi Squircle
        drawAdaptive(140f, 180f, 200f, 48f)
        // 2. Android Circle
        drawAdaptive(380f, 180f, 200f, 100f)

        // 3. Material You Themed Monochrome Icon
        run {
            val size = 200f
            val full = (size * 1.5f).toInt()
            val monoBmp = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888)
            val mc = Canvas(monoBmp)
            mc.drawColor(0xFFCDE9DF.toInt())
            val tinted = mono.mutate()
            tinted.setTint(0xFF0E4F40.toInt())
            tinted.setBounds(0, 0, full, full); tinted.draw(mc)
            val save = c.save()
            val left = 620f - size / 2f
            val top = 180f - size / 2f
            val clipPath = android.graphics.Path().apply {
                addRoundRect(left, top, left + size, top + size, 48f, 48f, android.graphics.Path.Direction.CW)
            }
            c.clipPath(clipPath)
            val crop = (full - size) / 2f
            c.drawBitmap(monoBmp, left - crop, top - crop, null)
            c.restoreToCount(save)
        }

        // 4. Quick Settings Tile (dark pill + 24dp vector)
        run {
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF142923.toInt()
            }
            c.drawRoundRect(755f, 115f, 925f, 245f, 42f, 42f, paint)
            val tMut = tile.mutate()
            tMut.setTint(0xFFA6F2DC.toInt())
            tMut.setBounds(804, 144, 876, 216)
            tMut.draw(c)
        }

        FileOutputStream(File(outDir, "icon_showcase.png")).use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun renderHomePreview(dark: Boolean, outFile: File) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            TunClashTheme(darkTheme = dark, dynamicColor = false) {
                HomePreviewCanvas(showFloatingBanner = !dark)
            }
        }
        rule.mainClock.advanceTimeBy(1200)
        rule.runOnUiThread {
            val view: View = rule.activity.window.decorView.rootView
            val bmp = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            view.draw(canvas)
            FileOutputStream(outFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Composable
    private fun HomePreviewCanvas(showFloatingBanner: Boolean = false) {
        val cs = MaterialTheme.colorScheme
        val fl = LocalFlClashColors.current
        val status = LocalStatusColors.current
        Box(
            Modifier
                .fillMaxSize()
                .background(fl.page)
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
            ) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "FhClash",
                        style = MaterialTheme.typography.headlineMedium,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    StatusPill(CoreUiState(ready = true, rootOk = true, coreRunning = true, mode = "rule"))
                    Spacer(Modifier.width(8.dp))
                    FilledTonalIconButton(onClick = {}, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Rounded.Terminal, null, modifier = Modifier.size(19.dp))
                    }
                }
                Spacer(Modifier.height(14.dp))

                // FlClash StatusCard (Bloom) preview
                val btnSize = 90.dp
                val endPad = 16.dp
                FlClashDashboardCard(
                    cornerRadius = FlClashCorner.Card,
                    contentPadding = PaddingValues(0.dp),
                    backgroundContent = {
                        FlClashGlowBackdrop(
                            running = true,
                            centerFromEnd = endPad + btnSize / 2f,
                            buttonSize = btnSize,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, top = 18.dp, bottom = 18.dp, end = endPad),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.MonitorHeart, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("状态", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                                Spacer(Modifier.width(8.dp))
                                Row(
                                    Modifier
                                        .clip(CircleShape)
                                        .background(status.okContainer)
                                        .padding(horizontal = 10.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(status.ok))
                                    Spacer(Modifier.width(5.dp))
                                    Text("运行中", style = MaterialTheme.typography.labelSmall, color = status.onOkContainer)
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                FlClashFlagGlobeBadge(
                                    code = "JP",
                                    size = 46.dp,
                                    loading = false,
                                    active = true
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "103.84.216.18",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontSize = 18.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFeatureSettings = "tnum"
                                        ),
                                        color = cs.onSurface
                                    )
                                    Spacer(Modifier.height(5.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TonalBadge("代理出口", cs.primaryContainer, cs.onPrimaryContainer)
                                        TonalBadge("日本 · 东京", fl.block, cs.onSurfaceVariant)
                                    }
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                Column {
                                    Text("运行时长", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        "01:24:08",
                                        style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                                        color = cs.onSurface
                                    )
                                }
                                Column {
                                    Text("组织", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                                    Spacer(Modifier.height(2.dp))
                                    Text("SoftBank Corp.", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                                }
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        FlClashBloomStartToggle(
                            running = true,
                            paused = false,
                            busy = false,
                            size = btnSize,
                            onClick = {}
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Outbound mode card
                FlClashDashboardCard(
                    cornerRadius = FlClashCorner.Card,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Route, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(7.dp))
                            Text("出站", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f))
                            Row(
                                Modifier
                                    .clip(CircleShape)
                                    .background(fl.block)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Apps, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("全部应用", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                                Icon(Icons.Rounded.ChevronRight, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        ExpressiveModeBar(selectedMode = "rule", paused = false, onSelect = {})
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Active node card
                FlClashDashboardCard(
                    cornerRadius = FlClashCorner.Card,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 15.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        RegionAvatar(name = "JP 日本·软银 01", selected = true, circular = true, size = 42.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("当前节点", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                            Text("日本·双栈|软银3", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                            Text("雪山 Link · 87 个节点", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        DelayBadge(46)
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Rounded.ChevronRight, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                }

                Spacer(Modifier.height(14.dp))

                val curve = listOf(120, 260, 410, 380, 620, 940, 810, 1240, 1680, 1420, 1950, 2340, 2100, 1760, 2480, 2920, 2650, 2180, 2540, 3120)
                TrafficSparklineCard(
                    traffic = TrafficUiState(
                        upSpeed = 186 * 1024L,
                        downSpeed = 3120 * 1024L,
                        upTotal = 842L * 1024 * 1024,
                        downTotal = 6L * 1024 * 1024 * 1024,
                        history = curve.mapIndexed { idx, d -> TrafficSample(up = (d / 6L + idx * 8) * 1024L, down = d * 1024L) }
                    ),
                    coreRunning = true,
                    onResetTotals = {},
                    connectionsCount = 18,
                    memoryBytes = 25_165_824L,
                    onOpenConnections = {}
                )

                Spacer(Modifier.height(14.dp))

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {}, modifier = Modifier.weight(1f).height(44.dp), shape = RoundedCornerShape(18.dp)) {
                        Icon(Icons.Rounded.Speed, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("一键测速")
                    }
                    FilledTonalButton(onClick = {}, modifier = Modifier.weight(1f).height(44.dp), shape = RoundedCornerShape(18.dp)) {
                        Icon(Icons.Rounded.Public, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("平台检测")
                    }
                    FilledTonalIconButton(onClick = {}, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Rounded.ExpandMore, null)
                    }
                }
            }

            if (showFloatingBanner) Surface(
                shape = CircleShape,
                color = cs.inverseSurface,
                contentColor = cs.inverseOnSurface,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(top = 10.dp, start = 20.dp, end = 20.dp)
                    .height(40.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Rounded.WifiProtectedSetup, null, tint = cs.inversePrimary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("已切换至蜂窝网络 · 1.2s 重连", style = MaterialTheme.typography.labelMedium, color = cs.inverseOnSurface)
                }
            }

            Box(Modifier.align(Alignment.BottomCenter)) {
                ExpressiveNavBar(tab = 0, onSelect = {})
            }
        }
    }
}
