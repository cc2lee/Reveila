package com.reveila.aegin.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.Log
import cn.enaium.webrtc.aec3.Jni as Aec3Jni
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** JNI bindings for the vendored SpeexDSP echo canceller and resampler (libaegin_aec.so). */
internal object SpeexDsp {
    val isAvailable: Boolean = try {
        System.loadLibrary("aegin_aec")
        true
    } catch (_: Throwable) {
        false
    }

    external fun nativeEchoCreate(frameSize: Int, filterLength: Int, sampleRate: Int): Long
    external fun nativeEchoProcess(handle: Long, mic: ShortArray, ref: ShortArray, out: ShortArray, residualSuppression: Boolean)
    external fun nativeEchoReset(handle: Long)
    external fun nativeEchoDestroy(handle: Long)
    external fun nativeResamplerCreate(inRate: Int, outRate: Int, quality: Int): Long
    external fun nativeResample(handle: Long, input: ShortArray, inLen: Int, output: ShortArray): Int
    external fun nativeResamplerDestroy(handle: Long)
}

/**
 * Fallback SpeexDSP MDF acoustic echo canceller for 16 kHz mono 20 ms frames.
 * Kept as a fallback when WebRTC AEC3 native initialization is unavailable.
 */
internal class SpeexEchoCanceller {
    companion object {
        const val FRAME = 320 // 20 ms @ 16 kHz
        const val TAIL = 8000 // 500 ms
    }

    private var handle = if (SpeexDsp.isAvailable) SpeexDsp.nativeEchoCreate(FRAME, TAIL, 16_000) else 0L
    val isValid: Boolean get() = handle != 0L

    fun process(mic: ShortArray, ref: ShortArray, out: ShortArray, residualSuppression: Boolean = false) {
        if (handle != 0L) SpeexDsp.nativeEchoProcess(handle, mic, ref, out, residualSuppression) else mic.copyInto(out)
    }

    fun reset() {
        if (handle != 0L) SpeexDsp.nativeEchoReset(handle)
    }

    fun release() {
        if (handle != 0L) SpeexDsp.nativeEchoDestroy(handle)
        handle = 0L
    }
}

/**
 * WebRTC Acoustic Echo Canceller 3 (AEC3) wrapper for 16 kHz mono 10 ms sub-frames (160 samples).
 *
 * Uses WebRTC's native `FloatS16` range (`-32768f..32767f`), sub-band non-linear speaker modeling,
 * double-talk protection, and live `setAudioBufferDelay(delayMs)` hints derived from Android
 * [AudioTimestamp] hardware playback/capture latency measurements.
 *
 * Not thread-safe; own and invoke strictly from the capture thread.
 */
internal data class Aec3MetricsSnapshot(
    val echoReturnLoss: Double,
    val echoReturnLossEnhancement: Double,
    val delayMs: Int
)

