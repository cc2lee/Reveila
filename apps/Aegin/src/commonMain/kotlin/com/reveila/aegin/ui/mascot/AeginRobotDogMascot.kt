package com.reveila.aegin.ui.mascot

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.imageResource
import reveila_suite.apps.aegin.generated.resources.Res
import reveila_suite.apps.aegin.generated.resources.app_icon
import reveila_suite.apps.aegin.generated.resources.robot_dog_happy
import reveila_suite.apps.aegin.generated.resources.robot_dog_typing

enum class AeginMascotMode(val defaultSize: Dp) {
    SMALL_BADGE(36.dp),
    COMPANION(96.dp)
}

@Composable
fun AeginRobotDogMascot(
    state: AeginMascotState,
    modifier: Modifier = Modifier,
    mode: AeginMascotMode = AeginMascotMode.COMPANION,
    size: Dp = mode.defaultSize,
    showTelemetryEffects: Boolean = true,
    floatingPopOut: Boolean = false
) {
    val phase = state.phase
    val isCompactBadge = size <= 44.dp
    val transition = updateTransition(targetState = phase, label = "MascotPhaseTransition")

    // 1. State-driven telemetry color (Cyan -> Emerald -> Electric Blue -> Amber/Red)
    val earGlowColor by transition.animateColor(
        transitionSpec = { tween(durationMillis = 300) },
        label = "EarGlowColor"
    ) { target ->
        when (target) {
            AeginMascotPhase.IDLE -> Color(0xFF38BDF8)               // Calm cyan
            AeginMascotPhase.LISTENING_USER -> Color(0xFF22D3EE)     // Bright cyan
            AeginMascotPhase.ROUTING_LOCAL -> Color(0xFF10B981)      // Emerald (on-device)
            AeginMascotPhase.COORDINATING_CLOUD -> Color(0xFF00E5FF) // High-energy cyan-blue
            AeginMascotPhase.SPEAKING_RESPONSE -> Color(0xFF60A5FA)  // Warm sky cyan
            AeginMascotPhase.FORGING_PLUGIN -> Color(0xFFF59E0B)     // Warm amber-gold forge
            AeginMascotPhase.SELF_HEALING -> Color(0xFF10B981)       // Guardian emerald shield
            AeginMascotPhase.HAPPY_SUCCESS -> Color(0xFF34D399)      // Celebratory mint-emerald
            AeginMascotPhase.OFFLINE_LOCAL -> Color(0xFF10B981)      // Cozy local emerald
            AeginMascotPhase.ERROR_ALERT -> Color(0xFFF43F5E)        // Amber-red alert
        }
    }

    val pawGlowAlpha by transition.animateFloat(
        transitionSpec = { tween(durationMillis = 300) },
        label = "PawGlowAlpha"
    ) { target ->
        when (target) {
            AeginMascotPhase.IDLE -> 0.25f
            AeginMascotPhase.LISTENING_USER -> 0.48f
            AeginMascotPhase.ERROR_ALERT -> 0.20f
            else -> 0.85f
        }
    }

    val theme = com.reveila.aegin.ui.theme.LocalAeginColors.current
    val isCorporateLogo = com.reveila.aegin.ui.theme.LocalAeginTheme.current.isCorporateLogoMascot
    val useVectorCompanion = !isCorporateLogo && state.species != AeginCompanionSpecies.CLASSIC_DOG
    val isLowDpiDisplay = LocalDensity.current.density < 2.0f
    // Keep corporate logos steady; progressive downscaling keeps the 3D robot dog sharp even while animating on 1x displays.
    val disableBitmapMotion = isCorporateLogo
    val innerIconPadding = if (useVectorCompanion) {
        (size.value * 0.06f).dp.coerceAtLeast(2.dp)
    } else {
        (size.value * 0.04f).dp.coerceAtLeast(1.5.dp)
    }

    // 2. Continuous activity loops — ONLY run while actively working (non-IDLE / non-OFFLINE).
    // Running 60fps InfiniteTransition while IDLE pegs CPU/RenderThread and causes ANRs on mobile.
    val isAnimatingActive = phase != AeginMascotPhase.IDLE &&
        phase != AeginMascotPhase.OFFLINE_LOCAL &&
        !disableBitmapMotion
    val showRingSpinner = phase == AeginMascotPhase.COORDINATING_CLOUD ||
        phase == AeginMascotPhase.ROUTING_LOCAL ||
        phase == AeginMascotPhase.FORGING_PLUGIN ||
        phase == AeginMascotPhase.SELF_HEALING ||
        phase == AeginMascotPhase.ERROR_ALERT

    var verticalBob = 0f
    var coordinationSwing = 0f
    var gearAngle = 0f
    var typingPhase = 0f

    val sideTurnProgress by animateFloatAsState(
        targetValue = if (state.isBusy && !isCorporateLogo) 1f else 0f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "SideTurnProgress"
    )

    if (isAnimatingActive || (showTelemetryEffects && showRingSpinner)) {
        val infiniteTransition = rememberInfiniteTransition(label = "MascotLiveLoops")

        if (state.isBusy && !isCorporateLogo) {
            typingPhase = infiniteTransition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 340, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "TypingCadence"
            ).value
        }

        if (isAnimatingActive) {
            val bounceDuration = when (phase) {
                AeginMascotPhase.COORDINATING_CLOUD -> 420
                AeginMascotPhase.ROUTING_LOCAL -> 500
                AeginMascotPhase.SPEAKING_RESPONSE -> {
                    val tpsBoost = state.tokensPerSecond.coerceIn(0f, 40f)
                    (620 - (tpsBoost * 6f).toInt()).coerceIn(340, 620)
                }
                AeginMascotPhase.LISTENING_USER -> 1100
                else -> 1800
            }
            verticalBob = infiniteTransition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = bounceDuration, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "VerticalBob"
            ).value

            coordinationSwing = infiniteTransition.animateFloat(
                initialValue = -1f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = when (phase) {
                            AeginMascotPhase.COORDINATING_CLOUD -> 650
                            AeginMascotPhase.SPEAKING_RESPONSE -> 1100
                            else -> 2400
                        },
                        easing = FastOutSlowInEasing
                    ),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "CoordinationSwing"
            ).value
        }

        gearAngle = infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = when (phase) {
                        AeginMascotPhase.ROUTING_LOCAL -> 1100
                        AeginMascotPhase.COORDINATING_CLOUD -> 1450
                        AeginMascotPhase.SPEAKING_RESPONSE -> 2200
                        else -> 8000
                    },
                    easing = LinearEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "GearRotation"
        ).value
    }

    // 3. Natural periodic eye blink (~4.5s) — always reset isBlinking on phase change/cancellation
    // so eyelids never get stuck closed when transitioning from busy/happy back to idle.
    var isBlinking by remember { mutableStateOf(false) }
    LaunchedEffect(phase, disableBitmapMotion, showTelemetryEffects) {
        isBlinking = false
        if (disableBitmapMotion || !showTelemetryEffects || phase == AeginMascotPhase.HAPPY_SUCCESS || phase == AeginMascotPhase.OFFLINE_LOCAL) {
            return@LaunchedEffect
        }
        try {
            while (true) {
                val waitMs = if (state.isBusy) 4200L else 4500L
                delay(waitMs)
                isBlinking = true
                delay(130L)
                isBlinking = false
            }
        } finally {
            isBlinking = false
        }
    }
    val blinkProgress by animateFloatAsState(
        targetValue = if (isBlinking) 1f else 0f,
        animationSpec = tween(durationMillis = 90),
        label = "BlinkProgress"
    )

    // Scale motion cleanly for compact badge vs companion size
    val motionScale = if (isCompactBadge) 0.45f else 1f
    val translationYPx = when (phase) {
        AeginMascotPhase.COORDINATING_CLOUD -> -verticalBob * 5f * motionScale
        AeginMascotPhase.ROUTING_LOCAL -> -verticalBob * 3.5f * motionScale
        AeginMascotPhase.SPEAKING_RESPONSE -> -verticalBob * 3.2f * motionScale
        else -> -verticalBob * 2f * motionScale
    }

    val translationXPx = when (phase) {
        AeginMascotPhase.COORDINATING_CLOUD -> coordinationSwing * 4.5f * motionScale
        AeginMascotPhase.LISTENING_USER -> 3.0f * motionScale
        else -> coordinationSwing * 0.8f * motionScale
    }

    val tiltDegrees = when (phase) {
        AeginMascotPhase.COORDINATING_CLOUD -> coordinationSwing * 5.5f
        AeginMascotPhase.LISTENING_USER -> 4.5f
        AeginMascotPhase.ERROR_ALERT -> -7.0f
        AeginMascotPhase.SPEAKING_RESPONSE -> coordinationSwing * 2.2f
        else -> coordinationSwing * 1.2f
    }

    val isFloating3dDog = floatingPopOut && !useVectorCompanion && !isCorporateLogo
    val containerModifier = if (isFloating3dDog) {
        modifier.size(size)
    } else {
        modifier
            .size(size)
            .clip(CircleShape)
            .background(theme.card)
            .border(
                width = 1.5.dp,
                color = if (state.isBusy) earGlowColor.copy(alpha = 0.65f) else theme.glassBorder,
                shape = CircleShape
            )
    }

    Box(
        modifier = containerModifier,
        contentAlignment = Alignment.Center
    ) {
        // Underlay: Soft drop shadow beneath the icon + ambient coordination signal ring
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height

            // Rich 3D pop-out backlight halo + deep ground contact drop shadow
            if (!isCorporateLogo) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            earGlowColor.copy(alpha = if (state.isBusy) 0.34f else 0.22f),
                            earGlowColor.copy(alpha = 0.07f),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.50f, h * 0.44f),
                        radius = w * 0.48f
                    ),
                    radius = w * 0.48f,
                    center = Offset(w * 0.50f, h * 0.44f)
                )
            }
            // Layered deep contact drop shadow beneath the paws so the figure pops out in 3D
            drawOval(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.Black.copy(alpha = if (theme.isDark) 0.72f else 0.40f),
                        Color.Black.copy(alpha = if (theme.isDark) 0.32f else 0.16f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.50f, h * 0.84f),
                    radius = w * 0.40f
                ),
                topLeft = Offset(w * 0.10f, h * 0.69f),
                size = Size(w * 0.80f, h * 0.26f)
            )

            if (showTelemetryEffects) {
                // Ground aura beneath companion (state-colored teal/emerald/cyan)
                if (!disableBitmapMotion) {
                    drawOval(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                earGlowColor.copy(alpha = 0.28f * (0.7f + 0.3f * verticalBob)),
                                Color.Transparent
                            ),
                            center = Offset(w * 0.50f, h * 0.88f),
                            radius = w * 0.36f
                        ),
                        topLeft = Offset(w * 0.14f, h * 0.78f),
                        size = Size(w * 0.72f, h * 0.20f)
                    )
                }

                // Clean centered vector coordination ring when brokering user <-> AI (subtle arc halo for floating 3D dog)
                if (showRingSpinner && !isFloating3dDog) {
                    val pivot = Offset(w * 0.5f, h * 0.5f)
                    val inset = w * 0.06f
                    val ringSize = w - (inset * 2f)
                    rotate(degrees = gearAngle, pivot = pivot) {
                        drawArc(
                            color = earGlowColor.copy(alpha = 0.65f),
                            startAngle = 0f,
                            sweepAngle = 140f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = Size(ringSize, ringSize),
                            style = Stroke(width = (w * 0.032f).coerceAtLeast(1.8f), cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = earGlowColor.copy(alpha = 0.38f),
                            startAngle = 180f,
                            sweepAngle = 110f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = Size(ringSize, ringSize),
                            style = Stroke(width = (w * 0.032f).coerceAtLeast(1.8f), cap = StrokeCap.Round)
                        )
                    }
                }
            }
        }

        // Core Mascot / Brand Logo Artwork + Optional Robot-Dog Articulated Overlays
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerIconPadding)
                .graphicsLayer {
                    val suppressContainerSwing = disableBitmapMotion || (useVectorCompanion && state.isBusy)
                    translationX = if (suppressContainerSwing) 0f else translationXPx
                    translationY = if (suppressContainerSwing) 0f else translationYPx
                    rotationZ = if (suppressContainerSwing) 0f else tiltDegrees
                    val scalePulse = when {
                        suppressContainerSwing -> 1f
                        state.isBusy -> 1f + (verticalBob * 0.035f)
                        else -> 1f + (verticalBob * 0.015f)
                    }
                    scaleX = scalePulse
                    scaleY = scalePulse
                }
        ) {
            if (useVectorCompanion) {
                AeginCompanionCanvas(
                    species = state.species,
                    phase = phase,
                    accentColor = earGlowColor,
                    blinkProgress = blinkProgress,
                    spinDegrees = if (state.isBusy) gearAngle else 0f,
                    pulseProgress = verticalBob,
                    sideTurnProgress = sideTurnProgress,
                    typingPhase = typingPhase,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val idleDogBitmap = imageResource(Res.drawable.app_icon)
                val typingDogBitmap = imageResource(Res.drawable.robot_dog_typing)
                val happyDogBitmap = imageResource(Res.drawable.robot_dog_happy)
                val activePoseKey = when {
                    isCorporateLogo -> "idle"
                    state.isBusy -> "typing"
                    phase == AeginMascotPhase.HAPPY_SUCCESS -> "happy"
                    else -> "idle"
                }
                val targetPx = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(32) }
                val activeRawBitmap = when (activePoseKey) {
                    "typing" -> typingDogBitmap
                    "happy" -> happyDogBitmap
                    else -> idleDogBitmap
                }
                val prefilteredDogBitmap = remember(activeRawBitmap, targetPx, isLowDpiDisplay) {
                    if (isLowDpiDisplay) {
                        downscaleProgressivelyForDisplay(activeRawBitmap, targetPx)
                    } else {
                        activeRawBitmap
                    }
                }
                Crossfade(
                    targetState = prefilteredDogBitmap,
                    animationSpec = tween(durationMillis = 220),
                    label = "RobotDogPoseCrossfade"
                ) { poseBitmap ->
                    Box(modifier = Modifier.fillMaxSize()) {
                        // Rich 3D offset drop-shadow pass behind the robot puppy so it pops right out!
                        Image(
                            bitmap = poseBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            filterQuality = FilterQuality.Medium,
                            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(
                                Color.Black.copy(alpha = if (theme.isDark) 0.58f else 0.30f)
                            ),
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    translationX = 3f
                                    translationY = 5.5f
                                    scaleX = 1.03f
                                    scaleY = 1.03f
                                }
                        )
                        Image(
                            bitmap = poseBitmap,
                            contentDescription = if (isCorporateLogo) "Brand Assistant (${state.statusLabel})" else "Aegin Robot Dog (${state.statusLabel})",
                            contentScale = ContentScale.Fit,
                            filterQuality = FilterQuality.High,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                // Precision overlays aligned to robot dog ears/eyes (skipped for corporate logos and low-DPI desktop displays)
                if (showTelemetryEffects && !disableBitmapMotion) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val w = this.size.width
                        val h = this.size.height

                        // 1. Left & Right Inner-Ear Cyan Glow + Rotating Brass Clockwork Gears
                        val leftEarCenter = Offset(w * 0.34f, h * 0.19f)
                        val rightEarCenter = Offset(w * 0.71f, h * 0.145f)
                        val pulseAlpha = when (phase) {
                            AeginMascotPhase.LISTENING_USER -> 0.42f + (0.20f * verticalBob)
                            AeginMascotPhase.ERROR_ALERT -> 0.45f + (0.40f * verticalBob)
                            else -> if (state.isBusy) 0.35f + (0.35f * verticalBob) else 0.18f
                        }

                        drawEarTelemetry(
                            center = leftEarCenter,
                            radius = w * 0.068f,
                            glowColor = earGlowColor,
                            glowAlpha = pulseAlpha,
                            rotationDeg = gearAngle
                        )
                        drawEarTelemetry(
                            center = rightEarCenter,
                            radius = w * 0.056f,
                            glowColor = earGlowColor,
                            glowAlpha = pulseAlpha,
                            rotationDeg = -gearAngle * 1.25f
                        )

                        // 2. Side Ear-Hub Cyan/Alert Ring Pulse
                        val earHubCenter = Offset(w * 0.355f, h * 0.395f)
                        drawCircle(
                            color = earGlowColor.copy(alpha = 0.4f + 0.45f * verticalBob),
                            radius = w * 0.044f,
                            center = earHubCenter,
                            style = Stroke(width = (w * 0.016f).coerceAtLeast(1.2f))
                        )

                        // 3. Metallic Eyelid Blink Overlay over glossy eyes (idle/listening pose only)
                        if (activePoseKey == "idle" && blinkProgress > 0.02f) {
                            drawEyelidBlink(
                                eyeCenter = Offset(w * 0.465f, h * 0.37f),
                                eyeRadiusX = w * 0.068f,
                                eyeRadiusY = h * 0.068f,
                                progress = blinkProgress
                            )
                            drawEyelidBlink(
                                eyeCenter = Offset(w * 0.705f, h * 0.335f),
                                eyeRadiusX = w * 0.052f,
                                eyeRadiusY = h * 0.062f,
                                progress = blinkProgress
                            )
                        }

                        // 4. Animated glowing cyan/mint keystroke sparkles rising above the 3D holographic keyboard when typing!
                        if (activePoseKey == "typing") {
                            val s1 = typingPhase % 1f
                            val s2 = (typingPhase + 0.33f) % 1f
                            val s3 = (typingPhase + 0.66f) % 1f
                            drawCircle(
                                color = Color(0xFF64F6D2).copy(alpha = (1f - s1) * 0.92f),
                                radius = (w * 0.026f).coerceAtLeast(1.4f),
                                center = Offset(w * 0.60f, h * (0.74f - s1 * 0.18f))
                            )
                            drawCircle(
                                color = earGlowColor.copy(alpha = (1f - s2) * 0.88f),
                                radius = (w * 0.022f).coerceAtLeast(1.2f),
                                center = Offset(w * 0.73f, h * (0.72f - s2 * 0.18f))
                            )
                            drawCircle(
                                color = Color.White.copy(alpha = (1f - s3) * 0.85f),
                                radius = (w * 0.018f).coerceAtLeast(1.0f),
                                center = Offset(w * 0.82f, h * (0.70f - s3 * 0.15f))
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawEarTelemetry(
    center: Offset,
    radius: Float,
    glowColor: Color,
    glowAlpha: Float,
    rotationDeg: Float
) {
    // Soft cyan-emerald aura inside the translucent ear
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(glowColor.copy(alpha = glowAlpha), Color.Transparent),
            center = center,
            radius = radius * 1.5f
        ),
        radius = radius * 1.5f,
        center = center
    )

    // Rotating bronze gear ring
    val gearColor = Color(0xFFD99B52).copy(alpha = 0.78f)
    rotate(degrees = rotationDeg, pivot = center) {
        drawCircle(
            color = gearColor,
            radius = radius * 0.65f,
            center = center,
            style = Stroke(width = (radius * 0.18f).coerceAtLeast(1f))
        )
        val teethCount = 8
        for (i in 0 until teethCount) {
            val angleRad = (i * (360.0 / teethCount)) * (PI / 180.0)
            val inner = Offset(
                x = center.x + (cos(angleRad) * radius * 0.65f).toFloat(),
                y = center.y + (sin(angleRad) * radius * 0.65f).toFloat()
            )
            val outer = Offset(
                x = center.x + (cos(angleRad) * radius * 0.95f).toFloat(),
                y = center.y + (sin(angleRad) * radius * 0.95f).toFloat()
            )
            drawLine(
                color = gearColor,
                start = inner,
                end = outer,
                strokeWidth = (radius * 0.20f).coerceAtLeast(1f),
                cap = StrokeCap.Round
            )
        }
    }
}

private fun DrawScope.drawEyelidBlink(
    eyeCenter: Offset,
    eyeRadiusX: Float,
    eyeRadiusY: Float,
    progress: Float
) {
    val lidHeight = eyeRadiusY * 2f * progress
    val eyelidPath = Path().apply {
        addOval(
            Rect(
                left = eyeCenter.x - eyeRadiusX,
                top = eyeCenter.y - eyeRadiusY,
                right = eyeCenter.x + eyeRadiusX,
                bottom = eyeCenter.y - eyeRadiusY + lidHeight
            )
        )
    }
    drawPath(
        path = eyelidPath,
        color = Color(0xFF94A3B8) // Brushed metallic silver eyelid
    )
}

/**
 * Progressively downscales a high-resolution [ImageBitmap] in <= 2x steps down to ~2x the
 * target display pixel size (supersampled mipmap level). This eliminates Skia/Desktop
 * aliasing and pixel-shimmering noise when downscaling a 512x512 PNG into a 54-96px slot
 * under continuous rotation/translation animations.
 */
private fun downscaleProgressivelyForDisplay(
    source: ImageBitmap,
    targetDisplayPx: Int
): ImageBitmap {
    val maxSourceDim = maxOf(source.width, source.height)
    if (maxSourceDim <= 64) {
        return source
    }
    val desiredPx = (targetDisplayPx * 2).coerceIn(64, maxSourceDim)
    if (source.width <= desiredPx && source.height <= desiredPx) {
        return source
    }
    return try {
        var current = source
        val paint = Paint().apply {
            isAntiAlias = true
            filterQuality = FilterQuality.High
        }
        while (current.width > desiredPx * 1.5f && current.height > desiredPx * 1.5f) {
            val nextW = (current.width / 2).coerceAtLeast(desiredPx)
            val nextH = (current.height / 2).coerceAtLeast(desiredPx)
            val next = ImageBitmap(nextW, nextH)
            val canvas = Canvas(next)
            canvas.drawImageRect(
                image = current,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(current.width, current.height),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(nextW, nextH),
                paint = paint
            )
            current = next
        }
        current
    } catch (_: Exception) {
        source
    }
}
