#!/usr/bin/env bash
# Voice, music, film: writes build/pocketdev-en.mp4. Needs the pictures of shots.sh.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p build/audio build/model
cd build
python=${PYTHON:-python3}
load() { [ -f "model/$1" ] || curl -fsSL -o "model/$1" "https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0/$2"; echo "$3  model/$1" | sha256sum -c -; }
load kokoro.onnx kokoro-v1.0.onnx 7d5df8ecf7d4b1878015a32686053fd0eebe2bc377234608764cc0ef3636a6c5
load voices.bin voices-v1.0.bin bca610b8308e8d99f32e6fe4197e7ec01679264efed0cac9140fe9c29f1fbf7d
"$python" ../voice.py
parts=()
for i in 0 1 2; do node ../film.js part $i 3 30 & parts+=($!); done
for part in "${parts[@]}"; do wait "$part"; done
"$python" ../music.py
printf 'file part%s.mp4\n' 0 1 2 > parts.txt
ffmpeg -loglevel error -y -f concat -i parts.txt -i audio/mix.wav -c:v libx264 -profile:v high -preset medium -crf 20 -pix_fmt yuv420p \
  -c:a aac -b:a 160k -af loudnorm=I=-16:TP=-1.5 -ar 48000 -shortest -movflags +faststart pocketdev-en.mp4
