package com.reveila.aegin.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.imageResource
import reveila_suite.apps.aegin.generated.resources.Res
import reveila_suite.apps.aegin.generated.resources.app_icon

@Immutable
data class AeginColors(
    val isDark: Boolean,
    val bg: Color,
    val card: Color,
    val cardAlt: Color,
    val surfaceElevated: Color,
    val text: Color,
    val subText: Color,
    val mutedText: Color,
    val border: Color,
    val glassBorder: Color,
    val headerBg: Color,
    val tabBar: Color,
    val navBarBg: Color,
    val inputBg: Color,
    val primary: Color = Color(0xFF1289A3),
    val primaryEnd: Color = Color(0xFF1BA1BD),
    val onPrimary: Color = Color.White,
    val success: Color = Color(0xFF10B981),
    val accent: Color = Color(0xFF1698B5),
    val accentEnd: Color = Color(0xFF2BB6D4),
    val violet: Color = Color(0xFF8B5CF6),
    val warning: Color = Color(0xFFD4962A),
    val danger: Color = Color(0xFFD94B4B),
    val cyan: Color = Color(0xFF22A8C4)
) {
    val primaryGradient: Brush
        get() = Brush.linearGradient(listOf(primary, primaryEnd))

    val cloudGradient: Brush
        get() = Brush.linearGradient(listOf(accent, cyan))

    val museHeroGradient: Brush
        get() = Brush.linearGradient(
            listOf(
                primary,
                violet,
                accent,
                cyan
            )
        )

    val subtleSurfaceGradient: Brush
        get() = Brush.verticalGradient(listOf(card, tabBar))
}

val DarkAeginColors = AeginColors(
    isDark = true,
    bg = Color(0xFF070B12),
    card = Color(0xFF0F1624),
    cardAlt = Color(0xFF162033),
    surfaceElevated = Color(0xFF1E2B42),
    text = Color(0xFFF8FAFC),
    subText = Color(0xFF94A3B8),
    mutedText = Color(0xFF64748B),
    border = Color(0xFF1F2D45),
    glassBorder = Color(0x28FFFFFF),
    headerBg = Color(0xFF070B12),
    tabBar = Color(0xFF0C1220),
    navBarBg = Color(0xFF0A101B),
    inputBg = Color(0xFF0C1321)
)

val LightAeginColors = AeginColors(
    isDark = false,
    bg = Color(0xFFE8EEF5),
    card = Color(0xFFFFFFFF),
    cardAlt = Color(0xFFDCE5F0),
    surfaceElevated = Color(0xFFCBD6E4),
    text = Color(0xFF0B1220),
    subText = Color(0xFF334155),
    mutedText = Color(0xFF475569),
    border = Color(0xFF94A3B8),
    glassBorder = Color(0x5C0F172A),
    headerBg = Color(0xFFDAE3EF),
    tabBar = Color(0xFFD0DBE9),
    navBarBg = Color(0xFFDAE3EF),
    inputBg = Color(0xFFFFFFFF),
    primary = Color(0xFF0C6478),
    primaryEnd = Color(0xFF0E7C94),
    onPrimary = Color.White,
    success = Color(0xFF047857),
    accent = Color(0xFF0C6478),
    accentEnd = Color(0xFF0E7C94),
    violet = Color(0xFF6D28D9),
    warning = Color(0xFFB45309),
    danger = Color(0xFFB91C1C),
    cyan = Color(0xFF0C6478)
)

val LocalAeginColors = staticCompositionLocalOf { DarkAeginColors }

/**
 * Aegin robotic pup brand avatar across chat, Spaces, and Studio headers.
 * - When [isThinking] is true: lively trot bounce, head wiggle, and pulsing cyan/indigo aura.
 * - When idle with [animateIdle] enabled: calm slow breathing punctuated by periodic playful head tilts & hops.
 */
