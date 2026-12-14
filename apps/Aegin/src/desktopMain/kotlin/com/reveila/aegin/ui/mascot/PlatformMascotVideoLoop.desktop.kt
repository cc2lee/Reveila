package com.reveila.aegin.ui.mascot

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image as SkiaImage
import java.util.concurrent.ConcurrentHashMap

private object DesktopMascotAnimCache {
    private val rawBytesCache = ConcurrentHashMap<String, ByteArray>()

    fun loadBytes(clipKey: String): ByteArray? {
        val key = clipKey.lowercase()
        rawBytesCache[key]?.let { return it }
        val resourcePath = "/mascot/mascot_$key.webp"
        val stream = DesktopMascotAnimCache::class.java.getResourceAsStream(resourcePath) ?: return null
        val bytes = stream.use { it.readBytes() }
        if (bytes.isEmpty()) return null
        rawBytesCache[key] = bytes
        return bytes
    }
}

@Composable
actual fun PlatformMascotVideoLoop(
    clipKey: String,
    modifier: Modifier,
    fallback: @Composable () -> Unit
) {
    var currentFrame by remember(clipKey) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(clipKey) {
        val bytes = withContext(Dispatchers.IO) { DesktopMascotAnimCache.loadBytes(clipKey) }
        if (bytes == null) return@LaunchedEffect

        val codec = runCatching { Codec.makeFromData(Data.makeFromBytes(bytes)) }.getOrNull()
            ?: return@LaunchedEffect

        try {
            val frameCount = codec.frameCount.coerceAtLeast(1)
            val frameInfos = codec.framesInfo
            val bitmap = Bitmap().apply { allocPixels(codec.imageInfo) }

            var frameIndex = 0
            while (isActive) {
                val decoded: ImageBitmap? = withContext(Dispatchers.Default) {
                    runCatching {
                        val priorFrame = if (frameIndex == 0) -1 else frameIndex - 1
                        codec.readPixels(bitmap, frameIndex, priorFrame)
                        SkiaImage.makeFromBitmap(bitmap).toComposeImageBitmap()
                    }.getOrNull()
                }
                if (decoded != null) {
                    currentFrame = decoded
                }

                val durationMs = frameInfos.getOrNull(frameIndex)?.duration?.toLong()
                    ?.takeIf { it > 0L } ?: 50L
                delay(durationMs)
                frameIndex = (frameIndex + 1) % frameCount
            }
        } finally {
            runCatching { codec.close() }
        }
    }

    Box(modifier = modifier) {
        val frame = currentFrame
        if (frame != null) {
            Image(
                bitmap = frame,
                contentDescription = "Aegin 3D Mascot ($clipKey)",
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            fallback()
        }
    }
}
