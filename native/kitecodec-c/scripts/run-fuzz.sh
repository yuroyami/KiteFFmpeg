#!/usr/bin/env bash
#
# Build and run the libFuzzer targets. This is the REAL fuzzer, and it does not run on macOS.
#
# Measured again while writing this script rather than quoted from the plan:
#
#   /usr/bin/clang -fsanitize=fuzzer            Apple clang 17.0.0 (clang-1700.3.19.1)
#     ld: library '.../lib/clang/17/lib/darwin/libclang_rt.fuzzer_osx.a' not found      exit 1
#   ~/.konan/dependencies/llvm-21-aarch64-macos-essentials-97/bin/clang -fsanitize=fuzzer
#     clang version 21.1.6
#     ld: library '.../lib/clang/21/lib/darwin/libclang_rt.fuzzer_osx.a' not found      exit 1
#   /opt/homebrew/opt/llvm/bin/clang            not installed
#
# The runtime archive is absent from both toolchains on this host. Only the header directory
# lib/clang/17/include/fuzzer is present, which is not enough to link. -fsanitize=fuzzer-no-link
# does compile, exit 0, but that is instrumentation with no driver and produces no fuzzing.
#
# So on macOS this script does one useful thing: it detects the missing runtime, says so in one
# sentence, and exits 3 rather than dumping a linker error. The local gate is
# scripts/replay-corpus.sh, which replays a committed corpus through the same target bodies under
# ASan and UBSan. That is a regression test and not a fuzz run, and neither script pretends
# otherwise.
#
# Usage:  ./scripts/run-fuzz.sh [target ...]
#         target names are the stems after fuzz_, for example filter_audio. With none given, all
#         of them run, which is what the CI job does.
#
# Environment:
#   KC_CC             compiler to use. Default /usr/bin/clang here, clang-18 or similar in CI.
#   KC_FUZZ_SECONDS   wall clock budget per target, default 300, five minutes.
#   KC_FUZZ_MEDIA_SECONDS  the budget of demux, decode, subtitle and hls_opener, which have the most
#                     code to reach. Default KC_FUZZ_SECONDS.
#   KC_FUZZ_SHRINK    when set to 1, each target ends with libFuzzer's -merge=1, which leaves only the
#                     inputs of build/fuzz/corpus/<target> that still add coverage. The nightly run
#                     keeps that directory from one night to the next, so it must not grow forever.
#   KC_FUZZ_JOBS      parallel libFuzzer workers per target, default 1. CI uses 1 so the budget
#                     is the time of one process and means what it says.
#   KC_FUZZ_MAX_LEN   maximum generated input length, default 8192. Explicit on purpose: with no
#                     flag libFuzzer derives it from the largest seed, and the description overflow vectors
#                     would push it to 4096 or beyond and spend the budget on padding.
#   KC_FFMPEG_PREFIX  when set, FFmpeg flags come from it instead of pkg-config
#   KC_ARTIFACT_DIR   where crash, timeout and out-of-memory artifacts are written.
#                     Default build/fuzz-artifacts, which the CI job uploads.
#
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"

# Every fuzz/fuzz_*.c file is a target, named after the part of its name behind fuzz_.
ALL_TARGETS="$(cd "$ROOT/fuzz" && ls fuzz_*.c | sed 's/^fuzz_//; s/\.c$//' | tr '\n' ' ')"
TARGETS="${*:-$ALL_TARGETS}"

SECONDS_PER_TARGET="${KC_FUZZ_SECONDS:-300}"
MEDIA_SECONDS="${KC_FUZZ_MEDIA_SECONDS:-$SECONDS_PER_TARGET}"
JOBS="${KC_FUZZ_JOBS:-1}"
MAX_LEN="${KC_FUZZ_MAX_LEN:-8192}"
ARTIFACTS="${KC_ARTIFACT_DIR:-$ROOT/build/fuzz-artifacts}"

# shellcheck source=ffmpeg-flags.sh
. "$HERE/ffmpeg-flags.sh"
resolve_compiler

