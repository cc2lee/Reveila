package com.reveila.aegin.voice

import android.content.Context
import android.util.Log
import com.reveila.voice.OpenWakeWordModel
import com.reveila.voice.OpenWakeWordStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Android singleton loader for Aegin's bundled `openWakeWord` ONNX models (`assets/oww/`).
 * Loaded once and shared across standby wake listening and full-duplex barge-in.
 */
internal object AndroidOpenWakeWord {
    private const val TAG = "AeginOww"
    private const val DIR = "oww"
    private const val MEL = "melspectrogram.onnx"
    private const val EMB = "embedding_model.onnx"
    private const val CLF = "aegin_wakeword.onnx"
    private const val LABELS = "labels.json"

    @Volatile private var model: OpenWakeWordModel? = null
    @Volatile private var failed = false
    private val lock = Any()

    fun hasBundledAssets(ctx: Context): Boolean = runCatching {
        val list = ctx.assets.list(DIR)?.toSet().orEmpty()
        MEL in list && EMB in list && CLF in list
    }.getOrDefault(false)

    fun ensureLoaded(ctx: Context): OpenWakeWordModel? {
        model?.let { return it }
        if (failed) return null
        synchronized(lock) {
            model?.let { return it }
            if (failed) return null
            if (!hasBundledAssets(ctx)) {
                Log.w(TAG, "Bundled openWakeWord assets missing under assets/$DIR")
                failed = true
                return null
            }
            return try {
                val t0 = System.currentTimeMillis()
                val melBytes = ctx.assets.open("$DIR/$MEL").use { it.readBytes() }
                val embBytes = ctx.assets.open("$DIR/$EMB").use { it.readBytes() }
                val clfBytes = ctx.assets.open("$DIR/$CLF").use { it.readBytes() }
                val labels = runCatching {
                    val raw = ctx.assets.open("$DIR/$LABELS").bufferedReader().use { it.readText() }
                    Json.parseToJsonElement(raw).jsonObject["classes"]?.jsonArray
                        ?.map { it.jsonPrimitive.content }
                        ?.takeIf { it.isNotEmpty() }
                }.getOrNull() ?: OpenWakeWordModel.DEFAULT_LABELS

                val loaded = OpenWakeWordModel.load(
                    melModelBytes = melBytes,
                    embModelBytes = embBytes,
                    clfModelBytes = clfBytes,
                    labels = labels,
                    intraOpThreads = 2
                )
                model = loaded
                Log.i(TAG, "openWakeWord loaded in ${System.currentTimeMillis() - t0} ms (labels=$labels)")
                loaded
            } catch (t: Throwable) {
                failed = true
                Log.e(TAG, "openWakeWord failed to load", t)
                null
            }
        }
    }

    /** Standby stream: calibrated on 1.4h real-world speech (~5 FP/hr across all 5 classes, 0/40 confusables). */
    fun createStandbyStream(ctx: Context): OpenWakeWordStream? =
        ensureLoaded(ctx)?.createStream(
            threshold = 0.72f,
            instantThreshold = 0.92f,
            requiredConsecutiveFrames = 2,
            cooldownChunks = 15
        )

    /** Barge-in stream: sole wake detector on 16-20 dB AEC3-locked audio (0/40 confusable FP). */
    fun createBargeInStream(ctx: Context): OpenWakeWordStream? =
        ensureLoaded(ctx)?.createStream(
            threshold = 0.48f,
            instantThreshold = 0.75f,
            requiredConsecutiveFrames = 2,
            cooldownChunks = 12
        )
}
