#!/usr/bin/env bash
# Builds the model pack for Cera (cera-models-vN.zip), to upload to its own release on GitHub (tag models-vN, not marked as latest).
# Everything comes from the official sherpa-onnx releases; the pack also contains the licenses.
#
#   ./scripts/make-model-pack.sh            -> cera-models-v1.zip
#   ./scripts/make-model-pack.sh 2          -> cera-models-v2.zip
#
# Needs: curl, tar (with bzip2), zip, sha256sum.
set -euo pipefail

VERSION="${1:-1}"
BASE="https://github.com/k2-fsa/sherpa-onnx/releases/download"
WORK="$(mktemp -d)"
OUT="$PWD/cera-models-v$VERSION.zip"
trap 'rm -rf "$WORK"' EXIT

echo "Downloading Parakeet TDT 0.6B v3 (int8, ~490 MB)..."
curl -L --fail -o "$WORK/parakeet.tar.bz2" "$BASE/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2"
tar -xjf "$WORK/parakeet.tar.bz2" -C "$WORK"
mkdir -p "$WORK/pack/parakeet" "$WORK/pack/licenses"
SRC="$WORK/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8"
cp "$SRC"/encoder*.onnx "$SRC"/decoder*.onnx "$SRC"/joiner*.onnx "$SRC"/tokens.txt "$WORK/pack/parakeet/"

echo "Downloading the noise reduction model (GTCRN)..."
curl -L --fail -o "$WORK/pack/gtcrn_simple.onnx" "$BASE/speech-enhancement-models/gtcrn_simple.onnx"

echo "Downloading the speakers model (3D-Speaker CAM++)..."
curl -L --fail -o "$WORK/pack/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx" \
  "$BASE/speaker-recongition-models/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"

echo "Licenses..."
curl -L --fail -o "$WORK/pack/licenses/Apache-2.0.txt" "https://www.apache.org/licenses/LICENSE-2.0.txt"
cat > "$WORK/pack/licenses/MODELS.txt" <<'TXT'
Models included in this pack (all converted and published by the sherpa-onnx project,
https://github.com/k2-fsa/sherpa-onnx, Apache-2.0):

parakeet/   NVIDIA Parakeet TDT 0.6B v3 (speech recognition, 25 European languages)
            Source: https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3
            License: CC BY 4.0, https://creativecommons.org/licenses/by/4.0/
            Converted to ONNX (int8) by sherpa-onnx.

gtcrn_simple.onnx
            GTCRN speech enhancement, https://github.com/Xiaobin-Rong/gtcrn
            License: MIT (see the original repository)

3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx
            CAM++ speaker embedding from 3D-Speaker, https://github.com/modelscope/3D-Speaker
            License: Apache-2.0 (Apache-2.0.txt)

Silero VAD (voice detection) is not in this pack: it's already inside the app.
TXT

echo "Building $OUT..."
rm -f "$OUT"
(cd "$WORK/pack" && zip -r -0 "$OUT" . >/dev/null)   # -0: the models don't compress, so storing is faster to import
sha256sum "$OUT" | tee "$OUT.sha256"
echo "Done. Upload $(basename "$OUT") to a GitHub Release (it's linked from the app's guide)."
