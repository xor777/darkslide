#!/bin/bash
# Holds a finger still. With <out.png>, takes a screenshot while the finger is down.
source "$(dirname "$0")/emu-common.sh"
[ $# -ge 2 ] && [ $# -le 4 ] || usage "<x> <y> [ms, default 1500] [out.png]"
require_ours
MS="${3:-1500}"
if [ $# -lt 4 ]; then
  say "hold $1 $2 for $MS ms"
  adbs shell input swipe "$1" "$2" "$1" "$2" "$MS"
else
  say "hold $1 $2 for $MS ms, screenshot before release"
  adbs shell input motionevent DOWN "$1" "$2"
  trap 'adbs shell input motionevent UP "$1" "$2"' EXIT
  sleep "$(awk "BEGIN{print $MS/1000}")"
  "$(dirname "$0")/emu-shot.sh" "$4"
fi
