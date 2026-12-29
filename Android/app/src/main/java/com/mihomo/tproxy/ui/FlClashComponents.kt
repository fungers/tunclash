package com.mihomo.tproxy.ui

import android.graphics.BlurMaskFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.circle
import androidx.graphics.shapes.star
import androidx.graphics.shapes.toPath
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Corner radii matching FlClash `DashboardCorner` and `OutboundModeCard`.
 */
object FlClashCorner {
    val Card: Dp = 34.dp
    val Block: Dp = 22.dp
    val ConnectedOuter: Dp = 26.dp
    val ConnectedInner: Dp = 12.dp
}

/**
 * Shadow presets mirroring FlClash `DashboardShadows` and `prism_ui` `dockShadows`.
 */
enum class FlClashShadowStyle {
    E1,
    E2,
    DOCK,
    MARK
}

internal data class ShadowLayer(
    val alpha: Int,
    val offsetY: Dp,
    val blurSigma: Dp,
    val spread: Dp = 0.dp
)

private val E1LightLayers = listOf(
    ShadowLayer(0x0D, 0.5.dp, 0.8.dp, 0.dp),
    ShadowLayer(0x0A, 2.dp, 3.dp, 0.dp),
    ShadowLayer(0x17, 12.dp, 15.dp, (-6).dp)
)

private val E1DarkLayers = listOf(
    ShadowLayer(0x80, 1.dp, 1.dp, 0.dp),
    ShadowLayer(0x8C, 10.dp, 13.dp, (-6).dp)
)

private val E2LightLayers = listOf(
    ShadowLayer(0x0F, 1.dp, 2.dp, 0.dp),
    ShadowLayer(0x14, 10.dp, 12.dp, 0.dp),
    ShadowLayer(0x38, 32.dp, 32.dp, (-12).dp)
)

private val E2DarkLayers = listOf(
    ShadowLayer(0x80, 2.dp, 3.dp, 0.dp),
    ShadowLayer(0xB3, 32.dp, 32.dp, (-12).dp)
)

private val DockLightLayers = listOf(
    ShadowLayer(0x14, 8.dp, 16.dp, 0.dp),
    ShadowLayer(0x0A, 1.dp, 2.dp, 0.dp)
)

private val DockDarkLayers = listOf(
    ShadowLayer(0x38, 8.dp, 16.dp, 0.dp),
    ShadowLayer(0x1C, 1.dp, 2.dp, 0.dp)
)

internal val MarkLightLayers = listOf(
    ShadowLayer(0x14, 1.dp, 1.dp, 0.dp),
    ShadowLayer(0x24, 4.dp, 5.dp, 0.dp)
)

internal val MarkDarkLayers = listOf(
    ShadowLayer(0x36, 1.dp, 1.dp, 0.dp),
    ShadowLayer(0x5C, 4.dp, 5.dp, 0.dp)
)

private fun layersFor(style: FlClashShadowStyle, isDark: Boolean): List<ShadowLayer> = when (style) {
    FlClashShadowStyle.E1 -> if (isDark) E1DarkLayers else E1LightLayers
    FlClashShadowStyle.E2 -> if (isDark) E2DarkLayers else E2LightLayers
    FlClashShadowStyle.DOCK -> if (isDark) DockDarkLayers else DockLightLayers
    FlClashShadowStyle.MARK -> if (isDark) MarkDarkLayers else MarkLightLayers
}

/**
 * Multi-layer diffused soft drop shadows converted from FlClash CSS shadow specs.
 */
