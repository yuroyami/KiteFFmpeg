#!/usr/bin/env bash
# Packages one vendored FFmpeg build into a Release asset.
#
#   package-ffmpeg.sh <ffmpeg-version> <license> <target-triple> [ffmpeg-source-dir] [dav1d-source-dir]
#
# dav1d is MANDATORY (2026-08-22), and libopus and LAME since #220: there is no flavour axis;
# every zip carries lib/libdav1d.a, lib/libopus.a and lib/libmp3lame.a, and the packaging refuses
# a tree without one of them. The five desktop trees (macos-*, linux-*, mingw-x64) also carry
# lib/libvpx.a since #219, and only those trees may carry it. The two Linux trees also carry
# lib/libkiteffmpeg_va.a since #217, the loader that opens libva at run time.
#
# Zips the {include,lib} tree at native-libs/<license>/<triple> (NOT the parent dir, so the archive
# root is {include,lib}, which is the layout the build reads from native-libs/<license>/<triple>) into
# dist/ffmpeg-<version>-<license>-<triple>.zip plus a matching .sha256. Every profile
# is portable (2026-08-22): nothing is bundled from the runner; the mandatory dav1d, libopus and
# LAME archives are already inside the tree, put there by BuildFFmpegTask.
#
# LGPL compliance: every zip additionally carries, at the archive root,
#   - COPYING.LGPLv2.1 (always) and COPYING.GPLv2 + COPYING.GPLv3 (gpl profile),
#   - LICENSE.md from the FFmpeg source tree,
#   - COPYING.dav1d, dav1d's COPYING from the checkout the bake built, whose BSD-2-Clause terms
#     require its notice in every binary redistribution (#225),
#   - COPYING.opus and COPYING.lame, the licences of libopus (BSD-3-Clause, which also requires
#     its notice) and LAME (LGPL-2.0-or-later), which the bake copied into lib/kiteffmpeg from the
#     release tarballs it built,
#   - on the desktop trees, COPYING.libvpx and PATENTS.libvpx (libvpx: BSD-3-Clause and its
#     patent grant), copied the same way,
#   - on the Linux trees, COPYING.nv-codec-headers and COPYING.libva, the MIT notices of the
#     headers that FFmpeg's NVDEC, NVENC and VAAPI code compiles against (#217, #218), copied the
#     same way,
#   - on the Windows tree, COPYING.nv-codec-headers and COPYING.amf-headers, the MIT notices of the
#     headers that FFmpeg's NVENC and AMF encoders compile against (#218), and COPYING.zlib, the
#     licence of the zlib in that tree (#317), copied the same way,
#   - a generated BUILD-INFO.txt (tag, commit, configure line, the libraries outside FFmpeg
#     that configure enabled, build date, target, license profile, source-code URL),
#   - BAKE-INPUTS.txt, the record of the bake: every release and patch the tree was built from.
#     `./kotlin do checkAllFFmpegRecipes` compares it with the checkout that unpacks the zip (#313).
# The FFmpeg source tree defaults to vendor/ffmpeg, where the release workflow clones it.
set -euo pipefail

version="${1:?ffmpeg version, e.g. n8.0}"
license="${2:?license: lgpl|gpl}"
triple="${3:?target triple, e.g. macos-arm64}"
ffmpeg_src="${4:-vendor/ffmpeg}"
dav1d_src="${5:-vendor/dav1d}"

src="native-libs/${license}/${triple}"

# --- validate the build output --------------------------------------------------------------
# All six libav* archives must be present: a partial `make install` must never ship.
for lib in libavcodec libavformat libavutil libavfilter libswscale libswresample; do
  if [ ! -f "${src}/lib/${lib}.a" ]; then
    echo "::error::expected static lib ${src}/lib/${lib}.a but found none" >&2
    exit 1
  fi
done

