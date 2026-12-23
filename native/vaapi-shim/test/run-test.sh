#!/usr/bin/env bash
# Builds kiteffmpeg_va.c with the host compiler and runs test_shim.c three times: with library names
# that do not exist, with the fake libva and libva-drm of this folder (#217), and with a fake libva of the
# time before 2.21, which has no vaMapBuffer2 (#329).
#
#   run-test.sh <libva-tarball>
#
# The tarball is the pinned libva release, as .github/scripts/fetch-pinned-tarballs.sh fetches it.
set -euo pipefail

tarball="${1:?the pinned libva tarball, vendor/libva/libva-<version>.tar.bz2}"
here="$(cd "$(dirname "$0")" && pwd)"
cc="${CC:-cc}"
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

mkdir -p "${work}/src" "${work}/include/va"
tar -xf "${tarball}" -C "${work}/src" --strip-components=1
cp "${work}/src/va/"*.h "${work}/src/va/drm/va_drm.h" "${work}/include/va/"

case "$(uname -s)" in
  Darwin) ext=dylib; shared=(-dynamiclib) ;;
  *) ext=so; shared=(-shared -fPIC) ;;
esac
"${cc}" "${shared[@]}" -I"${work}/include" -o "${work}/libfakeva.${ext}" "${here}/fake_va.c"
"${cc}" "${shared[@]}" -DFAKE_VA_OLD -I"${work}/include" -o "${work}/libfakeva-old.${ext}" "${here}/fake_va.c"
"${cc}" "${shared[@]}" -I"${work}/include" -o "${work}/libfakeva-drm.${ext}" "${here}/fake_va_drm.c"

build() {
  local out="$1" va="$2" drm="$3"
  "${cc}" -std=c11 -Wall -Wextra -Werror -fvisibility=hidden -I"${work}/include" \
    -DKFVA_LIBVA="\"${va}\"" -DKFVA_LIBVA_DRM="\"${drm}\"" \
    -o "${out}" "${here}/test_shim.c" "${here}/../kiteffmpeg_va.c" -lpthread $( [ "${ext}" = so ] && echo -ldl )
}
build "${work}/missing" "${work}/no-such-libva.${ext}" "${work}/no-such-libva-drm.${ext}"
build "${work}/present" "${work}/libfakeva.${ext}" "${work}/libfakeva-drm.${ext}"
build "${work}/old" "${work}/libfakeva-old.${ext}" "${work}/libfakeva-drm.${ext}"
"${work}/missing" missing
"${work}/present" present
"${work}/old" old