@Composable
fun AeginOrbAvatar(
    size: Dp = 36.dp,
    isLocalMode: Boolean = true,
    isThinking: Boolean = false,
    showStatusDot: Boolean = false,
    animateIdle: Boolean = true
) {
    val theme = LocalAeginColors.current

    // Only run continuous 60fps infinite transitions while actively thinking;
    // idle frames stay stationary between calm periodic gestures to avoid burning GPU/CPU.
    var activePhase = 0f
    var haloAlpha = 0f
    var haloSweepAngle = 0f
    if (isThinking) {
        val infiniteTransition = rememberInfiniteTransition(label = "aegin_pup_transition")
        activePhase = infiniteTransition.animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "active_phase"
        ).value
        haloAlpha = infiniteTransition.animateFloat(
            initialValue = 0.28f,
            targetValue = 0.65f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "halo_alpha"
        ).value
        haloSweepAngle = infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "halo_sweep"
        ).value
    }

    // Periodic playful movement while relaxing in idle state (zero redraws during wait)
    val idleTilt = remember { Animatable(0f) }
    val idleHop = remember { Animatable(0f) }

    LaunchedEffect(isThinking, animateIdle) {
        if (isThinking || !animateIdle) {
            idleTilt.snapTo(0f)
            idleHop.snapTo(0f)
            return@LaunchedEffect
        }
        while (true) {
            delay(5000L)
            launch {
                idleTilt.animateTo(-6f, tween(320, easing = FastOutSlowInEasing))
                delay(220L)
                idleTilt.animateTo(4f, tween(300, easing = FastOutSlowInEasing))
                idleTilt.animateTo(0f, tween(380, easing = FastOutSlowInEasing))
            }
            idleHop.animateTo(-2f, tween(170, easing = FastOutSlowInEasing))
            idleHop.animateTo(0f, tween(170, easing = FastOutSlowInEasing))
        }
    }

    val isCorporateLogo = LocalAeginTheme.current.isCorporateLogoMascot
    val isLowDpiDisplay = androidx.compose.ui.platform.LocalDensity.current.density < 2.0f
    val disableBitmapMotion = isCorporateLogo || isLowDpiDisplay
    val translationYDp: Float
    val rotationDeg: Float
    val scaleFactor: Float

    when {
        disableBitmapMotion -> {
            translationYDp = 0f
            rotationDeg = 0f
            scaleFactor = 1.0f
        }
        isThinking -> {
            // Brisk excited trot & ear/head wiggle
            val bounceRatio = 1f - kotlin.math.abs(activePhase)
            translationYDp = -3.2f * bounceRatio
            rotationDeg = activePhase * 5.5f
            scaleFactor = 0.90f + 0.05f * bounceRatio
        }
        animateIdle -> {
            // Calm periodic playful gesture without continuous redraws
            translationYDp = idleHop.value
            rotationDeg = idleTilt.value
            scaleFactor = 1.0f
        }
        else -> {
            translationYDp = 0f
            rotationDeg = 0f
            scaleFactor = 1.0f
        }
    }

    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(theme.card)
            .border(1.dp, theme.glassBorder, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (isThinking) {
            Canvas(modifier = Modifier.size(size)) {
                val radius = this.size.minDimension / 2f
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF07DBEC).copy(alpha = haloAlpha),
                            Color(0xFF6366F1).copy(alpha = haloAlpha * 0.35f),
                            Color.Transparent
                        ),
                        center = center,
                        radius = radius
                    ),
                    radius = radius,
                    center = center
                )
                drawArc(
                    color = Color(0xFF07DBEC).copy(alpha = 0.85f),
                    startAngle = haloSweepAngle,
                    sweepAngle = 110f,
                    useCenter = false,
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        val appIconBitmap = imageResource(Res.drawable.app_icon)
        Image(
            bitmap = appIconBitmap,
            contentDescription = "Aegin",
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.High,
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    translationY = translationYDp.dp.toPx()
                    rotationZ = rotationDeg
                    scaleX = scaleFactor
                    scaleY = scaleFactor
                }
        )

        if (showStatusDot) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size((size.value * 0.28f).dp.coerceAtLeast(8.dp))
                    .clip(CircleShape)
                    .background(if (isLocalMode) theme.success else theme.cyan)
                    .border(1.5.dp, theme.bg, CircleShape)
            )
        }
    }
}

enum class AeginIconType {
    CHAT,
    SPACES,
    SETTINGS,
    SEND,
    SPARKLES,
    VAULT,
    LOCK,
    KEY,
    SHIELD,
    PLUS,
    THREAD,
    SUN,
    MOON,
    BOLT,
    CHECK,
    CLOSE,
    MINIMIZE,
    MENU,
    BACK,
    DEVICE,
    SELF_HOSTED,
    CLOUD,
    FOLDERS_STACK,
    CLUSTER,
    CLUSTER_LEAD,
    MIC,
    FILE,
    SPEAKER,
    STOP,
    GLOBE,
    DOWNLOAD,
    CLIPBOARD,
    USER,
    ROBOT,
    HOURGLASS,
    PAUSE,
    PLAY,
    WARNING,
    INFO,
    SEARCH,
    EDIT,
    REFRESH,
    ARROW_UP,
    HAND,
    PAW,
    PULSE,
    FLASK,
    PALETTE,
    PLUG,
    LIGHTBULB,
    LINK,
    SKIP_NEXT,
    COPY
}

/**
 * Crisp geometric vector icons rasterized into a cached offscreen [ImageBitmap] via software
 * [CanvasDrawScope] so Aegin never relies on external icon fonts and avoids hardware-accelerated
 * Skia OpenGL/Vulkan stroked-path mask corruption on Android devices and emulators.
 */
@Composable
fun AeginVectorIcon(
    type: AeginIconType,
    tint: Color,
    size: Dp = 18.dp,
    strokeWidth: Dp = 1.8.dp
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val pxSize = with(density) { ceil(size.toPx()).toInt().coerceAtLeast(1) }
    val swPx = with(density) { strokeWidth.toPx() }

    val iconBitmap = remember(type, tint, pxSize, swPx, layoutDirection) {
        val bitmap = ImageBitmap(pxSize, pxSize, ImageBitmapConfig.Argb8888)
        val canvas = ComposeCanvas(bitmap)
        CanvasDrawScope().draw(
            density = density,
            layoutDirection = layoutDirection,
            canvas = canvas,
            size = Size(pxSize.toFloat(), pxSize.toFloat())
        ) {
            drawAeginVectorIcon(type = type, tint = tint, sw = swPx)
        }
        bitmap
    }

    Image(
        bitmap = iconBitmap,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.High,
        modifier = Modifier.size(size)
    )
}

