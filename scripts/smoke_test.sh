#!/usr/bin/env bash
# Starts the packaged app (./gradlew :composeApp:createDistributable first) under a virtual display (xvfb-run)
# with a normal document and some pathological ones. Fails if the process exits early, logs an uncaught
# exception / stack overflow / out-of-memory error / composition error, or (for the documents that must be
# displayed) does not report that the document loaded. Usage: scripts/smoke_test.sh [seconds-per-document]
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
# Closed (balanced) emphasis nested 5000 levels deep: parses fine but used to overflow the stack when rendered.
(w / "closed_nesting.md").write_text("*a " * 5000 + "a* " * 5000 + "\n")
(w / "closed_strong_links.md").write_text("**a [b " * 3000 + "c](x.md) a** " * 3000 + "\n")
PY

# Documents that must end up displayed (the app prints "Marker: loaded <name> (<n> blocks)" with marker.smoke).
must_load=" sample.md nested50.md closed_nesting.md closed_strong_links.md "

# Lines that mean something went wrong.
bad='^Exception in thread|^Caused by|StackOverflowError|OutOfMemoryError|Error was captured in composition'

status=0
for doc in "$root/docs/sample.md" "$work/nested50.md" "$work/quotes3000.md" "$work/emphasis.md" \
           "$work/closed_nesting.md" "$work/closed_strong_links.md"; do
  name="$(basename "$doc")"
  log="$work/$name.log"
  JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Dmarker.smoke=true" xvfb-run -a -s "-screen 0 1280x1024x24" bash -c '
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
  problem=""
  if [ $rc -ne 0 ]; then
    problem="process failed (rc=$rc)"
  elif grep -qE "$bad" "$log"; then
    problem="error in log"
  elif [[ "$must_load" == *" $name "* ]] && ! grep -qE "^Marker: loaded $name \([0-9]+ blocks\)" "$log"; then
    problem="document was not reported as loaded"
  fi
  if [ -n "$problem" ]; then
    echo "SMOKE FAILED for $name: $problem"; cat "$log"; status=1
  else
    echo "smoke ok: $name"
  fi
done
exit $status
