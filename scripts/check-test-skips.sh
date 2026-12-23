#!/usr/bin/env bash
# Run a test command and fail when a test skipped for a reason that nobody wrote down (#325).
#
# A test that cannot run here calls skipped(reason), which prints one line and passes. The reasons
# that each suite may give are in scripts/expected-test-skips.txt. Another reason means that a test
# stopped proving what it proved before, for example because a tree lost a patch.
#
#   scripts/check-test-skips.sh <suite> <command> [argument...]
#
# The command's own failure comes first and is the exit code. KITEFFMPEG_SKIPS_FILE names another list.
set -euo pipefail

usage() { echo "usage: $0 <suite> <command> [argument...]" >&2; exit 2; }
[ $# -ge 2 ] || usage
SUITE="$1"; shift
LIST="${KITEFFMPEG_SKIPS_FILE:-$(cd "$(dirname "$0")" && pwd)/expected-test-skips.txt}"
[ -f "$LIST" ] || { echo "error: no list of expected skips at $LIST" >&2; exit 2; }
# A suite without a section is a spelling mistake here or in the workflow.
grep -qxF "[$SUITE]" <(tr -d '\r' < "$LIST") || { echo "error: $LIST has no section [$SUITE]" >&2; exit 2; }

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

status=0
"$@" 2>&1 | tee "$WORK/log" || status=$?

# The runners put colours and spaces around a line, and Windows ends it with a carriage return.
tr -d '\r' < "$WORK/log" | sed -e $'s/\x1b\\[[0-9;]*m//g' |
    sed -n -e 's/^.*TEST SKIPPED: //p' | sed -e 's/ \[.*$//' -e 's/[[:space:]]*$//' | sort > "$WORK/all"
sort -u "$WORK/all" > "$WORK/seen"
tr -d '\r' < "$LIST" | awk -v section="[$SUITE]" '
    /^[[:space:]]*(#|$)/ { next }
    /^\[/ { inside = ($0 == section); next }
    inside { print }
' | sort -u > "$WORK/expected"

comm -23 "$WORK/seen" "$WORK/expected" > "$WORK/unknown"
comm -13 "$WORK/seen" "$WORK/expected" > "$WORK/unused"
echo "== $SUITE: $(wc -l < "$WORK/all" | tr -d ' ') skips for $(wc -l < "$WORK/seen" | tr -d ' ') reasons"
while IFS= read -r reason; do echo "   not seen in this run: $reason"; done < "$WORK/unused"

if [ "$status" -ne 0 ]; then exit "$status"; fi
if [ -s "$WORK/unknown" ]; then
    echo "error: tests of $SUITE skipped for a reason that $(basename "$LIST") does not list:" >&2
    while IFS= read -r reason; do
        echo "  $reason ($(grep -cxF -- "$reason" "$WORK/all") times)" >&2
    done < "$WORK/unknown"
    echo "Make the tests run again. List the reason only when they really cannot run in this suite." >&2
    exit 1
fi
