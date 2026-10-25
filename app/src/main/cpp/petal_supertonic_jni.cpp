#include <jni.h>
#include <algorithm>
#include <atomic>
#include <memory>
#include <stdexcept>
#include <android/log.h>
#include "helper.h"

namespace {
struct Voice {
    Ort::Env env{ORT_LOGGING_LEVEL_WARNING, "PetalSupertonic"};
    OnnxModels models;
    std::unique_ptr<UnicodeProcessor> processor;
    Style style;
    std::unique_ptr<TextToSpeech> tts;
    std::atomic<bool> cancelled{false};
    explicit Voice(const std::string &root, const std::string &preset) : style(loadVoiceStyle({root + "/voice_styles/" + preset + ".json"})) {
        Ort::SessionOptions options;
        options.SetIntraOpNumThreads(4);
        options.SetInterOpNumThreads(1);
        options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
        options.AddConfigEntry("session.intra_op.allow_spinning", "0");
        models = loadOnnxAll(env, root + "/onnx", options);
        processor = loadTextProcessor(root + "/onnx");
        tts = std::make_unique<TextToSpeech>(loadCfgs(root + "/onnx"), processor.get(),
            models.dp.get(), models.text_enc.get(), models.vector_est.get(), models.vocoder.get());
    }
};
std::string bytes(JNIEnv *env, jbyteArray input) {
    std::string result(env->GetArrayLength(input), '\0');
    env->GetByteArrayRegion(input, 0, result.size(), reinterpret_cast<jbyte *>(result.data()));
    return result;
}
void fail(JNIEnv *env, const char *message) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}
}
extern "C" JNIEXPORT jlong JNICALL Java_org_petalos_assistant_voice_SupertonicTtsEngine_nativeLoad(JNIEnv *env, jobject, jbyteArray folder, jbyteArray preset) {
    try {
        const auto name = bytes(env, preset);
        if (name.empty() || name.find_first_not_of("FM0123456789") != std::string::npos) throw std::runtime_error("Invalid Supertonic voice preset");
        auto voice = std::make_unique<Voice>(bytes(env, folder), name);
        __android_log_print(ANDROID_LOG_INFO, "PetalSupertonic", "loaded model=Supertonic3 backend=CPU threads=4 preset=%s sample_rate=%d", name.c_str(), voice->tts->getSampleRate());
        return reinterpret_cast<jlong>(voice.release());
    } catch (const std::exception &e) { fail(env, e.what()); return 0; }
}
extern "C" JNIEXPORT jfloatArray JNICALL Java_org_petalos_assistant_voice_SupertonicTtsEngine_nativeSynthesize(JNIEnv *env, jobject, jlong handle, jbyteArray text, jint steps) {
    auto *voice = reinterpret_cast<Voice *>(handle);
    try {
        if (!voice) throw std::runtime_error("Voice is not loaded");
        if (steps < 4 || steps > 16) throw std::runtime_error("Invalid Supertonic steps");
        voice->cancelled.store(false);
        voice->tts->resetCancellation();
        auto memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
        const auto start = std::chrono::steady_clock::now();
        auto result = voice->tts->call(memory, bytes(env, text), "en", voice->style, steps, 1.0f);
        clearTensorBuffers();
        if (voice->cancelled.load()) throw std::runtime_error("Cancelled");
        __android_log_print(ANDROID_LOG_INFO, "PetalSupertonic", "phrase_ms=%lld steps=%d samples=%zu", static_cast<long long>(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now()-start).count()), steps, result.wav.size());
        auto samples = env->NewFloatArray(result.wav.size());
        if (samples) env->SetFloatArrayRegion(samples, 0, result.wav.size(), result.wav.data());
        return samples;
    } catch (const std::exception &e) {
        clearTensorBuffers();
        fail(env, voice && voice->cancelled.load() ? "Cancelled" : e.what()); return nullptr;
    }
}
extern "C" JNIEXPORT void JNICALL Java_org_petalos_assistant_voice_SupertonicTtsEngine_nativeStop(JNIEnv *, jobject, jlong handle) {
    if (auto *voice = reinterpret_cast<Voice *>(handle)) { voice->cancelled.store(true); voice->tts->cancel(); }
}
extern "C" JNIEXPORT void JNICALL Java_org_petalos_assistant_voice_SupertonicTtsEngine_nativeClose(JNIEnv *, jobject, jlong handle) { delete reinterpret_cast<Voice *>(handle); }
