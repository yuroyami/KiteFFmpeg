# The FFmpeg compile and link flags of the C scripts. build-host.sh, replay-corpus.sh and
# run-fuzz.sh source this file, so the three link one FFmpeg in one way. It builds nothing.
#
# Usage, in a bash script that has set ROOT:
#   . "$HERE/ffmpeg-flags.sh"
#   resolve_compiler                        sets CC, from KC_CC
#   resolve_ffmpeg                          sets FF_CFLAGS, FF_LDFLAGS, FF_LIBS, FF_LIBDIR, FF_ORIGIN
#   build_link_compat <object dir> <flags>  sets COMPAT_OBJECTS, the shims that the tree needs
#
# Environment:
#   KC_CC             the compiler, a path or a name on PATH. Default /usr/bin/clang.
#   KC_FFMPEG_PREFIX  when set, the flags come from it instead of from pkg-config. It expects
#                     <prefix>/include and <prefix>/lib.
#
# shellcheck shell=bash

# The six FFmpeg libraries the helper layer needs, in link order.
FFMPEG_LIBS="libavformat libavcodec libavfilter libavutil libswscale libswresample"

ffmpeg_flags_fail() {
    echo "$(basename "$0"): $*" >&2
    exit 1
}

# A bare NAME resolves through PATH, an explicit path does not. `[ -x clang-18 ]` tests a file named
# clang-18 in the current directory, so a caller that sets KC_CC=clang-18 needs the first half.
resolve_compiler() {
    CC="${KC_CC:-/usr/bin/clang}"
    case "$CC" in
        */*) ;;
        *)   CC="$(command -v "$CC" || true)" ;;
    esac
    [ -n "$CC" ] && [ -x "$CC" ] || ffmpeg_flags_fail "no compiler at ${KC_CC:-/usr/bin/clang}"
}

resolve_ffmpeg() {
    if [ -n "${KC_FFMPEG_PREFIX:-}" ]; then
        [ -d "$KC_FFMPEG_PREFIX/include" ] ||
            ffmpeg_flags_fail "KC_FFMPEG_PREFIX=$KC_FFMPEG_PREFIX has no include directory"
        FF_CFLAGS="-I$KC_FFMPEG_PREFIX/include"
        FF_LDFLAGS="-L$KC_FFMPEG_PREFIX/lib"
        FF_LIBDIR="$KC_FFMPEG_PREFIX/lib"
        # libavutil last: GNU ld reads each archive once, and all of the others call it.
        FF_LIBS="-lavformat -lavcodec -lavfilter -lswscale -lswresample -lavutil"
        # Only the major is a plain number in the headers, and it is what tells two FFmpegs apart.
        FF_ORIGIN="KC_FFMPEG_PREFIX=$KC_FFMPEG_PREFIX (libavcodec $(sed -n \
            's/^#define LIBAVCODEC_VERSION_MAJOR *\([0-9][0-9]*\).*/\1/p' \
            "$KC_FFMPEG_PREFIX/include/libavcodec/version_major.h"))"
        # A static tree brings no dependencies of its own, so the libraries that its archives call
        # are named here: the bundled ones when the tree carries them, and the ones of the system.
        # A Linux tree also carries the libva loader, which defines the libva entry points of
        # FFmpeg's VAAPI code (#217).
        if [ -f "$FF_LIBDIR/libavcodec.a" ]; then
            local bundled
            for bundled in dav1d opus mp3lame vpx kiteffmpeg_va; do
                if [ -f "$FF_LIBDIR/lib$bundled.a" ]; then FF_LIBS="$FF_LIBS -l$bundled"; fi
            done
            FF_LIBS="$FF_LIBS -lz"
            if [ "$(uname -s)" = "Darwin" ]; then
                FF_LIBS="$FF_LIBS -framework AudioToolbox -framework VideoToolbox -framework CoreFoundation"
                FF_LIBS="$FF_LIBS -framework CoreMedia -framework CoreVideo -framework CoreServices"
            else
                FF_LIBS="$FF_LIBS -lm -lpthread -ldl -latomic"
            fi
        fi
        return
    fi
    command -v pkg-config >/dev/null 2>&1 ||
        ffmpeg_flags_fail "pkg-config not found and KC_FFMPEG_PREFIX is not set"
    # FFMPEG_LIBS is a list of six module names and must word split, here and below. Quoted, it
    # would be one module name that does not exist.
    # shellcheck disable=SC2086
    pkg-config --exists $FFMPEG_LIBS ||
        ffmpeg_flags_fail "pkg-config cannot find all of: $FFMPEG_LIBS"
    # pkg-config output is used exactly as it comes. It was measured warning-clean under
    # -Wall -Wextra -Werror, so there is no reason to rewrite its -I into -isystem: that would
    # silence a real signal from a future FFmpeg.
    # shellcheck disable=SC2086
    FF_CFLAGS="$(pkg-config --cflags $FFMPEG_LIBS)"
    # The callers read this one.
    # shellcheck disable=SC2034
    FF_LDFLAGS=""
    FF_LIBDIR="$(pkg-config --variable=libdir libavutil)"
    # shellcheck disable=SC2086
    FF_LIBS="$(pkg-config --libs $FFMPEG_LIBS)"
    # shellcheck disable=SC2034
    FF_ORIGIN="pkg-config ($(pkg-config --modversion libavcodec) libavcodec)"
}

# A tree whose LAME was compiled against an old glibc with finite math calls __pow_finite and its
# kin, which a link against a glibc of 2.31 or later cannot reach. The shim gives them back.
build_link_compat() {
    local objects="$1"
    shift
    COMPAT_OBJECTS=""
    [ -n "${KC_FFMPEG_PREFIX:-}" ] && [ -f "$KC_FFMPEG_PREFIX/lib/libmp3lame.a" ] || return 0
    # Read whole, not piped into grep -q, which exits early and fails the pipe under pipefail.
    [ -n "$(nm -u "$KC_FFMPEG_PREFIX/lib/libmp3lame.a" 2>/dev/null | grep '_finite$' || true)" ] || return 0
    echo "  cc  finite_math_compat.c (the tree's LAME calls glibc's old finite-math names)"
    "$CC" "$@" -c "$ROOT/fuzz/finite_math_compat.c" -o "$objects/finite_math_compat.o"
    # shellcheck disable=SC2034
    COMPAT_OBJECTS="$objects/finite_math_compat.o"
}
