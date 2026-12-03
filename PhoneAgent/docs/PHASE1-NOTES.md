# Verification notes (Phases 1–7)

## Phase 7 verification

| Check | Result |
|---|---|
| `:app:compileDebugKotlin` | pass (3rd round) |
| `:app:testDebugUnitTest` | **202/202 pass in 21 suites** |

Phase 7 added the first external dependency since Phase 1 (Shizuku, Apache-2.0, from Maven
Central) and it produced three genuine API errors, all caught locally:

1. `fun state(): State = try { ... return ... }` — an expression body cannot contain `return`.
   Converted to a block body.
2. `Shizuku.newProcess(...)` is **not public API in 13.1.5**. This is not a typo: Shizuku does not
   expose shell execution to third-party apps through its supported surface. Rather than delete the
   feature or fake it, the call is resolved reflectively, `shellExecutionAvailable` reports whether
   it exists on the installed build, and the Setup card says plainly when it does not — while the
   policy/validation layer (which is the security-relevant half) stays complete and fully tested.
3. `android.content.BroadcastReceiver()` was instantiated in a Compose `DisposableEffect` — an
   abstract class. Dead code; removed.

The Shizuku tests are worth reading even if you never install Shizuku: they assert that the
allow-list rejects `wifi; reboot`, `$(whoami)`, backticks, and `com.android.settings; rm -rf /`,
and that **only** `open_app` can ever map to a shell command. Command construction is argv arrays
throughout, so there is no shell string to escape incorrectly.



| Check | Result |
|---|---|
| `:app:compileDebugKotlin` | pass |
| `:app:testDebugUnitTest` | **182/182 pass** — first build of the phase with no compile errors |

Phase 6 was clean on the first compile, which is the payoff from the earlier phases: the new code
(backend enum, Termux command generator, model catalog parser, throughput tracker) is all pure
Kotlin with no Android surface, so the mistakes that bite are logic mistakes the tests catch
immediately rather than API mistakes the compiler catches late.

What the tests actually protect:

- `TermuxGuide.startCommand` never emits `--host 0.0.0.0`. Exposing llama.cpp to the LAN would be
  a real privacy regression, so it is asserted, not assumed.
- Paths with spaces and embedded single quotes survive shell quoting
  (`'a'\''b.gguf'`), because Android download folders are full of both.
- `ModelCatalog.choose` degrades sensibly: exact → case-insensitive → partial → first, and never
  invents a name when the server returns nothing.
- `Throughput.advice` refuses to print a number it does not have ("No measurement yet"), and
  mentions thermal throttling when the rate is low.

One deliberate limitation restated here: in-process inference (`BackendKind.ON_DEVICE`) is an
honest stub. It is wired into the UI so the seam exists and the trade-off is explained, but it
does not attempt inference. See the README section for the four things a real implementation
would need.



| Check | Result |
|---|---|
| `:app:compileDebugKotlin` | pass |
| `:app:testDebugUnitTest` | **156/156 pass** |

Caught here:

- `const val` cannot hold a `trimIndent()` result — the vision note had to be a plain `val`.
- The **test itself was wrong twice** before it was right: it asserted a negative on the string
  `"MARK -> NODE"` while the vision note *contained* that literal text, so the assertion could
  never pass regardless of whether marks existed. Reworded the note to say "the mapping table
  below it" and matched the note's opening sentence instead. A test that cannot fail is worse
  than no test.
- The secure-screen test originally asserted on `lastError`, which the loop clears as it
  progresses. It now asserts on the **run outcome**, which is what the user actually sees.

Vision-specific design note: `LlmBackend.completeVision` has a default implementation that throws
"does not support images", so any backend written for text-only mode keeps compiling and fails
loudly at runtime instead of sending a bad payload to a text server (llama.cpp without `--mmproj`
rejects content arrays).



| Check | Result |
|---|---|
| `:app:compileDebugKotlin` | pass |
| `:app:testDebugUnitTest` | **132/132 pass** |

Three compile rounds and two test rounds to get here. Everything below was a real defect:

- `AgentLoop.Options` nested in a companion could not be referenced as `AgentLoopOptions` from
  `AgentRuntime`; promoted to a top-level data class.
- `ScreenObserver` is `suspend () -> Observation?`, so a lambda with a parameter does not satisfy
  it. The screen gate now awaits the inner observer correctly.
- `AuditLog` hand-rolled JSON reader: `indexOfFirst` was being called with two arguments, and a
  `parse` returning from inside `runCatching` needed an explicit `return`.
- `Flow.first()` was called as a top-level function rather than an extension.
- `PermissionChecks` exposes `overlayGranted`, not `overlay`.
- A Kotlin string template `"Settings$SecurityDashboardActivity"` in a **test** silently turned
  into an interpolation. Escaped as `\$`.

And two test failures that exposed genuine policy gaps:

1. `com.sbi.SBIFreedomPlus` was not classified as banking (token list lacked bank brands). Fixed
   by adding real package fragments for ICICI/HDFC/SBI/Axis/Kotak/Paytm etc.
