# Audit-log investigation: `Missing "action"` on the Settings task

**Status: root cause identified and patched in code — NOT yet verified on-device.**
The incident stays open until a real "Open the Settings app" task succeeds against the
local Termux llama.cpp server.

## What the audit log showed

| Field | Value |
|---|---|
| Task | Open the Settings app |
| Requests | 3 (all rejected, run failed) |
| Error | `Missing "action". … Use one of: tap, tap_node, swipe, scroll, type_text, press, open_app, open_url, wait, ask_user, done, fail.` |
| Avg model latency | 97,123 ms |
| Avg TTFT | 97,071 ms (99.95% of latency) |
| Completion tokens (total) | 66 (~22/request) |
| Model | LFM2.5-VL (auto profile → 120 s timeout) |

Two facts narrow the diagnosis immediately:

1. **The error was `MISSING_ACTION`, not `MALFORMED`.** The reply *was* parseable JSON;
   it simply had no usable `action` key. The model did not emit prose, and it did not
   emit broken braces.
2. **TTFT ≈ total latency.** The server does not stream (our client is non-streaming),
   so "TTFT" is measured at first body byte — i.e. it includes prompt evaluation and
   generation. Only 52 ms elapsed between first byte and full body. With ~22 completion
   tokens per request, ~97 s is overwhelmingly **prompt prefill / vision preprocessing**,
   not decoding.

## Root cause: LFM2.5 format drift

Official LFM2/LFM2.5 documentation (Liquid AI, Hugging Face model cards) states the
**native tool-call format is Pythonic**:

```
<|tool_call_start|>[open_app(app="Settings")]<|tool_call_end|>
```

and documents **known JSON-mode drift shapes** when the chat template does not state
the expected call format:

- `{"name": "open_app", "arguments": {...}}` — OpenAI style
- `{"tool": "open_app", "args": {...}}` — llama.cpp style
- `{"open_app": {...}}` — action-as-key
- `{"action": {...}}` — object-valued action

All four are *valid JSON* without a string `action` field → exactly
`Missing "action"`. Additional observed shapes: replies wrapped in
`<|tool_call_start|>`/`<|tool_call_end|>` tags, and Python-style calls
(`open_app("Settings")`) appearing as the whole reply.

Our system prompt said "output one raw JSON object with keys thought/action/params",
but the **chat template never states that format**, so the model fell back to its
native/tool-calling habits. The GBNF grammar was only attached when
`grammarConstrained` was enabled (default off), so nothing constrained the reply.

## What changed (this branch)

1. **Raw-first capture (audit trail preserved, additive)**
   - The exact model reply is captured *before* any parsing:
     `RunSnapshot.lastRawModelOutput`, `StepRecord.rawModelOutput`, and the audit-log
     JSONL `"raw"` field.
   - The JSON object extracted from the reply is stored separately:
     `RunSnapshot.lastParsedJson`, `StepRecord.parsedJson`, audit JSONL `"parsed"`.
     Old audit lines (without these keys) still parse.
   - The run screen's rejection card now shows both raw reply and extracted JSON.
2. **Format-tolerant parsing that never guesses** (`ActionParser`)
   - Resolves the four documented drift shapes plus one-level wrappers
     (`response`/`result`/`output`/`data`/`message`).
   - Accepts a *complete, unambiguous* Pythonic call with safely-parseable kwargs
     (strings/numbers/bools/null only — unreadable arguments are rejected, not
     guessed). Multi-action arrays are rejected (`exactly ONE action`).
   - Missing-action errors now report **which keys were received**, which is what
     makes the next on-device failure self-diagnosing from the audit log alone.
3. **Structured output enforcement**
   - `phoneagent_action` JSON schema (`ActionJsonSchema`) attached as OpenAI
     `response_format` on both chat and vision requests, alongside the GBNF grammar
     when grammar is enabled. llama.cpp converts `json_schema` to a grammar
     server-side (works with or without `--jinja`).
   - One-shot capability fallback: a 400 that mentions grammar/response_format drops
     both constraints for the rest of the run (server keeps serving, run continues).
   - Prompt rule 1 now states the constraint explicitly: plain-string `action`, raw
     JSON only, no Pythonic calls or `<|tool_call_start|>` tags.
4. **Latency instrumentation for the 97 s question**
   - `RunMetrics` now records `promptTokens`, `imageRequests`, `imageBytesTotal`.
   - The next failing (or slow) run will show whether the 97 s is prompt-eval
     (prompt too large) or VL image preprocessing (screenshot decode/encoder),
     and whether `prompt_tokens` is reported at all.

## Latency analysis (97 s TTFT)

