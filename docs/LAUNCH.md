# CRADEL launch kit

Drafts for the maintainer to review and post. Nothing here has been posted. Replace
links with the final release and video after testing; don't promise speed, offline
voice, universal banking detection or platform parity without evidence.

## X thread

**1/** I’m building CRADEL: an open-source Android and desktop agent that uses an
accessibility tree to navigate supported interfaces. Bring a compatible local model or
a cloud provider. Android APK + Windows installer: https://github.com/Panelv4/CRADEL

**2/** The design: observe → model proposes → policy / approval → act → observe again.
There’s a STOP control, and sensitive-app and password rules are built into the policy
layer—not just the prompt.

**3/** It’s early software. Banking detection is heuristic, not a guarantee; cloud
models and some speech services send data to their providers. Please test with
non-sensitive tasks and share device reports. Apache-2.0.

**4/** [Attach a real 20-second recording after following the demo plan below.]
What should we improve first: local setup, Android app compatibility, or desktop?

## r/LocalLLaMA

**Title:** CRADEL: an open-source Android accessibility agent with a local llama.cpp option

I’ve been building CRADEL, an Android-first agent that can use a configured model to
navigate supported interfaces. It reads an accessibility tree, proposes one action at
a time, and runs the action through policy and approval checks. A Kotlin/JVM desktop
shell is included too.

You can connect a local llama.cpp server in Termux after downloading compatible model
weights, or choose a remote provider. Local-only mode constrains model endpoint access;
speech and integrations have separate privacy considerations. The Android release is
a debug APK; this is early software, so please try non-sensitive tasks.

Code and downloads: https://github.com/Panelv4/CRADEL

I’d especially appreciate reproducible reports on model/device combinations, latency,
JSON action reliability and what breaks on your phone. Sensitive-app detection is
heuristic; please don’t test with real banking credentials or payment flows.

## Show HN

**Title:** Show HN: CRADEL – open-source Android and desktop accessibility agent

CRADEL connects a configurable model to Android Accessibility and a Kotlin/JVM desktop
runtime. It presents a structured UI tree, parses a proposed action, applies a policy
and approval gate, executes, and observes the next state. Local llama.cpp and supported
remote endpoints are options. There’s an Android debug APK and an unsigned Windows
installer in Releases.

This is early software. Accessibility events can be missing or noisy; a UI change
isn’t proof a task succeeded, and package-based sensitive-app detection can miss apps.
I’d value feedback on the policy boundary, device compatibility, and repeatable
performance measurements: https://github.com/Panelv4/CRADEL

## 20-second real-device demo plan

Record a **real** test device; don't fabricate footage, outcomes or performance numbers.
Use a test account, disable notifications, remove personal details and never show real
credentials, OTPs or banking data. Use the same build linked in the post.

| Time | Shot | On-screen caption |
|---|---|---|
| 0–3 s | Tap the orb and speak a simple request, or type it. | “An agent for your Android” |
| 3–10 s | Show a successful, non-sensitive multi-step task in Settings or a test app. | “Observe. Decide. Act.” |
| 10–16 s | Show a **reproducible** policy refusal using a controlled test fixture or denylisted test app. | “Policy checks before action” |
| 16–20 s | Show STOP and the repository URL. | “Open source · Bring your model” |

If the refusal can't be reproduced on camera, omit it rather than asserting it occurred.
Captions should distinguish a test app from a banking app. Export vertical and landscape
versions; include subtitles, no background music needed. Ask the maintainer to record
and approve footage before publishing.

## Distribution checklist

- Test the public APK download, onboarding and a demo task on a real phone.
- Link the exact release shown; label debug APK and unsigned Windows installer.
- Include provider/data and sensitive-screen caveats near any privacy or safety claim.
- Publish one native video and adapt the copy to each community's current rules.
- Answer early bug reports with device/OS/model details; never ask for credentials.
- Don't claim unique capabilities, star counts, comparisons, test counts or launch
  chronology unless checked against current primary evidence.
