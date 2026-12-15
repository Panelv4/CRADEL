# F1 — “Model outputs a thought but no action” : investigation record

Date: 2026-12-03 · Status: **root-caused and fixed on `main` (PR #5, device-confirmed)** · This document maps the
master prompt’s H1–H7 hypothesis table onto the evidence actually gathered in this repository. Labels per §26.
No production code is changed by this document.

## 1. The symptom [VERIFIED on device, prior session]

Task “Open the Settings app” (and screenshot tasks): the model replied with a valid JSON object containing
**`"thought"` but no `"action"`**; parser returned `MISSING_ACTION`; `AgentLoop` recorded the failure and stopped.
The same content **did** execute once a valid action was present — i.e. execution was never the broken part.

## 2. Evidence chain (ordered)

| Step | What we did | Result |
|---|---|---|
| E1 | Inspect on-device audit (`scripts/lfm25_action_repro.sh` + phone audit JSONL) | Raw replies = `{"thought": …}` **without `action`**; `keys=[thought]`; `schema=FALSE, grammar=FALSE` on the wire [VERIFIED, device] |
| E2 | Reconstruct the exact request body we send | **No `response_format` and no `grammar` fields were ever present** — schema was gated: `val activeSchema = if (activeGrammar != null) null else schema` and grammar mode defaulted **off** (`OpenAiCompatBackend.kt`, pre-PR#5) [VERIFIED] |
| E3 | Parser hardening (round 1, PR #4) | Tolerant parser accepts pythonic/`OpenAI`/`llama.cpp` tool-call shapes; tests cover all shapes — **kept** as a safety net even though it was not the root cause [VERIFIED] |
| E4 | `max_tokens` / `stop` audit | Completion 22–33 tokens vs `max_tokens` 384–512; no `stop` sequences anywhere [VERIFIED] |
| E5 | Truncation check | Replies were **closed JSON objects** (`finish_reason=stop`). A truncated reply would be a MALFORMED JSON fragment, not a complete object missing only `action` [VERIFIED by construction] |
| E6 | Fix (PR #5) | `response_format` sent **unconditionally** (`activeSchema = schema`); server-rejected schema degrades to no-schema **with the attempt recorded** (`schema_rejected_fallback` telemetry); `finish_reason` + `constraintsSent` stored per step [VERIFIED in code + CI] |
| E7 | Device confirmation | Same task after fix: model emitted `{"thought", "action"}` and **`open_app` executed**; earlier `missing_action` audit entries preserved for before/after [VERIFIED on device] |

## 3. Hypothesis table (master prompt §26 → our results)

| ID | Hypothesis | Experiment | Result | Decision |
|---|---|---|---|---|
| **H1** | llama.cpp dropped native tool-calls and returned content only | Parser tests for pythonic/OpenAI/llama shapes; wire inspection | The device replies were **plain JSON with `thought` only** — no tool-call envelope was ever involved in the failure. Native tool-calls path not exercised at all | **Not the root cause of this incident.** Keep tolerant parser (R7: keep the safety net). Native tool-calls remains an untested rung → Phase 2/4 experiment |
| **H2** | Schema/grammar lets the model stop after `"thought"` | Compare schema-on vs schema-off device runs (E1/E6/E7) | Schema was **never sent** (gating bug), so no constraint existed at failure time — hypothesis was true in spirit but the missing piece was *us*, not the model | **Root cause.** Fixed by unconditional `response_format` (PR #5). Order experiment (below, E1x) still open |
| **H3** | `max_tokens` / `stop` truncation | E4/E5 | Refuted: tiny completions, no stop sequences, closed objects, `finish_reason=stop` now stored | **Refuted** for this incident; `finish` field keeps future truncation visible |
| **H4** | `response_format` + `grammar` conflict on this llama.cpp build | Field-aware 400/500 fallback (E6) + `scripts/lfm25_action_repro.sh` curl matrix | Client now **degrades instead of failing** when the build rejects schema (`schema_rejected_fallback` recorded). On-device server build not yet curl-tested → **[UNKNOWN]** | **Open experiment E2** (Phase 1): run the curl matrix against the Termux build; never send both constraints together until tested (rule 9.2) → decision D14 |
| **H5** | A transformation layer strips `action` | Grep of backend for content transforms | **No transformation layer exists**; `content` is stored raw (`raw` == model content) | **Refuted** |
| **H6** | Context overflow silently truncates the system prompt | Token audit: device reported `prompt_tokens=4121` while TermuxGuide default is `-c 4096` (`TermuxGuide.kt:49`, `LocalModelSettings.kt:137`) | **Cannot be refuted** — the F1-era run was *over* context. Current prompts are smaller (~2.7k text + image tokens) but still borderline at 4096 | **Live risk.** Phase 1 task P1-6: pre-flight `prompt+image+completion ≤ ctx` guard and default ctx 8192 |
| **H7** | Model too small (LFM2.5-1.6B-VL) | Comparison not run | **[ASSUMED] contributing**: without schema constraints the small model wanders to thought-only JSON | Constraints + short prompts mitigate; final verdict = P6 benchmark gate (never assumed proven) |

## 4. Open experiments (explicitly NOT yet run)

| ID | Experiment | Why it matters | Acceptance test |
|---|---|---|---|
| **E1x** | Put **`action` before `thought`** in the schema property order (master prompt’s suggestion) | llama.cpp schema→grammar conversion follows property order; earlier `action` may prevent “stop after thought” | Device run: ≥N consecutive steps with `action` present, no `missing_action`; parser tests updated |
| **E2** | Grammar vs response_format curl matrix on the Termux build (`scripts/lfm25_action_repro.sh`) | Resolves H4 [UNKNOWN]; decides D14 | Recorded matrix in `docs/`; if grammar wins, grammar mode becomes the single rung |
| **E3** | ctx-size sweep (4096 vs 8192) with full vision payload | Resolves H6 quantitatively | No `prompt is too long` / truncation markers; latency cost recorded in `docs/` |
| **E4** | Record enforcement **rung** per request (§19.1) + capture raw **request** body | Makes every future F1-class report diagnosable from one file | Audit line contains `rung` + `request_hash` (or full body), tested |

## 5. What was fixed (all merged, CI green — [VERIFIED])

- **PR #4** `f8d10d9`: tolerant parser + tests + investigation doc (`docs/audit-missing-action-investigation.md`).
- **PR #5** (round 2): unconditional `response_format`; field-aware server-rejection fallback; `finish_reason` +
  `schema` telemetry; regression tests:
  - `response_format_json_object_is_attached_always`
  - `server_rejected_schema_falls_back_and_records_why`
  - `missing_action_is_repaired_or_failed_safely` (master prompt §30)
- Device confirmation: `open_app` executed on the real phone after the fix [VERIFIED].

## 6. Explicit non-claims

- Grammar mode + schema together: **not tested on-device** → [UNKNOWN] (D14).
- Native tool-calls rung: **not tested** → [UNKNOWN].
- Screenshots of the post-fix device run are **not in this workspace** — claims above rest on the audit JSONL
  captured in the prior session [REPORTED by that session, code/CI side VERIFIED here].
