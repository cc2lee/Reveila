package com.reveila.aegin.ui.mascot

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
 * - [AeginCompanionSpecies.CYBER_PUP] ("Aegi Pup"): chibi cyber-pup with matching body, dome hands & side-facing typing
 * - [AeginCompanionSpecies.CYBER_FOX] ("Lumi Fox"): sleek angular cyber-fox with side-facing typing
 * - [AeginCompanionSpecies.NIGHT_OWL] ("Nyx Owl"): wise tufted sentinel owl with side-facing typing
 * - [AeginCompanionSpecies.SOVEREIGN_KEY] ("A + Key"): geometric monogram with 3D Y-axis spin when busy
 *
 * When busy, creature companions smoothly turn to face the side (right profile) and move their
 * two half-circle dome hands briskly up and down over a glowing holographic mini-keyboard.
 */
@Composable
fun AeginCompanionCanvas(
    species: AeginCompanionSpecies,
    phase: AeginMascotPhase,
    accentColor: Color,
    blinkProgress: Float,
    spinDegrees: Float,
    pulseProgress: Float,
    sideTurnProgress: Float = 0f,
    typingPhase: Float = 0f,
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
            AeginCompanionSpecies.CYBER_PUP ->
                drawCyberPup(phase, accentColor, blinkProgress, pulseProgress, sideTurnProgress, typingPhase)
            AeginCompanionSpecies.CYBER_FOX ->
                drawCyberFox(phase, accentColor, blinkProgress, pulseProgress, sideTurnProgress, typingPhase)
            AeginCompanionSpecies.NIGHT_OWL ->
                drawNightOwl(phase, accentColor, blinkProgress, pulseProgress, sideTurnProgress, typingPhase)
            AeginCompanionSpecies.SOVEREIGN_KEY ->
                drawSovereignKey(phase, accentColor, pulseProgress)
            AeginCompanionSpecies.CLASSIC_DOG ->
                drawCyberPup(phase, accentColor, blinkProgress, pulseProgress, sideTurnProgress, typingPhase)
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

/**
 * Unified obsidian-slate armor fill used identically across head, shoulders, arms, and dome hands
 * so every part of the companion has the exact same cohesive color tone.
 */
private val UNIFIED_BODY_FILL = Color(0xFF16243B)
private val SILVER_BODY_FILL = Color(0xFFD6DEE9)
private val SILVER_OUTLINE = Color(0xFF263448)

private fun unifiedArmorBrush(topY: Float, bottomY: Float): Brush = Brush.verticalGradient(
    colors = listOf(Color(0xFF1B2B46), Color(0xFF132036)),
    startY = topY,
    endY = bottomY
)

private fun silverArmorBrush(topY: Float, bottomY: Float): Brush = Brush.verticalGradient(
    colors = listOf(Color(0xFFF1F5F9), Color(0xFFB4C2D4)),
    startY = topY,
    endY = bottomY
)

/**
 * Draws a cute dome / half-circle hand (smooth curved top, flat bottom) matching the head's exact
 * armor tone and rim, with subtle finger-tip notch lines along the flat base.
 */
private fun DrawScope.drawDomeHand(
    centerBottom: Offset,
    halfWidth: Float,
    height: Float,
    teal: Brush,
    rimWidth: Float,
    alpha: Float = 1f,
    isSilverPup: Boolean = false
) {
    val left = centerBottom.x - halfWidth
    val right = centerBottom.x + halfWidth
    val bottom = centerBottom.y
    val top = bottom - height

    val handPath = Path().apply {
        moveTo(left, bottom)
        arcTo(
            rect = Rect(left = left, top = top, right = right, bottom = bottom + height * 0.08f),
            startAngleDegrees = 180f,
            sweepAngleDegrees = 180f,
            forceMoveTo = false
        )
        lineTo(right, bottom)
        close()
    }
    drawPath(
        path = handPath,
        brush = if (isSilverPup) silverArmorBrush(top, bottom) else unifiedArmorBrush(top, bottom),
        alpha = alpha
    )
    if (isSilverPup) {
        drawPath(
            path = handPath,
            color = SILVER_OUTLINE,
            alpha = alpha,
            style = Stroke(width = rimWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        // Subtle cute pink puppy toe-pad dots echoing the original robot dog's paws
        val padR = (halfWidth * 0.19f).coerceAtLeast(1.0f)
        for (offsetX in listOf(-0.42f, 0f, 0.42f)) {
            drawCircle(
                color = Color(0xFFF4A8C4).copy(alpha = alpha * 0.9f),
                radius = padR,
                center = Offset(centerBottom.x + halfWidth * offsetX, bottom - height * 0.24f)
            )
        }
    } else {
        drawPath(
            path = handPath,
            brush = teal,
            alpha = alpha,
            style = Stroke(width = rimWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        val tickH = height * 0.24f
        val tickStroke = (rimWidth * 0.65f).coerceAtLeast(1.0f)
        drawLine(
            brush = teal,
            start = Offset(centerBottom.x - halfWidth * 0.34f, bottom - tickH),
            end = Offset(centerBottom.x - halfWidth * 0.34f, bottom),
            strokeWidth = tickStroke,
            alpha = alpha * 0.85f,
            cap = StrokeCap.Round
        )
        drawLine(
            brush = teal,
            start = Offset(centerBottom.x + halfWidth * 0.34f, bottom - tickH),
            end = Offset(centerBottom.x + halfWidth * 0.34f, bottom),
            strokeWidth = tickStroke,
            alpha = alpha * 0.85f,
            cap = StrokeCap.Round
        )
    }
}

/**
 * Draws rounded shoulders matching the head's exact color tone (brushed silver for Aegi Pup,
 * obsidian-slate for Fox/Owl).
 */
private fun DrawScope.drawShoulders(
    teal: Brush,
    accent: Color,
    sideTurn: Float,
    isSilverPup: Boolean = false
) {
    val w = size.width
    val h = size.height
    val rimW = (w * 0.026f).coerceAtLeast(1.4f)
    val cx = w * (0.50f - 0.12f * sideTurn)
    val shoulderHalfW = w * (0.31f - 0.07f * sideTurn)
    val shoulderTop = h * 0.66f
    val torsoBottom = h * 0.94f

    val torso = Path().apply {
        moveTo(cx - shoulderHalfW, torsoBottom)
        cubicTo(
            cx - shoulderHalfW * 1.05f, shoulderTop + h * 0.02f,
            cx - shoulderHalfW * 0.55f, shoulderTop,
            cx, shoulderTop
        )
        cubicTo(
            cx + shoulderHalfW * 0.55f, shoulderTop,
            cx + shoulderHalfW * 1.05f, shoulderTop + h * 0.02f,
            cx + shoulderHalfW, torsoBottom
        )
        close()
    }
    if (isSilverPup) {
        drawPath(torso, silverArmorBrush(shoulderTop, torsoBottom))
        drawPath(torso, SILVER_OUTLINE, style = Stroke(width = rimW, cap = StrokeCap.Round, join = StrokeJoin.Round))
        // Subtle metallic collar band + glowing cyan chest core
        drawLine(
            color = Color(0xFF475569),
            start = Offset(cx - shoulderHalfW * 0.45f, shoulderTop + h * 0.04f),
            end = Offset(cx + shoulderHalfW * 0.45f, shoulderTop + h * 0.04f),
            strokeWidth = (w * 0.024f).coerceAtLeast(1.3f),
            cap = StrokeCap.Round
        )
    } else {
        drawPath(torso, unifiedArmorBrush(shoulderTop, torsoBottom))
        drawPath(torso, teal, style = Stroke(width = rimW, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    drawCircle(
        color = accent.copy(alpha = 0.85f),
        radius = (w * 0.030f).coerceAtLeast(1.4f),
        center = Offset(cx + w * 0.06f * sideTurn, h * 0.81f)
    )
}

/**
 * Draws the companion's two dome-shaped hands (curved top, flat bottom) and arms:
 * - When busy (`sideTurn > 0.08f`): reaches right toward the glowing holographic keyboard and
 *   moves both dome hands briskly up and down out-of-phase as if typing!
 * - When `HAPPY_SUCCESS`: raises both dome hands cheerfully!
 * - When `IDLE`: rests both dome hands calmly along the bottom-front in the exact same body tone!
 */
private fun DrawScope.drawArmsAndKeyboard(
    phase: AeginMascotPhase,
    teal: Brush,
    accent: Color,
    sideTurn: Float,
    typingPhase: Float,
    isSilverPup: Boolean = false
) {
    val w = size.width
    val h = size.height
    val rimW = (w * 0.022f).coerceAtLeast(1.2f)
    val armWidth = (w * 0.056f).coerceAtLeast(2.4f)
    val armFillColor = if (isSilverPup) SILVER_BODY_FILL else UNIFIED_BODY_FILL
    val handHalfW = (w * 0.070f).coerceAtLeast(3.2f)
    val handH = (h * 0.062f).coerceAtLeast(2.8f)

    if (sideTurn > 0.08f) {
        val alpha = sideTurn.coerceIn(0f, 1f)
        val angle = typingPhase * 2f * PI.toFloat()
        val backLift = ((sin(angle + PI.toFloat()) + 1f) * 0.5f)
        val frontLift = ((sin(angle) + 1f) * 0.5f)
        val maxLiftPx = h * 0.115f

        val kbLeft = w * 0.45f
        val kbTop = h * 0.80f
        val kbRight = w * 0.94f
        val kbBottom = h * 0.90f
        val kbPath = Path().apply {
            moveTo(kbLeft + w * 0.04f, kbTop)
            lineTo(kbRight, kbTop - h * 0.015f)
            lineTo(kbRight - w * 0.04f, kbBottom)
            lineTo(kbLeft, kbBottom + h * 0.01f)
            close()
        }
        drawOval(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.30f * alpha), Color.Transparent),
                center = Offset(w * 0.70f, h * 0.86f),
                radius = w * 0.27f
            ),
            topLeft = Offset(w * 0.42f, h * 0.75f),
            size = Size(w * 0.54f, h * 0.22f)
        )
        drawPath(kbPath, Color(0xFF071320).copy(alpha = 0.92f * alpha))
        drawPath(
            kbPath,
            accent.copy(alpha = 0.90f * alpha),
            style = Stroke(width = (w * 0.018f).coerceAtLeast(1.1f), join = StrokeJoin.Round)
        )

        val keyXs = listOf(0.53f, 0.63f, 0.73f, 0.82f)
        keyXs.forEachIndexed { idx, kx ->
            val pressed = if (idx < 2) (frontLift < 0.28f) else (backLift < 0.28f)
            drawRoundRect(
                color = (if (pressed) Color(0xFF64F6D2) else accent.copy(alpha = 0.38f)).copy(alpha = alpha),
                topLeft = Offset(w * kx, h * 0.832f),
                size = Size(w * 0.068f, h * 0.036f),
                cornerRadius = CornerRadius(2f, 2f)
            )
        }

        val shoulderBack = Offset(w * 0.44f, h * 0.73f)
        val backHandBase = Offset(x = w * 0.78f, y = h * 0.825f - backLift * maxLiftPx)
        val backArm = Path().apply {
            moveTo(shoulderBack.x, shoulderBack.y)
            quadraticTo(w * 0.60f, h * 0.81f, backHandBase.x - handHalfW * 0.4f, backHandBase.y - handH * 0.35f)
        }
        drawPath(backArm, armFillColor.copy(alpha = alpha), style = Stroke(width = armWidth, cap = StrokeCap.Round))
        if (isSilverPup) {
            drawPath(backArm, SILVER_OUTLINE.copy(alpha = alpha * 0.85f), style = Stroke(width = rimW * 0.85f, cap = StrokeCap.Round))
        } else {
            drawPath(backArm, teal, alpha = alpha * 0.9f, style = Stroke(width = rimW * 0.85f, cap = StrokeCap.Round))
        }
        drawDomeHand(backHandBase, handHalfW * 0.95f, handH * 0.95f, teal, rimW, alpha, isSilverPup)

        val shoulderFront = Offset(w * 0.28f, h * 0.74f)
        val frontHandBase = Offset(x = w * 0.60f, y = h * 0.835f - frontLift * maxLiftPx)
        val frontArm = Path().apply {
            moveTo(shoulderFront.x, shoulderFront.y)
            quadraticTo(w * 0.42f, h * 0.84f, frontHandBase.x - handHalfW * 0.4f, frontHandBase.y - handH * 0.35f)
        }
        drawPath(frontArm, armFillColor.copy(alpha = alpha), style = Stroke(width = armWidth, cap = StrokeCap.Round))
        if (isSilverPup) {
            drawPath(frontArm, SILVER_OUTLINE.copy(alpha = alpha * 0.9f), style = Stroke(width = rimW * 0.85f, cap = StrokeCap.Round))
        } else {
            drawPath(frontArm, teal, alpha = alpha, style = Stroke(width = rimW * 0.85f, cap = StrokeCap.Round))
        }
        drawDomeHand(frontHandBase, handHalfW, handH, teal, rimW, alpha, isSilverPup)

        val spark1 = typingPhase % 1f
        val spark2 = (typingPhase + 0.5f) % 1f
        drawCircle(
            color = Color(0xFF64F6D2).copy(alpha = (1f - spark1) * alpha),
            radius = (w * 0.020f).coerceAtLeast(1.1f),
            center = Offset(w * 0.64f, h * (0.76f - spark1 * 0.13f))
        )
        drawCircle(
            color = accent.copy(alpha = (1f - spark2) * alpha),
            radius = (w * 0.017f).coerceAtLeast(1.0f),
            center = Offset(w * 0.80f, h * (0.74f - spark2 * 0.13f))
        )
    } else if (phase == AeginMascotPhase.HAPPY_SUCCESS) {
        for (right in listOf(false, true)) {
            fun x(v: Float) = (if (right) (1f - v) else v) * w
            val arm = Path().apply {
                moveTo(x(0.24f), h * 0.76f)
                quadraticTo(x(0.15f), h * 0.69f, x(0.15f), h * 0.57f)
            }
            drawPath(arm, armFillColor, style = Stroke(width = armWidth, cap = StrokeCap.Round))
            if (isSilverPup) {
                drawPath(arm, SILVER_OUTLINE, style = Stroke(width = rimW * 0.85f, cap = StrokeCap.Round))
            } else {
                drawPath(arm, teal, style = Stroke(width = rimW * 0.85f, cap = StrokeCap.Round))
            }
            drawDomeHand(Offset(x(0.15f), h * 0.57f), handHalfW * 0.92f, handH * 0.92f, teal, rimW, 1f, isSilverPup)
        }
    } else {
        drawDomeHand(Offset(w * 0.25f, h * 0.88f), handHalfW * 1.05f, handH * 1.05f, teal, rimW, 1f, isSilverPup)
        drawDomeHand(Offset(w * 0.75f, h * 0.88f), handHalfW * 1.05f, handH * 1.05f, teal, rimW, 1f, isSilverPup)
    }
}

/**
 * Brushed-silver robot puppy matching Aegin's original `app_icon.png` mascot:
 * outward-angled cyan-glow ears with bronze clockwork gear rings, temple ear-hubs,
 * big glossy round puppy eyes (zero raccoon mask!), prominent silver snout with glossy black nose,
 * and unified brushed-silver shoulders & pink-pad dome hands.
 */
private fun DrawScope.drawCyberPup(
    phase: AeginMascotPhase,
    accent: Color,
    blinkProgress: Float,
    pulseProgress: Float,
    sideTurn: Float,
    typingPhase: Float
) {
    val w = size.width
    val h = size.height
    val teal = aeginTealBrush(w, h, phase)
    val outlineStroke = Stroke(width = (w * 0.024f).coerceAtLeast(1.3f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val cyanEarBrush = Brush.verticalGradient(
        colors = listOf(Color(0xFF76FFEA), Color(0xFF18C4E0)),
        startY = h * 0.08f,
        endY = h * 0.36f
    )

    // 1. Unified brushed-silver shoulders
    drawShoulders(teal, accent, sideTurn, isSilverPup = true)

    val typeNodY = if (sideTurn > 0.05f) (sin(typingPhase * 2f * PI.toFloat()) * h * 0.016f * sideTurn) else 0f
    val headShiftX = -w * 0.06f * sideTurn
    val headCx = w * 0.50f + headShiftX
    val faceTurnX = w * 0.145f * sideTurn
    val faceTurnY = h * 0.030f * sideTurn + typeNodY

    // 2. Outward-angled robot puppy ears with cyan inner glow + bronze clockwork gear ring
    for (right in listOf(false, true)) {
        val earShift = headShiftX + if (right) (-w * 0.09f * sideTurn) else (w * 0.04f * sideTurn)
        fun x(v: Float) = (if (right) (1f - v) else v) * w + earShift
        val earPath = Path().apply {
            moveTo(x(0.27f), h * 0.37f + typeNodY)
            cubicTo(x(0.14f), h * 0.26f + typeNodY, x(0.13f), h * 0.11f + typeNodY, x(0.22f), h * 0.09f + typeNodY)
            cubicTo(x(0.32f), h * 0.08f + typeNodY, x(0.41f), h * 0.17f + typeNodY, x(0.44f), h * 0.26f + typeNodY)
            close()
        }
        drawPath(earPath, silverArmorBrush(h * 0.08f, h * 0.38f))
        drawPath(earPath, SILVER_OUTLINE, style = outlineStroke)

        val innerEar = Path().apply {
            moveTo(x(0.27f), h * 0.33f + typeNodY)
            cubicTo(x(0.19f), h * 0.25f + typeNodY, x(0.18f), h * 0.15f + typeNodY, x(0.24f), h * 0.13f + typeNodY)
            cubicTo(x(0.30f), h * 0.12f + typeNodY, x(0.36f), h * 0.19f + typeNodY, x(0.38f), h * 0.25f + typeNodY)
            close()
        }
        drawPath(innerEar, cyanEarBrush)

        // Iconic bronze clockwork gear ring inside each ear
        val gx = x(0.275f)
        val gy = h * 0.225f + typeNodY
        val gr = (w * 0.036f).coerceAtLeast(1.6f)
        drawCircle(
            color = Color(0xFFBA8656),
            radius = gr,
            center = Offset(gx, gy),
            style = Stroke(width = (w * 0.015f).coerceAtLeast(1.0f))
        )
        drawCircle(
            color = Color(0xFFBA8656),
            radius = (gr * 0.36f).coerceAtLeast(0.8f),
            center = Offset(gx, gy)
        )
    }

    // 3. Temple bronze/cyan ear-hubs
    for (right in listOf(false, true)) {
        if (right && sideTurn > 0.55f) continue
        val hx = headCx + (if (right) w * 0.29f else -w * 0.29f)
        val hy = h * 0.48f + typeNodY
        drawOval(
            color = Color(0xFFB07E56),
            topLeft = Offset(hx - w * 0.042f, hy - h * 0.056f),
            size = Size(w * 0.084f, h * 0.112f)
        )
        drawOval(
            color = Color(0xFF40ECE0),
            topLeft = Offset(hx - w * 0.022f, hy - h * 0.034f),
            size = Size(w * 0.044f, h * 0.068f)
        )
        drawOval(
            color = SILVER_OUTLINE,
            topLeft = Offset(hx - w * 0.042f, hy - h * 0.056f),
            size = Size(w * 0.084f, h * 0.112f),
            style = outlineStroke
        )
    }

    // 4. Round brushed-silver robot puppy head
    val headTop = h * 0.20f + typeNodY
    val headBot = h * 0.72f + typeNodY
    val headLeftR = w * (0.29f - 0.02f * sideTurn)
    val headRightR = w * (0.29f + 0.03f * sideTurn)
    drawOval(
        brush = silverArmorBrush(headTop, headBot),
        topLeft = Offset(headCx - headLeftR, headTop),
        size = Size(headLeftR + headRightR, headBot - headTop)
    )
    drawOval(
        color = SILVER_OUTLINE,
        topLeft = Offset(headCx - headLeftR, headTop),
        size = Size(headLeftR + headRightR, headBot - headTop),
        style = outlineStroke
    )

    // Subtle metallic forehead seam lines
    val seamStroke = Stroke(width = (w * 0.012f).coerceAtLeast(0.8f), cap = StrokeCap.Round)
    val seamShift = faceTurnX * 0.55f
    drawLine(
        color = Color(0xFF64748B).copy(alpha = 0.55f),
        start = Offset(headCx - w * 0.11f + seamShift, headTop + h * 0.03f),
        end = Offset(headCx - w * 0.07f + seamShift, headTop + h * 0.17f),
        strokeWidth = seamStroke.width
    )
    drawLine(
        color = Color(0xFF64748B).copy(alpha = 0.55f),
        start = Offset(headCx + w * 0.11f + seamShift, headTop + h * 0.03f),
        end = Offset(headCx + w * 0.07f + seamShift, headTop + h * 0.17f),
        strokeWidth = seamStroke.width
    )

    // 5. Big glossy round puppy eyes (NO dark raccoon mask!)
    val eyeSpread = w * (0.125f - 0.042f * sideTurn)
    val eyesCx = headCx + faceTurnX
    val eyesCy = h * 0.455f + faceTurnY
    val eyeR = w * 0.076f
    val centers = listOf(Offset(eyesCx - eyeSpread, eyesCy), Offset(eyesCx + eyeSpread, eyesCy))
    when (phase) {
        AeginMascotPhase.HAPPY_SUCCESS -> {
            val happyStroke = Stroke(width = (w * 0.026f).coerceAtLeast(1.6f), cap = StrokeCap.Round)
            for (c in centers) {
                drawArc(
                    color = SILVER_OUTLINE,
                    startAngle = 200f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(c.x - eyeR * 0.85f, c.y - eyeR * 0.45f),
                    size = Size(eyeR * 1.7f, eyeR * 1.2f),
                    style = happyStroke
                )
            }
        }
        AeginMascotPhase.OFFLINE_LOCAL -> {
            val restStroke = Stroke(width = (w * 0.022f).coerceAtLeast(1.4f), cap = StrokeCap.Round)
            for (c in centers) {
                drawArc(
                    color = SILVER_OUTLINE,
                    startAngle = 20f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(c.x - eyeR * 0.85f, c.y - eyeR * 0.25f),
                    size = Size(eyeR * 1.7f, eyeR * 1.0f),
                    style = restStroke
                )
            }
        }
        else -> {
            val openFactor = (1f - blinkProgress * 0.92f).coerceIn(0.08f, 1f)
            val gazeDx = eyeR * 0.25f * sideTurn
            val gazeDy = eyeR * 0.22f * sideTurn
            centers.forEachIndexed { idx, c ->
                val rx = if (idx == 1) eyeR * (1f - 0.28f * sideTurn) else eyeR
                val ry = eyeR * 1.05f * openFactor
                // Light silver socket rim
                drawOval(
                    color = Color(0xFFE2E8F0),
                    topLeft = Offset(c.x - rx * 1.15f, c.y - eyeR * 1.15f),
                    size = Size(rx * 2.30f, eyeR * 2.30f)
                )
                drawOval(
                    color = Color(0xFF334155),
                    topLeft = Offset(c.x - rx * 1.15f, c.y - eyeR * 1.15f),
                    size = Size(rx * 2.30f, eyeR * 2.30f),
                    style = Stroke(width = (w * 0.015f).coerceAtLeast(1.0f))
                )
                // Glossy obsidian-black puppy iris
                drawOval(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color(0xFF0E121C), Color(0xFF2B223B)),
                        startY = c.y - ry,
                        endY = c.y + ry
                    ),
                    topLeft = Offset(c.x - rx * 0.92f, c.y - ry * 0.92f),
                    size = Size(rx * 1.84f, ry * 1.84f)
                )
                // Sparkling white double catchlights
                if (openFactor > 0.45f) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.96f),
                        radius = (rx * 0.30f).coerceAtLeast(1.1f),
                        center = Offset(c.x - rx * 0.25f + gazeDx, c.y - ry * 0.28f + gazeDy)
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.85f),
                        radius = (rx * 0.14f).coerceAtLeast(0.7f),
                        center = Offset(c.x + rx * 0.26f + gazeDx * 0.5f, c.y + ry * 0.24f + gazeDy * 0.5f)
                    )
                }
            }
        }
    }

    // 6. Prominent rounded silver puppy snout / muzzle!
    val snoutCx = eyesCx + w * 0.045f * sideTurn
    val snoutCy = h * 0.605f + faceTurnY
    val snoutRx = w * (0.150f - 0.020f * sideTurn)
    val snoutRy = h * 0.098f
    drawOval(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFFF8FAFC), Color(0xFFC4D0DE)),
            startY = snoutCy - snoutRy,
            endY = snoutCy + snoutRy
        ),
        topLeft = Offset(snoutCx - snoutRx, snoutCy - snoutRy),
        size = Size(snoutRx * 2f, snoutRy * 2f)
    )
    drawOval(
        color = Color(0xFF334155),
        topLeft = Offset(snoutCx - snoutRx, snoutCy - snoutRy),
        size = Size(snoutRx * 2f, snoutRy * 2f),
        style = Stroke(width = (w * 0.015f).coerceAtLeast(1.0f))
    )

    // Glossy black oval puppy nose
    val noseRx = w * (0.056f - 0.010f * sideTurn)
    val noseRy = h * 0.036f
    val noseCy = snoutCy - snoutRy * 0.34f
    val noseCx = snoutCx + w * 0.025f * sideTurn
    drawOval(
        color = Color(0xFF0F172A),
        topLeft = Offset(noseCx - noseRx, noseCy - noseRy),
        size = Size(noseRx * 2f, noseRy * 2f)
    )
    drawOval(
        color = Color.White.copy(alpha = 0.68f),
        topLeft = Offset(noseCx - noseRx * 0.55f, noseCy - noseRy * 0.62f),
        size = Size(noseRx * 0.72f, noseRy * 0.45f)
    )
    // Cute puppy mouth curve
    val mouthStroke = Stroke(width = (w * 0.015f).coerceAtLeast(1.0f), cap = StrokeCap.Round)
    drawLine(
        color = SILVER_OUTLINE,
        start = Offset(noseCx, noseCy + noseRy),
        end = Offset(noseCx, noseCy + noseRy + h * 0.024f),
        strokeWidth = mouthStroke.width,
        cap = StrokeCap.Round
    )
    drawArc(
        color = SILVER_OUTLINE,
        startAngle = 10f,
        sweepAngle = 155f,
        useCenter = false,
        topLeft = Offset(noseCx - w * 0.058f, noseCy + noseRy),
        size = Size(w * 0.058f, h * 0.044f),
        style = mouthStroke
    )
    if (sideTurn < 0.7f) {
        drawArc(
            color = SILVER_OUTLINE.copy(alpha = 1f - sideTurn),
            startAngle = 15f,
            sweepAngle = 155f,
            useCenter = false,
            topLeft = Offset(noseCx, noseCy + noseRy),
            size = Size(w * 0.058f, h * 0.044f),
            style = mouthStroke
        )
    }

    // 7. Unified brushed-silver dome hands (with cute pink puppy pads) + holographic typing keyboard!
    drawArmsAndKeyboard(phase, teal, accent, sideTurn, typingPhase, isSilverPup = true)
}

