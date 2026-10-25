#include <jni.h>
#include <cstdio>
#include "llama.h"
#include <atomic>
#include <algorithm>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>
#include <cstdlib>
#ifdef PETAL_REQUIRE_DOTPROD_I8MM
#include <sys/auxv.h>
#include <asm/hwcap.h>
#endif

struct Engine {
    llama_model * model = nullptr;
    llama_context * context = nullptr;
    std::atomic<bool> cancelled{false};
    std::vector<ggml_backend_dev_t> devices;
    ~Engine() { if (context) llama_free(context); if (model) llama_model_free(model); }
};
static void fail(JNIEnv * env, const char * message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}
static bool aborted(void * data) { return static_cast<Engine *>(data)->cancelled.load(); }
extern "C" JNIEXPORT jlong JNICALL
Java_org_petalos_assistant_NativeLlm_create(JNIEnv * env, jobject, jstring path, jint context, jint threads, jboolean accelerated, jstring libraryDir) {
    try {
#ifndef PETAL_HAS_HEXAGON
        if (accelerated) throw std::runtime_error("This APK contains the CPU runtime only");
#else
        if (accelerated) {
            const char * dir = env->GetStringUTFChars(libraryDir, nullptr);
            if (!dir) return 0;
            std::string dspPath = "/product/etc/petalassistant/cdsp;" + std::string(dir)
                    + ";/vendor/lib/rfsa/adsp;/vendor/dsp;/system/lib/rfsa/adsp;/dsp";
            env->ReleaseStringUTFChars(libraryDir, dir);
            setenv("ADSP_LIBRARY_PATH", dspPath.c_str(), 1);
        }
#endif
#ifdef PETAL_REQUIRE_DOTPROD_I8MM
        if (!(getauxval(AT_HWCAP) & HWCAP_ASIMDDP) || !(getauxval(AT_HWCAP2) & HWCAP2_I8MM))
            throw std::runtime_error("This measured device build requires ARM dotprod and i8mm. Install the portable build on this phone.");
#endif
        static std::once_flag init;
        std::call_once(init, [] { llama_backend_init(); });
        auto engine = std::make_unique<Engine>();
        const char * raw = env->GetStringUTFChars(path, nullptr);
        if (!raw) return 0;
        std::string filename(raw);
        env->ReleaseStringUTFChars(path, raw);
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = accelerated ? 99 : 0;
        if (accelerated) {
            auto device = ggml_backend_dev_by_name("HTP0");
            if (!device) throw std::runtime_error("The Hexagon NPU is unavailable. Switch back to CPU in Settings.");
            engine->devices = { device, nullptr };
            mp.devices = engine->devices.data();
        } else {
            // An explicit empty offload list keeps the optional DSP backend out
            // of CPU context allocation, including its driver/session setup.
            engine->devices = { nullptr };
            mp.devices = engine->devices.data();
        }
        engine->model = llama_model_load_from_file(filename.c_str(), mp);
        if (!engine->model) throw std::runtime_error("Model load failed");
        auto cp = llama_context_default_params();
        cp.n_ctx = context;
        cp.n_batch = 512;
        cp.n_ubatch = 128;
        cp.n_threads = threads;
        cp.n_threads_batch = threads;
        engine->context = llama_init_from_model(engine->model, cp);
        if (!engine->context) throw std::runtime_error("Context allocation failed");
        llama_set_abort_callback(engine->context, aborted, engine.get());
        return reinterpret_cast<jlong>(engine.release());
    } catch (const std::exception & e) { fail(env, e.what()); return 0; }
}
extern "C" JNIEXPORT void JNICALL
Java_org_petalos_assistant_NativeLlm_resetCancellation(JNIEnv *, jobject, jlong handle) {
    reinterpret_cast<Engine *>(handle)->cancelled.store(false);
}
extern "C" JNIEXPORT void JNICALL
Java_org_petalos_assistant_NativeLlm_cancel(JNIEnv *, jobject, jlong handle) {
    reinterpret_cast<Engine *>(handle)->cancelled.store(true);
}
extern "C" JNIEXPORT void JNICALL
Java_org_petalos_assistant_NativeLlm_destroy(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Engine *>(handle);
}
extern "C" JNIEXPORT void JNICALL
Java_org_petalos_assistant_NativeLlm_generate(JNIEnv * env, jobject, jlong handle, jbyteArray input, jint limit, jobject sink, jboolean chatPrompt, jstring grammar) {
    auto & e = *reinterpret_cast<Engine *>(handle);
    try {
        std::string text(env->GetArrayLength(input), '\0');
        env->GetByteArrayRegion(input, 0, text.size(), reinterpret_cast<jbyte *>(text.data()));
        if (env->ExceptionCheck()) return;
        // Fixed text-only Qwen3.5 template with enable_thinking=false.
        const std::string prompt = chatPrompt ? text : "<|im_start|>system\nYou are the local petalOS assistant. Keep answers concise. No tools are available in this benchmark.<|im_end|>\n<|im_start|>user\n" + text + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
        const auto * vocab = llama_model_get_vocab(e.model);
        int count = -llama_tokenize(vocab, prompt.data(), prompt.size(), nullptr, 0, true, true);
        if (count <= 0 || count + limit > static_cast<int>(llama_n_ctx(e.context))) throw std::runtime_error("Prompt exceeds context budget");
        std::vector<llama_token> tokens(count);
        if (llama_tokenize(vocab, prompt.data(), prompt.size(), tokens.data(), count, true, true) != count) throw std::runtime_error("Tokenization failed");
        llama_memory_clear(llama_get_memory(e.context), true);
        for (int offset = 0; offset < count && !e.cancelled.load(); offset += 512) {
            auto batch = llama_batch_get_one(tokens.data() + offset, std::min(512, count - offset));
            if (llama_decode(e.context, batch) != 0) throw std::runtime_error(e.cancelled ? "Cancelled" : "Prompt decode failed");
        }
        const char * grammarRaw = env->GetStringUTFChars(grammar, nullptr);
        if (!grammarRaw) return;
        std::string grammarText(grammarRaw);
        env->ReleaseStringUTFChars(grammar, grammarRaw);
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
            llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
        if (!grammarText.empty()) {
            auto constraint = llama_sampler_init_grammar(vocab, grammarText.c_str(), "root");
            if (!constraint) throw std::runtime_error("Invalid device action grammar");
            llama_sampler_chain_add(sampler.get(), constraint);
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());
        } else if (chatPrompt) {
            // Local conversation tuning: livelier than before but still bounded. Greedy is retained
            // only for the fixed benchmark, not interactive conversation.
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 256, 1.12f, 0.0f, 0.35f));
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(20));
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.9f, 1));
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_min_p(0.05f, 1));
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.7f));
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
        } else {
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());
        }
        auto cls = env->GetObjectClass(sink);
        auto callback = env->GetMethodID(cls, "onChunk", "([B)V");
        env->DeleteLocalRef(cls);
        if (!callback) return;
        std::string pending;
        auto flush = [&] {
            if (pending.empty()) return;
            auto bytes = env->NewByteArray(pending.size());
            if (!bytes) return;
            env->SetByteArrayRegion(bytes, 0, pending.size(), reinterpret_cast<const jbyte *>(pending.data()));
            if (!env->ExceptionCheck()) env->CallVoidMethod(sink, callback, bytes);
            env->DeleteLocalRef(bytes);
            pending.clear();
        };
        for (int i = 0; i < limit && !e.cancelled.load(); ++i) {
            auto token = llama_sampler_sample(sampler.get(), e.context, -1);
            if (llama_vocab_is_eog(vocab, token)) break;
            // llama_sampler_sample() already accepts the token into this chain.
            std::vector<char> piece(256);
            int n = llama_token_to_piece(vocab, token, piece.data(), piece.size(), 0, false);
            if (n < 0) { piece.resize(-n); n = llama_token_to_piece(vocab, token, piece.data(), piece.size(), 0, false); }
            if (n < 0) throw std::runtime_error("Token conversion failed");
            pending.append(piece.data(), n);
            // Send the first token immediately, then coarse batches. Bytes may split UTF-8 code points.
            if (i == 0 || i % 8 == 0) flush();
            if (env->ExceptionCheck()) return;
            if (i + 1 < limit && llama_decode(e.context, llama_batch_get_one(&token, 1)) != 0) throw std::runtime_error(e.cancelled ? "Cancelled" : "Decode failed");
        }
        flush();
        if (e.cancelled.load() && !env->ExceptionCheck()) throw std::runtime_error("Cancelled");
    } catch (const std::exception & ex) { if (!env->ExceptionCheck()) fail(env, ex.what()); }
}

extern "C" JNIEXPORT void JNICALL
Java_org_petalos_assistant_NativeLlm_redirectDiagnostics(JNIEnv * env, jobject, jstring path) {
    const char * name = env->GetStringUTFChars(path, nullptr);
    if (!name) return;
    auto * result = freopen(name, "a", stderr);
    env->ReleaseStringUTFChars(path, name);
    if (!result) fail(env, "Cannot open native diagnostics");
}