# Sanity-check the installed headers really are the requested FFmpeg version. Tag n8.0 reports
# FFMPEG_VERSION as either "n8.0" (git describe) or "8.0[.x]" (release tarball), so accept both.
ffversion_h="${src}/include/libavutil/ffversion.h"
if [ ! -f "${ffversion_h}" ]; then
  echo "::error::missing ${ffversion_h}, incomplete FFmpeg install?" >&2
  exit 1
fi
if ! grep -q "FFMPEG_VERSION \"${version}" "${ffversion_h}" \
  && ! grep -q "FFMPEG_VERSION \"${version#n}" "${ffversion_h}"; then
  echo "::error::${ffversion_h} does not match expected FFmpeg version ${version}:" >&2
  grep "FFMPEG_VERSION" "${ffversion_h}" >&2 || true
  exit 1
fi

# BuildFFmpegTask installs the normalized configure invocation with the tree it describes. This
# installed record is the only provenance source: a vendor checkout may contain an unrelated or
# stale ffbuild/config.log, especially when packaging a cross-compiled tree.
configure_record="${src}/lib/kiteffmpeg/ffmpeg-configure.txt"
if [ ! -f "${configure_record}" ]; then
  echo "::error::missing installed configure evidence ${configure_record}" >&2
  exit 1
fi
configure_line="$(cat "${configure_record}")"
configure_line_count="$(wc -l < "${configure_record}" | tr -d '[:space:]')"
if [ ! -s "${configure_record}" ] \
  || [ "${configure_line_count}" != "1" ] \
  || ! grep -q '[^[:space:]]' "${configure_record}" \
  || [[ "${configure_line}" == *$'\n'* ]] \
  || [[ "${configure_line}" == *$'\r'* ]]; then
  echo "::error::installed configure evidence ${configure_record} must contain exactly one nonblank LF-terminated line" >&2
  exit 1
fi
if [[ "${configure_line}" == "(unavailable"* ]]; then
  echo "::error::installed configure evidence ${configure_record} contains the obsolete unavailable fallback" >&2
  exit 1
fi

# The libraries outside FFmpeg that configure enabled. The bake compared them with
# ExternalLibraries.EXPECTED (#223), and scripts/native-sbom.sh reads them from BUILD-INFO.txt.
libraries_record="${src}/lib/kiteffmpeg/ffmpeg-external-libraries.txt"
if [ ! -f "${libraries_record}" ] \
  || [ "$(grep -c '^External libraries: ' "${libraries_record}")" != "1" ] \
  || [ "$(grep -c '^Hardware acceleration libraries: ' "${libraries_record}")" != "1" ]; then
  echo "::error::${libraries_record} must hold one 'External libraries:' line and one 'Hardware acceleration libraries:' line; bake the tree again" >&2
  exit 1
fi
libraries_line="$(grep '^External libraries: ' "${libraries_record}" | tr -d '\r')"
hardware_line="$(grep '^Hardware acceleration libraries: ' "${libraries_record}" | tr -d '\r')"

# The libopus and LAME releases the bake built, as its input record names them: <version>@<sha256>.
bake_inputs="${src}/.kiteffmpeg-bake-inputs.txt"
bundled_release() {
  local found
  found="$(sed -n "s/^value $1=\([^@]*@[0-9a-f]\{64\}\)\$/\1/p" "${bake_inputs}" 2>/dev/null || true)"
  if [ -z "${found}" ] || [[ "${found}" == *$'\n'* ]]; then
    echo "::error::${bake_inputs} names no single $1 release; bake the tree again" >&2
    exit 1
  fi
  echo "${found}"
}
opus_release="$(bundled_release opus)"
lame_release="$(bundled_release lame)"

# The desktop trees link the libvpx VP9 encoder (#219).
case "${triple}" in
  macos-*|linux-*|mingw-x64) desktop=1 ;;
  *) desktop=0 ;;
esac
if [ "${desktop}" = 1 ]; then
  vpx_release="$(bundled_release vpx)"
