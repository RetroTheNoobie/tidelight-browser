#!/usr/bin/env bash
# Unit tests of the Rust core: addresses, blocking, session, history, private mode.
set -euo pipefail
cd "$(dirname "$0")/../core"
python3 ../scripts/words.py
cargo test --locked
if command -v node > /dev/null; then node ../tests/youtube.js; node ../tests/privacy.js; node ../tests/vault.js; fi
