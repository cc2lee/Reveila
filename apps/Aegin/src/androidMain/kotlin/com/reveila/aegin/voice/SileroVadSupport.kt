package com.reveila.aegin.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.TenVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/**
 * Silero neural voice-activity detector (via the bundled sherpa-onnx runtime). The ~0.6 MB MIT-licensed model
 * is bundled directly in the APK (`assets/vad/silero_vad.onnx`, sourced from repo-root `assets/vad/`) so hands-free
 * neural VAD works 100% offline with zero network downloads.
 */
internal object SileroVadSupport {
    private const val TAG = "AeginVoice"
    private const val VAD_ASSET_DIR = "vad"
    private const val MODEL_FILE = "silero_vad.onnx"
    private const val MODEL_ASSET = "$VAD_ASSET_DIR/$MODEL_FILE"
    private const val MIN_VALID_BYTES = 200_000L
    const val WINDOW_SIZE = 512
    const val SPEECH_THRESHOLD = 0.5f

    private fun extractedFile(ctx: Context): File =
        File(File(ctx.noBackupFilesDir, "models/vad").apply { mkdirs() }, MODEL_FILE)

    fun hasBundledAsset(ctx: Context): Boolean = runCatching {
        MODEL_FILE in ctx.assets.list(VAD_ASSET_DIR).orEmpty()
    }.getOrDefault(false)

    fun isModelReady(ctx: Context): Boolean =
        hasBundledAsset(ctx) || extractedFile(ctx).let { it.exists() && it.length() >= MIN_VALID_BYTES }

    /** Blocking: validates the bundled Silero VAD model loads cleanly (100% offline). Returns (ok, errorMessage). */
    fun ensureModel(ctx: Context, onStatus: (String) -> Unit): Pair<Boolean, String?> {
        if (!isModelReady(ctx)) {
            return false to "Bundled neural voice detector asset ($MODEL_ASSET) is missing from this build."
        }
        val probe = create(ctx)
        if (probe == null) {
            return false to "Neural voice detector could not be initialized."
        }
        runCatching { probe.release() }
        Log.i(TAG, "Silero VAD ready (bundled offline asset $MODEL_ASSET)")
        return true to null
    }

    /** Creates a VAD instance directly from bundled APK assets (falling back to extracted cache if needed). */
    fun create(ctx: Context): Vad? {
        if (hasBundledAsset(ctx)) {
            val fromAsset = runCatching {
                val silero = SileroVadModelConfig(
                    MODEL_ASSET,
                    SPEECH_THRESHOLD,
                    0.25f,
                    0.25f,
                    WINDOW_SIZE,
                    30f
                )
                Vad(ctx.assets, VadModelConfig(silero, TenVadModelConfig(), 16_000, 1, "cpu", false))
            }.onFailure { Log.w(TAG, "Direct AssetManager Silero VAD init failed; trying file extraction", it) }.getOrNull()
            if (fromAsset != null) return fromAsset

            // Fallback: extract bundled asset once to noBackupFilesDir and load by file path.
            val target = extractedFile(ctx)
            runCatching {
                val bytes = ctx.assets.open(MODEL_ASSET).use { it.readBytes() }
                if (!target.exists() || target.length() != bytes.size.toLong()) {
                    target.writeBytes(bytes)
                }
            }.onFailure { Log.e(TAG, "Failed to extract bundled Silero VAD asset", it) }
        }
        val file = extractedFile(ctx)
        if (!file.exists() || file.length() < MIN_VALID_BYTES) return null
        return runCatching {
            val silero = SileroVadModelConfig(
                file.absolutePath,
                SPEECH_THRESHOLD,
                0.25f,
                0.25f,
                WINDOW_SIZE,
                30f
            )
            Vad(null, VadModelConfig(silero, TenVadModelConfig(), 16_000, 1, "cpu", false))
        }.onFailure { Log.e(TAG, "Silero VAD file init failed", it) }.getOrNull()
    }
}
