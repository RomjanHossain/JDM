#!/usr/bin/env bash
# Offline animated demo. Starts a local HTTP server, then feeds real commands
# into JDM so the live dashboard can be watched.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

LOG="${TMPDIR:-/tmp}/jdm-demo-server.log"
java DemoServer.java 0 > "$LOG" 2>&1 &
SERVER_PID=$!
trap 'kill "$SERVER_PID" 2>/dev/null || true; rm -f "$LOG"' EXIT

for _ in $(seq 1 50); do
  grep -q '^PORT=' "$LOG" 2>/dev/null && break
  sleep 0.1
done
PORT="$(sed -n 's/^PORT=//p' "$LOG" | head -1)"
if [[ -z "$PORT" ]]; then
  echo "Demo server failed to start:" >&2
  cat "$LOG" >&2
  exit 1
fi

DEMO_HOME="$(mktemp -d)"
SUM="$(java ExpectedChecksum.java)"

cat > "$DEMO_HOME/commands.txt" <<EOF
# Scripted demo — every command is executed by the real parser.
add http://127.0.0.1:$PORT/slow.bin --name cinematic-download.bin
add http://127.0.0.1:$PORT/file.bin --name archive.zip --checksum $SUM
add http://127.0.0.1:$PORT/no-range.bin --name stream.bin
start all
list
status 2
pause 1
list
resume 1
history
EOF

echo "Demo server on port $PORT — state in $DEMO_HOME"
java Main.java \
  --home="$DEMO_HOME" \
  --download-dir="$DEMO_HOME/downloads" \
  --script="$DEMO_HOME/commands.txt" \
  --delay=1200
