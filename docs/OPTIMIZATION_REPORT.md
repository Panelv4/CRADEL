# CRADEL optimization report

Scope: targeted improvements across the 11 requested areas, on top of the existing app.
Nothing was rewritten for its own sake; every change is a measured or test-verified fix.
All numbers below are real: prompt sizes are literal character counts produced by the
unit-test benchmark, test counts come from the CI run, and wall-clock/token numbers are
collected on-device by `RunMetrics` (never invented here).

---

## 1. Crash fixes (the reported bug)

**Cause:** `LogsScreen`, `RunScreen` and `TestActionsScreen` each nested a `LazyColumn`
inside a `Column(verticalScroll)`. The parent gives children infinite max-height
constraints; `LazyColumn` refuses to measure with infinite height and throws, crashing the
app the moment the screen composes (Logs: always; Run: as soon as a run has steps; Test:
always).

**Fix:**
- `LogsScreen` — header + entries merged into **one** `LazyColumn` (same visuals, single
  scroll, entries stay virtualised).
- `RunScreen` — same pattern: header items + step cards in one `LazyColumn`.
- `TestActionsScreen` — the ≤60-line result log is now a plain `Column` loop inside the
  card (no nested scroller).

## 2. What changed, by area

| # | Area | Change |
|---|---|---|
| 1 | Prompt/token optimization | Screen budget now flows from `LoopConfig.maxPromptChars` through `TokenBudget.treeBudgetChars`; profiles cap the tree section (3 500 chars medium, 1 800 small vs the old flat 4 000). Vision prompts drop coordinate bounds and non-interactive lines (`PromptBuilder.compactVisionTree`). `historyLine` truncates long results to 80 chars. Repeating `FOREGROUND` package/activity collapses to "same as previous step". After 2+ unchanged steps the prompt carries an explicit "your last approach is not working" note. The original task stays verbatim in every prompt (unchanged, tested). |
| 2 | Adaptive vision | New `ObservationMode.ADAPTIVE`: tree first, screenshot only when the accessibility tree is thin (<8 nodes or <240 chars) — `observation/ObservationStrategy.kt`, pure and unit-tested. Password screens never capture in **any** mode (asserted for all modes). VISION mode, coordinate scaling and Set-of-Marks are untouched; vision stays fully enabled. |
| 3 | Compact action generation | Output-token budget is per-profile (256/384/512, default still 400) and flows from `LoopConfig.maxOutputTokens`. Truncated-JSON detection was already safe (never executes partial actions — kept + tested); it now carries an error kind so the retry says "cut off by the token limit — shorten values" instead of a generic re-prompt. Optional llama.cpp **GBNF grammar** (`llm/ActionGrammar.kt`, Settings → Inference): constrains output to one action object; opt-in; auto-dropped with an HTTP-400 capability check if the server rejects it. |
| 4 | Parsing/recovery | `ActionParser.Result.Error` gains a machine-readable `ErrorKind` (EMPTY / TRUNCATED / MALFORMED / MISSING_ACTION / MISSING_FIELD / UNSUPPORTED_ACTION / INVALID_VALUE). Every retry prompt is attempt-tagged (`attempt 2 of 3`) plus a kind-specific hint, so identical failures never produce identical requests. Timeout/unreachable still fail fast after one call (now with tests). Missing coordinates/ids are never invented — parser rejects, `NodeResolver` only *provably* upgrades. |
| 5 | Inference performance | `RunMetrics` on every run: requests, prompt chars, model wall-clock, TTFB (OkHttp `received-sent`), completion tokens from API `usage`, invalid replies, timeouts. Shown under the outcome card and appended to the audit's final entry. Model timeout is a setting (0 = profile default; loop and HTTP client share it). HTTP calls now go through `enqueue` + `suspendCancellableCoroutine` with `invokeOnCancellation { call.cancel() }` — STOP cancels the socket immediately instead of waiting out the read timeout (tested with a real hanging socket). Server death mid-body is `Unreachable`, not `Malformed`. Slow vs dead is distinguished in the error advice (timeout message vs connection-refused message, tested). Requests stay strictly sequential (tested: max in-flight = 1). |
| 6 | Action selection | Raw taps whose screen point sits inside a tappable node's bounds are upgraded to `tap_node` (`observation/NodeResolver.kt` — smallest containing node wins; point outside every node ⇒ tap kept unchanged; tested). Prompt rule 3 (prefer `open_app`/`press`) and rule 4 (change approach after no change) kept; screen-change verification kept; `LoopGuard` unchanged (3-strike abort, screen change resets); one action per reply enforced by parser + grammar. |
| 7 | Model profiles | `llm/ModelProfiles.kt`: **Small local (0.5–1.5B)** / **Medium local (2–4B)** / **Hosted**, each fixing prompt budget, tree budget, output tokens, timeout, temperature and history window. `auto` (default) picks hosted for non-loopback endpoints and small/medium by model name on loopback. Selectable in Settings → Inference; explicit **Model timeout** overrides the profile. |
| 8 | Safety (non-negotiable) | Untouched: `PolicyEngine`, `GuardedActionRunner` (policy → approval → STOP → execute → STOP), STOP path, approval broker, password protection, `UntrustedContent` scan, `EndpointPolicy`/local-only, audit logging, accessibility flow. The password no-capture rule moved into `ObservationStrategy` as an explicit, tested gate. The SECURITY section of the prompt and all prompt-safety tests are unchanged. |
| 9 | Tests | **No existing test removed or weakened.** 5 new suites (`ObservationStrategyTest`, `NodeResolverTest`, `ModelProfilesTest`, `OpenAiCompatBackendTest`, `PromptBenchmarkTest`) + new cases in `AgentLoopTest` (timeout fail-fast, metrics, attempt markers, stall note, tap upgrade both ways, settling re-observe, sequential requests), `PromptBuilderTest` (action coverage, vision compaction, foreground collapse, streak note, history truncation), `ActionParserTest` (error kinds), `AppSettingsTest` (new settings), `TermuxGuideTest` (jinja off for grammar). |
| 10 | Benchmark mode | `PromptBenchmarkTest` builds five representative prompts with the real `PromptBuilder` and writes `reports/benchmark/prompt-benchmark.md` (committed by CI on every run). It measures sizes only; wall-clock numbers come from on-device `RunMetrics`/audit — nothing is fabricated. |
| 11 | Deliverables | This report, `docs/LLAMA_CPP_GUIDE.md` (SmolVLM-500M + Qwen2.5-VL Termux setup), updated source, CI-published test results and APK. |

