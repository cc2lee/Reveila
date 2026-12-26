package com.reveila.aegin.ui.mascot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.reveila.aegin.ui.i18n.AppLanguage

class AeginCompanionPersonalityTest {

    @Test
    fun speciesLookupFallsBackToClassicDog() {
        assertEquals(AeginCompanionSpecies.CLASSIC_DOG, AeginCompanionSpecies.entries.first())
        assertEquals(AeginCompanionSpecies.CLASSIC_DOG, AeginCompanionSpecies.fromId(null))
        assertEquals(AeginCompanionSpecies.CLASSIC_DOG, AeginCompanionSpecies.fromId("unknown"))
        assertEquals(AeginCompanionSpecies.CLASSIC_DOG, AeginCompanionSpecies.fromId("cyber_pup"))
        assertEquals(AeginCompanionSpecies.CYBER_FOX, AeginCompanionSpecies.fromId("cyber_fox"))
        assertEquals(AeginCompanionSpecies.NIGHT_OWL, AeginCompanionSpecies.fromId("NIGHT_OWL"))
        assertEquals(AeginCompanionSpecies.SOVEREIGN_KEY, AeginCompanionSpecies.fromId("sovereign_key"))
        assertEquals(AeginCompanionSpecies.CLASSIC_DOG, AeginCompanionSpecies.fromId("classic_dog"))
    }

    @Test
    fun controllerPreservesSpeciesAcrossExpressivePhases() {
        val controller = AeginMascotController()
        assertEquals(AeginCompanionSpecies.CLASSIC_DOG, controller.state.value.species)
        controller.setSpecies(AeginCompanionSpecies.CYBER_FOX)

        controller.onForgingPlugin("Compiling plugin...")
        assertEquals(AeginCompanionSpecies.CYBER_FOX, controller.state.value.species)
        assertEquals(AeginMascotPhase.FORGING_PLUGIN, controller.state.value.phase)
        assertTrue(controller.state.value.isBusy)

        controller.onSelfHealing("Applying patch...")
        assertEquals(AeginCompanionSpecies.CYBER_FOX, controller.state.value.species)
        assertEquals(AeginMascotPhase.SELF_HEALING, controller.state.value.phase)
        assertTrue(controller.state.value.isBusy)

        controller.onHappySuccess()
        assertEquals(AeginCompanionSpecies.CYBER_FOX, controller.state.value.species)
        assertEquals(AeginMascotPhase.HAPPY_SUCCESS, controller.state.value.phase)
        assertFalse(controller.state.value.isBusy)

        controller.onOfflineLocal()
        assertEquals(AeginMascotPhase.OFFLINE_LOCAL, controller.state.value.phase)
        assertFalse(controller.state.value.isBusy)
    }

    @Test
    fun warmGreetingReflectsSpeciesAndLocalPrivacyMode() {
        val dogLocal = AeginMascotController.buildWarmGreeting(
            species = AeginCompanionSpecies.CLASSIC_DOG,
            isLocalMode = true,
            spaceLabel = "Assistant",
            isMainSpace = true
        )
        assertTrue(dogLocal.contains("I'm Aegis, your assistant in the Aegin app"))
        assertTrue(dogLocal.contains("locally and privately"))

        val foxSpace = AeginMascotController.buildWarmGreeting(
            species = AeginCompanionSpecies.CYBER_FOX,
            isLocalMode = false,
            spaceLabel = "Tax Prep",
            isMainSpace = false
        )
        assertTrue(foxSpace.contains("Space: Tax Prep"))
        assertTrue(foxSpace.contains("I'm Aegis, your assistant in the Aegin app"))
    }

    @Test
    fun warmGreetingLocalizesWithAppLanguage() {
        val dogZh = AeginMascotController.buildWarmGreeting(
            species = AeginCompanionSpecies.CLASSIC_DOG,
            isLocalMode = true,
            spaceLabel = "助手",
            isMainSpace = true,
            language = AppLanguage.CHINESE_SIMPLIFIED
        )
        assertTrue(dogZh.contains("我是 Aegis，您在 Aegin 中的助手"))
        assertTrue(dogZh.contains("本地且私密地运行"))
        assertFalse(dogZh.contains("How can I help you today?"))

        val spaceZh = AeginMascotController.buildWarmGreeting(
            species = AeginCompanionSpecies.CYBER_FOX,
            isLocalMode = false,
            spaceLabel = "报税准备",
            isMainSpace = false,
            language = AppLanguage.CHINESE_SIMPLIFIED
        )
        assertTrue(spaceZh.contains("空间：报税准备"))
        assertTrue(spaceZh.contains("您的主权工作区已就绪"))

        val dogEn = AeginMascotController.buildWarmGreeting(
            species = AeginCompanionSpecies.CLASSIC_DOG,
            isLocalMode = true,
            spaceLabel = "Assistant",
            isMainSpace = true,
            language = AppLanguage.ENGLISH
        )
        assertTrue(dogEn.contains("Hi! I'm Aegis, your assistant in the Aegin app."))
        assertTrue(dogEn.contains("locally and privately"))
    }
}
