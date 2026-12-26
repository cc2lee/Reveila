package com.reveila.aegin.ui.mascot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

/**
 * On-screen host that renders a mascot clip. Platforms that cache decoded clips (Android's
 * `AnimatedImageDrawable` is stateful: one callback + one visibility flag) must keep a separate
 * instance per host — sharing one animated drawable between the app window and the floating
 * "Minimized" dot freezes the in-app mascot as soon as the dot is torn down.
 */
enum class MascotVideoHost {
    /** The regular app window (Home header, setup wizard, companion selector preview). */
    APP,

    /** The Android `SYSTEM_ALERT_WINDOW` floating companion dot shown while minimized. */
    OVERLAY
}

/** Host the surrounding [PlatformMascotVideoLoop] renders into; defaults to the app window. */
val LocalMascotVideoHost = staticCompositionLocalOf { MascotVideoHost.APP }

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
