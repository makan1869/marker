#!/usr/bin/env bash
# Starts the packaged app (./gradlew :composeApp:createDistributable first) under a virtual display (xvfb-run)
# with a normal document and some pathological ones. Fails if the process exits early or logs an uncaught
# exception. Usage: scripts/smoke_test.sh [seconds-per-document]
set -u

# Software rendering: virtual displays usually have no GL, which only makes Skiko log a (handled) fallback.
export SKIKO_RENDER_API=SOFTWARE

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
app="$root/composeApp/build/compose/binaries/main/app/Marker/bin/Marker"
seconds="${1:-8}"
[[ "$seconds" =~ ^[1-9][0-9]*$ ]] || { echo "seconds-per-document must be a positive integer, got: $seconds" >&2; exit 2; }
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

[ -x "$app" ] || { echo "app image not found: $app (run ./gradlew :composeApp:createDistributable)" >&2; exit 2; }
command -v xvfb-run >/dev/null || { echo "xvfb-run is required" >&2; exit 2; }

python3 - "$work" <<'PY'
import sys, pathlib
w = pathlib.Path(sys.argv[1])
(w / "nested50.md").write_text("> " * 50 + "deep\n")
(w / "quotes3000.md").write_text(">" * 3000 + " a\n")
(w / "emphasis.md").write_text("*a " * 100_000)
PY

status=0
for doc in "$root/docs/sample.md" "$work/nested50.md" "$work/quotes3000.md" "$work/emphasis.md"; do
  log="$work/$(basename "$doc").log"
  xvfb-run -a -s "-screen 0 1280x1024x24" bash -c '
    "$1" "$2" >"$3" 2>&1 &
    pid=$!
    sleep "$4"
    if kill -0 "$pid" 2>/dev/null; then
      kill "$pid"; wait "$pid" 2>/dev/null
      exit 0
    fi
    echo "process exited early" >>"$3"
    exit 1
  ' _ "$app" "$doc" "$log" "$seconds"
  rc=$?
  if [ $rc -ne 0 ] || grep -qE 'Exception|StackOverflowError|OutOfMemoryError|^Caused by' "$log"; then
    echo "SMOKE FAILED for $(basename "$doc") (rc=$rc)"; cat "$log"; status=1
  else
    echo "smoke ok: $(basename "$doc")"
  fi
done
exit $status
