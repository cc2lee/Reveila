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
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory cache for Android API 28+ native [AnimatedImageDrawable] animated WebP mascot clips.
 * Pre-warming all 4 clips (~1.9 MB total) makes state transitions (idle <-> listening <-> working <-> happy)
 * instantaneous (0ms frame swap) with crisp lossless/high-bitrate detail matching Windows Desktop.
 */
private object AndroidMascotWebpCache {
    private val drawableCache = ConcurrentHashMap<Int, Drawable>()

    fun getOrDecode(context: Context, rawResId: Int): Drawable? {
        drawableCache[rawResId]?.let { return it }
        return runCatching {
            val source = ImageDecoder.createSource(context.resources, rawResId)
            val drawable = ImageDecoder.decodeDrawable(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            if (drawable is AnimatedImageDrawable) {
                drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            }
            drawableCache.putIfAbsent(rawResId, drawable) ?: drawable
        }.getOrNull()
    }

    fun prewarmAll(context: Context) {
        val pkg = context.packageName
        for (key in listOf("idle", "listening", "working", "happy")) {
            val resId = context.resources.getIdentifier("mascot_$key", "raw", pkg)
            if (resId != 0 && !drawableCache.containsKey(resId)) {
                getOrDecode(context, resId)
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

    LaunchedEffect(rawResId) {
        val decoded = withContext(Dispatchers.IO) {
            AndroidMascotWebpCache.getOrDecode(appContext, rawResId)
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

    // Pre-warm remaining clips in the background so future transitions are instant.
    LaunchedEffect(appContext) {
        withContext(Dispatchers.IO) {
            AndroidMascotWebpCache.prewarmAll(appContext)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            (activeDrawable as? AnimatedImageDrawable)?.stop()
        }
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