fun Modifier.flClashShadow(
    cornerRadius: Dp,
    style: FlClashShadowStyle = FlClashShadowStyle.E1,
    isDark: Boolean? = null
): Modifier = composed {
    val dark = isDark ?: LocalFlClashColors.current.isDark
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val layers = remember(style, dark) { layersFor(style, dark) }
    drawBehind {
        val native = drawContext.canvas.nativeCanvas
        val baseRadius = cornerRadius.toPx()
        for (layer in layers) {
            val spreadPx = layer.spread.toPx()
            val yPx = layer.offsetY.toPx()
            val sigmaPx = layer.blurSigma.toPx()
            val left = -spreadPx
            val top = -spreadPx + yPx
            val right = size.width + spreadPx
            val bottom = size.height + spreadPx + yPx
            if (right <= left || bottom <= top) continue
            val r = (baseRadius + spreadPx).coerceAtLeast(0f)
            paint.color = (layer.alpha shl 24)
            paint.maskFilter = if (sigmaPx > 0.5f) {
                runCatching { BlurMaskFilter(sigmaPx, BlurMaskFilter.Blur.NORMAL) }.getOrNull()
            } else {
                null
            }
            runCatching {
                native.drawRoundRect(left, top, right, bottom, r, r, paint)
            }
        }
        paint.maskFilter = null
    }
}

/**
 * Draws a soft circular shadow that lifts dynamically (used by the 3D flipping flag globe).
 */
internal fun android.graphics.Canvas.drawMarkCircleShadow(
    cx: Float,
    cy: Float,
    radius: Float,
    isDark: Boolean,
    density: Float,
    lit: Float,
    scale: Float,
    paint: Paint
) {
    val layers = if (isDark) MarkDarkLayers else MarkLightLayers
    for (i in layers.indices) {
        val layer = layers[i]
        val raised = if (i == layers.lastIndex) lit else 0f
        val alpha = (layer.alpha * (1f + raised / 4f)).toInt().coerceIn(0, 255)
        val yPx = (layer.offsetY.value + 5f * raised) * density * scale
        val sigmaPx = (layer.blurSigma.value + raised * 4f) * density
        paint.color = (alpha shl 24)
        paint.maskFilter = if (sigmaPx > 0.5f) {
            runCatching { BlurMaskFilter(sigmaPx, BlurMaskFilter.Blur.NORMAL) }.getOrNull()
        } else {
            null
        }
        runCatching {
            drawCircle(cx, cy + yPx, radius * scale, paint)
        }
    }
    paint.maskFilter = null
}

/**
 * Elastic press swell mirroring `prism_ui` `ElasticPress` (swells gently on touch and springs back).
 */
fun Modifier.flClashElasticPress(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 1.06f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.593f, stiffness = 311f),
        label = "elasticPress"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Exact M3 Expressive shapes ported from `prism_ui/lib/shapes/material_shapes.dart`.
 */
object FlClashShapes {
    private val cornerRound50 = CornerRounding(radius = 0.5f)

    val circle: RoundedPolygon by lazy {
        RoundedPolygon.circle(
            numVertices = 10,
            radius = 0.5f,
            centerX = 0.5f,
            centerY = 0.5f
        ).normalized()
    }

    val cookie6Sided: RoundedPolygon by lazy {
        customCookie6().normalized()
    }

    val cookie9Sided: RoundedPolygon by lazy {
        RoundedPolygon.star(
            numVerticesPerRadius = 9,
            innerRadius = 0.8f,
            rounding = cornerRound50
        ).transformed(rotateNeg90()).normalized()
    }

    val cookie12Sided: RoundedPolygon by lazy {
        RoundedPolygon.star(
            numVerticesPerRadius = 12,
            innerRadius = 0.8f,
            rounding = cornerRound50
        ).transformed(rotateNeg90()).normalized()
    }

    val glowMorph: Morph by lazy { Morph(circle, cookie6Sided) }
    val startMorph: Morph by lazy { Morph(circle, cookie9Sided) }

    private fun rotateNeg90(): (Float, Float) -> androidx.graphics.shapes.TransformResult {
        val angle = -90.0 * PI / 180.0
        val c = cos(angle).toFloat()
        val s = sin(angle).toFloat()
        return { x, y ->
            androidx.graphics.shapes.TransformResult(c * x - s * y, s * x + c * y)
        }
    }

