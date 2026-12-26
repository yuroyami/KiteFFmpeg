#!/usr/bin/env bash
# Runs the JVM tests of kiteffmpeg in an Alpine Linux container, so on musl and on the JVM of Alpine (#557).
#
#   KITEFFMPEG_TEST_CLASSPATH_FILE=<file> ./kotlin test -m kiteffmpeg -p jvm
#   scripts/alpine-jvm-tests.sh <file> [console launcher argument...]
#
# The Kotlin Toolchain needs glibc, so the first command builds and runs the tests on this machine, and
# TestClasspathTest writes the classpath. The container mounts the project and the cache of the toolchain at
# the paths that they have here, and starts JUnit's console launcher on the same classpath. So it loads the
# very library that the first command loaded. Without an argument it runs every test. JAVA_TOOL_OPTIONS and
# KITEFFMPEG_NATIVES_JAR reach the container, as the JVM job for Linux arm64 sets them.
set -euo pipefail

[ $# -ge 1 ] || { echo "usage: $0 <classpath file> [console launcher argument...]" >&2; exit 2; }
root="$(cd "$(dirname "$0")/.." && pwd)"
# The listeners of the toolchain print each line in a form for the toolchain only.
classpath="$(tr ':' '\n' < "$1" | grep -v '/amper-junit-listeners/' | paste -sd: -)"; shift
image="${KITEFFMPEG_ALPINE_IMAGE:-alpine:3.25.1}"
cache="${XDG_CACHE_HOME:-$HOME/.cache}/JetBrains/Kotlin"
classes="$(tr ':' '\n' <<<"$classpath" | grep '/kiteffmpegjvmTest/kotlin-output$')"
[ $# -gt 0 ] || set -- "--scan-class-path=$classes"

docker run --rm -v "$root:$root" -v "$cache:$cache:ro" -w "$root/kiteffmpeg" \
    -e LANG=C.UTF-8 -e KITEFFMPEG_EXPECT_DESKTOP_BUNDLE=1 -e KITEFFMPEG_EXPECT_NO_GPU -e KITEFFMPEG_NATIVES_JAR \
    -e JAVA_TOOL_OPTIONS -e CLASSPATH="$classpath" "$image" sh -euc '
        for attempt in 1 2 3; do
            apk add --no-cache openjdk21-jre-headless ffmpeg gcc musl-dev > /tmp/apk.log 2>&1 && break
            [ "$attempt" -lt 3 ] || { cat /tmp/apk.log >&2; exit 1; }
            sleep 10
        done
        java -version
        sh ../native/compat/linux/test/run-test.sh
        exec java -ea -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 \
            -Dkiteffmpeg.contract.transcript=../build/contract-transcripts/alpine.txt \
            org.junit.platform.console.ConsoleLauncher execute --disable-banner --details=tree --disable-ansi-colors \
            --reports-dir=../build/reports/kiteffmpeg/alpine "$@"
    ' sh "$@"
