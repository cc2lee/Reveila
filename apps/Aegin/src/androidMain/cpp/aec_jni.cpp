// JNI bridge to SpeexDSP: acoustic echo cancellation (MDF + residual echo suppression) and resampling.
#include <jni.h>
#include <cstdint>
#include <android/log.h>
#include "speex/speex_echo.h"
#include "speex/speex_preprocess.h"
#include "speex/speex_resampler.h"

#define LOG_TAG "AeginAec"

namespace {
struct AecState {
    SpeexEchoState* echo = nullptr;
    SpeexPreprocessState* pre = nullptr;
    int frameSize = 0;
};
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_reveila_aegin_voice_SpeexDsp_nativeEchoCreate(JNIEnv*, jobject, jint frameSize, jint filterLength, jint sampleRate) {
    auto* s = new AecState();
    s->frameSize = frameSize;
    s->echo = speex_echo_state_init(frameSize, filterLength);
    if (!s->echo) {
        delete s;
        return 0;
    }
    int rate = sampleRate;
    speex_echo_ctl(s->echo, SPEEX_ECHO_SET_SAMPLING_RATE, &rate);
    s->pre = speex_preprocess_state_init(frameSize, sampleRate);
    if (s->pre) {
        speex_preprocess_ctl(s->pre, SPEEX_PREPROCESS_SET_ECHO_STATE, s->echo);
        int off = 0;
        int on = 1;
        speex_preprocess_ctl(s->pre, SPEEX_PREPROCESS_SET_AGC, &off);
        speex_preprocess_ctl(s->pre, SPEEX_PREPROCESS_SET_DENOISE, &on);
        int noiseSuppress = -20;
        speex_preprocess_ctl(s->pre, SPEEX_PREPROCESS_SET_NOISE_SUPPRESS, &noiseSuppress);
        int echoSuppress = -45;        // residual echo attenuation when only far end (Aegin) is talking
        int echoSuppressActive = -20;  // gentler during double talk so the user's voice survives
        speex_preprocess_ctl(s->pre, SPEEX_PREPROCESS_SET_ECHO_SUPPRESS, &echoSuppress);
        speex_preprocess_ctl(s->pre, SPEEX_PREPROCESS_SET_ECHO_SUPPRESS_ACTIVE, &echoSuppressActive);
    }
    __android_log_print(ANDROID_LOG_INFO, LOG_TAG, "AEC created frame=%d tail=%d rate=%d", frameSize, filterLength, sampleRate);
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT void JNICALL
Java_com_reveila_aegin_voice_SpeexDsp_nativeEchoProcess(JNIEnv* env, jobject, jlong handle, jshortArray mic, jshortArray ref, jshortArray out, jboolean residualSuppression) {
    auto* s = reinterpret_cast<AecState*>(handle);
    if (!s || !s->echo) return;
    jshort* m = env->GetShortArrayElements(mic, nullptr);
    jshort* r = env->GetShortArrayElements(ref, nullptr);
    jshort* o = env->GetShortArrayElements(out, nullptr);
    speex_echo_cancellation(s->echo, reinterpret_cast<spx_int16_t*>(m), reinterpret_cast<spx_int16_t*>(r), reinterpret_cast<spx_int16_t*>(o));
    if (residualSuppression && s->pre) {
        speex_preprocess_run(s->pre, reinterpret_cast<spx_int16_t*>(o));
    }
    env->ReleaseShortArrayElements(mic, m, JNI_ABORT);
    env->ReleaseShortArrayElements(ref, r, JNI_ABORT);
    env->ReleaseShortArrayElements(out, o, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_reveila_aegin_voice_SpeexDsp_nativeEchoReset(JNIEnv*, jobject, jlong handle) {
    auto* s = reinterpret_cast<AecState*>(handle);
    if (s && s->echo) speex_echo_state_reset(s->echo);
}

extern "C" JNIEXPORT void JNICALL
Java_com_reveila_aegin_voice_SpeexDsp_nativeEchoDestroy(JNIEnv*, jobject, jlong handle) {
    auto* s = reinterpret_cast<AecState*>(handle);
    if (!s) return;
    if (s->pre) speex_preprocess_state_destroy(s->pre);
    if (s->echo) speex_echo_state_destroy(s->echo);
    delete s;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_reveila_aegin_voice_SpeexDsp_nativeResamplerCreate(JNIEnv*, jobject, jint inRate, jint outRate, jint quality) {
    int err = 0;
    SpeexResamplerState* st = speex_resampler_init(1, static_cast<spx_uint32_t>(inRate), static_cast<spx_uint32_t>(outRate), quality, &err);
    if (!st || err != RESAMPLER_ERR_SUCCESS) return 0;
    speex_resampler_skip_zeros(st);
    return reinterpret_cast<jlong>(st);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_reveila_aegin_voice_SpeexDsp_nativeResample(JNIEnv* env, jobject, jlong handle, jshortArray input, jint inLen, jshortArray output) {
    auto* st = reinterpret_cast<SpeexResamplerState*>(handle);
    if (!st) return 0;
    jshort* in = env->GetShortArrayElements(input, nullptr);
    jshort* out = env->GetShortArrayElements(output, nullptr);
    spx_uint32_t inCount = static_cast<spx_uint32_t>(inLen);
    spx_uint32_t outCount = static_cast<spx_uint32_t>(env->GetArrayLength(output));
    speex_resampler_process_int(st, 0, reinterpret_cast<spx_int16_t*>(in), &inCount, reinterpret_cast<spx_int16_t*>(out), &outCount);
    env->ReleaseShortArrayElements(input, in, JNI_ABORT);
    env->ReleaseShortArrayElements(output, out, 0);
    return static_cast<jint>(outCount);
}

extern "C" JNIEXPORT void JNICALL
Java_com_reveila_aegin_voice_SpeexDsp_nativeResamplerDestroy(JNIEnv*, jobject, jlong handle) {
    auto* st = reinterpret_cast<SpeexResamplerState*>(handle);
    if (st) speex_resampler_destroy(st);
}
