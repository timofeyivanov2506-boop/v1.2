#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
dest=app/src/main/assets/yamnet.tflite
mkdir -p "$(dirname "$dest")"
valid_tflite() {
  [[ -s "$1" ]] && [[ "$(dd if="$1" bs=1 skip=4 count=4 status=none)" == TFL3 ]]
}
if valid_tflite "$dest"; then exit 0; fi
tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
curl --fail --location --retry 3 --retry-delay 2 --connect-timeout 20 --max-time 150 \
  'https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/audio_classification/android/lite-model_yamnet_classification_tflite_1.tflite' \
  -o "$tmp"
valid_tflite "$tmp" || { echo 'YAMNet is not a TFLite flatbuffer' >&2; exit 1; }
install -m 0644 "$tmp" "$dest"
