#!/bin/bash
# Taps at a point in screen pixels.
source "$(dirname "$0")/emu-common.sh"
[ $# -eq 2 ] || usage "<x> <y>"
require_ours
say "tap $1 $2"
adbs shell input tap "$1" "$2"
