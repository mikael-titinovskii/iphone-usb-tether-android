#!/usr/bin/env bash
# Usage: bash run.sh [test] [wait_seconds]; NORESET=1 skips the automatic USB reset.
set -uo pipefail

export A="$HOME/platform-tools/adb.exe"
if [ -z "${ADB_SERIAL:-}" ]; then
  S=$("$A" devices | awk 'NR > 1 && $2 == "device" { print $1; exit }')
else
  S="$ADB_SERIAL"
fi
export S
if [ -z "$S" ]; then
  echo "No adb device found"
  exit 2
fi
TEST="${1:-enumerate}"
WAIT="${2:-30}"
RESET_USB="${NORESET:-0}"

attached() { "$A" -s "$S" shell dumpsys usb 2>/dev/null | grep -q 'vendor_id=1452'; }

wait_for_attach() {
  for _ in $(seq 1 $((WAIT / 2 + 1))); do
    if attached; then return 0; fi
    sleep 2
  done
  echo "TIMEOUT: iPhone not attached"
  return 2
}

start_test() {
  "$A" -s "$S" shell am start -W -n net.spike.usbtether/.MainActivity -e test "$1" >/dev/null
  sleep 1
  "$A" -s "$S" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  XML=$("$A" -s "$S" shell cat /sdcard/ui.xml 2>/dev/null)
  python - "$XML" <<'PY'
import os, re, subprocess, sys
xml = sys.argv[1] if len(sys.argv) > 1 else ""
for m in re.finditer(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
    text = m.group(1).strip()
    if text and any(k in text.lower() for k in ("allow", "ok", "разреш")):
        x1, y1, x2, y2 = map(int, m.groups()[1:])
        x, y = (x1 + x2) // 2, (y1 + y2) // 2
        print("tapping", repr(text), "at", x, y)
        subprocess.run([os.environ["A"], "-s", os.environ["S"], "shell", "input", "tap", str(x), str(y)])
        break
else:
    print("no permission dialog found")
PY
  sleep 2
}

echo "waiting up to ${WAIT}s for iPhone on USB..."
wait_for_attach || exit 2
echo "iPhone attached"
"$A" -s "$S" shell dumpsys usb limit-power-transfer port0 true >/dev/null
"$A" -s "$S" shell am force-stop net.spike.usbtether
sleep 1

if [ "$RESET_USB" != "1" ] && [ "$TEST" != "reset" ]; then
  echo "resetting iPhone USB..."
  "$A" -s "$S" logcat -c
  start_test reset
  RESET_LOG=$("$A" -s "$S" logcat -d -s USBTETHER)
  echo "$RESET_LOG"
  if ! echo "$RESET_LOG" | grep -q 'USB reset result=0'; then
    echo "USB reset failed; refusing to start a test with stale mux state"
    exit 3
  fi
  sleep 2
  wait_for_attach || exit 2
  echo "iPhone re-attached"
  "$A" -s "$S" shell dumpsys usb limit-power-transfer port0 true >/dev/null
  "$A" -s "$S" shell am force-stop net.spike.usbtether
  sleep 1
fi

"$A" -s "$S" logcat -c
start_test "$TEST"
RUN_WAIT="${3:-2}"
[ "$TEST" = "vpn" ] && RUN_WAIT="${3:-8}"
[ "$TEST" = "sustained" ] && RUN_WAIT="${3:-70}"
sleep "$RUN_WAIT"
echo "=== USBTETHER LOG ==="
"$A" -s "$S" logcat -d -s USBTETHER | tail -80
