package com.reveila.aegin.voice

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Persistent Windows PowerShell helpers around the built-in System.Speech engines (no extra downloads):
 * - [WindowsSpeechRecognizerHelper]: dictation speech-to-text for WAV files (PCM16 mono 16 kHz).
 * - [WindowsSpeechSynthHelper]: text-to-speech that speaks queued lines one after another.
 *
 * Both processes stay alive between requests so there is no ~1 s PowerShell startup per sentence/utterance.
 * Text crosses the process boundary as base64 so punctuation/newlines/Unicode survive.
 */
internal object WindowsSpeechScripts {
    val recognizer = """
Add-Type -AssemblyName System.Speech
[Console]::OutputEncoding = [Text.Encoding]::UTF8
${'$'}rec = New-Object System.Speech.Recognition.SpeechRecognitionEngine((New-Object System.Globalization.CultureInfo('en-US')))
${'$'}rec.LoadGrammar((New-Object System.Speech.Recognition.DictationGrammar))
# Vocabulary bias: a low-weight grammar of the assistant's name so "Aegin" is preferred over look-alikes.
${'$'}names = New-Object System.Speech.Recognition.Choices
${'$'}names.Add(@('Aegin', 'Hey Aegin', 'Ok Aegin', 'Listen Aegin', 'Reveila'))
${'$'}ng = New-Object System.Speech.Recognition.Grammar((New-Object System.Speech.Recognition.GrammarBuilder(${'$'}names)))
${'$'}ng.Weight = 0.6
${'$'}rec.LoadGrammar(${'$'}ng)
Write-Output 'READY'
while ((${'$'}line = [Console]::In.ReadLine()) -ne ${'$'}null) {
  ${'$'}path = ${'$'}line.Trim()
  if (-not ${'$'}path) { continue }
  ${'$'}text = ''
  try {
    ${'$'}rec.SetInputToWaveFile(${'$'}path)
    while (${'$'}true) {
      ${'$'}r = ${'$'}rec.Recognize([TimeSpan]::FromSeconds(20))
      if (${'$'}r -eq ${'$'}null) { break }
      ${'$'}text += ' ' + ${'$'}r.Text
    }
  } catch { }
  ${'$'}b = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(${'$'}text.Trim()))
  Write-Output ('RESULT:' + ${'$'}b)
}
""".trimIndent()

    val synth = """
Add-Type -AssemblyName System.Speech
[Console]::OutputEncoding = [Text.Encoding]::UTF8
${'$'}s = New-Object System.Speech.Synthesis.SpeechSynthesizer
Write-Output 'READY'
while ((${'$'}line = [Console]::In.ReadLine()) -ne ${'$'}null) {
  ${'$'}i = ${'$'}line.IndexOf(':')
  if (${'$'}i -lt 0) { continue }
  ${'$'}id = ${'$'}line.Substring(0, ${'$'}i)
  ${'$'}t = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String(${'$'}line.Substring(${'$'}i + 1)))
  try { ${'$'}s.Speak(${'$'}t) } catch { }
  Write-Output ('DONE:' + ${'$'}id)
}
""".trimIndent()

    fun scriptFile(name: String, body: String): File {
        val f = File(System.getProperty("java.io.tmpdir"), "aegin_$name.ps1")
        f.writeText(body, Charsets.UTF_8)
        return f
    }
}

private class PowerShellProcess(script: File) {
    private val process: Process = ProcessBuilder(
        "powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.absolutePath
    ).redirectErrorStream(true).start()
    private val writer = PrintWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8), true)
    private val lines = LinkedBlockingQueue<String>()
    @Volatile var alive = true
        private set

    init {
        Thread({
            try {
                BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { r ->
                    while (true) lines.put(r.readLine() ?: break)
                }
            } catch (_: Exception) {
            } finally {
                alive = false
                lines.put("EXIT")
            }
        }, "aegin-ps-reader").apply { isDaemon = true }.start()
    }

    fun send(line: String) {
        writer.println(line)
    }

    /** Next output line, or null on timeout. */
    fun read(timeoutMs: Long): String? = lines.poll(timeoutMs, TimeUnit.MILLISECONDS)

    fun awaitReady(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val l = read(250) ?: continue
            if (l == "READY") return true
            if (l == "EXIT") return false
        }
        return false
    }

    fun kill() {
        alive = false
        runCatching { process.destroyForcibly() }
    }
}

internal class WindowsSpeechRecognizerHelper {
    private var ps: PowerShellProcess? = null
    private val lock = Any()

    /** Starts the recognizer process in the background so the first utterance is not delayed by engine load. */
    fun warmUp() {
        Thread({ synchronized(lock) { ensure() } }, "aegin-stt-warmup").apply { isDaemon = true }.start()
    }

    private fun ensure(): PowerShellProcess? {
        ps?.let { if (it.alive) return it }
        return runCatching {
            PowerShellProcess(WindowsSpeechScripts.scriptFile("stt", WindowsSpeechScripts.recognizer)).also { p ->
                if (!p.awaitReady(20_000)) {
                    p.kill()
                    return null
                }
                ps = p
            }
        }.getOrNull()
    }

    /** Blocking. Returns the transcript ("" when nothing was recognized) or null if recognition is unavailable. */
    fun transcribe(wavFile: File): String? = synchronized(lock) {
        val p = ensure() ?: return null
        p.send(wavFile.absolutePath)
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            val l = p.read(500) ?: continue
            if (l.startsWith("RESULT:")) {
                return runCatching { String(Base64.getDecoder().decode(l.removePrefix("RESULT:")), Charsets.UTF_8) }.getOrDefault("")
            }
            if (l == "EXIT") return null
        }
        p.kill()
        null
    }

    fun close() = synchronized(lock) {
        ps?.kill()
        ps = null
    }
}

internal class WindowsSpeechSynthHelper {
    private var ps: PowerShellProcess? = null
    private val lock = Any()

    fun warmUp() {
        Thread({ synchronized(lock) { ensure() } }, "aegin-tts-warmup").apply { isDaemon = true }.start()
    }

    private fun ensure(): PowerShellProcess? {
        ps?.let { if (it.alive) return it }
        return runCatching {
            PowerShellProcess(WindowsSpeechScripts.scriptFile("tts", WindowsSpeechScripts.synth)).also { p ->
                if (!p.awaitReady(15_000)) {
                    p.kill()
                    return null
                }
                ps = p
            }
        }.getOrNull()
    }

    /** Blocking: speaks [text] and returns true when finished, false if interrupted by [stop] or unavailable. */
    fun speak(id: Long, text: String): Boolean {
        val p = synchronized(lock) { ensure() } ?: return false
        p.send("$id:" + Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8)))
        while (true) {
            val l = p.read(300)
            if (l == null) {
                if (!p.alive) return false
                continue
            }
            if (l == "DONE:$id") return true
            if (l == "EXIT") return false
        }
    }

    /** Kills the in-progress speech immediately and pre-starts a fresh helper for the next utterance. */
    fun stop() {
        val old = synchronized(lock) { ps.also { ps = null } }
        old?.kill()
        warmUp()
    }

    fun close() {
        synchronized(lock) {
            ps?.kill()
            ps = null
        }
    }
}
