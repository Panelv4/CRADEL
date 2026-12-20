# CRADEL-Train v0 — dataset card

**Task:** step-level UI automation supervision for the CRADEL agent family —
`(task, screen observation, history) → exactly one action JSON`, conformant to
`shared/contract/action-schema.json` and `shared/contract/prompt-contract.md`.

## Splits and sizes

Built by `scripts/02_prepare_dataset.py` from raw session logs in `data/raw/`
(default: the synthetic corpus in `data/samples/`). Deterministic episode-level
splits: **90% train / 5% val / 5% test**, keyed on `sha256(episode_id + seed)`.
Every build writes `out/manifest.json` with per-file sha256 hashes and scrub/drop
counts — datasets without a manifest are not valid CRADEL-Train builds.

## Sources & provenance

Each episode carries `provenance.source` + `provenance.consent`
(`synthetic` | `consented-emulator` | `consented-device`). Episodes without
provenance are rejected at build time. v0 ships only **synthetic** episodes so the
pipeline is runnable and the data is unambiguously clean; real device/emulator
episodes may be added later only with consent and after scrubbing.

## Privacy scrubbing (fail closed)

- **Redacted patterns:** emails, phone-like numbers, card-like digit runs,
  API tokens (`ghp_`, `sk-`, `AKIA…`, bearer-like), long opaque secrets.
- **Credential fields:** any node with `password: true` has its text redacted and
  the episode is dropped if a password field was *acted on*.
- **Blocklist:** episodes touching banking / password / payment / crypto apps or
  screens (package or label match) are **dropped entirely**, not scrubbed —
  consistent with CRADEL's public safety stance ("don't rely on it for banking,
  passwords or payments").
- Scrubbing is regex-heuristic. It can miss things. Review first-party data before
  training; `--strict` drops any episode whose redaction rate exceeds a threshold.

## Known limits

- Screen trees are flattened and bounded; long lists are truncated at the Nth node.
- `thought` targets come from the annotator/demonstrator and are not verifiable
  truth — they supervise style (≤12 words), not factuality.
- Class balance follows natural task distribution; the action histogram is printed
  by the build script so imbalances (usually `tap_node` dominance) are visible.

## License & redistribution

Synthetic episodes in this repo: Apache-2.0, same as the repository. Any future
first-party episodes: do not redistribute without the consent terms of capture.
