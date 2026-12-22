#!/usr/bin/env bash
#
# Replay the committed fuzz corpus through every fuzz target, under ASan and UBSan.
#
# This is the LOCAL fuzz gate, and it is not a fuzz run. Say it plainly, because
# the difference decides what the result is worth. Coverage-guided fuzzing cannot happen on this
# machine at all: -fsanitize=fuzzer needs libclang_rt.fuzzer_osx.a, which is absent from Apple
# clang 17 and from konan's LLVM 21, and Homebrew LLVM is not installed.
# scripts/run-fuzz.sh is the real fuzzer and runs on ubuntu-24.04 in CI. What THIS script earns is
# the other half of the fix: the same LLVMFuzzerTestOneInput bodies, driven by
# fuzz/replay_main.c over a committed corpus, as an ordinary sanitized regression test that runs in
# every later gate. It discovers nothing. It refuses to forget.
#
# Usage:  ./scripts/replay-corpus.sh [variant] [target ...]
#         ./scripts/replay-corpus.sh --prove-power [variant]
#
#         variant is one of: plain asan tsan. Default asan, which is the gate's variant, because
#         ASan and UBSan are the instruments that make a replay worth running.
#         target names are the stems after fuzz_, for example filter_audio. With none given, all
#         of them run, which is what a gate does.
#
# Build the helper archive first:  ./scripts/build-host.sh <variant>
# This script compiles only the fuzz sources; it never builds the helper layer, so a gate cannot
# pass against a helper archive that was never recompiled. Same discipline as run-c-tests.sh, and
# note that build-host.sh deletes build/<variant> on every run, so the order matters.
#
# --prove-power is the answer to "a green fuzzer that has never caught anything is not evidence".
# See prove_power() below.
#
# Environment, same contract as build-host.sh:
#   KC_CC             compiler to use, default /usr/bin/clang
#   KC_FFMPEG_PREFIX  when set, FFmpeg include and library flags come from it instead of pkg-config.
#                     See scripts/ffmpeg-flags.sh. A static tree of native-libs/ works.
#   KC_FFMPEG_LOG     when set to 1, FFmpeg's own diagnostics are kept instead of silenced
#
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"

# Every fuzz/fuzz_*.c file is a target, named after the part of its name behind fuzz_.
ALL_TARGETS="$(cd "$ROOT/fuzz" && ls fuzz_*.c | sed 's/^fuzz_//; s/\.c$//' | tr '\n' ' ')"

PROVE_POWER=0
if [ "${1:-}" = "--prove-power" ]; then
    PROVE_POWER=1
    shift
fi

VARIANT="${1:-asan}"
case "$VARIANT" in
    plain|asan|tsan)
        # Only consume an argument when one was actually given. `[ $# -gt 0 ] && shift` as the last
        # command of the branch would return 1 with no arguments and `set -e` would end the script
        # before it printed anything, which is the least helpful possible failure.
        if [ $# -gt 0 ]; then shift; fi
        ;;
    *)  echo "replay-corpus.sh: unknown variant '$VARIANT', expected plain, asan or tsan" >&2
        exit 2 ;;
esac
TARGETS="${*:-$ALL_TARGETS}"

# shellcheck source=ffmpeg-flags.sh
. "$HERE/ffmpeg-flags.sh"
resolve_compiler
resolve_ffmpeg

BASE_FLAGS="-std=c11 -Wall -Wextra -Werror -Werror=vla -g"
case "$VARIANT" in
    plain) VARIANT_FLAGS="-O2" ;;
    asan)  VARIANT_FLAGS="-fsanitize=address,undefined -fno-omit-frame-pointer -O1" ;;
    tsan)  VARIANT_FLAGS="-fsanitize=thread -O1" ;;
esac

OUT="$ROOT/build/$VARIANT/fuzz"
OBJ="$OUT/obj"
BIN="$OUT/bin"
GENERATED="$OUT/generated"
HELPER_LIB="$ROOT/build/$VARIANT/lib/libkitecodec_helpers_host.a"

