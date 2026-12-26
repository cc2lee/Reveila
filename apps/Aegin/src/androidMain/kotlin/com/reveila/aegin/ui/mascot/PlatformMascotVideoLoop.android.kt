package com.reveila.aegin.ui.mascot

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory cache for Android API 28+ native [AnimatedImageDrawable] animated WebP mascot clips.
 * Pre-warming all 4 clips (~1.9 MB total) makes state transitions (idle <-> listening <-> working <-> happy)
 * instantaneous (0ms frame swap) with crisp lossless/high-bitrate detail matching Windows Desktop.
 *
 * Instances are cached per [MascotVideoHost]: an [AnimatedImageDrawable] is stateful (it owns a
 * single [Drawable.Callback] and visibility flag), so the floating "Minimized" dot must never be
 * handed the same instance as the app window — otherwise tearing the dot down freezes the in-app
 * mascot until it is re-attached to a view.
 */
private object AndroidMascotWebpCache {
    private val drawableCache = ConcurrentHashMap<String, Drawable>()

    private fun key(host: MascotVideoHost, rawResId: Int): String = "${host.name}:$rawResId"

    fun getOrDecode(context: Context, host: MascotVideoHost, rawResId: Int): Drawable? {
        val cacheKey = key(host, rawResId)
        drawableCache[cacheKey]?.let { return it }
        return runCatching {
            val source = ImageDecoder.createSource(context.resources, rawResId)
            val drawable = ImageDecoder.decodeDrawable(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            if (drawable is AnimatedImageDrawable) {
                drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            }
            drawableCache.putIfAbsent(cacheKey, drawable) ?: drawable
        }.getOrNull()
    }

    /** Pre-warms the app-window clips; the floating dot only needs the clip it is showing. */
    fun prewarmAll(context: Context, host: MascotVideoHost) {
        val pkg = context.packageName
        for (clipName in listOf("idle", "listening", "working", "happy")) {
            val resId = context.resources.getIdentifier("mascot_$clipName", "raw", pkg)
            if (resId != 0 && !drawableCache.containsKey(key(host, resId))) {
                getOrDecode(context, host, resId)
            }
        }
    }
}

@Composable
actual fun PlatformMascotVideoLoop(
    clipKey: String,
    modifier: Modifier,
    fallback: @Composable () -> Unit
) {
    val context = LocalContext.current
    val videoHost = LocalMascotVideoHost.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val resName = remember(clipKey) { "mascot_${clipKey.lowercase()}" }
    val rawResId = remember(resName, appContext) {
        appContext.resources.getIdentifier(resName, "raw", appContext.packageName)
    }

    if (rawResId == 0) {
        Box(modifier = modifier) { fallback() }
        return
    }

    // Keep the previous drawable visible until the requested clip is ready (0ms flash-free swap).
    var activeDrawable by remember { mutableStateOf<Drawable?>(null) }

    LaunchedEffect(rawResId, videoHost) {
        val decoded = withContext(Dispatchers.IO) {
            AndroidMascotWebpCache.getOrDecode(appContext, videoHost, rawResId)
        }
        if (decoded != null) {
            (activeDrawable as? AnimatedImageDrawable)?.stop()
            activeDrawable = decoded
            if (decoded is AnimatedImageDrawable) {
                decoded.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                decoded.start()
            }
        }
    }

    // Pre-warm remaining clips in the background so future transitions are instant. The floating
    // dot only ever renders the clip for the current phase, so it decodes on demand instead.
    LaunchedEffect(appContext, videoHost) {
        if (videoHost != MascotVideoHost.APP) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            AndroidMascotWebpCache.prewarmAll(appContext, videoHost)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            (activeDrawable as? AnimatedImageDrawable)?.stop()
        }
    }

    // An AnimatedImageDrawable stops animating while its window is invisible (app sent to the
    // background, e.g. after "Minimize"), and the cached instance is not re-attached on return, so
    // restart it explicitly when the host becomes visible again.
    val hostView = LocalView.current
    val hostLifecycleOwner = remember(hostView) { hostView.findViewTreeLifecycleOwner() }
    DisposableEffect(hostLifecycleOwner, activeDrawable) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                val drawable = activeDrawable as? AnimatedImageDrawable
                if (drawable != null && !drawable.isRunning) {
                    drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                    drawable.start()
                }
            }
        }
        hostLifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose { hostLifecycleOwner?.lifecycle?.removeObserver(observer) }
    }

    Box(modifier = modifier) {
        if (activeDrawable == null) {
            fallback()
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        adjustViewBounds = false
                    }
                },
                update = { imageView ->
                    val current = activeDrawable
                    if (imageView.drawable !== current) {
                        imageView.setImageDrawable(current)
                    }
                    if (current is AnimatedImageDrawable && !current.isRunning) {
                        current.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                        current.start()
                    }
                }
            )
        }
    }
}
