#!/bin/bash
# Boots the project's emulator headless. EMU_PORT picks the instance (default 5580); instances are read-only
# copies of one AVD, so several can run at once and nothing survives a restart. EMU_GPU=swiftshader_indirect picks the software renderer.
source "$(dirname "$0")/emu-common.sh"
GPU="${EMU_GPU:-host}"; LIMIT="${EMU_BOOT_TIMEOUT:-240}"
if is_online; then
  require_ours; say "$AVD is already running"
else
  if lsof -nP -iTCP:$PORT -sTCP:LISTEN >/dev/null 2>&1; then die "port $PORT is busy"; fi
  mkdir -p "$LOG_DIR"
  # At most EMU_MAX instances of the AVD run at once (each takes about 4.6 GB of the Mac's memory): wait for a free one.
  WAITED=0
  while [ "$(pgrep -f "qemu-system.*-avd $AVD" | wc -l | tr -d ' ')" -ge "${EMU_MAX:-4}" ]; do
    [ $WAITED -lt 900 ] || die "no free emulator for 15 minutes: others hold all ${EMU_MAX:-4}; try again later"
    [ $((WAITED % 60)) -ne 0 ] || say "all ${EMU_MAX:-4} emulators are busy, waiting for one to stop"
    sleep 5; WAITED=$((WAITED + 5))
  done
  say "booting $AVD on port $PORT, gpu $GPU, log $LOG_DIR/emulator.log"
  nohup "$EMULATOR_BIN" -avd "$AVD" -port $PORT -gpu "$GPU" -no-window -no-audio -no-boot-anim \
    -no-snapshot -read-only -memory "${EMU_MEMORY:-2048}" >"$LOG_DIR/emulator.log" 2>&1 </dev/null &
  echo $! >"$LOG_DIR/emulator.pid"
fi
PID="$(cat "$LOG_DIR/emulator.pid" 2>/dev/null || true)"
START=$SECONDS
until [ "$(adbs shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" = 1 ]; do
  if [ -n "$PID" ] && ! kill -0 "$PID" 2>/dev/null; then
    tail -20 "$LOG_DIR/emulator.log" >&2; die "the emulator exited"
  fi
  [ $((SECONDS - START)) -lt "$LIMIT" ] || die "no boot in $LIMIT s; run emu-down.sh, see the log"
  sleep 1
done
adbs shell svc power stayon true
adbs shell input keyevent KEYCODE_WAKEUP
adbs shell wm dismiss-keyguard
say "ready after $((SECONDS - START)) s"
echo "$SERIAL"
