#!/usr/bin/env bash
# P1-9 — phone-only smoke proof: scripted, no-babysitting device run.
#
# start app -> enter task -> Start task -> real multi-step run -> STOP ->
# screenshots + audit tarball + REPORT.md (rule R6: the screenshots and the
# pulled audit ARE the evidence; the report never claims more than they show).
#
# Usage:
#   ./scripts/device_smoke.sh ["task text"]        # default: Open the Settings app
#
# Env:
#   APK         default dist/PhoneAgent-debug.apk (skipped if absent and the
#               app is already installed)
#   STEPS       screenshot count, default 10
#   STEP_DELAY  seconds between screenshots, default 12 (a real model step is
#               ~30-60 s on-device; raise for slow models)
#   SMOKE_OUT   output dir, default smoke-artifacts/<utc-timestamp>
#
# Needs: adb + a connected device/emulator with the phone unlocked, python3.
# Exit 0 only when evidence was collected (>=3 screenshots + non-empty audit);
# the task outcome itself is reported honestly as COMPLETED / not completed /
# UNKNOWN inside REPORT.md.

set -euo pipefail

PKG="dev.phoneagent"
TASK="${1:-Open the Settings app}"
APK="${APK:-dist/PhoneAgent-debug.apk}"
STEPS="${STEPS:-10}"
STEP_DELAY="${STEP_DELAY:-12}"
OUT="${SMOKE_OUT:-smoke-artifacts/$(date -u +%Y%m%dT%H%M%SZ)}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

command -v adb >/dev/null || { echo "adb not found" >&2; exit 2; }
command -v python3 >/dev/null || { echo "python3 not found" >&2; exit 2; }
adb get-state >/dev/null 2>&1 || { echo "no adb device — connect the phone (adb devices)" >&2; exit 2; }

mkdir -p "$OUT/screenshots"
log() { printf '[smoke] %s\n' "$*"; }

# --- 1. install -------------------------------------------------------------
if [ -f "$APK" ]; then
  log "installing $APK"
  adb install -r "$APK" >/dev/null
else
  log "APK $APK not found — assuming $PKG is already installed"
  adb shell pm path "$PKG" >/dev/null || { echo "app not installed" >&2; exit 2; }
fi

# --- 2. runtime grants (best effort; each failure is logged, never hidden) --
grant() { adb shell pm grant "$PKG" "$1" >/dev/null 2>&1 && log "granted $1" || log "grant skipped: $1"; }
grant android.permission.RECORD_AUDIO
grant android.permission.CAMERA
grant android.permission.POST_NOTIFICATIONS
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 \
  && log "granted SYSTEM_ALERT_WINDOW" || log "grant skipped: SYSTEM_ALERT_WINDOW"

# --- 3. launch + navigate to the Task tab ----------------------------------
log "launching $PKG"
adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb shell am start -n "$PKG/.MainActivity" >/dev/null
sleep 4

dump_ui() { adb exec-out uiautomator dump /dev/tty 2>/dev/null || adb shell uiautomator dump /dev/tty; }

tap_text() {
  local xy
  xy="$(dump_ui | python3 "$SCRIPT_DIR/smoke_ui.py" find "$1")" || {
    log "UI node not found: $1"; return 1; }
  # shellcheck disable=SC2086
  adb shell input tap $xy
  log "tapped '$1' at $xy"
}

# Task tab (default tab is Setup on first launch)
tap_text "Task" || true
sleep 1

# --- 4. enter the task and start -------------------------------------------
if tap_text "What should PhoneAgent do?"; then
  sleep 1
  adb shell input text "${TASK// /%s}"
  log "typed task: $TASK"
  sleep 1
else
  log "task field not found — trying to type anyway"
  adb shell input text "${TASK// /%s}"
fi
tap_text "Start task" || tap_text "Start task (dry run)" || {
  echo "could not find the Start button — aborting (no evidence possible)" >&2; exit 3; }

# --- 5. screenshot loop (no babysitting: the script drives everything) ------
log "capturing $STEPS screenshots, one every ${STEP_DELAY}s"
for i in $(seq 1 "$STEPS"); do
  sleep "$STEP_DELAY"
  adb exec-out screencap -p > "$OUT/screenshots/step-$(printf '%02d' "$i").png" 2>/dev/null || true
  log "step screenshot $i/$STEPS"
done

# --- 6. stop the run --------------------------------------------------------
if tap_text "STOP"; then
  log "STOP tapped"
else
  log "STOP not visible (run may have finished already)"
fi
sleep 3

# --- 7. pull the audit ------------------------------------------------------
log "pulling audit via run-as $PKG"
if adb exec-out run-as "$PKG" sh -c 'cd files && tar cf - audit' > "$OUT/audit.tar" 2>/dev/null \
   && [ -s "$OUT/audit.tar" ]; then
  log "audit tarball: $OUT/audit.tar ($(wc -c < "$OUT/audit.tar") bytes)"
else
  log "audit pull FAILED (see above) — report will say UNKNOWN"
  rm -f "$OUT/audit.tar"
fi

# --- 8. REPORT.md (evidence-derived only, R5/R6) ---------------------------
MODEL="$(adb shell getprop ro.product.model | tr -d '\r')"
SDK="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
DEVICE_LABEL="$(adb shell getprop ro.product.manufacturer | tr -d '\r') $MODEL"
python3 "$SCRIPT_DIR/smoke_ui.py" report --dir "$OUT" \
  --model "$MODEL" --sdk "$SDK" --device "$DEVICE_LABEL"

SHOTS=$(find "$OUT/screenshots" -name '*.png' 2>/dev/null | wc -l | tr -d ' ')
if [ "$SHOTS" -ge 3 ] && [ -f "$OUT/audit.tar" ]; then
  log "EVIDENCE OK: $SHOTS screenshots + audit — see $OUT/REPORT.md"
  exit 0
fi
log "EVIDENCE INCOMPLETE: screenshots=$SHOTS audit=$([ -f "$OUT/audit.tar" ] && echo yes || echo no) — see $OUT/REPORT.md"
exit 4