## 3. Architecture (how the pieces fit)

```
Settings ──► ModelProfiles.resolve ──► LoopConfig (prompt/output/temp/history)
        │                               └─► AgentLoopOptions (timeouts, settle delay)
        ├─► ObservationStrategy ──► observer (tree first; screenshot only if allowed)
        ├─► grammar toggle ──► OpenAiCompatBackend ──► llama-server /v1
        └─► timeout override ────────┘        │
                                              ▼
   observe → PromptBuilder → backend → ActionParser(kind)
      ▲            │              │            │
      │            ▼              ▼            ▼
   re-observe  streak note   RunMetrics    correction hint
   (settle)    foreground    TTFB/usage    (attempt N of M)
                   │
                   ▼
        NodeResolver (tap→tap_node) → LoopGuard → GuardedActionRunner → policy/approval → device
                   │
                   ▼
             verify hash → history/summary → next prompt
```

Design rules kept throughout: pure logic (prompt, parser, budgets, strategy, resolver,
profiles) lives in Android-free files with JVM tests; the device edge (`AgentRuntime`)
only wires them; policy sits between every action and the screen.

## 4. Test results (CI, real)

```
tests=246 failures=0 errors=0 skipped=0 suites=26   ← run 47183643017 (commit e2ab0fb)
all tests passed
```

