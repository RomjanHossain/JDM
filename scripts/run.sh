#!/usr/bin/env bash
# Convenience launcher. Equivalent to: java Main.java
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
exec java Main.java "$@"
