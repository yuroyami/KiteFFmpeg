#!/usr/bin/env bash
#
# The cinterop klib binds KiteFFmpeg's own C functions and nothing of FFmpeg's.
#
# ffmpeg.def includes no FFmpeg header, so every direct binding in the klib must be a ffkmp_ or kc_
# function, and none of FFmpeg's version constants may be there. One of them means that an FFmpeg
# header came back into the def file. `klibAbi` covers the API of kiteffmpeg's own klib, and says
# nothing about this one. signature-baseline.txt and scripts/symbol-audit.sh say which functions the
# C layer declares.
#
# Usage:
#   ./scripts/check-klib-opaque.sh                    the klib of this host's target
#   ./scripts/check-klib-opaque.sh --target iosArm64  another Kotlin/Native target directory
#
# Exit status: 0 when the klib is opaque, 2 on a usage error, 1 otherwise.
#
# Environment:
#   KC_KLIB_TOOL   path to the Kotlin/Native `klib` tool, overriding the version-derived default
#
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../../.." && pwd)"

case "$(uname -s)" in Darwin) TARGET="macosArm64" ;; *) TARGET="linuxX64" ;; esac

while [ $# -gt 0 ]; do
    case "$1" in
        --target)  [ $# -ge 2 ] || { echo "check-klib-opaque.sh: --target needs a name" >&2; exit 2; }
                   TARGET="$2"; shift 2 ;;
        -h|--help) sed -n '2,/^set -euo/p' "${BASH_SOURCE[0]}"; exit 0 ;;
        *)         echo "check-klib-opaque.sh: unknown argument '$1'" >&2; exit 2 ;;
    esac
done

# The cinterop step of `./kotlin build -m kiteffmpeg -p <platform>` writes the klib here.
KLIB_DIR="$REPO/build/generated/kiteffmpeg/$TARGET/cinterop/io.github.yuroyami_kiteffmpeg-cinterop-ffmpeg.klib"
if [ ! -e "$KLIB_DIR" ]; then
    echo "check-klib-opaque.sh: no cinterop klib at $KLIB_DIR" >&2
    echo "  build it first:  ./kotlin build -m kiteffmpeg -p $TARGET" >&2
    exit 1
fi

# The `klib` tool ships inside the Kotlin/Native distribution, so the one that matches the Kotlin
# version this repository builds with is the only correct choice: an older tool cannot read a newer
# klib's metadata format.
if [ -n "${KC_KLIB_TOOL:-}" ]; then
    KLIB_TOOL="$KC_KLIB_TOOL"
else
    # The `version:` line of the `kotlin:` block in the shared module template.
    KOTLIN_VERSION="$(awk '/^  kotlin:/ { p = 1 } p && /^    version:/ { print $2; exit }' "$REPO/library.module-template.yaml")"
    [ -n "$KOTLIN_VERSION" ] || {
        echo "check-klib-opaque.sh: cannot read the kotlin version from library.module-template.yaml" >&2
        exit 1
    }
    case "$(uname -s)/$(uname -m)" in
        Darwin/arm64)  KONAN_HOST="macos-aarch64" ;;
        Darwin/x86_64) KONAN_HOST="macos-x86_64" ;;
        Linux/aarch64) KONAN_HOST="linux-aarch64" ;;
        Linux/x86_64)  KONAN_HOST="linux-x86_64" ;;
        *) echo "check-klib-opaque.sh: unsupported host $(uname -s)/$(uname -m)" >&2; exit 1 ;;
    esac
    # The Kotlin Toolchain extracts Kotlin/Native into its own cache. ~/.konan is the older place.
    case "$(uname -s)" in
        Darwin) TOOLCHAIN_CACHE="$HOME/Library/Caches/JetBrains/Kotlin" ;;
        *)      TOOLCHAIN_CACHE="$HOME/.cache/JetBrains/Kotlin" ;;
    esac
    KLIB_TOOL="$(ls -d "$TOOLCHAIN_CACHE"/extract.cache/*kotlin-native-prebuilt-"$KOTLIN_VERSION"-"$KONAN_HOST"*/bin/klib 2>/dev/null | head -1)"
    [ -n "$KLIB_TOOL" ] || KLIB_TOOL="$HOME/.konan/kotlin-native-prebuilt-$KONAN_HOST-$KOTLIN_VERSION/bin/klib"
fi
[ -x "$KLIB_TOOL" ] || {
    echo "check-klib-opaque.sh: no klib tool at $KLIB_TOOL" >&2
    echo "  it appears once the Kotlin Toolchain has downloaded Kotlin/Native, or set" >&2
    echo "  KC_KLIB_TOOL to another one." >&2
    exit 1
}

METADATA="$("$KLIB_TOOL" dump-metadata "$KLIB_DIR")"

failed=0
for name in LIBAVUTIL LIBAVFORMAT LIBAVCODEC LIBAVFILTER LIBSWSCALE LIBSWRESAMPLE; do
    if grep -Eq "(^|[^A-Za-z0-9_])${name}_VERSION_INT([^A-Za-z0-9_]|$)" <<< "$METADATA"; then
        echo "check-klib-opaque.sh: the klib holds FFmpeg's constant ${name}_VERSION_INT" >&2
        failed=1
    fi
done

# Every C function is bound with @CCall.Direct(name = "<symbol>"). A Mach-O symbol starts with one
# more underscore than an ELF or PE one.
DIRECT="$(grep 'CCall\.Direct' <<< "$METADATA" || true)"
BINDINGS="$(sed -n 's/^.*CCall\.Direct(name = "\([^"]*\)".*$/\1/p' <<< "$DIRECT")"
COUNT="$(grep -c . <<< "$BINDINGS" || true)"
if [ "$COUNT" = 0 ] || [ "$COUNT" != "$(grep -c . <<< "$DIRECT" || true)" ]; then
    echo "check-klib-opaque.sh: cannot read the direct bindings of $KLIB_DIR" >&2
    failed=1
fi
FOREIGN="$(grep -Ev '^_?(ffkmp|kc)_' <<< "$BINDINGS" || true)"
if [ -n "$FOREIGN" ]; then
    echo "check-klib-opaque.sh: these bindings are not KiteFFmpeg helpers:" >&2
    sed 's/^/  /' <<< "$FOREIGN" >&2
    failed=1
fi
[ "$failed" = 0 ] || exit 1
echo "check-klib-opaque.sh: $COUNT direct bindings in the $TARGET klib, all of them KiteFFmpeg's"