| Hypothesis | Evidence | How the new metrics decide |
|---|---|---|
| Prompt prefill too large | 66 completion tokens total; vision prompt ~900–2600 est. tokens | `promptTokens` high + `imageBytes` small → shrink prompt |
| VL image preprocessing | Vision request per step; mmproj encoder runs server-side per image | `imageBytes` large and/or `imageRequests == 3` with high `modelMs` but low `promptTokens` → downscale/strip screenshot |
| Server overload (CPU llama.cpp) | Non-streaming; serial single request | Consistent ~97 s across text+vision runs → server-side (n_ctx/n_threads) |
| Network/handshake | TTFT measured at first byte; body read 52 ms | Not the network — body transfer is negligible |

Previous optimization already cut the vision tree by ~81% and the vision user prompt
by ~58% (`docs/OPTIMIZATION_REPORT.md`); if prefill still dominates after this fix,
the next lever is screenshot downscaling / set-of-marks offload.

## On-device verification checklist (required to close the incident)

1. Rebuild from this branch (`dist/PhoneAgent-debug.apk` from CI), install on device.
2. Keep `http://127.0.0.1:8080/v1` (Termux llama.cpp) and the LFM2.5-VL profile.
3. Run the real task: **"Open the Settings app"**.
4. Confirm in the run screen / audit log:
   - [ ] Step 1 parses (no `Missing "action"` rejection), **or** any rejection card
         shows the raw reply so the remaining drift shape is visible.
   - [ ] Settings actually opens (task completes or at least reaches Settings).
   - [ ] New audit lines contain `"raw"` and `"parsed"` keys.
   - [ ] Metrics row shows prompt tokens + image KB for each request.
5. If it still fails: read `raw` from the audit entry — it now contains the exact
   reply, which determines the next fix (template vs schema vs prompt).
6. Only after step 3 succeeds may this incident be reported as fixed.

## Tests

New coverage in `ActionParserTest` (drift shapes, pythonic parsing, wrapper and
multi-action rejection, missing-action key reporting, unsupported-action kinds),
`AgentLoopTest` (raw/parsed capture on give-up and on successful steps), and
`OpenAiCompatBackendTest` (`response_format` serialization, schema validity,
rejection-message recognition). Existing message-format assertions were kept
unchanged.

---

# Round 2 — persistent failure after the parser/schema patch

Second device run (new APK with raw capture + drift-tolerant parser):

| Field | Value |
|---|---|
| Error | `Missing "action". Keys received: [thought]. Use one of: …` |
| Requests / invalid | 3 / 3 |
| Avg prompt | 4,212 chars (prompt_tokens 4,121) |
| Avg latency / TTFB | 111,940 ms / 111,905 ms |
| Completion tokens | 66 total (~22/request) |

## 1. Raw responses (requirement 1)

All three attempts were **complete JSON objects containing only `"thought"`** — that is
exactly what `Keys received: [thought]` means (the error lists the top-level keys of the
extracted object). The exact bytes of each reply are stored in the on-device audit log
(`audit-YYYY-MM-DD.jsonl`, `"raw"` field of the three step entries); this workspace has
no copy of the device filesystem, so the regression test uses the structure the
diagnostic proves (single `thought` key, closed object, ~22 completion tokens), plus a
reasoning-prose-prefixed variant. If the audit `"raw"` bytes differ, drop them into the
test fixture verbatim.

Notably: **not** prose, **not** malformed JSON, **not** truncated mid-object (a cut-off
object cannot balance, and would report `MALFORMED`, not `MISSING_ACTION`).

## 2. The request payload actually sent (requirement 2)

Reconstructed from the request-building code (`OpenAiCompatBackend`, both paths):

```json
{
  "model": "<settings.modelName>",
  "messages": [ {"role":"system","content":"…~2.0k chars…"},
                {"role":"user","content":"…~2.2k chars…"} ],
  "temperature": 0.2,
  "max_tokens": 384,
  "stream": false,
  "top_p": 0.95
}
```

**`response_format` was ABSENT. `grammar` was ABSENT.** Root cause of the round-2
failure — a code bug from round 1:

```kotlin
val activeSchema = if (activeGrammar != null) ActionJsonSchema.responseFormat() else null
```

The schema was gated on the opt-in GBNF grammar (`grammarConstrained`, default **false**,
so `grammar == null`), which made `activeSchema` **always null** on the device. The
structured-output enforcement never reached llama.cpp; the model was unconstrained and,
per its LFM2.5 training, emitted a thought-only object and stopped.

Vision path (`/v1/chat/completions` with `image_url` parts) had the same gating.

