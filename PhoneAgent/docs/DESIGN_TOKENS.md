# CRADEL design tokens (cross-platform)

Status: **spec only**. Desktop implements these tokens in
`dev.phoneagent.desktop.gui.Theme` / `LogoRenderer`. Android and iOS are
**not rewritten** by this assignment (directive). Their current identity is
recorded under *Legacy mobile* so a later, approved pass can converge.

Shared identity means the same colours, type scale, orb states, motion
timings, and approval/suggestion patterns — not identical layouts.

## 1. Colour

### Desktop / target CRADEL identity

| Token | Hex | Use |
|---|---|---|
| `background` | `#0B0D12` | Near-black window fill |
| `panel` | `#12161F` | Header, status, side pane |
| `panelRaised` | `#181E2A` | Log, fields, cards |
| `border` | `#242C3D` | Controls |
| `borderSoft` | `#1B2230` | Hairlines |
| `cyan` | `#38E1FF` | Primary accent, idle/working orb, Run |
| `electricBlue` | `#4C7DFF` | Thinking, acting |
| `violet` | `#8B6CFF` | Restrained — approval pulse, second ring |
| `text` | `#E6EDF3` | Body |
| `textMuted` | `#8A94A6` | Secondary |
| `textDim` | `#5C6678` | Hints, paused orb |
| `success` | `#4AD991` | Completed |
| `warning` | `#F2B44E` | Approval required |
| `danger` | `#F26D7A` | Error / deny |

Glass fills: `panelRaised` at α≈200, used sparingly. No neon bloom, no
strobe.

### Legacy mobile (do not change without approval)

Android (`app` themes + `FloatingOrbController` + launcher vector):

| Token | Hex | Use |
|---|---|---|
| `ink` | `#080705` | Launcher background |
| `ember` | `#FFA13B` / `#FF9D36` | Accent, orb |
| `gold` | `#FFD179` | Phone-outline mark |

iOS: no custom colour assets today (SF Symbols / system). Treat desktop
tokens as the target if/when an iOS identity pass is approved.

## 2. Typography

| Role | Desktop | Notes |
|---|---|---|
| Title | SansSerif Bold 20 | Window header “CRADEL Desktop” |
| Heading | SansSerif Bold 14 | Buttons, card titles |
| Body | SansSerif 13 | Fields |
| Small | SansSerif 11 | Status, hints |
| Mono | Monospaced 13 / 11 | Activity + conversation log |

Android keeps Material3 defaults until a rewrite is approved. iOS keeps
SF Pro.

## 3. Spacing

`4 / 8 / 12 / 16 / 24` px (`Theme.SpacingXS…XL`). Desktop window minimum
880×560, default 1280×800. Side pane ~340 px. Do not freeze the UI on
long work — agent work is off the EDT.

## 4. Orb states

Mapped from real `GuiPhase` + `RunSnapshot.status` + live `ApprovalPrompt`
(`orbStateOf`, unit-tested). Never a simulated progress channel.

| State | Accent | Motion |
|---|---|---|
| IDLE | cyan | slow orbit (~0.012 rad/frame) |
| THINKING | electric blue | neural links brighter, medium orbit |
| WORKING | cyan | faster orbit, more particles |
| AWAITING_APPROVAL | violet | slow attention pulse (~1.4 s) |
| COMPLETED | success | brief flourish (`CompletedAnimMs` 1600) |
| ERROR | danger | almost still |
| PAUSED | textDim | timer stopped / subdued |

Frame interval: 33 ms (~30 fps). Timer runs only while the component is
displayable, reduced-motion is off, and the state is not PAUSED.
Reduced-motion: timer off, canonical still pose (`LogoRenderer.STATIC_ANGLE`).

## 5. Icons

Source of truth: `LogoRenderer` (Java2D) + SVG siblings.

| Asset | File (from `:desktop:generateDesktopAssets`) |
|---|---|
| Primary wordmark, dark | `logo-primary-dark.png` |
| Primary wordmark, light | `logo-primary-light.png` |
| Orb-only, dark / light | `logo-orb-dark.png` / `logo-orb-light.png` |
| Monochrome | `logo-mono-dark.png` / `logo-mono-light.png` |
| App icon | `icon-{16,32,48,64,128,256,512}.png` |
| Windows icon | `cradel.ico` (PNG-in-ICO, unsigned) |
| SVG | `logo-primary.svg`, `logo-orb.svg` |

16 px collapses to core + one ring so the mark stays readable. Mobile
apps may copy these files later; they are not wired into Android/iOS in
this assignment.

## 6. Navigation

Desktop: one window. Header (orb + title + model line) / split workspace
(conversation log | tabbed Activity, Suggestions, Permissions, Settings) /
task field + Run/Stop / status bar.

Android: existing Compose cockpit + optional floating ember orb — unchanged.
iOS: existing SwiftUI shell — unchanged.

## 7. Approval and suggestion patterns

- **Approval:** deny is the default (Deny focused, cancel → deny). The orb
  shows `AWAITING_APPROVAL` only while a live `ApprovalPrompt` exists.
  The dialog is the existing `ApprovalHandler` path; the GUI does not
  auto-approve.
- **Suggestions:** the GUI sends the same text commands as the CLI
  (`accept`, `dismiss`, `evidence`, `pause`, `mute`, …). `accept`
  prepares a `PreparedProposal` (`requiresApproval = true`). Running the
  plan is a separate explicit action that starts a new `AgentLoop` whose
  task is the plan text — per-action `GuardedActionRunner` approvals still
  apply. Nothing auto-executes.
- **Secrets:** API keys live in a password field / env; they never appear
  in the model line, activity log, or audit JSON.

## 8. Animation timing

| Token | Value |
|---|---|
| `OrbFrameMs` | 33 |
| `CompletedAnimMs` | 1600 |
| `AttentionPulseMs` | 1400 |

No flashing above a slow pulse. Weaker hardware: reduced-motion still
paints a full frame, it just does not tick.