    private fun customCookie6(): RoundedPolygon {
        val cx = 0.5f
        val cy = 0.5f
        val basePoints = listOf(
            Triple(0.723f, 0.884f, CornerRounding(radius = 0.394f)),
            Triple(0.5f, 1.099f, CornerRounding(radius = 0.398f))
        )
        val reps = 6
        val vertices = FloatArray(reps * basePoints.size * 2)
        val rounding = ArrayList<CornerRounding>(reps * basePoints.size)
        var outIdx = 0
        for (i in 0 until reps) {
            val angle = (i * 360.0 / reps) * PI / 180.0
            val c = cos(angle).toFloat()
            val s = sin(angle).toFloat()
            for ((px, py, r) in basePoints) {
                val dx = px - cx
                val dy = py - cy
                vertices[outIdx * 2] = cx + dx * c - dy * s
                vertices[outIdx * 2 + 1] = cy + dx * s + dy * c
                rounding.add(r)
                outIdx++
            }
        }
        return RoundedPolygon(
            vertices = vertices,
            perVertexRounding = rounding,
            centerX = cx,
            centerY = cy
        )
    }
}

/**
 * Large rounded FlClash dashboard card (34dp corners + multi-layer E1 shadow).
 */
@Composable
fun FlClashDashboardCard(
    modifier: Modifier = Modifier,
    containerColor: Color = LocalFlClashColors.current.card,
    cornerRadius: Dp = FlClashCorner.Card,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
    onClick: (() -> Unit)? = null,
    backgroundContent: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = LocalFlClashColors.current.isDark
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val interaction = remember { MutableInteractionSource() }
    val scaleModifier = if (onClick != null) {
        Modifier.expressivePressScale(interaction, pressedScale = 0.982f)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(scaleModifier)
            .flClashShadow(cornerRadius = cornerRadius, style = FlClashShadowStyle.E1, isDark = isDark)
            .clip(shape)
            .background(containerColor)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = ripple(),
                        onClick = onClick
                    )
                } else {
                    Modifier
                }
            )
    ) {
        if (backgroundContent != null) {
            backgroundContent()
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content
        )
    }
}

private val GlowCurve = CubicBezierEasing(0.2f, 0.9f, 0.3f, 1f)
private val BloomCurve = CubicBezierEasing(0.3f, 1.25f, 0.5f, 1f)

/**
 * FlClash Bloom status backdrop: radial-gradient disc that morphs into a rotated 6-lobed cookie
 * behind the start button when the proxy turns on.
 */
@Composable
fun FlClashGlowBackdrop(
    running: Boolean,
    centerFromEnd: Dp,
    buttonSize: Dp,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val isDark = LocalFlClashColors.current.isDark
    val time = remember { Animatable(if (running) 1f else 0f) }

    LaunchedEffect(running) {
        time.animateTo(
            targetValue = if (running) 1f else 0f,
            animationSpec = tween(
                durationMillis = if (running) 700 else 420,
                easing = LinearEasing
            )
        )
    }

    val androidPath = remember { AndroidPath() }
    val matrix = remember { Matrix() }

    Canvas(modifier = modifier.fillMaxSize()) {
        val t = time.value
        val tint = (t * 700f / 450f).coerceIn(0f, 1f)
        val open = GlowCurve.transform(t)
        val strength = if (isDark) 1.4f else 1f
        val rest = buttonSize.toPx() * 0.92f + 16.dp.toPx()
        val extent = lerp(rest, 1.4f * size.height, open).coerceAtLeast(1f)
        val cx = size.width - centerFromEnd.toPx() + (-0.064f * size.height * open)
        val cy = size.height / 2f
        val angleDeg = lerp(-88f, -28f, open)

        androidPath.reset()
        FlClashShapes.glowMorph.toPath(open.coerceIn(0f, 1f), androidPath)
        matrix.reset()
        matrix.postTranslate(-0.5f, -0.5f)
        matrix.postScale(extent, extent)
        matrix.postRotate(angleDeg)
        matrix.postTranslate(cx, cy)
        androidPath.transform(matrix)

        val centerAlpha = (strength * lerp(0.20f, 0.16f, tint)).coerceIn(0f, 1f)
        val edgeAlpha = (strength * lerp(0.10f, 0.03f, tint)).coerceIn(0f, 1f)
        val brush = Brush.radialGradient(
            colors = listOf(
                cs.primary.copy(alpha = centerAlpha),
                cs.primary.copy(alpha = edgeAlpha)
            ),
            center = Offset(cx, cy),
            radius = extent * 0.5f
        )
        drawPath(path = androidPath.asComposePath(), brush = brush)
    }
}

