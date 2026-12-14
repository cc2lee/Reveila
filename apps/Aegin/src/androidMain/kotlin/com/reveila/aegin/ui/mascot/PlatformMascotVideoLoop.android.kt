package com.reveila.aegin.ui.mascot

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView

@Composable
actual fun PlatformMascotVideoLoop(
    clipKey: String,
    modifier: Modifier,
    fallback: @Composable () -> Unit
) {
    val context = LocalContext.current
    val resName = remember(clipKey) { "mascot_${clipKey.lowercase()}" }
    val rawResId = remember(resName, context) {
        context.resources.getIdentifier(resName, "raw", context.packageName)
    }

    if (rawResId == 0) {
        Box(modifier = modifier) { fallback() }
        return
    }

    var isVideoReady by remember(rawResId) { mutableStateOf(false) }
    var activePlayer by remember(rawResId) { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(rawResId) {
        onDispose {
            runCatching {
                activePlayer?.stop()
                activePlayer?.release()
            }
            activePlayer = null
        }
    }

    Box(modifier = modifier) {
        // Keep static 3D fallback visible underneath until the first decoded video frame paints (zero black flash)
        if (!isVideoReady) {
            fallback()
        }

        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .alpha(if (isVideoReady) 1f else 0f),
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = false
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
                            startLoopingPlayer(
                                ctx = ctx,
                                resId = rawResId,
                                surfaceTexture = surfaceTexture,
                                onCreated = { mp -> activePlayer = mp },
                                onFirstFrame = { isVideoReady = true }
                            )
                        }

                        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            runCatching {
                                activePlayer?.stop()
                                activePlayer?.release()
                            }
                            activePlayer = null
                            isVideoReady = false
                            return true
                        }

                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
                    }
                }
            }
        )
    }
}

private fun startLoopingPlayer(
    ctx: android.content.Context,
    resId: Int,
    surfaceTexture: SurfaceTexture,
    onCreated: (MediaPlayer) -> Unit,
    onFirstFrame: () -> Unit
) {
    val uri = Uri.parse("android.resource://${ctx.packageName}/$resId")
    val player = MediaPlayer()
    onCreated(player)
    runCatching {
        player.setDataSource(ctx, uri)
        player.setSurface(Surface(surfaceTexture))
        player.isLooping = true
        player.setVolume(0f, 0f)
        player.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
        player.setOnInfoListener { _, what, _ ->
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                onFirstFrame()
            }
            false
        }
        player.setOnPreparedListener { mp ->
            mp.start()
            onFirstFrame()
        }
        player.prepareAsync()
    }.onFailure {
        runCatching { player.release() }
    }
}
