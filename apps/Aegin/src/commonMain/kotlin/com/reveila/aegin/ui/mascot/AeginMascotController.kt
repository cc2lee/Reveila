package com.reveila.aegin.ui.mascot

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

val LocalAeginMascotController = staticCompositionLocalOf { AeginMascotController() }

class AeginMascotController {
    private val _state = MutableStateFlow(AeginMascotState())
    val state: StateFlow<AeginMascotState> = _state.asStateFlow()

    fun setSpecies(species: AeginCompanionSpecies) {
        _state.update { it.copy(species = species) }
    }

    fun setSpeciesById(id: String?) {
        setSpecies(AeginCompanionSpecies.fromId(id))
    }

    fun onIdle() {
        _state.update {
            it.copy(
                phase = AeginMascotPhase.IDLE,
                tokensPerSecond = 0f,
                statusLabel = "Ready"
            )
        }
    }

    fun onUserInputActive(isTypingOrSpeaking: Boolean) {
        if (!isTypingOrSpeaking && _state.value.phase == AeginMascotPhase.LISTENING_USER) {
            onIdle()
            return
        }
        if (isTypingOrSpeaking && !_state.value.isBusy) {
            _state.update {
                it.copy(
                    phase = AeginMascotPhase.LISTENING_USER,
                    statusLabel = "Listening..."
                )
            }
        }
    }

    fun onLocalSlmRouting() {
        _state.update {
            it.copy(
                phase = AeginMascotPhase.ROUTING_LOCAL,
                statusLabel = "On-Device triage..."
            )
        }
    }

    fun onCoordinatingWithModel(modelName: String = "AI Model") {
        _state.update {
            it.copy(
                phase = AeginMascotPhase.COORDINATING_CLOUD,
                statusLabel = "Coordinating with $modelName..."
            )
        }
    }

    fun onStreamingResponse(tokensPerSecond: Float = 0f) {
        _state.update {
            it.copy(
                phase = AeginMascotPhase.SPEAKING_RESPONSE,
                tokensPerSecond = tokensPerSecond,
                statusLabel = "Responding..."
            )
        }
    }

    fun onForgingPlugin(label: String = "Forging plugin...") {
        _state.update {
            it.copy(
                phase = AeginMascotPhase.FORGING_PLUGIN,
                tokensPerSecond = 0f,
                statusLabel = label
            )
        }
    }

    fun onSelfHealing(label: String = "Guarding & healing...") {
        _state.update {
            it.copy(
                phase = AeginMascotPhase.SELF_HEALING,
                tokensPerSecond = 0f,
                statusLabel = label
            )
        }
    }

    fun onHappySuccess(label: String = "All set!") {
        _state.update {
            it.copy(
                phase = AeginMascotPhase.HAPPY_SUCCESS,
                tokensPerSecond = 0f,
                statusLabel = label
            )
        }
    }

    fun onOfflineLocal(label: String = "100% Local & Private") {
        _state.update {
            it.copy(
                phase = AeginMascotPhase.OFFLINE_LOCAL,
                tokensPerSecond = 0f,
                statusLabel = label
            )
        }
    }

    fun onError(message: String = "Attention needed") {
        _state.update {
            it.copy(
                phase = AeginMascotPhase.ERROR_ALERT,
                tokensPerSecond = 0f,
                statusLabel = message
            )
        }
    }

    companion object {
        fun buildWarmGreeting(
            species: AeginCompanionSpecies,
            isLocalMode: Boolean,
            spaceLabel: String,
            isMainSpace: Boolean
        ): String {
            val privacyNote = if (isLocalMode) {
                "Everything is running locally and privately on your device."
            } else {
                "Your sovereign workspace is ready."
            }
            if (!isMainSpace) {
                return "Space: $spaceLabel — I'm Aegis, your assistant in the Aegin app. $privacyNote What shall we work on?"
            }
            return when (species) {
                AeginCompanionSpecies.CLASSIC_DOG ->
                    "Hi! I'm Aegis, your assistant in the Aegin app. $privacyNote How can I help you today?"
                AeginCompanionSpecies.CYBER_FOX ->
                    "Hey there! I'm Aegis, your assistant in the Aegin app — ready to forge plugins or automate tasks. $privacyNote"
                AeginCompanionSpecies.NIGHT_OWL ->
                    "I'm Aegis, your assistant in the Aegin app — on watch and ready. $privacyNote Ask me anything or schedule a 24/7 task."
                AeginCompanionSpecies.SOVEREIGN_KEY ->
                    "I'm Aegis, your assistant in the Aegin app. $privacyNote How can I help you today?"
            }
        }
    }
}