# ── The preflight, which is the whole point of this script on this machine ─────────────────────
#
# A two line program is enough: if it links, libFuzzer is available; if it does not, the error names
# the missing archive. Checking by compiling is the only honest check. Looking for the file by path
# would guess at the toolchain layout, and asking `clang --print-runtime-dir` answers even when the
# archive it names is absent.
PREFLIGHT_DIR="$ROOT/build/fuzz-preflight"
rm -rf "$PREFLIGHT_DIR"
mkdir -p "$PREFLIGHT_DIR"
cat > "$PREFLIGHT_DIR/preflight.c" <<'EOF'
#include <stddef.h>
#include <stdint.h>
int LLVMFuzzerTestOneInput(const uint8_t *data, size_t size) { (void)data; (void)size; return 0; }
EOF
if ! "$CC" -fsanitize=fuzzer -o "$PREFLIGHT_DIR/preflight" "$PREFLIGHT_DIR/preflight.c" \
        > "$PREFLIGHT_DIR/preflight.log" 2>&1; then
    echo "run-fuzz.sh: this toolchain cannot link libFuzzer, so no fuzzing can happen here." >&2
    echo "  compiler   $CC ($("$CC" --version | head -1))" >&2
    echo "  the error:" >&2
    sed 's/^/    /' "$PREFLIGHT_DIR/preflight.log" | head -10 >&2
    echo >&2
    echo "  This is expected on macOS: libclang_rt.fuzzer_osx.a" >&2
    echo "  ships with neither Apple clang nor konan's LLVM. The real fuzzer runs in the" >&2
    echo "  fuzz-linux-instrumented job of .github/workflows/fuzz.yml on ubuntu-24.04." >&2
    echo "  The local gate is:  ./scripts/build-host.sh asan && ./scripts/replay-corpus.sh" >&2
    echo "  which replays the committed corpus through the same target bodies under ASan and" >&2
    echo "  UBSan. It is a regression test, not a fuzz run." >&2
    exit 3
fi
echo "run-fuzz.sh: libFuzzer links on this toolchain, proceeding"

resolve_ffmpeg

# The fuzz build is its own variant and never reuses build-host.sh's archive. The helper units have
# to carry the same coverage instrumentation as the target, or the fuzzer is guided by the harness
# alone and explores nothing: a coverage build that instruments only the driver is the most common
# way a fuzzing setup ends up doing no work while looking busy.
BASE_FLAGS="-std=c11 -Wall -Wextra -Werror -Werror=vla -g"
FUZZ_FLAGS="-fsanitize=fuzzer,address,undefined -fno-omit-frame-pointer -O1"

OUT="$ROOT/build/fuzz"
OBJ="$OUT/obj"
BIN="$OUT/bin"
CORPUS_WORK="$OUT/corpus"
rm -rf "$OBJ" "$BIN"
mkdir -p "$OBJ" "$BIN" "$CORPUS_WORK" "$ARTIFACTS"

echo "  compiler   $CC ($("$CC" --version | head -1))"
echo "  ffmpeg     $FF_ORIGIN"
echo "  flags      $BASE_FLAGS $FUZZ_FLAGS"
echo "  budget     ${SECONDS_PER_TARGET}s per target, ${MEDIA_SECONDS}s per media target, $JOBS job(s), max_len $MAX_LEN"
echo "  artifacts  $ARTIFACTS"
echo

# LeakSanitizer IS available on Linux, unlike here, and the plan asks for it in this job. It is the
# one instrument the macOS side cannot have, so it is the reason the Linux job
# is corroboration and not a duplicate.
export ASAN_OPTIONS="detect_leaks=1:abort_on_error=1:print_stacktrace=1:strict_string_checks=1"
export UBSAN_OPTIONS="halt_on_error=1:print_stacktrace=1"

# A live playlist ends at its first wait instead of after five seconds; see fuzz_hls_opener.c.
export KC_FUZZ_SHORT_WAIT=1

HELPER_SOURCES="$(find "$ROOT/src" -maxdepth 1 -name '*.c' | sort)"
[ -n "$HELPER_SOURCES" ] || { echo "run-fuzz.sh: no .c sources under $ROOT/src" >&2; exit 1; }

HELPER_OBJECTS=""
for source in $HELPER_SOURCES; do
    object="$OBJ/$(basename "${source%.c}").o"
    echo "  cc  $(basename "$source")"
    # shellcheck disable=SC2086
    "$CC" $BASE_FLAGS $FUZZ_FLAGS $FF_CFLAGS -I "$ROOT/include" -fvisibility=hidden \
        -c "$source" -o "$object"
    HELPER_OBJECTS="$HELPER_OBJECTS $object"
done

# shellcheck disable=SC2086
build_link_compat "$OBJ" $BASE_FLAGS $FUZZ_FLAGS

echo "  cc  kc_fuzz.c"
# shellcheck disable=SC2086
"$CC" $BASE_FLAGS $FUZZ_FLAGS $FF_CFLAGS -I "$ROOT/include" -I "$ROOT/fuzz" \
    -c "$ROOT/fuzz/kc_fuzz.c" -o "$OBJ/kc_fuzz.o"

