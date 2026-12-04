# Running PhoneAgent with llama.cpp in Termux

A practical setup guide for the two model families this app is tuned for: **SmolVLM-500M**
(a tiny vision model that fits almost anything) and **Qwen2.5-VL** (a capable 2–4B
vision-language model). Everything runs on loopback (`http://127.0.0.1:8080/v1`) — the app's
default endpoint — so no traffic ever leaves the phone.

---

## 1. One-time Termux setup

```bash
pkg update && pkg install llama-cpp termux-api -y
termux-wake-lock        # without this, realme/ColorOS freezes Termux mid-generation
```

Put the model files somewhere durable, e.g. `/sdcard/Download/`.

---

## 2. Option A — SmolVLM-500M (tiny, runs on almost any phone)

SmolVLM ships as **two files**: the model GGUF **and** a vision projector (`mmproj`). Both
are required for image input; llama.cpp loads the projector with `--mmproj`.

```bash
cd /sdcard/Download

# Model (~0.5 GB, Q4_K_M) + projector — from the official ggml-org repo
curl -L -o SmolVLM-500M-Q4_K_M.gguf \
  https://huggingface.co/ggml-org/SmolVLM-500M-Instruct-GGUF/resolve/main/SmolVLM-500M-Instruct-Q4_K_M.gguf
curl -L -o SmolVLM-500M-mmproj.gguf \
  https://huggingface.co/ggml-org/SmolVLM-500M-Instruct-GGUF/resolve/main/mmproj-SmolVLM-500M-Instruct-Q8_0.gguf
```

Start the server:

```bash
llama-server -m /sdcard/Download/SmolVLM-500M-Q4_K_M.gguf \
  --mmproj /sdcard/Download/SmolVLM-500M-mmproj.gguf \
  --host 127.0.0.1 --port 8080 -c 8192 -t 4 --jinja
```

Notes:
- `-c 8192`: some SmolVLM builds need a context of at least 8k; 4096 can fail at load time.
- This model is very weak on multi-step plans. In the app, use **Observation → Text only**
  (screenshots cost tokens it cannot afford) and keep `max steps` low.
- With the model name containing `SmolVLM`/`500M`, the app's **Auto profile** selects the
  *Small local* preset: shorter prompt, 256 output tokens, 180 s timeout, temperature 0.1.

---

## 3. Option B — Qwen2.5-VL (2–4B, the recommended balance)

```bash
cd /sdcard/Download

# Example: Qwen2.5-VL-3B-Instruct Q4_K_M + its projector (BF16 mmproj is typical)
curl -L -o Qwen2.5-VL-3B-Q4_K_M.gguf \
  https://huggingface.co/unsloth/Qwen2.5-VL-3B-Instruct-GGUF/resolve/main/Qwen2.5-VL-3B-Instruct-Q4_K_M.gguf
curl -L -o Qwen2.5-VL-3B-mmproj.gguf \
  https://huggingface.co/unsloth/Qwen2.5-VL-3B-Instruct-GGUF/resolve/main/mmproj-BF16.gguf
```

Start the server:

```bash
llama-server -m /sdcard/Download/Qwen2.5-VL-3B-Q4_K_M.gguf \
  --mmproj /sdcard/Download/Qwen2.5-VL-3B-mmproj.gguf \
  --host 127.0.0.1 --port 8080 -c 8192 -t 4 --jinja
```

App settings for this model:
- **Observation → Vision** (or **Adaptive** — the tree-first mode that screenshots only
  when the accessibility tree is too thin). Set-of-marks stays on so the model picks node
  ids instead of raw pixels.
- **Model profile → Auto** resolves to *Medium local* on loopback (7 000-char prompt
  budget, 384 output tokens, 120 s timeout, temperature 0.2).

---

## 4. Verify the server

From Termux:

```bash
curl -s http://127.0.0.1:8080/v1/models
```

You should get JSON listing your model id. In the app: **Settings → Model endpoint →**
*Test connection* / *Fetch models* uses the same URL — pick the listed id as the
**Model name**. The app never guesses the id.

---

## 5. Optional: grammar-constrained JSON output

Small models occasionally emit broken JSON. llama.cpp can **constrain decoding** to the
app's action schema with a GBNF grammar (Settings → Inference → *Constrain JSON output*):

- The server must run **without `--jinja`** — llama.cpp disables the `grammar` field when
  `--jinja` is on. The generated Termux command in the app adapts automatically when the
  toggle is enabled.
- If a server rejects the field anyway (HTTP 400), the app detects it, drops the grammar
  for the rest of the run, and continues with the tolerant parser. Nothing breaks.
- The grammar only guarantees *structure* (one JSON object, known action names). Node ids,
  coordinates and safety checks are still validated by the parser and the policy engine —
  the grammar never bypasses them.

Restart the server without `--jinja` after enabling the toggle:

```bash
llama-server -m /sdcard/Download/model.gguf --mmproj /sdcard/Download/mmproj.gguf \
  --host 127.0.0.1 --port 8080 -c 8192 -t 4        # note: no --jinja
```

---

## 6. Troubleshooting

| Symptom | Likely cause | Fix |
|---|---|---|
| "Could not reach 127.0.0.1" | Server not running / wrong port | Check the llama-server log; port must match Settings (8080) |
| "did not respond within the timeout" | Model still loading, or too slow | Wait for load; lower `-t`/context; raise **Model timeout** in Settings; try a smaller quant |
| Vision fails with projector errors | `--mmproj` missing or for a different model | Use the projector shipped with the same model repo |
| Garbled screenshots / black images | Secure (FLAG_SECURE) screen | Expected — the app refuses to act blind on those screens |
| Speed collapses after a few minutes | Thermal throttling | Smaller quant (Q4_K_M), fewer threads, close other apps |
| Server dies when switching apps | Termux battery restriction | Exclude Termux from battery optimization; keep `termux-wake-lock` |
| Model rambles / invalid JSON | Tiny model, no constraint | Enable grammar (section 5) or lower temperature via a smaller profile |

## 7. How the app's model profiles map to these setups

| Profile | Prompt budget | Tree budget | Output tokens | Timeout | Temperature |
|---|---|---|---|---|---|
| Small local (0.5–1.5B) — SmolVLM-500M, Qwen2.5-1.5B | 4 500 chars | 1 800 chars | 256 | 180 s | 0.1 |
| Medium local (2–4B) — Qwen2.5-VL-3B, Qwen2.5-3B | 7 000 chars | 3 500 chars | 384 | 120 s | 0.2 |
| Hosted — any non-loopback endpoint | 12 000 chars | 6 000 chars | 512 | 60 s | 0.2 |
| Auto (default) | picks by endpoint + model name | | | | |

**Model timeout** in Settings overrides the profile's timeout (0 = profile default).
Steps and runtime limits are independent of the profile and always apply.
