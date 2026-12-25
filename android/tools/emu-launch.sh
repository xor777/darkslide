#!/bin/bash
# Starts the main activity of app.darkslide; arguments go to "am start", e.g. --es film cs800t
source "$(dirname "$0")/emu-common.sh"
require_ours
ACT="$(adbs shell cmd package resolve-activity --brief -a android.intent.action.MAIN \
  -c android.intent.category.LAUNCHER "$APP" | tr -d '\r' | tail -1)"
case "$ACT" in "$APP"/*) ;; *) die "$APP has no launcher activity (is it installed?): $ACT" ;; esac
EXTRAS=""
[ $# -eq 0 ] || EXTRAS="$(printf ' %q' "$@")"
say "starting $ACT$EXTRAS"
OUT="$(adbs shell "am start -W -n '$ACT'$EXTRAS" 2>&1)"
echo "$OUT"
if echo "$OUT" | grep -q '^Error'; then exit 1; fi
