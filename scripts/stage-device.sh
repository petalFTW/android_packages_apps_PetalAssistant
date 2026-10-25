#!/usr/bin/env bash
set -euo pipefail
: "${1:?usage: stage-device.sh SERIAL MODEL_GGUF}"
: "${2:?usage: stage-device.sh SERIAL MODEL_GGUF}"
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
expected=00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4
[[ $(sha256sum "$2" | cut -d ' ' -f 1) == "$expected" ]] || { echo 'Model checksum mismatch' >&2; exit 1; }
adb -s "$1" install -r "$root/app/build/outputs/apk/debug/app-debug.apk"
adb -s "$1" shell mkdir -p /data/local/tmp/petal-ai
adb -s "$1" push "$root/build/native/bin/llama-bench" "$root/build/native/bin/llama-cli" /data/local/tmp/petal-ai/
adb -s "$1" push "$2" /data/local/tmp/petal-ai/Qwen3.5-4B-Q4_K_M.gguf
adb -s "$1" shell 'chmod +x /data/local/tmp/petal-ai/llama-bench /data/local/tmp/petal-ai/llama-cli'
adb -s "$1" shell 'run-as org.petalos.assistant mkdir -p files; cat /data/local/tmp/petal-ai/Qwen3.5-4B-Q4_K_M.gguf | run-as org.petalos.assistant sh -c "cat > files/model.gguf.part && mv files/model.gguf.part files/model.gguf"'
adb -s "$1" shell run-as org.petalos.assistant sha256sum files/model.gguf
