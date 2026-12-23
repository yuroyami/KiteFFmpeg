#!/usr/bin/env bash
# Downloads the release tarballs that the FFmpeg bake builds into the trees: libopus and LAME for
# every tree, libvpx for the five desktop trees, zlib for Windows,
# and the NVIDIA and libva headers for Linux.
#
#   fetch-pinned-tarballs.sh [repository-root]
#
# Each build task or header object pins its tarball in a PinnedTarball (url and sha256) in
# build-plugins/native-build/src. This script reads both values from there, so a pin changes in
# one place only. Each tarball lands in vendor/<folder>/<file name>, where the bake reads it, and
# the script refuses a file whose SHA-256 differs from the pin.
set -euo pipefail

root="${1:-.}"
src="${root}/build-plugins/native-build/src"

fetch() {
  local task="$1" folder="$2"
  local file url sha name dest actual
  file="${src}/${task}.kt"
  url="$(sed -n 's/^ *url = "\(.*\)",$/\1/p' "${file}")"
  sha="$(sed -n 's/^ *sha256 = "\([0-9a-f]\{64\}\)",$/\1/p' "${file}")"
  if [ -z "${url}" ] || [ -z "${sha}" ] || [[ "${url}${sha}" == *$'\n'* ]]; then
    echo "::error::${file} must hold exactly one PinnedTarball url and sha256" >&2
    exit 1
  fi
  name="${url##*/}"
  dest="${root}/vendor/${folder}/${name}"
  mkdir -p "${root}/vendor/${folder}"
  if [ ! -f "${dest}" ]; then
    curl -fL --retry 3 --retry-all-errors -o "${dest}" "${url}"
  fi
  actual="$( { sha256sum "${dest}" 2>/dev/null || shasum -a 256 "${dest}"; } | cut -d' ' -f1)"
  if [ "${actual}" != "${sha}" ]; then
    echo "::error::${dest} has SHA-256 ${actual}, but ${task} pins ${sha}" >&2
    exit 1
  fi
  echo "${dest} ${sha}"
}

fetch BuildOpusTask opus
fetch BuildLameTask lame
fetch BuildVpxTask libvpx
fetch BuildZlibTask zlib
fetch NvCodecHeaders nv-codec-headers
fetch LibvaHeaders libva
fetch AmfHeaders amf
