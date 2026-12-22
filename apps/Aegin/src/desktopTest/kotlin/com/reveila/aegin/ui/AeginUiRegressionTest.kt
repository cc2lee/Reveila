package com.reveila.aegin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.reveila.aegin.ui.i18n.AppLanguage
import com.reveila.aegin.ui.i18n.EnglishStrings
import com.reveila.aegin.ui.i18n.LocalAeginStrings
import com.reveila.aegin.ui.i18n.LocalAppLanguage
import com.reveila.aegin.ui.i18n.SimplifiedChineseStrings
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

        onNodeWithText("Help & Support").assertExists()
        onNodeWithText("support@reveila.com").assertExists()
        onNodeWithText("Copy").assertExists()
        onNodeWithText("Email Support").assertExists()
        onNodeWithText("Preview Logs").assertExists()
    }

    @Test
    fun settingsScreenRendersSimplifiedChineseWhenLocaleSwitched() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            WithTestTheme {
                CompositionLocalProvider(
                    LocalAppLanguage provides AppLanguage.CHINESE_SIMPLIFIED,
                    LocalAeginStrings provides SimplifiedChineseStrings
                ) {
                    SettingsScreen(
                        onClose = {},
                        onOpenSecurityPortal = {},
                        appLanguage = AppLanguage.CHINESE_SIMPLIFIED
                    )
                }
            }
        }
        mainClock.advanceTimeBy(200L)

        onNodeWithText(SimplifiedChineseStrings.settingsTabGeneral).assertIsDisplayed()
        onNodeWithText(SimplifiedChineseStrings.settingsTabPrivacy).assertIsDisplayed()
        onNodeWithText(SimplifiedChineseStrings.settingsTabDiagnostics).assertIsDisplayed()
        onNodeWithText(SimplifiedChineseStrings.settingsTabHelp).assertIsDisplayed()
        onNodeWithText(SimplifiedChineseStrings.languageCardTitle).assertIsDisplayed()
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

        onNodeWithText(EnglishStrings.composerTip).assertIsDisplayed()
    }

    @Test
    fun homeScreenRendersMascotInLightTheme() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            val resolved = AeginThemeConfigLoader.defaultCatalog().resolve(isDark = false)
            CompositionLocalProvider(
                LocalAeginTheme provides resolved,
                LocalAeginColors provides resolved.colors
            ) {
                HomeScreen(
                    onNavigateToSettings = {},
                    onNavigateToSpaces = {},
                    onNavigateToTasks = {},
                    onOpenSecurityPortal = {},
                    onToggleTheme = {}
                )
            }
        }
        mainClock.advanceTimeBy(250L)

        onNodeWithText("Powered by Reveila").assertIsDisplayed()
    }

    @Test
    fun enterpriseAndMobileMascotsRenderCleanlyInBothThemes() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            val light = AeginThemeConfigLoader.defaultCatalog().resolve(isDark = false)
            val dark = AeginThemeConfigLoader.defaultCatalog().resolve(isDark = true)
            Column(modifier = Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalAeginTheme provides light, LocalAeginColors provides light.colors) {
                    Row(
                        modifier = Modifier.weight(1f).fillMaxSize().background(light.colors.headerBg).padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        com.reveila.aegin.ui.mascot.AeginRobotDogMascot(
                            state = com.reveila.aegin.ui.mascot.AeginMascotState(),
                            size = 88.dp,
                            floatingPopOut = true,
                            isEnterpriseEdition = false
                        )
                        com.reveila.aegin.ui.mascot.AeginRobotDogMascot(
                            state = com.reveila.aegin.ui.mascot.AeginMascotState(),
                            size = 88.dp,
                            floatingPopOut = true,
                            isEnterpriseEdition = true
                        )
                    }
                }
                CompositionLocalProvider(LocalAeginTheme provides dark, LocalAeginColors provides dark.colors) {
                    Row(
                        modifier = Modifier.weight(1f).fillMaxSize().background(dark.colors.headerBg).padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        com.reveila.aegin.ui.mascot.AeginRobotDogMascot(
                            state = com.reveila.aegin.ui.mascot.AeginMascotState(),
                            size = 88.dp,
                            floatingPopOut = true,
                            isEnterpriseEdition = false
                        )
                        com.reveila.aegin.ui.mascot.AeginRobotDogMascot(
                            state = com.reveila.aegin.ui.mascot.AeginMascotState(),
                            size = 88.dp,
                            floatingPopOut = true,
                            isEnterpriseEdition = true
                        )
                    }
                }
            }
        }
        mainClock.advanceTimeBy(200L)
    }

    @Test
    fun firstRunSetupWizardShowsVaultAndModelChecks() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            WithTestTheme {
                com.reveila.aegin.ui.screens.FirstRunSetupWizardScreen(
                    onComplete = {},
                    onOpenFullSettings = {},
                    onSkipForNow = {}
                )
            }
        }
        mainClock.advanceTimeBy(250L)

        onNodeWithText("Welcome to Aegin").assertIsDisplayed()
        onNodeWithText("1. Private Knowledge Vault").assertIsDisplayed()
        onNodeWithText("2. AI Model Connection").assertIsDisplayed()
    }
}
