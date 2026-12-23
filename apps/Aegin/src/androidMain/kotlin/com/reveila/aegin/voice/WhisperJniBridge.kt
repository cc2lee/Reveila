package com.reveila.aegin.voice

import android.content.Context
import android.util.Log
import com.reveila.aegin.bridge.AeginBridge
import com.reveila.aegin.bridge.LocalModelManifest
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Properties
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * JNI bridge to on-device whisper.cpp (`libwhisper_jni.so`) with config-driven on-demand
 * provisioning into `noBackupFilesDir/models/whisper`.
 *
 * Resolution order (sovereign-first, zero hardcoded upstream URLs):
 * 1. Local on-device downloads/staging folder (`noBackupFilesDir/models/whisper` or `<systemHome>/downloads/whisper`)
 * 2. Paired Cluster Lead Node (`/api/cluster/downloads/files/whisper/<filename>`)
 * 3. Configured `download.base.url` in `reveila.properties`
 * 4. Configured `voiceModels` entry in `models/manifest.json`
 */
object WhisperJniBridge {
    const val DEFAULT_MODEL_FILENAME = "ggml-tiny.en.bin"
    const val MULTILINGUAL_MODEL_FILENAME = "ggml-base.bin"
    private const val MIN_VALID_MODEL_BYTES = 10_000_000L

    val isNativeAvailable: Boolean = try {
        System.loadLibrary("whisper_jni")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: Throwable) {
        false
    }

    private external fun nativeLoadModel(modelPath: String): Boolean
    private external fun nativeIsLoaded(): Boolean
    private external fun nativeReleaseModel()
    private external fun nativeTranscribePcm(samples: FloatArray, numThreads: Int, initialPrompt: String, language: String): String

    private fun readManifest(context: Context): LocalModelManifest {
        val sysHomeFile = File(context.filesDir, "reveila/models/manifest.json")
        val raw = try {
            if (sysHomeFile.exists()) {
                sysHomeFile.readText(Charsets.UTF_8)
            } else {
                context.assets.open("reveila/models/manifest.json").bufferedReader().use { it.readText() }
            }
        } catch (_: Exception) {
            "{}"
        }
        return AeginBridge.parseModelManifest(raw)
    }

    private fun readReveilaProperties(context: Context): Properties {
        val props = Properties()
        val propFile = File(context.filesDir, "reveila/configs/reveila.properties")
        if (propFile.exists()) {
            runCatching { propFile.inputStream().use { props.load(it) } }
        }
        return props
    }

    fun resolveModelFile(context: Context, multilingual: Boolean = false): File {
        val dir = File(context.noBackupFilesDir, "models/whisper")
        if (!dir.exists()) dir.mkdirs()
        val manifest = readManifest(context)
        val entry = AeginBridge.resolveVoiceModelEntry(manifest, multilingual)
        val fileName = entry?.filename?.takeIf { it.isNotBlank() }
            ?: if (multilingual) MULTILINGUAL_MODEL_FILENAME else DEFAULT_MODEL_FILENAME
        return File(dir, fileName)
    }

    private fun resolveLocalDownloadsMirrorFile(context: Context, fileName: String): File? {
        val manifest = readManifest(context)
        val whisperSubPath = AeginBridge.resolveDownloadSubPath(manifest, "whisper")
        val props = readReveilaProperties(context)
        val sysHome = File(context.filesDir, "reveila")
        val configuredDir = props.getProperty("downloads.local.dir")
            ?.replace("\${system.home}", sysHome.absolutePath)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { File(it) }
            ?: File(sysHome, "downloads")
        val cand = File(configuredDir, "$whisperSubPath/$fileName")
        return if (cand.exists() && cand.length() >= MIN_VALID_MODEL_BYTES) cand else null
    }

