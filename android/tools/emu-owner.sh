#!/bin/bash
# Gives the emulator the metrics of the owner's phone (1440 x 3168 px at density 720: 320 x 704 dp, 4.5 px per dp),
# or puts its own back with "reset". The app must be started again afterwards.
source "$(dirname "$0")/emu-common.sh"
require_ours
if [ "${1:-}" = reset ]; then adbs shell wm size reset; adbs shell wm density reset
  adbs shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton >/dev/null 2>&1; say "emulator metrics restored"
else adbs shell wm size 1440x3168; adbs shell wm density 720
  adbs shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural >/dev/null 2>&1; sleep 2; say "owner's phone: 320 x 704 dp at 4.5 px per dp"; fi
