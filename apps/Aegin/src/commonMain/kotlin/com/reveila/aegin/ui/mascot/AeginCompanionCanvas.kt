package com.reveila.aegin.ui.mascot

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure vector Compose Multiplatform renderer for Aegin's selectable personal companions:
 * - [AeginCompanionSpecies.CYBER_PUP] ("Aegi Pup"): sharp 3-shape chibi cyber-pup head
 * - [AeginCompanionSpecies.CYBER_FOX] ("Lumi Fox"): sleek angular cyber-fox with mint ear tips
 * - [AeginCompanionSpecies.NIGHT_OWL] ("Nyx Owl"): wise tufted sentinel owl with luminous optics
 * - [AeginCompanionSpecies.SOVEREIGN_KEY] ("A + Key"): geometric monogram with 3D Y-axis spin when busy
 *
 * Vector rendering ensures razor-sharp clarity at every size (24.dp badge -> 120.dp hero)
 * on both Android and Desktop without bitmap downscaling blur.
 */
@Composable
fun AeginCompanionCanvas(
    species: AeginCompanionSpecies,
    phase: AeginMascotPhase,
    accentColor: Color,
    blinkProgress: Float,
    spinDegrees: Float,
    pulseProgress: Float,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density
    val spinModifier = if (species == AeginCompanionSpecies.SOVEREIGN_KEY && spinDegrees != 0f) {
        modifier.graphicsLayer {
            rotationY = spinDegrees
            cameraDistance = 12f * density
        }
    } else {
        modifier
    }

    Canvas(modifier = spinModifier.fillMaxSize()) {
        when (species) {
            AeginCompanionSpecies.CYBER_PUP -> drawCyberPup(phase, accentColor, blinkProgress, pulseProgress)
            AeginCompanionSpecies.CYBER_FOX -> drawCyberFox(phase, accentColor, blinkProgress, pulseProgress)
            AeginCompanionSpecies.NIGHT_OWL -> drawNightOwl(phase, accentColor, blinkProgress, pulseProgress)
            AeginCompanionSpecies.SOVEREIGN_KEY -> drawSovereignKey(phase, accentColor, pulseProgress)
            AeginCompanionSpecies.CLASSIC_DOG -> drawCyberPup(phase, accentColor, blinkProgress, pulseProgress)
        }
        drawPhaseBadgeOverlay(phase, accentColor, pulseProgress)
    }
}

private fun aeginTealBrush(w: Float, h: Float, phase: AeginMascotPhase): Brush {
    return when (phase) {
        AeginMascotPhase.FORGING_PLUGIN -> Brush.linearGradient(
            colors = listOf(Color(0xFF24C5DE), Color(0xFFF59E0B), Color(0xFF64F6D2)),
            start = Offset(w * 0.12f, h * 0.88f),
            end = Offset(w * 0.88f, h * 0.12f)
        )
        AeginMascotPhase.SELF_HEALING -> Brush.linearGradient(
            colors = listOf(Color(0xFF10B981), Color(0xFF34D399), Color(0xFF64F6D2)),
            start = Offset(w * 0.12f, h * 0.88f),
            end = Offset(w * 0.88f, h * 0.12f)
        )
        AeginMascotPhase.ERROR_ALERT -> Brush.linearGradient(
            colors = listOf(Color(0xFFF43F5E), Color(0xFFFB7185), Color(0xFFFDA4AF)),
            start = Offset(w * 0.12f, h * 0.88f),
            end = Offset(w * 0.88f, h * 0.12f)
        )
        else -> Brush.linearGradient(
            colors = listOf(Color(0xFF1C8AE6), Color(0xFF24C5DE), Color(0xFF64F6D2)),
            start = Offset(w * 0.12f, h * 0.88f),
            end = Offset(w * 0.88f, h * 0.12f)
        )
    }
}

private fun armorBrush(h: Float): Brush = Brush.verticalGradient(
    colors = listOf(Color(0xFF1C2B46), Color(0xFF0E1729)),
    startY = h * 0.15f,
    endY = h * 0.88f
)

