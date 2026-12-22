#!/usr/bin/env bash
# fetch_teacher_weights.sh — fetch CRADEL teacher weights on a networked machine.
#
# Implements the directed HF-CLI procedure (2026-12-20) with fail-closed guards:
# disk precheck, format selection per hardware, SHA-256 provenance manifest.
# Safe to run anywhere with huggingface.co access; it never edits the repo.
#
# Usage:
#   ./fetch_teacher_weights.sh                 # all three teachers (needs ~155 GB)
#   ./fetch_teacher_weights.sh teacher-b       # one model
#   WEIGHT_FORMAT=metal ./fetch_teacher_weights.sh teacher-b
#
# WEIGHT_FORMAT: standard (default; excludes original/* + metal/*),
#                metal     (excludes original/*),
#                original  (no excludes; full repo).
#
# Tokens: none needed for these public repos. If one is required, export
# HF_TOKEN in the environment — this script never writes tokens to disk.
set -euo pipefail

WEIGHT_FORMAT="${WEIGHT_FORMAT:-standard}"
DEST="${DEST:-./teacher-weights}"
mkdir -p "$DEST"

say() { printf '[fetch_teacher_weights] %s\n' "$*"; }
die() { printf '[fetch_teacher_weights] ERROR: %s\n' "$*" >&2; exit 1; }

# ---- step 1: hf CLI -------------------------------------------------------
if ! command -v hf >/dev/null 2>&1; then
  say "hf not found — trying the directed installer (curl | bash)..."
  if curl -LsSf https://hf.co/cli/install.sh -o /tmp/hf-install.sh; then
    bash /tmp/hf-install.sh
  else
    say "installer download failed — falling back to: pip install -U huggingface_hub"
    python3 -m pip install -U huggingface_hub
    python3 -m pip show huggingface_hub >/dev/null || die "huggingface_hub install failed"
  fi
  export PATH="$HOME/.local/bin:$PATH"
fi
command -v hf >/dev/null 2>&1 || die "hf CLI unavailable after both install paths — aborting"

# ---- model table: repo|slug|min-free-disk-GB ------------------------------
MODELS_ALL="teacher-a|Qwen/Qwen3-VL-30B-A3B-Instruct|65
teacher-b|openai/gpt-oss-120b|68
teacher-c|deepseek-ai/DeepSeek-VL2-Small|36"

pick() {
  if [ "$#" -ge 1 ]; then
    echo "$MODELS_ALL" | grep -E "^$1\|" || die "unknown model '$1' (want teacher-a|teacher-b|teacher-c)"
  else
    echo "$MODELS_ALL"
  fi
}

for row in $(pick "${1:-}" | tr '\n' '\034'); do
  row="${row//$'\034'/}"
  name="${row%%|*}"; rest="${row#*|}"; repo="${rest%%|*}"; need_gb="${rest##*|}"
  dest="$DEST/$name"
  say "=== $name : $repo (format=$WEIGHT_FORMAT, needs >= ${need_gb} GB free) ==="

  free_gb=$(df -P -BG "$DEST" | awk 'NR==2 {gsub("G","",$4); print $4}')
  [ "$free_gb" -ge "$need_gb" ] || die "only ${free_gb} GB free at $DEST — $name needs ${need_gb} GB. Free space or set DEST to a larger volume."

  case "$WEIGHT_FORMAT" in
    standard) excludes=(--exclude "original/*" "metal/*") ;;
    metal)    excludes=(--exclude "original/*") ;;
    original) excludes=() ;;
    *)        die "unknown WEIGHT_FORMAT '$WEIGHT_FORMAT'" ;;
  esac

  # directed download command (public repo; no token required)
  hf download "$repo" "${excludes[@]}" --local-dir "$dest"

  # provenance manifest: SHA-256 of every fetched file
  ( cd "$dest" && find . -type f ! -name SHA256SUMS -print0 \
      | sort -z | xargs -0 sha256sum > SHA256SUMS )
  say "$name OK — $(wc -l < "$dest/SHA256SUMS") files hashed -> $dest/SHA256SUMS"
done

say "done. Next: verify weights (e.g. python -m gpt_oss.chat --model-path $DEST/teacher-b) then run the REAL_TEACHER_GUIDE.md pilot."
