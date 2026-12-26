package com.reveila.aegin

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.reveila.aegin.bridge.AeginBridge
import com.reveila.aegin.ui.i18n.AppLanguage
import com.reveila.aegin.ui.i18n.uiTextFor
import com.reveila.aegin.ui.i18n.uiTextFormatFor
import com.reveila.aegin.ui.i18n.mascotStatusTextFor
import com.reveila.aegin.ui.AeginApp
import com.reveila.aegin.ui.AeginWindowController
import com.reveila.aegin.ui.AeginWindowUiState
import com.reveila.tools.browser.HeadlessChromiumDriver
import com.reveila.aegin.ui.mascot.AeginMascotController
import com.reveila.aegin.ui.mascot.WindowsFloatingMascot
import com.reveila.aegin.ui.mascot.WindowsMascotTrayRenderer
import java.awt.Image as AwtImage
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Image as SkiaImage

fun main(args: Array<String>) {
    // Support headless verification mode for CI / build validation on Windows & macOS
    if (args.any { it == "--verify-headless" }) {
        runBlocking {
            println("===============================================================================")
            println("         AEGIN (KOTLIN MULTIPLATFORM) - HEADLESS ENGINE VERIFICATION           ")
            println("===============================================================================")
            val started = AeginBridge.startService()
            val status = AeginBridge.getEngineStatus()
            val stats = AeginBridge.getVaultStats()
            val (answer, sessionId) = AeginBridge.askAgent(
                "Summarize the Reveila Sovereign AI & Aegin Architecture from the KnowledgeVault.",
                null,
                null
            )
            println("[AeginVerify] Engine Started     : $started (${status.status} on ${status.platform})")
            println("[AeginVerify] Storage Mount Path : ${status.storageMountPath}")
            println("[AeginVerify] KnowledgeVault     : ${stats.documentCount} docs, ${stats.chunkCount} vector chunks")
            println("[AeginVerify] Session ID         : $sessionId")
            println("[AeginVerify] Agent Response     : $answer")
            AeginBridge.triggerEmergencyStop()
            println("===============================================================================")
            if (!started || stats.chunkCount <= 0) {
                kotlin.system.exitProcess(1)
            }
        }
        return
    }

    application {
        val mascotController = remember { AeginMascotController() }
        val mascotState by mascotController.state.collectAsState()
        var showFloatingCompanion by remember { mutableStateOf(false) }
        var trayFrameIndex by remember { mutableIntStateOf(0) }

        LaunchedEffect(mascotState.isBusy, mascotState.phase) {
            if (mascotState.isBusy) {
                while (true) {
                    delay(220L)
                    trayFrameIndex = (trayFrameIndex + 1) % 8
                }
            } else {
                trayFrameIndex = 0
            }
        }

        val windowState = rememberWindowState(
            size = DpSize(1180.dp, 780.dp),
            position = WindowPosition(Alignment.Center)
        )
        val windowController = remember {
            AeginWindowController(
                initial = AeginWindowUiState(isMinimized = false, isStandaloneWindow = false, supportsMinimize = true),
                onMinimize = {
                    windowState.isMinimized = true
                    showFloatingCompanion = true
                },
                onRestore = {
                    windowState.isMinimized = false
                    showFloatingCompanion = false
                }
            )
        }
        // Minimizing the main window (OS minimize button or the built-in Minimize button) collapses
        // the app into the floating mascot dot; restoring the window hides the dot again.
        LaunchedEffect(windowState.isMinimized) {
            showFloatingCompanion = windowState.isMinimized
            windowController.setMinimized(windowState.isMinimized)
        }
        val windowIconBytes = remember {
            Thread.currentThread().contextClassLoader
                ?.getResourceAsStream("aegin_icon.png")
                ?.use { it.readBytes() }
        }
        val windowIcon = remember(windowIconBytes) {
            windowIconBytes?.let { bytes ->
                BitmapPainter(
                    image = SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap(),
                    filterQuality = FilterQuality.High
                )
            }
        }
        val multiResWindowIcons = remember(windowIconBytes) {
            windowIconBytes?.let { buildMultiResolutionWindowIcons(it) }.orEmpty()
        }

        val trayIconPainter = remember(mascotState.phase, trayFrameIndex) {
            BitmapPainter(
                WindowsMascotTrayRenderer.renderTrayFrameBitmap(
                    state = mascotState,
                    frameIndex = trayFrameIndex
                )
            )
        }

        val trayLanguage = AppLanguage.fromCode(AeginBridge.getStorageItem("app_language"))
        Tray(
            icon = trayIconPainter,
            tooltip = uiTextFormatFor(trayLanguage, "Aegin — {0}", mascotStatusTextFor(trayLanguage, mascotState.statusLabel)),
            menu = {
                Item(
                    text = uiTextFor(trayLanguage, "Minimize to Companion"),
                    onClick = { windowState.isMinimized = true }
                )
                Item(
                    text = uiTextFor(trayLanguage, "Quit Aegin"),
                    onClick = {
                        runBlocking { AeginBridge.triggerEmergencyStop() }
                        HeadlessChromiumDriver.shutdownShared()
                        exitApplication()
                    }
                )
            }
        )

        Window(
            onCloseRequest = {
                runBlocking {
                    AeginBridge.triggerEmergencyStop()
                }
                HeadlessChromiumDriver.shutdownShared()
                exitApplication()
            },
            state = windowState,
            title = "Aegin — Reveila Sovereign AI",
            icon = windowIcon
        ) {
            LaunchedEffect(window, multiResWindowIcons) {
                window.minimumSize = java.awt.Dimension(440, 620)
                if (multiResWindowIcons.isNotEmpty()) {
                    window.iconImages = multiResWindowIcons
                }
            }
            AeginApp(mascotController = mascotController, windowController = windowController)
        }

        WindowsFloatingMascot(
            controller = mascotController,
            visible = showFloatingCompanion,
            onMascotClicked = { windowState.isMinimized = false },
            onCloseRequest = { showFloatingCompanion = false }
        )
    }
}

