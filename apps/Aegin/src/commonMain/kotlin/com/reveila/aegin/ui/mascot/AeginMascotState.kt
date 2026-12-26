package com.reveila.aegin.ui.mascot

enum class AeginCompanionSpecies(
    val id: String,
    val displayName: String,
    val tagline: String
) {
    CLASSIC_DOG("classic_dog", "Classic Dog", "Original 3D robot dog"),
    CYBER_FOX("cyber_fox", "Lumi Fox", "Clever plugin forger"),
    NIGHT_OWL("night_owl", "Nyx Owl", "24/7 watchful sentinel"),
    SOVEREIGN_KEY("sovereign_key", "A + Key", "Minimalist sovereign emblem");

    companion object {
        fun fromId(id: String?): AeginCompanionSpecies {
            if (id.isNullOrBlank()) return CLASSIC_DOG
            return entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) } ?: CLASSIC_DOG
        }
    }
}

enum class AeginMascotPhase {
    IDLE,               // Calm breathing, periodic blink
    LISTENING_USER,     // Attentive head tilt toward user input
    ROUTING_LOCAL,      // On-device llama.cpp SLM classification active
    COORDINATING_CLOUD, // Busy coordinating between user & cloud LLM
    SPEAKING_RESPONSE,  // Streaming response back to user
    FORGING_PLUGIN,     // Self-Improving Plugin Forge compiling/auditing
    SELF_HEALING,       // Self-Healing Runtime guarding/patching
    HAPPY_SUCCESS,      // Brief celebratory ^ ^ sparkle after completion
    OFFLINE_LOCAL,      // Cozy 100% local & private resting state
    ERROR_ALERT         // Warning pulse on fault/timeout
}

/**
 * Live Voice Chat (hands-free conversation) phase mirrored onto the companion so both the in-app
 * mascot and the minimized floating overlay dot can show a spinning comet ring on the circle border.
 */
enum class AeginVoiceChatIndicator {
    LISTENING,
    TRANSCRIBING,
    THINKING,
    SPEAKING,
    PAUSED
}

data class AeginMascotState(
    val phase: AeginMascotPhase = AeginMascotPhase.IDLE,
    val tokensPerSecond: Float = 0f,
    val statusLabel: String = "Ready",
    val species: AeginCompanionSpecies = AeginCompanionSpecies.CLASSIC_DOG,
    val voiceChatIndicator: AeginVoiceChatIndicator? = null
) {
    val isBusy: Boolean
        get() = phase == AeginMascotPhase.ROUTING_LOCAL ||
            phase == AeginMascotPhase.COORDINATING_CLOUD ||
            phase == AeginMascotPhase.SPEAKING_RESPONSE ||
            phase == AeginMascotPhase.FORGING_PLUGIN ||
            phase == AeginMascotPhase.SELF_HEALING
}
