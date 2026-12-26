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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.imageResource
import reveila_suite.apps.aegin.generated.resources.Res
import reveila_suite.apps.aegin.generated.resources.app_icon
import reveila_suite.apps.aegin.generated.resources.enterprise_bulldog
import reveila_suite.apps.aegin.generated.resources.robot_dog_happy
import reveila_suite.apps.aegin.generated.resources.robot_dog_sitting
import reveila_suite.apps.aegin.generated.resources.robot_dog_typing
import com.reveila.aegin.ui.i18n.uiTextFormat
import com.reveila.aegin.ui.i18n.mascotStatusText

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
    floatingPopOut: Boolean = false,
    isEnterpriseEdition: Boolean = false
) {
    val phase = state.phase
    val isCompactBadge = size <= 44.dp
    val transition = updateTransition(targetState = phase, label = "MascotPhaseTransition")

    // 1. State-driven telemetry color (Cyan -> Emerald -> Electric Blue -> Amber/Red)
    val earGlowColor by transition.animateColor(
        transitionSpec = { tween(durationMillis = 360) },
        label = "EarGlowColor"
    ) { target ->
        when (target) {
            AeginMascotPhase.IDLE -> Color(0xFF4BE8F8)               // Aegi inside-ear luminous aqua
            AeginMascotPhase.LISTENING_USER -> Color(0xFF5CF4FF)     // Brighter aqua while listening
            AeginMascotPhase.ROUTING_LOCAL -> Color(0xFF00FFA8)      // Glowing neon mint-emerald (on-device working)
            AeginMascotPhase.COORDINATING_CLOUD -> Color(0xFF00F0FF) // Glowing electric neon cyan (cloud working)
            AeginMascotPhase.SPEAKING_RESPONSE -> Color(0xFF00F5D4)  // Glowing neon aqua-mint (streaming)
            AeginMascotPhase.FORGING_PLUGIN -> Color(0xFFFFBE0B)     // Glowing neon amber-gold forge
            AeginMascotPhase.SELF_HEALING -> Color(0xFF00FFA8)       // Glowing neon emerald shield
            AeginMascotPhase.HAPPY_SUCCESS -> Color(0xFF34F5C5)      // Celebratory luminous mint-aqua
            AeginMascotPhase.OFFLINE_LOCAL -> Color(0xFF4BE8F8)      // Aegi inside-ear luminous aqua
            AeginMascotPhase.ERROR_ALERT -> Color(0xFFFF3B6B)        // Neon coral-rose alert
        }
    }

    val workingNeonProgress by animateFloatAsState(
        targetValue = if (state.isBusy) 1f else 0f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "WorkingNeonProgress"
    )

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
    val useVectorCompanion = !isEnterpriseEdition && state.species != AeginCompanionSpecies.CLASSIC_DOG
    val videoClipKey = when {
        isCorporateLogo || isEnterpriseEdition || useVectorCompanion || isCompactBadge -> null
        state.isBusy -> "working"
        phase == AeginMascotPhase.LISTENING_USER -> "listening"
        phase == AeginMascotPhase.HAPPY_SUCCESS -> "happy"
        else -> "idle"
    }
    // Keep corporate logos steady; progressive mipmap pre-filtering + FilterQuality.Medium keeps
    // 3D raster mascots silky-smooth with zero moving-pixel shimmer on all DPIs.
    val disableBitmapMotion = (isCorporateLogo && !useVectorCompanion) || videoClipKey != null
    val innerIconPadding = when {
        videoClipKey != null -> 0.dp
        useVectorCompanion -> (size.value * 0.06f).dp.coerceAtLeast(2.dp)
        else -> (size.value * 0.04f).dp.coerceAtLeast(1.5.dp)
    }

    // 2. Continuous activity loops — ONLY run while actively working (non-IDLE / non-OFFLINE).
    // Running 60fps InfiniteTransition while IDLE pegs CPU/RenderThread and causes ANRs on mobile.
    val isAnimatingActive = phase != AeginMascotPhase.IDLE &&
        phase != AeginMascotPhase.OFFLINE_LOCAL &&
        !disableBitmapMotion
    val showRingSpinner = phase == AeginMascotPhase.COORDINATING_CLOUD ||
        phase == AeginMascotPhase.ROUTING_LOCAL ||
        phase == AeginMascotPhase.SPEAKING_RESPONSE ||
        phase == AeginMascotPhase.FORGING_PLUGIN ||
        phase == AeginMascotPhase.SELF_HEALING ||
        phase == AeginMascotPhase.ERROR_ALERT

    var verticalBob = 0f
    var coordinationSwing = 0f
    var gearAngle = 0f
    var typingPhase = 0f
    var voiceChatCometAngle = 0f

    // Voice Chat live indicator: a comet arc orbits the mascot's circular border, colour-coded by
    // the active hands-free voice phase so the state stays readable even on the minimized overlay dot.
    val voiceChatIndicator = state.voiceChatIndicator
    val voiceChatTailColor = when (voiceChatIndicator) {
        AeginVoiceChatIndicator.LISTENING -> Color(0xFF22D3EE)
        AeginVoiceChatIndicator.TRANSCRIBING -> Color(0xFFF59E0B)
        AeginVoiceChatIndicator.THINKING -> Color(0xFF818CF8)
        AeginVoiceChatIndicator.SPEAKING -> Color(0xFF10B981)
        AeginVoiceChatIndicator.PAUSED -> Color(0xFF94A3B8)
        null -> Color.Transparent
    }
    val voiceChatHeadColor = when (voiceChatIndicator) {
        AeginVoiceChatIndicator.LISTENING -> Color(0xFF5CF4FF)
        AeginVoiceChatIndicator.TRANSCRIBING -> Color(0xFFFDE68A)
        AeginVoiceChatIndicator.THINKING -> Color(0xFF38BDF8)
        AeginVoiceChatIndicator.SPEAKING -> Color(0xFF6EE7B7)
        AeginVoiceChatIndicator.PAUSED -> Color(0xFFCBD5E1)
        null -> Color.Transparent
    }
    val voiceChatSpinDurationMs = when (voiceChatIndicator) {
        AeginVoiceChatIndicator.LISTENING -> 1500
        AeginVoiceChatIndicator.TRANSCRIBING -> 900
        AeginVoiceChatIndicator.THINKING -> 1050
        AeginVoiceChatIndicator.SPEAKING -> 1300
        AeginVoiceChatIndicator.PAUSED -> 3000
        null -> 1500
    }

    val sideTurnProgress by animateFloatAsState(
        targetValue = if (state.isBusy && !isCorporateLogo) 1f else 0f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "SideTurnProgress"
    )

    if (isAnimatingActive || (showTelemetryEffects && showRingSpinner) || voiceChatIndicator != null) {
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

        if (voiceChatIndicator != null) {
            voiceChatCometAngle = infiniteTransition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = voiceChatSpinDurationMs, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "VoiceChatCometSpin"
            ).value
        }
    }

    // 3. Natural periodic eye blink (~3.2s-5.6s, occasional double-blink) + live IDLE micro-behaviors
    //    (curious head tilts, bored downward glance, gentle breathing) so Aegi feels alive even when idle.
    var isBlinking by remember { mutableStateOf(false) }
    LaunchedEffect(phase, disableBitmapMotion, showTelemetryEffects) {
        isBlinking = false
        if (disableBitmapMotion || !showTelemetryEffects || phase == AeginMascotPhase.HAPPY_SUCCESS || phase == AeginMascotPhase.OFFLINE_LOCAL) {
            return@LaunchedEffect
        }
        val rng = Random(137)
        try {
            while (true) {
                val waitMs = if (state.isBusy) rng.nextLong(3400L, 5200L) else rng.nextLong(2900L, 5400L)
                delay(waitMs)
                isBlinking = true
                delay(115L)
                isBlinking = false
                // Occasional natural double-blink (~28% chance when idle)
                if (!state.isBusy && rng.nextFloat() < 0.28f) {
                    delay(140L)
                    isBlinking = true
                    delay(105L)
                    isBlinking = false
                }
            }
        } finally {
            isBlinking = false
        }
    }
    val blinkProgress by animateFloatAsState(
        targetValue = if (isBlinking) 1f else 0f,
        animationSpec = tween(durationMillis = 75),
        label = "BlinkProgress"
    )

    // Event-driven IDLE life loop (zero 60fps InfiniteTransition overhead while idle)
    var idleTiltTarget by remember { mutableStateOf(0f) }
    var idleShiftXTarget by remember { mutableStateOf(0f) }
    var idleBreathTarget by remember { mutableStateOf(0f) }
    var idleGlanceDown by remember { mutableStateOf(false) }
    var isSittingIdle by remember { mutableStateOf(false) }

    LaunchedEffect(phase, disableBitmapMotion, isCorporateLogo, isEnterpriseEdition) {
        isSittingIdle = false
        if (phase != AeginMascotPhase.IDLE || disableBitmapMotion || isCorporateLogo || isEnterpriseEdition) {
            return@LaunchedEffect
        }
        val rng = Random(313)
        try {
            // Stand alert briefly when first becoming idle, then relax and sit down
            delay(5000L)
            while (true) {
                isSittingIdle = true
                delay(rng.nextLong(18_000L, 28_000L))
                // Occasionally stand up briefly to stay alert, then sit back down
                isSittingIdle = false
                delay(rng.nextLong(5_000L, 8_000L))
            }
        } finally {
            isSittingIdle = false
        }
    }

    val sittingIdleAlpha by animateFloatAsState(
        targetValue = if (isSittingIdle) 1f else 0f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "SittingIdleCrossfade"
    )

    LaunchedEffect(phase, disableBitmapMotion, isCorporateLogo, isEnterpriseEdition) {
        idleTiltTarget = 0f
        idleShiftXTarget = 0f
        idleBreathTarget = 0f
        idleGlanceDown = false
        if (phase != AeginMascotPhase.IDLE || disableBitmapMotion || isCorporateLogo || isEnterpriseEdition) {
            return@LaunchedEffect
        }
        val rng = Random(271)
        try {
            while (true) {
                // Gentle breath cycle
                idleBreathTarget = 1f
                delay(rng.nextLong(1400L, 2200L))
                idleBreathTarget = 0f
                delay(rng.nextLong(1200L, 2000L))

                // Pick a subtle live idle gesture (curious tilt, look around, or bored glance down)
                when (rng.nextInt(4)) {
                    0 -> {
                        // Curious right head tilt
                        idleTiltTarget = 3.8f
                        idleShiftXTarget = 1.4f
                        delay(rng.nextLong(1500L, 2400L))
                        idleTiltTarget = 0f
                        idleShiftXTarget = 0f
                    }
                    1 -> {
                        // Curious left head tilt
                        idleTiltTarget = -3.4f
                        idleShiftXTarget = -1.3f
                        delay(rng.nextLong(1400L, 2200L))
                        idleTiltTarget = 0f
                        idleShiftXTarget = 0f
                    }
                    2 -> {
                        // Bored / glancing downward briefly, then perking back up
                        idleGlanceDown = true
                        idleTiltTarget = -1.6f
                        idleBreathTarget = 0.4f
                        delay(rng.nextLong(1600L, 2600L))
                        idleGlanceDown = false
                        idleTiltTarget = 0f
                        idleBreathTarget = 0f
                    }
                    else -> {
                        // Calm alert pause
                        delay(rng.nextLong(1000L, 1800L))
                    }
                }
            }
        } finally {
            idleTiltTarget = 0f
            idleShiftXTarget = 0f
            idleBreathTarget = 0f
            idleGlanceDown = false
        }
    }

    val idleTiltDegrees by animateFloatAsState(
        targetValue = idleTiltTarget,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "IdleTilt"
    )
    val idleShiftXPx by animateFloatAsState(
        targetValue = idleShiftXTarget,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "IdleShiftX"
    )
    val idleBreath by animateFloatAsState(
        targetValue = idleBreathTarget,
        animationSpec = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
        label = "IdleBreath"
    )
    val idleGlanceDownAlpha by animateFloatAsState(
        targetValue = if (idleGlanceDown) 1f else 0f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "IdleGlanceDown"
    )

    // Grounded, natural motion (subtle crisp breathing/micro-bounce, no floaty underwater swaying)
    val motionScale = if (isCompactBadge) 0.45f else 1f
    val translationYPx = when (phase) {
        AeginMascotPhase.COORDINATING_CLOUD -> -verticalBob * 1.6f * motionScale
        AeginMascotPhase.ROUTING_LOCAL -> -verticalBob * 1.4f * motionScale
        AeginMascotPhase.SPEAKING_RESPONSE -> -verticalBob * 1.2f * motionScale
        AeginMascotPhase.IDLE -> -idleBreath * 1.1f * motionScale
        else -> -verticalBob * 0.8f * motionScale
    }

    val translationXPx = when (phase) {
        AeginMascotPhase.LISTENING_USER -> 1.2f * motionScale
        AeginMascotPhase.IDLE -> idleShiftXPx * motionScale
        else -> 0f
    }

    val tiltDegrees = when (phase) {
        AeginMascotPhase.COORDINATING_CLOUD -> coordinationSwing * 1.4f
        AeginMascotPhase.LISTENING_USER -> 2.2f
        AeginMascotPhase.ERROR_ALERT -> -3.5f
        AeginMascotPhase.SPEAKING_RESPONSE -> coordinationSwing * 0.9f
        AeginMascotPhase.IDLE -> idleTiltDegrees * motionScale
        else -> 0f
    }

    val isFloating3dDog = floatingPopOut && !useVectorCompanion && !isCorporateLogo && videoClipKey == null
    val containerModifier = when {
        isFloating3dDog -> modifier.size(size)
        videoClipKey != null -> modifier.size(size)
        else -> modifier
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
        // Underlay: Transitional fuzzy atmospheric backdrop + dynamic feathered ground shadow
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            if (w <= 1f || h <= 1f) return@Canvas
            val bobSoftness = (1f - verticalBob * 0.22f).coerceIn(0.68f, 1f)
            val bobSpread = 1f + verticalBob * 0.08f
            val shadowShiftX = if (disableBitmapMotion) 0f else translationXPx * 0.42f
            val shadowShiftY = if (disableBitmapMotion) 0f else translationYPx * 0.20f

            // 1. Subtle atmospheric backdrop (light theme mist only; dark theme stays clean without an oval patch)
            if (!isCorporateLogo && !theme.isDark) {
                val mistRadius = if (isFloating3dDog) w * 0.78f else w * 0.48f
                val mistCenter = Offset(w * 0.50f, h * 0.48f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to Color.White.copy(alpha = if (state.isBusy) 0.66f else 0.54f),
                            0.32f to Color(0xFFF0F9FF).copy(alpha = if (state.isBusy) 0.42f else 0.34f),
                            0.62f to earGlowColor.copy(alpha = if (state.isBusy) 0.12f else 0.07f),
                            1.00f to Color.Transparent
                        ),
                        center = mistCenter,
                        radius = mistRadius
                    ),
                    radius = mistRadius,
                    center = mistCenter
                )
            }

            // 1b. Faceted Golden AI Core Star positioned clearly to the right side behind the guardian dog
            // ("AI Agent guarding the AI Core" — offset to the side so it never pokes out like a unicorn horn)
            if (!isCorporateLogo && !useVectorCompanion && (isEnterpriseEdition || isFloating3dDog)) {
                val starCenter = if (isEnterpriseEdition) {
                    Offset(w * 0.84f, h * 0.40f)
                } else {
                    Offset(w * 0.86f, h * 0.42f)
                }
                val starOuterR = if (isEnterpriseEdition) w * 0.44f else w * 0.31f
                val starPulse = if (state.isBusy) (0.93f + 0.07f * verticalBob) else 1f
                drawGoldenAiCoreStar(
                    center = starCenter,
                    outerRadius = starOuterR * starPulse,
                    isDarkTheme = theme.isDark,
                    prominence = if (isEnterpriseEdition) 1.0f else 0.85f,
                    isBusy = state.isBusy
                )
            }

            // 2. Soft diffused ambient body shadow (replaces hard silhouette cutout with feathered depth)
            val shadowTint = if (theme.isDark) Color.Black else Color(0xFF1E293B)
            val bodyShadowCenter = Offset(w * 0.51f + shadowShiftX * 0.8f, h * 0.55f + shadowShiftY)
            val bodyShadowRadius = w * 0.42f * bobSpread
            scale(scaleX = 0.84f, scaleY = 0.96f, pivot = bodyShadowCenter) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to shadowTint.copy(alpha = (if (theme.isDark) 0.34f else 0.11f) * bobSoftness),
                            0.45f to shadowTint.copy(alpha = (if (theme.isDark) 0.16f else 0.055f) * bobSoftness),
                            0.76f to shadowTint.copy(alpha = (if (theme.isDark) 0.04f else 0.015f) * bobSoftness),
                            1.00f to Color.Transparent
                        ),
                        center = bodyShadowCenter,
                        radius = bodyShadowRadius
                    ),
                    radius = bodyShadowRadius,
                    center = bodyShadowCenter
                )
            }

            // 3. True elliptical feathered ground contact shadow beneath the paws
            // Using scale() around drawCircle ensures the radial gradient reaches 0 alpha
            // smoothly on both X and Y axes with zero clipped oval boundary.
            val groundCenter = Offset(w * 0.50f + shadowShiftX, h * 0.87f)
            val penumbraRadius = w * 0.46f * bobSpread
            scale(scaleX = 1.0f, scaleY = 0.28f, pivot = groundCenter) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to shadowTint.copy(alpha = (if (theme.isDark) 0.48f else 0.17f) * bobSoftness),
                            0.42f to shadowTint.copy(alpha = (if (theme.isDark) 0.24f else 0.085f) * bobSoftness),
                            0.74f to shadowTint.copy(alpha = (if (theme.isDark) 0.06f else 0.022f) * bobSoftness),
                            1.00f to Color.Transparent
                        ),
                        center = groundCenter,
                        radius = penumbraRadius
                    ),
                    radius = penumbraRadius,
                    center = groundCenter
                )
            }
            val umbraCenter = Offset(groundCenter.x, h * 0.88f)
            val umbraRadius = w * 0.27f * bobSpread
            val umbraTint = if (theme.isDark) Color.Black else Color(0xFF0F172A)
            scale(scaleX = 1.0f, scaleY = 0.23f, pivot = umbraCenter) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to umbraTint.copy(alpha = (if (theme.isDark) 0.46f else 0.15f) * bobSoftness),
                            0.55f to umbraTint.copy(alpha = (if (theme.isDark) 0.15f else 0.045f) * bobSoftness),
                            1.00f to Color.Transparent
                        ),
                        center = umbraCenter,
                        radius = umbraRadius
                    ),
                    radius = umbraRadius,
                    center = umbraCenter
                )
            }

            if (showTelemetryEffects) {
                // Ground aura beneath circular badge companions only (floating 3D dog stays clean without an oval patch)
                if (!disableBitmapMotion && !isFloating3dDog) {
                    val auraCenter = Offset(groundCenter.x, h * 0.89f)
                    val auraRadius = w * 0.38f
                    val auraAlpha = (if (theme.isDark) 0.26f else 0.18f) * (0.72f + 0.28f * verticalBob)
                    scale(scaleX = 1.0f, scaleY = 0.28f, pivot = auraCenter) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colorStops = arrayOf(
                                    0.00f to earGlowColor.copy(alpha = auraAlpha),
                                    0.55f to earGlowColor.copy(alpha = auraAlpha * 0.35f),
                                    1.00f to Color.Transparent
                                ),
                                center = auraCenter,
                                radius = auraRadius
                            ),
                            radius = auraRadius,
                            center = auraCenter
                        )
                    }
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

            if (voiceChatIndicator != null && videoClipKey == null) {
                drawVoiceChatCometRing(
                    center = Offset(w * 0.5f, h * 0.5f),
                    radius = w * 0.485f,
                    angleDegrees = voiceChatCometAngle,
                    strokeWidth = (w * 0.05f).coerceAtLeast(2.2f),
                    tailColor = voiceChatTailColor,
                    headColor = voiceChatHeadColor
                )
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
                        state.isBusy -> 1f + (verticalBob * 0.014f)
                        else -> 1f + (verticalBob * 0.008f)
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
                val idleDogBitmap = if (isEnterpriseEdition && !isCorporateLogo) {
                    imageResource(Res.drawable.enterprise_bulldog)
                } else {
                    imageResource(Res.drawable.app_icon)
                }
                val typingDogBitmap = imageResource(Res.drawable.robot_dog_typing)
                val happyDogBitmap = imageResource(Res.drawable.robot_dog_happy)
                val sittingDogBitmap = imageResource(Res.drawable.robot_dog_sitting)
                val activePoseKey = when {
                    isCorporateLogo || isEnterpriseEdition -> "idle"
                    state.isBusy -> "typing"
                    phase == AeginMascotPhase.HAPPY_SUCCESS -> "happy"
                    else -> "idle"
                }
                val targetPx = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(32) }
                val prefilteredIdleBitmap = remember(idleDogBitmap, targetPx) {
                    downscaleProgressivelyForDisplay(idleDogBitmap, targetPx)
                }
                val prefilteredTypingBitmap = remember(typingDogBitmap, targetPx) {
                    downscaleProgressivelyForDisplay(typingDogBitmap, targetPx)
                }
                val prefilteredHappyBitmap = remember(happyDogBitmap, targetPx) {
                    downscaleProgressivelyForDisplay(happyDogBitmap, targetPx)
                }
                val prefilteredSittingBitmap = remember(sittingDogBitmap, targetPx) {
                    downscaleProgressivelyForDisplay(sittingDogBitmap, targetPx)
                }

                // Randomized independent front-paw typing taps + intermittent glance up at monitor
                var leftPawTarget by remember { mutableStateOf(0f) }
                var rightPawTarget by remember { mutableStateOf(0f) }
                var isLookingAtMonitor by remember { mutableStateOf(false) }

                LaunchedEffect(activePoseKey) {
                    leftPawTarget = 0f
                    rightPawTarget = 0f
                    if (activePoseKey != "typing") return@LaunchedEffect
                    val rng = Random(42)
                    try {
                        while (true) {
                            val moveLeft = rng.nextBoolean()
                            val burst = rng.nextInt(1, 3)
                            repeat(burst) {
                                if (moveLeft) {
                                    leftPawTarget = 0.72f + rng.nextFloat() * 0.28f
                                    delay(rng.nextLong(75L, 125L))
                                    leftPawTarget = 0f
                                } else {
                                    rightPawTarget = 0.72f + rng.nextFloat() * 0.28f
                                    delay(rng.nextLong(75L, 125L))
                                    rightPawTarget = 0f
                                }
                                delay(rng.nextLong(55L, 120L))
                            }
                            delay(rng.nextLong(80L, 210L))
                        }
                    } finally {
                        leftPawTarget = 0f
                        rightPawTarget = 0f
                    }
                }

                LaunchedEffect(activePoseKey) {
                    isLookingAtMonitor = false
                    if (activePoseKey != "typing") return@LaunchedEffect
                    val rng = Random(99)
                    try {
                        while (true) {
                            // Look down at keyboard
                            isLookingAtMonitor = false
                            delay(rng.nextLong(1400L, 2600L))
                            // Glance straight ahead as if checking the monitor
                            isLookingAtMonitor = true
                            delay(rng.nextLong(900L, 1550L))
                        }
                    } finally {
                        isLookingAtMonitor = false
                    }
                }

                val leftPawLift by animateFloatAsState(
                    targetValue = leftPawTarget,
                    animationSpec = tween(durationMillis = 75, easing = FastOutSlowInEasing),
                    label = "LeftPawTypingLift"
                )
                val rightPawLift by animateFloatAsState(
                    targetValue = rightPawTarget,
                    animationSpec = tween(durationMillis = 75, easing = FastOutSlowInEasing),
                    label = "RightPawTypingLift"
                )
                val monitorGazeAlpha by animateFloatAsState(
                    targetValue = if (isLookingAtMonitor) 1f else 0f,
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                    label = "MonitorGazeCrossfade"
                )

                val fallbackPngContent: @Composable () -> Unit = {
                    Crossfade(
                        targetState = activePoseKey,
                        animationSpec = tween(durationMillis = 220),
                        label = "RobotDogPoseCrossfade"
                    ) { poseKey ->
                    if (poseKey == "typing") {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val side = minOf(this.size.width, this.size.height)
                            val offsetX = ((this.size.width - side) / 2f).roundToInt()
                            val offsetY = ((this.size.height - side) / 2f).roundToInt()
                            val dstSize = IntSize(side.roundToInt(), side.roundToInt())
                            val dstOffset = IntOffset(offsetX, offsetY)

                            // 1. Base typing pose (body, keyboard, looking down)
                            drawImage(
                                image = prefilteredTypingBitmap,
                                dstOffset = dstOffset,
                                dstSize = dstSize,
                                filterQuality = FilterQuality.Low
                            )

                            // 2. Intermittent straight-ahead monitor gaze (crossfade head/eyes region only; exclude tail on left)
                            if (monitorGazeAlpha > 0.01f) {
                                clipRect(
                                    left = offsetX + side * 0.34f,
                                    top = offsetY.toFloat(),
                                    right = offsetX + side,
                                    bottom = offsetY + side * 0.54f
                                ) {
                                    drawImage(
                                        image = prefilteredIdleBitmap,
                                        dstOffset = dstOffset,
                                        dstSize = dstSize,
                                        alpha = monitorGazeAlpha,
                                        filterQuality = FilterQuality.Low
                                    )
                                }
                            }

                            // 2b. Real 3D closed-eyelid blink (clips ONLY the eye sockets from Gold Standard happy pose)
                            if (blinkProgress > 0.02f) {
                                drawReal3dEyeBlink(
                                    closedEyesBitmap = prefilteredHappyBitmap,
                                    dstOffset = dstOffset,
                                    dstSize = dstSize,
                                    offsetX = offsetX.toFloat(),
                                    offsetY = offsetY.toFloat(),
                                    side = side,
                                    progress = blinkProgress
                                )
                            }

                            // 3. Subtle cyan keystroke pulse beneath whichever paw taps down
                            val leftTapGlow = ((1f - leftPawLift) * 0.28f).coerceIn(0f, 0.28f)
                            val rightTapGlow = ((1f - rightPawLift) * 0.28f).coerceIn(0f, 0.28f)
                            if (leftTapGlow > 0.05f) {
                                val lpCenter = Offset(offsetX + side * 0.51f, offsetY + side * 0.895f)
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(Color(0xFF67E8F9).copy(alpha = leftTapGlow), Color.Transparent),
                                        center = lpCenter,
                                        radius = side * 0.075f
                                    ),
                                    radius = side * 0.075f,
                                    center = lpCenter
                                )
                            }
                            if (rightTapGlow > 0.05f) {
                                val rpCenter = Offset(offsetX + side * 0.68f, offsetY + side * 0.865f)
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(Color(0xFF67E8F9).copy(alpha = rightTapGlow), Color.Transparent),
                                        center = rpCenter,
                                        radius = side * 0.075f
                                    ),
                                    radius = side * 0.075f,
                                    center = rpCenter
                                )
                            }

                            // 4. Independent front-left & front-right paw lift/tap animation
                            if (leftPawLift > 0.02f) {
                                val liftPx = -leftPawLift * side * 0.032f
                                val pawPivot = Offset(offsetX + side * 0.515f, offsetY + side * 0.86f)
                                val leftPawClip = Path().apply {
                                    addOval(
                                        Rect(
                                            left = offsetX + side * 0.445f,
                                            top = offsetY + side * 0.815f,
                                            right = offsetX + side * 0.585f,
                                            bottom = offsetY + side * 0.915f
                                        )
                                    )
                                }
                                translate(left = 0f, top = liftPx) {
                                    rotate(degrees = -leftPawLift * 4.5f, pivot = pawPivot) {
                                        clipPath(leftPawClip) {
                                            drawImage(
                                                image = prefilteredTypingBitmap,
                                                dstOffset = dstOffset,
                                                dstSize = dstSize,
                                                filterQuality = FilterQuality.Low
                                            )
                                        }
                                    }
                                }
                            }

                            if (rightPawLift > 0.02f) {
                                val liftPx = -rightPawLift * side * 0.032f
                                val pawPivot = Offset(offsetX + side * 0.685f, offsetY + side * 0.835f)
                                val rightPawClip = Path().apply {
                                    addOval(
                                        Rect(
                                            left = offsetX + side * 0.615f,
                                            top = offsetY + side * 0.785f,
                                            right = offsetX + side * 0.755f,
                                            bottom = offsetY + side * 0.885f
                                        )
                                    )
                                }
                                translate(left = 0f, top = liftPx) {
                                    rotate(degrees = rightPawLift * 4.5f, pivot = pawPivot) {
                                        clipPath(rightPawClip) {
                                            drawImage(
                                                image = prefilteredTypingBitmap,
                                                dstOffset = dstOffset,
                                                dstSize = dstSize,
                                                filterQuality = FilterQuality.Low
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else if (poseKey == "idle" && !isCorporateLogo && !isEnterpriseEdition) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val side = minOf(this.size.width, this.size.height)
                            val offsetX = ((this.size.width - side) / 2f).roundToInt()
                            val offsetY = ((this.size.height - side) / 2f).roundToInt()
                            val dstSize = IntSize(side.roundToInt(), side.roundToInt())
                            val dstOffset = IntOffset(offsetX, offsetY)

                            // 1. Base Gold Standard idle pose (smoothly transitions between standing & sitting)
                            if (sittingIdleAlpha < 0.99f) {
                                drawImage(
                                    image = prefilteredIdleBitmap,
                                    dstOffset = dstOffset,
                                    dstSize = dstSize,
                                    alpha = 1f - sittingIdleAlpha,
                                    filterQuality = FilterQuality.Low
                                )
                            }
                            if (sittingIdleAlpha > 0.01f) {
                                drawImage(
                                    image = prefilteredSittingBitmap,
                                    dstOffset = dstOffset,
                                    dstSize = dstSize,
                                    alpha = sittingIdleAlpha,
                                    filterQuality = FilterQuality.Low
                                )
                            }

                            // 2. Intermittent bored/curious downward glance (head/eyes region only; exclude tail on left)
                            if (idleGlanceDownAlpha > 0.01f) {
                                clipRect(
                                    left = offsetX + side * 0.34f,
                                    top = offsetY.toFloat(),
                                    right = offsetX + side,
                                    bottom = offsetY + side * 0.54f
                                ) {
                                    drawImage(
                                        image = prefilteredTypingBitmap,
                                        dstOffset = dstOffset,
                                        dstSize = dstSize,
                                        alpha = idleGlanceDownAlpha,
                                        filterQuality = FilterQuality.Low
                                    )
                                }
                            }

                            // 3. Real 3D closed-eyelid blink (clips ONLY the eye sockets from Gold Standard happy pose)
                            if (blinkProgress > 0.02f) {
                                drawReal3dEyeBlink(
                                    closedEyesBitmap = prefilteredHappyBitmap,
                                    dstOffset = dstOffset,
                                    dstSize = dstSize,
                                    offsetX = offsetX.toFloat(),
                                    offsetY = offsetY.toFloat(),
                                    side = side,
                                    progress = blinkProgress
                                )
                            }
                        }
                    } else {
                        val poseBitmap = when (poseKey) {
                            "happy" -> prefilteredHappyBitmap
                            else -> prefilteredIdleBitmap
                        }
                        Box(modifier = Modifier.fillMaxSize()) {
                            Image(
                                bitmap = poseBitmap,
                                contentDescription = run {
                                    val status = mascotStatusText(state.statusLabel)
                                    when {
                                        isCorporateLogo -> uiTextFormat("Brand Assistant ({0})", status)
                                        isEnterpriseEdition -> uiTextFormat("Aegis Enterprise Guardian ({0})", status)
                                        else -> uiTextFormat("Aegis Assistant ({0})", status)
                                    }
                                },
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.Low,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    }
                }

                if (videoClipKey != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                    ) {
                        PlatformMascotVideoLoop(
                            clipKey = videoClipKey,
                            modifier = Modifier.fillMaxSize(),
                            fallback = fallbackPngContent
                        )
                        // Calm aqua inner bubble glow when idle/listening; when working, smoothly blends
                        // into smoky, drifting multi-color (red, electric blue, orange) aurora wisps inside the bubble.
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val r = minOf(this.size.width, this.size.height) * 0.5f
                            if (r <= 1f) return@Canvas
                            val c = Offset(this.size.width * 0.5f, this.size.height * 0.5f)

                            // 1. Steady inside-ear aqua bubble rim (slightly bolder glass-bubble feel)
                            val aquaRim = Color(0xFF4BE8F8)
                            val zeroAqua = aquaRim.copy(alpha = 0f)
                            val baseRimAlpha = (if (theme.isDark) 0.34f else 0.42f) *
                                (1f - 0.55f * workingNeonProgress)
                            if (baseRimAlpha > 0.01f) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colorStops = arrayOf(
                                            0.00f to zeroAqua,
                                            0.74f to zeroAqua,
                                            0.86f to aquaRim.copy(alpha = baseRimAlpha * 0.38f),
                                            0.95f to aquaRim.copy(alpha = baseRimAlpha * 0.80f),
                                            1.00f to aquaRim.copy(alpha = baseRimAlpha)
                                        ),
                                        center = c,
                                        radius = r
                                    ),
                                    radius = r,
                                    center = c
                                )
                            }

                            // 2. Voice Chat live comet ring — a colour-transition comet orbiting the circular
                            //    border; colour + spin speed mirror the active hands-free voice phase.
                            if (voiceChatIndicator != null) {
                                drawVoiceChatCometRing(
                                    center = c,
                                    radius = r * 0.985f,
                                    angleDegrees = voiceChatCometAngle,
                                    strokeWidth = (r * 0.085f).coerceAtLeast(2.4f),
                                    tailColor = voiceChatTailColor,
                                    headColor = voiceChatHeadColor
                                )
                            }
                        }
                    }
                } else {
                    fallbackPngContent()
                }
            }
        }
    }
}