[ -f "$HELPER_LIB" ] || {
    echo "replay-corpus.sh: no helper archive at $HELPER_LIB." >&2
    echo "                  Run ./scripts/build-host.sh $VARIANT first." >&2
    exit 1
}

# Sanitizer options, identical to run-c-tests.sh so a finding here reads the same as a finding
# there: leaks too, except on macOS, whose AddressSanitizer stops on that option.
if [ "$(uname -s)" = "Darwin" ]; then DETECT_LEAKS=0; else DETECT_LEAKS=1; fi
export ASAN_OPTIONS="detect_leaks=$DETECT_LEAKS:abort_on_error=1:print_stacktrace=1:strict_string_checks=1"
export UBSAN_OPTIONS="halt_on_error=1:print_stacktrace=1"
export TSAN_OPTIONS="halt_on_error=1:second_deadlock_stack=1"

# ── The generated corpus, and why part of the corpus is not committed ─────────────────────────
#
# The seeds include the description overflow vectors: descriptions of length 0, 2047, 2048,
# 4096 and 1048576. The first four are committed under fuzz/corpus/filter_audio. The 1048576 one is
# generated here instead, for two measured reasons rather than for tidiness:
#
#   1. The committed corpus stays small and textual. One megabyte of padding in a repository whose
#      whole committed corpus is 38077 bytes would be 27 times everything else, and there would be
#      two of them, single input and multi input.
#   2. libFuzzer derives -max_len from the largest seed when the flag is absent, and generating
#      inputs up to a megabyte would spend the five minute budget on length instead of on shape.
#      run-fuzz.sh passes an explicit -max_len for this reason and the CI job cannot use the seed
#      anyway.
#
# So the vector is a real file, replayed through the same driver over the same code path, and it
# lands under build/ where it is gitignored. The length is exact, not rounded.
#
# It is generated for filter_audio ONLY, and that is a measured decision rather than a shortcut.
# The description overflow was a defect in the two AUDIO builders by name: they are the ones that compose the description
# into char full_desc[2048], so a 1048576 byte description is refused by the first length check in
# microseconds and the vector costs nothing. The video builders have no composition buffer and no
# length limit of any kind, so the same input goes whole to avfilter_graph_parse_ptr, and under
# ASan's strict_string_checks=1 (which this script sets, matching run-c-tests.sh) it does not
# finish: measured at over 120 seconds against 0.25 seconds with that one option off, because every
# string operation the parser makes over a 1 MB buffer becomes a validated pass over the whole
# buffer. That cost is the interceptor's, not the library's, and putting it in a gate that runs
# after every change would buy nothing and cost minutes. The observation itself is recorded in
# fuzz/README.md, because "the video builder applies no length limit at all" is worth knowing.
generate_corpus() {
    local target="$1"
    local dir="$GENERATED/$target"
    rm -rf "$dir"
    mkdir -p "$dir"
    case "$target" in
        filter_audio)
            # A syntactically valid single-filter chain whose numeric argument carries the padding,
            # the same construction as FilterDescriptionLengthTest.description() in
            # kiteffmpeg's own test, at the one length that is not committed. Once plain and
            # once behind an [in0] label, for the single and multi input builders.
            python3 -c '
import sys
length, path = int(sys.argv[1]), sys.argv[2]
head = "volume=1."
open(path, "w").write(head + "0" * (length - len(head)))
' 1048576 "$dir/d27_generated_len_1048576"
            python3 -c '
import sys
length, path = int(sys.argv[1]), sys.argv[2]
head = "[in0]volume=1."
open(path, "w").write(head + "0" * (length - len(head)))
' 1048576 "$dir/d27_generated_multi_len_1048576"
            ;;
        *)
            # The other targets have no length vector the plan names, so they get none. An
            # empty generated directory is not an error and the counts below say zero.
            ;;
    esac
}

