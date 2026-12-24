#!/bin/sh
# Copies the parts of llama.cpp that PocketDev builds from a checkout of the wanted commit, without changing them.
# Usage: scripts/update-llama.sh <llama.cpp checkout>
set -eu
from=$(cd "$1" && pwd)
to=$(cd "$(dirname "$0")/.." && pwd)/app/src/main/cpp/llama
if [ -e "$to" ] && [ ! -f "$to/COMMIT" ]; then echo "$to is not a copy of llama.cpp" >&2; exit 1; fi
rm -rf "$to"
mkdir -p "$to"
cd "$from"
git archive HEAD LICENSE include src ggml/include ggml/src/ggml-cpu $(git ls-files ggml/src | grep -E '^ggml/src/[^/]+$') | tar xf - -C "$to"
cd "$to/ggml/src/ggml-cpu"
rm -rf cmake kleidiai spacemit arch/loongarch arch/powerpc arch/riscv arch/s390 arch/wasm
cd "$to/ggml/include"
for header in *; do
  case "$header" in ggml.h|ggml-alloc.h|ggml-backend.h|ggml-cpp.h|ggml-cpu.h|ggml-opt.h|gguf.h) ;; *) rm "$header" ;; esac
done
git -C "$from" rev-parse HEAD > "$to/COMMIT"
