#!/usr/bin/env bash
# Unit tests of the Rust core: addresses, blocking, session, history, private mode.
set -euo pipefail
cd "$(dirname "$0")/../core"
cargo test --locked
