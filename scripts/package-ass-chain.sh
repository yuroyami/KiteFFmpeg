#!/usr/bin/env bash
#
# Packages one target's libass chain install into the release asset kiteplayer-libass downloads.
#
#   scripts/package-ass-chain.sh <target> [<target> ...]     e.g. macos-arm64 android-arm64
#   scripts/package-ass-chain.sh --all
#
# Reads native-libs/deps/<target>/ass-chain (the output of ./kotlin do buildAssChainFor<Target>)
# and writes dist/ass-chain-<target>.zip plus dist/ass-chain-<target>.zip.sha256. The zip holds the
# install's include/ and lib/ trees and the four libraries' license texts, taken from the vendor
# checkouts the chain was built from: libass (ISC), HarfBuzz (MIT), FreeType (FTL), FriBidi
# (LGPL-2.1-or-later). The archives are stripped of timestamps and ordered, so the same install
# produces the same bytes and the pin in KitePlayer's kiteplayer-libass/ass-chain.sha256 holds.
#
# A chain is packaged only when the libass patches it lists in lib/kiteffmpeg/libass-patches.txt are
# exactly those under native/patches/libass, byte for byte, so a chain built before a patch was
# added or changed is refused rather than shipped (#152). CHAIN.txt in the zip names them too.
#
# CHAIN.txt takes the releases, their commits and the compiler of the web objects from the record that
# the bake leaves in the chain, .kiteffmpeg-bake-inputs.txt, never from vendor/ or the emcc of the day,
# which can both be newer than the archives (#510).
#
# Attach the zips to the release named by kiteplayer-libass/build.gradle.kts (assChainReleaseTag),
# for example:  gh release create ass-chain-r3 dist/ass-chain-*.zip dist/ass-chain-*.sha256
set -euo pipefail

cd "$(dirname "$0")/.."
export LC_ALL=C

# The patch list a chain built from this checkout carries, in the form BuildAssChainTask writes it.
expected_patches="$(
  found=0
  for patch in native/patches/libass/*.patch; do
    [ -f "${patch}" ] || continue
    found=1
    echo "$(basename "${patch}")  sha256=$(shasum -a 256 "${patch}" | cut -d' ' -f1)"
  done
  [ "${found}" = 1 ] || echo "(none)"
)"

if [ "${1:-}" = "" ]; then
  echo "usage: $0 <target> [<target> ...] | --all" >&2
  exit 2
fi
if [ "$1" = "--all" ]; then
  targets=()
  for dir in native-libs/deps/*/ass-chain; do
    [ -f "$dir/lib/libass.a" ] && targets+=("$(basename "$(dirname "$dir")")")
  done
else
  targets=("$@")
fi

mkdir -p dist
for target in "${targets[@]}"; do
  src="native-libs/deps/${target}/ass-chain"
  for lib in libass libharfbuzz libfreetype libfribidi; do
    if [ ! -f "${src}/lib/${lib}.a" ]; then
      echo "::error::${src}/lib/${lib}.a is missing; run ./kotlin do buildAssChainFor<Target> first" >&2
      exit 1
    fi
  done
  [ -f "${src}/include/ass/ass.h" ] || { echo "::error::${src}/include/ass/ass.h is missing" >&2; exit 1; }
  evidence="${src}/lib/kiteffmpeg/libass-patches.txt"
  if [ ! -f "${evidence}" ]; then
    echo "::error::${evidence} is missing, so this chain was built before its libass patches were recorded; rebuild it with ./kotlin do buildAssChainFor<Target>" >&2
    exit 1
  fi
  if [ "$(grep -v '^#' "${evidence}")" != "${expected_patches}" ]; then
    echo "::error::${src} was built with other libass patches than native/patches/libass holds; rebuild it" >&2
    echo "built with:" >&2
    grep -v '^#' "${evidence}" | sed 's/^/  /' >&2
    echo "the repository has:" >&2
    echo "${expected_patches}" | sed 's/^/  /' >&2
    exit 1
  fi

  # What the chain was made from. A chain baked before the record named it is refused.
  record="${src}/.kiteffmpeg-bake-inputs.txt"
  recorded() {
    local found
    found="$(sed -n "s/^value $1=\(..*\)\$/\1/p" "${record}" 2>/dev/null || true)"
    if [ -z "${found}" ] || [[ "${found}" == *$'\n'* ]]; then
      echo "::error::${record} names no single $1; run ./kotlin do buildAssChainFor<Target> again" >&2
      return 1
    fi
    echo "${found}"
  }
  sources=""
  for name in fribidi freetype harfbuzz libass; do
    release="$(recorded "${name}")"
    sources="${sources}  ${name} ${release%@*} (commit ${release##*@})"$'\n'
  done
  # The compiler of the web objects, so a consumer that links them can check it (#228).
  compiler=""
  if [ "${target}" = "wasm32" ]; then
    compiler="$(recorded emcc)"
  fi

  stage="$(mktemp -d)"
  trap 'rm -rf "${stage}"' EXIT
  cp -R "${src}/include" "${stage}/include"
  mkdir -p "${stage}/lib"
  cp "${src}/lib/"*.a "${stage}/lib/"
  # The .la and pkg-config files carry the build machine's paths and serve no consumer of the zip.
  mkdir -p "${stage}/licenses"
  cp vendor/libass/COPYING "${stage}/licenses/libass-COPYING"
  cp vendor/harfbuzz/COPYING "${stage}/licenses/harfbuzz-COPYING"
  cp vendor/freetype/docs/FTL.TXT "${stage}/licenses/freetype-FTL.TXT"
  cp vendor/fribidi/COPYING "${stage}/licenses/fribidi-COPYING"
  {
    echo "ass-chain for ${target}"
    echo "built by KiteFFmpeg ./kotlin do buildAssChainFor* from:"
    printf '%s' "${sources}"
    echo "with these patches to libass, from native/patches/libass:"
    echo "${expected_patches}" | sed 's/^/  /'
    if [ -n "${compiler}" ]; then echo "compiled with: ${compiler}"; fi
  } > "${stage}/CHAIN.txt"

  out="dist/ass-chain-${target}.zip"
  rm -f "${out}" "${out}.sha256"
  # -X drops extra attributes, -D drops directory entries, and the file list is sorted, so the zip
  # is the same bytes for the same install. Timestamps are pinned to the epoch for the same reason.
  ( cd "${stage}" && find . -type f -print0 | sort -z | xargs -0 touch -t 198001010000 && \
    find . -type f | sort | zip -X -D -q "${OLDPWD}/${out}" -@ )
  ( cd dist && shasum -a 256 "ass-chain-${target}.zip" > "ass-chain-${target}.zip.sha256" )
  rm -rf "${stage}"
  trap - EXIT
  echo "packaged ${out} ($(wc -c < "${out}" | tr -d ' ') bytes): $(cut -d' ' -f1 "${out}.sha256")"
done