## 3. Schema correctness (requirement 3)

`ActionJsonSchema.SCHEMA_JSON` (verified by tests):

- `required: ["action", "params"]` — `action` **is** required;
- `action.enum` = all 12 supported values (`tap … fail`);
- `additionalProperties: false` at the top level, `params` open;
- companion GBNF root also requires `"action"` after the optional thought.

## 4. Server-side acceptance/enforcement (requirement 4)

Per llama.cpp `grammars/README.md`: for `/chat/completions`, `response_format:
{"type":"json_schema",…}` is converted to a grammar **server-side** and constrains the
output (it is not injected into the prompt — the prompt already documents the shape).
Whether *this* device's build accepts it can now be proven two ways:

1. **`scripts/lfm25_action_repro.sh`** (requirement 8) — sends the identical payload
   (schema ON vs `--no-schema` control) and prints `finish_reason`, top-level keys and
   usage per attempt. Run it on the Termux box against the same model.
2. **New telemetry in the app** — every request now records
   `finish_reason` and whether constraints were actually attached
   (`RunSnapshot.lastFinishReason` / `lastConstraintsSent`, `StepRecord`, audit JSONL
   keys `"finish"` / `"schema"`, run-screen rejection card). `"schema":false` after this
   fix would mean the server rejected it (see fallback below); `"schema":true` with a
   thought-only `"raw"` would mean the server accepted but did not enforce.

Fallback behaviour is now field-aware and also covers HTTP 500 (llama.cpp builds before
#31374 errored on `response_format` + thinking): a rejection naming `response_format`/
`json_schema` drops only the schema, one naming `grammar` drops only the grammar; the
other constraint stays attached, and the drop is visible via `lastConstraintsSent`.

## 5. Truncation after `thought` (requirement 5)

No. Evidence:

- `max_tokens` = 384 (MEDIUM_LOCAL profile — LFM2.5-VL resolves to it) vs ~22 completion
  tokens used;
- no `stop` sequences are sent (`stream:false`, no `stop` field anywhere in the client);
- the extracted object was **closed** — a length-cutoff reply ends mid-token and cannot
  produce a balanced `{"thought":…}` (it would fail as `MALFORMED`);
- `finish_reason` is now recorded on-device to confirm `stop` vs `length` directly.

## 6. Chat-template compatibility (requirement 6)

LFM2.5's native assistant format is a **Pythonic call between `<|tool_call_start|>` /
`<|tool_call_end|>`** (Liquid AI docs), and LFM2.5 is a *reasoning* model whose template
starts assistant turns with `<think>`. Liquid's llama.cpp guide states:

- `--jinja` is **mandatory** for LFM2.5 on llama-server (renders the GGUF's template);
  the app's default `jinja = !grammarConstrained = true` matches this;
- **without** tools/template steering, LFM2.5 **drifts to OpenAI-style JSON** — a known,
  documented behaviour (also reported upstream in llama.cpp issue #23838);
- "Output function calls as JSON" in the system prompt is the documented override —
  which our prompt does — but Liquid is explicit that the schema/constraint must come
  from `response_format`/grammar, not from hope;
- with a reasoning-capable build, `response_format` constrains the **answer after**
  `</think>`; content then holds the JSON.

So the template is compatible *given* the schema is actually sent — which it now is.
The round-1 parser tolerance remains as a safety net for drift, not as the enforcement
mechanism.

## 7/8. Regression test + curl repro (requirements 7–8)

- `ActionParserTest`: device-incident fixtures (thought-only object, with and without
  reasoning prose) must fail with `MISSING_ACTION`, report `[thought]`, and **never**
  yield an invented action.
- `OpenAiCompatBackendTest` (transport-level, real loopback socket): schema on the wire
  with grammar off; 400 and 500 `response_format` rejections drop only the schema and
  retry; `finish_reason` and `lastConstraintsSent` captured.
- `scripts/lfm25_action_repro.sh`: standalone repro (same model/prompt/schema/budget),
  `--no-schema` reproduces the device failure mode, default mode verifies enforcement.

## Verification checklist (round 2)

1. Install the new APK from this branch's CI.
2. Run `scripts/lfm25_action_repro.sh` on the Termux box (same `MODEL`) — default mode
   must print `verdict : OK action=…` on all attempts; `--no-schema` should reproduce
   `MISSING action (keys=['thought'])`.
3. Run the real **"Open the Settings app"** task.
4. In the audit log confirm for each attempt: `"schema": true` (or a recorded 400/500
   fallback), `"finish": "stop"`, and `"raw"` containing `"action"`.
5. Only after step 3 succeeds may this incident be reported as fixed.