# replay_main.c is NOT linked here. libFuzzer supplies its own main(), and linking both would be a
# duplicate symbol. That is the one place the two drivers differ, and it is why the target bodies
# never define main() themselves.
for target in $TARGETS; do
    source="$ROOT/fuzz/fuzz_$target.c"
    [ -f "$source" ] || { echo "run-fuzz.sh: missing $source" >&2; exit 1; }
    echo "  cc  fuzz_$target.c"
    # shellcheck disable=SC2086
    "$CC" $BASE_FLAGS $FUZZ_FLAGS $FF_CFLAGS -I "$ROOT/include" -I "$ROOT/fuzz" \
        -c "$source" -o "$OBJ/fuzz_$target.o"
    echo "  ld  fuzz_$target"
    # shellcheck disable=SC2086
    "$CC" $BASE_FLAGS $FUZZ_FLAGS -o "$BIN/fuzz_$target" \
        "$OBJ/fuzz_$target.o" "$OBJ/kc_fuzz.o" $HELPER_OBJECTS $COMPAT_OBJECTS \
        $FF_LDFLAGS $FF_LIBS
done
echo

passed=""
failed=""

for target in $TARGETS; do
    seeds="$ROOT/fuzz/corpus/$target"
    [ -d "$seeds" ] || { echo "run-fuzz.sh: no corpus directory at $seeds" >&2; failed="$failed $target"; continue; }

    # libFuzzer writes newly interesting inputs into the FIRST corpus directory it is given, so the
    # working copy comes first and the committed seeds second. The committed corpus is never written
    # to by a fuzz run: growing it is a deliberate commit after reading what was added, not a side
    # effect of CI.
    work="$CORPUS_WORK/$target"
    mkdir -p "$work"

    # -jobs is passed only when more than one is asked for, and that is not tidiness. With -jobs=1
    # libFuzzer does not fuzz in this process: it forks a worker and redirects that worker's whole
    # output to fuzz-0.log, so a CI log would show the run's summary and none of its findings. In
    # process is the readable default, and -workers is meaningless without -jobs.
    parallel_flags=""
    if [ "$JOBS" -gt 1 ]; then
        parallel_flags="-jobs=$JOBS -workers=$JOBS"
    fi

    case "$target" in
        demux|decode|subtitle|hls_opener) seconds="$MEDIA_SECONDS" ;;
        *) seconds="$SECONDS_PER_TARGET" ;;
    esac

    echo "=== $target for ${seconds}s, from $(find "$work" -type f | wc -l | tr -d ' ') kept inputs"
    set +e
    # shellcheck disable=SC2086
    "$BIN/fuzz_$target" \
        -max_total_time="$seconds" \
        -max_len="$MAX_LEN" \
        -timeout=25 \
        -rss_limit_mb=4096 \
        -malloc_limit_mb=3072 \
        -print_final_stats=1 \
        -artifact_prefix="$ARTIFACTS/$target-" \
        $parallel_flags \
        "$work" "$seeds"
    code=$?
    set -e
    if [ "$code" -eq 0 ]; then
        echo "=== $target: no finding"
        passed="$passed $target"
    else
        echo "=== $target: FINDING, libFuzzer exited $code" >&2
        echo "    artifacts under $ARTIFACTS with the prefix $target-" >&2
        failed="$failed $target"
    fi

    if [ "${KC_FUZZ_SHRINK:-0}" = "1" ]; then
        # The merge writes into an empty directory and that takes the place of the old one, so a merge
        # that fails leaves the inputs as they were.
        shrunk="$work.shrunk"
        rm -rf "$shrunk"
        mkdir -p "$shrunk"
        if "$BIN/fuzz_$target" -merge=1 -max_len="$MAX_LEN" -timeout=25 -rss_limit_mb=4096 \
                -malloc_limit_mb=3072 -artifact_prefix="$ARTIFACTS/$target-merge-" \
                "$shrunk" "$work" "$seeds" > "$OUT/merge-$target.log" 2>&1; then
            echo "=== $target: kept $(find "$shrunk" -type f | wc -l | tr -d ' ') of" \
                "$(find "$work" -type f | wc -l | tr -d ' ') inputs"
            rm -rf "$work"
            mv "$shrunk" "$work"
        else
            echo "=== $target: the merge failed, so every input stays" >&2
            tail -5 "$OUT/merge-$target.log" >&2
            rm -rf "$shrunk"
        fi
    fi
    echo
done

count() { echo $# ; }
# shellcheck disable=SC2086
echo "run-fuzz.sh: $(count $passed) targets clean, $(count $failed) with findings"
[ -n "$failed" ] && echo "  findings in: ${failed# }"

if [ -n "$failed" ]; then
    exit 1
fi
exit 0
