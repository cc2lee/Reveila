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

private fun unifiedArmorBrush(topY: Float, bottomY: Float): Brush = Brush.verticalGradient(
    colors = listOf(Color(0xFF1B2B46), Color(0xFF132036)),
    startY = topY,
    endY = bottomY
)

/**
 * Draws a cute dome / half-circle hand (smooth curved top, flat bottom) matching the head's exact
 * armor tone and teal rim, with subtle finger-tip notch lines along the flat base.
 */
private fun DrawScope.drawDomeHand(
    centerBottom: Offset,
    halfWidth: Float,
    height: Float,
    teal: Brush,
    rimWidth: Float,
    alpha: Float = 1f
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
        brush = unifiedArmorBrush(top, bottom),
        alpha = alpha
    )
    drawPath(
        path = handPath,
        brush = teal,
        alpha = alpha,
        style = Stroke(width = rimWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
    // Two tiny subtle paw/finger notch ticks on the flat underside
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

/**
 * Draws rounded obsidian shoulders matching the head's exact color tone.
 */
private fun DrawScope.drawShoulders(
    teal: Brush,
    accent: Color,
    sideTurn: Float
) {
    val w = size.width
    val h = size.height
    val rimW = (w * 0.028f).coerceAtLeast(1.5f)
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
    drawPath(torso, unifiedArmorBrush(shoulderTop, torsoBottom))
    drawPath(torso, teal, style = Stroke(width = rimW, cap = StrokeCap.Round, join = StrokeJoin.Round))

    // Glowing sovereign chest core dot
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
 * - When `IDLE`: rests both dome hands calmly on the lower front/sides in the exact same body tone!
 */
private fun DrawScope.drawArmsAndKeyboard(
    phase: AeginMascotPhase,
    teal: Brush,
    accent: Color,
    sideTurn: Float,
    typingPhase: Float
) {
    val w = size.width
    val h = size.height
    val rimW = (w * 0.024f).coerceAtLeast(1.3f)
    val armWidth = (w * 0.056f).coerceAtLeast(2.4f)
    val handHalfW = (w * 0.070f).coerceAtLeast(3.2f)
    val handH = (h * 0.062f).coerceAtLeast(2.8f)

    if (sideTurn > 0.08f) {
        val alpha = sideTurn.coerceIn(0f, 1f)
        val angle = typingPhase * 2f * PI.toFloat()
        // Smooth up-and-down vertical typing lift (0 = touching keyboard, 1 = lifted up)
        val backLift = ((sin(angle + PI.toFloat()) + 1f) * 0.5f)
        val frontLift = ((sin(angle) + 1f) * 0.5f)
        val maxLiftPx = h * 0.115f

        // 1. Glowing Holographic Mini-Keyboard on the right side in front of the side-facing mascot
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

        // Glowing keycaps lighting up whenever a hand taps down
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

        // 2. Back arm + dome hand (further right on keyboard, moving straight up & down)
        val shoulderBack = Offset(w * 0.44f, h * 0.73f)
        val backHandBase = Offset(
            x = w * 0.78f,
            y = h * 0.825f - backLift * maxLiftPx
        )
        val backArm = Path().apply {
            moveTo(shoulderBack.x, shoulderBack.y)
            quadraticTo(w * 0.60f, h * 0.81f, backHandBase.x - handHalfW * 0.4f, backHandBase.y - handH * 0.35f)
        }
        drawPath(backArm, UNIFIED_BODY_FILL.copy(alpha = alpha), style = Stroke(width = armWidth, cap = StrokeCap.Round))
        drawPath(backArm, teal, alpha = alpha * 0.9f, style = Stroke(width = rimW * 0.85f, cap = StrokeCap.Round))
        drawDomeHand(backHandBase, handHalfW * 0.95f, handH * 0.95f, teal, rimW, alpha)

        // 3. Front arm + dome hand (near side of keyboard, moving straight up & down out-of-phase)
        val shoulderFront = Offset(w * 0.28f, h * 0.74f)
        val frontHandBase = Offset(
            x = w * 0.60f,
            y = h * 0.835f - frontLift * maxLiftPx
        )
        val frontArm = Path().apply {
            moveTo(shoulderFront.x, shoulderFront.y)
            quadraticTo(w * 0.42f, h * 0.84f, frontHandBase.x - handHalfW * 0.4f, frontHandBase.y - handH * 0.35f)
        }
        drawPath(frontArm, UNIFIED_BODY_FILL.copy(alpha = alpha), style = Stroke(width = armWidth, cap = StrokeCap.Round))
        drawPath(frontArm, teal, alpha = alpha, style = Stroke(width = rimW * 0.85f, cap = StrokeCap.Round))
        drawDomeHand(frontHandBase, handHalfW, handH, teal, rimW, alpha)

        // 4. Tiny glowing keystroke sparks rising off the keyboard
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
        // Both dome hands raised cheerfully!
        for (right in listOf(false, true)) {
            fun x(v: Float) = (if (right) (1f - v) else v) * w
            val arm = Path().apply {
                moveTo(x(0.24f), h * 0.76f)
                quadraticTo(x(0.15f), h * 0.69f, x(0.15f), h * 0.57f)
            }
            drawPath(arm, UNIFIED_BODY_FILL, style = Stroke(width = armWidth, cap = StrokeCap.Round))
            drawPath(arm, teal, style = Stroke(width = rimW * 0.85f, cap = StrokeCap.Round))
            drawDomeHand(Offset(x(0.15f), h * 0.57f), handHalfW * 0.92f, handH * 0.92f, teal, rimW)
        }
    } else {
        // Calm resting half-circle dome hands tucked nicely along the bottom-front in matching body color
        drawDomeHand(Offset(w * 0.25f, h * 0.88f), handHalfW * 1.05f, handH * 1.05f, teal, rimW)
        drawDomeHand(Offset(w * 0.75f, h * 0.88f), handHalfW * 1.05f, handH * 1.05f, teal, rimW)
    }
}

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
    val rimWidth = (w * 0.032f).coerceAtLeast(1.6f)
    val rimStroke = Stroke(width = rimWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)

    // 1. Unified-color shoulders
    drawShoulders(teal, accent, sideTurn)

    // Energetic subtle head nod while typing + true right-facing side profile shift
    val typeNodY = if (sideTurn > 0.05f) (sin(typingPhase * 2f * PI.toFloat()) * h * 0.016f * sideTurn) else 0f
    val headShiftX = -w * 0.06f * sideTurn
    val headCx = w * 0.50f + headShiftX
    // True side-facing shift: face features turn strongly toward the right edge of the head!
    val faceTurnX = w * 0.145f * sideTurn
    val faceTurnY = h * 0.032f * sideTurn + typeNodY

    // 2. Perky rounded pup ears (far right ear tucks behind/closer as head turns right)
    val leftEarOffsetX = w * 0.04f * sideTurn
    val rightEarOffsetX = -w * 0.09f * sideTurn
    for (right in listOf(false, true)) {
        val earShift = headShiftX + if (right) rightEarOffsetX else leftEarOffsetX
        val earScaleY = if (right) (1f - 0.10f * sideTurn) else 1f
        fun x(v: Float) = (if (right) (1f - v) else v) * w + earShift
        fun y(v: Float) = h * (0.28f - (0.28f - v) * earScaleY) + typeNodY
        val earPath = Path().apply {
            moveTo(x(0.25f), y(0.34f))
            cubicTo(x(0.20f), y(0.19f), x(0.24f), y(0.08f), x(0.33f), y(0.11f))
            cubicTo(x(0.40f), y(0.14f), x(0.44f), y(0.22f), x(0.45f), y(0.28f))
            close()
        }
        drawPath(earPath, unifiedArmorBrush(h * 0.08f, h * 0.36f))
        drawPath(earPath, teal, style = rimStroke)

        val innerEar = Path().apply {
            moveTo(x(0.28f), y(0.30f))
            cubicTo(x(0.25f), y(0.21f), x(0.28f), y(0.14f), x(0.33f), y(0.16f))
            cubicTo(x(0.37f), y(0.18f), x(0.40f), y(0.23f), x(0.40f), y(0.28f))
            close()
        }
        drawPath(innerEar, teal)
    }

    // 3. Chibi pup head (slightly elongates forward on the right snout when turned to the side!)
    val headLeftR = w * (0.31f - 0.03f * sideTurn)
    val headRightR = w * (0.31f + 0.04f * sideTurn)
    val headTop = h * 0.21f + typeNodY
    val headBot = h * 0.72f + typeNodY
    val headPath = Path().apply {
        moveTo(headCx, headTop)
        cubicTo(headCx + headRightR * 0.68f, headTop, headCx + headRightR, h * 0.31f + typeNodY, headCx + headRightR, h * 0.47f + typeNodY)
        cubicTo(headCx + headRightR, h * 0.61f + typeNodY, headCx + headRightR * 0.65f, headBot, headCx, headBot)
        cubicTo(headCx - headLeftR * 0.65f, headBot, headCx - headLeftR, h * 0.61f + typeNodY, headCx - headLeftR, h * 0.46f + typeNodY)
        cubicTo(headCx - headLeftR, h * 0.31f + typeNodY, headCx - headLeftR * 0.68f, headTop, headCx, headTop)
        close()
    }
    drawPath(headPath, unifiedArmorBrush(headTop, headBot))
    drawPath(headPath, teal, style = rimStroke)

    // 4. Sleek obsidian visor faceplate wrapping around to the right side in profile
    val visorW = w * (0.48f - 0.09f * sideTurn)
    val visorH = h * 0.26f
    val visorLeft = headCx - visorW / 2f + faceTurnX * 0.85f
    val visorTop = h * 0.34f + faceTurnY * 0.45f
    drawRoundRect(
        color = Color(0xFF070C16),
        topLeft = Offset(visorLeft, visorTop),
        size = Size(visorW, visorH),
        cornerRadius = CornerRadius(visorH * 0.48f, visorH * 0.48f)
    )
    drawRoundRect(
        color = accent.copy(alpha = 0.55f),
        topLeft = Offset(visorLeft, visorTop),
        size = Size(visorW, visorH),
        cornerRadius = CornerRadius(visorH * 0.48f, visorH * 0.48f),
        style = Stroke(width = (w * 0.013f).coerceAtLeast(1.0f))
    )

    // 5. Forehead mini "A" crest turned with the face
    val aCx = headCx + faceTurnX * 0.68f
    val aPath = Path().apply {
        moveTo(aCx - w * 0.034f * (1f - 0.25f * sideTurn), h * 0.305f + typeNodY)
        lineTo(aCx, h * 0.252f + typeNodY)
        lineTo(aCx + w * 0.034f * (1f - 0.25f * sideTurn), h * 0.305f + typeNodY)
    }
    drawPath(
        path = aPath,
        color = Color(0xFF64F6D2),
        style = Stroke(width = (w * 0.018f).coerceAtLeast(1.2f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    )

    // 6. Side-facing eyes (in perspective: near eye stays full width, far right eye narrows slightly)
    val eyeSpread = w * (0.105f - 0.038f * sideTurn)
    val eyesCx = headCx + faceTurnX
    val eyesCy = h * 0.455f + faceTurnY
    drawExpressiveEyes(
        leftCenter = Offset(eyesCx - eyeSpread, eyesCy),
        rightCenter = Offset(eyesCx + eyeSpread, eyesCy),
        eyeRadiusX = w * 0.048f,
        eyeRadiusY = h * 0.056f,
        phase = phase,
        accent = accent,
        blinkProgress = blinkProgress,
        pulseProgress = pulseProgress,
        sideTurn = sideTurn
    )

    // 7. Cute puppy nose & friendly smile turned to the right side!
    val noseCx = eyesCx + w * 0.045f * sideTurn
    val noseCy = h * 0.525f + faceTurnY
    drawCircle(
        color = Color(0xFF56EEE2),
        radius = (w * 0.020f).coerceAtLeast(1.2f),
        center = Offset(noseCx, noseCy)
    )
    val smileStroke = Stroke(width = (w * 0.016f).coerceAtLeast(1.1f), cap = StrokeCap.Round)
    drawArc(
        color = Color(0xFF56EEE2).copy(alpha = 0.9f),
        startAngle = 10f,
        sweepAngle = 155f,
        useCenter = false,
        topLeft = Offset(noseCx - w * 0.052f, noseCy),
        size = Size(w * 0.052f, h * 0.040f),
        style = smileStroke
    )
    if (sideTurn < 0.7f) {
        drawArc(
            color = Color(0xFF56EEE2).copy(alpha = 0.9f * (1f - sideTurn)),
            startAngle = 15f,
            sweepAngle = 155f,
            useCenter = false,
            topLeft = Offset(noseCx, noseCy),
            size = Size(w * 0.052f, h * 0.040f),
            style = smileStroke
        )
    }

    // 8. Rosy cyber cheek on the visible side
    val cheekAlpha = if (phase == AeginMascotPhase.HAPPY_SUCCESS) 0.55f else 0.28f
    drawOval(
        color = Color(0xFFF472B6).copy(alpha = cheekAlpha),
        topLeft = Offset(visorLeft + w * 0.025f, noseCy - h * 0.008f),
        size = Size(w * 0.052f, h * 0.028f)
    )
    if (sideTurn < 0.4f) {
        drawOval(
            color = Color(0xFFF472B6).copy(alpha = cheekAlpha * (1f - sideTurn * 2.5f)),
            topLeft = Offset(visorLeft + visorW - w * 0.078f, noseCy - h * 0.008f),
            size = Size(w * 0.052f, h * 0.028f)
        )
    }

    // 9. Unified-tone dome hands + holographic typing keyboard!
    drawArmsAndKeyboard(phase, teal, accent, sideTurn, typingPhase)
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
