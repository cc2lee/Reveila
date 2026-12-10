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
 * - [AeginCompanionSpecies.CYBER_PUP] ("Aegi Pup"): chibi cyber-pup with shoulders, arms & side-typing
 * - [AeginCompanionSpecies.CYBER_FOX] ("Lumi Fox"): sleek angular cyber-fox with side-typing
 * - [AeginCompanionSpecies.NIGHT_OWL] ("Nyx Owl"): wise tufted sentinel owl with side-typing
 * - [AeginCompanionSpecies.SOVEREIGN_KEY] ("A + Key"): geometric monogram with 3D Y-axis spin when busy
 *
 * When busy (inference / forging / self-healing), creature companions smoothly turn to a 3/4
 * side profile and rapidly type on a glowing holographic mini-keyboard with alternating paws.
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

private fun armorBrush(h: Float): Brush = Brush.verticalGradient(
    colors = listOf(Color(0xFF1E2E4A), Color(0xFF0E1729)),
    startY = h * 0.10f,
    endY = h * 0.92f
)

/**
 * Draws cute rounded obsidian shoulders & chest core beneath the creature head.
 * Shifts slightly left as the companion turns 3/4 to the right to face the holographic keyboard.
 */
private fun DrawScope.drawShoulders(
    teal: Brush,
    armor: Brush,
    accent: Color,
    sideTurn: Float
) {
    val w = size.width
    val h = size.height
    val rimW = (w * 0.028f).coerceAtLeast(1.5f)
    val cx = w * (0.50f - 0.09f * sideTurn)
    val shoulderHalfW = w * (0.31f - 0.05f * sideTurn)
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
    drawPath(torso, armor)
    drawPath(torso, teal, style = Stroke(width = rimW, cap = StrokeCap.Round, join = StrokeJoin.Round))

    // Glowing sovereign chest core dot
    drawCircle(
        color = accent.copy(alpha = 0.85f),
        radius = (w * 0.032f).coerceAtLeast(1.5f),
        center = Offset(cx + w * 0.04f * sideTurn, h * 0.81f)
    )
}

