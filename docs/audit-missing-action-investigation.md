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