/**
 * Draws a real 3D-shaded closed-eyelid blink by crossfading ONLY Aegi's left and right eye sockets
 * from the pixel-aligned Gold Standard closed-eye artwork (`robot_dog_happy.png`), avoiding flat
 * vector patches over the 3D raster artwork.
 */
private fun DrawScope.drawReal3dEyeBlink(
    closedEyesBitmap: ImageBitmap,
    dstOffset: IntOffset,
    dstSize: IntSize,
    offsetX: Float,
    offsetY: Float,
    side: Float,
    progress: Float
) {
    val p = progress.coerceIn(0f, 1f)
    val eyesClip = Path().apply {
        addOval(
            Rect(
                left = offsetX + side * 0.482f,
                top = offsetY + side * 0.305f,
                right = offsetX + side * 0.618f,
                bottom = offsetY + side * 0.442f
            )
        )
        addOval(
            Rect(
                left = offsetX + side * 0.696f,
                top = offsetY + side * 0.295f,
                right = offsetX + side * 0.790f,
                bottom = offsetY + side * 0.420f
            )
        )
    }
    clipPath(eyesClip) {
        drawImage(
            image = closedEyesBitmap,
            dstOffset = dstOffset,
            dstSize = dstSize,
            alpha = p,
            filterQuality = FilterQuality.Low
        )
    }
}

