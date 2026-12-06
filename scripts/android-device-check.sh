#!/usr/bin/env bash
# Builds kiteffmpeg-android-check, installs it on one emulator or phone, and checks its result.
#
# The app loads libkitecodec_jni.so from the kiteffmpeg-android-natives jar and checks the FFmpeg identity.
# Then it runs one transcode of a bundled one-second clip (#293): a hardware decode, an encode with
# h264_mediacodec, and a decode of the output with h264_mediacodec. Each step must give 30 frames.
# The check also fails when the transcode falls back from h264_mediacodec to the software decoder.
# The result line names the decoder and the encoder that ran.
# Start the emulator first. Use an arm64-v8a or x86_64 image; a 16 KB page image also checks the page alignment.
# The script uses the one running emulator. To use another device, set ANDROID_SERIAL to its serial.
# KITEFFMPEG_CHECK_ENCODER names another encoder. An encoder that does not exist must make the check fail.
#
#   ./scripts/android-device-check.sh
#   ANDROID_SERIAL=<phone serial> ./scripts/android-device-check.sh
#   KITEFFMPEG_CHECK_ENCODER=no_such_encoder ./scripts/android-device-check.sh   # must exit 1
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
ADB="${ADB:-${ANDROID_HOME:+$ANDROID_HOME/platform-tools/}adb}"
PACKAGE=io.github.yuroyami.kiteffmpeg.check

KOTLIN_CLI_NO_WELCOME_BANNER=1 ./kotlin build -m kiteffmpeg-android-check
APK="$(find build/tasks -path '*kiteffmpeg-android-check*' -name '*.apk' -type f | grep -v -i test | head -1)"
[ -n "$APK" ] || { echo "No APK of kiteffmpeg-android-check under build/tasks" >&2; exit 1; }
echo "== $APK"
unzip -l "$APK" | grep 'lib/.*libkitecodec_jni.so' || { echo "The APK carries no libkitecodec_jni.so" >&2; exit 1; }

# Never a device that the caller did not name: without ANDROID_SERIAL, take the one running emulator.
SERIAL="${ANDROID_SERIAL:-}"
if [ -z "$SERIAL" ]; then
    emulators="$("$ADB" devices | awk '$1 ~ /^emulator-/ && $2 == "device" { print $1 }')"
    [ "$(printf '%s' "$emulators" | grep -c .)" = 1 ] || {
        echo "Start exactly one emulator, or set ANDROID_SERIAL. Running emulators: ${emulators:-none}" >&2
        exit 1
    }
    SERIAL="$emulators"
fi
adb_device() { "$ADB" -s "$SERIAL" "$@"; }

echo "== $SERIAL abi=$(adb_device shell getprop ro.product.cpu.abi | tr -d '\r') page_size=$(adb_device shell getconf PAGE_SIZE | tr -d '\r')"
adb_device logcat -c
adb_device install -r "$APK" > /dev/null
adb_device shell am start -W -n "$PACKAGE/.CheckActivity" -e encoder "${KITEFFMPEG_CHECK_ENCODER:-h264_mediacodec}" > /dev/null
# The transcode takes a few seconds on a slow phone.
for _ in $(seq 1 60); do
    line="$(adb_device logcat -d -s KITEFFMPEG_CHECK:I | grep -E 'PASS|FAIL' | tail -1 || true)"
    [ -n "$line" ] && break
    sleep 1
done
adb_device logcat -d | grep -E 'UnsatisfiedLinkError|FATAL EXCEPTION' | head -5 || true
echo "${line:-no result line in the log}"
case "${line:-}" in *PASS*) exit 0 ;; *) exit 1 ;; esac