internal class WebRtcAec3Canceller(
    private val sampleRate: Int = 16_000
) {
    companion object {
        private const val TAG = "AeginAec3"
        const val FRAME_10MS = 160 // 10 ms @ 16 kHz
    }

    private var configPtr: Long = 0L
    private var envPtr: Long = 0L
    private var factoryPtr: Long = 0L
    private var echoControlPtr: Long = 0L
    private var renderBufPtr: Long = 0L
    private var captureBufPtr: Long = 0L
    private val renderFloat = FloatArray(FRAME_10MS)
    private val captureFloat = FloatArray(FRAME_10MS)
    private var lastAppliedDelayMs: Int = -1

    val isValid: Boolean get() = echoControlPtr != 0L

    init {
        if (Aec3Jni.isAvailable) {
            runCatching {
                val defaultCfg = Aec3Jni.configCreateDefault()
                // Default ~72 ms delay (18 blocks of 4 ms) matching real Android UNPROCESSED low-latency pipeline.
                Aec3Jni.configSetDelayDefaultDelay(defaultCfg, 18)
                // Fast initial filter convergence so barge-in works within the first ~0.3 s of TTS.
                Aec3Jni.configSetFilterInitialStateSeconds(defaultCfg, 0.3f)
                Aec3Jni.configSetFilterConservativeInitialPhase(defaultCfg, false)

                // Tune AEC3's non-linear suppressor for full-duplex KWS barge-in instead of half-duplex VoIP:
                // Default VoIP settings use aggressive high-frequency masking (mask_hf=0.07/0.1) and strict
                // dominant-nearend thresholds (enr=0.25, snr=30), which crush user double-talk consonants once
                // the filter converges (~15s in). Raising ENR masks & lowering double-talk thresholds keeps the
                // clean linear filter cancellation while letting human wake words pass through un-muffled.
                var cfg = defaultCfg
                runCatching {
                    val jsonStr = Aec3Jni.configToJson(defaultCfg)
                    val root = JSONObject(jsonStr)
                    val aec3Obj = root.optJSONObject("aec3") ?: root
                    val sup = aec3Obj.optJSONObject("suppressor")
                    if (sup != null) {
                        // Tune AEC3's suppressor for full-duplex KWS/open-mic barge-in:
                        // UNPROCESSED mic already gives ~18-21 dB pure linear ERLE (reducing speaker echo to ~0.015).
                        // Default VoIP emr_transparent=0.3 and tight mask_lf/mask_hf crush double-talk by -22 dB!
                        // Setting emr_transparent + responsive dominant_nearend_detection keeps speaker-only echo
                        // quiet while preserving 100% full-strength double-talk consonants (0 dB attenuation).
                        sup.optJSONObject("dominant_nearend_detection")?.apply {
                            put("enr_threshold", 2.5)
                            put("enr_exit_threshold", 5.0)
                            put("snr_threshold", 4.0)
                            put("trigger_threshold", 2)
                            put("hold_duration", 100)
                            put("use_during_initial_phase", true)
                        }
                        sup.optJSONObject("normal_tuning")?.apply {
                            optJSONObject("mask_lf")?.apply {
                                put("enr_transparent", 1.2)
                                put("enr_suppress", 2.5)
                                put("emr_transparent", 1.5)
                            }
                            optJSONObject("mask_hf")?.apply {
                                put("enr_transparent", 1.0)
                                put("enr_suppress", 2.0)
                                put("emr_transparent", 1.5)
                            }
                            put("max_dec_factor_lf", 0.5)
                            put("max_inc_factor", 4.0)
                        }
                        sup.optJSONObject("nearend_tuning")?.apply {
                            optJSONObject("mask_lf")?.apply {
                                put("enr_transparent", 4.0)
                                put("enr_suppress", 8.0)
                                put("emr_transparent", 4.0)
                            }
                            optJSONObject("mask_hf")?.apply {
                                put("enr_transparent", 3.0)
                                put("enr_suppress", 6.0)
                                put("emr_transparent", 4.0)
                            }
                            put("max_dec_factor_lf", 0.7)
                            put("max_inc_factor", 6.0)
                        }
                        sup.optJSONObject("high_bands_suppression")?.apply {
                            put("enr_threshold", 4.0)
                            put("max_gain_during_echo", 1.0)
                        }
                        val tunedCfg = Aec3Jni.configFromJson(root.toString())
                        if (tunedCfg != 0L && Aec3Jni.configValidate(tunedCfg)) {
                            Aec3Jni.configDestroy(defaultCfg)
                            cfg = tunedCfg
                            Log.i(TAG, "WebRTC AEC3 full-duplex KWS suppressor tuning applied")
                        } else {
                            if (tunedCfg != 0L) Aec3Jni.configDestroy(tunedCfg)
                            Log.w(TAG, "WebRTC AEC3 tuned JSON config failed validation; using default suppressor")
                        }
                    }
                }.onFailure { Log.w(TAG, "WebRTC AEC3 JSON tuning skipped: ${it.message}") }

                val env = Aec3Jni.environmentCreate()
                val factory = Aec3Jni.factoryCreateWithConfig(cfg)
                val ctrl = Aec3Jni.echoControlCreate(factory, env, sampleRate, 1, 1)
                val rBuf = Aec3Jni.audioBufferCreate(sampleRate, 1)
                val cBuf = Aec3Jni.audioBufferCreate(sampleRate, 1)

                configPtr = cfg
                envPtr = env
                factoryPtr = factory
                echoControlPtr = ctrl
                renderBufPtr = rBuf
                captureBufPtr = cBuf
                val spc = Aec3Jni.audioBufferSamplesPerChannel(rBuf)
                val ch = Aec3Jni.audioBufferNumChannels(rBuf)
                val ver = runCatching { Aec3Jni.version() }.getOrDefault("unknown")
                Log.i(TAG, "WebRTC AEC3 initialized (ver=$ver, rate=$sampleRate, frame=$spc, ch=$ch)")
            }.onFailure { t ->
                Log.w(TAG, "WebRTC AEC3 init failed; will fall back to SpeexDSP: ${t.message}")
                release()
            }
        } else {
            Log.w(TAG, "libwebrtc_aec3_jni.so unavailable; falling back to SpeexDSP")
        }
    }

    /**
     * Processes one 10 ms frame (`FRAME_10MS = 160` samples @ 16 kHz) at [offset] inside [mic] and [ref],
     * writing echo-cancelled PCM into [out] at [offset].
     */
    fun process10ms(
        mic: ShortArray,
        ref: ShortArray,
        out: ShortArray,
        offset: Int,
        audioBufferDelayMs: Int
    ) {
        val ctrl = echoControlPtr
        if (ctrl == 0L || renderBufPtr == 0L || captureBufPtr == 0L) {
            mic.copyInto(out, offset, offset, offset + FRAME_10MS)
            return
        }

        val clampedDelay = audioBufferDelayMs.coerceIn(0, 450)
        // Hysteresis (>= 15 ms) avoids re-seeding AEC3's internal delay estimator on minor AudioTimestamp jitter.
        if (lastAppliedDelayMs < 0 || kotlin.math.abs(clampedDelay - lastAppliedDelayMs) >= 15) {
            lastAppliedDelayMs = clampedDelay
            runCatching { Aec3Jni.echoControlSetAudioBufferDelay(ctrl, clampedDelay) }
        }

        // WebRTC AudioBuffer expects FloatS16 scale (-32768f..32767f), NOT normalized (-1f..1f).
        for (i in 0 until FRAME_10MS) {
            renderFloat[i] = ref[offset + i].toFloat()
            captureFloat[i] = mic[offset + i].toFloat()
        }
        Aec3Jni.audioBufferWriteChannel(renderBufPtr, 0, renderFloat)
        Aec3Jni.echoControlAnalyzeRender(ctrl, renderBufPtr)

        Aec3Jni.audioBufferWriteChannel(captureBufPtr, 0, captureFloat)
        Aec3Jni.echoControlAnalyzeCapture(ctrl, captureBufPtr)
        Aec3Jni.echoControlProcessCapture(ctrl, captureBufPtr, false)

        val cleaned = Aec3Jni.audioBufferReadChannel(captureBufPtr, 0)
        val n = minOf(FRAME_10MS, cleaned.size)
        for (i in 0 until n) {
            out[offset + i] = cleaned[i].roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    fun metrics(): Aec3MetricsSnapshot? {
        val ctrl = echoControlPtr
        if (ctrl == 0L) return null
        return runCatching {
            val arr = Aec3Jni.echoControlGetMetrics(ctrl)
            if (arr.size >= 3) {
                Aec3MetricsSnapshot(
                    echoReturnLoss = arr[0],
                    echoReturnLossEnhancement = arr[1],
                    delayMs = arr[2].roundToInt()
                )
            } else null
        }.getOrNull()
    }

    fun release() {
        if (captureBufPtr != 0L) runCatching { Aec3Jni.audioBufferDestroy(captureBufPtr) }
        if (renderBufPtr != 0L) runCatching { Aec3Jni.audioBufferDestroy(renderBufPtr) }
        if (echoControlPtr != 0L) runCatching { Aec3Jni.echoControlDestroy(echoControlPtr) }
        if (factoryPtr != 0L) runCatching { Aec3Jni.factoryDestroy(factoryPtr) }
        if (envPtr != 0L) runCatching { Aec3Jni.environmentDestroy(envPtr) }
        if (configPtr != 0L) runCatching { Aec3Jni.configDestroy(configPtr) }
        captureBufPtr = 0L
        renderBufPtr = 0L
        echoControlPtr = 0L
        factoryPtr = 0L
        envPtr = 0L
        configPtr = 0L
    }
}

/**
 * Unified full-duplex software echo canceller that prefers WebRTC AEC3 and gracefully falls back
 * to SpeexDSP MDF if AEC3 is unavailable on the host ABI. Accepts any frame size that is a multiple
 * of 320 samples (e.g. 640-sample / 40 ms frames from [ContinuousVoiceCapture]).
 */
internal class FullDuplexEchoCanceller {
    private val aec3: WebRtcAec3Canceller? = WebRtcAec3Canceller(16_000).takeIf { it.isValid }
    private val speex: SpeexEchoCanceller? = if (aec3 == null) SpeexEchoCanceller().takeIf { it.isValid } else null
    private val speexMic = ShortArray(SpeexEchoCanceller.FRAME)
    private val speexRef = ShortArray(SpeexEchoCanceller.FRAME)
    private val speexOut = ShortArray(SpeexEchoCanceller.FRAME)

    val isValid: Boolean get() = aec3 != null || speex != null
    val backendName: String get() = when {
        aec3 != null -> "WebRTC-AEC3"
        speex != null -> "SpeexDSP-MDF"
        else -> "None"
    }

    fun processBlock(
        mic: ShortArray,
        ref: ShortArray,
        out: ShortArray,
        length: Int,
        audioBufferDelayMs: Int
    ) {
        val w = aec3
        if (w != null) {
            var off = 0
            while (off + WebRtcAec3Canceller.FRAME_10MS <= length) {
                w.process10ms(mic, ref, out, off, audioBufferDelayMs)
                off += WebRtcAec3Canceller.FRAME_10MS
            }
            if (off < length) {
                mic.copyInto(out, off, off, length)
            }
            return
        }
        val s = speex
        if (s != null) {
            var off = 0
            while (off + SpeexEchoCanceller.FRAME <= length) {
                mic.copyInto(speexMic, 0, off, off + SpeexEchoCanceller.FRAME)
                ref.copyInto(speexRef, 0, off, off + SpeexEchoCanceller.FRAME)
                s.process(speexMic, speexRef, speexOut, residualSuppression = false)
                speexOut.copyInto(out, off, 0, SpeexEchoCanceller.FRAME)
                off += SpeexEchoCanceller.FRAME
            }
            if (off < length) {
                mic.copyInto(out, off, off, length)
            }
            return
        }
        mic.copyInto(out, 0, 0, length)
    }

    fun metricsSummary(): String {
        val m = aec3?.metrics() ?: return "backend=$backendName"
        return "backend=AEC3 erl=${"%.1f".format(m.echoReturnLoss)}dB erle=${"%.1f".format(m.echoReturnLossEnhancement)}dB aecDelay=${m.delayMs}ms"
    }

    /** True once WebRTC AEC3's linear echo filter has locked onto the speaker delay and is actively cancelling echo. */
    fun isEchoLocked(): Boolean {
        val m = aec3?.metrics() ?: return true
        return m.echoReturnLoss > 0.0 && m.echoReturnLossEnhancement >= 3.0
    }

    fun release() {
        aec3?.release()
        speex?.release()
    }
}

/**
 * Thread-safe FIFO of the 16 kHz far-end (loudspeaker) signal, pushed by [TtsPcmPlayer] in lockstep
 * with real [AudioTrack] playback progress and popped by the capture thread for WebRTC AEC3.
 * Also tracks live hardware render latency from [AudioTrack.getTimestamp] for delay alignment.
 */
internal object EchoReference {
    private const val CAPACITY = 16_000 * 2
    private val buf = ShortArray(CAPACITY)
    private var head = 0 // next read
    private var size = 0
    private val lock = Any()
    @Volatile var lastPushMs = 0L
        private set

    /** Live render hardware pipeline delay (ms) measured via AudioTrack.getTimestamp(), default 44 ms. */
    private val renderLatencyMsAtomic = AtomicInteger(44)
    val estimatedRenderLatencyMs: Int get() = renderLatencyMsAtomic.get()

    fun updateRenderLatencyMs(ms: Int) {
        val clamped = ms.coerceIn(5, 420)
        // Exponential smoothing (alpha = 0.25) so AudioTimestamp jitter doesn't disturb AEC3 delay estimation.
        val prev = renderLatencyMsAtomic.get()
        renderLatencyMsAtomic.set(((prev * 3 + clamped) / 4).coerceIn(5, 420))
    }

    fun push(samples: ShortArray, n: Int, hasAudio: Boolean = true) {
        synchronized(lock) {
            for (i in 0 until n) {
                if (size == CAPACITY) {
                    head = (head + 1) % CAPACITY
                    size--
                }
                buf[(head + size) % CAPACITY] = samples[i]
                size++
            }
        }
        if (hasAudio) {
            lastPushMs = SystemClock.elapsedRealtime()
        }
    }

    /** Fills [out] with the next [length] samples of reference audio (zeros when the loudspeaker is idle). */
    fun pop(out: ShortArray, length: Int = out.size) {
        synchronized(lock) {
            for (i in 0 until length) {
                if (size > 0) {
                    out[i] = buf[head]
                    head = (head + 1) % CAPACITY
                    size--
                } else {
                    out[i] = 0
                }
            }
        }
    }

    /** Bounds buffered reference backlog so AEC3 never lags far behind real-time capture. */
    fun trimTo(maxSamples: Int) {
        synchronized(lock) {
            while (size > maxSamples) {
                head = (head + 1) % CAPACITY
                size--
            }
        }
    }

    fun bufferedSamples(): Int = synchronized(lock) { size }

    fun clear() {
        synchronized(lock) {
            head = 0
            size = 0
        }
    }

    val isActive: Boolean get() = SystemClock.elapsedRealtime() - lastPushMs < 350L

    // Cross-platform "Duck-to-Listen": when double-talk energy spikes above the residual echo floor,
    // smoothly duck TTS output to ~10% (-20 dB) identically on both speaker PCM and EchoReference so
    // AEC3 stays linearly converged while the user's relaxed conversational wake word arrives crystal-clear.
    @Volatile private var duckUntilMs: Long = 0L

    fun requestDuck(durationMs: Long = 1_500L) {
        val target = SystemClock.elapsedRealtime() + durationMs
        if (target > duckUntilMs) duckUntilMs = target
    }

    fun clearDuck() {
        duckUntilMs = 0L
    }

    val isDucked: Boolean get() = SystemClock.elapsedRealtime() < duckUntilMs
    val targetDuckGain: Float get() = if (isDucked) 0.15f else 1.0f
}

/**
 * Plays TTS through our own low-latency [AudioTrack] instead of letting the TTS engine play directly,
 * so WebRTC AEC3 receives the exact far-end signal and real hardware [AudioTimestamp] presentation delay.
 *
 * Applies linear hands-free speaker headroom ([TTS_HEADROOM_GAIN] = 0.78f) identically to both the
 * loudspeaker PCM and [EchoReference], keeping phone micro-speakers below their ~80% non-linear clipping
 * knee so echo cancellation stays linear and clean.
 */
internal class TtsPcmPlayer(
    private val ctx: Context,
    private val uiHandler: Handler,
    private val onPlaybackStart: (uid: String) -> Unit,
    private val onPlaybackDone: (uid: String) -> Unit
) {
    private companion object {
        const val TAG = "AeginVoice"
        const val SYNTH_PREFIX = "syn-"
        /** Keeps phone micro-speaker strictly inside its linear excursion zone so AEC3 achieves high ERLE. */
        const val TTS_HEADROOM_GAIN = 0.52f
        /** Constant AudioTrack pre-fill cushion (ms): prevents underruns while keeping AEC3 delay rock-steady (±4 ms). */
        const val PACING_CUSHION_MS = 30L
        /** Natural human breath pause between queued TTS sentences, streamed as real 10 ms silence frames. */
        const val INTER_SENTENCE_PAUSE_MS = 220L
        /** Keep the continuous 10 ms AudioTrack stream alive between turns so AEC3 stays locked from syllable #1. */
        const val KEEP_WARM_IDLE_MS = 25_000L
        /** Max time release() waits for the render-clock worker to leave loop() (the worker owns AudioTrack teardown). */
        const val WORKER_JOIN_TIMEOUT_MS = 750L
    }

    private var smoothDuckGain = 1.0f

    private class Item(val uid: String, val file: File) {
        @Volatile var ready = false
        @Volatile var failed = false
    }

    private class ActiveReader(
        val item: Item,
        val gen: Long,
        val raf: RandomAccessFile,
        val rate: Int,
        val resampler: Long
    ) {
        var started = false
        var eof = false
        var endFrame = -1L
        var doneNotified = false

        fun close() {
            runCatching { raf.close() }
            if (resampler != 0L) runCatching { SpeexDsp.nativeResamplerDestroy(resampler) }
        }
    }

    private val queue = LinkedBlockingDeque<Item>()
    private val generation = AtomicLong(0L)
    private val running = AtomicBoolean(false)
    @Volatile private var track: AudioTrack? = null
    @Volatile private var trackRate = 0
    @Volatile private var stopRequested = false
    @Volatile private var worker: Thread? = null
    private val signal = Object()

    fun isSynthesisId(utteranceId: String?): Boolean = utteranceId?.startsWith(SYNTH_PREFIX) == true

    /** Queues [text]; returns false if synthesis could not be requested. */
    fun enqueue(engine: TextToSpeech, uid: String, text: String): Boolean {
        val dir = File(ctx.cacheDir, "tts_pcm").apply { mkdirs() }
        val item = Item(uid, File(dir, "$uid.wav"))
        queue.addLast(item)
        ensureWorker()
        val res = engine.synthesizeToFile(text, Bundle(), item.file, SYNTH_PREFIX + uid)
        if (res == TextToSpeech.ERROR) {
            item.failed = true
            notifyWorker()
            return false
        }
        return true
    }

    /** Synthesis callbacks from the TTS engine's UtteranceProgressListener. */
    fun onSynthesisDone(utteranceId: String, success: Boolean) {
        val uid = utteranceId.removePrefix(SYNTH_PREFIX)
        queue.firstOrNull { it.uid == uid }?.let {
            if (success) it.ready = true else it.failed = true
        }
        notifyWorker()
    }

    fun stopAll() {
        generation.incrementAndGet()
        stopRequested = true
        val pending = queue.toList()
        queue.clear()
        pending.forEach { runCatching { it.file.delete() } }
        smoothDuckGain = 1.0f
        EchoReference.clearDuck()
        EchoReference.clear()
        notifyWorker()
    }

    /**
     * Stops playback and shuts the render-clock worker down.
     *
     * The [AudioTrack] is owned by the worker thread. Releasing it from this (main) thread while the worker
     * is mid-iteration makes `AudioTrack.playbackHeadPosition` throw `IllegalStateException: Unable to
     * retrieve AudioTrack pointer for getPosition()` on the worker thread, which is an uncaught fatal
     * exception (the app closes when the user taps Pause / Resume / Speak during voice chat). So we only
     * signal the worker and wait for it to exit; the worker releases the track in [loop]'s finally block.
     */
    fun release() {
        stopAll()
        running.set(false)
        notifyWorker()
        val w = worker
        if (w != null && w !== Thread.currentThread()) {
            runCatching { w.join(WORKER_JOIN_TIMEOUT_MS) }
        }
        if (w == null || !w.isAlive) {
            // Worker never started or has already exited (and released the track itself): safe to clean up here.
            runCatching { track?.release() }
            track = null
            trackRate = 0
            if (worker === w) worker = null
        }
        // If the worker is somehow still alive it retains ownership of the track and releases it on exit.
    }

    private fun notifyWorker() = synchronized(signal) { signal.notifyAll() }

    private fun ensureWorker() {
        if (running.get() && worker?.isAlive == true) return
        val previous = worker
        if (previous != null && previous !== Thread.currentThread() && previous.isAlive) {
            // A prior worker is still winding down after release(); never let two render clocks share one track.
            runCatching { previous.join(WORKER_JOIN_TIMEOUT_MS) }
            if (previous.isAlive) return
        }
        running.set(true)
        worker = thread(name = "aegin-tts-pcm-player", isDaemon = true) { loop() }
    }

    /** Reads the AudioTrack playback head defensively: a released track throws IllegalStateException. */
    private fun safePlaybackHeadPosition(t: AudioTrack): Long =
        runCatching { t.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)

    /**
     * Single continuous 10 ms render clock:
     * Feeds AudioTrack AND EchoReference strictly in 1-to-1 sample lockstep (160 samples @ 16 kHz per 10 ms tick)
     * across sentences, inter-sentence breath pauses, and inter-turn keep-warm windows.
     * Eliminates AudioTrack underruns, cold-start buffer bursts, and AEC3 delay hunting.
     */
    private fun loop() {
        var active: ActiveReader? = null
        var breathTicksRemaining = 0
        var lastAudioMs = 0L
        var trackFramesWritten = 0L
        var nextTickNs = 0L
        var tickBytes = ByteArray(0)
        var tickPcm = ShortArray(0)
        var tickRef = ShortArray(640)
        val ts = AudioTimestamp()
        var ticksSinceStart = 0L

        fun closeActive(deleteFile: Boolean = true) {
            active?.let { a ->
                a.close()
                if (deleteFile) runCatching { a.item.file.delete() }
            }
            active = null
        }

        fun updateHardwareRenderLatency(t: AudioTrack, rate: Int, writtenPos: Long) {
            if (ticksSinceStart < 25L) return // let first 250 ms settle
            val hasTimestamp = runCatching { t.getTimestamp(ts) }.getOrDefault(false)
            if (!hasTimestamp) return
            val nowNs = System.nanoTime()
            val elapsedSinceTsMs = (nowNs - ts.nanoTime) / 1_000_000.0
            val presentedFrameNow = ts.framePosition + (elapsedSinceTsMs * rate / 1000.0)
            val writeToDacMs = ((writtenPos - presentedFrameNow) * 1000.0 / rate).roundToInt()
            if (writeToDacMs in 15..420) {
                EchoReference.updateRenderLatencyMs(writeToDacMs)
            }
        }

        try {
            while (running.get()) {
                // Handle instant stopAll() on worker thread (zero race with t.write)
                if (stopRequested) {
                    stopRequested = false
                    closeActive(deleteFile = true)
                    breathTicksRemaining = 0
                    track?.let { t ->
                        runCatching { t.pause() }
                        runCatching { t.flush() }
                        runCatching { t.play() }
                        trackFramesWritten = safePlaybackHeadPosition(t)
                    }
                    EchoReference.clear()
                    nextTickNs = System.nanoTime()
                    ticksSinceStart = 0L
                }

                // Open next ready item if we have no active reader and breath pause finished
                if (active == null && breathTicksRemaining <= 0) {
                    val head = queue.peekFirst()
                    if (head != null && (head.ready || head.failed)) {
                        queue.pollFirst()
                        val gen = generation.get()
                        if (head.failed) {
                            Log.w(TAG, "TTS synthesis failed for ${head.uid}")
                            runCatching { head.file.delete() }
                            uiHandler.post { onPlaybackDone(head.uid) }
                            continue
                        }
                        val raf = runCatching { RandomAccessFile(head.file, "r") }.getOrNull()
                        val parsed = raf?.let { parseWav(it) }
                        if (raf == null || parsed == null) {
                            runCatching { raf?.close() }
                            runCatching { head.file.delete() }
                            uiHandler.post { onPlaybackDone(head.uid) }
                            continue
                        }
                        val (rate, dataStart) = parsed
                        raf.seek(dataStart)
                        val prevRate = trackRate
                        val t = obtainTrack(rate)
                        if (t == null) {
                            runCatching { raf.close() }
                            runCatching { head.file.delete() }
                            uiHandler.post { onPlaybackDone(head.uid) }
                            continue
                        }
                        if (prevRate != rate || nextTickNs == 0L) {
                            trackFramesWritten = safePlaybackHeadPosition(t)
                            nextTickNs = System.nanoTime()
                            ticksSinceStart = 0L
                        }
                        val resampler = if (rate != 16_000 && SpeexDsp.isAvailable) {
                            SpeexDsp.nativeResamplerCreate(rate, 16_000, 5)
                        } else 0L
                        active = ActiveReader(head, gen, raf, rate, resampler)
                    }
                }

                val t = track
                val rate = trackRate
                val nowMs = SystemClock.elapsedRealtime()
                val keepWarm = t != null && rate > 0 &&
                    (active != null || breathTicksRemaining > 0 || (lastAudioMs > 0L && nowMs - lastAudioMs < KEEP_WARM_IDLE_MS))

                if (!keepWarm) {
                    // Truly idle (>25 s since last TTS): rest cheaply until next enqueue
                    synchronized(signal) { runCatching { signal.wait(30) } }
                    nextTickNs = 0L
                    continue
                }
                val activeTrack = t!!

                val chunk = rate / 100 // exact 10 ms frame (e.g. 240 samples @ 24 kHz)
                if (tickBytes.size != chunk * 2) {
                    tickBytes = ByteArray(chunk * 2)
                    tickPcm = ShortArray(chunk)
                    tickRef = ShortArray(chunk * 3 + 16)
                }

                // Pace strictly on a monotonic 10 ms grid ONCE the AudioTrack DAC has started moving.
                // On cold start (curHead == 0), Android's MODE_STREAM AudioTrack does not start playback until
                // its internal buffer reaches its start threshold (~bufferSizeInFrames), so never stall below it!
                val curHead = safePlaybackHeadPosition(activeTrack)
                if (trackFramesWritten < curHead) trackFramesWritten = curHead
                val targetCushionFrames = (rate * PACING_CUSHION_MS) / 1000L
                val bufferedInTrack = trackFramesWritten - curHead
                val dacMoving = curHead > 0L
                if (dacMoving && bufferedInTrack >= maxOf(targetCushionFrames + chunk, activeTrack.bufferSizeInFrames.toLong())) {
                    synchronized(signal) { runCatching { signal.wait(6) } }
                    continue
                }
                if (dacMoving && bufferedInTrack >= targetCushionFrames) {
                    val sleepNs = nextTickNs - System.nanoTime()
                    if (sleepNs > 1_000_000L) {
                        val sleepMs = (sleepNs / 1_000_000L).coerceAtMost(12L)
                        synchronized(signal) { runCatching { signal.wait(sleepMs) } }
                        if (stopRequested) continue
                    }
                }
                val nowNs = System.nanoTime()
                nextTickNs = if (nextTickNs == 0L || nowNs - nextTickNs > 50_000_000L) {
                    nowNs + 10_000_000L
                } else {
                    nextTickNs + 10_000_000L
                }

                // Produce exactly one 10 ms frame (speech OR breath-pause silence OR inter-turn keep-warm silence)
                tickPcm.fill(0)
                var activeResampler = 0L
                val cur = active
                if (cur != null) {
                    activeResampler = cur.resampler
                    if (generation.get() != cur.gen) {
                        closeActive(deleteFile = true)
                    } else if (!cur.eof) {
                        val n = runCatching { cur.raf.read(tickBytes) }.getOrDefault(-1)
                        if (n <= 0) {
                            cur.eof = true
                            cur.endFrame = trackFramesWritten
                        } else {
                            val samples = n / 2
                            val targetDuck = EchoReference.targetDuckGain
                            val duckAlpha = if (targetDuck < smoothDuckGain) 0.0055f else 0.00035f
                            for (i in 0 until samples) {
                                smoothDuckGain += (targetDuck - smoothDuckGain) * duckAlpha
                                val rawSample = ((tickBytes[2 * i + 1].toInt() shl 8) or (tickBytes[2 * i].toInt() and 0xFF)).toShort()
                                tickPcm[i] = (rawSample * TTS_HEADROOM_GAIN * smoothDuckGain).roundToInt()
                                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                            }
                            if (!cur.started) {
                                cur.started = true
                                val uid = cur.item.uid
                                val gen = cur.gen
                                uiHandler.post { if (generation.get() == gen) onPlaybackStart(uid) }
                            }
                            lastAudioMs = nowMs
                        }
                    } else {
                        // EOF reached: continue streaming silence until hardware DAC finishes presenting endFrame
                        val headNow = safePlaybackHeadPosition(activeTrack)
                        if (headNow >= cur.endFrame || nowMs - lastAudioMs > 500L) {
                            val uid = cur.item.uid
                            val gen = cur.gen
                            closeActive(deleteFile = true)
                            if (generation.get() == gen) {
                                uiHandler.post { onPlaybackDone(uid) }
                            }
                            if (queue.isNotEmpty()) {
                                breathTicksRemaining = (INTER_SENTENCE_PAUSE_MS / 10L).toInt()
                            }
                        }
                    }
                } else if (breathTicksRemaining > 0) {
                    breathTicksRemaining--
                    lastAudioMs = nowMs
                }

                // Write this exact 10 ms frame to AudioTrack AND push the identical 16 kHz 10 ms frame to EchoReference!
                if (activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) runCatching { activeTrack.play() }
                val w = runCatching { activeTrack.write(tickPcm, 0, chunk) }.getOrDefault(0)
                if (w > 0) {
                    trackFramesWritten += w
                    ticksSinceStart++
                    val refN = when {
                        rate == 16_000 -> {
                            tickPcm.copyInto(tickRef, 0, 0, w)
                            w
                        }
                        activeResampler != 0L -> SpeexDsp.nativeResample(activeResampler, tickPcm, w, tickRef)
                        else -> linearResampleTo16k(tickPcm, w, rate, tickRef)
                    }
                    if (refN > 0) {
                        val isSpeechFrame = cur != null && !cur.eof
                        EchoReference.push(tickRef, refN, hasAudio = isSpeechFrame)
                    }
                    updateHardwareRenderLatency(activeTrack, rate, trackFramesWritten)
                }
            }
        } catch (t: Throwable) {
            // Never let an AudioTrack / IO race on the render-clock thread kill the whole app.
            Log.e(TAG, "TTS PCM player worker stopped: ${t.message}", t)
        } finally {
            closeActive(deleteFile = true)
            // The worker owns the AudioTrack; release it here rather than from release()'s caller thread.
            runCatching { track?.release() }
            track = null
            trackRate = 0
        }
    }

    private fun linearResampleTo16k(src: ShortArray, srcLen: Int, srcRate: Int, dst: ShortArray): Int {
        val outLen = (srcLen.toLong() * 16_000L / srcRate).toInt().coerceAtMost(dst.size)
        val step = srcRate.toDouble() / 16_000.0
        for (i in 0 until outLen) {
            val pos = i * step
            val idx = pos.toInt().coerceIn(0, srcLen - 1)
            val next = (idx + 1).coerceAtMost(srcLen - 1)
            val frac = pos - idx
            dst[i] = (src[idx] * (1.0 - frac) + src[next] * frac).roundToInt().toShort()
        }
        return outLen
    }

    private fun obtainTrack(rate: Int): AudioTrack? {
        val existing = track
        if (existing != null && trackRate == rate) {
            if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) runCatching { existing.play() }
            return existing
        }
        runCatching { existing?.release() }
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = runCatching {
            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                // Compact ~60 ms buffer minimizes playback latency and keeps AEC3 echo tail tight.
                .setBufferSizeInBytes(maxOf(minBuf, rate * 60 / 1000 * 2))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            builder.build()
        }.getOrNull() ?: return null
        t.play()
        track = t
        trackRate = rate
        Log.i(TAG, "TTS PCM player AudioTrack ready (rate=$rate, buffer=${t.bufferSizeInFrames} frames, headroom=${TTS_HEADROOM_GAIN})")
        return t
    }

    /** Returns (sampleRate, dataOffset) for a 16-bit mono PCM WAV, or null. */
    private fun parseWav(raf: RandomAccessFile): Pair<Int, Long>? {
        val head = ByteArray(minOf(raf.length(), 512L).toInt())
        raf.seek(0)
        raf.readFully(head)
        if (head.size < 44) return null
        fun le32(o: Int) = (head[o].toInt() and 0xFF) or ((head[o + 1].toInt() and 0xFF) shl 8) or
            ((head[o + 2].toInt() and 0xFF) shl 16) or ((head[o + 3].toInt() and 0xFF) shl 24)
        val rate = le32(24)
        var i = 12
        while (i + 8 <= head.size) {
            val id = String(head, i, 4, Charsets.US_ASCII)
            val len = le32(i + 4)
            if (id == "data") return rate to (i + 8).toLong()
            i += 8 + len
        }
        return null
    }
}
