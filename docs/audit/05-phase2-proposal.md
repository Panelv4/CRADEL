# Phase 2 proposal — provider registry & cloud-screenshot consent

Date: 2026-12-05 · **Approved 2026-12-05 ("approve Phase 2", D17=a user-picks,
D18=a per-provider toggle default-off)** — implementation started (P2-1).
Estimates are expert-hours (reference only). Branch: `arena/c81ef63b-phone-agent`,
inherits Phase-1 state (tests=326, coverage gate ≥80 enforced, CI green at run
`47504801785`).

> **Bug reported alongside approval (open):** app crashes 3–4 s after starting a
> task on device. Triage blocked on device logcat (`adb logcat -b crash`); takes
> priority over feature work per the reliability pillar.

## Scope (from Phase-0 audit — the Phase-2 items already identified there)

| Source | Item |
|---|---|
| G2 | Provider config from the phone: single endpoint slot today → **provider registry + multi-key** |
| D3 (ratified in Phase-1 approval) | Shortlist: **Termux llama.cpp (default, local-only), OpenRouter, generic OpenAI-compatible cloud**; OAuth later |
| D7 (ratified) | **Per-provider cloud screenshot consent, default no cloud** (`localOnly=true` stays the master switch) |
| R4 | Risk: screenshots leave the device when `localOnly` flips off, no per-provider consent — **Phase 2 consent UI + enforcement** |
| G10 / H1 | Native tool-calls rung — **Phase 2/4, benchmark-gated** (optional experiment only, see P2-5) |

**Not in Phase 2** (unchanged deferrals): on-device engine (Phase 6), persistence/Room +
state RESUME (Phase 3), performance/ETA screen (Phase 5), `request_screenshot` (D16 →
Phase 5), provider OAuth, quota/rate-limit accounting (later once registry exists),
emulator suite (Phase 9).

## Current state (recon, all [VERIFIED] in code)

- One endpoint slot: `AppSettings.baseUrl` / `modelName` / `localOnly`; one API key in
  `KeyStore` (AndroidKeyStore AES-GCM, single `PREF_KEY` blob).
- `EndpointClassifier` + `LocalOnlyPolicy.check(url, localOnly)` (pure JVM) already
  classify loopback/private/public and block non-loopback when local-only, and cleartext
  to public hosts — enforced inside `OpenAiCompatBackend` before every request.
- `ModelProfiles` are **budget presets** (small_local/medium_local/hosted), not providers.
- UI: `ModelEndpointCard` (onboarding) + `SettingsScreen` — no list, no switching.
- Vision path attaches the screenshot whenever observation mode asks for it; consent is
  only the global `localOnly` switch (the R4 gap).

## Tasks (each independently mergeable, R7)

| # | Task | Acceptance | Est. |
|---|---|---|---|
| **P2-1** | **Provider profile registry (data)** — `ProviderProfile` (id, label, baseUrl, modelName, kind LOCAL/CLOUD, `screenshotsConsented: Boolean = false`, keyRef); JSON persistence in prefs + `activeProviderId`; **per-profile keys** in `KeyStore` (`saveApiKey(id,…)`); **migration**: existing baseUrl/model/key become the `default` profile with current behavior byte-for-byte | Round-trip + migration unit tests; all existing settings/backend tests still pass unchanged; active profile drives backend construction | 12 h |
| **P2-2** | **Per-profile KeyStore + test connection** — multi-key storage, key never logged/serialized (R10), Test-connection button runs against the profile being edited | Tests: distinct keys per id, `toString`/logs contain no key material, connection test uses the edited profile | 6 h |
| **P2-3** | **Provider settings UI** — profile list + add/edit/delete/activate; D3 **shortlist templates** (Termux llama.cpp prefilled LOCAL, OpenRouter + generic OpenAI-compatible prefilled CLOUD); per-profile row **"Send screenshots to this provider" toggle, default OFF** for CLOUD (visible-but-disabled + explanation for LOCAL); `localOnly` stays the master switch (must be off before a CLOUD profile can be activated); existing remote-warning acknowledgment kept | UI state tests where JVM-testable; default state = no cloud screenshots (D7) asserted in tests | 12 h |
| **P2-4** | **Consent enforcement + audit evidence (closes R4)** — pure-JVM `VisionGate.canAttach(profile, localOnly, mode)`: screenshot attaches only when profile is LOCAL **or** `screenshotsConsented`; choke point in the backend/observation path; when blocked the run degrades to **text-only observation with an explicit in-record note** (never a crash, never silently "fine"); audit gains `provider_id`, `provider_kind`, `vision_consent` fields (writer + parser + viewer) | Exhaustive matrix tests (LOCAL/CLOUD × consent × localOnly × mode); audit round-trip test; no path attaches a CLOUD screenshot without consent — asserted | 10 h |
| **P2-5** *(optional, benchmark-gated)* | **Native tool-calls rung experiment (G10)** — request/response rung behind a default-OFF flag; harness compares content-JSON vs tool-call on the device; numbers land in `docs/BENCHMARKS.md`; **enablement is a separate later decision requiring those numbers + green tests** | Experiment output committed with labels (R5); flag default OFF; no behavior change unless explicitly enabled | 8 h |

Total reference estimate ≈ **46 h** (+8 h optional). Order: **P2-1 → P2-2 → P2-3 → P2-4 →
(P2-5)**. P2-5 may be cut without affecting Phase-2 acceptance.

## Phase-2 acceptance (summary)

1. P2-1…P2-4 code + tests + pasted CI output (R4): coverage gate stays ≥80, all suites green.
2. Migration preserves today's behavior (single existing endpoint keeps working untouched).
3. **Default = no cloud screenshots**; CLOUD without consent attaches nothing — proven by
   matrix tests (D7/R4 closure at the code level).
4. P2-5, if run: benchmark numbers labeled device/server/model/prompt-revision (R5).
5. Device evidence (provider switch + consent row visible, one run) — needs the phone
   (R6), same session can also close the open P1-9 / P1-1 audit items.

## Open decisions — need human answers

| ID | Decision | Options | My recommendation |
|---|---|---|---|
| **D17** | How a profile's LOCAL/CLOUD kind is set | (a) user picks at creation, templates preselect · (b) derived automatically from URL classifier, read-only · (c) derived + user override | **(a) with a classifier cross-check warning** — explicit user intent (it is a consent-adjacent label), URL logic only warns on mismatch (e.g. non-loopback marked LOCAL) |
| **D18** | Consent granularity | (a) per-provider persistent toggle (default off) · (b) per-run prompt every time · (c) both | **(a)** — matches D7 wording ("per-provider consent"); the existing one-time remote warning (c-lite) stays as-is; per-run prompts would recreate approval fatigue (R7) |

(D3 and D7 are already ratified from the Phase-1 approval — not re-asked here.)

## Approval requested

Reply with **“approve Phase 2”** (plus any decision overrides, e.g. “approve Phase 2,
D18=b”) and implementation starts with P2-1 → P2-2.
Until then: **no production code will be changed** (§29.5).

Carried open items (not blocking): P1-9 device smoke run; P1-1/P1-7 device audit file —
one phone session can close all three device-evidence items.