    private fun resolveDownloadCandidates(
        context: Context,
        multilingual: Boolean,
        fileName: String
    ): Pair<List<Pair<String, String?>>, Long> {
        val manifest = readManifest(context)
        val entry = AeginBridge.resolveVoiceModelEntry(manifest, multilingual)
        val props = readReveilaProperties(context)
        val prefs = context.getSharedPreferences("aegin_prefs", Context.MODE_PRIVATE)

        val configuredBase = props.getProperty("download.base.url")?.trim().orEmpty()
        val pairedMode = prefs.getString("paired_cluster_mode", null)
        val clusterLead = if (pairedMode == "MOBILE_PAIRED") {
            prefs.getString("paired_cluster_leader_url", null)?.trim().orEmpty()
        } else {
            ""
        }
        val clusterSecret = prefs.getString("paired_cluster_secret", null)?.trim().orEmpty().ifBlank { null }
        val manifestUrl = entry?.let { AeginBridge.buildVoiceModelDownloadUrl(manifest, it) }.orEmpty()

        // Unified 3-tier resolution:
        // 1. Dedicated host: ${download.base.url}/<subPath>/<fileName> (precedence)
        // 2. Cluster Lead:   ${cluster.leader.url}/api/cluster/downloads/<subPath>/<fileName>
        // 3. Manifest entry: models/manifest.json upstream URL
        val urls = AeginBridge.resolveDownloadUrls(
            manifest = manifest,
            category = "whisper",
            fileName = fileName,
            downloadBaseUrl = configuredBase,
            clusterLeaderUrl = clusterLead,
            upstreamUrl = manifestUrl
        )
        val clusterPrefix = clusterLead.trimEnd('/') + "/api/cluster/downloads/"
        val candidates = urls.map { url ->
            val token = if (clusterLead.isNotEmpty() && url.startsWith(clusterPrefix)) clusterSecret else null
            url to token
        }

        val approxBytes = entry?.approxSizeBytes?.takeIf { it > 0L }
            ?: if (multilingual) 147_964_211L else 77_704_715L
        return candidates to approxBytes
    }

    fun isModelDownloaded(context: Context, multilingual: Boolean = false): Boolean {
        val f = resolveModelFile(context, multilingual)
        if (f.exists() && f.length() >= MIN_VALID_MODEL_BYTES) return true
        return resolveLocalDownloadsMirrorFile(context, f.name) != null
    }

