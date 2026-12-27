#!/bin/bash
# Stops the project's emulator and no other.
source "$(dirname "$0")/emu-common.sh"
PID="$(cat "$LOG_DIR/emulator.pid" 2>/dev/null || true)"
# The saved pid counts only while it still belongs to our AVD on our port.
ours() { [ -n "$PID" ] && ps -p "$PID" -o command= 2>/dev/null | grep -- "-avd $AVD" | grep -q -- "-port $PORT"; }
if is_online; then
  require_ours; say "stopping $SERIAL"; adbs emu kill >/dev/null || true
elif ours; then
  say "$SERIAL does not answer; stopping process $PID"; kill "$PID"
else
  say "$SERIAL is not running"; exit 0
fi
# An emulator that has run for an hour or more may ignore the console and the first signal. Its process gets a signal
# after 20 s and is ended after 40 s: it is a read-only copy, nothing is lost with it.
for n in $(seq 60); do
  if ! is_online && ! ours; then rm -f "$LOG_DIR/emulator.pid"; say "stopped"; exit 0; fi
  if ours; then
    [ "$n" -ne 20 ] || { say "still running; signalling process $PID"; kill "$PID" 2>/dev/null || true; }
    [ "$n" -ne 40 ] || { say "still running; ending process $PID"; kill -9 "$PID" 2>/dev/null || true; }
  fi
  sleep 1
done
die "still running after 60 s"