/**
 * Draws the 3D faceted Golden 4-Point AI Core Star behind the guardian dog
 * ("the gold star is the Artificial Intelligence; the dog is the AI Agent guarding the AI Core").
 * Rendered as infinite-resolution vector geometry with alternating sunlit & burnished gold bevels
 * plus a soft luminous golden aura so it stays razor-smooth at every DPI and never shimmers.
 */
/**
 * "Voice Chat live" indicator: a comet-like stroke that orbits the mascot's circular border.
 * The tail fades from transparent into the phase tail colour and ends in a bright head spark, so
 * the active voice state reads at a glance — including on the small floating overlay dot while
 * the Aegin app is minimized.
 */
private fun DrawScope.drawVoiceChatCometRing(
    center: Offset,
    radius: Float,
    angleDegrees: Float,
    strokeWidth: Float,
    tailColor: Color,
    headColor: Color
) {
    if (radius <= 1f || strokeWidth <= 0f) return
    val ringRadius = (radius - strokeWidth * 0.5f).coerceAtLeast(1f)
    val cometBrush = Brush.sweepGradient(
        colorStops = arrayOf(
            0.00f to tailColor.copy(alpha = 0f),
            0.32f to tailColor.copy(alpha = 0.20f),
            0.62f to tailColor.copy(alpha = 0.55f),
            0.84f to headColor.copy(alpha = 0.80f),
            0.96f to headColor.copy(alpha = 0.96f),
            1.00f to headColor.copy(alpha = 1f)
        ),
        center = center
    )
    rotate(degrees = angleDegrees, pivot = center) {
        drawCircle(
            brush = cometBrush,
            radius = ringRadius,
            center = center,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
        )
        // Bright comet head sitting on the seam where the tail wraps back to transparent.
        val head = Offset(center.x + ringRadius, center.y)
        drawCircle(color = headColor.copy(alpha = 0.28f), radius = strokeWidth * 2.1f, center = head)
        drawCircle(color = headColor.copy(alpha = 0.92f), radius = strokeWidth * 1.02f, center = head)
        drawCircle(color = Color.White.copy(alpha = 0.85f), radius = strokeWidth * 0.46f, center = head)
    }
}

