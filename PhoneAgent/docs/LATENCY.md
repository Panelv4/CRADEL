# Latency path (honest)

This is **not** a Skydive clone and has **not** been timed against Skydive.

What this cut actually changes:

1. Partial speech may `open_app` WhatsApp / Clock / Calendar while the user is
   still talking. It never Send, never `set_alarm`, never saves a calendar row.
2. On a committed alarm/event with an unambiguous clock time, step 0 is
   `set_alarm` / `create_event` (Android intents) instead of a tap loop.
3. TTS starts at the first sentence boundary of the streamed `"reply"` field.
4. Beginning-of-speech stops TTS and cancels the chat HTTP call, not the
   device run. Send still requires recipient + typed body + visible body.

Still serial, still system STT (often cloud), still UNVERIFIED on a phone.
`T_voice` / `T_first_act` / `T_done` are not filled in.
