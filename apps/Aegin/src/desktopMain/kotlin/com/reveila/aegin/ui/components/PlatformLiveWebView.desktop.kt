package com.reveila.aegin.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.bridge.BrowserLiveState
import com.reveila.aegin.ui.theme.AeginIconLabel
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.LocalAeginColors
import com.reveila.tools.browser.HeadlessChromiumDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import java.io.File

private fun decodePngBitmap(bytes: ByteArray?): androidx.compose.ui.graphics.ImageBitmap? {
    if (bytes == null || bytes.isEmpty()) return null
    return runCatching {
        SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
    }.getOrNull()
}

private fun resolveDefaultCdpProfilePath(): String {
    val explicitProp = System.getProperty("system.home")
    val baseHome = if (!explicitProp.isNullOrBlank()) {
        File(explicitProp)
    } else {
        File(System.getProperty("user.home"), ".reveila/aegin-home")
    }
    return File(baseHome, "browser-runtime/cdp-profile").absolutePath
}

/**
 * Interactive In-App CDP Browser Viewport for Desktop (Windows / macOS / Linux).
 *
 * Uses the OS-installed, OS-auto-updated Chrome/Edge/Chromium via CDP (`HeadlessChromiumDriver`)
 * with zero bundled Chromium binaries and zero external browser popups:
 * - Mouse clicks, scroll wheel, and keyboard typing are forwarded directly over CDP into the
 *   exact same live Chromium tab Aegin's agent uses.
 * - Cookies, localStorage, sign-ins, and solved verifications stay 100% intact in the same
 *   session when clicking "Return Control to AI".
 * - Gracefully degrades to structured form/link controls if no Chromium browser is installed.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
actual fun PlatformLiveWebView(
    state: BrowserLiveState,
    isInteractive: Boolean,
    isMiniPreview: Boolean,
    captureTrigger: Int,
    onCapturedForReturn: (url: String, cookieHeader: String, rawHtml: String) -> Unit,
    onNavigateUrl: (String) -> Unit,
    onClickElement: (String) -> Unit,
    onTypeElement: (String, String) -> Unit,
    onSubmitForm: (String?) -> Unit,
    modifier: Modifier
) {
    val theme = LocalAeginColors.current
    val scope = rememberCoroutineScope()
    val inputDrafts = remember(state.url) { mutableStateMapOf<String, String>() }
    val viewportFocusRequester = remember { FocusRequester() }
    var viewportBoxSize by remember { mutableStateOf(IntSize.Zero) }

    val driver = remember {
        HeadlessChromiumDriver.getOrCreateIfAvailable(resolveDefaultCdpProfilePath())
    }
    val browserName = remember(driver) { driver?.browserDisplayName() ?: "Browser" }

    var screenshotBitmap by remember {
        mutableStateOf(decodePngBitmap(driver?.lastScreenshotPng))
    }

    // Refresh live CDP screenshot whenever the driver renders a new page/action
    DisposableEffect(driver) {
        val listener: (ByteArray) -> Unit = { png ->
            val bmp = decodePngBitmap(png)
            if (bmp != null) {
                scope.launch(Dispatchers.Main) {
                    screenshotBitmap = bmp
                }
            }
        }
        if (driver != null) {
            driver.onScreenshotUpdated = listener
            driver.lastScreenshotPng?.let { bmpBytes ->
                decodePngBitmap(bmpBytes)?.let { screenshotBitmap = it }
            }
        }
        onDispose {
            if (driver?.onScreenshotUpdated === listener) {
                driver.onScreenshotUpdated = null
            }
        }
    }

    // In-app live interactive loop: streams fresh frames (~4 fps) directly inside the Aegin dialog
    // while the user is in control — never pops open an external OS browser window.
    LaunchedEffect(driver, isInteractive, isMiniPreview, state.url) {
        if (driver == null || isMiniPreview) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            driver.ensureInteractiveSessionReady(state.url)
        }
        if (isInteractive) {
            runCatching { viewportFocusRequester.requestFocus() }
            while (isActive) {
                delay(260L)
                withContext(Dispatchers.IO) {
                    driver.captureScreenshotPng()
                }
            }
        }
    }

    // When the user clicks "Return Control to AI", capture the live URL, cookies, and DOM HTML
    // directly from the same running CDP tab without killing or restarting the browser.
    LaunchedEffect(captureTrigger) {
        if (captureTrigger > 0) {
            if (driver != null) {
                val (liveUrl, liveCookies, liveHtml) = withContext(Dispatchers.IO) {
                    driver.captureLiveStateForReturn(timeoutMs = 5_000L)
                }
                onCapturedForReturn(
                    liveUrl.ifBlank { state.url },
                    liveCookies,
                    liveHtml.ifBlank { state.rawHtml }
                )
            } else {
                onCapturedForReturn(state.url, "", state.rawHtml)
            }
        }
    }

    if (state.url.isBlank() && state.contentPreview.isBlank() && screenshotBitmap == null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(theme.cardAlt),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "No page loaded yet. Enter a URL above or ask Aegin to browse.",
                color = theme.subText,
                fontSize = 12.sp,
                modifier = Modifier.padding(16.dp)
            )
        }
        return
    }

    // Mini preview card: show the live Chromium screenshot when available
    if (isMiniPreview && screenshotBitmap != null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(theme.cardAlt)
        ) {
            Image(
                bitmap = screenshotBitmap!!,
                contentDescription = state.title.ifBlank { "Live Browser Preview" },
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize()
            )
        }
        return
    }

    val scroll = rememberScrollState()
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(theme.cardAlt)
            .verticalScroll(scroll)
            .padding(if (isMiniPreview) 10.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(if (isMiniPreview) 6.dp else 10.dp)
    ) {
        // Rendered page title + HTTP status header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = state.title.ifBlank { state.url.ifBlank { "Web Viewport" } },
                color = theme.text,
                fontSize = if (isMiniPreview) 12.sp else 16.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (state.statusCode > 0) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (state.statusCode < 400) theme.success.copy(alpha = 0.16f) else theme.danger.copy(alpha = 0.16f))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "HTTP ${state.statusCode}",
                        color = if (state.statusCode < 400) theme.success else theme.danger,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // In-app interactive guidance banner when the user has taken over control
        if (!isMiniPreview && isInteractive && driver != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(theme.cyan.copy(alpha = 0.14f))
                    .border(1.dp, theme.cyan.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AeginIconLabel(
                    icon = AeginIconType.GLOBE,
                    text = "In-App Live $browserName • Click, scroll, or type directly below — session & cookies stay synced",
                    tint = theme.cyan,
                    iconSize = 13.dp,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2
                )
            }
        }

        // Security challenge / verification banner when waiting for user takeover
        val isBlockedChallenge = state.waitingForUser || (state.statusCode == 403 && state.elements.isEmpty())
        if (isBlockedChallenge && !isInteractive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(theme.warning.copy(alpha = 0.14f))
                    .border(1.dp, theme.warning.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(theme.warning))
                Text(
                    text = state.takeoverMessage.ifBlank {
                        if (state.statusCode == 403) {
                            "Verification required — tap 'Take Over Control' above to interact directly inside Aegin."
                        } else {
                            "Verification required (${state.takeoverReason}) — tap 'Take Over Control' above."
                        }
                    },
                    color = theme.warning,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Live Interactive In-App Chromium Viewport (receives direct clicks, scroll wheel, and keyboard typing)
        if (screenshotBitmap != null) {
            val aspect = if (driver != null && driver.viewportHeight > 0) {
                driver.viewportWidth.toFloat() / driver.viewportHeight.toFloat()
            } else {
                1280f / 900f
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect)
                    .clip(RoundedCornerShape(10.dp))
                    .background(theme.bg)
                    .border(
                        width = if (isInteractive) 1.5.dp else 1.dp,
                        color = if (isInteractive) theme.cyan else theme.glassBorder,
                        shape = RoundedCornerShape(10.dp)
                    )
                    .onSizeChanged { viewportBoxSize = it }
                    .focusRequester(viewportFocusRequester)
                    .focusable(enabled = isInteractive && driver != null)
                    .onPreviewKeyEvent { keyEvent ->
                        if (!isInteractive || driver == null || keyEvent.type != KeyEventType.KeyDown) {
                            return@onPreviewKeyEvent false
                        }
                        val handled = when (keyEvent.key) {
                            Key.Enter, Key.NumPadEnter -> {
                                scope.launch(Dispatchers.IO) { driver.dispatchKeyPress("Enter", "Enter", 13) }
                                true
                            }
                            Key.Backspace -> {
                                scope.launch(Dispatchers.IO) { driver.dispatchKeyPress("Backspace", "Backspace", 8) }
                                true
                            }
                            Key.Tab -> {
                                scope.launch(Dispatchers.IO) { driver.dispatchKeyPress("Tab", "Tab", 9) }
                                true
                            }
                            Key.Escape -> {
                                scope.launch(Dispatchers.IO) { driver.dispatchKeyPress("Escape", "Escape", 27) }
                                true
                            }
                            Key.DirectionUp -> {
                                scope.launch(Dispatchers.IO) { driver.dispatchKeyPress("ArrowUp", "ArrowUp", 38) }
                                true
                            }
                            Key.DirectionDown -> {
                                scope.launch(Dispatchers.IO) { driver.dispatchKeyPress("ArrowDown", "ArrowDown", 40) }
                                true
                            }
                            Key.DirectionLeft -> {
                                scope.launch(Dispatchers.IO) { driver.dispatchKeyPress("ArrowLeft", "ArrowLeft", 37) }
                                true
                            }
                            Key.DirectionRight -> {
                                scope.launch(Dispatchers.IO) { driver.dispatchKeyPress("ArrowRight", "ArrowRight", 39) }
                                true
                            }
                            else -> {
                                val cp = keyEvent.utf16CodePoint
                                if (cp >= 32 && cp != 127) {
                                    val ch = cp.toChar().toString()
                                    scope.launch(Dispatchers.IO) { driver.dispatchInsertText(ch) }
                                    true
                                } else {
                                    false
                                }
                            }
                        }
                        handled
                    }
                    .onPointerEvent(PointerEventType.Scroll) { event ->
                        if (!isInteractive || driver == null || viewportBoxSize.width <= 0 || viewportBoxSize.height <= 0) return@onPointerEvent
                        val change = event.changes.firstOrNull() ?: return@onPointerEvent
                        val pos = change.position
                        val vx = (pos.x / viewportBoxSize.width.toDouble()) * driver.viewportWidth
                        val vy = (pos.y / viewportBoxSize.height.toDouble()) * driver.viewportHeight
                        val dx = change.scrollDelta.x * 80.0
                        val dy = change.scrollDelta.y * 80.0
                        scope.launch(Dispatchers.IO) {
                            driver.dispatchMouseWheel(vx, vy, dx, dy)
                        }
                    }
                    .pointerInput(driver, isInteractive, viewportBoxSize) {
                        if (!isInteractive || driver == null) return@pointerInput
                        detectTapGestures { offset ->
                            runCatching { viewportFocusRequester.requestFocus() }
                            if (viewportBoxSize.width > 0 && viewportBoxSize.height > 0) {
                                val vx = (offset.x / viewportBoxSize.width.toDouble()) * driver.viewportWidth
                                val vy = (offset.y / viewportBoxSize.height.toDouble()) * driver.viewportHeight
                                scope.launch(Dispatchers.IO) {
                                    driver.dispatchMouseClick(vx, vy)
                                }
                            }
                        }
                    }
            ) {
                Image(
                    bitmap = screenshotBitmap!!,
                    contentDescription = state.title.ifBlank { "Live Browser Page" },
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Readable page body preview (shown when no live screenshot is available)
        val trimmedPreview = state.contentPreview.trim()
        val trimmedTitle = state.title.trim()
        val isDuplicateOfTitle = trimmedPreview.equals(trimmedTitle, ignoreCase = true)
        if (screenshotBitmap == null && trimmedPreview.isNotBlank() && !isDuplicateOfTitle) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(theme.bg)
                    .border(1.dp, theme.glassBorder, RoundedCornerShape(10.dp))
                    .padding(if (isMiniPreview) 8.dp else 12.dp)
            ) {
                Text(
                    text = if (isMiniPreview) trimmedPreview.take(360) else trimmedPreview,
                    color = theme.text,
                    fontSize = if (isMiniPreview) 11.sp else 13.sp,
                    lineHeight = if (isMiniPreview) 15.sp else 19.sp,
                    maxLines = if (isMiniPreview) 6 else 40,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Structured Form Inputs & Clickable Elements (fallback when no Chromium browser is installed)
        val inputElements = state.elements.filter { it.isInputField }
        val clickElements = state.elements.filter { it.isClickable && !it.isInputField }

        if (!isMiniPreview && inputElements.isNotEmpty() && screenshotBitmap == null) {
            Text(
                text = "FORM FIELDS",
                color = theme.subText,
                fontSize = 10.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.8.sp
            )
            inputElements.forEach { field ->
                val targetKey = field.index.toString()
                val currentVal = inputDrafts[targetKey] ?: field.value
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = currentVal,
                        onValueChange = { inputDrafts[targetKey] = it },
                        enabled = isInteractive,
                        label = {
                            Text(
                                text = field.placeholder.ifBlank { field.name.ifBlank { "Field #${field.index}" } },
                                fontSize = 11.sp
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (field.isSecret) PasswordVisualTransformation() else VisualTransformation.None,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedBorderColor = theme.cyan,
                            unfocusedBorderColor = theme.glassBorder
                        )
                    )
                    if (isInteractive) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.cyan.copy(alpha = 0.16f))
                                .border(1.dp, theme.cyan.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                .clickable { onTypeElement(targetKey, currentVal) }
                                .padding(horizontal = 10.dp, vertical = 10.dp)
                        ) {
                            Text("Fill", color = theme.cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            if (isInteractive) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(theme.primaryGradient)
                        .clickable { onSubmitForm(inputElements.firstOrNull()?.formId?.takeIf { it.isNotBlank() }) }
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    Text("Submit Form", color = androidx.compose.ui.graphics.Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (clickElements.isNotEmpty() && screenshotBitmap == null) {
            if (!isMiniPreview) {
                Text(
                    text = "LINKS & ACTIONS (${clickElements.size})",
                    color = theme.subText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 0.8.sp
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val maxShow = if (isMiniPreview) 5 else 24
                clickElements.take(maxShow).forEach { el ->
                    val label = el.text.ifBlank { el.href.ifBlank { "#${el.index}" } }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.card)
                            .border(
                                width = 1.dp,
                                color = if (isInteractive) theme.cyan.copy(alpha = 0.55f) else theme.glassBorder,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .then(
                                if (isInteractive && !isMiniPreview) {
                                    Modifier.clickable { onClickElement(el.index.toString()) }
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "[${el.index}] $label",
                            color = if (isInteractive) theme.cyan else theme.subText,
                            fontSize = if (isMiniPreview) 9.sp else 11.sp,
                            fontFamily = FontFamily.SansSerif,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
