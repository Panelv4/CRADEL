# CRADEL repository top-level commands.
# Model Factory (model/factory/) — unified CRADEL-INTELLIGENCE pipeline.
PY ?= python3
export PYTHONPATH := model/factory

.PHONY: factory-check factory-download factory-dataset factory-teachers factory-distill \
        factory-train factory-evaluate factory-improve factory-export factory-deploy \
        factory-all factory-smoke factory-test

factory-check:      ## verify registry identifiers + resource report
	$(PY) -m cradelfactory check
factory-download:   ## download teacher + student weights (GPU box; resumable, verified)
	$(PY) -m cradelfactory download
factory-dataset:    ## teacher knowledge generation -> validated examples
	$(PY) -m cradelfactory dataset
factory-teachers:   ## one-shot teacher orchestration demo (mocked offline)
	$(PY) -m cradelfactory teachers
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
factory-test:       ## offline acceptance tests (mission §17)
	$(PY) -m unittest discover -s model/factory/tests -t model/factory -v
