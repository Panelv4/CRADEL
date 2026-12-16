# Known limitations

- No in-APK llama.cpp. Local AI is Termux HTTP.
- Distributed execution **not verified** on physical phones/tablet.
- llama.cpp RPC is unauthenticated; we bind loopback only.
- 2 GB phones are excluded by the scheduler in the usual case.
- No tensor parallelism.
- No automatic worker reconnect.
- No DistAI binary vendored.
- Streaming TTFT is measured only when the provider speaks SSE; otherwise the default `completeStreaming` emits one delta after the full JSON.
- Voice in-app recognizer still uses the **system** engine (often cloud). Popup remains the fallback without RECORD_AUDIO.
- Duplex barge-in cancels TTS; it is not a local always-on model. Echo of our own speech is dropped in software.
- `set_alarm` / `create_event` launch AlarmClock / calendar insert intents. Launching is **not** proof. Tree postconditions still apply. Device E2E **UNVERIFIED**.
- Partial speech may **open** WhatsApp/Clock/Calendar. It never Send/saves.
- Calendar/Alarm verification is still accessibility-tree matching after the intent, not a provider read-back.
- WhatsApp “sent” requires recipient + body + a sent/delivered mark in the tree. Opening WhatsApp is not enough.
- Skydive comparison: **not measured**. No equivalent live session in this cut.
