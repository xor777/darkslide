#!/bin/bash
# Installs (or updates) an APK.
source "$(dirname "$0")/emu-common.sh"
[ $# -eq 1 ] || usage "<apk>"
[ -f "$1" ] || die "no such file: $1"
require_ours
say "installing $1"
adbs install --no-incremental -r -t "$1"