fi
# The Linux trees compile NVDEC and VAAPI against pinned headers (#217).
case "${triple}" in
  linux-*) linux=1 ;;
  *) linux=0 ;;
esac
if [ "${linux}" = 1 ]; then
  nv_release="$(bundled_release nv-codec-headers)"
  libva_release="$(bundled_release libva)"
fi
# The Windows tree compiles NVENC and AMF against pinned headers (#218).
case "${triple}" in
  mingw-x64) windows=1 ;;
  *) windows=0 ;;
esac
if [ "${windows}" = 1 ]; then
  nv_release="$(bundled_release nv-codec-headers)"
  amf_release="$(bundled_release amf-headers)"
  # The Windows tree carries its own zlib, because Windows has none (#317).
  zlib_release="$(bundled_release zlib)"
fi

# --- stage the license texts + build info ---------------------------------------------------
if [ ! -d "${ffmpeg_src}" ]; then
  echo "::error::FFmpeg source tree not found at ${ffmpeg_src} (needed for license texts + build info)" >&2
  exit 1
fi

legal_files=("COPYING.LGPLv2.1" "LICENSE.md")
if [ "${license}" = "gpl" ]; then
  legal_files+=("COPYING.GPLv2" "COPYING.GPLv3")
fi

stage="$(mktemp -d)"
trap 'rm -rf "${stage}"' EXIT
for f in "${legal_files[@]}"; do
  if [ ! -f "${ffmpeg_src}/${f}" ]; then
    echo "::error::license file ${ffmpeg_src}/${f} missing, cannot ship a compliant zip" >&2
    exit 1
  fi
  cp "${ffmpeg_src}/${f}" "${stage}/"
done
# Taken from the checkout the bake built, so the notice follows the dav1d version.
if [ ! -f "${dav1d_src}/COPYING" ]; then
  echo "::error::dav1d licence ${dav1d_src}/COPYING missing, cannot ship a compliant zip" >&2
  exit 1
fi
cp "${dav1d_src}/COPYING" "${stage}/COPYING.dav1d"
bundled_legal=(COPYING.opus COPYING.lame)
if [ "${desktop}" = 1 ]; then
  bundled_legal+=(COPYING.libvpx PATENTS.libvpx)
fi
if [ "${linux}" = 1 ]; then
  bundled_legal+=(COPYING.nv-codec-headers COPYING.libva)
fi
if [ "${windows}" = 1 ]; then
  bundled_legal+=(COPYING.nv-codec-headers COPYING.amf-headers COPYING.zlib)
fi
for bundled in "${bundled_legal[@]}"; do
  if [ ! -f "${src}/lib/kiteffmpeg/${bundled}" ]; then
    echo "::error::${src}/lib/kiteffmpeg/${bundled} missing, cannot ship a compliant zip (bake the tree again)" >&2
    exit 1
  fi
  cp "${src}/lib/kiteffmpeg/${bundled}" "${stage}/${bundled}"
done
# Every licence text the stage holds goes into the zip.
legal_files+=("COPYING.dav1d" "${bundled_legal[@]}")

commit="$(git -C "${ffmpeg_src}" rev-parse HEAD 2>/dev/null || echo "unknown")"

