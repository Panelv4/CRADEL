# Conversation engine + video-evidence audit

Evidence date: 2026-12-03. Code at the commit that lands this file.
Footage claims about WhatsApp / Calendar / Alarm **delivery** stay **UNVERIFIED**.

This is not a Skydive clone and not a chat-UI reskin. Conversation quality is
routing, context, honesty, and isolation — measured against the repo and the
recordings, not against undocumented competitor internals.

## 1. Executive summary

CRADEL already had a real chat-vs-task router (`ConversationIntentParser` +
`ChatRouter`): `CONVERSATION` cannot start `AgentService`; `DEVICE_TASK` cannot
degrade to a chat reply; `task:` is deterministic; ambiguous exploration asks
one question. Chat context already dropped task/notice rows
(`ConversationRepository.conversationOnly`).

What the recordings still showed, and what this cut addresses:

| Observation | Code finding | This cut |
|---|---|---|
| HTTP 400 `Tool choice is none, but model called a tool` | Chat path sends **no** `tools[]` and **no** `tool_choice`. The model still emitted a tool call. `ChatCompletionRequest` has `tools` but no `tool_choice`. | Detect the 400; retry once as content JSON with an explicit “do not call tools” turn. |
| HTTP 400 `attempted to call tool 'json'` | Same path. Prompt says “Return ONLY one JSON object”; some providers treat that as a function named `json`. | Same retry. No unregistered tool is executed (there is no json tool). |
| “Sent / created / set” in the chat ack | Model reply was shown verbatim before the loop verified anything. | `honestAck` rewrites premature-done language. Loop `Action.Done` can still claim success from the model summary — **not fixed**. |
| Advice / thinking-aloud starting tasks | Fallback `actionStart` and a `device_task` envelope treated “How would I…” as a command. | Deterministic advice/brainstorm guard **before** task routing. |
| Duplicate voice → two tasks | Overlay + recognizer can deliver the same transcript twice. Runtime is one-run-at-a-time, but two starts in sequence still happen. | `VoiceDedup` 1.5s window. Cancelled recognizer does not stop `AgentRuntime`. |
| Follow-up while generating | `sendMessage` returned early when `thinking`. | Cancel the chat job only; never `AgentRuntime.stop()`. |
| Whole transcript on every turn | Last 16 conversation rows, no summary. | Extractive compact: 8 recent + ≤400-char older summary. No extra model call. |

WhatsApp, Calendar, and Clock are **not** first-class tools. They are
accessibility actions (`open_app` / `tap` / `type_text`) inside `AgentLoop`.
A planned or running card is not proof of send/create/set.

## 2. Modules inspected

| Concern | Path |
|---|---|
| Intent + router | `core/agent/.../agent/ConversationIntent.kt` |
| Compact context | `core/agent/.../agent/ConversationContext.kt` (new) |
| Chat UI + voice | `app/.../ui/chat/AssistantScreen.kt`, `app/.../ui/voice/VoiceInput.kt` |
| History isolation | `app/.../data/ConversationRepository.kt` |
| LLM wire | `core/agent/.../llm/OpenAiCompatBackend.kt`, `GeminiBackend.kt`, `ChatModels.kt`, `ActionGrammar.kt` |
| Device loop | `core/agent/.../agent/AgentLoop.kt`, `TaskState.kt`, `PromptBuilder.kt` |
| One active run | `app/.../agent/AgentRuntime.kt` (`runId` UUID, `isRunning` gate) |
| Foreground run | `app/.../service/AgentService.kt` |
| Voice dedup | `core/agent/.../agent/VoiceDedup.kt` (new) |
| Pacing | `core/agent/.../agent/ActionSpeed.kt` (default **FAST**) |
| Profile / calendar count | `app/.../profile/ProfileSetup.kt` (event **count** only, never titles) |

No dedicated WhatsApp / Calendar / Alarm APIs exist on the execution path.

## 3. Baseline tests

Focused `:core:agent` tests are the source of truth for this cut. Full
device/emulator smoke is **not run** in this sandbox (no phone, no provider).

Do not treat compile success as workflow success.

## 4. Video observation → code path

User utterance → `AssistantScreen.sendMessage` / `handleSpoken`
→ `createBackend(..., grammar=null, schemaEnabled=false, toolCallsEnabled=false)`
→ `backend.complete` (OpenAI-compat or Gemini)
→ `ConversationIntentParser.parse` → `ChatRouter.route`
→ `ChatRoute.Reply` | `AskClarification` | `ProfileSetup` | `StartTask`
→ `StartTask` only then `AgentService.start` → `AgentRuntime.start` → `AgentLoop`.

Wake-word (`CRADEL do …`) bypasses the model and calls `beginDeviceTask`.

## 5. Root cause: `tool_choice is none`

**Confirmed in code, not guessed from the video alone.**

Chat completions set `toolCallsEnabled = false`, so the JSON body has no
`tools` array and no `tool_choice` field (`ChatCompletionRequest` does not
even declare `tool_choice`). Hosted providers still default tool choice to
`none`. When the model emits `tool_calls` anyway, the server returns HTTP 400
`Tool choice is none, but model called a tool`.

