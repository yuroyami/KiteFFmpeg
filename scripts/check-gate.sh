#!/usr/bin/env bash
# The local macOS arm64 commit gate. CI owns execution on other host operating systems.
# Usage: ./scripts/check-gate.sh tier1|tier2 [--from=STEP] [--dry-run]
# CONTRIBUTING.md says which tier a change needs.
set -euo pipefail

TIER="${1:-}"
case "$TIER" in tier1|tier2) ;; *) echo "usage: $0 tier1|tier2 [--from=STEP] [--dry-run]" >&2; exit 2 ;; esac
shift
DRY_RUN=false
FROM=""
for option in "$@"; do
    case "$option" in
        --dry-run) DRY_RUN=true ;;
        --from=*) FROM="${option#--from=}" ;;
        *) echo "unknown option: $option" >&2; exit 2 ;;
    esac
done

GATE_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$GATE_ROOT"

run() {
    printf 'gate:'
    printf ' %q' "$@"
    printf '\n'
    if ! "$DRY_RUN"; then "$@"; fi
}
kotlin() { run env KOTLIN_CLI_NO_WELCOME_BANNER=1 ./kotlin "$@"; }

scan_em_dashes() {
    # git grep reads the working copies of tracked files. Add new files to the index before the
    # final commit gate.
    local status
    # The toolchain writes the wrapper scripts kotlin and kotlin.bat and replaces them on update.
    if git grep -n "$(printf '\342\200\224')" -- . ':(exclude)kotlin' ':(exclude)kotlin.bat'; then
        echo 'Em dash found in tracked source.' >&2
        return 1
    else
        status=$?
        [ "$status" -eq 1 ]
    fi
}

if ! "$DRY_RUN"; then
    [ "$(uname -s)" = Darwin ] && [ "$(uname -m)" = arm64 ] || {
        echo 'The local gate requires a macOS arm64 host; CI covers other hosts.' >&2
        exit 2
    }
fi

base() {
    kotlin do checkFFmpegRecipes
    run native/kitecodec-jni/scripts/source-discipline.sh
    # run-c-tests.sh never builds, so the build comes first.
    run native/kitecodec-c/scripts/build-host.sh plain
    run native/kitecodec-c/scripts/run-c-tests.sh plain
    run scan_em_dashes
}
ratchets() {
    # The committed API dump of each module covers every klib platform, so this needs the FFmpeg tree of every native target.
    # The build also compiles the shared native folders, such as src@native and src@apple.
    kotlin build -m kiteffmpeg -m kiteffmpeg-command
    kotlin check abi klibAbi wasmBindingMirror releaseTargetMirror jniRegistration ffmpegRefs
    run ./scripts/check-dependency-hygiene.sh
}
cinterop_boundary() {
    kotlin build -m kiteffmpeg -p macosArm64
    run native/kitecodec-c/scripts/check-klib-opaque.sh
}
build_logic() { kotlin test -m native-build; }
c_sanitizers() {
    # The interpose mode reuses the plain build from base. When resuming here, that build must exist.
    run native/kitecodec-c/scripts/run-c-tests.sh interpose
    run native/kitecodec-c/scripts/symbol-audit.sh --host
    for variant in asan tsan; do
        run native/kitecodec-c/scripts/build-host.sh "$variant"
        run native/kitecodec-c/scripts/run-c-tests.sh "$variant"
    done
    run native/kitecodec-c/scripts/replay-corpus.sh
    run native/kitecodec-c/scripts/check-fuzz-readers.sh
    # Plants a defect for each kind of input and requires the replay to catch it.
    run native/kitecodec-c/scripts/replay-corpus.sh --prove-power
}
# The macOS tests write the codec-contract transcript that the jni step compares.
macos() { run env KITECODEC_CONTRACT_TRANSCRIPT="$GATE_ROOT/build/contract-transcripts/macosArm64.txt" \
    KOTLIN_CLI_NO_WELCOME_BANNER=1 scripts/check-test-skips.sh macos-native ./kotlin test -m kiteffmpeg -p macosArm64; }
# The JVM tests include the JNI boundary harness.
jvm() { run env KOTLIN_CLI_NO_WELCOME_BANNER=1 scripts/check-test-skips.sh macos-jvm ./kotlin test -m kiteffmpeg -p jvm; }
# The Android unit tests, which need no phone (#323).
android() { run env KOTLIN_CLI_NO_WELCOME_BANNER=1 scripts/check-test-skips.sh android \
    ./kotlin test -m kiteffmpeg -m kiteffmpeg-android-check -p android; }
jni() {
    # The JVM and macOS codec-contract transcripts must agree byte for byte. The macos and jvm steps write them.
    kotlin do compareCodecContract
}
e2e() {
    kotlin build -m kiteffmpeg-sample-macos -p macosArm64
    run scripts/e2e.sh "$(find build/tasks -name 'kiteffmpeg-sample-macos.kexe' -type f | head -1)"
}
linux() { run ./scripts/linux-tests.sh; }

STEPS=(base)
if [ "$TIER" = tier2 ]; then
    STEPS=(base ratchets cinterop_boundary build_logic c_sanitizers macos jvm android jni e2e linux)
fi
FROM="${FROM:-${STEPS[0]}}"
case " ${STEPS[*]} " in
    *" $FROM "*) ;;
    *) echo "unknown step '$FROM'; available: ${STEPS[*]}" >&2; exit 2 ;;
esac
started=false
for step in "${STEPS[@]}"; do
    if [ "$step" = "$FROM" ]; then started=true; fi
    if "$started"; then
        echo "gate step: $step"
        "$step"
    fi
done

if "$DRY_RUN"; then
    echo "$TIER command plan only; no checks ran."
elif [ "$FROM" != "${STEPS[0]}" ]; then
    echo "$TIER passed from $FROM. Earlier steps did not run; retain their previous evidence."
else
    echo "$TIER passed. Physical-device and browser execution are separate evidence."
fi
