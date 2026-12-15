#!/usr/bin/env bash
# PhoneAgent × llama.cpp — P2-5 tool-calls experiment (G10).
#
# Compares TWO request shapes against the same server/model with the same prompt
# and output budget, so the only variable is the rung:
#   A. content-JSON  — response_format json_schema (the app's default path)
#   B. tool-calls    — tools[] + tool_choice (the experiment rung)
#
# For each arm it measures request latency and whether the reply yields a valid
# action JSON (from `content` or from `tool_calls[].function.arguments`).
#
# Usage:
#   ./toolcall_benchmark.sh --user "Open Settings"
#   ./toolcall_benchmark.sh --user "Open Settings" --n 5 --json-out tc.json --md-out tc.md
#
# Env: BASE_URL (default http://127.0.0.1:8080/v1), MODEL (default LFM2.5-VL),
#      DEVICE (label for the report; set on the phone).
# Needs: python3 (stdlib only). Exit 0 when BOTH arms produced >=1 valid action.
#
# Labels: numbers written here are [VERIFIED] measurements of THIS run; absent
# a run, docs/BENCHMARKS.md keeps the suite [UNKNOWN] / unmeasured.

set -u
BASE_URL="${BASE_URL:-http://127.0.0.1:8080/v1}"
MODEL="${MODEL:-LFM2.5-VL}"
N="${N:-3}"
USER_PROMPT=""
JSON_OUT=""
MD_OUT=""
DEVICE="${DEVICE:-unknown — set DEVICE='<phone/model>' when running on the phone}"

while [ $# -gt 0 ]; do
  case "$1" in
    --user) USER_PROMPT="$2"; shift 2 ;;
    --n) N="$2"; shift 2 ;;
    --json-out) JSON_OUT="$2"; shift 2 ;;
    --md-out) MD_OUT="$2"; shift 2 ;;
    -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
    *) echo "unknown arg: $1" >&2; exit 2 ;;
  esac
done

[ -n "$USER_PROMPT" ] || { echo "--user <prompt> is required" >&2; exit 2; }
command -v python3 >/dev/null || { echo "python3 not found" >&2; exit 2; }

export BASE_URL MODEL N USER_PROMPT JSON_OUT MD_OUT DEVICE
python3 - <<'PYEOF'
import datetime, json, os, re, sys, time, urllib.error, urllib.request

BASE_URL = os.environ["BASE_URL"].rstrip("/")
MODEL = os.environ["MODEL"]
N = int(os.environ["N"])
USER_PROMPT = os.environ["USER_PROMPT"]
JSON_OUT = os.environ.get("JSON_OUT") or ""
MD_OUT = os.environ.get("MD_OUT") or ""
DEVICE = os.environ.get("DEVICE", "unknown")

SYSTEM = ("You are a phone UI agent. Reply with exactly one JSON action: "
          '{"thought":"...","action":"<one of tap,swipe,scroll,type_text,press,'
          'open_app,open_url,wait,ask_user,done,fail>","params":{...}}')
SCHEMA = {
    "type": "object",
    "properties": {
        "thought": {"type": "string"},
        "action": {"type": "string", "enum": ["tap", "tap_node", "swipe", "scroll",
                                              "type_text", "press", "open_app",
                                              "open_url", "wait", "ask_user",
                                              "done", "fail"]},
        "params": {"type": "object", "additionalProperties": True},
    },
    "required": ["action", "params"],
    "additionalProperties": False,
}
ACTIONS = set(SCHEMA["properties"]["action"]["enum"])

