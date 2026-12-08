#!/usr/bin/env bash
# Optional build: creates out/jdm.jar. You do NOT need this to run the project.
# Just run: java Main.java
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$ROOT/out/classes"

rm -rf "$ROOT/out"
mkdir -p "$OUT"

javac -encoding UTF-8 --release 21 -d "$OUT" "$ROOT"/*.java
jar --create --file "$ROOT/out/jdm.jar" --main-class Main -C "$OUT" .

echo "Built: $ROOT/out/jdm.jar"
