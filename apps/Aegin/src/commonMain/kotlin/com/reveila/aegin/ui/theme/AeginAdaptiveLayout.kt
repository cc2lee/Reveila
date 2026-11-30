package com.reveila.aegin.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Width-driven Material 3 adaptive window size classes for Compose Multiplatform.
 * Layout adapts smoothly as windows are resized without hardcoding platform checks.
 *
 * - [COMPACT]: `< 600.dp` (phones, narrow desktop windows)
 * - [MEDIUM]: `600.dp .. 839.dp` (tablets, medium desktop windows — navigation rail + bounded content)
 * - [EXPANDED]: `>= 840.dp` (wide desktop / landscape tablets — permanent side drawer + multi-pane)
 */
enum class AeginWindowSizeClass {
    COMPACT,
    MEDIUM,
    EXPANDED;

    val isCompact: Boolean get() = this == COMPACT
    val isMedium: Boolean get() = this == MEDIUM
    val isExpanded: Boolean get() = this == EXPANDED
    val hasPersistentNavChrome: Boolean get() = this != COMPACT

    companion object {
        val MediumBreakpoint: Dp = 600.dp
        val ExpandedBreakpoint: Dp = 840.dp

        fun fromWidth(width: Dp): AeginWindowSizeClass = when {
            width >= ExpandedBreakpoint -> EXPANDED
            width >= MediumBreakpoint -> MEDIUM
            else -> COMPACT
        }
    }
}

val LocalAeginWindowSizeClass = compositionLocalOf { AeginWindowSizeClass.COMPACT }

/**
 * Centers content inside a full-width parent while capping maximum line/form width
 * so background colors fill wide windows without stretching text or cards edge-to-edge.
 */
@Composable
fun AdaptiveContentContainer(
    maxWidth: Dp = 820.dp,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = maxWidth)
                .fillMaxWidth(),
            content = content
        )
    }
}