private const val BLOOM_SPAN_MS = 500f
private const val BLOOM_DISC_DELAY_MS = 40f
private const val BLOOM_TOTAL_MS = 540f
private const val BLOOM_CLOSE_MS = 420

private fun bloomLayerAt(time: Float, delayMs: Float = 0f): Float {
    val elapsed = ((time * BLOOM_TOTAL_MS) - delayMs) / BLOOM_SPAN_MS
    return BloomCurve.transform(elapsed.coerceIn(0f, 1f))
}

/**
 * FlClash Bloom start toggle button:
 * Off: primary circle with white power glyph.
 * On: morphs into a rotating 9-lobed cookie while an inner card-colored disc blooms out behind
 * a primary-tinted power glyph.
 */
@Composable
fun FlClashBloomStartToggle(
    running: Boolean,
    paused: Boolean,
    busy: Boolean,
    size: Dp = 90.dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val cardColor = LocalFlClashColors.current.card
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val time = remember { Animatable(if (running) 1f else 0f) }

    LaunchedEffect(running) {
        time.animateTo(
            targetValue = if (running) 1f else 0f,
            animationSpec = tween(
                durationMillis = if (running) BLOOM_TOTAL_MS.toInt() else BLOOM_CLOSE_MS,
                easing = LinearEasing
            )
        )
    }

    val androidPath = remember { AndroidPath() }
    val matrix = remember { Matrix() }
    val shadowPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x29000000
        }
    }

    val t = time.value
    val cookie = bloomLayerAt(t, 0f)
    val disc = bloomLayerAt(t, BLOOM_DISC_DELAY_MS)
    val glyphTint = lerp(cs.onPrimary, cs.primary, (disc / 0.6f).coerceIn(0f, 1f))
    val primaryFill = if (paused && !running) cs.primary.copy(alpha = 0.86f) else cs.primary

    Box(
        modifier = modifier
            .size(size)
            .flClashElasticPress(interactionSource = interaction, pressedScale = 1.07f)
            .semantics {
                role = Role.Button
                contentDescription = if (running) "关闭代理" else "开启代理"
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = !busy,
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val cx = w / 2f
            val cy = this.size.height / 2f

            // Outer morphing circle -> 9-lobed cookie
            val extent = w * lerp(0.92f, 1.10f, cookie)
            val turnDeg = cookie * (360f / 9f)
            androidPath.reset()
            FlClashShapes.startMorph.toPath(cookie.coerceIn(0f, 1f), androidPath)
            matrix.reset()
            matrix.postTranslate(-0.5f, -0.5f)
            matrix.postScale(extent, extent)
            matrix.postRotate(turnDeg)
            matrix.postTranslate(cx, cy)
            androidPath.transform(matrix)

            // Soft primary drop shadow under cookie when running
            if (cookie > 0.05f) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = cs.primary.copy(alpha = 0.24f * cookie.coerceIn(0f, 1f)).toArgb()
                    maskFilter = runCatching {
                        BlurMaskFilter(6.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
                    }.getOrNull()
                }
                val native = drawContext.canvas.nativeCanvas
                native.save()
                native.translate(0f, 4.dp.toPx())
                runCatching { native.drawPath(androidPath, p) }
                native.restore()
            }

            drawPath(path = androidPath.asComposePath(), color = primaryFill)

            // Inner card-colored blooming disc with subtle lift shadow
            if (disc > 0.005f) {
                val discRadius = (w * 0.66f / 2f) * disc
                val shadowOffsetY = 2.dp.toPx() * disc
                shadowPaint.color = 0x29000000
                shadowPaint.maskFilter = runCatching {
                    BlurMaskFilter(3.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
                }.getOrNull()
                runCatching {
                    drawContext.canvas.nativeCanvas.drawCircle(
                        cx,
                        cy + shadowOffsetY,
                        discRadius,
                        shadowPaint
                    )
                }
                shadowPaint.maskFilter = null
                drawCircle(
                    color = cardColor,
                    radius = discRadius,
                    center = Offset(cx, cy)
                )
            }
        }

        if (busy) {
            ExpressiveLoadingIndicator(
                modifier = Modifier.size(size * 0.28f),
                color = glyphTint
            )
        } else {
            Icon(
                imageVector = if (paused) Icons.Rounded.WifiOff else Icons.Rounded.PowerSettingsNew,
                contentDescription = null,
                tint = glyphTint,
                modifier = Modifier.size(size * 0.28f)
            )
        }
    }
}