2. `Settings$SecurityDashboardActivity` was not recognised as a security screen. Added
   `securitydashboard`/`privacy`/`specialaccess` tokens.

**Documented limitation, not fixed:** a banking app whose package id contains no keyword
(`com.example.zzbrand`) is *not* detected. Category matching cannot solve that, which is why
FLAG_SECURE and the manual denylist are the real defences. The test suite asserts this behaviour
explicitly so nobody assumes otherwise later.



| Check | Result |
|---|---|
| `:app:compileDebugKotlin` | pass |
| `:app:testDebugUnitTest` | **87/87 pass** |

The loop is Android-free by design: `ScreenObserver` and `ActionRunner` are interfaces, so the
whole observe→act→verify cycle (retries, verification, loop abort, cancellation, dry run) is
tested with fakes in milliseconds. No emulator, no device.

Compile errors caught here (would have been a red CI run for you):

- `RunSnapshot.startedAt` vs the actual field `startedAtMillis`.
- A nested `let { update { it.copy(lastThought = it) } }` where the inner `it` shadowed the outer,
  so the lambda resolved to the wrong type. Renamed to an explicit `thought` parameter — the kind
  of bug that reads fine and fails the compiler.
- `ActionParser.Parsed` smart-cast through a mutable `var` capture.



## Phase 2 verification

| Check | Result |
|---|---|
| `:app:compileDebugKotlin` | pass |
| `:app:testDebugUnitTest` | **44/44 pass** (ActionParser 18, UiTreeFormatter 12, EndpointPolicy 10, AppSettings 4) |

Bugs caught by actually running the tests, both of which would have shipped:

1. **Truncated model output was misdiagnosed.** When a response was cut off mid-object (token
   limit), the parser said *"No JSON object found"* — wrong, and a bad hint to feed back to the
   model. It now detects unbalanced braces and says *"the response was cut off before the object
   closed. Reply with one short, complete object."*
2. A test asserted the wrong indentation rule for wrapper nodes. The formatter was right, the test
   was wrong; the test was rewritten and a deep-wrapper test added.

Two portability problems also fixed, both of which would have failed your CI:

- `gradlew` lost its executable bit when the project was zipped/uploaded. The workflow now runs
  `chmod +x gradlew` before using it.
- `~/.github/workflows/build.yml` and the phase-1 zip were silently dropped by a snapshot rule
  that excludes directories named `dist`/hidden dirs. Deliverables now go to `deliverables/`, and
  the workflow was regenerated.

## Phase 1 verification notes

## What was actually built and checked here

The project was compiled locally with JDK 17 + Android SDK 34 + Gradle 8.7, not just written by eye.

| Check | Result |
|---|---|
| `:app:processDebugResources` (manifest + resources merge) | pass |
| `:app:compileDebugKotlin` | pass |
| `:app:testDebugUnitTest` | **14/14 pass** (EndpointPolicyTest 10, AppSettingsTest 4) |
| `:app:dexBuilderDebug` (D8 dexing) | pass |
| `:app:mergeDebugGlobalSynthetics` / APK packaging | not completed here — the build machine had 1.9 GB RAM and no swap, and the Gradle daemon was OOM-killed |

That last row is an environment limit, not a code limit. D8 dexing already succeeded, which is the
memory-heavy part that fails on real code errors. GitHub runners have ~7 GB, so packaging will
finish there. If it does not, the failure will be in the *Summary* block of the run and is almost
certainly one of the four cases in the README table.

Mistake caught by compiling that would otherwise have cost you a CI round-trip: writing
`connected.value = true` against a `StateFlow`. Fixed by backing the flows with `MutableStateFlow`
in a nested `Exposure` object.

## Version pinning rules

| Thing | Pinned to | Constraint |
|---|---|---|
| Gradle | 8.7 | AGP 8.5.x requires Gradle >= 8.7 |
| AGP | 8.5.2 | needs JDK 17; supports compileSdk 34 |
| Kotlin | 2.0.21 | Compose compiler comes from the Kotlin plugin (no separate entry) |
| compileSdk / targetSdk | 34 | `foregroundServiceType="specialUse"` needs targetSdk 34 |
| minSdk | 30 | `takeScreenshot()` and reliable `GLOBAL_ACTION_*` |

## Deliberate omissions

- **No Room / KSP** — the audit log will be append-only JSONL; an annotation processor would slow
  every CI run for nothing.
- **No Hilt** — two singletons in `Application` are enough.
- **No `androidx.security:security-crypto`** — stuck in alpha; ~80 lines around the Keystore is more
  predictable.
- **No streaming** — one complete JSON action per step is easier to validate, retry and log.

## realme UI gotchas

1. *Allow restricted settings* is visible only for sideloaded apps, and on some builds it must be
   re-done after the accessibility toggle is enabled once.
2. "Sleeping apps" can freeze a foreground service even with a notification. Use *No restrictions*,
   not *Optimized*.
3. Termux gets frozen too. If Test connection hangs, run in Termux:
   `curl -s http://127.0.0.1:8080/v1/models` — it should return JSON.
4. For Shizuku later (Phase 7), enable *Developer options → Disable adb authorization timeout*.
