#!/usr/bin/env bash
# Offline demo: starts a local HTTP server, then feeds real commands into JDM.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

LOG="/tmp/jdm-demo-server.log"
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
cat > "$DEMO_HOME/commands.txt" <<EOF
# Every line is executed by the real parser.
add http://127.0.0.1:$PORT/slow.bin --name cinematic-download.bin
add http://127.0.0.1:$PORT/file.bin --name archive.zip
start all
list
status 2
pause 1
list
resume 1
EOF

echo "Demo server on port $PORT - state in $DEMO_HOME"
java Main.java \
    --home="$DEMO_HOME" \
    --download-dir="$DEMO_HOME/downloads" \
    --script="$DEMO_HOME/commands.txt" \
    --delay=1200
