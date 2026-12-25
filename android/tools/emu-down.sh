#!/bin/bash
# Stops the project's emulator and no other.
source "$(dirname "$0")/emu-common.sh"
PID="$(cat "$LOG_DIR/emulator.pid" 2>/dev/null || true)"
# The saved pid counts only while it still belongs to our AVD.
ours() { [ -n "$PID" ] && ps -p "$PID" -o command= 2>/dev/null | grep -q -- "-avd $AVD"; }
if is_online; then
  require_ours; say "stopping $SERIAL"; adbs emu kill >/dev/null || true
elif ours; then
  say "$SERIAL does not answer; stopping process $PID"; kill "$PID"
else
  say "$SERIAL is not running"; exit 0
fi
for _ in $(seq 40); do
  if ! is_online && ! ours; then rm -f "$LOG_DIR/emulator.pid"; say "stopped"; exit 0; fi
  sleep 1
done
die "still running after 40 s"
