#include <jni.h>
#include <atomic>
#include <memory>
#include <stdexcept>
#include "chatterbox/chatterbox.hpp"

struct Voice {
    std::atomic<bool> cancelled{false};
    chatterbox::ChatterboxTurboTTS model;
    explicit Voice(const std::string &root, const std::string &reference)
        : model(chatterbox::ChatterboxTurboTTS::from_local(root)) { model.prepare_conditionals(reference); }
};
static std::string string(JNIEnv *env, jstring value) {
    const char *chars = env->GetStringUTFChars(value, nullptr);
    std::string result(chars); env->ReleaseStringUTFChars(value, chars); return result;
}
static void fail(JNIEnv *env, const std::exception &e) { env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what()); }
extern "C" JNIEXPORT jlong JNICALL Java_org_petalos_assistant_voice_NativeChatterbox_create(JNIEnv *env, jobject, jstring root, jstring reference) {
    try { return reinterpret_cast<jlong>(new Voice(string(env, root), string(env, reference))); }
    catch (const std::exception &e) { fail(env, e); return 0; }
}
extern "C" JNIEXPORT jfloatArray JNICALL Java_org_petalos_assistant_voice_NativeChatterbox_generate(JNIEnv *env, jobject, jlong handle, jstring text) {
    try {
        auto *voice = reinterpret_cast<Voice *>(handle);
        if (!voice) throw std::runtime_error("Voice is not loaded");
        voice->cancelled.store(false);
        auto options = chatterbox::ChatterboxTurboTTS::default_generation_options();
        options.max_new_tokens = 400;
        options.is_cancelled = [voice] { return voice->cancelled.load(); };
        auto audio = voice->model.generate(string(env, text), options);
        if (voice->cancelled.load()) throw std::runtime_error("Speech cancelled");
        auto result = env->NewFloatArray(static_cast<jsize>(audio.samples.size()));
        if (result) env->SetFloatArrayRegion(result, 0, static_cast<jsize>(audio.samples.size()), audio.samples.data());
        return result;
    } catch (const std::exception &e) { fail(env, e); return nullptr; }
}
extern "C" JNIEXPORT void JNICALL Java_org_petalos_assistant_voice_NativeChatterbox_stop(JNIEnv *, jobject, jlong handle) {
    if (handle) reinterpret_cast<Voice *>(handle)->cancelled.store(true);
}
extern "C" JNIEXPORT void JNICALL Java_org_petalos_assistant_voice_NativeChatterbox_destroy(JNIEnv *, jobject, jlong handle) { delete reinterpret_cast<Voice *>(handle); }