private fun DrawScope.drawCyberFox(
    phase: AeginMascotPhase,
    accent: Color,
    blinkProgress: Float,
    pulseProgress: Float,
    sideTurn: Float,
    typingPhase: Float
) {
    val w = size.width
    val h = size.height
    val teal = aeginTealBrush(w, h, phase)
    val rimStroke = Stroke(width = (w * 0.030f).coerceAtLeast(1.6f), cap = StrokeCap.Round, join = StrokeJoin.Round)

    drawShoulders(teal, accent, sideTurn)

    val typeNodY = if (sideTurn > 0.05f) (sin(typingPhase * 2f * PI.toFloat()) * h * 0.016f * sideTurn) else 0f
    val headShiftX = -w * 0.06f * sideTurn
    val headCx = w * 0.50f + headShiftX
    val faceTurnX = w * 0.145f * sideTurn
    val faceTurnY = h * 0.032f * sideTurn + typeNodY

    // Tall pointed cyber-fox ears
    for (right in listOf(false, true)) {
        val earShift = headShiftX + if (right) (-w * 0.09f * sideTurn) else (w * 0.04f * sideTurn)
        fun x(v: Float) = (if (right) (1f - v) else v) * w + earShift
        val earPath = Path().apply {
            moveTo(x(0.22f), h * 0.37f + typeNodY)
            lineTo(x(0.21f), h * 0.07f + typeNodY)
            lineTo(x(0.45f), h * 0.24f + typeNodY)
            close()
        }
        drawPath(earPath, unifiedArmorBrush(h * 0.07f, h * 0.37f))
        drawPath(earPath, teal, style = rimStroke)

        val inner = Path().apply {
            moveTo(x(0.26f), h * 0.31f + typeNodY)
            lineTo(x(0.26f), h * 0.14f + typeNodY)
            lineTo(x(0.40f), h * 0.25f + typeNodY)
            close()
        }
        drawPath(inner, teal)
    }

    val headTop = h * 0.21f + typeNodY
    val headBot = h * 0.72f + typeNodY
    val headPath = Path().apply {
        moveTo(headCx, headTop)
        lineTo(headCx + w * (0.30f + 0.05f * sideTurn), h * 0.38f + typeNodY)
        quadraticTo(headCx + w * (0.33f + 0.05f * sideTurn), h * 0.48f + typeNodY, headCx + w * (0.25f + 0.05f * sideTurn), h * 0.57f + typeNodY)
        lineTo(headCx + faceTurnX * 0.65f, headBot)
        lineTo(headCx - w * (0.25f - 0.03f * sideTurn), h * 0.57f + typeNodY)
        quadraticTo(headCx - w * (0.33f - 0.04f * sideTurn), h * 0.48f + typeNodY, headCx - w * (0.30f - 0.04f * sideTurn), h * 0.38f + typeNodY)
        close()
    }
    drawPath(headPath, unifiedArmorBrush(headTop, headBot))
    drawPath(headPath, teal, style = rimStroke)

    val visorCx = headCx + faceTurnX * 0.85f
    val visorHalfW = w * (0.23f - 0.04f * sideTurn)
    val visor = Path().apply {
        moveTo(visorCx - visorHalfW, h * 0.40f + faceTurnY * 0.45f)
        lineTo(visorCx, h * 0.35f + faceTurnY * 0.45f)
        lineTo(visorCx + visorHalfW, h * 0.40f + faceTurnY * 0.45f)
        lineTo(visorCx + visorHalfW * 0.75f, h * 0.56f + faceTurnY * 0.45f)
        lineTo(visorCx, h * 0.62f + faceTurnY * 0.45f)
        lineTo(visorCx - visorHalfW * 0.75f, h * 0.56f + faceTurnY * 0.45f)
        close()
    }
    drawPath(visor, Color(0xFF070C16))
    drawPath(visor, accent.copy(alpha = 0.52f), style = Stroke(width = (w * 0.013f).coerceAtLeast(1f)))

    val eyeSpread = w * (0.105f - 0.038f * sideTurn)
    val eyesCx = headCx + faceTurnX
    val eyesCy = h * 0.46f + faceTurnY
    drawExpressiveEyes(
        leftCenter = Offset(eyesCx - eyeSpread, eyesCy),
        rightCenter = Offset(eyesCx + eyeSpread, eyesCy),
        eyeRadiusX = w * 0.050f,
        eyeRadiusY = h * 0.046f,
        phase = phase,
        accent = accent,
        blinkProgress = blinkProgress,
        pulseProgress = pulseProgress,
        sideTurn = sideTurn
    )

    val noseCx = eyesCx + w * 0.05f * sideTurn
    val nose = Path().apply {
        moveTo(noseCx - w * 0.028f, h * 0.55f + faceTurnY)
        lineTo(noseCx + w * 0.028f, h * 0.55f + faceTurnY)
        lineTo(noseCx + w * 0.01f * sideTurn, h * 0.59f + faceTurnY)
        close()
    }
    drawPath(nose, Color(0xFF64F6D2))

    drawArmsAndKeyboard(phase, teal, accent, sideTurn, typingPhase)
}