def post(payload):
    req = urllib.request.Request(
        BASE_URL + "/chat/completions",
        data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json"}, method="POST")
    started = time.monotonic()
    with urllib.request.urlopen(req, timeout=180) as resp:
        body = json.loads(resp.read().decode())
    return (time.monotonic() - started) * 1000.0, body

def extract_action(body):
    """Returns (action_or_None, source) — content first, tool args fallback."""
    try:
        msg = body["choices"][0]["message"]
    except Exception:
        return None, "none"
    content = msg.get("content")
    if isinstance(content, str) and content.strip():
        text = content
        source = "content"
    else:
        calls = msg.get("tool_calls") or []
        if not calls:
            return None, "none"
        text = calls[0].get("function", {}).get("arguments") or ""
        source = "tool_calls"
    m = re.search(r"\{.*\}", text, re.S)
    if not m:
        return None, source
    try:
        parsed = json.loads(m.group(0))
    except Exception:
        return None, source
    action = parsed.get("action")
    return (action, source) if action in ACTIONS else (None, source)

def arm_content():
    return {
        "model": MODEL,
        "messages": [{"role": "system", "content": SYSTEM},
                     {"role": "user", "content": USER_PROMPT}],
        "temperature": 0.2, "max_tokens": 400,
        "response_format": {"type": "json_schema",
                            "json_schema": {"name": "phoneagent_action",
                                            "schema": SCHEMA, "strict": True}},
    }

def arm_toolcalls():
    return {
        "model": MODEL,
        "messages": [{"role": "system", "content": SYSTEM},
                     {"role": "user", "content": USER_PROMPT}],
        "temperature": 0.2, "max_tokens": 400,
        "tools": [{"type": "function",
                   "function": {"name": "phoneagent_action",
                                "description": "Return the next UI action.",
                                "parameters": SCHEMA}}],
        "tool_choice": "auto",
    }

def run_arm(name, builder):
    latencies, valid, sources, errors = [], 0, [], []
    for _ in range(N):
        try:
            ms, body = post(builder())
        except Exception as exc:
            errors.append(str(exc))
            continue
        latencies.append(ms)
        action, source = extract_action(body)
        if action:
            valid += 1
            sources.append(source)
    return {
        "arm": name,
        "runs": len(latencies),
        "valid_actions": valid,
        "avg_ms": round(sum(latencies) / len(latencies), 1) if latencies else None,
        "min_ms": round(min(latencies), 1) if latencies else None,
        "max_ms": round(max(latencies), 1) if latencies else None,
        "sources": sources,
        "errors": errors,
    }

content = run_arm("content_json", arm_content)
toolcalls = run_arm("tool_calls", arm_toolcalls)
result = {
    "meta": {
        "generated": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "base_url": BASE_URL, "model": MODEL, "device": DEVICE,
        "n_per_arm": N, "user_prompt": USER_PROMPT,
        "labels": {"numbers": "VERIFIED (this run)", "suite_before_run": "UNKNOWN/unmeasured"},
    },
    "arms": [content, toolcalls],
}
if JSON_OUT:
    with open(JSON_OUT, "w") as fh:
        json.dump(result, fh, indent=2)
        fh.write("\n")

lines = [
    "# P2-5 tool-calls experiment (G10)",
    "",
    f"- generated: {result['meta']['generated']}",
    f"- device: {DEVICE} | server: {BASE_URL} | model: {MODEL}",
    f"- n per arm: {N} | prompt: {USER_PROMPT!r}",
    "",
    "| arm | runs | valid actions | avg ms | min ms | max ms | reply sources |",
    "|---|---|---|---|---|---|---|",
]
for arm in (content, toolcalls):
    src = ",".join(arm["sources"]) or "-"
    lines.append(
        f"| {arm['arm']} | {arm['runs']} | {arm['valid_actions']} | "
        f"{arm['avg_ms'] if arm['avg_ms'] is not None else '-'} | "
        f"{arm['min_ms'] if arm['min_ms'] is not None else '-'} | "
        f"{arm['max_ms'] if arm['max_ms'] is not None else '-'} | {src} |"
    )
lines += ["", "Numbers are [VERIFIED] for this run only; re-run to update."]
md = "\n".join(lines) + "\n"
if MD_OUT:
    with open(MD_OUT, "w") as fh:
        fh.write(md)
print(md)

ok = content["valid_actions"] >= 1 and toolcalls["valid_actions"] >= 1
sys.exit(0 if ok else 1)
PYEOF
