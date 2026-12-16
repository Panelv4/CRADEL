# Checkpoint 2 experiments (spikes)

Each spike is compiled with the app target (CI proves it builds) but **never
auto-executed**. Status is stated inside each file and mirrored in
`../../../docs/audits/CRADEL_IOS_API_CONTRACTS.md` §2.1. Nothing here has been run on a device —
running these on hardware is the first item of the roadmap.

| Spike | Question | Expected observation | Status |
|---|---|---|---|
| `ScreenObservationSpike.swift` | Does the iOS 27 ScreenCaptureKit picker yield full-display frames? | system consent picker → stream while other apps are visible; OS indicator shown | NOT RUN — device-required |
| `AppIntentsSpike.swift` | Can the app expose Start/Stop to Shortcuts/Siri? | intents appear in Shortcuts app; perform() runs | NOT RUN — device-required |
| `ShortcutsSpike.swift` | Does `shortcuts://run-shortcut` run headlessly with input? | shortcut runs after the app returns; input received | NOT RUN — device-required (UNKNOWN #1) |
| `NotificationApprovalSpike.swift` | Background Approve/Deny handling and time budget | action handled without foregrounding; default-deny on expiry | NOT RUN — simulator/device manual (UNKNOWN #2) |
| `ModelIntegrationSpike.swift` | Real endpoint round-trip with a user-provided URL/key | one JSON action reply; 404 maps to a readable error | NOT RUN — needs a live endpoint (wire logic is unit-tested in CRADELKitTests) |
