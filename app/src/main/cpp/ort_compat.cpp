#include <dlfcn.h>
#include <android/log.h>
#include <mutex>

struct OrtApiBase;
struct OrtStatus;
struct OrtSessionOptions;
namespace {
void * runtime() {
    static void * handle = dlopen("libpetal_onnxruntime.so", RTLD_NOW | RTLD_LOCAL);
    if (!handle) __android_log_print(ANDROID_LOG_ERROR, "PetalBench", "Full ORT load failed: %s", dlerror());
    return handle;
}
}
// Moonshine 0.1.5 imports these symbols at VERS_1.23.2. ORT's C API negotiates API 23 separately.
extern "C" const OrtApiBase * OrtGetApiBase() {
    auto handle = runtime();
    if (!handle) return nullptr;
    auto function = reinterpret_cast<const OrtApiBase * (*)()>(dlsym(handle, "OrtGetApiBase"));
    return function ? function() : nullptr;
}
extern "C" OrtStatus * OrtSessionOptionsAppendExecutionProvider_CPU(OrtSessionOptions * options, int arena) {
    auto function = reinterpret_cast<OrtStatus * (*)(OrtSessionOptions *, int)>(dlsym(runtime(), "OrtSessionOptionsAppendExecutionProvider_CPU"));
    return function(options, arena);
}
