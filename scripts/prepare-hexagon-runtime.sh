#!/usr/bin/env bash
set -euo pipefail
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
source_dir="$root/third_party/llama.cpp"
build_dir="${PETAL_HEXAGON_BUILD_DIR:-$root/native-runtime/build}"
image=ghcr.io/snapdragon-toolchain/arm64-android@sha256:91714433626f0d94a926538a1e46ec43756c5b8e3262b91b95df1e812940aed1
[[ $(git -C "$source_dir" rev-parse HEAD) == 95887577ab5fead779581a7030a83c7752ff3234 ]] || { echo 'Unexpected llama.cpp revision' >&2; exit 1; }
mkdir -p "$build_dir" "$root/native-runtime/arm64-v8a"
docker run --rm --user "$(id -u):$(id -g)" -v "$source_dir:/source:ro" -v "$build_dir:/build" "$image" bash -c '
cmake -G Ninja -S /source -B /build \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DCMAKE_BUILD_TYPE=Release \
  -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+i8mm -DGGML_OPENMP=OFF \
  -DGGML_HEXAGON=ON -DGGML_OPENCL=OFF -DHEXAGON_SDK_ROOT="$HEXAGON_SDK_ROOT" \
  -DHEXAGON_TOOLS_ROOT="$HEXAGON_TOOLS_ROOT" -DPREBUILT_LIB_DIR=android_aarch64 \
  -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_BUILD_EXAMPLES=OFF
cmake --build /build --target llama ggml htp-v81 -j6
'
for lib in llama ggml ggml-base ggml-cpu ggml-hexagon; do
  cp "$build_dir/bin/lib$lib.so" "$root/native-runtime/arm64-v8a/"
done
cp "$build_dir/ggml/src/ggml-hexagon/libggml-htp-v81.so" "$root/native-runtime/arm64-v8a/"
sha256sum "$root/native-runtime/arm64-v8a/"*.so > "$root/native-runtime/SHA256SUMS"
echo 'Prepared v81 experimental runtime; build with -PpetalHexagon=true. CPU is selected by default.'