# ── Building one replay binary ────────────────────────────────────────────────────────────────
#
# Three translation units per binary: the target's own body, the shared plumbing, and the driver.
# fuzz/kc_fuzz.h is what makes the target compile against either driver, so this is the only place
# the choice of driver is made.
build_one() {
    local target="$1"
    local source="$ROOT/fuzz/fuzz_$target.c"
    [ -f "$source" ] || { echo "replay-corpus.sh: missing $source" >&2; return 1; }
    # shellcheck disable=SC2086
    "$CC" $BASE_FLAGS $VARIANT_FLAGS $FF_CFLAGS -I "$ROOT/include" -I "$ROOT/fuzz" \
        -c "$source" -o "$OBJ/fuzz_$target.o"
    # shellcheck disable=SC2086
    "$CC" $BASE_FLAGS $VARIANT_FLAGS -o "$BIN/${target}_replay" \
        "$OBJ/fuzz_$target.o" "$OBJ/kc_fuzz.o" "$OBJ/replay_main.o" $COMPAT_OBJECTS "$HELPER_LIB" \
        $FF_LDFLAGS $FF_LIBS
    echo "  ld  ${target}_replay"
}

build_shared() {
    # shellcheck disable=SC2086
    "$CC" $BASE_FLAGS $VARIANT_FLAGS $FF_CFLAGS -I "$ROOT/include" -I "$ROOT/fuzz" \
        -c "$ROOT/fuzz/kc_fuzz.c" -o "$OBJ/kc_fuzz.o"
    # shellcheck disable=SC2086
    "$CC" $BASE_FLAGS $VARIANT_FLAGS $FF_CFLAGS -I "$ROOT/include" -I "$ROOT/fuzz" \
        -c "$ROOT/fuzz/replay_main.c" -o "$OBJ/replay_main.o"
    echo "  cc  kc_fuzz.c replay_main.c"
    # shellcheck disable=SC2086
    build_link_compat "$OBJ" $BASE_FLAGS $VARIANT_FLAGS
}

# ── prove_power: the deliberate defects ──────────────────────────────────────────────────────
#
# The rule for a harness: plant one deliberate defect, prove the harness catches it, then remove it
# in the same change. This function makes that rule repeatable.
#
# The defects are planted in COPIES of the helper sources under build/, never in the repository, the
# same way the C suites were proved load bearing. So the defect is never in any commit at all.
#
# Four defects: one for each kind of input, one for the subtitle image conversion and one for the
# caption bytes.
#
# The string path. One deletion: the running-length check the description overflow fix installed
# after the ",aformat=" append in ffkmp_graph_build_audio. That is the exact overflow, at the exact site. With
# it gone, a 2047 byte description plus pinned output leaves the running total at 2056, so the next
# append addresses full_desc + 2056 in a char[2048] and its size argument wraps. The corpus already
# has that input: fuzz/corpus/filter_audio/d27_len_2047, and the target runs the pinned matrix on
# every seed. So the proof needs no special input; it needs only the defect.
#
# The byte path. One changed line: when ffkmp_fmt_open_input_io fails, it frees the read buffer it
# allocated instead of the buffer the I/O context holds. FFmpeg's probe swaps that buffer for its
# own, and frees the first one, before it decides whether the input can be opened. So the changed
# line frees a buffer for the second time, and only an input that cannot be opened reaches it. The
# demux, decode and subtitle targets replay the deliberately corrupted seeds, the files named
# corrupt_*, through the mutant, and each target must report the double free.
#
# The subtitle path. One changed bound: ffkmp_subtitle_rect_rgba converts one row more than the
# image has. The subtitle target allocates the destination at exactly the size that the conversion
# needs, so the extra row is written past its end. The Blu-ray seed, corpus/subtitle/pgs.sup, holds
# a 4 by 2 image, so replaying it through the mutant must report the heap overflow.
#
# The caption path. One changed bound: the loop over the caption pairs reads a pair that the end of
# the packet cuts off. The read stays inside the padding that FFmpeg adds, so no sanitizer sees it.
# The caption target compares with a second decoder that never gets the cut pair, and stops when the
# two answers differ. corpus/caption/cut_pairs.bin holds such pairs.

