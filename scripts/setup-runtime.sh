#!/usr/bin/env bash
set -euo pipefail
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
commit=95887577ab5fead779581a7030a83c7752ff3234
source_dir="$root/third_party/llama.cpp"
if [[ ! -d "$source_dir/.git" ]]; then
    mkdir -p "$root/third_party"
    git init "$source_dir"
    git -C "$source_dir" remote add origin https://github.com/ggml-org/llama.cpp.git
    git -C "$source_dir" fetch --depth 1 origin "$commit"
    git -C "$source_dir" checkout --detach FETCH_HEAD
fi
[[ $(git -C "$source_dir" rev-parse HEAD) == "$commit" ]] || { echo 'Unexpected runtime revision' >&2; exit 1; }
