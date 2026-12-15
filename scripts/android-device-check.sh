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
# KITEFFMPEG_CHECK_ABI installs the app with one ABI of the APK, for example armeabi-v7a on a 64-bit phone that
# also runs 32-bit apps (#298). The result line must then name that ABI. The result line always names the
# bitness of the process and the ABI of the JNI library that it loaded.
# KITEFFMPEG_CHECK_MEASURE names a clip on this machine. The script copies it into the app's files folder, and
# the app times one transcode of it to HEVC through main memory instead of the bundled check (#289). The result
# line gives the wall time, the clip duration, the process CPU time and the average cores used. Use an 8-bit clip.
# With KITEFFMPEG_CHECK_CEILING=1 as well, the app times the same clip through plain MediaCodec, decoder to the
# encoder's input Surface, with no copy and no FFmpeg. That is the fastest any path can be on the phone.
#
#   ./scripts/android-device-check.sh
#   ANDROID_SERIAL=<phone serial> ./scripts/android-device-check.sh
#   KITEFFMPEG_CHECK_ENCODER=no_such_encoder ./scripts/android-device-check.sh   # must exit 1
#   KITEFFMPEG_CHECK_ABI=armeabi-v7a ANDROID_SERIAL=<phone serial> ./scripts/android-device-check.sh
# KITEFFMPEG_CHECK_HDR10 names a 10-bit HDR HEVC clip on this machine. The app transcodes it to HEVC in P010
# (Main10) and decodes its first frame with p010_output (#274). The script pulls the output to
# build/android-check/hdr10-out.mp4 for ffprobe. A phone with no Main10 encoder must report hdr10=REFUSED.
#
#   KITEFFMPEG_CHECK_MEASURE=clip-4k.mp4 ANDROID_SERIAL=<phone serial> ./scripts/android-device-check.sh
#   KITEFFMPEG_CHECK_HDR10=hdr10.mkv ANDROID_SERIAL=<phone serial> ./scripts/android-device-check.sh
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
ABI="${KITEFFMPEG_CHECK_ABI:-}"
if [ -n "$ABI" ]; then
    unzip -l "$APK" | grep "lib/$ABI/libkitecodec_jni.so" > /dev/null || { echo "The APK carries no lib/$ABI/libkitecodec_jni.so" >&2; exit 1; }
    abilist="$(adb_device shell getprop ro.product.cpu.abilist | tr -d '\r')"
    case ",$abilist," in *",$ABI,"*) ;; *) echo "$SERIAL runs only $abilist, not $ABI" >&2; exit 1 ;; esac
fi
adb_device logcat -c
if [ -n "$ABI" ]; then
    # An installed app keeps the ABI it was installed with, so install it fresh with the one asked for.
    adb_device uninstall "$PACKAGE" > /dev/null 2>&1 || true
    adb_device install -r --abi "$ABI" "$APK" > /dev/null
else
    adb_device install -r "$APK" > /dev/null
fi
MEASURE="${KITEFFMPEG_CHECK_MEASURE:-}"
extras=(-e encoder "${KITEFFMPEG_CHECK_ENCODER:-h264_mediacodec}")
wait_seconds=60
if [ -n "$MEASURE" ]; then
    [ -f "$MEASURE" ] || { echo "No clip at $MEASURE" >&2; exit 1; }
    clip="measure.${MEASURE##*.}"
    # The debug APK is debuggable, so run-as can write into its private files folder on any Android version.
    adb_device exec-in run-as "$PACKAGE" sh -c "mkdir -p files && cat > files/$clip" < "$MEASURE"
    extras+=(-e measure "$clip")
    # A 4K transcode on a slow phone can take minutes.
    wait_seconds=900
    # KITEFFMPEG_CHECK_CEILING=1 times the same clip with no copy, decoder to encoder Surface (#289).
    [ -n "${KITEFFMPEG_CHECK_CEILING:-}" ] && extras+=(--ez ceiling true)
fi
HDR10="${KITEFFMPEG_CHECK_HDR10:-}"
if [ -n "$HDR10" ]; then
    [ -f "$HDR10" ] || { echo "No clip at $HDR10" >&2; exit 1; }
    clip="hdr10.${HDR10##*.}"
    adb_device exec-in run-as "$PACKAGE" sh -c "mkdir -p files && cat > files/$clip" < "$HDR10"
    extras+=(-e hdr10 "$clip")
    wait_seconds=300
fi
adb_device shell am start -W -n "$PACKAGE/.CheckActivity" "${extras[@]}" > /dev/null
# The transcode takes a few seconds on a slow phone.
for _ in $(seq 1 "$wait_seconds"); do
    line="$(adb_device logcat -d -s KITEFFMPEG_CHECK:I | grep -E 'PASS|FAIL' | tail -1 || true)"
    [ -n "$line" ] && break
    sleep 1
done
adb_device logcat -d | grep -E 'UnsatisfiedLinkError|FATAL EXCEPTION' | head -5 || true
echo "${line:-no result line in the log}"
case "${line:-}" in
    *PASS*) ;;
    *) exit 1 ;;
esac
if [ -n "$HDR10" ] && [[ "$line" == *"hdr10=PASS"* ]]; then
    mkdir -p build/android-check
    adb_device exec-out run-as "$PACKAGE" cat files/hdr10-out.mp4 > build/android-check/hdr10-out.mp4
    echo "pulled build/android-check/hdr10-out.mp4"
fi
# The result line names the ABI as " abi=<abi> ", so x86 does not match x86_64.
if [ -n "$ABI" ] && [[ "$line" != *" abi=$ABI "* ]]; then
    echo "The app did not run with the $ABI library" >&2
    exit 1
fi
