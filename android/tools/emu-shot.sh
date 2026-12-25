#!/bin/bash
# Saves a PNG of the screen.
source "$(dirname "$0")/emu-common.sh"
[ $# -eq 1 ] || usage "<out.png>"
require_ours
adbs exec-out screencap -p >"$1"
[ "$(head -c 4 "$1" | tail -c 3)" = PNG ] || die "the screenshot is not a PNG: $1"
say "saved $1"
