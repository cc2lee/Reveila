package com.reveila.aegin.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.bridge.BrowserLiveState
import com.reveila.aegin.ui.theme.LocalAeginColors
import com.reveila.tools.browser.HeadlessChromiumDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import java.awt.Desktop
import java.io.File
import java.net.URI

private fun openInSystemBrowserFallback(url: String) {
    val clean = url.trim()
    if (!clean.startsWith("http://", ignoreCase = true) && !clean.startsWith("https://", ignoreCase = true)) return
    runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI(clean))
        }
    }
}

private fun decodePngBitmap(bytes: ByteArray?): ImageBitmap? {
    if (bytes == null || bytes.isEmpty()) return null
    return runCatching {
        SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
    }.getOrNull()
}

private fun resolveDefaultCdpProfilePath(): String {
    val explicitProp = System.getProperty("system.home") ?: System.getProperty("reveila.system.home")
    val baseHome = if (!explicitProp.isNullOrBlank()) {
        File(explicitProp)
    } else {
        File(System.getProperty("user.home"), ".reveila/aegin-home")
    }
    return File(baseHome, "browser-runtime/cdp-profile").absolutePath
}

@OptIn(ExperimentalLayoutApi::class)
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

    val driver = remember {
        HeadlessChromiumDriver.getOrCreateIfAvailable(resolveDefaultCdpProfilePath())
    }
    val browserName = remember(driver) { driver?.browserDisplayName() ?: "System Browser" }

    var screenshotBitmap by remember {
        mutableStateOf(decodePngBitmap(driver?.lastScreenshotPng))
    }
    var visibleWindowOpen by remember {
        mutableStateOf(driver?.isVisibleTakeoverActive() == true)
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

    // Helper to launch the real visible Chrome/Edge window sharing Aegin's CDP profile;
    // closing the window automatically returns control back to AI!
    val launchVisibleTakeover: () -> Unit = {
        if (driver != null) {
            scope.launch(Dispatchers.IO) {
                val opened = driver.openVisibleForUserTakeover(state.url) { closedUrl, closedCookies, closedHtml ->
                    scope.launch(Dispatchers.Main) {
                        visibleWindowOpen = false
                        onCapturedForReturn(
                            closedUrl.ifBlank { state.url },
                            closedCookies,
                            closedHtml.ifBlank { state.rawHtml }
                        )
                    }
                }
                withContext(Dispatchers.Main) {
                    visibleWindowOpen = opened
                }
            }
        } else if (state.url.startsWith("http", ignoreCase = true)) {
            openInSystemBrowserFallback(state.url)
        }
    }

    // Automatically open the real Chrome/Edge window when the user takes over control in the large dialog
    LaunchedEffect(isInteractive, isMiniPreview) {
        if (!isMiniPreview && isInteractive && driver != null && !driver.isVisibleTakeoverActive()) {
            launchVisibleTakeover()
        }
    }

    // When the user clicks "Return Control to AI" inside Aegin, capture live state over CDP and close the visible window
    LaunchedEffect(captureTrigger) {
        if (captureTrigger > 0) {
            if (driver != null) {
                val (liveUrl, liveCookies, liveHtml) = withContext(Dispatchers.IO) {
                    driver.returnFromVisibleTakeover()
                }
                visibleWindowOpen = false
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
        // Rendered page title + Browser launch action + HTTP status header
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!isMiniPreview && (driver != null || state.url.startsWith("http", ignoreCase = true))) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(theme.cyan.copy(alpha = 0.14f))
                            .border(1.dp, theme.cyan.copy(alpha = 0.45f), CircleShape)
                            .clickable { launchVisibleTakeover() }
                            .padding(horizontal = 9.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = if (visibleWindowOpen) "↗ Focus $browserName" else "↗ Open in $browserName",
                            color = theme.cyan,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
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
        }

        // Active visible browser takeover banner
        if (!isMiniPreview && visibleWindowOpen) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(theme.cyan.copy(alpha = 0.14f))
                    .border(1.dp, theme.cyan.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "🌐 Live $browserName window is open in your control",
                    color = theme.cyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = "Complete sign-in, CAPTCHA, or browsing in $browserName. Close the browser window — or click 'Return Control to AI' above — to hand control back automatically with your session preserved.",
                    color = theme.subText,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }

        // Security challenge / verification banner
        val isBlockedChallenge = state.waitingForUser || (state.statusCode == 403 && state.elements.isEmpty())
        if (isBlockedChallenge && !visibleWindowOpen) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(theme.warning.copy(alpha = 0.14f))
                    .border(1.dp, theme.warning.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(theme.warning))
                    Text(
                        text = state.takeoverMessage.ifBlank {
                            if (state.statusCode == 403) {
                                "This site returned HTTP 403 (bot protection / verification challenge)."
                            } else {
                                "Verification required (${state.takeoverReason})"
                            }
                        },
                        color = theme.warning,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (!isMiniPreview) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.cyan.copy(alpha = 0.18f))
                            .border(1.dp, theme.cyan.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                            .clickable { launchVisibleTakeover() }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "↗ Open $browserName to Verify",
                            color = theme.cyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Live rendered Chromium screenshot (from CDP Page.captureScreenshot)
        if (screenshotBitmap != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 560.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(theme.bg)
                    .border(1.dp, theme.glassBorder, RoundedCornerShape(10.dp))
            ) {
                Image(
                    bitmap = screenshotBitmap!!,
                    contentDescription = state.title.ifBlank { "Live Browser Page" },
                    contentScale = ContentScale.FillWidth,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Readable page body preview (shown when no live screenshot is available; skip if duplicate of title)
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

        // Interactive Form Inputs & Clickable Elements (fallback controls when browsing in-pane)
        val inputElements = state.elements.filter { it.isInputField }
        val clickElements = state.elements.filter { it.isClickable && !it.isInputField }

        if (!isMiniPreview && inputElements.isNotEmpty() && !visibleWindowOpen) {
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
                    Text("Submit Form", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (clickElements.isNotEmpty() && !visibleWindowOpen) {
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