private fun DrawScope.drawCyberPup(
    phase: AeginMascotPhase,
    accent: Color,
    blinkProgress: Float,
    pulseProgress: Float
) {
    val w = size.width
    val h = size.height
    val teal = aeginTealBrush(w, h, phase)
    val rimWidth = (w * 0.036f).coerceAtLeast(1.8f)
    val rimStroke = Stroke(width = rimWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val armor = armorBrush(h)

    // 1. Perky rounded pup ears
    for (right in listOf(false, true)) {
        fun x(v: Float) = (if (right) (1f - v) else v) * w
        val earPath = Path().apply {
            moveTo(x(0.22f), h * 0.42f)
            cubicTo(x(0.16f), h * 0.25f, x(0.21f), h * 0.12f, x(0.31f), h * 0.15f)
            cubicTo(x(0.39f), h * 0.18f, x(0.43f), h * 0.27f, x(0.44f), h * 0.34f)
            close()
        }
        drawPath(earPath, armor)
        drawPath(earPath, teal, style = rimStroke)

        val innerEar = Path().apply {
            moveTo(x(0.26f), h * 0.37f)
            cubicTo(x(0.22f), h * 0.27f, x(0.25f), h * 0.19f, x(0.31f), h * 0.21f)
            cubicTo(x(0.36f), h * 0.23f, x(0.39f), h * 0.29f, x(0.39f), h * 0.34f)
            close()
        }
        drawPath(innerEar, teal)
    }

    // 2. Wide-cheeked rounded chibi pup head
    val headPath = Path().apply {
        moveTo(w * 0.50f, h * 0.27f)
        cubicTo(w * 0.72f, h * 0.27f, w * 0.85f, h * 0.39f, w * 0.85f, h * 0.56f)
        cubicTo(w * 0.85f, h * 0.74f, w * 0.72f, h * 0.86f, w * 0.50f, h * 0.86f)
        cubicTo(w * 0.28f, h * 0.86f, w * 0.15f, h * 0.74f, w * 0.15f, h * 0.56f)
        cubicTo(w * 0.15f, h * 0.39f, w * 0.28f, h * 0.27f, w * 0.50f, h * 0.27f)
        close()
    }
    drawPath(headPath, armor)
    drawPath(headPath, teal, style = rimStroke)

    // 3. Sleek obsidian visor faceplate
    val visorLeft = w * 0.22f
    val visorTop = h * 0.42f
    val visorW = w * 0.56f
    val visorH = h * 0.30f
    drawRoundRect(
        color = Color(0xFF070C16),
        topLeft = Offset(visorLeft, visorTop),
        size = Size(visorW, visorH),
        cornerRadius = CornerRadius(visorH * 0.48f, visorH * 0.48f)
    )
    drawRoundRect(
        color = accent.copy(alpha = 0.52f),
        topLeft = Offset(visorLeft, visorTop),
        size = Size(visorW, visorH),
        cornerRadius = CornerRadius(visorH * 0.48f, visorH * 0.48f),
        style = Stroke(width = (w * 0.014f).coerceAtLeast(1.0f))
    )

    // 4. Forehead mini "A" crest
    val aPath = Path().apply {
        moveTo(w * 0.46f, h * 0.375f)
        lineTo(w * 0.50f, h * 0.315f)
        lineTo(w * 0.54f, h * 0.375f)
    }
    drawPath(
        path = aPath,
        color = Color(0xFF64F6D2),
        style = Stroke(width = (w * 0.020f).coerceAtLeast(1.3f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    )

    // 5. Expressive eyes
    drawExpressiveEyes(
        leftCenter = Offset(w * 0.38f, h * 0.545f),
        rightCenter = Offset(w * 0.62f, h * 0.545f),
        eyeRadiusX = w * 0.056f,
        eyeRadiusY = h * 0.068f,
        phase = phase,
        accent = accent,
        blinkProgress = blinkProgress,
        pulseProgress = pulseProgress
    )

    // 6. Cute puppy nose & friendly smile
    drawCircle(
        color = Color(0xFF56EEE2),
        radius = (w * 0.024f).coerceAtLeast(1.4f),
        center = Offset(w * 0.50f, h * 0.628f)
    )
    val smileStroke = Stroke(width = (w * 0.018f).coerceAtLeast(1.2f), cap = StrokeCap.Round)
    drawArc(
        color = Color(0xFF56EEE2).copy(alpha = 0.9f),
        startAngle = 10f,
        sweepAngle = 155f,
        useCenter = false,
        topLeft = Offset(w * 0.44f, h * 0.625f),
        size = Size(w * 0.06f, h * 0.048f),
        style = smileStroke
    )
    drawArc(
        color = Color(0xFF56EEE2).copy(alpha = 0.9f),
        startAngle = 15f,
        sweepAngle = 155f,
        useCenter = false,
        topLeft = Offset(w * 0.50f, h * 0.625f),
        size = Size(w * 0.06f, h * 0.048f),
        style = smileStroke
    )

    // 7. Rosy cyber cheeks (brighter when happy)
    val cheekAlpha = if (phase == AeginMascotPhase.HAPPY_SUCCESS) 0.55f else 0.30f
    drawOval(
        color = Color(0xFFF472B6).copy(alpha = cheekAlpha),
        topLeft = Offset(w * 0.255f, h * 0.615f),
        size = Size(w * 0.065f, h * 0.036f)
    )
    drawOval(
        color = Color(0xFFF472B6).copy(alpha = cheekAlpha),
        topLeft = Offset(w * 0.680f, h * 0.615f),
        size = Size(w * 0.065f, h * 0.036f)
    )
}

private fun DrawScope.drawCyberFox(
    phase: AeginMascotPhase,
    accent: Color,
    blinkProgress: Float,
    pulseProgress: Float
) {
    val w = size.width
    val h = size.height
    val teal = aeginTealBrush(w, h, phase)
    val rimStroke = Stroke(width = (w * 0.034f).coerceAtLeast(1.7f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val armor = armorBrush(h)

    // 1. Tall pointed cyber-fox ears
    for (right in listOf(false, true)) {
        fun x(v: Float) = (if (right) (1f - v) else v) * w
        val earPath = Path().apply {
            moveTo(x(0.19f), h * 0.45f)
            lineTo(x(0.18f), h * 0.11f)
            lineTo(x(0.45f), h * 0.30f)
            close()
        }
        drawPath(earPath, armor)
        drawPath(earPath, teal, style = rimStroke)

        val inner = Path().apply {
            moveTo(x(0.24f), h * 0.38f)
            lineTo(x(0.23f), h * 0.19f)
            lineTo(x(0.39f), h * 0.31f)
            close()
        }
        drawPath(inner, teal)
    }

    // 2. Sleek diamond-cheeked fox head
    val headPath = Path().apply {
        moveTo(w * 0.50f, h * 0.27f)
        lineTo(w * 0.84f, h * 0.46f)
        quadraticTo(w * 0.87f, h * 0.58f, w * 0.78f, h * 0.68f)
        lineTo(w * 0.50f, h * 0.86f)
        lineTo(w * 0.22f, h * 0.68f)
        quadraticTo(w * 0.13f, h * 0.58f, w * 0.16f, h * 0.46f)
        close()
    }
    drawPath(headPath, armor)
    drawPath(headPath, teal, style = rimStroke)

    // 3. Angular fox visor
    val visor = Path().apply {
        moveTo(w * 0.23f, h * 0.49f)
        lineTo(w * 0.50f, h * 0.44f)
        lineTo(w * 0.77f, h * 0.49f)
        lineTo(w * 0.71f, h * 0.67f)
        lineTo(w * 0.50f, h * 0.74f)
        lineTo(w * 0.29f, h * 0.67f)
        close()
    }
    drawPath(visor, Color(0xFF070C16))
    drawPath(visor, accent.copy(alpha = 0.5f), style = Stroke(width = (w * 0.014f).coerceAtLeast(1f)))

    // 4. Expressive clever fox eyes
    drawExpressiveEyes(
        leftCenter = Offset(w * 0.38f, h * 0.56f),
        rightCenter = Offset(w * 0.62f, h * 0.56f),
        eyeRadiusX = w * 0.058f,
        eyeRadiusY = h * 0.054f,
        phase = phase,
        accent = accent,
        blinkProgress = blinkProgress,
        pulseProgress = pulseProgress
    )

    // 5. Pointed glowing fox nose
    val nose = Path().apply {
        moveTo(w * 0.465f, h * 0.665f)
        lineTo(w * 0.535f, h * 0.665f)
        lineTo(w * 0.50f, h * 0.71f)
        close()
    }
    drawPath(nose, Color(0xFF64F6D2))
}

private fun DrawScope.drawNightOwl(
    phase: AeginMascotPhase,
    accent: Color,
    blinkProgress: Float,
    pulseProgress: Float
) {
    val w = size.width
    val h = size.height
    val teal = aeginTealBrush(w, h, phase)
    val rimStroke = Stroke(width = (w * 0.034f).coerceAtLeast(1.7f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val armor = armorBrush(h)

    // 1. Round owl head with wise ear tufts
    val headPath = Path().apply {
        moveTo(w * 0.50f, h * 0.26f)
        lineTo(w * 0.76f, h * 0.16f) // right tuft
        lineTo(w * 0.82f, h * 0.39f)
        cubicTo(w * 0.87f, h * 0.58f, w * 0.75f, h * 0.85f, w * 0.50f, h * 0.85f)
        cubicTo(w * 0.25f, h * 0.85f, w * 0.13f, h * 0.58f, w * 0.18f, h * 0.39f)
        lineTo(w * 0.24f, h * 0.16f) // left tuft
        close()
    }
    drawPath(headPath, armor)
    drawPath(headPath, teal, style = rimStroke)

    // 2. Twin large concentric optic rings
    val leftOptic = Offset(w * 0.37f, h * 0.52f)
    val rightOptic = Offset(w * 0.63f, h * 0.52f)
    val opticR = w * 0.135f
    for (c in listOf(leftOptic, rightOptic)) {
        drawCircle(color = Color(0xFF070C16), radius = opticR, center = c)
        drawCircle(
            brush = teal,
            radius = opticR,
            center = c,
            style = Stroke(width = (w * 0.022f).coerceAtLeast(1.4f))
        )
    }

    // 3. Expressive owl eyes inside optic rings
    drawExpressiveEyes(
        leftCenter = leftOptic,
        rightCenter = rightOptic,
        eyeRadiusX = w * 0.068f,
        eyeRadiusY = h * 0.068f,
        phase = phase,
        accent = accent,
        blinkProgress = blinkProgress,
        pulseProgress = pulseProgress
    )

    // 4. Cute glowing diamond owl beak
    val beak = Path().apply {
        moveTo(w * 0.50f, h * 0.585f)
        lineTo(w * 0.545f, h * 0.645f)
        lineTo(w * 0.50f, h * 0.715f)
        lineTo(w * 0.455f, h * 0.645f)
        close()
    }
    drawPath(beak, Color(0xFF38BDF8))
}

private fun DrawScope.drawSovereignKey(
    phase: AeginMascotPhase,
    accent: Color,
    pulseProgress: Float
) {
    val w = size.width
    val h = size.height
    val s = minOf(w, h) / 1024f
    val ox = (w - 1024f * s) / 2f
    val oy = (h - 1024f * s) / 2f
    fun pt(x: Float, y: Float) = Offset(ox + x * s, oy + y * s)

    val teal = aeginTealBrush(w, h, phase)
    val strokeW = (64f * s).coerceAtLeast(2.2f)
    val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)

    // Soft ambient bloom behind the A + Key
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(accent.copy(alpha = 0.24f + 0.12f * pulseProgress), Color.Transparent),
            center = Offset(w * 0.5f, h * 0.52f),
            radius = w * 0.45f
        ),
        radius = w * 0.45f,
        center = Offset(w * 0.5f, h * 0.52f)
    )

    // Outer A ribbon + sovereign key base
    val outer = Path().apply {
        moveTo(pt(416f, 608f).x, pt(416f, 608f).y)
        lineTo(pt(354f, 770f).x, pt(354f, 770f).y)
        lineTo(pt(282f, 770f).x, pt(282f, 770f).y)
        lineTo(pt(216f, 668f).x, pt(216f, 668f).y)
        lineTo(pt(468f, 238f).x, pt(468f, 238f).y)
        lineTo(pt(556f, 238f).x, pt(556f, 238f).y)
        lineTo(pt(808f, 668f).x, pt(808f, 668f).y)
        lineTo(pt(736f, 770f).x, pt(736f, 770f).y)
        lineTo(pt(540f, 770f).x, pt(540f, 770f).y)
    }
    drawPath(outer, teal, style = stroke)

    // Inner nested A prism
    val inner = Path().apply {
        moveTo(pt(396f, 608f).x, pt(396f, 608f).y)
        lineTo(pt(512f, 404f).x, pt(512f, 404f).y)
        lineTo(pt(628f, 608f).x, pt(628f, 608f).y)
    }
    drawPath(inner, teal, style = stroke)

    // Horizontal crossbar
    drawLine(
        brush = teal,
        start = pt(266f, 608f),
        end = pt(684f, 608f),
        strokeWidth = strokeW,
        cap = StrokeCap.Round
    )
}

private fun DrawScope.drawExpressiveEyes(
    leftCenter: Offset,
    rightCenter: Offset,
    eyeRadiusX: Float,
    eyeRadiusY: Float,
    phase: AeginMascotPhase,
    accent: Color,
    blinkProgress: Float,
    pulseProgress: Float
) {
    val centers = listOf(leftCenter, rightCenter)
    when (phase) {
        AeginMascotPhase.HAPPY_SUCCESS -> {
            // Adorable happy curved ^ ^ eyes
            val happyStroke = Stroke(width = (eyeRadiusX * 0.42f).coerceAtLeast(1.8f), cap = StrokeCap.Round)
            for (c in centers) {
                drawArc(
                    color = Color(0xFF64F6D2),
                    startAngle = 200f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(c.x - eyeRadiusX, c.y - eyeRadiusY * 0.55f),
                    size = Size(eyeRadiusX * 2f, eyeRadiusY * 1.4f),
                    style = happyStroke
                )
            }
        }
        AeginMascotPhase.OFFLINE_LOCAL -> {
            // Cozy peaceful resting U U eyes
            val restStroke = Stroke(width = (eyeRadiusX * 0.34f).coerceAtLeast(1.5f), cap = StrokeCap.Round)
            for (c in centers) {
                drawArc(
                    color = Color(0xFF34D399),
                    startAngle = 20f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(c.x - eyeRadiusX, c.y - eyeRadiusY * 0.35f),
                    size = Size(eyeRadiusX * 2f, eyeRadiusY * 1.1f),
                    style = restStroke
                )
            }
        }
        else -> {
            val openFactor = (1f - blinkProgress * 0.92f).coerceIn(0.08f, 1f)
            val ry = eyeRadiusY * openFactor
            val eyeColorTop = when (phase) {
                AeginMascotPhase.FORGING_PLUGIN -> Color(0xFFFDE68A)
                AeginMascotPhase.SELF_HEALING -> Color(0xFF6EE7B7)
                AeginMascotPhase.ERROR_ALERT -> Color(0xFFFDA4AF)
                else -> Color(0xFF76FFE0)
            }
            val eyeColorBottom = when (phase) {
                AeginMascotPhase.FORGING_PLUGIN -> Color(0xFFF59E0B)
                AeginMascotPhase.SELF_HEALING -> Color(0xFF10B981)
                AeginMascotPhase.ERROR_ALERT -> Color(0xFFF43F5E)
                else -> Color(0xFF18B8E8)
            }
            for (c in centers) {
                // Soft glow halo
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.36f + 0.16f * pulseProgress), Color.Transparent),
                        center = c,
                        radius = eyeRadiusX * 1.75f
                    ),
                    radius = eyeRadiusX * 1.75f,
                    center = c
                )
                // Main pill eye
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(eyeColorTop, eyeColorBottom),
                        startY = c.y - ry,
                        endY = c.y + ry
                    ),
                    topLeft = Offset(c.x - eyeRadiusX, c.y - ry),
                    size = Size(eyeRadiusX * 2f, ry * 2f),
                    cornerRadius = CornerRadius(eyeRadiusX, ry)
                )
                // Catchlights when eye is open
                if (openFactor > 0.45f) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.92f),
                        radius = (eyeRadiusX * 0.30f).coerceAtLeast(1.0f),
                        center = Offset(c.x - eyeRadiusX * 0.25f, c.y - ry * 0.32f)
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.72f),
                        radius = (eyeRadiusX * 0.14f).coerceAtLeast(0.7f),
                        center = Offset(c.x + eyeRadiusX * 0.30f, c.y + ry * 0.32f)
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawPhaseBadgeOverlay(
    phase: AeginMascotPhase,
    accent: Color,
    pulseProgress: Float
) {
    val w = size.width
    val h = size.height
    when (phase) {
        AeginMascotPhase.HAPPY_SUCCESS -> {
            // Subtle celebratory emerald-mint sparkles around upper corners
            val sparkleAlpha = 0.65f + 0.35f * pulseProgress
            drawSparkle(Offset(w * 0.14f, h * 0.20f), w * 0.055f, Color(0xFF64F6D2).copy(alpha = sparkleAlpha))
            drawSparkle(Offset(w * 0.87f, h * 0.22f), w * 0.048f, Color(0xFF34D399).copy(alpha = sparkleAlpha))
        }
        AeginMascotPhase.SELF_HEALING -> {
            // Tiny glowing Aegis shield emblem at bottom-right
            val cx = w * 0.82f
            val cy = h * 0.80f
            val r = w * 0.11f
            val shield = Path().apply {
                moveTo(cx, cy - r)
                lineTo(cx + r * 0.85f, cy - r * 0.55f)
                lineTo(cx + r * 0.70f, cy + r * 0.35f)
                lineTo(cx, cy + r)
                lineTo(cx - r * 0.70f, cy + r * 0.35f)
                lineTo(cx - r * 0.85f, cy - r * 0.55f)
                close()
            }
            drawPath(shield, Color(0xFF064E3B))
            drawPath(shield, Color(0xFF34D399), style = Stroke(width = (w * 0.022f).coerceAtLeast(1.2f)))
        }
        AeginMascotPhase.FORGING_PLUGIN -> {
            // Tiny glowing amber forge sparks
            val angle = pulseProgress * 2f * PI.toFloat()
            val sx = w * 0.82f + cos(angle) * w * 0.03f
            val sy = h * 0.22f + sin(angle) * h * 0.03f
            drawSparkle(Offset(sx, sy), w * 0.06f, Color(0xFFFBBF24))
        }
        else -> Unit
    }
}

private fun DrawScope.drawSparkle(center: Offset, radius: Float, color: Color) {
    val p = Path().apply {
        moveTo(center.x, center.y - radius)
        quadraticTo(center.x, center.y, center.x + radius, center.y)
        quadraticTo(center.x, center.y, center.x, center.y + radius)
        quadraticTo(center.x, center.y, center.x - radius, center.y)
        quadraticTo(center.x, center.y, center.x, center.y - radius)
        close()
    }
    drawPath(p, color)
}
