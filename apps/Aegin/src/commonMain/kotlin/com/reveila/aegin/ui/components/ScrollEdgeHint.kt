package com.reveila.aegin.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Horizontally scrollable [Row] that shows a fading edge plus a chevron on whichever side still has
 * off-screen content. On narrow phone screens this makes it obvious that a row continues and can be
 * swiped (e.g. the App Themes presets, quick-action chips, language pills).
 *
 * [edgeBackground] should be the surface colour the row sits on so the fade blends into the card.
 */
@Composable
fun ScrollableRowWithEdgeHint(
    modifier: Modifier = Modifier,
    edgeBackground: Color,
    chevronColor: Color,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit
) {
    val state = rememberScrollState()
    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(state),
            horizontalArrangement = horizontalArrangement,
            verticalAlignment = verticalAlignment,
            content = content
        )
        val canScrollBackward = state.canScrollBackward
        val canScrollForward = state.canScrollForward
        if (canScrollBackward || canScrollForward) {
            Row(
                modifier = Modifier.matchParentSize(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (canScrollBackward) {
                    ScrollEdgeHint(showAtStart = true, edgeBackground = edgeBackground, chevronColor = chevronColor)
                } else {
                    Box(modifier = Modifier.width(0.dp))
                }
                if (canScrollForward) {
                    ScrollEdgeHint(showAtStart = false, edgeBackground = edgeBackground, chevronColor = chevronColor)
                }
            }
        }
    }
}

/** One edge of [ScrollableRowWithEdgeHint]: a gradient into [edgeBackground] plus a chevron glyph. */
@Composable
private fun ScrollEdgeHint(
    showAtStart: Boolean,
    edgeBackground: Color,
    chevronColor: Color,
    hintWidth: Dp = 32.dp
) {
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .width(hintWidth)
            .background(
                Brush.horizontalGradient(
                    if (showAtStart) {
                        listOf(edgeBackground, edgeBackground.copy(alpha = 0f))
                    } else {
                        listOf(edgeBackground.copy(alpha = 0f), edgeBackground)
                    }
                )
            ),
        contentAlignment = if (showAtStart) Alignment.CenterStart else Alignment.CenterEnd
    ) {
        Canvas(modifier = Modifier.padding(horizontal = 7.dp).size(10.dp)) {
            val w = size.width
            val h = size.height
            val stroke = 1.8.dp.toPx()
            val tipX = if (showAtStart) w * 0.34f else w * 0.66f
            val tailX = if (showAtStart) w * 0.78f else w * 0.22f
            drawLine(chevronColor, Offset(tailX, h * 0.14f), Offset(tipX, h * 0.5f), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(chevronColor, Offset(tipX, h * 0.5f), Offset(tailX, h * 0.86f), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}
