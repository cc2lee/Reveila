package cn.enaium.webrtc.aec3

/**
 * Direct JNI bridge into `libwebrtc_aec3_jni.so` (WebRTC AEC3, BSD-3-Clause).
 * Compiled directly with the project's Kotlin 2.1 toolchain to avoid Kotlin 2.4 metadata incompatibility.
 */
object Jni {
    val isAvailable: Boolean = try {
        System.loadLibrary("webrtc_aec3_jni")
        true
    } catch (_: Throwable) {
        false
    }

    external fun configCreateDefault(): Long
    external fun configDestroy(ptr: Long)
    external fun configSetDelayDefaultDelay(ptr: Long, delay: Int)
    external fun configSetFilterInitialStateSeconds(ptr: Long, seconds: Float)
    external fun configSetFilterConservativeInitialPhase(ptr: Long, conservative: Boolean)
    external fun configValidate(ptr: Long): Boolean
    external fun configToJson(ptr: Long): String
    external fun configFromJson(json: String): Long

    external fun environmentCreate(): Long
    external fun environmentDestroy(ptr: Long)

    external fun factoryCreate(): Long
    external fun factoryCreateWithConfig(configPtr: Long): Long
    external fun factoryDestroy(ptr: Long)

    external fun echoControlCreate(
        factoryPtr: Long,
        envPtr: Long,
        sampleRateHz: Int,
        numRenderChannels: Int,
        numCaptureChannels: Int
    ): Long
    external fun echoControlDestroy(ptr: Long)
    external fun echoControlAnalyzeRender(ptr: Long, renderBufferPtr: Long)
    external fun echoControlAnalyzeCapture(ptr: Long, captureBufferPtr: Long)
    external fun echoControlProcessCapture(ptr: Long, captureBufferPtr: Long, levelChange: Boolean)
    external fun echoControlGetMetrics(ptr: Long): DoubleArray
    external fun echoControlSetAudioBufferDelay(ptr: Long, delayMs: Int)

    external fun audioBufferCreate(sampleRateHz: Int, numChannels: Int): Long
    external fun audioBufferDestroy(ptr: Long)
    external fun audioBufferWriteChannel(ptr: Long, channel: Int, data: FloatArray)
    external fun audioBufferReadChannel(ptr: Long, channel: Int): FloatArray
    external fun audioBufferNumChannels(ptr: Long): Int
    external fun audioBufferSamplesPerChannel(ptr: Long): Int
    external fun version(): String
}
