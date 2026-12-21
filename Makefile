# CRADEL repository top-level commands.
# Model Factory (model/factory/) — unified CRADEL-INTELLIGENCE pipeline.
PY ?= python3
export PYTHONPATH := model/factory

.PHONY: factory-check factory-download factory-dataset factory-teachers factory-distill \
        factory-prep factory-train factory-evaluate factory-improve factory-export factory-deploy \
        factory-all factory-smoke factory-rehearse factory-test

factory-check:      ## verify registry identifiers + resource report
	$(PY) -m cradelfactory check
factory-download:   ## download teacher + student weights (GPU box; resumable, verified)
	$(PY) -m cradelfactory download
factory-dataset:    ## teacher knowledge generation -> validated examples (canonical recipe)
	$(PY) -m cradelfactory dataset --teachers mock --target 1200 --seed 1337 --min-quality 0.6
factory-teachers:   ## one-shot teacher orchestration demo (mocked offline)
	$(PY) -m cradelfactory teachers
factory-prep:       ## preprocessing verification (seq-len, label masking, tokenizer compat)
	PYTHONPATH=model/factory python3 -m cradelfactory prep --max-seq-len 8192

factory-distill:    ## consolidated examples -> curriculum SFT dataset
	$(PY) -m cradelfactory distill
factory-train:      ## automated student training (dry-run here; real on GPU box)
	$(PY) -m cradelfactory train --dry-run
factory-evaluate:   ## held-out evaluation + candidate comparison report
	$(PY) -m cradelfactory evaluate
factory-improve:    ## TRAIN->EVAL->WEAKNESS->DATASET->RETRAIN loop (bounded)
	$(PY) -m cradelfactory improve --iterations 2
factory-export:     ## export the ONE CRADEL-INTELLIGENCE bundle
	$(PY) -m cradelfactory export --version 0.1.0
factory-deploy:     ## serve CRADEL-INTELLIGENCE (approval-gated; --smoke for self-test)
	$(PY) -m cradelfactory deploy --smoke
factory-all:        ## full configured pipeline in dependency order
	$(PY) -m cradelfactory all
factory-smoke:      ## lightweight end-to-end smoke (no big downloads, no GPU)
	$(PY) -m cradelfactory smoke
factory-rehearse:   ## evidence-grade full pipeline rehearsal (mock teachers, labelled)
	$(PY) -m cradelfactory rehearse
factory-test:       ## offline acceptance tests (mission §17)
	$(PY) -m unittest discover -s model/factory/tests -t model/factory -v

# ---- Real-device evaluation harness (PR #46) — see docs/DEVICE_EVAL.md ----
DEVICE = $(PY) -m cradelfactory.device.cli
DEVICE_ARGS ?= --authorize CRADEL-DEVICE-EVAL

device-check:       ## ADB discovery + authorisation state (nothing assumed)
	$(DEVICE) check
device-info:        ## connected device hardware/software info (Realme Pad 2 docs)
	$(DEVICE) info
device-screenshot:  ## capture + validate one test screenshot
	$(DEVICE) screenshot
device-test:        ## single task on the device (DEVICE_TASK=nav-open-app)
	$(DEVICE) $(DEVICE_ARGS) test --task-id $(or $(DEVICE_TASK),nav-open-app) $(if $(DEVICE_MOCK),--mock,--endpoint $(or $(DEVICE_ENDPOINT),http://127.0.0.1:8090))
device-evaluate:    ## full suite on the connected device (checkpoints + resume)
	$(DEVICE) $(DEVICE_ARGS) evaluate $(if $(DEVICE_MOCK),--mock,--endpoint $(or $(DEVICE_ENDPOINT),http://127.0.0.1:8090))
device-baseline:    ## same suite against the Qwen3-VL-8B baseline endpoint
	$(DEVICE) $(DEVICE_ARGS) baseline --model-label "Qwen3-VL-8B-Instruct (baseline)" $(if $(DEVICE_MOCK),--mock,--endpoint $(or $(DEVICE_ENDPOINT),http://127.0.0.1:8090))
device-compare:     ## baseline vs CRADEL-INTELLIGENCE comparison report
	$(DEVICE) compare --baseline $(or $(DEVICE_BASELINE),model/factory/out/device/run-baseline) --candidate $(or $(DEVICE_CANDIDATE),model/factory/out/device/run-evaluate)
device-report:      ## print the markdown report of a run directory
	$(DEVICE) report --run-dir $(or $(DEVICE_RUN),model/factory/out/device/run-evaluate)
device-stop:        ## request immediate STOP for a running evaluation
	$(DEVICE) stop --run-name $(or $(DEVICE_RUN_NAME),run-evaluate)
device-smoke:       ## offline simulated run (fake device + mock model, labelled)
	$(DEVICE) smoke
