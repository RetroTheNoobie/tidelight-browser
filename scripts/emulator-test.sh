#!/usr/bin/env bash
# Installs dist/tidelight-browser.apk (or the APK given) on the running emulator and uses it like a person.
# TEST picks the script, tests/emulator.py if not set.
set -euo pipefail
cd "$(dirname "$0")/.."
result=0
python3 "${TEST:-tests/emulator.py}" "${1:-dist/tidelight-browser.apk}" || result=$?

# All pictures on one small sheet, also written to the log for people who can't download the artifact.
if ls dist/shots/*.png > /dev/null 2>&1; then
  command -v montage > /dev/null || (sudo apt-get update && sudo apt-get install -y imagemagick) > /dev/null 2>&1 || true
  if montage -label '%t' dist/shots/*.png -resize 340x -tile 7x -geometry +6+6 -quality 60 dist/sheet.jpg; then
    echo SHEET-BEGIN; base64 -w 3000 dist/sheet.jpg; echo SHEET-END
  fi
fi
exit "$result"
