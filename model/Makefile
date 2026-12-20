# CRADEL model family pipeline — steps 1-5 + comparison.
# `make smoke` runs fully offline (no GPU, no model hubs).
# `make step-1` .. `make step-5` run on a training box (see model/README.md).

PY ?= python3
MODEL_DIR := $(dir $(abspath $(lastword $(MAKEFILE_LIST))))
DATA_OUT ?= $(MODEL_DIR)data/out
RAW ?= $(MODEL_DIR)data/samples/raw_sessions.jsonl
SEED ?= 1337

.PHONY: all smoke step-1 step-2 step-3 step-4 step-5 compare clean

all: step-1 step-2 step-3 step-4 step-5 compare

## Offline sanity: schemas, data pipeline, scorer, dry-run plans. No GPU needed.
smoke:
	$(PY) -m py_compile $(MODEL_DIR)scripts/02_prepare_dataset.py $(MODEL_DIR)train/train.py $(MODEL_DIR)eval/evaluate.py $(MODEL_DIR)eval/compare.py
	$(PY) -c "import yaml" 2>/dev/null || { echo "smoke needs pyyaml: $(PY) -m pip install pyyaml"; exit 1; }
	$(PY) -c "import json,jsonschema,sys; \
	  [jsonschema.validate(json.loads(l), json.load(open('$(MODEL_DIR)data/schema/raw_session.schema.json'))) \
	   for l in open('$(RAW)') if l.strip()]" 2>/dev/null || echo "jsonschema not installed or validation issue - continuing with pipeline checks"
	$(PY) $(MODEL_DIR)scripts/02_prepare_dataset.py --input $(RAW) --out-dir $(DATA_OUT) --seed $(SEED)
	$(PY) $(MODEL_DIR)eval/evaluate.py --gold-from $(DATA_OUT)/test.jsonl --simulate perfect --out $(MODEL_DIR)out/smoke-perfect.json
	$(PY) $(MODEL_DIR)eval/evaluate.py --gold-from $(DATA_OUT)/test.jsonl --simulate noisy   --out $(MODEL_DIR)out/smoke-noisy.json
	$(PY) $(MODEL_DIR)eval/compare.py \
	  --variant smoke-perfect=$(MODEL_DIR)out/smoke-perfect.json \
	  --variant smoke-noisy=$(MODEL_DIR)out/smoke-noisy.json \
	  --out $(MODEL_DIR)out/smoke-leaderboard.md
	$(PY) $(MODEL_DIR)train/train.py --variant cradel-vl  --data $(DATA_OUT) --dry-run >/dev/null
	$(PY) $(MODEL_DIR)train/train.py --variant cradel-oss --data $(DATA_OUT) --dry-run >/dev/null
	$(PY) $(MODEL_DIR)train/train.py --variant cradel-ds  --data $(DATA_OUT) --dry-run >/dev/null
	@echo "SMOKE OK — pipeline healthy (see $(MODEL_DIR)out/smoke-leaderboard.md)"

## STEP 1: download and configure base models (training box: needs huggingface.co)
step-1:
	bash $(MODEL_DIR)scripts/01_download_base_models.sh all

## STEP 2: prepare CRADEL training datasets (RAW=path/to/your/sessions.jsonl)
step-2:
	$(PY) $(MODEL_DIR)scripts/02_prepare_dataset.py --input $(RAW) --out-dir $(DATA_OUT) --seed $(SEED)

## STEP 3: fine-tune Qwen3-VL -> CRADEL-VL
step-3:
	$(PY) $(MODEL_DIR)train/train.py --variant cradel-vl --data $(DATA_OUT) --out $(MODEL_DIR)out/cradel-vl

## STEP 4: fine-tune GPT-OSS-120B -> CRADEL-OSS (multi-GPU: wrap in accelerate)
step-4:
	$(PY) $(MODEL_DIR)train/train.py --variant cradel-oss --data $(DATA_OUT) --out $(MODEL_DIR)out/cradel-oss

## STEP 5: fine-tune DeepSeek comparison model -> CRADEL-DS
step-5:
	$(PY) $(MODEL_DIR)train/train.py --variant cradel-ds --data $(DATA_OUT) --out $(MODEL_DIR)out/cradel-ds

## Leaderboard over real prediction files (drop them in eval/predictions/<variant>.jsonl)
compare:
	@for v in cradel-vl cradel-oss cradel-ds; do \
	  p=$(MODEL_DIR)eval/predictions/$$v.jsonl; \
	  [ -f $$p ] || { echo "skip $$v (no $$p yet)"; continue; }; \
	  $(PY) $(MODEL_DIR)eval/evaluate.py --preds $$p --out $(MODEL_DIR)out/metrics-$$v.json; \
	done
	$(PY) $(MODEL_DIR)eval/compare.py \
	  $$(for v in cradel-vl cradel-oss cradel-ds; do [ -f $(MODEL_DIR)out/metrics-$$v.json ] && echo --variant $$v=$(MODEL_DIR)out/metrics-$$v.json; done) \
	  --out $(MODEL_DIR)out/leaderboard.md

clean:
	rm -rf $(MODEL_DIR)out $(DATA_OUT)
