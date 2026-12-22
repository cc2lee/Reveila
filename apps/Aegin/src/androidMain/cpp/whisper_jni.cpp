#include <jni.h>
#include <android/log.h>
#include <mutex>
#include <string>
#include <vector>
#include "whisper.h"

#define WLOG_TAG "WhisperJni"
#define WLOGI(...) __android_log_print(ANDROID_LOG_INFO, WLOG_TAG, __VA_ARGS__)
#define WLOGE(...) __android_log_print(ANDROID_LOG_ERROR, WLOG_TAG, __VA_ARGS__)

namespace {
std::mutex g_whisper_mutex;
whisper_context * g_whisper_ctx = nullptr;
std::string g_loaded_model_path;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_reveila_aegin_voice_WhisperJniBridge_nativeLoadModel(
        JNIEnv * env,
        jobject /* thiz */,
        jstring jModelPath) {
    if (!jModelPath) return JNI_FALSE;
    const char * rawPath = env->GetStringUTFChars(jModelPath, nullptr);
    if (!rawPath) return JNI_FALSE;
    std::string modelPath(rawPath);
    env->ReleaseStringUTFChars(jModelPath, rawPath);

    std::lock_guard<std::mutex> lock(g_whisper_mutex);
    if (g_whisper_ctx != nullptr && g_loaded_model_path == modelPath) {
        return JNI_TRUE;
    }
    if (g_whisper_ctx != nullptr) {
        whisper_free(g_whisper_ctx);
        g_whisper_ctx = nullptr;
        g_loaded_model_path.clear();
    }

    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    g_whisper_ctx = whisper_init_from_file_with_params(modelPath.c_str(), cparams);
    if (g_whisper_ctx == nullptr) {
        WLOGE("Failed to initialize whisper model from %s", modelPath.c_str());
        return JNI_FALSE;
    }
    g_loaded_model_path = modelPath;
    WLOGI("Loaded whisper model: %s", modelPath.c_str());
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_reveila_aegin_voice_WhisperJniBridge_nativeIsLoaded(
        JNIEnv * /* env */,
        jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_whisper_mutex);
    return g_whisper_ctx != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_reveila_aegin_voice_WhisperJniBridge_nativeReleaseModel(
        JNIEnv * /* env */,
        jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_whisper_mutex);
    if (g_whisper_ctx != nullptr) {
        whisper_free(g_whisper_ctx);
        g_whisper_ctx = nullptr;
        g_loaded_model_path.clear();
        WLOGI("Released whisper model.");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_reveila_aegin_voice_WhisperJniBridge_nativeTranscribePcm(
        JNIEnv * env,
        jobject /* thiz */,
        jfloatArray jSamples,
        jint numThreads,
        jstring jInitialPrompt,
        jstring jLanguage) {
    if (!jSamples) return env->NewStringUTF("");
    jsize len = env->GetArrayLength(jSamples);
    if (len <= 0) return env->NewStringUTF("");

    std::vector<float> pcm(static_cast<size_t>(len));
    env->GetFloatArrayRegion(jSamples, 0, len, pcm.data());

    std::lock_guard<std::mutex> lock(g_whisper_mutex);
    if (g_whisper_ctx == nullptr) {
        WLOGE("Transcribe called before whisper model was loaded.");
        return env->NewStringUTF("");
    }

    whisper_full_params wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wparams.n_threads        = numThreads > 0 ? numThreads : 4;
    wparams.print_realtime   = false;
    wparams.print_progress   = false;
    wparams.print_timestamps = false;
    wparams.print_special    = false;
    wparams.translate        = false;
    std::string langStr = "en";
    if (jLanguage != nullptr) {
        const char * langChars = env->GetStringUTFChars(jLanguage, nullptr);
        if (langChars != nullptr) {
            if (langChars[0] != '\0') langStr = langChars;
            env->ReleaseStringUTFChars(jLanguage, langChars);
        }
    }
    wparams.language         = langStr.c_str();
    wparams.no_context       = true;
    wparams.single_segment   = false;
    wparams.suppress_blank   = true;

    // Vocabulary bias: an initial prompt that spells proper nouns (e.g. "Aegin", "Reveila") makes the decoder
    // prefer those spellings. The std::string must outlive whisper_full().
    std::string initialPrompt;
    if (jInitialPrompt != nullptr) {
        const char * chars = env->GetStringUTFChars(jInitialPrompt, nullptr);
        if (chars != nullptr) {
            initialPrompt = chars;
            env->ReleaseStringUTFChars(jInitialPrompt, chars);
        }
    }
    if (!initialPrompt.empty()) {
        wparams.initial_prompt = initialPrompt.c_str();
    }

    int rc = whisper_full(g_whisper_ctx, wparams, pcm.data(), static_cast<int>(pcm.size()));
    if (rc != 0) {
        WLOGE("whisper_full failed with code %d", rc);
        return env->NewStringUTF("");
    }

    std::string out;
    const int nSegments = whisper_full_n_segments(g_whisper_ctx);
    for (int i = 0; i < nSegments; ++i) {
        const char * seg = whisper_full_get_segment_text(g_whisper_ctx, i);
        if (seg != nullptr) {
            out += seg;
        }
    }
    return env->NewStringUTF(out.c_str());
}
