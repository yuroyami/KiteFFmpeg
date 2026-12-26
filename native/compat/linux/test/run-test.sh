#!/bin/sh
# Builds kiteffmpeg_libc.c with the compiler of this system and runs test_libc.c twice (#557):
# - "system" with each --wrap of the JNI link, so a wrapper calls the C library where that has the name.
# - "fallback" with pthread_create alone, so no other wrapper finds the name, as on musl.
# It needs Linux. On Alpine Linux, `apk add gcc musl-dev` brings what it needs. CC names another compiler.
set -eu

here="$(cd "$(dirname "$0")" && pwd)"
cc="${CC:-cc}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

wraps="$(grep -oE '(__wrap_[a-z0-9_]+\(|KC_MATH[12]\([a-z]+, __[a-z0-9_]+)' "$here/../kiteffmpeg_libc.c" |
    sed -E -e 's/^__wrap_//' -e 's/^KC_MATH.*, //' -e 's/\($//' | grep -v '^$' | sort -u | sed 's/^/-Wl,--wrap=/')"
build() {
    out="$1"; shift
    # The flags that decide how the JNI link compiles this file.
    "$cc" -std=gnu11 -O2 -fPIC -fvisibility=hidden -fstack-protector-strong -Wall -Wextra -Werror -c "$here/../kiteffmpeg_libc.c" -o "$out.o"
    "$cc" -std=gnu11 -O1 -Wall -Wextra -o "$out" "$here/test_libc.c" "$out.o" "$@" -lm -lpthread
}
# shellcheck disable=SC2086
build "$work/system" $wraps
build "$work/fallback" -Wl,--wrap=pthread_create
"$work/system"
"$work/fallback"
