# Shared by the emu-*.sh scripts (sourced, not run). Everything is addressed to one serial.
set -euo pipefail
SDK="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
ADB_BIN="$SDK/platform-tools/adb"
EMULATOR_BIN="$SDK/emulator/emulator"
AVD="${EMU_AVD:-darkslide_api35}"   # the AVD of this project (docs/build.md says how to make it); EMU_AVD names another one
PORT="${EMU_PORT:-5580}"
SERIAL="emulator-$PORT"
APP=app.darkslide
LOG_DIR="${TMPDIR:-/tmp}"; LOG_DIR="${LOG_DIR%/}/darkslide-emulator-$PORT"

say() { echo "[$(basename "$0")] $*"; }
die() { say "error: $*" >&2; exit 1; }
adbs() { "$ADB_BIN" -s "$SERIAL" "$@"; }
is_online() { [ "$(adbs get-state 2>/dev/null || true)" = device ]; }
# Name of the AVD behind the serial, empty when there is none.
running_avd() { adbs emu avd name 2>/dev/null | head -1 | tr -d '\r' || true; }
require_ours() {
  is_online || die "$SERIAL is not running; start it with emu-up.sh"
  local name; name="$(running_avd)"
  [ "$name" = "$AVD" ] || die "$SERIAL is AVD '$name', not $AVD; leaving it alone"
}
usage() { echo "usage: $(basename "$0") $*" >&2; exit 2; }