/**
 * Draws articulated arms/paws + glowing holographic mini-keyboard when busy,
 * or cheerful raised paws on [AeginMascotPhase.HAPPY_SUCCESS], or relaxed side paws when idle.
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
    val armStroke = Stroke(width = (w * 0.058f).coerceAtLeast(2.6f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val armOutline = Color(0xFF1E2E4A)
    val pawRadius = (w * 0.046f).coerceAtLeast(2.1f)

    if (sideTurn > 0.08f) {
        val alpha = sideTurn.coerceIn(0f, 1f)
        val angle = typingPhase * 2f * PI.toFloat()
        val leftTap = sin(angle)      // -1..1
        val rightTap = sin(angle + PI.toFloat()) // opposite phase

        // 1. Glowing Holographic Mini-Keyboard tilted at lower-right
        val kbLeft = w * 0.44f
        val kbTop = h * 0.77f
        val kbRight = w * 0.93f
        val kbBottom = h * 0.89f
        val kbPath = Path().apply {
            moveTo(kbLeft + w * 0.05f, kbTop)
            lineTo(kbRight, kbTop - h * 0.02f)
            lineTo(kbRight - w * 0.05f, kbBottom)
            lineTo(kbLeft, kbBottom + h * 0.01f)
            close()
        }
        // Holographic projection glow underneath keyboard
        drawOval(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.34f * alpha), Color.Transparent),
                center = Offset(w * 0.68f, h * 0.84f),
                radius = w * 0.28f
            ),
            topLeft = Offset(w * 0.40f, h * 0.72f),
            size = Size(w * 0.56f, h * 0.24f)
        )
        drawPath(kbPath, Color(0xFF071320).copy(alpha = 0.90f * alpha))
        drawPath(
            kbPath,
            accent.copy(alpha = 0.92f * alpha),
            style = Stroke(width = (w * 0.020f).coerceAtLeast(1.2f), join = StrokeJoin.Round)
        )

        // Glowing keycaps lighting up alternately as paws tap
        val keyXs = listOf(0.54f, 0.64f, 0.74f, 0.83f)
        keyXs.forEachIndexed { idx, kx ->
            val lit = if (idx % 2 == 0) (leftTap > 0.2f) else (rightTap > 0.2f)
            drawRoundRect(
                color = (if (lit) Color(0xFF64F6D2) else accent.copy(alpha = 0.40f)).copy(alpha = alpha),
                topLeft = Offset(w * kx, h * 0.805f),
                size = Size(w * 0.065f, h * 0.042f),
                cornerRadius = CornerRadius(2f, 2f)
            )
        }

        // 2. Back arm (right paw reaching further right on keyboard)
        val shoulderBack = Offset(w * 0.46f, h * 0.71f)
        val pawBack = Offset(
            x = w * 0.77f + (rightTap * w * 0.018f),
            y = h * 0.775f - (rightTap.coerceAtLeast(0f) * h * 0.065f)
        )
        val elbowBack = Offset(w * 0.60f, h * 0.79f)
        val backArm = Path().apply {
            moveTo(shoulderBack.x, shoulderBack.y)
            quadraticTo(elbowBack.x, elbowBack.y, pawBack.x, pawBack.y)
        }
        drawPath(backArm, armOutline.copy(alpha = alpha), style = armStroke)
        drawPath(backArm, teal, alpha = alpha, style = Stroke(width = (w * 0.022f).coerceAtLeast(1.2f), cap = StrokeCap.Round))
        drawCircle(Color(0xFF64F6D2).copy(alpha = alpha), radius = pawRadius, center = pawBack)

        // 3. Front arm (left paw reaching near side of keyboard)
        val shoulderFront = Offset(w * 0.30f, h * 0.72f)
        val pawFront = Offset(
            x = w * 0.59f + (leftTap * w * 0.018f),
            y = h * 0.785f - (leftTap.coerceAtLeast(0f) * h * 0.075f)
        )
        val elbowFront = Offset(w * 0.43f, h * 0.83f)
        val frontArm = Path().apply {
            moveTo(shoulderFront.x, shoulderFront.y)
            quadraticTo(elbowFront.x, elbowFront.y, pawFront.x, pawFront.y)
        }
        drawPath(frontArm, armOutline.copy(alpha = alpha), style = armStroke)
        drawPath(frontArm, teal, alpha = alpha, style = Stroke(width = (w * 0.022f).coerceAtLeast(1.2f), cap = StrokeCap.Round))
        drawCircle(Color(0xFF64F6D2).copy(alpha = alpha), radius = pawRadius, center = pawFront)

        // 4. Tiny glowing keystroke sparks popping upward off the keyboard!
        val sparkPhase1 = (typingPhase) % 1f
        val sparkPhase2 = (typingPhase + 0.5f) % 1f
        drawCircle(
            color = Color(0xFF64F6D2).copy(alpha = (1f - sparkPhase1) * alpha),
            radius = (w * 0.022f).coerceAtLeast(1.2f),
            center = Offset(w * 0.62f, h * (0.74f - sparkPhase1 * 0.14f))
        )
        drawCircle(
            color = accent.copy(alpha = (1f - sparkPhase2) * alpha),
            radius = (w * 0.018f).coerceAtLeast(1.0f),
            center = Offset(w * 0.78f, h * (0.72f - sparkPhase2 * 0.14f))
        )
    } else if (phase == AeginMascotPhase.HAPPY_SUCCESS) {
        // Cheerful raised little paws!
        for (right in listOf(false, true)) {
            fun x(v: Float) = (if (right) (1f - v) else v) * w
            val arm = Path().apply {
                moveTo(x(0.24f), h * 0.75f)
                quadraticTo(x(0.14f), h * 0.68f, x(0.14f), h * 0.54f)
            }
            drawPath(arm, armOutline, style = armStroke)
            drawPath(arm, teal, style = Stroke(width = (w * 0.020f).coerceAtLeast(1.2f), cap = StrokeCap.Round))
            drawCircle(Color(0xFF64F6D2), radius = pawRadius, center = Offset(x(0.14f), h * 0.53f))
        }
    } else {
        // Calm resting paws tucked nicely on the shoulders
        for (right in listOf(false, true)) {
            fun x(v: Float) = (if (right) (1f - v) else v) * w
            drawCircle(
                color = Color(0xFF1E2E4A),
                radius = pawRadius * 1.15f,
                center = Offset(x(0.24f), h * 0.82f)
            )
            drawCircle(
                brush = teal,
                radius = pawRadius * 1.15f,
                center = Offset(x(0.24f), h * 0.82f),
                style = Stroke(width = (w * 0.020f).coerceAtLeast(1.1f))
            )
        }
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
    val armor = armorBrush(h)

    // 1. Shoulders beneath head
    drawShoulders(teal, armor, accent, sideTurn)

    // Slight energetic head bob while typing + 3/4 side-profile horizontal shift
    val typeNodY = if (sideTurn > 0.05f) (sin(typingPhase * 2f * PI.toFloat()) * h * 0.018f * sideTurn) else 0f
    val headShiftX = -w * 0.05f * sideTurn
    val faceShiftX = w * 0.075f * sideTurn
    val faceShiftY = h * 0.025f * sideTurn + typeNodY

    // 2. Perky rounded pup ears (shifted slightly up to make room for shoulders)
    for (right in listOf(false, true)) {
        fun x(v: Float) = (if (right) (1f - v) else v) * w + headShiftX
        val earPath = Path().apply {
            moveTo(x(0.25f), h * 0.34f + typeNodY)
            cubicTo(x(0.20f), h * 0.19f + typeNodY, x(0.24f), h * 0.08f + typeNodY, x(0.33f), h * 0.11f + typeNodY)
            cubicTo(x(0.40f), h * 0.14f + typeNodY, x(0.44f), h * 0.22f + typeNodY, x(0.45f), h * 0.28f + typeNodY)
            close()
        }
        drawPath(earPath, armor)
        drawPath(earPath, teal, style = rimStroke)

        val innerEar = Path().apply {
            moveTo(x(0.28f), h * 0.30f + typeNodY)
            cubicTo(x(0.25f), h * 0.21f + typeNodY, x(0.28f), h * 0.14f + typeNodY, x(0.33f), h * 0.16f + typeNodY)
            cubicTo(x(0.37f), h * 0.18f + typeNodY, x(0.40f), h * 0.23f + typeNodY, x(0.40f), h * 0.28f + typeNodY)
            close()
        }
        drawPath(innerEar, teal)
    }

    // 3. Chibi pup head
    val headCx = w * 0.50f + headShiftX
    val headPath = Path().apply {
        moveTo(headCx, h * 0.21f + typeNodY)
        cubicTo(headCx + w * 0.20f, h * 0.21f + typeNodY, headCx + w * 0.31f, h * 0.31f + typeNodY, headCx + w * 0.31f, h * 0.46f + typeNodY)
        cubicTo(headCx + w * 0.31f, h * 0.61f + typeNodY, headCx + w * 0.20f, h * 0.72f + typeNodY, headCx, h * 0.72f + typeNodY)
        cubicTo(headCx - w * 0.20f, h * 0.72f + typeNodY, headCx - w * 0.31f, h * 0.61f + typeNodY, headCx - w * 0.31f, h * 0.46f + typeNodY)
        cubicTo(headCx - w * 0.31f, h * 0.31f + typeNodY, headCx - w * 0.20f, h * 0.21f + typeNodY, headCx, h * 0.21f + typeNodY)
        close()
    }
    drawPath(headPath, armor)
    drawPath(headPath, teal, style = rimStroke)

    // 4. Sleek obsidian visor faceplate (shifts right in 3/4 profile!)
    val visorW = w * (0.48f - 0.04f * sideTurn)
    val visorH = h * 0.26f
    val visorLeft = headCx - visorW / 2f + faceShiftX * 0.7f
    val visorTop = h * 0.34f + faceShiftY * 0.5f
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

    // 5. Forehead mini "A" crest
    val aCx = headCx + faceShiftX * 0.5f
    val aPath = Path().apply {
        moveTo(aCx - w * 0.036f, h * 0.305f + typeNodY)
        lineTo(aCx, h * 0.252f + typeNodY)
        lineTo(aCx + w * 0.036f, h * 0.305f + typeNodY)
    }
    drawPath(
        path = aPath,
        color = Color(0xFF64F6D2),
        style = Stroke(width = (w * 0.018f).coerceAtLeast(1.2f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    )

    // 6. Expressive eyes (looking down-right at the keyboard when typing!)
    val eyeSpread = w * (0.105f - 0.015f * sideTurn)
    val eyesCx = headCx + faceShiftX
    val eyesCy = h * 0.455f + faceShiftY
    drawExpressiveEyes(
        leftCenter = Offset(eyesCx - eyeSpread, eyesCy),
        rightCenter = Offset(eyesCx + eyeSpread, eyesCy),
        eyeRadiusX = w * 0.048f,
        eyeRadiusY = h * 0.056f,
        phase = phase,
        accent = accent,
        blinkProgress = blinkProgress,
        pulseProgress = pulseProgress,
        gazeDownRight = sideTurn
    )

    // 7. Cute puppy nose & friendly smile
    val noseCx = eyesCx + w * 0.015f * sideTurn
    val noseCy = h * 0.525f + faceShiftY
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
    drawArc(
        color = Color(0xFF56EEE2).copy(alpha = 0.9f),
        startAngle = 15f,
        sweepAngle = 155f,
        useCenter = false,
        topLeft = Offset(noseCx, noseCy),
        size = Size(w * 0.052f, h * 0.040f),
        style = smileStroke
    )

    // 8. Rosy cyber cheeks
    val cheekAlpha = if (phase == AeginMascotPhase.HAPPY_SUCCESS) 0.55f else 0.28f
    drawOval(
        color = Color(0xFFF472B6).copy(alpha = cheekAlpha),
        topLeft = Offset(visorLeft + w * 0.03f, noseCy - h * 0.01f),
        size = Size(w * 0.055f, h * 0.030f)
    )
    if (sideTurn < 0.5f) {
        drawOval(
            color = Color(0xFFF472B6).copy(alpha = cheekAlpha * (1f - sideTurn * 2f)),
            topLeft = Offset(visorLeft + visorW - w * 0.085f, noseCy - h * 0.01f),
            size = Size(w * 0.055f, h * 0.030f)
        )
    }

    // 9. Arms, paws & holographic typing keyboard in front!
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
    val armor = armorBrush(h)

    drawShoulders(teal, armor, accent, sideTurn)

    val typeNodY = if (sideTurn > 0.05f) (sin(typingPhase * 2f * PI.toFloat()) * h * 0.018f * sideTurn) else 0f
    val headShiftX = -w * 0.05f * sideTurn
    val faceShiftX = w * 0.075f * sideTurn
    val faceShiftY = h * 0.025f * sideTurn + typeNodY

    // Tall pointed cyber-fox ears
    for (right in listOf(false, true)) {
        fun x(v: Float) = (if (right) (1f - v) else v) * w + headShiftX
        val earPath = Path().apply {
            moveTo(x(0.22f), h * 0.37f + typeNodY)
            lineTo(x(0.21f), h * 0.07f + typeNodY)
            lineTo(x(0.45f), h * 0.24f + typeNodY)
            close()
        }
        drawPath(earPath, armor)
        drawPath(earPath, teal, style = rimStroke)

        val inner = Path().apply {
            moveTo(x(0.26f), h * 0.31f + typeNodY)
            lineTo(x(0.26f), h * 0.14f + typeNodY)
            lineTo(x(0.40f), h * 0.25f + typeNodY)
            close()
        }
        drawPath(inner, teal)
    }

    val headCx = w * 0.50f + headShiftX
    val headPath = Path().apply {
        moveTo(headCx, h * 0.21f + typeNodY)
        lineTo(headCx + w * 0.30f, h * 0.38f + typeNodY)
        quadraticTo(headCx + w * 0.33f, h * 0.48f + typeNodY, headCx + w * 0.25f, h * 0.57f + typeNodY)
        lineTo(headCx + faceShiftX * 0.4f, h * 0.72f + typeNodY)
        lineTo(headCx - w * 0.25f, h * 0.57f + typeNodY)
        quadraticTo(headCx - w * 0.33f, h * 0.48f + typeNodY, headCx - w * 0.30f, h * 0.38f + typeNodY)
        close()
    }
    drawPath(headPath, armor)
    drawPath(headPath, teal, style = rimStroke)

    val visorCx = headCx + faceShiftX * 0.7f
    val visor = Path().apply {
        moveTo(visorCx - w * 0.23f, h * 0.40f + faceShiftY * 0.5f)
        lineTo(visorCx, h * 0.35f + faceShiftY * 0.5f)
        lineTo(visorCx + w * 0.23f, h * 0.40f + faceShiftY * 0.5f)
        lineTo(visorCx + w * 0.17f, h * 0.56f + faceShiftY * 0.5f)
        lineTo(visorCx, h * 0.62f + faceShiftY * 0.5f)
        lineTo(visorCx - w * 0.17f, h * 0.56f + faceShiftY * 0.5f)
        close()
    }
    drawPath(visor, Color(0xFF070C16))
    drawPath(visor, accent.copy(alpha = 0.52f), style = Stroke(width = (w * 0.013f).coerceAtLeast(1f)))

    val eyeSpread = w * (0.105f - 0.015f * sideTurn)
    val eyesCx = headCx + faceShiftX
    val eyesCy = h * 0.46f + faceShiftY
    drawExpressiveEyes(
        leftCenter = Offset(eyesCx - eyeSpread, eyesCy),
        rightCenter = Offset(eyesCx + eyeSpread, eyesCy),
        eyeRadiusX = w * 0.050f,
        eyeRadiusY = h * 0.046f,
        phase = phase,
        accent = accent,
        blinkProgress = blinkProgress,
        pulseProgress = pulseProgress,
        gazeDownRight = sideTurn
    )

    val noseCx = eyesCx + w * 0.015f * sideTurn
    val nose = Path().apply {
        moveTo(noseCx - w * 0.030f, h * 0.55f + faceShiftY)
        lineTo(noseCx + w * 0.030f, h * 0.55f + faceShiftY)
        lineTo(noseCx, h * 0.59f + faceShiftY)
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
    val armor = armorBrush(h)

    drawShoulders(teal, armor, accent, sideTurn)

    val typeNodY = if (sideTurn > 0.05f) (sin(typingPhase * 2f * PI.toFloat()) * h * 0.018f * sideTurn) else 0f
    val headShiftX = -w * 0.05f * sideTurn
    val faceShiftX = w * 0.075f * sideTurn
    val faceShiftY = h * 0.025f * sideTurn + typeNodY
    val headCx = w * 0.50f + headShiftX

    val headPath = Path().apply {
        moveTo(headCx, h * 0.21f + typeNodY)
        lineTo(headCx + w * 0.23f, h * 0.11f + typeNodY)
        lineTo(headCx + w * 0.28f, h * 0.32f + typeNodY)
        cubicTo(headCx + w * 0.32f, h * 0.49f + typeNodY, headCx + w * 0.22f, h * 0.72f + typeNodY, headCx, h * 0.72f + typeNodY)
        cubicTo(headCx - w * 0.22f, h * 0.72f + typeNodY, headCx - w * 0.32f, h * 0.49f + typeNodY, headCx - w * 0.28f, h * 0.32f + typeNodY)
        lineTo(headCx - w * 0.23f, h * 0.11f + typeNodY)
        close()
    }
    drawPath(headPath, armor)
    drawPath(headPath, teal, style = rimStroke)

    val eyeSpread = w * (0.115f - 0.015f * sideTurn)
    val eyesCx = headCx + faceShiftX
    val eyesCy = h * 0.44f + faceShiftY
    val opticR = w * 0.115f
    val leftOptic = Offset(eyesCx - eyeSpread, eyesCy)
    val rightOptic = Offset(eyesCx + eyeSpread, eyesCy)
    for (c in listOf(leftOptic, rightOptic)) {
        drawCircle(color = Color(0xFF070C16), radius = opticR, center = c)
        drawCircle(
            brush = teal,
            radius = opticR,
            center = c,
            style = Stroke(width = (w * 0.020f).coerceAtLeast(1.3f))
        )
    }

    drawExpressiveEyes(
        leftCenter = leftOptic,
        rightCenter = rightOptic,
        eyeRadiusX = w * 0.056f,
        eyeRadiusY = h * 0.056f,
        phase = phase,
        accent = accent,
        blinkProgress = blinkProgress,
        pulseProgress = pulseProgress,
        gazeDownRight = sideTurn
    )

    val beakCx = eyesCx + w * 0.015f * sideTurn
    val beak = Path().apply {
        moveTo(beakCx, h * 0.49f + faceShiftY)
        lineTo(beakCx + w * 0.040f, h * 0.545f + faceShiftY)
        lineTo(beakCx, h * 0.605f + faceShiftY)
        lineTo(beakCx - w * 0.040f, h * 0.545f + faceShiftY)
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
    gazeDownRight: Float = 0f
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
            val gazeDx = eyeRadiusX * 0.28f * gazeDownRight
            val gazeDy = ry * 0.24f * gazeDownRight
            for (c in centers) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.36f + 0.16f * pulseProgress), Color.Transparent),
                        center = c,
                        radius = eyeRadiusX * 1.75f
                    ),
                    radius = eyeRadiusX * 1.75f,
                    center = c
                )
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
                if (openFactor > 0.45f) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.92f),
                        radius = (eyeRadiusX * 0.30f).coerceAtLeast(1.0f),
                        center = Offset(c.x - eyeRadiusX * 0.20f + gazeDx, c.y - ry * 0.28f + gazeDy)
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.72f),
                        radius = (eyeRadiusX * 0.14f).coerceAtLeast(0.7f),
                        center = Offset(c.x + eyeRadiusX * 0.30f + gazeDx * 0.5f, c.y + ry * 0.30f + gazeDy * 0.5f)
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
