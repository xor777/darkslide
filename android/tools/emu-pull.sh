#!/bin/bash
# Copies a file out of the app's external files folder.
source "$(dirname "$0")/emu-common.sh"
[ $# -eq 2 ] || usage "<file in the app's external files folder> <out>"
require_ours
say "pulling $1"
adbs pull "/sdcard/Android/data/$APP/files/$1" "$2"
