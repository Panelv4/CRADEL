#!/usr/bin/env bash
# CRADEL pipeline — STEP 1: download and configure base models.
# Runs on a TRAINING BOX with internet access to huggingface.co
# (this site sandbox blocks model hubs — see model/README.md honesty labels).
#
# Usage:
#   bash model/scripts/01_download_base_models.sh [all|cradel-vl|cradel-oss|cradel-ds]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="${CRADEL_MODELS_DIR:-$ROOT/out/base-models}"
MANIFEST="$DEST/MANIFEST.sha256"
WHICH="${1:-all}"

command -v huggingface-cli >/dev/null 2>&1 || {
  echo "huggingface-cli not found. Install: python -m pip install -U 'huggingface_hub[cli]'" >&2
  exit 1
}

# registry (must match configs/base_models.yaml)
declare -A REPOS=(
  [cradel-vl]="Qwen/Qwen3-VL-7B-Instruct"
  [cradel-oss]="openai/gpt-oss-120b"
  [cradel-ds]="deepseek-ai/DeepSeek-VL2-Small"
)
declare -A REVISIONS=(
  [cradel-vl]="main"   # PIN to a commit sha before real runs
  [cradel-oss]="main"
  [cradel-ds]="main"
)

mkdir -p "$DEST"
: > "$MANIFEST"

for key in cradel-vl cradel-oss cradel-ds; do
  if [[ "$WHICH" != "all" && "$WHICH" != "$key" ]]; then continue; fi
  repo="${REPOS[$key]}"; rev="${REVISIONS[$key]}"
  dir="$DEST/$key"
  echo "==> [$key] $repo @ $rev -> $dir"
  huggingface-cli download "$repo" --revision "$rev" --local-dir "$dir"
  # record the exact downloaded files for later verification
  ( cd "$dir" && find . -type f -print0 | sort -z | xargs -0 sha256sum ) >> "$MANIFEST"
  echo "    $(find "$dir" -type f | wc -l) files recorded in $MANIFEST"
done

echo
echo "Done. Manifest: $MANIFEST"
echo "Verify later with:  sha256sum -c $MANIFEST"
echo "NOTE: set 'revision' in configs/base_models.yaml to the exact commit shas"
echo "      you just downloaded (huggingface-cli repo info <repo>) and re-pin."