cat > "${stage}/BUILD-INFO.txt" <<EOF
FFmpeg build info: KiteFFmpeg vendored binaries
===============================================
FFmpeg version:   ${version}
Git commit:       ${commit}
Source code:      https://github.com/FFmpeg/FFmpeg/tree/${version}
Target:           ${triple}
License profile:  ${license}
Build date (UTC): $(date -u +"%Y-%m-%dT%H:%M:%SZ")
Configure:        ${configure_line}
${libraries_line}
${hardware_line}
libopus:          ${opus_release%@*} (opus-${opus_release%@*}.tar.gz, SHA-256 ${opus_release#*@})
LAME:             ${lame_release%@*} (lame-${lame_release%@*}.tar.gz, SHA-256 ${lame_release#*@})
$(if [ "${desktop}" = 1 ]; then
  echo "libvpx:           ${vpx_release%@*} (libvpx-${vpx_release%@*}.tar.gz, SHA-256 ${vpx_release#*@})"
fi)
$(if [ "${linux}" = 1 ]; then
  echo "nv-codec-headers: ${nv_release%@*} (nv-codec-headers-${nv_release%@*}.tar.gz, SHA-256 ${nv_release#*@})"
  echo "libva headers:    ${libva_release%@*} (libva-${libva_release%@*}.tar.bz2, SHA-256 ${libva_release#*@})"
fi)$(if [ "${windows}" = 1 ]; then
  echo "nv-codec-headers: ${nv_release%@*} (nv-codec-headers-${nv_release%@*}.tar.gz, SHA-256 ${nv_release#*@})"
  echo "zlib:             ${zlib_release%@*} (zlib-${zlib_release%@*}.tar.gz, SHA-256 ${zlib_release#*@})"
  echo "AMF headers:      ${amf_release%@*} (AMF-headers-v${amf_release%@*}.tar.gz, SHA-256 ${amf_release#*@})"
fi)

FFmpeg is licensed under the LGPL v2.1 or later; builds with --enable-gpl are covered by the
GPL instead. See the bundled COPYING.* files and LICENSE.md. This build is the source-code tree
above, at the exact tag and commit recorded in this file, with KiteFFmpeg's patches applied: the
ones lib/kiteffmpeg/ffmpeg-patches.txt lists. The complete corresponding source is that tag plus
those patches. Both are assets of the KiteFFmpeg release this zip came from, as
ffmpeg-${version}-source.tar.gz and ffmpeg-${version}-patches.tar.gz, and the patches are also
in native/patches/ffmpeg of the KiteFFmpeg repository.

LAME is licensed under the LGPL v2 or later (COPYING.lame). Its complete corresponding source is
lame-${lame_release%@*}.tar.gz with no changes, an asset of the same KiteFFmpeg release. libopus is
BSD-3-Clause (COPYING.opus) and is built unchanged from the release named above. dav1d is
BSD-2-Clause (COPYING.dav1d).
EOF
if [ "${triple}" = "mingw-x64" ]; then
  cat >> "${stage}/BUILD-INFO.txt" <<EOF

This build also compiles the AV1 structs of mingw-w64's dxva.h (LGPL v2.1 or later), which
KiteFFmpeg puts ahead of the MinGW sysroot. The copy is in compat/mingw of
ffmpeg-${version}-patches.tar.gz and in native/compat/mingw of the KiteFFmpeg repository.
EOF
fi
if [ "${desktop}" = 1 ]; then
  cat >> "${stage}/BUILD-INFO.txt" <<EOF

libvpx is BSD-3-Clause (COPYING.libvpx), with Google's patent grant in PATENTS.libvpx. It is built
unchanged from the release tarball named above, with the VP9 encoder only.
EOF
fi

if [ "${linux}" = 1 ]; then
  cat >> "${stage}/BUILD-INFO.txt" <<EOF

NVDEC, NVENC and VAAPI compile against the nv-codec-headers and libva headers named above, both
MIT (COPYING.nv-codec-headers and COPYING.libva). No NVIDIA library and no libva is linked.
FFmpeg opens libcuda, libnvcuvid and libnvidia-encode at run time, and lib/libkiteffmpeg_va.a
opens libva.so.2 and libva-drm.so.2 at run time. Its source is native/vaapi-shim of the
KiteFFmpeg repository.
EOF
fi

if [ "${windows}" = 1 ]; then
  cat >> "${stage}/BUILD-INFO.txt" <<EOF

NVENC and AMF compile against the nv-codec-headers and AMF headers named above, both MIT
(COPYING.nv-codec-headers and COPYING.amf-headers). No NVIDIA, AMD or Media Foundation library
is linked. FFmpeg opens nvEncodeAPI64.dll, amfrt64.dll and mfplat.dll at run time.
lib/libz.a is the zlib release named above, under the zlib licence (COPYING.zlib).
EOF
fi

cp "${bake_inputs}" "${stage}/BAKE-INPUTS.txt"

# --- self-containment check -----------------------------------------------------------------
# Every profile is PORTABLE and dav1d is MANDATORY: the one third-party archive, the cross-built
# libdav1d.a, is copied into the tree's lib/ by BuildFFmpegTask itself. A zip without it would
# ship an FFmpeg that plays zero AV1 in software, which is exactly the silent hole embedding it
# closed, so its absence is fatal here.
for archive in libdav1d libopus libmp3lame; do
  if [ ! -f "${src}/lib/${archive}.a" ]; then
    echo "::error::${src}/lib/${archive}.a is missing; it is mandatory in every tree (bake the tree again)" >&2
    exit 1
  fi
done
for archive in libkiteffmpeg_va; do
  if [ "${linux}" = 1 ] && [ ! -f "${src}/lib/${archive}.a" ]; then
    echo "::error::${src}/lib/${archive}.a is missing; every Linux tree carries it (bake the tree again)" >&2
    exit 1
  fi
  if [ "${linux}" = 0 ] && [ -f "${src}/lib/${archive}.a" ]; then
    echo "::error::${src}/lib/${archive}.a is in a ${triple} tree; only the Linux trees carry it" >&2
    exit 1
  fi
done
for archive in libz; do
  if [ "${windows}" = 1 ] && [ ! -f "${src}/lib/${archive}.a" ]; then
    echo "::error::${src}/lib/${archive}.a is missing; the Windows tree carries it (bake the tree again)" >&2
    exit 1
  fi
  if [ "${windows}" = 0 ] && [ -f "${src}/lib/${archive}.a" ]; then
    echo "::error::${src}/lib/${archive}.a is in a ${triple} tree; only the Windows tree carries it" >&2
    exit 1
  fi
done
for archive in libvpx; do
  if [ "${desktop}" = 1 ] && [ ! -f "${src}/lib/${archive}.a" ]; then
    echo "::error::${src}/lib/${archive}.a is missing; every desktop tree carries it (bake the tree again)" >&2
    exit 1
  fi
  if [ "${desktop}" = 0 ] && [ -f "${src}/lib/${archive}.a" ]; then
    echo "::error::${src}/lib/${archive}.a is in a ${triple} tree; only the desktop trees carry it" >&2
    exit 1
  fi
done

# --- zip + checksum -------------------------------------------------------------------------
mkdir -p dist
asset="ffmpeg-${version}-${license}-${triple}.zip"
dist_abs="$(cd dist && pwd)"
rm -f "${dist_abs}/${asset}"

( cd "${src}" && zip -r -q "${dist_abs}/${asset}" include lib )
( cd "${stage}" && zip -q "${dist_abs}/${asset}" "${legal_files[@]}" BUILD-INFO.txt BAKE-INPUTS.txt )
# The zip must hold every licence text at its root. COPYING.dav1d was staged but never zipped
# until #220, so check the archive itself rather than the stage.
listing="$(unzip -Z1 "${dist_abs}/${asset}")"
for f in "${legal_files[@]}" BUILD-INFO.txt BAKE-INPUTS.txt; do
  if ! grep -qx "${f}" <<<"${listing}"; then
    echo "::error::${asset} holds no ${f} at its root" >&2
    exit 1
  fi
done
( cd dist && { sha256sum "${asset}" 2>/dev/null || shasum -a 256 "${asset}"; } > "${asset}.sha256" )

echo "packaged dist/${asset} (+ ${legal_files[*]} BUILD-INFO.txt BAKE-INPUTS.txt)"
cat "dist/${asset}.sha256"