# Applies one named mutation to a copy of the helper sources, builds a helper archive from the copy,
# and links a mutant replay binary for each target named after it. The mutation is applied by exact
# text match and refused unless it matches exactly once: a mutation that silently matched nothing
# would make the whole proof a no-op that reports success.
build_mutants() {
    local mutation="$1"
    shift
    local mutant="$OUT/mutant-$mutation"
    rm -rf "$mutant"
    mkdir -p "$mutant/src" "$mutant/include"
    cp "$ROOT"/src/*.[ch] "$mutant/src/"
    cp "$ROOT"/include/*.h "$mutant/include/"
    echo "  copy       $mutant"

    python3 - "$mutant/src" "$mutation" <<'PY'
import os
import sys

src, name = sys.argv[1], sys.argv[2]
MUTATIONS = {
    "length_check": (
        "helpers_filter.c",
        '        n += snprintf(full_desc + n, sizeof(full_desc) - n, ",aformat=");\n'
        '        if (n < 0 || n >= (int)sizeof(full_desc)) '
        '{ avfilter_graph_free(&graph); return AVERROR(EINVAL); }\n',
        '        n += snprintf(full_desc + n, sizeof(full_desc) - n, ",aformat=");\n',
        'deleted the running-length check after the ",aformat=" append in ffkmp_graph_build_audio',
    ),
    "open_failure_buffer": (
        "helpers_format.c",
        '    int rc = avformat_open_input(&c, url, forced, &options);\n'
        '    if (rc < 0) {\n'
        '        av_dict_free(&options);\n'
        '        kc_io_input_free(pb);\n',
        '    int rc = avformat_open_input(&c, url, forced, &options);\n'
        '    if (rc < 0) {\n'
        '        av_dict_free(&options);\n'
        '        pb->buffer = buffer;\n'
        '        kc_io_input_free(pb);\n',
        'a failed ffkmp_fmt_open_input_io frees the buffer it allocated, not the one the '
        'I/O context holds',
    ),
    "caption_pair_bound": (
        "helpers_subtitle.c",
        '    for (int i = 0; i + 2 < size; i += 3) {\n',
        '    for (int i = 0; i < size; i += 3) {\n',
        'the caption loop of ffkmp_caption_decode reads a pair that the packet cuts off',
    ),
    "rgba_row_bound": (
        "helpers_subtitle.c",
        '    for (int row = 0; row < r->h; row++) {\n',
        '    for (int row = 0; row <= r->h; row++) {\n',
        'ffkmp_subtitle_rect_rgba converts one row more than the image has, past the end of dst',
    ),
}
file, old, new, what = MUTATIONS[name]
path = os.path.join(src, file)
text = open(path).read()
count = text.count(old)
if count != 1:
    sys.exit("prove-power: the mutation site matched %d times, expected exactly 1. "
             "The helper source changed shape; update the mutation in "
             "scripts/replay-corpus.sh." % count)
open(path, "w").write(text.replace(old, new))
print("  mutation   " + what)
PY

    local mobj="$mutant/obj"
    mkdir -p "$mobj"
    local objects=""
    for source in "$mutant"/src/*.c; do
        local object
        object="$mobj/$(basename "${source%.c}").o"
        # shellcheck disable=SC2086
        "$CC" $BASE_FLAGS $VARIANT_FLAGS $FF_CFLAGS -I "$mutant/include" -fvisibility=hidden \
            -c "$source" -o "$object"
        objects="$objects $object"
    done
    local mlib="$mobj/libkitecodec_helpers_mutant.a"
    # shellcheck disable=SC2086
    "${KC_AR:-/usr/bin/ar}" rcs "$mlib" $objects
    echo "  ar         libkitecodec_helpers_mutant.a"

    mkdir -p "$OBJ" "$BIN"
    build_shared
    for target in "$@"; do
        # shellcheck disable=SC2086
        "$CC" $BASE_FLAGS $VARIANT_FLAGS $FF_CFLAGS -I "$mutant/include" -I "$ROOT/fuzz" \
            -c "$ROOT/fuzz/fuzz_$target.c" -o "$OBJ/fuzz_${target}_mutant.o"
        # shellcheck disable=SC2086
        "$CC" $BASE_FLAGS $VARIANT_FLAGS -o "$BIN/${target}_replay_mutant" \
            "$OBJ/fuzz_${target}_mutant.o" "$OBJ/kc_fuzz.o" "$OBJ/replay_main.o" $COMPAT_OBJECTS "$mlib" \
            $FF_LDFLAGS $FF_LIBS
        echo "  ld         ${target}_replay_mutant"
    done
    echo
}

# Replays the given files through one target's mutant and requires the planted defect to be
# caught: a non-zero exit AND a sanitizer report. A non-zero exit with no report is not evidence
# and is rejected.
expect_caught() {
    local target="$1"
    shift
    local log="$OUT/prove-power-$target.log"

    # Run it inside a subshell whose stderr is discarded, and end that subshell with an explicit
    # `exit` so bash cannot apply its last-command optimisation and exec the binary in place of the
    # subshell. The mutant is EXPECTED to die on a signal, and whichever shell reaps it prints
    # "Abort trap: 6" prefixed with this script's name and a line number, which reads like a bug in
    # the script rather than the success it is. With the fork forced, the message is the subshell's
    # and goes to /dev/null, and the subshell exits normally carrying the code.
    set +e
    # handle_abort makes an abort() of the target itself print a report too: the caption target finds
    # its defect with a check of its own, because no sanitizer can see it.
    ( export ASAN_OPTIONS="$ASAN_OPTIONS:handle_abort=1"
      "$BIN/${target}_replay_mutant" "$@" > "$log" 2>&1; exit $? ) 2>/dev/null
    local code=$?
    set -e

    echo "prove-power: the $target mutant replay exited $code"
    echo "prove-power: the finding, verbatim"
    echo "───────────────────────────────────────────────────────────────────────────────"
    # The sanitizer report, from its first marker line to the end. Printed whole rather than
    # summarised, because the finding text IS the evidence and a paraphrase is not. awk rather than
    # sed: BSD sed's basic expressions have no alternation, so the three markers would need three
    # passes and the first one would win by accident.
    awk '/ERROR: |runtime error: |SUMMARY: /{found = 1} found' "$log" | head -40
    echo "───────────────────────────────────────────────────────────────────────────────"
    # The driver names each file before it runs it, so the last name is the input that was caught.
    echo "prove-power: caught on $(grep -E '^  run  ' "$log" | tail -1 | awk '{print $2}')"
    echo "prove-power: full output in $log"
    echo

    # The mutant is not deleted. It lives under build/, which is gitignored, so it cannot reach a
    # commit, and leaving it there means the finding can be re-read without rebuilding.
    if [ "$code" -eq 0 ]; then
        echo "prove-power: FAILED. The planted defect produced no finding in $target, so this" >&2
        echo "             harness has not been shown to have any power. Do not treat a green" >&2
        echo "             replay as evidence until this passes." >&2
        return 1
    fi
    if ! grep -qE 'ERROR: |runtime error: ' "$log"; then
        echo "prove-power: FAILED. The $target mutant exited $code but printed no sanitizer" >&2
        echo "             report, so the non-zero exit is not evidence of the defect being" >&2
        echo "             detected." >&2
        return 1
    fi
    return 0
}

prove_power() {
    local failed=0
    local files=()

    echo "prove-power: the string path, a defect planted in a COPY of the helper sources"
    build_mutants length_check filter_audio
    generate_corpus filter_audio
    while IFS= read -r file; do files+=("$file"); done < <(find "$ROOT/fuzz/corpus/filter_audio" -type f | sort)
    while IFS= read -r file; do files+=("$file"); done < <(find "$GENERATED/filter_audio" -type f | sort)
    expect_caught filter_audio "${files[@]}" || failed=1

    echo "prove-power: the byte path, a defect planted in a COPY of the helper sources"
    build_mutants open_failure_buffer demux decode subtitle
    for target in demux decode subtitle; do
        files=()
        while IFS= read -r file; do files+=("$file"); done < <(find "$ROOT/fuzz/corpus/$target" -type f -name 'corrupt_*' | sort)
        if [ "${#files[@]}" -eq 0 ]; then
            echo "prove-power: FAILED. fuzz/corpus/$target has no corrupt_* seeds to replay." >&2
            failed=1
            continue
        fi
        expect_caught "$target" "${files[@]}" || failed=1
    done

    echo "prove-power: the subtitle path, a defect planted in a COPY of the helper sources"
    build_mutants rgba_row_bound subtitle
    files=()
    while IFS= read -r file; do files+=("$file"); done < <(find "$ROOT/fuzz/corpus/subtitle" -type f -name 'pgs.sup')
    expect_caught subtitle "${files[@]}" || failed=1

    echo "prove-power: the caption path, a defect planted in a COPY of the helper sources"
    build_mutants caption_pair_bound caption
    files=()
    while IFS= read -r file; do files+=("$file"); done < <(find "$ROOT/fuzz/corpus/caption" -type f | sort)
    expect_caught caption "${files[@]}" || failed=1

    if [ "$failed" -ne 0 ]; then
        return 1
    fi
    echo "prove-power: PASSED. Every planted defect was caught, and none was ever in the repository."
    return 0
}

echo "replay-corpus.sh: variant $VARIANT"
echo "  compiler   $CC ($("$CC" --version | head -1))"
echo "  ffmpeg     $FF_ORIGIN"
echo "  flags      $BASE_FLAGS $VARIANT_FLAGS"
echo "  archive    $HELPER_LIB"
echo "  output     $OUT"
echo

# Per-target cleanup, not a wipe of the whole directory. Removing $BIN wholesale would mean that
# `replay-corpus.sh asan filter_audio`, which the README offers as the fast loop while writing a
# target, silently deleted the other binaries and left a later timing or debugging run
# measuring a missing file. Measured the hard way while writing this script: a single-target run
# followed by a direct invocation of another binary gave exit 127 and 0.02 seconds, which reads
# exactly like a fast pass.
mkdir -p "$OBJ" "$BIN" "$GENERATED"

if [ "$PROVE_POWER" -eq 1 ]; then
    # No cleanup in this mode. --prove-power builds one extra binary next to the real ones and must
    # not delete them: removing them here made a later direct invocation of another target exit 127
    # in 0.02 seconds, which reads exactly like a fast pass.
    prove_power
    exit $?
fi

rm -f "$OBJ/kc_fuzz.o" "$OBJ/replay_main.o"
for target in $TARGETS; do
    rm -f "$OBJ/fuzz_$target.o" "$BIN/${target}_replay"
done

build_shared
for target in $TARGETS; do
    build_one "$target"
done
echo

passed=""
failed=""
total_files=0

for target in $TARGETS; do
    corpus="$ROOT/fuzz/corpus/$target"
    [ -d "$corpus" ] || {
        echo "replay-corpus.sh: no corpus directory at $corpus" >&2
        failed="$failed $target"
        continue
    }
    generate_corpus "$target"

    files=()
    while IFS= read -r file; do files+=("$file"); done < <(find "$corpus" -type f | sort)
    committed=${#files[@]}
    while IFS= read -r file; do files+=("$file"); done < <(find "$GENERATED/$target" -type f | sort)
    generated=$(( ${#files[@]} - committed ))

    if [ "${#files[@]}" -eq 0 ]; then
        echo "replay-corpus.sh: corpus for $target is empty" >&2
        failed="$failed $target"
        continue
    fi

    echo "=== $target  ($committed committed, $generated generated)"
    if "$BIN/${target}_replay" "${files[@]}"; then
        passed="$passed $target"
    else
        code="$?"
        echo "=== $target exited $code"
        failed="$failed $target"
    fi
    total_files=$(( total_files + ${#files[@]} ))
    echo
done

count() { echo $# ; }
# shellcheck disable=SC2086
echo "replay-corpus.sh: variant $VARIANT, $(count $passed) targets passed, $(count $failed) failed, $total_files corpus files replayed"
[ -n "$failed" ] && echo "  failed: ${failed# }"

if [ -n "$failed" ]; then
    exit 1
fi
exit 0
