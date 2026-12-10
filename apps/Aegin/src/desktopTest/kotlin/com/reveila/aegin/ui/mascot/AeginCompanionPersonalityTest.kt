package com.reveila.aegin.ui.mascot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AeginCompanionPersonalityTest {

    @Test
    fun speciesLookupFallsBackToClassicDog() {
        assertEquals(AeginCompanionSpecies.CLASSIC_DOG, AeginCompanionSpecies.fromId(null))
        assertEquals(AeginCompanionSpecies.CLASSIC_DOG, AeginCompanionSpecies.fromId("unknown"))
        assertEquals(AeginCompanionSpecies.CYBER_FOX, AeginCompanionSpecies.fromId("cyber_fox"))
        assertEquals(AeginCompanionSpecies.NIGHT_OWL, AeginCompanionSpecies.fromId("NIGHT_OWL"))
        assertEquals(AeginCompanionSpecies.SOVEREIGN_KEY, AeginCompanionSpecies.fromId("sovereign_key"))
        assertEquals(AeginCompanionSpecies.CLASSIC_DOG, AeginCompanionSpecies.fromId("classic_dog"))
    }

    @Test
    fun controllerPreservesSpeciesAcrossExpressivePhases() {
        val controller = AeginMascotController()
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
        val pupLocal = AeginMascotController.buildWarmGreeting(
            species = AeginCompanionSpecies.CYBER_PUP,
            isLocalMode = true,
            spaceLabel = "Assistant",
            isMainSpace = true
        )
        assertTrue(pupLocal.contains("Aegi"))
        assertTrue(pupLocal.contains("locally and privately"))

        val foxSpace = AeginMascotController.buildWarmGreeting(
            species = AeginCompanionSpecies.CYBER_FOX,
            isLocalMode = false,
            spaceLabel = "Tax Prep",
            isMainSpace = false
        )
        assertTrue(foxSpace.contains("Space: Tax Prep"))
    }
}
