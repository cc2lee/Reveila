package com.reveila.aegin.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.reveila.aegin.ui.screens.HomeScreen
import com.reveila.aegin.ui.screens.SecurityPortalModal
import com.reveila.aegin.ui.screens.SettingsScreen
import com.reveila.aegin.ui.theme.AeginThemeConfigLoader
import com.reveila.aegin.ui.theme.LocalAeginColors
import com.reveila.aegin.ui.theme.LocalAeginTheme
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class AeginUiRegressionTest {

    @Composable
    private fun WithTestTheme(content: @Composable () -> Unit) {
        val resolved = AeginThemeConfigLoader.defaultCatalog().resolve(isDark = true)
        CompositionLocalProvider(
            LocalAeginTheme provides resolved,
            LocalAeginColors provides resolved.colors
        ) {
            content()
        }
    }

    @Test
    fun settingsScreenShowsAllFourTabsAndHelpSupportEmail() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            WithTestTheme {
                SettingsScreen(
                    onClose = {},
                    onOpenSecurityPortal = {}
                )
            }
        }
        mainClock.advanceTimeBy(200L)

        onNodeWithText("Settings").assertIsDisplayed()
        onNodeWithText("Privacy").assertIsDisplayed()
        onNodeWithText("Diagnostics").assertIsDisplayed()
        onNodeWithText("Help").assertIsDisplayed()

        onNodeWithText("Help").performClick()
        mainClock.advanceTimeBy(200L)

        onNodeWithText("Help & Support").assertIsDisplayed()
        onNodeWithText("support@reveila.com").assertIsDisplayed()
        onNodeWithText("Copy").assertIsDisplayed()
    }

    @Test
    fun auditLogsScreenUsesBackArrowHeaderNotCloseButton() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            WithTestTheme {
                SecurityPortalModal(onDismiss = {})
            }
        }
        mainClock.advanceTimeBy(200L)

        onNodeWithText("Privacy & Safety Audit Logs").assertIsDisplayed()
        onNodeWithText("Recent Safety Activity").assertIsDisplayed()
        // Unified navigation: "Close" pill was replaced by the circular Back Arrow
        onNodeWithText("Close").assertDoesNotExist()
    }

    @Test
    fun homeScreenShowsComposerHintLine() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            WithTestTheme {
                HomeScreen(
                    onNavigateToSettings = {},
                    onNavigateToSpaces = {},
                    onNavigateToTasks = {},
                    onOpenSecurityPortal = {},
                    onToggleTheme = {}
                )
            }
        }
        mainClock.advanceTimeBy(200L)

        onNodeWithText(
            "Tip: Tap + or type @file to reference Vault docs • Type /help for commands"
        ).assertIsDisplayed()
    }
}
