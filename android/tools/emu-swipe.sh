#!/bin/bash
# Swipes between two points in screen pixels.
source "$(dirname "$0")/emu-common.sh"
[ $# -ge 4 ] && [ $# -le 5 ] || usage "<x1> <y1> <x2> <y2> [ms, default 300]"
require_ours
say "swipe $1 $2 -> $3 $4 in ${5:-300} ms"
adbs shell input swipe "$1" "$2" "$3" "$4" "${5:-300}"
