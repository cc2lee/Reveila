package com.reveila.aegin.ui.mascot

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Hardware-decoded seamless looping 3D mascot video player clipped inside the mascot avatar.
 * Falls back cleanly to [fallback] on platforms without local video clips or while the first frame loads.
 */
@Composable
expect fun PlatformMascotVideoLoop(
    clipKey: String,
    modifier: Modifier = Modifier,
    fallback: @Composable () -> Unit
)
