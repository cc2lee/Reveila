package com.reveila.aegin.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.speech.tts.TextToSpeech
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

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
 * Acoustic echo canceller for 16 kHz mono frames of [FRAME] samples. The echo tail covers the loudspeaker →
 * microphone path plus Android output/input buffering. Not thread-safe; use from the capture thread.
 */
internal class SpeexEchoCanceller {
    companion object {
        const val FRAME = 320 // 20 ms @ 16 kHz
        const val TAIL = 8000 // 500 ms
    }

    private var handle = SpeexDsp.nativeEchoCreate(FRAME, TAIL, 16_000)
    val isValid: Boolean get() = handle != 0L

    fun process(mic: ShortArray, ref: ShortArray, out: ShortArray, residualSuppression: Boolean = true) {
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
 * Thread-safe FIFO of the 16 kHz far-end (loudspeaker) signal, pushed by [TtsPcmPlayer] as audio is written to the
 * AudioTrack and popped frame-by-frame by the capture thread in lockstep with microphone frames.
 */
internal object EchoReference {
    private const val CAPACITY = 16_000 * 2
    private val buf = ShortArray(CAPACITY)
    private var head = 0 // next read
    private var size = 0
    private val lock = Any()
    @Volatile var lastPushMs = 0L
        private set

    fun push(samples: ShortArray, n: Int) {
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
        lastPushMs = android.os.SystemClock.elapsedRealtime()
    }

    /** Fills [out] with the next frame of reference audio (zeros when the loudspeaker is idle). */
    fun pop(out: ShortArray) {
        synchronized(lock) {
            for (i in out.indices) {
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

    /** Keeps only the newest [maxSamples] (bounds the reference lead to the expected playback latency). */
    fun trimTo(maxSamples: Int) {
        synchronized(lock) {
            while (size > maxSamples) {
                head = (head + 1) % CAPACITY
                size--
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            head = 0
            size = 0
        }
    }

    val isActive: Boolean get() = android.os.SystemClock.elapsedRealtime() - lastPushMs < 600L
}

/**
 * Plays TTS through our own [AudioTrack] instead of letting the TTS engine play it, so the exact far-end signal is
 * available to the echo canceller. Each utterance is synthesized to a WAV file (pipelined, in order), then streamed
 * to the AudioTrack in 20 ms chunks while a 16 kHz copy is pushed to [EchoReference].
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
    }

    private class Item(val uid: String, val file: File) {
        @Volatile var ready = false
        @Volatile var failed = false
    }

    private val queue = LinkedBlockingDeque<Item>()
    private val generation = AtomicLong(0L)
    private val running = AtomicBoolean(false)
    @Volatile private var track: AudioTrack? = null
    private var worker: Thread? = null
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
        val pending = queue.toList()
        queue.clear()
        pending.forEach { runCatching { it.file.delete() } }
        track?.let { t -> runCatching { t.pause(); t.flush() } }
        EchoReference.clear()
        notifyWorker()
    }

    fun release() {
        stopAll()
        running.set(false)
        notifyWorker()
    }

    private fun notifyWorker() = synchronized(signal) { signal.notifyAll() }

    private fun ensureWorker() {
        if (running.get() && worker?.isAlive == true) return
        running.set(true)
        worker = thread(name = "aegin-tts-pcm-player", isDaemon = true) { loop() }
    }

    private fun loop() {
        while (running.get()) {
            val head = queue.peekFirst()
            if (head == null || (!head.ready && !head.failed)) {
                synchronized(signal) { runCatching { signal.wait(50) } }
                continue
            }
            queue.pollFirst()
            val gen = generation.get()
            if (head.failed) {
                Log.w(TAG, "TTS synthesis failed for ${head.uid}")
                uiHandler.post { onPlaybackDone(head.uid) }
                continue
            }
            play(head, gen)
            runCatching { head.file.delete() }
            if (generation.get() == gen) uiHandler.post { onPlaybackDone(head.uid) }
        }
    }

    private fun play(item: Item, gen: Long) {
        val raf = runCatching { RandomAccessFile(item.file, "r") }.getOrNull() ?: return
        try {
            val (rate, dataStart) = parseWav(raf) ?: return
            raf.seek(dataStart)
            val t = obtainTrack(rate) ?: return
            val resampler = if (rate != 16_000) SpeexDsp.nativeResamplerCreate(rate, 16_000, 5) else 0L
            val chunk = rate / 50 // 20 ms
            val bytes = ByteArray(chunk * 2)
            val pcm = ShortArray(chunk)
            val ref = ShortArray(chunk * 3 + 16)
            var started = false
            val headStart = t.playbackHeadPosition.toLong()
            var framesWritten = 0L
            // 16 kHz reference awaiting playback; released to EchoReference only as the AudioTrack actually plays it,
            // so the echo canceller's reference never runs ahead of the real loudspeaker output.
            val pendingRef = ShortArray(16_000 * 4)
            var pendingLen = 0
            var refReleased = 0L
            var refProduced = 0L
            fun releasePlayedReference() {
                val played = (t.playbackHeadPosition.toLong() - headStart).coerceAtLeast(0L)
                val due = (played * 16_000L / rate).coerceAtMost(refProduced) - refReleased
                if (due <= 0 || pendingLen == 0) return
                val n = minOf(due.toInt(), pendingLen)
                EchoReference.push(pendingRef, n)
                pendingRef.copyInto(pendingRef, 0, n, pendingLen)
                pendingLen -= n
                refReleased += n
            }
            try {
                while (running.get() && generation.get() == gen) {
                    val n = raf.read(bytes)
                    if (n <= 0) break
                    val samples = n / 2
                    for (i in 0 until samples) {
                        pcm[i] = ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xFF)).toShort()
                    }
                    if (!started) {
                        started = true
                        uiHandler.post { if (generation.get() == gen) onPlaybackStart(item.uid) }
                    }
                    val refN = if (resampler != 0L) SpeexDsp.nativeResample(resampler, pcm, samples, ref) else {
                        pcm.copyInto(ref, 0, 0, samples)
                        samples
                    }
                    if (pendingLen + refN <= pendingRef.size) {
                        ref.copyInto(pendingRef, pendingLen, 0, refN)
                        pendingLen += refN
                        refProduced += refN
                    }
                    var off = 0
                    while (off < samples && generation.get() == gen) {
                        val w = t.write(pcm, off, samples - off)
                        if (w <= 0) break
                        off += w
                        releasePlayedReference()
                    }
                    framesWritten += off
                }
                if (generation.get() == gen) waitForDrain(t, gen, headStart + framesWritten) { releasePlayedReference() }
            } finally {
                if (resampler != 0L) SpeexDsp.nativeResamplerDestroy(resampler)
            }
        } catch (e: Exception) {
            Log.w(TAG, "TTS PCM playback error: ${e.message}")
        } finally {
            runCatching { raf.close() }
        }
    }

    private fun waitForDrain(t: AudioTrack, gen: Long, targetFrames: Long, onTick: () -> Unit) {
        // Wait until the queued audio has actually been played before reporting the utterance as done.
        val deadline = android.os.SystemClock.elapsedRealtime() + 2000L
        while (generation.get() == gen && android.os.SystemClock.elapsedRealtime() < deadline) {
            onTick()
            if (t.playbackHeadPosition.toLong() >= targetFrames) break
            Thread.sleep(10)
        }
        onTick()
    }

    private var trackRate = 0

    private fun obtainTrack(rate: Int): AudioTrack? {
        val existing = track
        if (existing != null && trackRate == rate) {
            if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) runCatching { existing.play() }
            return existing
        }
        runCatching { existing?.release() }
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = runCatching {
            AudioTrack.Builder()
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
                .setBufferSizeInBytes(maxOf(minBuf, rate / 10 * 2)) // ~100 ms
                .build()
        }.getOrNull() ?: return null
        t.play()
        track = t
        trackRate = rate
        Log.i(TAG, "TTS PCM player AudioTrack ready (rate=$rate, buffer=${t.bufferSizeInFrames} frames)")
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