Previously that 400 surfaced as a chat **notice**. Nothing executed a tool
(none were dispatched). The failure was the turn, not a rogue tool.

Fix: `ActionGrammar.looksToolContractError` + one retry with content-only JSON.

## 6. Root cause: unregistered tool `json`

Same chat path. The system prompt requires `Return ONLY one JSON object`.
Some models call a function named `json` that was never listed in `tools[]`.
The server rejects with HTTP 400 `attempted to call tool 'json' which was not
in request.tools`.

CRADEL has no `json` tool and does not execute unknown functions.
`ChatCompletionResponse.actionJsonText` reads `tool_calls` **or** `content`;
the 400 happens before a body is parsed.

Same retry as §5.

## 7. Task isolation

`AgentRuntime` is one job at a time (`if (isRunning) return false`). Chat
refuses to replace a non-idle run. `conversationOnly` drops `KIND_TASK` /
`KIND_NOTICE` from the next chat prompt.

That is **process** isolation, not **slot** isolation. Two WhatsApp
recipients (Shreya vs Ray) are only as separate as two successive runs and
whatever `TaskAnchors` extracted from the task string. There is no per-task
recipient/body/time object the planner must fill. Duplicate recognizer
finals could start run B after run A finished — `VoiceDedup` addresses that
window, not a second concurrent loop.

## 8. WhatsApp ordering and verification

**UNVERIFIED.** No send API. Success is `Action.Done.summary` from the model
after UI steps. Opening WhatsApp or tapping send is not proof the message
exists for the named recipient with the named body.

Planner/executor order (type before send) is still prompt + model, not a
hard pre-send postcondition.

## 9. Calendar creation and verification

**UNVERIFIED.** Profile calendar permission stores an **event count**, not
titles. Creating “hi” today 7:00 PM is the same accessibility loop. No
read-back of the Calendar provider.

## 10. Alarm creation and verification

**UNVERIFIED.** No Clock/Alarm API. “4:00 PM” is passed through as user
text; this cut **does not** rewrite it to 04:00. The loop can still type
04:00 if the model chooses to. No postcondition that the enabled alarm is
16:00.

## 11. Voice lifecycle

`rememberConversationVoice` uses in-app `SpeechRecognizer` when RECORD_AUDIO
is granted (system popup otherwise). Partials prefetch `open_app` only.
Beginning-of-speech stops TTS and cancels the **chat** HTTP call, not
`AgentRuntime`. Duplex restarts listening after a final. TTS starts on the
first completed sentence of the streamed `"reply"` field.

Cancel → `Voice input cancelled.` That string no longer becomes a blocking
error. Duplicate finals are dropped for 1500ms. Echo of our own TTS is
dropped. This is still the system recognizer (often cloud), not a local
speech-to-speech model.

Skydive bake-off: **not measured**.

## 12. UI / Autopilot

Unchanged. Autopilot idle runs remain preemptible. STOP still fans into
`StopStore` → `AgentRuntime.stop()`. Duplicate task cards in footage were
not proven to be two live runs; they may be transcript rows. Not rebuilt.

## 13. Changes implemented

- `ActionGrammar.looksToolContractError`
- `OpenAiCompatBackend.complete` — tool-contract 400 retry (content JSON)
- `GeminiBackend.generate` — same class of 400, drop tools/schema, retry once
- `ConversationContext` — compact history, pending slot, advice/brainstorm, topic switch
- `ConversationIntentParser` — advice guard, pending-slot fill, `honestAck`
- `AssistantScreen` — compact prompt, interruptible chat job, voice cancel ≠ task stop
- `VoiceDedup`

## 14. Tests added

- `ConversationContextTest`
- `VoiceDedupTest`
- `ConversationIntentParserTest` — advice, honest ack, 4:00 PM slot, topic switch
- `OpenAiCompatBackendTest` — both recorded 400 strings + retry bodies

## 15–17. Results

- Focused JVM tests: see the gradle run on this commit.
- Device/emulator recordings: **not run**.
- WhatsApp / Calendar / Alarm E2E: **not run** / **UNVERIFIED**.

## 18. Remaining issues

- `AgentLoop` `Action.Done` still trusts the model summary (false “sent”).
- No structured slots (recipient, body, date, 16:00 vs 04:00) with postconditions.
- No streaming tokens; interrupt is cancel-and-replace of the chat HTTP call.
- Voice is still a recognizer popup.
- `tool_choice` is still absent from the request schema (retry, not a new field).
- Footage HTTP 400s are reproduced as **fixtures**, not against the live provider.

## 19. Measured before/after

No live-provider reliability rate is claimed. Unit tests encode the two 400
strings and the routing guards. That is not a task-success percentage.

## 20. Next three tasks (highest value)

1. **Postcondition gate on `Action.Done`** — refuse “sent/created/set” unless
   the UI tree (or a real API) shows the fact. Report “attempted; not verified”.
2. **Typed task slots** — recipient / body / date / time (store 16:00 for
   4:00 PM) per `runId`; never mix Shreya with Ray.
3. **Hard type-before-send / create-then-read-back** in the executor, not
   only in the prompt.
