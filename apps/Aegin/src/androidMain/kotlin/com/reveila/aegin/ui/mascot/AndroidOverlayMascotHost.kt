package com.reveila.aegin.ui.mascot

import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * Android `SYSTEM_ALERT_WINDOW` floating mascot host. Every overlay window gets its own
 * [OverlayLifecycleOwner] (lifecycle + saved-state registry) attached to the *root* container view,
 * so `rememberInfiniteTransition` keeps animating while floating over other apps and repeated
 * minimize/restore cycles never re-restore an already-restored [SavedStateRegistry].
 */
class AndroidOverlayMascotHost(
    private val context: Context,
    private val controller: AeginMascotController,
    private val onMascotTapped: () -> Unit
) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var overlayView: View? = null
    private var overlayOwner: OverlayLifecycleOwner? = null

    /** Last drag position (px) so the dot re-appears where the user left it within this process. */
    private var lastX: Int? = null
    private var lastY: Int? = null

    /** True while the floating dot is attached to the [WindowManager]. */
    val isShowing: Boolean get() = overlayView != null

    /** Attaches the floating dot; returns false when the WindowManager rejected the overlay. */
    fun show(): Boolean {
        if (overlayView != null) return true

        val displayMetrics = context.resources.displayMetrics
        val density = displayMetrics.density
        val dotSizePx = (72f * density).toInt()
        val maxStartX = (displayMetrics.widthPixels - dotSizePx).coerceAtLeast(0)
        val maxStartY = (displayMetrics.heightPixels - dotSizePx).coerceAtLeast(0)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (lastX ?: maxStartX).coerceIn(0, maxStartX)
            y = (lastY ?: (180f * density).toInt()).coerceIn(0, maxStartY)
        }

        val composeView = ComposeView(context).apply {
            setContent {
                // Dedicated video host: the in-app mascot keeps its own AnimatedImageDrawable
                // instance, so dismissing this overlay never freezes the app-window mascot.
                CompositionLocalProvider(LocalMascotVideoHost provides MascotVideoHost.OVERLAY) {
                    val state by controller.state.collectAsState()
                    AeginRobotDogMascot(
                        state = state,
                        mode = AeginMascotMode.COMPANION,
                        size = 64.dp
                    )
                }
            }
        }

        // Drag the mascot freely around the display; a tap (no drag) restores the app.
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        val container = OverlayDragContainer(context) { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && kotlin.math.abs(dx) + kotlin.math.abs(dy) > touchSlop) {
                        dragging = true
                    }
                    if (dragging) {
                        val metrics = context.resources.displayMetrics
                        val maxX = (metrics.widthPixels - view.width).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - view.height).coerceAtLeast(0)
                        params.x = (startX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (startY + dy.toInt()).coerceIn(0, maxY)
                        lastX = params.x
                        lastY = params.y
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) onMascotTapped()
                    dragging = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                }
            }
        }
        // The container is the root view handed to the WindowManager, so Compose resolves its
        // lifecycle / saved-state owners from the container. A fresh owner per overlay window is
        // required: a SavedStateRegistry can only be restored once, so re-using one across a
        // show → dismiss → show cycle throws IllegalStateException.
        val owner = OverlayLifecycleOwner()
        container.setViewTreeLifecycleOwner(owner)
        container.setViewTreeSavedStateRegistryOwner(owner)
        container.addView(
            composeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        if (runCatching { windowManager.addView(container, params) }.isFailure) {
            runCatching { owner.destroy() }
            return false
        }
        overlayOwner = owner
        overlayView = container
        return true
    }

    /** Detaches the floating dot and tears down its Compose lifecycle. */
    fun dismiss() {
        val view = overlayView ?: return
        overlayView = null
        val owner = overlayOwner
        overlayOwner = null
        runCatching { owner?.destroy() }
        runCatching { windowManager.removeView(view) }
    }
}

/**
 * Per-overlay-window [LifecycleOwner] + [SavedStateRegistryOwner]. Compose requires both on the
 * WindowManager root view; creating a fresh pair for every [AndroidOverlayMascotHost.show] call
 * keeps repeated minimize → restore → minimize cycles safe (a [SavedStateRegistry] restores once).
 */
private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    init {
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun destroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }
}

/** Transparent touch container that routes every touch to [onTouch] (drag + tap) before Compose. */
private class OverlayDragContainer(
    context: Context,
    private val onTouch: (View, MotionEvent) -> Unit
) : FrameLayout(context) {
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        onTouch(this, ev)
        return true
    }
}
