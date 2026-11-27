#!/usr/bin/env bash
# For developers: downloads the models from their official sources straight into the app's assets,
# to build a "complete" APK (with the models inside, no pack to import).
#
#   ./scripts/download-models.sh                       -> app/src/main/assets
#   ./scripts/download-models.sh app/src/personale/assets
set -euo pipefail

DEST="${1:-app/src/main/assets}"
BASE="https://github.com/k2-fsa/sherpa-onnx/releases/download"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$DEST/parakeet"

curl -L --fail -o "$WORK/parakeet.tar.bz2" "$BASE/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2"
tar -xjf "$WORK/parakeet.tar.bz2" -C "$WORK"
SRC="$WORK/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8"
cp "$SRC"/encoder*.onnx "$SRC"/decoder*.onnx "$SRC"/joiner*.onnx "$SRC"/tokens.txt "$DEST/parakeet/"
curl -L --fail -o "$DEST/gtcrn_simple.onnx" "$BASE/speech-enhancement-models/gtcrn_simple.onnx"
curl -L --fail -o "$DEST/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx" \
  "$BASE/speaker-recongition-models/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
echo "Models in $DEST. The sherpa-onnx .aar goes in app/libs (from $BASE, file sherpa-onnx-<version>.aar)."
