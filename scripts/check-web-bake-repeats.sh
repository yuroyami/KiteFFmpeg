#!/usr/bin/env bash
# Bakes the web FFmpeg tree a second time and compares its archives with the first one (#315).
#
# The publish workflow builds the web jar twice, in two jobs, and refuses the upload when a byte
# differs, so one recipe and one compiler must always give one tree. The second bake works in another
# temporary folder: a build that writes its own path into an object shows here.
#
# Run it from the repository root after `./kotlin do buildFFmpegForWasm`. It needs the same tools.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
TREE=native-libs/lgpl/wasm32
DAV1D=native-libs/deps/wasm32/dav1d

digests() (
  cd "$TREE"
  for archive in lib/*.a full/lib/*.a; do
    printf '%s  %s\n' "$(openssl dgst -sha256 -r "$archive" | cut -d ' ' -f 1)" "$archive"
  done
)

[ -f "$TREE/lib/libavcodec.a" ] || { echo "no web FFmpeg tree at $TREE" >&2; exit 1; }
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir "$WORK/tmp"
digests > "$WORK/first"

rm -rf "$TREE" "$DAV1D"
# shellcheck disable=SC1010
JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djava.io.tmpdir=$WORK/tmp" ./kotlin do buildFFmpegForWasm
digests > "$WORK/second"

if ! diff -u "$WORK/first" "$WORK/second"; then
  echo "two bakes of one web recipe gave different archives" >&2
  exit 1
fi
echo "two bakes gave the same $(wc -l < "$WORK/first" | tr -d ' ') archives"