private fun DrawScope.drawNightOwl(
    phase: AeginMascotPhase,
    accent: Color,
    blinkProgress: Float,
    pulseProgress: Float,
    sideTurn: Float,
    typingPhase: Float
) {
    val w = size.width
    val h = size.height
    val teal = aeginTealBrush(w, h, phase)
    val rimStroke = Stroke(width = (w * 0.030f).coerceAtLeast(1.6f), cap = StrokeCap.Round, join = StrokeJoin.Round)

    drawShoulders(teal, accent, sideTurn)

    val typeNodY = if (sideTurn > 0.05f) (sin(typingPhase * 2f * PI.toFloat()) * h * 0.016f * sideTurn) else 0f
    val headShiftX = -w * 0.06f * sideTurn
    val headCx = w * 0.50f + headShiftX
    val faceTurnX = w * 0.145f * sideTurn
    val faceTurnY = h * 0.032f * sideTurn + typeNodY

    val headTop = h * 0.21f + typeNodY
    val headBot = h * 0.72f + typeNodY
    val headPath = Path().apply {
        moveTo(headCx, headTop)
        lineTo(headCx + w * (0.23f - 0.04f * sideTurn), h * 0.11f + typeNodY)
        lineTo(headCx + w * (0.28f + 0.03f * sideTurn), h * 0.32f + typeNodY)
        cubicTo(headCx + w * 0.32f, h * 0.49f + typeNodY, headCx + w * 0.22f, headBot, headCx, headBot)
        cubicTo(headCx - w * 0.22f, headBot, headCx - w * 0.32f, h * 0.49f + typeNodY, headCx - w * 0.28f, h * 0.32f + typeNodY)
        lineTo(headCx - w * (0.23f - 0.03f * sideTurn), h * 0.11f + typeNodY)
        close()
    }
    drawPath(headPath, unifiedArmorBrush(headTop, headBot))
    drawPath(headPath, teal, style = rimStroke)

    val eyeSpread = w * (0.115f - 0.040f * sideTurn)
    val eyesCx = headCx + faceTurnX
    val eyesCy = h * 0.44f + faceTurnY
    val opticR = w * 0.110f
    val leftOptic = Offset(eyesCx - eyeSpread, eyesCy)
    val rightOptic = Offset(eyesCx + eyeSpread, eyesCy)
    for ((idx, c) in listOf(leftOptic, rightOptic).withIndex()) {
        val rScale = if (idx == 1) (1f - 0.18f * sideTurn) else 1f
        drawOval(
            color = Color(0xFF070C16),
            topLeft = Offset(c.x - opticR * rScale, c.y - opticR),
            size = Size(opticR * 2f * rScale, opticR * 2f)
        )
        drawOval(
            brush = teal,
            topLeft = Offset(c.x - opticR * rScale, c.y - opticR),
            size = Size(opticR * 2f * rScale, opticR * 2f),
            style = Stroke(width = (w * 0.020f).coerceAtLeast(1.3f))
        )
    }

    drawExpressiveEyes(
        leftCenter = leftOptic,
        rightCenter = rightOptic,
        eyeRadiusX = w * 0.055f,
        eyeRadiusY = h * 0.055f,
        phase = phase,
        accent = accent,
        blinkProgress = blinkProgress,
        pulseProgress = pulseProgress,
        sideTurn = sideTurn
    )

    val beakCx = eyesCx + w * 0.05f * sideTurn
    val beak = Path().apply {
        moveTo(beakCx, h * 0.49f + faceTurnY)
        lineTo(beakCx + w * (0.040f + 0.025f * sideTurn), h * 0.545f + faceTurnY)
        lineTo(beakCx, h * 0.605f + faceTurnY)
        lineTo(beakCx - w * (0.040f - 0.015f * sideTurn), h * 0.545f + faceTurnY)
        close()
    }
    drawPath(beak, Color(0xFF38BDF8))

    drawArmsAndKeyboard(phase, teal, accent, sideTurn, typingPhase)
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

    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(accent.copy(alpha = 0.24f + 0.12f * pulseProgress), Color.Transparent),
            center = Offset(w * 0.5f, h * 0.52f),
            radius = w * 0.45f
        ),
        radius = w * 0.45f,
        center = Offset(w * 0.5f, h * 0.52f)
    )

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

    val inner = Path().apply {
        moveTo(pt(396f, 608f).x, pt(396f, 608f).y)
        lineTo(pt(512f, 404f).x, pt(512f, 404f).y)
        lineTo(pt(628f, 608f).x, pt(628f, 608f).y)
    }
    drawPath(inner, teal, style = stroke)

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
    pulseProgress: Float,
    sideTurn: Float = 0f
) {
    val centers = listOf(leftCenter, rightCenter)
    when (phase) {
        AeginMascotPhase.HAPPY_SUCCESS -> {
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
            val gazeDx = eyeRadiusX * 0.35f * sideTurn
            val gazeDy = ry * 0.28f * sideTurn
            centers.forEachIndexed { idx, c ->
                // Far-side right eye foreshortens in perspective when facing right
                val rx = if (idx == 1) eyeRadiusX * (1f - 0.28f * sideTurn) else eyeRadiusX
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.34f + 0.16f * pulseProgress), Color.Transparent),
                        center = c,
                        radius = rx * 1.75f
                    ),
                    radius = rx * 1.75f,
                    center = c
                )
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(eyeColorTop, eyeColorBottom),
                        startY = c.y - ry,
                        endY = c.y + ry
                    ),
                    topLeft = Offset(c.x - rx, c.y - ry),
                    size = Size(rx * 2f, ry * 2f),
                    cornerRadius = CornerRadius(rx, ry)
                )
                if (openFactor > 0.45f) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.92f),
                        radius = (rx * 0.30f).coerceAtLeast(1.0f),
                        center = Offset(c.x - rx * 0.16f + gazeDx, c.y - ry * 0.25f + gazeDy)
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.72f),
                        radius = (rx * 0.14f).coerceAtLeast(0.7f),
                        center = Offset(c.x + rx * 0.26f + gazeDx * 0.5f, c.y + ry * 0.28f + gazeDy * 0.5f)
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
            val sparkleAlpha = 0.65f + 0.35f * pulseProgress
            drawSparkle(Offset(w * 0.14f, h * 0.20f), w * 0.055f, Color(0xFF64F6D2).copy(alpha = sparkleAlpha))
            drawSparkle(Offset(w * 0.87f, h * 0.22f), w * 0.048f, Color(0xFF34D399).copy(alpha = sparkleAlpha))
        }
        AeginMascotPhase.SELF_HEALING -> {
            val cx = w * 0.84f
            val cy = h * 0.24f
            val r = w * 0.10f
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
            drawPath(shield, Color(0xFF34D399), style = Stroke(width = (w * 0.020f).coerceAtLeast(1.2f)))
        }
        AeginMascotPhase.FORGING_PLUGIN -> {
            val angle = pulseProgress * 2f * PI.toFloat()
            val sx = w * 0.84f + cos(angle) * w * 0.03f
            val sy = h * 0.20f + sin(angle) * h * 0.03f
            drawSparkle(Offset(sx, sy), w * 0.058f, Color(0xFFFBBF24))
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
