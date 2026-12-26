package com.reveila.aegin.ui.mascot

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import com.reveila.aegin.ui.i18n.AppLanguage
import com.reveila.aegin.ui.i18n.uiTextFor
import com.reveila.aegin.ui.i18n.uiTextFormatFor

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

    /**
     * Mirrors the live Voice Chat (hands-free conversation) phase so every companion host — the
     * in-app mascot and the minimized floating overlay dot — can render the spinning activity ring.
     */
    fun setVoiceChatIndicator(indicator: AeginVoiceChatIndicator?) {
        if (_state.value.voiceChatIndicator == indicator) return
        _state.update { it.copy(voiceChatIndicator = indicator) }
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
            isMainSpace: Boolean,
            language: AppLanguage = AppLanguage.ENGLISH
        ): String {
            val privacyNote = if (isLocalMode) {
                uiTextFor(language, "Everything is running locally and privately on your device.")
            } else {
                uiTextFor(language, "Your sovereign workspace is ready.")
            }
            if (!isMainSpace) {
                return uiTextFormatFor(
                    language,
                    "Space: {0} — I'm Aegis, your assistant in the Aegin app. {1} What shall we work on?",
                    spaceLabel,
                    privacyNote
                )
            }
            return when (species) {
                AeginCompanionSpecies.CLASSIC_DOG -> uiTextFormatFor(
                    language,
                    "Hi! I'm Aegis, your assistant in the Aegin app. {0} How can I help you today?",
                    privacyNote
                )
                AeginCompanionSpecies.CYBER_FOX -> uiTextFormatFor(
                    language,
                    "Hey there! I'm Aegis, your assistant in the Aegin app — ready to forge plugins or automate tasks. {0}",
                    privacyNote
                )
                AeginCompanionSpecies.NIGHT_OWL -> uiTextFormatFor(
                    language,
                    "I'm Aegis, your assistant in the Aegin app — on watch and ready. {0} Ask me anything or schedule a 24/7 task.",
                    privacyNote
                )
                AeginCompanionSpecies.SOVEREIGN_KEY -> uiTextFormatFor(
                    language,
                    "I'm Aegis, your assistant in the Aegin app. {0} How can I help you today?",
                    privacyNote
                )
            }
        }
    }
}