/**
 * 1:1 port of `prism_ui` `ActivityIndicator`: a clean hollow stretching arc over a faint circular
 * track (`liveArea = 20 / 24`, 3200ms loop, 3 turns, 2 stretches).
 */
@Composable
fun FlClashActivityIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    strokeWidth: Dp? = null
) {
    val infinite = rememberInfiniteTransition(label = "flClashActivity")
    val progress by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "flClashActivityPhase"
    )
    Canvas(modifier = modifier.size(size)) {
        val side = this.size.minDimension
        val sw = strokeWidth?.toPx()
            ?: (side / 9f).coerceIn(1.5.dp.toPx(), 3.6.dp.toPx())
        val radius = (side * (20f / 24f) - sw) / 2f
        if (radius <= 0f) return@Canvas
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        drawCircle(
            color = color.copy(alpha = color.alpha * 0.20f),
            radius = radius,
            center = center,
            style = Stroke(width = sw)
        )
        val stretch = 0.5f - 0.5f * cos(progress * 2f * 2f * PI.toFloat())
        val startDeg = (progress * 3f + 0.14f * stretch) * 360f
        val sweepDeg = lerp(0.10f, 0.62f, stretch) * 360f
        drawArc(
            color = color,
            startAngle = startDeg,
            sweepAngle = sweepDeg,
            useCenter = false,
            topLeft = Offset(center.x - radius, center.y - radius),
            size = Size(radius * 2f, radius * 2f),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
    }
}

/**
 * 1:1 port of `prism_ui` `SkeletonPill`: a calm breathing rounded pill (or circle when
 * `width == height`) used as a placeholder while initial IP info is being fetched.
 */
@Composable
fun FlClashSkeletonPill(
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
    color: Color = LocalFlClashColors.current.inset
) {
    val infinite = rememberInfiniteTransition(label = "flClashSkeleton")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "flClashSkeletonPulse"
    )
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .graphicsLayer {
                alpha = 0.75f + 0.25f * cos(2f * PI.toFloat() * phase)
            }
            .clip(CircleShape)
            .background(color)
    )
}

/**
 * 1:1 port of `prism_ui` `SkeletonText`: reserves [lineHeight] vertically and centers a
 * [FlClashSkeletonPill] so layout height never jumps when real text arrives.
 */
@Composable
fun FlClashSkeletonText(
    width: Dp,
    height: Dp = 16.dp,
    lineHeight: Dp = height + 4.dp,
    modifier: Modifier = Modifier,
    color: Color = LocalFlClashColors.current.inset
) {
    Box(
        modifier = modifier.height(lineHeight),
        contentAlignment = Alignment.CenterStart
    ) {
        FlClashSkeletonPill(width = width, height = height, color = color)
    }
}