    fun ensureModelReady(
        context: Context,
        multilingual: Boolean = false,
        onStatus: (String) -> Unit = {}
    ): Pair<Boolean, String> {
        if (!isNativeAvailable) {
            return false to "Native whisper_jni library is not available in this build."
        }
        val target = resolveModelFile(context, multilingual)
        if (!target.exists() || target.length() < MIN_VALID_MODEL_BYTES) {
            // Check local on-device downloads repository first (zero network)
            val localMirror = resolveLocalDownloadsMirrorFile(context, target.name)
            if (localMirror != null) {
                runCatching { localMirror.copyTo(target, overwrite = true) }
            }
        }
        if (!target.exists() || target.length() < MIN_VALID_MODEL_BYTES) {
            val (candidates, approxBytes) = resolveDownloadCandidates(context, multilingual, target.name)
            if (candidates.isEmpty()) {
                return false to "No Whisper download URL configured in models/manifest.json or reveila.properties."
            }
            val sizeHint = "~${(approxBytes / (1024 * 1024)).coerceAtLeast(1)} MB"
            onStatus("Downloading offline Whisper model ($sizeHint)...")
            val partFile = File(target.parentFile, "${target.name}.part")
            var lastError = "Whisper model download failed."
            var downloadedOk = false

            for ((modelUrl, clusterToken) in candidates) {
                try {
                    val conn = (URL(modelUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        instanceFollowRedirects = true
                        connectTimeout = 15_000
                        readTimeout = 60_000
                        setRequestProperty("User-Agent", "Aegin-Android/1.0")
                        if (!clusterToken.isNullOrBlank()) {
                            setRequestProperty("X-Reveila-Cluster-Token", clusterToken)
                        }
                    }
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        lastError = "Whisper model download failed from $modelUrl (HTTP $code)."
                        conn.disconnect()
                        continue
                    }
                    val total = conn.contentLengthLong
                    var downloaded = 0L
                    var lastPct = -1
                    conn.inputStream.use { input ->
                        FileOutputStream(partFile).use { out ->
                            val buf = ByteArray(32_768)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                downloaded += read
                                if (total > 0L) {
                                    val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct && pct % 5 == 0) {
                                        lastPct = pct
                                        onStatus("Downloading offline Whisper model ($pct%)...")
                                    }
                                }
                            }
                        }
                    }
                    conn.disconnect()
                    if (partFile.length() < MIN_VALID_MODEL_BYTES) {
                        partFile.delete()
                        lastError = "Downloaded Whisper model was incomplete."
                        continue
                    }
                    if (target.exists()) target.delete()
                    if (!partFile.renameTo(target)) {
                        partFile.copyTo(target, overwrite = true)
                        partFile.delete()
                    }
                    downloadedOk = true
                    break
                } catch (e: Exception) {
                    partFile.delete()
                    lastError = "Whisper model download error: ${e.message}"
                }
            }
            if (!downloadedOk) {
                return false to lastError
            }
        }

        if (!nativeLoadModel(target.absolutePath)) {
            return false to "Failed to load Whisper model at ${target.name}."
        }
        return true to target.absolutePath
    }

    fun transcribePcm(
        context: Context,
        samples: FloatArray,
        language: com.reveila.voice.VoiceLanguage = com.reveila.voice.VoiceLanguage.ENGLISH,
        onStatus: (String) -> Unit = {}
    ): Pair<Boolean, String> {
        val multilingual = language != com.reveila.voice.VoiceLanguage.ENGLISH
        val (ready, msg) = ensureModelReady(context, multilingual = multilingual, onStatus = onStatus)
        if (!ready) return false to msg
        onStatus("Transcribing locally with whisper.cpp...")

        // Remove DC offset and measure peak/RMS so quiet mics get clean gain before whisper.cpp
        var mean = 0.0
        for (s in samples) mean += s
        mean /= samples.size.coerceAtLeast(1)

        var peak = 0f
        var sumSq = 0.0
        val processed = FloatArray(samples.size)
        for (i in samples.indices) {
            val v = (samples[i] - mean).toFloat()
            processed[i] = v
            val a = abs(v)
            if (a > peak) peak = a
            sumSq += (v * v).toDouble()
        }
        val rms = sqrt(sumSq / samples.size.coerceAtLeast(1)).toFloat()

        if (peak < 0.0005f) {
            Log.w("WhisperJni", "Captured silence: samples=${samples.size} peak=$peak rms=$rms")
            return false to "Microphone captured silence (check mic permission or emulator host audio input)."
        }

        // Auto-normalize quiet recordings (common on Android emulators & raw MIC HAL) up to 0.85 peak
        if (peak < 0.65f) {
            val gain = (0.85f / peak).coerceAtMost(25f)
            for (i in processed.indices) {
                processed[i] = (processed[i] * gain).coerceIn(-1f, 1f)
            }
        }

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        val initialPrompt = if (language == com.reveila.voice.VoiceLanguage.MANDARIN) {
            "你好，Aegis，Aegin，Reveila，普通话语音对话。"
        } else {
            com.reveila.voice.VoiceVocabulary.WHISPER_INITIAL_PROMPT
        }
        val raw = nativeTranscribePcm(processed, threads, initialPrompt, language.whisperCode).trim()
        Log.i("WhisperJni", "Transcribed ${samples.size} samples (${samples.size / 16000f}s) peak=$peak rms=$rms raw='$raw'")
        val cleaned = raw
            .replace(Regex("\\[BLANK_AUDIO]|\\(BLANK_AUDIO\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.isNotEmpty()) {
            true to cleaned
        } else {
            false to "No speech detected in recording. Please speak closer to the microphone and try again."
        }
    }

    fun release() {
        if (isNativeAvailable) {
            runCatching { nativeReleaseModel() }
        }
    }
}
