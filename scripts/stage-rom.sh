#!/bin/bash
set -euo pipefail
module_root="$(cd "$(dirname "$0")/.." && pwd)"
apk_path="${1:?Pass a release APK}"
sdk_root="${ANDROID_SDK_ROOT:-/home/rab1d/Android/Sdk}"
aapt="$sdk_root/build-tools/36.0.0/aapt2"
badging="$("$aapt" dump badging "$apk_path")"
if [[ "$badging" == *application-debuggable* ]]; then
    printf '%s\n' 'Refusing to stage a debuggable APK for the ROM.' >&2
    exit 1
fi
mkdir -p "$module_root/prebuilt"
cp "$apk_path" "$module_root/prebuilt/PetalAssistant.apk"
# FastRPC loads the CDSP binary as a filesystem path; it cannot read the
# embedded APK entry even when Android's native loader can load the ARM libs.
if ! unzip -p "$apk_path" 'lib/arm64-v8a/libggml-htp-v81.so' > "$module_root/prebuilt/libggml-htp-v81.so"; then
    rm -f "$module_root/prebuilt/libggml-htp-v81.so"
fi
cp "$module_root/integration/Android.bp.template" "$module_root/Android.bp"
# Only declare PetalAssistantHtPDsp when the CDSP lib was actually staged,
# otherwise Soong fails on the missing prebuilt source.
if [[ -f "$module_root/prebuilt/libggml-htp-v81.so" ]]; then
    cat "$module_root/integration/Android.bp.htpdsp" >> "$module_root/Android.bp"
fi
printf '%s\n' 'Staged PetalAssistant for signing by the ROM build. Models are downloaded separately.'
