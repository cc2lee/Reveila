package com.reveila.aegin.voice

import com.reveila.voice.OpenWakeWordModel
import com.reveila.voice.OpenWakeWordStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Desktop JVM singleton loader for Aegin's bundled `openWakeWord` ONNX models (`/oww/`).
 * Works across Windows, macOS, and Linux via `com.microsoft.onnxruntime:onnxruntime`.
 */
internal object DesktopOpenWakeWord {
    private const val RES = "/oww/"
    private const val MEL = "melspectrogram.onnx"
    private const val EMB = "embedding_model.onnx"
    private const val CLF = "aegin_wakeword.onnx"
    private const val LABELS = "labels.json"

    val isAvailable: Boolean by lazy {
        listOf(MEL, EMB, CLF).all { DesktopOpenWakeWord::class.java.getResource(RES + it) != null } &&
            runCatching { Class.forName("ai.onnxruntime.OrtEnvironment") }.isSuccess
    }

    @Volatile private var model: OpenWakeWordModel? = null
    @Volatile private var failed = false
    private val lock = Any()

    fun ensureLoaded(): OpenWakeWordModel? {
        model?.let { return it }
        if (failed || !isAvailable) return null
        synchronized(lock) {
            model?.let { return it }
            if (failed) return null
            return try {
                val melBytes = DesktopOpenWakeWord::class.java.getResourceAsStream(RES + MEL)!!.use { it.readBytes() }
                val embBytes = DesktopOpenWakeWord::class.java.getResourceAsStream(RES + EMB)!!.use { it.readBytes() }
                val clfBytes = DesktopOpenWakeWord::class.java.getResourceAsStream(RES + CLF)!!.use { it.readBytes() }
                val labels = runCatching {
                    DesktopOpenWakeWord::class.java.getResourceAsStream(RES + LABELS)?.bufferedReader()?.use { r ->
                        Json.parseToJsonElement(r.readText()).jsonObject["classes"]?.jsonArray
                            ?.map { it.jsonPrimitive.content }
                            ?.takeIf { it.isNotEmpty() }
                    }
                }.getOrNull() ?: OpenWakeWordModel.DEFAULT_LABELS

                OpenWakeWordModel.load(
                    melModelBytes = melBytes,
                    embModelBytes = embBytes,
                    clfModelBytes = clfBytes,
                    labels = labels,
                    intraOpThreads = 2
                ).also { model = it }
            } catch (t: Throwable) {
                failed = true
                System.err.println("Aegin desktop openWakeWord unavailable: ${t.message}")
                null
            }
        }
    }

    fun createStream(
        threshold: Float = 0.72f,
        instantThreshold: Float = 0.92f
    ): OpenWakeWordStream? = ensureLoaded()?.createStream(
        threshold = threshold,
        instantThreshold = instantThreshold,
        requiredConsecutiveFrames = 2,
        cooldownChunks = 15
    )
}