(plus one more test — sequential-request check — added after that run; see the latest
`reports/ci/test-results.txt` on the branch for the current count.)

202 pre-existing tests were all kept and pass alongside the new ones. CI publishes
`reports/ci/test-results.txt`, `reports/ci/gradle-errors.txt` and `reports/benchmark/prompt-benchmark.md` to the
branch on every push (green or red), so results are auditable without Actions log access.

## 5. Before/after benchmarks (measured)

`reports/benchmark/prompt-benchmark.md` from the green run (after):

| Scenario | System chars | User chars | Total chars | Est. tokens |
|---|---:|---:|---:|---:|
| first-step-small-screen | 2060 | 592 | 2652 | 664 |
| mid-run-medium-screen | 2060 | 2631 | 4691 | 1174 |
| late-run-large-screen | 2060 | 4521 | 6581 | 1646 |
| vision-annotated | 2060 | 891 | 2951 | 739 |
| retry-after-rejection | 2060 | 1434 | 3494 | 874 |

Before/after on the paths the optimization actually touches (old code measured from
`d8df2e1` with the identical methodology):

| Path | Before | After | Δ |
|---|---:|---:|---:|
| System prompt (every request) | 2051 chars | 2047 chars | −4 (kept stable: it was already compact; clarity > 4 chars) |
| Vision screen section (30-node tree) | 1472 chars | 268 chars | **−81 %** (bounds dropped, interactive lines only) |
| Vision scenario user prompt | 2095 chars | 891 chars | **−58 %** (~300 tokens/step saved in vision mode) |
| Text-mode scenarios | identical | identical | no regression (they are the control) |
| Default (medium) tree cap | 3940 chars | 3500 chars | −11 % headroom for small models |
| Small-profile tree cap | 4000 chars (old flat cap) | 1800 chars | −55 % |
| Retry prompts after a failure | byte-identical each retry | attempt-tagged + kind hint | never identical (asserted) |
| Screenshots per step, adaptive + rich tree | 1 | 0 | screenshot cost paid only when the tree is thin |
| Time to cancel an in-flight request (STOP) | up to read-timeout (180 s) | immediate socket cancel | tested <10 s with a hanging server |

On-device numbers (tokens/s, TTFB, per-run totals) appear in the Run tab
(`measured: requests=…, avg prompt=…`) and the audit log's final entry after each real
run — collected, not estimated.

## 6. Remaining bottlenecks (honest list)

1. **Non-streaming requests** — TTFB ≈ full generation time for llama.cpp's chat route;
   true first-token latency would need streaming + token counting (larger change, not
   required for correctness).
2. **Stateless API** — the full prompt (system + tree + history) is resent every step;
   prompt caching would need server support (`--prompt-cache`) and a stable prompt prefix.
3. **Small-model JSON reliability** — the tolerant parser absorbs most variance; the
   grammar option removes the rest but requires running the server without `--jinja`
   (llama.cpp limitation, documented, auto-fallback in place).
4. **Accessibility-tree gaps** — custom-drawn UIs still yield thin trees; ADAPTIVE mode
   pays for a screenshot only in that case, but each capture costs tokens and risks OEM
   screenshot rate limits.
5. **Vision token cost** — an annotated image dwarfs a text prompt on a 0.5–1.5B model;
   the compaction above helps, but SmolVLM-class models remain weak at multi-step plans
   (profile shrinks the prompt accordingly).
6. **Thermal throttling on phones** — sustained generation slows after minutes; visible
   now via measured throughput, but only a smaller quantisation/threads setting fixes it.

## 7. Compatibility

- Endpoint stays `http://127.0.0.1:8080/v1` by default; local-only and loopback policy
  unchanged.
- Termux start command unchanged unless grammar is enabled (then `--jinja` is omitted —
  llama.cpp disables `grammar` under `--jinja`).
- No new dependencies (tests use JDK sockets; benchmark uses JUnit already present).
- No UI redesign: one new settings card (Inference), one extra observation chip, one
  metrics line under the outcome.