private fun DrawScope.drawGoldenAiCoreStar(
    center: Offset,
    outerRadius: Float,
    isDarkTheme: Boolean,
    prominence: Float = 1.0f,
    isBusy: Boolean = false
) {
    if (outerRadius <= 1f) return

    val outerVert = outerRadius * 1.12f
    val outerHoriz = outerRadius * 0.92f
    val innerDiag = outerRadius * 0.25f

    val top = Offset(center.x, center.y - outerVert)
    val bottom = Offset(center.x, center.y + outerVert)
    val left = Offset(center.x - outerHoriz, center.y)
    val right = Offset(center.x + outerHoriz, center.y)

    val ne = Offset(center.x + innerDiag, center.y - innerDiag)
    val se = Offset(center.x + innerDiag, center.y + innerDiag)
    val sw = Offset(center.x - innerDiag, center.y + innerDiag)
    val nw = Offset(center.x - innerDiag, center.y - innerDiag)

    val brightGold = Color(0xFFFFF3B0).copy(alpha = 0.96f * prominence)
    val midGold = Color(0xFFF5C142).copy(alpha = 0.94f * prominence)
    val deepGold = Color(0xFFB4690E).copy(alpha = 0.92f * prominence)
    val shadowGold = Color(0xFF8A4B08).copy(alpha = 0.88f * prominence)

    fun drawFacet(p1: Offset, p2: Offset, startColor: Color, endColor: Color) {
        val path = Path().apply {
            moveTo(center.x, center.y)
            lineTo(p1.x, p1.y)
            lineTo(p2.x, p2.y)
            close()
        }
        drawPath(
            path = path,
            brush = Brush.linearGradient(
                colors = listOf(startColor, endColor),
                start = center,
                end = p1
            )
        )
    }

    // 8 beveled facets (light from upper-left creates crisp 3D metallic relief)
    drawFacet(top, nw, brightGold, midGold)
    drawFacet(top, ne, midGold, deepGold)
    drawFacet(right, ne, brightGold, midGold)
    drawFacet(right, se, deepGold, shadowGold)
    drawFacet(bottom, se, midGold, shadowGold)
    drawFacet(bottom, sw, deepGold, shadowGold)
    drawFacet(left, sw, midGold, deepGold)
    drawFacet(left, nw, brightGold, midGold)

    // Subtle specular core glint at the center of the AI star
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.85f * prominence),
                Color(0xFFFFF3B0).copy(alpha = 0.35f * prominence),
                Color.Transparent
            ),
            center = center,
            radius = outerRadius * 0.24f
        ),
        radius = outerRadius * 0.24f,
        center = center
    )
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
            filterQuality = FilterQuality.Low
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
