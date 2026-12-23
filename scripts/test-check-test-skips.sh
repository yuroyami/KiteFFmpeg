#!/usr/bin/env bash
# Tests scripts/check-test-skips.sh with commands that print what a test run prints (#325).
set -euo pipefail
cd "$(dirname "$0")/.."
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
export KITEFFMPEG_SKIPS_FILE="$WORK/list.txt"
printf '# a comment\n[one]\nno encoder here\nnever seen\n\n[two]\nno socket\n' > "$KITEFFMPEG_SKIPS_FILE"

failures=0
# expect <exit code> <text of the output> <suite> <command...>
expect() {
    local code="$1" text="$2" got=0; shift 2
    ./scripts/check-test-skips.sh "$@" > "$WORK/out" 2>&1 || got=$?
    if [ "$got" -ne "$code" ] || ! grep -qF -- "$text" "$WORK/out"; then
        echo "FAIL: $* gave $got, expected $code and '$text':"; sed 's/^/    /' "$WORK/out"; failures=$((failures + 1))
    fi
}
expect 0 '0 skips for 0 reasons' one echo 'all passed'
expect 0 '2 skips for 1 reasons' one printf 'TEST SKIPPED: no encoder here\n  TEST SKIPPED: no encoder here [h264, on 3 threads]\n'
expect 0 'not seen in this run: never seen' one echo 'TEST SKIPPED: no encoder here'
expect 0 '1 skips' one printf '\033[32mTEST SKIPPED: no encoder here\033[0m\r\n'
expect 1 '  no socket (2 times)' one printf 'TEST SKIPPED: no socket\nTEST SKIPPED: no socket [x]\n'
expect 0 '1 skips' two echo 'TEST SKIPPED: no socket'
expect 1 '  no encoder (1 times)' one echo 'TEST SKIPPED: no encoder'
expect 7 'a test failed' one bash -c 'echo a test failed; exit 7'
expect 2 'has no section [three]' three echo hello
expect 2 'usage' one

# The committed list has a section for every suite that the workflow and the gate name.
unset KITEFFMPEG_SKIPS_FILE
suites="$(grep -hoE 'check-test-skips\.sh [A-Za-z0-9-]+' .github/workflows/ci.yml scripts/check-gate.sh | awk '{ print $2 }' | sort -u)"
[ -n "$suites" ] || { echo "FAIL: no job uses check-test-skips.sh"; failures=$((failures + 1)); }
for suite in $suites; do
    grep -qxF "[$suite]" scripts/expected-test-skips.txt || { echo "FAIL: no section [$suite]"; failures=$((failures + 1)); }
done
# A skip that prints a line of its own is one that no job sees.
if grep -rnE 'println\("[^"]*\b([Dd]egraded|[Ss]kipped)\b' kiteffmpeg/test* kiteffmpeg-android-check/test* --include='*.kt' 2>/dev/null; then
    echo 'FAIL: call skipped(reason) instead of the lines above'; failures=$((failures + 1))
fi
[ "$failures" -eq 0 ] || exit 1
echo "check-test-skips: all cases passed"
