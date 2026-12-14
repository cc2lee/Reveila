package com.reveila.aegin.ui.mascot

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
actual fun PlatformMascotVideoLoop(
    clipKey: String,
    modifier: Modifier,
    fallback: @Composable () -> Unit
) {
    Box(modifier = modifier) { fallback() }
}
