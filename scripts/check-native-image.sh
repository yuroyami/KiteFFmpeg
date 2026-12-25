#!/usr/bin/env bash
# Compiles kiteffmpeg-native-image-check with GraalVM's native-image and runs it. The program calls everything that the
# native library finds by name, so an entry that is missing in reachability-metadata.json fails here (#578).
# GRAALVM_HOME names a GraalVM of JDK 25, or native-image is on the PATH. ffmpeg makes the film.
# Usage: scripts/check-native-image.sh [<work folder>]
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
work="${1:-$(mktemp -d)}"
native_image="${GRAALVM_HOME:+$GRAALVM_HOME/bin/}native-image"
module=kiteffmpeg-native-image-check

(cd "$root" && ./kotlin package -m "$module" -f executable-jar)
jar="$(ls "$root/build/tasks/_${module}"_*/*-executable.jar | head -1)"
rm -rf "$work/app"; mkdir -p "$work/app"
(cd "$work/app" && unzip -q "$jar")
"$native_image" --no-fallback -cp "$work/app/BOOT-INF/classes:$work/app/BOOT-INF/lib/*" \
    -o "$work/check" io.github.yuroyami.kiteffmpeg.nativeimage.MainKt

mkdir -p "$work/media"
ffmpeg -v error -y -f lavfi -i testsrc2=s=320x240:r=25:d=1 -c:v mpeg4 "$work/media/film.mp4"
ffmpeg -v error -y -i "$work/media/film.mp4" -c:v mpeg2video -f hls -hls_time 10 -hls_playlist_type vod \
    -hls_segment_filename "$work/media/part%d.ts" "$work/media/film.m3u8"
"$work/check" "$work/media/film.mp4" "$work/media/film.m3u8" "$work/media"