/**
 * Generates native OS icon sizes (title bar, taskbar, Alt+Tab across 100%–250% DPI) using
 * progressive multi-step bicubic downscaling so Windows/macOS/Linux do not apply crude
 * single-pass resampling to a single icon bitmap.
 */
private fun buildMultiResolutionWindowIcons(pngBytes: ByteArray): List<AwtImage> {
    val source = try {
        ImageIO.read(ByteArrayInputStream(pngBytes))
    } catch (_: Exception) {
        null
    } ?: return emptyList()

    val targetSizes = listOf(16, 20, 24, 32, 40, 48, 64, 128, 256)
    return targetSizes.map { target -> downscaleSmooth(source, target) }
}

private fun downscaleSmooth(source: BufferedImage, targetSize: Int): BufferedImage {
    if (source.width == targetSize && source.height == targetSize) {
        return source
    }
    var current = source
    // Multi-step halving avoids aliasing when shrinking by more than 2x
    while (current.width / 2 >= targetSize && current.height / 2 >= targetSize) {
        val nextW = (current.width / 2).coerceAtLeast(targetSize)
        val nextH = (current.height / 2).coerceAtLeast(targetSize)
        current = resizeBicubic(current, nextW, nextH)
    }
    return if (current.width == targetSize && current.height == targetSize) {
        current
    } else {
        resizeBicubic(current, targetSize, targetSize)
    }
}

private fun resizeBicubic(src: BufferedImage, width: Int, height: Int): BufferedImage {
    val dst = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val g2d = dst.createGraphics()
    try {
        g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g2d.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2d.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY)
        g2d.drawImage(src, 0, 0, width, height, null)
    } finally {
        g2d.dispose()
    }
    return dst
}
