package com.reveila.aegin.ui

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Platform window / "Minimize App" state surfaced to the shared UI.
 *
 * - [isMinimized]: the app is currently collapsed into the floating mascot "dot".
 * - [isStandaloneWindow]: the app runs inside a popup/freeform window that already has its own
 *   title-bar Minimize button (Android freeform). When true the built-in Minimize button is hidden.
 * - [supportsMinimize]: whether the current platform can minimize to the floating companion dot.
 */
data class AeginWindowUiState(
    val isMinimized: Boolean = false,
    val isStandaloneWindow: Boolean = false,
    val supportsMinimize: Boolean = false,
    /** Android "Display over other apps" overlay permission granted (always true elsewhere). */
    val overlayPermissionGranted: Boolean = true
)

/**
 * Drives the [Minimize App] feature from shared UI. Platform entry points (Desktop `Main.kt`,
 * Android `MainActivity`) create an instance wired to their window operations and provide it to the
 * UI through [LocalAeginWindowController].
 */
class AeginWindowController(
    initial: AeginWindowUiState = AeginWindowUiState(),
    private val onMinimize: () -> Unit = {},
    private val onRestore: () -> Unit = {},
    private val onRequestOverlayPermission: () -> Unit = {}
) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<AeginWindowUiState> = _state.asStateFlow()

    /** Collapses the app window into the floating mascot dot (no-op when unsupported). */
    fun minimizeApp() {
        if (_state.value.supportsMinimize) onMinimize()
    }

    /** Restores the app from the floating mascot dot. */
    fun restoreApp() {
        onRestore()
    }

    fun update(transform: (AeginWindowUiState) -> AeginWindowUiState) {
        _state.update(transform)
    }

    fun setMinimized(minimized: Boolean) {
        _state.update { it.copy(isMinimized = minimized) }
    }

    fun setStandaloneWindow(standalone: Boolean) {
        _state.update { it.copy(isStandaloneWindow = standalone) }
    }

    /** Records whether the Android "Display over other apps" overlay permission is granted. */
    fun setOverlayPermissionGranted(granted: Boolean) {
        _state.update { it.copy(overlayPermissionGranted = granted) }
    }

    /** Asks the platform to open the OS screen where the user grants the overlay permission. */
    fun requestOverlayPermission() {
        onRequestOverlayPermission()
    }
}

/** Default is a no-op controller (used on iOS / WasmJS, and in previews/tests). */
val LocalAeginWindowController = staticCompositionLocalOf { AeginWindowController() }
