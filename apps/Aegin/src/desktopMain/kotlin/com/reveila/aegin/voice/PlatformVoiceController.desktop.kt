package com.reveila.aegin.voice

import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

actual object PlatformVoiceController {
    private val osNameLower: String = System.getProperty("os.name").orEmpty().lowercase()
    private val isWindows: Boolean = osNameLower.contains("win")
    private val isMac: Boolean = osNameLower.contains("mac")

    actual val isVoiceInputSupported: Boolean = false
    actual val isTtsSupported: Boolean = isWindows || isMac || osNameLower.contains("nux")
    actual val isWhisperLocalAvailable: Boolean = false

    @Volatile
    private var activeTtsProcess: Process? = null
    private val ttsGen = AtomicLong(0L)

    actual fun startListening(
        mode: VoiceCaptureMode,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onAudioRecorded: (wavFilePath: String) -> Unit,
        onError: (String) -> Unit,
        onRmsLevel: (Float) -> Unit,
        onStatusUpdate: (String) -> Unit
    ) {
        onError("Voice input is not yet enabled on Desktop.")
    }

    actual fun stopListening() {}
    actual fun cancelListening() {}

    actual fun speak(text: String, onDone: () -> Unit) {
        stopSpeaking()
        val spoken = sanitizeForSpeech(text)
        if (spoken.isBlank()) {
            onDone()
            return
        }
        val gen = ttsGen.incrementAndGet()
        thread(isDaemon = true, name = "aegin-desktop-tts-$gen") {
            var process: Process? = null
            try {
                val cmd = when {
                    isWindows -> listOf(
                        "powershell",
                        "-NoProfile",
                        "-NonInteractive",
                        "-WindowStyle",
                        "Hidden",
                        "-Command",
                        "\$t = [Console]::In.ReadToEnd(); Add-Type -AssemblyName System.Speech; \$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; \$s.Speak(\$t)"
                    )
                    isMac -> listOf("say")
                    else -> listOf("spd-say", "-w")
                }
                val pb = ProcessBuilder(cmd).redirectErrorStream(true)
                process = pb.start()
                if (ttsGen.get() != gen) {
                    runCatching { process.destroyForcibly() }
                    return@thread
                }
                activeTtsProcess = process
                process.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                    writer.write(spoken)
                    writer.flush()
                }
                process.waitFor()
            } catch (_: Exception) {
                // Best-effort OS TTS; fall through to onDone()
            } finally {
                if (activeTtsProcess === process) {
                    activeTtsProcess = null
                }
                if (ttsGen.get() == gen) {
                    onDone()
                }
            }
        }
    }

    actual fun stopSpeaking() {
        ttsGen.incrementAndGet()
        val proc = activeTtsProcess
        activeTtsProcess = null
        if (proc != null) {
            runCatching { proc.destroyForcibly() }
        }
    }

    private fun sanitizeForSpeech(raw: String): String {
        return raw
            .replace(Regex("```[\\s\\S]*?```"), " code block omitted ")
            .replace(Regex("\\[([^\\]]+)]\\(https?://[^)]+\\)"), "$1")
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[*_`#>|~]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(4000)
    }
}
