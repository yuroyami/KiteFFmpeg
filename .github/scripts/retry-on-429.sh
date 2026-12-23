#!/usr/bin/env bash
# Runs a command, and runs it again when it failed because Maven Central answered 429 (too many
# requests). A cold toolchain cache resolves hundreds of files from Central at the start of a job,
# and parallel jobs on shared runner addresses hit the rate limit. A block can last several
# minutes, so the waits are 5 and 10 minutes. Any other failure fails at once. The Kotlin Toolchain says
# "actual: 429" and Gradle says "status code 429".
# Usage: retry-on-429.sh <command> [<argument> ...]
set -uo pipefail

log=$(mktemp)
trap 'rm -f "$log"' EXIT
for attempt in 1 2 3; do
  "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  [ "$status" -eq 0 ] && exit 0
  if ! grep -q "actual: 429\|status code 429" "$log"; then exit "$status"; fi
  [ "$attempt" -eq 3 ] && break
  echo "Maven Central answered 429. Attempt $attempt of 3 failed; the next one starts in $((attempt * 5)) min."
  sleep $((attempt * 300))
done
exit "$status"
