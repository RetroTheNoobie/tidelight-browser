#!/usr/bin/env bash
# Installs dist/tidelight-browser.apk (or the APK given) on the running emulator and uses it like a person.
set -euo pipefail
cd "$(dirname "$0")/.."
exec python3 tests/emulator.py "${1:-dist/tidelight-browser.apk}"