private fun DrawScope.drawAeginVectorIcon(
    type: AeginIconType,
    tint: Color,
    sw: Float
) {
    val w = this.size.width
    val h = this.size.height
    val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (type) {
            AeginIconType.CHAT -> {
                val path = Path().apply {
                    moveTo(w * 0.18f, h * 0.22f)
                    lineTo(w * 0.82f, h * 0.22f)
                    quadraticTo(w * 0.92f, h * 0.22f, w * 0.92f, h * 0.34f)
                    lineTo(w * 0.92f, h * 0.64f)
                    quadraticTo(w * 0.92f, h * 0.76f, w * 0.80f, h * 0.76f)
                    lineTo(w * 0.42f, h * 0.76f)
                    lineTo(w * 0.20f, h * 0.90f)
                    lineTo(w * 0.24f, h * 0.76f)
                    lineTo(w * 0.18f, h * 0.76f)
                    quadraticTo(w * 0.08f, h * 0.76f, w * 0.08f, h * 0.64f)
                    lineTo(w * 0.08f, h * 0.34f)
                    quadraticTo(w * 0.08f, h * 0.22f, w * 0.18f, h * 0.22f)
                    close()
                }
                drawPath(path, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.28f, h * 0.44f), Offset(w * 0.72f, h * 0.44f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.28f, h * 0.58f), Offset(w * 0.56f, h * 0.58f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.SPACES -> {
                val gap = w * 0.07f
                val boxSize = (w * 0.76f - gap) / 2f
                val start = w * 0.12f
                val r = CornerRadius(w * 0.10f, w * 0.10f)
                drawRoundRect(tint, Offset(start, start), Size(boxSize, boxSize), r, style = stroke)
                drawRoundRect(tint, Offset(start + boxSize + gap, start), Size(boxSize, boxSize), r, style = stroke)
                drawRoundRect(tint, Offset(start, start + boxSize + gap), Size(boxSize, boxSize), r, style = stroke)
                drawRoundRect(tint, Offset(start + boxSize + gap, start + boxSize + gap), Size(boxSize, boxSize), r, style = stroke)
            }

            AeginIconType.SETTINGS -> {
                // Sleek sliders / studio control icon
                drawLine(tint, Offset(w * 0.14f, h * 0.28f), Offset(w * 0.86f, h * 0.28f), strokeWidth = sw, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.11f, center = Offset(w * 0.36f, h * 0.28f))
                drawLine(tint, Offset(w * 0.14f, h * 0.52f), Offset(w * 0.86f, h * 0.52f), strokeWidth = sw, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.11f, center = Offset(w * 0.66f, h * 0.52f))
                drawLine(tint, Offset(w * 0.14f, h * 0.76f), Offset(w * 0.86f, h * 0.76f), strokeWidth = sw, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.11f, center = Offset(w * 0.44f, h * 0.76f))
            }

            AeginIconType.SEND -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.82f), Offset(w * 0.50f, h * 0.18f), strokeWidth = sw * 1.15f, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.24f, h * 0.44f), Offset(w * 0.50f, h * 0.18f), strokeWidth = sw * 1.15f, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.44f), Offset(w * 0.50f, h * 0.18f), strokeWidth = sw * 1.15f, cap = StrokeCap.Round)
            }

            AeginIconType.SPARKLES -> {
                val p = Path().apply {
                    moveTo(w * 0.50f, h * 0.10f)
                    quadraticTo(w * 0.54f, h * 0.44f, w * 0.88f, h * 0.50f)
                    quadraticTo(w * 0.54f, h * 0.56f, w * 0.50f, h * 0.90f)
                    quadraticTo(w * 0.46f, h * 0.56f, w * 0.12f, h * 0.50f)
                    quadraticTo(w * 0.46f, h * 0.44f, w * 0.50f, h * 0.10f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            AeginIconType.VAULT -> {
                val p = Path().apply {
                    moveTo(w * 0.12f, h * 0.26f)
                    lineTo(w * 0.38f, h * 0.26f)
                    lineTo(w * 0.48f, h * 0.36f)
                    lineTo(w * 0.88f, h * 0.36f)
                    lineTo(w * 0.88f, h * 0.78f)
                    lineTo(w * 0.12f, h * 0.78f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            AeginIconType.LOCK -> {
                // Crisp geometric padlock (shackle + rounded body + keyhole)
                val shackle = Path().apply {
                    moveTo(w * 0.31f, h * 0.45f)
                    lineTo(w * 0.31f, h * 0.33f)
                    arcTo(
                        rect = Rect(w * 0.31f, h * 0.14f, w * 0.69f, h * 0.52f),
                        startAngleDegrees = 180f,
                        sweepAngleDegrees = 180f,
                        forceMoveTo = false
                    )
                    lineTo(w * 0.69f, h * 0.45f)
                }
                drawPath(shackle, color = tint, style = stroke)
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.19f, h * 0.45f),
                    size = Size(w * 0.62f, h * 0.43f),
                    cornerRadius = CornerRadius(w * 0.11f, w * 0.11f),
                    style = stroke
                )
                drawCircle(
                    color = tint,
                    radius = w * 0.065f,
                    center = Offset(w * 0.50f, h * 0.63f)
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.67f),
                    end = Offset(w * 0.50f, h * 0.76f),
                    strokeWidth = sw * 0.9f,
                    cap = StrokeCap.Round
                )
            }

            AeginIconType.KEY -> {
                // Crisp geometric key icon (bow ring on left + horizontal shaft + two teeth)
                val bowRadius = w * 0.17f
                val bowCenter = Offset(w * 0.30f, h * 0.50f)
                drawCircle(
                    color = tint,
                    radius = bowRadius,
                    center = bowCenter,
                    style = stroke
                )
                drawLine(
                    color = tint,
                    start = Offset(bowCenter.x + bowRadius, h * 0.50f),
                    end = Offset(w * 0.88f, h * 0.50f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.70f, h * 0.50f),
                    end = Offset(w * 0.70f, h * 0.66f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.86f, h * 0.50f),
                    end = Offset(w * 0.86f, h * 0.70f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
            }

            AeginIconType.SHIELD -> {
                val p = Path().apply {
                    moveTo(w * 0.50f, h * 0.12f)
                    lineTo(w * 0.84f, h * 0.26f)
                    lineTo(w * 0.84f, h * 0.52f)
                    quadraticTo(w * 0.84f, h * 0.78f, w * 0.50f, h * 0.90f)
                    quadraticTo(w * 0.16f, h * 0.78f, w * 0.16f, h * 0.52f)
                    lineTo(w * 0.16f, h * 0.26f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            AeginIconType.PLUS -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.20f), Offset(w * 0.50f, h * 0.80f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.20f, h * 0.50f), Offset(w * 0.80f, h * 0.50f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.MIC -> {
                // Minimalist line-art microphone capsule, U-cradle, stem, and base
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.36f, h * 0.14f),
                    size = Size(w * 0.28f, h * 0.42f),
                    cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
                    style = stroke
                )
                drawArc(
                    color = tint,
                    startAngle = 0f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(w * 0.23f, h * 0.26f),
                    size = Size(w * 0.54f, h * 0.42f),
                    style = stroke
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.68f),
                    end = Offset(w * 0.50f, h * 0.84f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.34f, h * 0.84f),
                    end = Offset(w * 0.66f, h * 0.84f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
            }

            AeginIconType.FILE -> {
                // Minimalist line-art document icon
                val p = Path().apply {
                    moveTo(w * 0.24f, h * 0.14f)
                    lineTo(w * 0.58f, h * 0.14f)
                    lineTo(w * 0.78f, h * 0.34f)
                    lineTo(w * 0.78f, h * 0.86f)
                    lineTo(w * 0.24f, h * 0.86f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.58f, h * 0.14f), Offset(w * 0.58f, h * 0.34f), strokeWidth = sw * 0.9f, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.58f, h * 0.34f), Offset(w * 0.78f, h * 0.34f), strokeWidth = sw * 0.9f, cap = StrokeCap.Round)
            }

            AeginIconType.SPEAKER -> {
                // Minimalist line-art speaker cone + two concentric sound-wave arcs
                val cone = Path().apply {
                    moveTo(w * 0.16f, h * 0.38f)
                    lineTo(w * 0.34f, h * 0.38f)
                    lineTo(w * 0.56f, h * 0.20f)
                    lineTo(w * 0.56f, h * 0.80f)
                    lineTo(w * 0.34f, h * 0.62f)
                    lineTo(w * 0.16f, h * 0.62f)
                    close()
                }
                drawPath(cone, color = tint, style = stroke)
                drawArc(
                    color = tint,
                    startAngle = -42f,
                    sweepAngle = 84f,
                    useCenter = false,
                    topLeft = Offset(w * 0.52f, h * 0.32f),
                    size = Size(w * 0.24f, h * 0.36f),
                    style = stroke
                )
                drawArc(
                    color = tint,
                    startAngle = -48f,
                    sweepAngle = 96f,
                    useCenter = false,
                    topLeft = Offset(w * 0.54f, h * 0.20f),
                    size = Size(w * 0.36f, h * 0.60f),
                    style = stroke
                )
            }

            AeginIconType.STOP -> {
                // Minimalist line-art rounded stop square
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.24f, h * 0.24f),
                    size = Size(w * 0.52f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                    style = stroke
                )
            }

            AeginIconType.THREAD -> {
                drawLine(tint, Offset(w * 0.20f, h * 0.30f), Offset(w * 0.80f, h * 0.30f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.20f, h * 0.52f), Offset(w * 0.65f, h * 0.52f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.20f, h * 0.74f), Offset(w * 0.50f, h * 0.74f), strokeWidth = sw, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.08f, center = Offset(w * 0.76f, h * 0.72f))
            }

            AeginIconType.SUN -> {
                val cx = w * 0.5f
                val cy = h * 0.5f
                drawCircle(tint, radius = w * 0.19f, center = Offset(cx, cy), style = stroke)
                val innerR = w * 0.31f
                val outerR = w * 0.44f
                for (i in 0 until 8) {
                    val angle = i * (PI / 4.0)
                    val dx = cos(angle).toFloat()
                    val dy = sin(angle).toFloat()
                    drawLine(
                        color = tint,
                        start = Offset(cx + innerR * dx, cy + innerR * dy),
                        end = Offset(cx + outerR * dx, cy + outerR * dy),
                        strokeWidth = sw * 0.9f,
                        cap = StrokeCap.Round
                    )
                }
            }

            AeginIconType.MOON -> {
                val outerBounds = Rect(w * 0.16f, h * 0.16f, w * 0.84f, h * 0.84f)
                val p = Path().apply {
                    arcTo(
                        rect = outerBounds,
                        startAngleDegrees = -78f,
                        sweepAngleDegrees = -204f,
                        forceMoveTo = true
                    )
                    cubicTo(
                        w * 0.36f, h * 0.73f,
                        w * 0.36f, h * 0.27f,
                        w * 0.57f, h * 0.17f
                    )
                    close()
                }
                drawPath(p, color = tint, style = stroke)
                // Crisp companion star twinkle in upper-right
                val sx = w * 0.76f
                val sy = h * 0.25f
                val sr = w * 0.08f
                drawLine(tint, Offset(sx, sy - sr), Offset(sx, sy + sr), strokeWidth = sw * 0.8f, cap = StrokeCap.Round)
                drawLine(tint, Offset(sx - sr, sy), Offset(sx + sr, sy), strokeWidth = sw * 0.8f, cap = StrokeCap.Round)
            }

            AeginIconType.BOLT -> {
                val p = Path().apply {
                    moveTo(w * 0.56f, h * 0.12f)
                    lineTo(w * 0.24f, h * 0.54f)
                    lineTo(w * 0.50f, h * 0.54f)
                    lineTo(w * 0.44f, h * 0.88f)
                    lineTo(w * 0.76f, h * 0.46f)
                    lineTo(w * 0.50f, h * 0.46f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            AeginIconType.CHECK -> {
                drawLine(tint, Offset(w * 0.20f, h * 0.52f), Offset(w * 0.42f, h * 0.74f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.42f, h * 0.74f), Offset(w * 0.80f, h * 0.28f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.CLOSE -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.MINIMIZE -> {
                // "Collapse to companion dot": downward chevron pointing at a solid dot (the floating mascot).
                drawLine(tint, Offset(w * 0.32f, h * 0.24f), Offset(w * 0.50f, h * 0.44f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.68f, h * 0.24f), Offset(w * 0.50f, h * 0.44f), strokeWidth = sw, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.13f, center = Offset(w * 0.50f, h * 0.72f))
            }

            AeginIconType.MENU -> {
                drawLine(tint, Offset(w * 0.18f, h * 0.28f), Offset(w * 0.82f, h * 0.28f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.18f, h * 0.50f), Offset(w * 0.82f, h * 0.50f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.18f, h * 0.72f), Offset(w * 0.82f, h * 0.72f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.BACK -> {
                drawLine(tint, Offset(w * 0.62f, h * 0.20f), Offset(w * 0.30f, h * 0.50f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.30f, h * 0.50f), Offset(w * 0.62f, h * 0.80f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.DEVICE -> {
                // Universal On-Device Microchip / CPU icon (outer package + inner die + 2 pins per side)
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.24f, h * 0.24f),
                    size = Size(w * 0.52f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.09f, w * 0.09f),
                    style = stroke
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.39f, h * 0.39f),
                    size = Size(w * 0.22f, h * 0.22f),
                    cornerRadius = CornerRadius(w * 0.04f, w * 0.04f),
                    style = Stroke(width = sw * 0.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                val pinStroke = sw * 0.9f
                // Top & bottom pins
                for (px in listOf(0.38f, 0.62f)) {
                    drawLine(tint, Offset(w * px, h * 0.10f), Offset(w * px, h * 0.23f), strokeWidth = pinStroke, cap = StrokeCap.Round)
                    drawLine(tint, Offset(w * px, h * 0.77f), Offset(w * px, h * 0.90f), strokeWidth = pinStroke, cap = StrokeCap.Round)
                }
                // Left & right pins
                for (py in listOf(0.38f, 0.62f)) {
                    drawLine(tint, Offset(w * 0.10f, h * py), Offset(w * 0.23f, h * py), strokeWidth = pinStroke, cap = StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.77f, h * py), Offset(w * 0.90f, h * py), strokeWidth = pinStroke, cap = StrokeCap.Round)
                }
            }

            AeginIconType.SELF_HOSTED -> {
                // Crisp desktop computer monitor (rounded screen + stand + base)
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.16f),
                    size = Size(w * 0.76f, h * 0.50f),
                    cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
                    style = stroke
                )
                drawLine(
                    tint,
                    Offset(w * 0.50f, h * 0.66f),
                    Offset(w * 0.50f, h * 0.83f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
                drawLine(
                    tint,
                    Offset(w * 0.30f, h * 0.83f),
                    Offset(w * 0.70f, h * 0.83f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
            }

            AeginIconType.CLOUD -> {
                val p = Path().apply {
                    moveTo(w * 0.28f, h * 0.74f)
                    lineTo(w * 0.74f, h * 0.74f)
                    cubicTo(w * 0.86f, h * 0.74f, w * 0.90f, h * 0.64f, w * 0.88f, h * 0.55f)
                    cubicTo(w * 0.87f, h * 0.47f, w * 0.80f, h * 0.42f, w * 0.72f, h * 0.43f)
                    cubicTo(w * 0.69f, h * 0.28f, w * 0.54f, h * 0.22f, w * 0.42f, h * 0.28f)
                    cubicTo(w * 0.34f, h * 0.32f, w * 0.30f, h * 0.39f, w * 0.30f, h * 0.44f)
                    cubicTo(w * 0.19f, h * 0.45f, w * 0.12f, h * 0.53f, w * 0.12f, h * 0.62f)
                    cubicTo(w * 0.12f, h * 0.70f, w * 0.19f, h * 0.74f, w * 0.28f, h * 0.74f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            AeginIconType.FOLDERS_STACK -> {
                // Back stacked folder (top-right offset)
                val backFolder = Path().apply {
                    moveTo(w * 0.24f, h * 0.24f)
                    lineTo(w * 0.44f, h * 0.24f)
                    lineTo(w * 0.52f, h * 0.32f)
                    lineTo(w * 0.88f, h * 0.32f)
                    lineTo(w * 0.88f, h * 0.68f)
                }
                drawPath(backFolder, color = tint.copy(alpha = 0.65f), style = stroke)

                // Front primary folder (bottom-left)
                val frontFolder = Path().apply {
                    moveTo(w * 0.12f, h * 0.38f)
                    lineTo(w * 0.36f, h * 0.38f)
                    lineTo(w * 0.44f, h * 0.47f)
                    lineTo(w * 0.78f, h * 0.47f)
                    lineTo(w * 0.78f, h * 0.82f)
                    lineTo(w * 0.12f, h * 0.82f)
                    close()
                }
                drawPath(frontFolder, color = tint, style = stroke)
            }

            AeginIconType.CLUSTER -> {
                // 3-node connected cluster member topology (balanced linked nodes)
                val top = Offset(w * 0.50f, h * 0.22f)
                val left = Offset(w * 0.22f, h * 0.76f)
                val right = Offset(w * 0.78f, h * 0.76f)
                val nodeR = w * 0.115f
                drawLine(tint, Offset(top.x - w * 0.06f, top.y + nodeR), Offset(left.x + w * 0.05f, left.y - nodeR), strokeWidth = sw * 0.85f, cap = StrokeCap.Round)
                drawLine(tint, Offset(top.x + w * 0.06f, top.y + nodeR), Offset(right.x - w * 0.05f, right.y - nodeR), strokeWidth = sw * 0.85f, cap = StrokeCap.Round)
                drawLine(tint, Offset(left.x + nodeR, left.y), Offset(right.x - nodeR, right.y), strokeWidth = sw * 0.75f, cap = StrokeCap.Round)
                drawCircle(tint, radius = nodeR, center = top, style = stroke)
                drawCircle(tint, radius = nodeR, center = left, style = stroke)
                drawCircle(tint, radius = nodeR, center = right, style = stroke)
            }

            AeginIconType.CLUSTER_LEAD -> {
                // Crowned Lead Hub icon: solid primary hub with top crown peak + 2 connected subordinate nodes
                val hub = Offset(w * 0.50f, h * 0.42f)
                val left = Offset(w * 0.20f, h * 0.80f)
                val right = Offset(w * 0.80f, h * 0.80f)
                val hubR = w * 0.16f
                val leafR = w * 0.095f
                // Crown chevron above the lead hub
                val crown = Path().apply {
                    moveTo(w * 0.30f, h * 0.24f)
                    lineTo(w * 0.40f, h * 0.12f)
                    lineTo(w * 0.50f, h * 0.20f)
                    lineTo(w * 0.60f, h * 0.12f)
                    lineTo(w * 0.70f, h * 0.24f)
                }
                drawPath(crown, color = tint, style = Stroke(width = sw * 0.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                // Spoke connections to subordinate nodes
                drawLine(tint, Offset(hub.x - hubR * 0.65f, hub.y + hubR * 0.75f), Offset(left.x + leafR * 0.6f, left.y - leafR * 0.7f), strokeWidth = sw * 0.85f, cap = StrokeCap.Round)
                drawLine(tint, Offset(hub.x + hubR * 0.65f, hub.y + hubR * 0.75f), Offset(right.x - leafR * 0.6f, right.y - leafR * 0.7f), strokeWidth = sw * 0.85f, cap = StrokeCap.Round)
                // Solid lead hub + hollow leaf nodes
                drawCircle(tint, radius = hubR, center = hub)
                drawCircle(tint, radius = leafR, center = left, style = stroke)
                drawCircle(tint, radius = leafR, center = right, style = stroke)
            }

            AeginIconType.GLOBE -> {
                val r = w * 0.36f
                drawCircle(tint, radius = r, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawOval(tint, topLeft = Offset(w * 0.33f, h * 0.14f), size = Size(w * 0.34f, h * 0.72f), style = stroke)
                drawLine(tint, Offset(w * 0.16f, h * 0.50f), Offset(w * 0.84f, h * 0.50f), strokeWidth = sw * 0.85f, cap = StrokeCap.Round)
            }

            AeginIconType.DOWNLOAD -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.16f), Offset(w * 0.50f, h * 0.64f), strokeWidth = sw, cap = StrokeCap.Round)
                val arrow = Path().apply {
                    moveTo(w * 0.30f, h * 0.46f)
                    lineTo(w * 0.50f, h * 0.66f)
                    lineTo(w * 0.70f, h * 0.46f)
                }
                drawPath(arrow, color = tint, style = stroke)
                val tray = Path().apply {
                    moveTo(w * 0.18f, h * 0.68f)
                    lineTo(w * 0.18f, h * 0.82f)
                    lineTo(w * 0.82f, h * 0.82f)
                    lineTo(w * 0.82f, h * 0.68f)
                }
                drawPath(tray, color = tint, style = stroke)
            }

            AeginIconType.CLIPBOARD -> {
                drawRoundRect(tint, topLeft = Offset(w * 0.22f, h * 0.20f), size = Size(w * 0.56f, h * 0.66f), cornerRadius = CornerRadius(w * 0.10f, w * 0.10f), style = stroke)
                drawRoundRect(tint, topLeft = Offset(w * 0.36f, h * 0.12f), size = Size(w * 0.28f, h * 0.14f), cornerRadius = CornerRadius(w * 0.06f, w * 0.06f), style = stroke)
                drawLine(tint, Offset(w * 0.34f, h * 0.44f), Offset(w * 0.66f, h * 0.44f), strokeWidth = sw * 0.85f, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.62f), Offset(w * 0.58f, h * 0.62f), strokeWidth = sw * 0.85f, cap = StrokeCap.Round)
            }

            AeginIconType.USER -> {
                drawCircle(tint, radius = w * 0.16f, center = Offset(w * 0.50f, h * 0.32f), style = stroke)
                drawArc(tint, startAngle = 190f, sweepAngle = 160f, useCenter = false, topLeft = Offset(w * 0.18f, h * 0.54f), size = Size(w * 0.64f, h * 0.46f), style = stroke)
            }

            AeginIconType.ROBOT -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.12f), Offset(w * 0.50f, h * 0.26f), strokeWidth = sw, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.50f, h * 0.12f))
                drawRoundRect(tint, topLeft = Offset(w * 0.18f, h * 0.26f), size = Size(w * 0.64f, h * 0.54f), cornerRadius = CornerRadius(w * 0.14f, w * 0.14f), style = stroke)
                drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.37f, h * 0.48f))
                drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.63f, h * 0.48f))
                drawLine(tint, Offset(w * 0.36f, h * 0.66f), Offset(w * 0.64f, h * 0.66f), strokeWidth = sw * 0.85f, cap = StrokeCap.Round)
            }

            AeginIconType.HOURGLASS -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.16f), Offset(w * 0.76f, h * 0.16f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.24f, h * 0.84f), Offset(w * 0.76f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
                val p = Path().apply {
                    moveTo(w * 0.28f, h * 0.16f)
                    lineTo(w * 0.72f, h * 0.16f)
                    lineTo(w * 0.50f, h * 0.50f)
                    lineTo(w * 0.72f, h * 0.84f)
                    lineTo(w * 0.28f, h * 0.84f)
                    lineTo(w * 0.50f, h * 0.50f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            AeginIconType.PAUSE -> {
                drawLine(tint, Offset(w * 0.35f, h * 0.22f), Offset(w * 0.35f, h * 0.78f), strokeWidth = sw * 1.15f, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.65f, h * 0.22f), Offset(w * 0.65f, h * 0.78f), strokeWidth = sw * 1.15f, cap = StrokeCap.Round)
            }

            AeginIconType.PLAY -> {
                val p = Path().apply {
                    moveTo(w * 0.28f, h * 0.20f)
                    lineTo(w * 0.78f, h * 0.50f)
                    lineTo(w * 0.28f, h * 0.80f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            AeginIconType.WARNING -> {
                val tri = Path().apply {
                    moveTo(w * 0.50f, h * 0.14f)
                    lineTo(w * 0.86f, h * 0.82f)
                    lineTo(w * 0.14f, h * 0.82f)
                    close()
                }
                drawPath(tri, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.40f), Offset(w * 0.50f, h * 0.60f), strokeWidth = sw, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.045f, center = Offset(w * 0.50f, h * 0.71f))
            }

            AeginIconType.INFO -> {
                drawCircle(tint, radius = w * 0.36f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawCircle(tint, radius = w * 0.045f, center = Offset(w * 0.50f, h * 0.33f))
                drawLine(tint, Offset(w * 0.50f, h * 0.46f), Offset(w * 0.50f, h * 0.68f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.SEARCH -> {
                drawCircle(tint, radius = w * 0.26f, center = Offset(w * 0.44f, h * 0.44f), style = stroke)
                drawLine(tint, Offset(w * 0.63f, h * 0.63f), Offset(w * 0.84f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.EDIT -> {
                val p = Path().apply {
                    moveTo(w * 0.20f, h * 0.80f)
                    lineTo(w * 0.26f, h * 0.58f)
                    lineTo(w * 0.68f, h * 0.16f)
                    lineTo(w * 0.84f, h * 0.32f)
                    lineTo(w * 0.42f, h * 0.74f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            AeginIconType.REFRESH -> {
                drawArc(tint, startAngle = -35f, sweepAngle = 290f, useCenter = false, topLeft = Offset(w * 0.18f, h * 0.18f), size = Size(w * 0.64f, h * 0.64f), style = stroke)
                val tip = Path().apply {
                    moveTo(w * 0.72f, h * 0.16f)
                    lineTo(w * 0.82f, h * 0.32f)
                    lineTo(w * 0.64f, h * 0.34f)
                }
                drawPath(tip, color = tint, style = stroke)
            }

            AeginIconType.ARROW_UP -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.82f), Offset(w * 0.50f, h * 0.20f), strokeWidth = sw, cap = StrokeCap.Round)
                val head = Path().apply {
                    moveTo(w * 0.26f, h * 0.44f)
                    lineTo(w * 0.50f, h * 0.20f)
                    lineTo(w * 0.74f, h * 0.44f)
                }
                drawPath(head, color = tint, style = stroke)
            }

            AeginIconType.HAND -> {
                // Minimalist raised hand / takeover palm
                drawRoundRect(tint, topLeft = Offset(w * 0.26f, h * 0.44f), size = Size(w * 0.48f, h * 0.40f), cornerRadius = CornerRadius(w * 0.14f, w * 0.14f), style = stroke)
                drawLine(tint, Offset(w * 0.34f, h * 0.44f), Offset(w * 0.34f, h * 0.22f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.50f, h * 0.44f), Offset(w * 0.50f, h * 0.16f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.66f, h * 0.44f), Offset(w * 0.66f, h * 0.24f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.PAW -> {
                drawOval(tint, topLeft = Offset(w * 0.26f, h * 0.48f), size = Size(w * 0.48f, h * 0.36f), style = stroke)
                drawCircle(tint, radius = w * 0.08f, center = Offset(w * 0.26f, h * 0.36f), style = stroke)
                drawCircle(tint, radius = w * 0.08f, center = Offset(w * 0.42f, h * 0.24f), style = stroke)
                drawCircle(tint, radius = w * 0.08f, center = Offset(w * 0.58f, h * 0.24f), style = stroke)
                drawCircle(tint, radius = w * 0.08f, center = Offset(w * 0.74f, h * 0.36f), style = stroke)
            }

            AeginIconType.PULSE -> {
                val p = Path().apply {
                    moveTo(w * 0.12f, h * 0.54f)
                    lineTo(w * 0.30f, h * 0.54f)
                    lineTo(w * 0.42f, h * 0.24f)
                    lineTo(w * 0.56f, h * 0.78f)
                    lineTo(w * 0.68f, h * 0.46f)
                    lineTo(w * 0.88f, h * 0.46f)
                }
                drawPath(p, color = tint, style = stroke)
            }

            AeginIconType.FLASK -> {
                drawLine(tint, Offset(w * 0.38f, h * 0.16f), Offset(w * 0.62f, h * 0.16f), strokeWidth = sw, cap = StrokeCap.Round)
                val p = Path().apply {
                    moveTo(w * 0.42f, h * 0.16f)
                    lineTo(w * 0.42f, h * 0.40f)
                    lineTo(w * 0.20f, h * 0.80f)
                    lineTo(w * 0.80f, h * 0.80f)
                    lineTo(w * 0.58f, h * 0.40f)
                    lineTo(w * 0.58f, h * 0.16f)
                }
                drawPath(p, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.30f, h * 0.64f), Offset(w * 0.70f, h * 0.64f), strokeWidth = sw * 0.85f, cap = StrokeCap.Round)
            }

            AeginIconType.PALETTE -> {
                drawCircle(tint, radius = w * 0.36f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.36f, h * 0.38f))
                drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.54f, h * 0.32f))
                drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.66f, h * 0.48f))
                drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.40f, h * 0.62f))
            }

            AeginIconType.PLUG -> {
                drawLine(tint, Offset(w * 0.36f, h * 0.16f), Offset(w * 0.36f, h * 0.36f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.64f, h * 0.16f), Offset(w * 0.64f, h * 0.36f), strokeWidth = sw, cap = StrokeCap.Round)
                drawRoundRect(tint, topLeft = Offset(w * 0.26f, h * 0.36f), size = Size(w * 0.48f, h * 0.28f), cornerRadius = CornerRadius(w * 0.12f, w * 0.12f), style = stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.64f), Offset(w * 0.50f, h * 0.86f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.LIGHTBULB -> {
                drawArc(tint, startAngle = 140f, sweepAngle = 260f, useCenter = false, topLeft = Offset(w * 0.24f, h * 0.14f), size = Size(w * 0.52f, h * 0.52f), style = stroke)
                drawLine(tint, Offset(w * 0.38f, h * 0.72f), Offset(w * 0.62f, h * 0.72f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.42f, h * 0.84f), Offset(w * 0.58f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.LINK -> {
                drawRoundRect(tint, topLeft = Offset(w * 0.14f, h * 0.38f), size = Size(w * 0.40f, h * 0.24f), cornerRadius = CornerRadius(w * 0.12f, w * 0.12f), style = stroke)
                drawRoundRect(tint, topLeft = Offset(w * 0.46f, h * 0.38f), size = Size(w * 0.40f, h * 0.24f), cornerRadius = CornerRadius(w * 0.12f, w * 0.12f), style = stroke)
            }

            AeginIconType.SKIP_NEXT -> {
                val p = Path().apply {
                    moveTo(w * 0.20f, h * 0.22f)
                    lineTo(w * 0.58f, h * 0.50f)
                    lineTo(w * 0.20f, h * 0.78f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.74f, h * 0.22f), Offset(w * 0.74f, h * 0.78f), strokeWidth = sw, cap = StrokeCap.Round)
            }

            AeginIconType.COPY -> {
                // Minimalist overlapping two-page copy icon
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.34f, h * 0.32f),
                    size = Size(w * 0.48f, h * 0.54f),
                    cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
                    style = stroke
                )
                val back = Path().apply {
                    moveTo(w * 0.64f, h * 0.32f)
                    lineTo(w * 0.64f, h * 0.20f)
                    lineTo(w * 0.22f, h * 0.20f)
                    lineTo(w * 0.22f, h * 0.68f)
                    lineTo(w * 0.34f, h * 0.68f)
                }
                drawPath(back, color = tint, style = stroke)
            }
        }
}

/**
 * Reusable crisp line-art icon + text label row that replaces inconsistent system emojis across
 * buttons, section headers, status pills, and banners.
 */
@Composable
fun AeginIconLabel(
    icon: AeginIconType,
    text: String,
    tint: Color,
    textColor: Color = tint,
    iconSize: Dp = 14.dp,
    strokeWidth: Dp = 1.6.dp,
    fontSize: TextUnit = 12.sp,
    fontWeight: FontWeight = FontWeight.Bold,
    spacing: Dp = 6.dp,
    maxLines: Int = 1,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing)
    ) {
        AeginVectorIcon(
            type = icon,
            tint = tint,
            size = iconSize,
            strokeWidth = strokeWidth
        )
        Text(
            text = text,
            color = textColor,
            fontSize = fontSize,
            fontWeight = fontWeight,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis
        )
    }
}
