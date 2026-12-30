#!/usr/bin/env bash
#
# Writes the bill of materials for the native code that KiteFFmpeg's published artifacts embed,
# as an SPDX 2.3 JSON document.
#
# Every published artifact with native code embeds FFmpeg and the dav1d AV1 decoder, linked statically.
# These are the klib of each target inside the Kotlin Archive of kiteffmpeg, the kiteffmpeg-natives-<platform> jar of each desktop platform,
# kiteffmpeg-android-natives and the two web jars. The document has one package for each of them,
# with its Maven purl and a CONTAINS relation to every library that it holds. All but the web jars
# also embed the libopus encoder and the LAME MP3 encoder. The desktop ones (macOS, Linux and Windows)
# also embed the libvpx VP9 encoder. The Linux ones compile NVDEC, NVENC and VAAPI against the
# nv-codec-headers and libva headers, and embed KiteFFmpeg's libva loader. The Windows one compiles
# NVENC and AMF against the nv-codec-headers and AMF headers, embeds zlib, and its JNI library holds
# the GNU libiconv and the libssp of Kotlin/Native's MSYS2 sysroot. All but the web jars come from the prebuilt
# archives on this repository's FFmpeg release, one archive for each target. For each archive the document
# records its download location and its SHA-256 digest. For each library it records the version,
# the source (a repository and tag, or a release tarball and its digest) and the licence. For FFmpeg it also records each patch that the archives say was applied. For each
# archive it also records the libraries outside FFmpeg that its configure enabled.
#
#   ./scripts/native-sbom.sh                  # writes build/sbom/kiteffmpeg-<VERSION>-native.spdx.json
#   ./scripts/native-sbom.sh --out FILE       # writes FILE
#   ./scripts/native-sbom.sh --archives DIR   # reads the archives from DIR, and downloads the missing ones into it
#   ./scripts/native-sbom.sh --web-jar FILE   # also records a web jar (kiteffmpeg-web-<VERSION>.jar); once for each file
#   ./scripts/native-sbom.sh --windows-jar FILE  # also reads the zlib version out of the Windows JNI library in this jar
#
# The archives are the ones that FFMPEG_VERSION and FFMPEG_ASSET_TAG in .github/workflows/publish.yml
# name, one for each target of the TargetTriple enum in build-plugins/native-build. Each archive needs its .sha256
# file beside it. The script refuses:
#
#   - an archive whose SHA-256 digest differs from its .sha256 file,
#   - an archive built from another FFmpeg version than FFMPEG_VERSION,
#   - an archive configured with --enable-gpl, --enable-nonfree or --enable-version3, because the
#     document then names the wrong licence,
#   - an archive whose BUILD-INFO.txt names other libraries outside FFmpeg than
#     ExternalLibraries.EXPECTED in build-plugins/native-build names for its target, because the
#     document then misses a library,
#   - a dav1d that is not the tag BuildDav1dTask pins,
#   - a libopus or LAME release that is not the tarball BuildOpusTask or BuildLameTask pins,
#   - a desktop archive whose libvpx is not the tarball BuildVpxTask pins, and an archive of
#     another target that holds libvpx,
#   - a Linux archive whose nv-codec-headers or libva headers are not the tarballs that
#     NvCodecHeaders or LibvaHeaders pins, or that holds no libva loader, and an archive of another
#     target that holds the loader,
#   - a Windows archive whose nv-codec-headers or AMF headers are not the tarballs that
#     NvCodecHeaders or AmfHeaders pins,
#   - a Windows archive whose zlib is not the tarball BuildZlibTask pins, and an archive of another
#     target that holds zlib,
#   - archives that disagree on the FFmpeg commit, the dav1d, libopus or LAME version or the patches,
#   - a patch that native/patches/ffmpeg does not hold at the same digest, because NOTICE promises
#     every patch in this repository,
#   - a web jar built from another FFmpeg version, commit or set of patches than the archives, with
#     no recorded emscripten version, or with no record of its dav1d patches,
#   - a Windows jar whose library names another zlib than the one BuildZlibTask pins,
#   - an NDK whose compiler-rt version this script does not know.
#
# Needs curl, unzip, shasum, strings and jq.
#
# Not listed: the libraries that the artifacts link from the platform and do not bundle, and the
# toolchain runtime code that every shared library links. Those libraries are zlib and iconv
# everywhere but on Windows, and the platform's media frameworks. Each archive names them.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORKFLOW="$ROOT/.github/workflows/publish.yml"
PATCHES="$ROOT/native/patches"
REPOSITORY="yuroyami/KiteFFmpeg"

# What the Windows builds take from Kotlin/Native's sysroot, msys2-mingw-w64-x86_64-2: GNU libiconv, and
# the libssp of its GCC. Neither carries a version text, so nothing here can prove them.
WINDOWS_LIBICONV="1.16"
WINDOWS_LIBSSP="9.2.0"

usage() { echo "usage: $0 [--out FILE] [--archives DIR] [--web-jar FILE]... [--windows-jar FILE]" >&2; exit 2; }
refuse() { echo "native-sbom.sh: $*" >&2; exit 1; }

out=""
archives=""
web_jars=()
windows_jar=""
while [ $# -gt 0 ]; do
    case "$1" in
        --out) [ $# -ge 2 ] || usage; out="$2"; shift 2 ;;
        --archives) [ $# -ge 2 ] || usage; archives="$2"; shift 2 ;;
        --web-jar) [ $# -ge 2 ] || usage; web_jars+=("$2"); shift 2 ;;
        --windows-jar) [ $# -ge 2 ] || usage; windows_jar="$2"; shift 2 ;;
        *) usage ;;
    esac
done

# One value from a file, or a refusal naming what is missing. More than one match is a refusal
# too, because the script cannot tell which one the build uses.
single() {
    local what="$1" value
    value="$(cat)"
    [ -n "$value" ] || refuse "could not read $what"
    [ "$(printf '%s\n' "$value" | wc -l | tr -d ' ')" = 1 ] || refuse "found more than one $what"
    printf '%s' "$value"
}

# The `version:` line under `publishing:` (the one under `kotlin:` is the Kotlin version).
version=$(awk '/^  publishing:/ { inside = 1; next } /^  [a-z]/ { inside = 0 }
    inside && /^    version:/ { print $2 }' "$ROOT/library.module-template.yaml" | tr -d '\r' |
    single "the publishing version in library.module-template.yaml")
ffmpeg_version=$(sed -n 's/^  FFMPEG_VERSION: *//p' "$WORKFLOW" | tr -d '\r' | single "FFMPEG_VERSION in publish.yml")
asset_tag=$(sed -n 's/^  FFMPEG_ASSET_TAG: *//p' "$WORKFLOW" | tr -d '\r' | single "FFMPEG_ASSET_TAG in publish.yml")
dav1d_tag=$(sed -n 's/^ *const val DEFAULT_SOURCE_REF = "\(.*\)"$/\1/p' \
    "$ROOT/build-plugins/native-build/src/BuildDav1dTask.kt" | single "the dav1d tag in BuildDav1dTask")
# The release tarball that a build task pins: "<version> <url> <sha256>".
pinned_tarball() {
    local file="$ROOT/build-plugins/native-build/src/$1.kt" v u h
    v=$(sed -n 's/^ *version = "\(.*\)",$/\1/p' "$file" | single "the version in $1")
    u=$(sed -n 's/^ *url = "\(.*\)",$/\1/p' "$file" | single "the url in $1")
    h=$(sed -n 's/^ *sha256 = "\([0-9a-f]\{64\}\)",$/\1/p' "$file" | single "the sha256 in $1")
    printf '%s %s %s' "$v" "$u" "$h"
}
read -r opus_version opus_url opus_sha <<<"$(pinned_tarball BuildOpusTask)"
read -r lame_version lame_url lame_sha <<<"$(pinned_tarball BuildLameTask)"
read -r vpx_version vpx_url vpx_sha <<<"$(pinned_tarball BuildVpxTask)"
read -r zlib_version zlib_url zlib_sha <<<"$(pinned_tarball BuildZlibTask)"
read -r nv_version nv_url nv_sha <<<"$(pinned_tarball NvCodecHeaders)"
read -r libva_version libva_url libva_sha <<<"$(pinned_tarball LibvaHeaders)"
read -r amf_version amf_url amf_sha <<<"$(pinned_tarball AmfHeaders)"
# The compiler-rt that the pinned NDK ships, from which the androidNativeArm64 klib takes helpers. The
# first line of AndroidVersion.txt in its LLVM toolchain names the version.
ndk=$(tr -d '[:space:]' < "$ROOT/.github/android-ndk-version.txt")
case "$ndk" in
    31.0.16996043) compiler_rt="23.0.1" ;;
    *) refuse "name the compiler-rt version of NDK $ndk in this script" ;;
esac
# The dirName of each TargetTriple entry, for example MacosArm64("macos-arm64", "MacosArm64").
triples=$(awk '/^enum class TargetTriple/ { inside = 1; next }
    inside && /^    ;/ { exit }
    inside && /^    [A-Za-z0-9]+\("[a-z0-9-]+"/ { split($0, part, "\""); print part[2] }' \
    "$ROOT/build-plugins/native-build/src/FFmpegPaths.kt")
[ -n "$triples" ] || refuse "could not read the TargetTriple enum"
# The entry name of each TargetTriple beside its dirName, for example "MacosArm64 macos-arm64".
entries=$(awk '/^enum class TargetTriple/ { inside = 1; next }
    inside && /^    ;/ { exit }
    inside && /^    [A-Za-z0-9]+\("[a-z0-9-]+"/ { split($0, part, "\""); name = $1; sub(/\(.*/, "", name); print name, part[2] }' \
    "$ROOT/build-plugins/native-build/src/FFmpegPaths.kt")
# The libraries outside FFmpeg that configure must enable for each target, one entry on each line:
# TargetTriple.MacosArm64 to of("libdav1d zlib | audiotoolbox videotoolbox"),
expected_libraries=$(sed -n 's/^ *TargetTriple\.\([A-Za-z0-9]*\) to of("\([^"]*\)"),$/\1 \2/p' \
    "$ROOT/build-plugins/native-build/src/ExternalLibraries.kt")
[ -n "$expected_libraries" ] || refuse "could not read ExternalLibraries.EXPECTED"
out="${out:-$ROOT/build/sbom/kiteffmpeg-$version-native.spdx.json}"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
[ -n "$archives" ] || archives="$work/archives"
mkdir -p "$archives"

# A field of BUILD-INFO.txt, such as "FFmpeg version:   n8.1.2".
field() { sed -n "s/^$1: *//p" | head -1 | tr -d '\r'; }

# The patch lines of a patch record: everything but the comment and "(none)".
patch_lines() { tr -d '\r' | awk '!/^#/ && NF && $0 != "(none)"'; }

# Library names separated by spaces, sorted, or "(none)" when there are none.
names() {
    local sorted
    sorted=$(printf '%s\n' $1 | awk 'NF && $0 != "(none)"' | sort | paste -sd' ' -)
    printf '%s' "${sorted:-(none)}"
}

# The dav1d tag with its dots escaped, and optionally the suffix that `git describe` adds, as the
# version string reads inside libdav1d.a: 1.6.0-0-gfea5342.
dav1d_pattern="$(printf '%s' "$dav1d_tag" | sed 's/\./\\./g')(-[0-9]+-g[0-9a-f]+)?"

records="$work/archives.jsonl"
: > "$records"
base="https://github.com/$REPOSITORY/releases/download/$asset_tag"
for triple in $triples; do
    asset="ffmpeg-$ffmpeg_version-lgpl-$triple.zip"
    url="$base/$asset"
    [ -f "$archives/$asset" ] || curl -fsSL --retry 3 --retry-all-errors -o "$archives/$asset" "$url"
    [ -f "$archives/$asset.sha256" ] || curl -fsSL --retry 3 --retry-all-errors -o "$archives/$asset.sha256" "$url.sha256"

    expected=$(awk 'NR == 1 { print $1 }' "$archives/$asset.sha256")
    digest=$(shasum -a 256 "$archives/$asset" | cut -d' ' -f1)
    [ "$digest" = "$expected" ] || refuse "$asset has digest $digest, but $asset.sha256 says $expected"
    # The digest this commit pins wins over the release's own .sha256, which a rerun of the
    # release could replace together with the zip (#188).
    pinned=$(awk -v n="$asset" '$2 == n { print $1 }' "$ROOT/.github/prebuilt-ffmpeg.sha256")
    [ "$digest" = "$pinned" ] || refuse "$asset has digest $digest, but .github/prebuilt-ffmpeg.sha256 pins ${pinned:-nothing}"

    info=$(unzip -p "$archives/$asset" BUILD-INFO.txt) || refuse "$asset holds no BUILD-INFO.txt"
    built=$(field "FFmpeg version" <<<"$info")
    [ "$built" = "$ffmpeg_version" ] || refuse "$asset was built from FFmpeg $built, but FFMPEG_VERSION is $ffmpeg_version"
    # The header the archive's own libraries were compiled with, which the release tarball spells
    # without the n.
    header=$({ unzip -p "$archives/$asset" include/libavutil/ffversion.h 2>/dev/null || true; } |
        sed -n 's/^#define FFMPEG_VERSION "\(.*\)"$/\1/p')
    [ "$header" = "$ffmpeg_version" ] || [ "$header" = "${ffmpeg_version#n}" ] ||
        refuse "$asset holds FFmpeg headers for '$header', not $ffmpeg_version"
    commit=$(field "Git commit" <<<"$info")
    [ -n "$commit" ] || refuse "$asset names no FFmpeg commit in BUILD-INFO.txt"
    configure=$(field "Configure" <<<"$info")
    [ -n "$configure" ] || refuse "$asset names no configure line in BUILD-INFO.txt"
    for flag in --enable-gpl --enable-nonfree --enable-version3; do
        case " $configure " in
            *" $flag "*) refuse "$asset was configured with $flag, so its licence is not LGPL-2.1-or-later" ;;
        esac
    done
    entry=$(awk -v t="$triple" '$2 == t { print $1 }' <<<"$entries")
    spec=$(awk -v e="$entry" '$1 == e { $1 = ""; print }' <<<"$expected_libraries")
    [ -n "$spec" ] || refuse "ExternalLibraries.EXPECTED names no libraries for $triple"
    libraries=$(field "External libraries" <<<"$info")
    hardware=$(field "Hardware acceleration libraries" <<<"$info")
    [ -n "$libraries" ] && [ -n "$hardware" ] ||
        refuse "$asset names no libraries outside FFmpeg in BUILD-INFO.txt, so it was built before #223"
    libraries=$(names "$libraries")
    hardware=$(names "$hardware")
    if [ "$libraries" != "$(names "${spec%%|*}")" ] || [ "$hardware" != "$(names "${spec#*|}")" ]; then
        refuse "$asset links $libraries | $hardware, but ExternalLibraries.EXPECTED names $(names "${spec%%|*}") | $(names "${spec#*|}") for $triple"
    fi

    # The patch record the build writes beside the configure line: a comment, then "(none)" or
    # one "<name>  sha256=<digest>" line per patch, in the order they were applied.
    record=$(unzip -p "$archives/$asset" lib/kiteffmpeg/ffmpeg-patches.txt) ||
        refuse "$asset holds no lib/kiteffmpeg/ffmpeg-patches.txt"
    patches=$(patch_lines <<<"$record")
    if [ -n "$patches" ] && printf '%s\n' "$patches" | grep -qvE '^[^ ]+  sha256=[0-9a-f]{64}$'; then
        refuse "$asset has a patch record this script cannot read: $patches"
    fi

    unzip -o -q "$archives/$asset" lib/libdav1d.a -d "$work/$triple" || refuse "$asset holds no lib/libdav1d.a"
    dav1d=$(strings -a "$work/$triple/lib/libdav1d.a" | { grep -xE "$dav1d_pattern" || true; } | sort -u)
    [ -n "$dav1d" ] || refuse "$asset holds a libdav1d.a that is not dav1d $dav1d_tag"
    [ "$(printf '%s\n' "$dav1d" | wc -l | tr -d ' ')" = 1 ] || refuse "$asset holds more than one dav1d version: $dav1d"
    # The libopus and LAME releases that the bake built, as package-ffmpeg.sh records them.
    opus=$(field "libopus" <<<"$info")
    [ "$opus" = "$opus_version (opus-$opus_version.tar.gz, SHA-256 $opus_sha)" ] ||
        refuse "$asset names libopus '${opus:-nothing}', but BuildOpusTask pins $opus_version at $opus_sha"
    lame=$(field "LAME" <<<"$info")
    [ "$lame" = "$lame_version (lame-$lame_version.tar.gz, SHA-256 $lame_sha)" ] ||
        refuse "$asset names LAME '${lame:-nothing}', but BuildLameTask pins $lame_version at $lame_sha"
    unzip -o -q "$archives/$asset" lib/libopus.a lib/libmp3lame.a -d "$work/$triple" ||
        refuse "$asset holds no lib/libopus.a or no lib/libmp3lame.a"
    # opus_get_version_string() answers this string, so it is inside the archive. grep reads the
    # whole stream: an early exit would end strings with SIGPIPE, which pipefail reports.
    opus_string=$(strings -a "$work/$triple/lib/libopus.a" | { grep -x "libopus $opus_version" || true; } | sort -u)
    [ -n "$opus_string" ] || refuse "$asset holds a libopus.a that is not libopus $opus_version"

    # The desktop video encoders (#219): the archives that ExternalLibraries.EXPECTED gives libvpx.
    vpx=""
    case " $libraries " in
        *" libvpx "*)
            vpx=$(field "libvpx" <<<"$info")
            [ "$vpx" = "$vpx_version (${vpx_url##*/}, SHA-256 $vpx_sha)" ] ||
                refuse "$asset names libvpx '${vpx:-nothing}', but BuildVpxTask pins $vpx_version at $vpx_sha"
            unzip -o -q "$archives/$asset" lib/libvpx.a -d "$work/$triple" ||
                refuse "$asset holds no lib/libvpx.a"
            # The VP9 encoder names itself with the release. A bare "v1.17.0" can run into the byte before it.
            vpx_string=$(strings -a "$work/$triple/lib/libvpx.a" | { grep -F "WebM Project VP9 Encoder v$vpx_version" || true; } | sort -u)
            [ -n "$vpx_string" ] || refuse "$asset holds a libvpx.a that is not libvpx $vpx_version"
            ;;
        *)
            if unzip -Z1 "$archives/$asset" | grep -qx 'lib/libvpx\.a'; then
                refuse "$asset holds libvpx, which only the desktop archives carry"
            fi
            ;;
    esac
    # The NVIDIA headers (#217, #218): the archives that ExternalLibraries.EXPECTED gives ffnvcodec.
    nv=""
    case " $hardware " in
        *" ffnvcodec "*)
            nv=$(field "nv-codec-headers" <<<"$info")
            [ "$nv" = "$nv_version (${nv_url##*/}, SHA-256 $nv_sha)" ] ||
                refuse "$asset names nv-codec-headers '${nv:-nothing}', but NvCodecHeaders pins $nv_version at $nv_sha"
            ;;
    esac
    # The AMD headers of the Windows encoders (#218): the archives that ExternalLibraries.EXPECTED gives amf.
    amf=""
    case " $hardware " in
        *" amf "*)
            amf=$(field "AMF headers" <<<"$info")
            [ "$amf" = "$amf_version (${amf_url##*/}, SHA-256 $amf_sha)" ] ||
                refuse "$asset names AMF headers '${amf:-nothing}', but AmfHeaders pins $amf_version at $amf_sha"
            ;;
    esac
    # The zlib of the Windows tree (#317). Every other target takes zlib from its system.
    if [ "$triple" = mingw-x64 ]; then
        zlib=$(field "zlib" <<<"$info")
        [ "$zlib" = "$zlib_version (${zlib_url##*/}, SHA-256 $zlib_sha)" ] ||
            refuse "$asset names zlib '${zlib:-nothing}', but BuildZlibTask pins $zlib_version at $zlib_sha"
        unzip -o -q "$archives/$asset" lib/libz.a -d "$work/$triple" || refuse "$asset holds no lib/libz.a"
        zlib_string=$(strings -a "$work/$triple/lib/libz.a" | { grep -F "inflate $zlib_version Copyright" || true; })
        [ -n "$zlib_string" ] || refuse "$asset holds a libz.a that is not zlib $zlib_version"
    elif grep -qx 'lib/libz\.a' <<<"$(unzip -Z1 "$archives/$asset")"; then
        refuse "$asset holds zlib, which only the Windows archive carries"
    fi
    # The Linux hardware decoders (#217): the archives that ExternalLibraries.EXPECTED gives vaapi.
    libva=""
    case " $hardware " in
        *" vaapi "*)
            libva=$(field "libva headers" <<<"$info")
            [ "$libva" = "$libva_version (${libva_url##*/}, SHA-256 $libva_sha)" ] ||
                refuse "$asset names libva headers '${libva:-nothing}', but LibvaHeaders pins $libva_version at $libva_sha"
            # A listing in a variable: grep -q on a pipe can end unzip with SIGPIPE, which pipefail reports.
            grep -qx 'lib/libkiteffmpeg_va\.a' <<<"$(unzip -Z1 "$archives/$asset")" ||
                refuse "$asset holds no lib/libkiteffmpeg_va.a"
            ;;
        *)
            if grep -qx 'lib/libkiteffmpeg_va\.a' <<<"$(unzip -Z1 "$archives/$asset")"; then
                refuse "$asset holds the libva loader, which only the Linux archives carry"
            fi
            ;;
    esac
    rm -rf "${work:?}/$triple"

    jq -cn --arg asset "$asset" --arg triple "$triple" --arg url "$url" --arg digest "$digest" \
        --arg commit "$commit" --arg dav1d "$dav1d" --arg patches "$patches" \
        --arg opus "$opus" --arg lame "$lame" --arg vpx "$vpx" --arg nv "$nv" --arg libva "$libva" --arg amf "$amf" \
        --arg libraries "$libraries" --arg hardware "$hardware" \
        '{asset: $asset, triple: $triple, url: $url, digest: $digest, libraries: $libraries, hardware: $hardware,
          desktop: ($vpx != ""), linux: ($libva != ""), nvidia: ($nv != ""), amd: ($amf != ""), video: {vpx: $vpx},
          headers: {nv: $nv, libva: $libva, amf: $amf},
          built: {commit: $commit, dav1d: $dav1d, opus: $opus, lame: $lame, patches: $patches}}' >> "$records"
done

if [ "$(jq -c '.built' "$records" | sort -u | wc -l | tr -d ' ')" != 1 ]; then
    echo "native-sbom.sh: the archives were not built from the same sources:" >&2
    jq -r '"  \(.triple): \(.built)"' "$records" >&2
    exit 1
fi
if [ "$(jq -c 'select(.desktop) | .video' "$records" | sort -u | wc -l | tr -d ' ')" != 1 ]; then
    echo "native-sbom.sh: the desktop archives disagree on libvpx, or none carries it:" >&2
    jq -r 'select(.desktop) | "  \(.triple): \(.video)"' "$records" >&2
    exit 1
fi
if [ "$(jq -c 'select(.linux) | .headers' "$records" | sort -u | wc -l | tr -d ' ')" != 1 ]; then
    echo "native-sbom.sh: the Linux archives disagree on the hardware headers, or none carries them:" >&2
    jq -r 'select(.linux) | "  \(.triple): \(.headers)"' "$records" >&2
    exit 1
fi
if [ "$(jq -c 'select(.nvidia) | .headers.nv' "$records" | sort -u | wc -l | tr -d ' ')" != 1 ] ||
    [ "$(jq -c 'select(.amd) | .headers.amf' "$records" | sort -u | wc -l | tr -d ' ')" != 1 ]; then
    echo "native-sbom.sh: the archives disagree on the NVIDIA or AMD headers, or none carries them:" >&2
    jq -r 'select(.nvidia or .amd) | "  \(.triple): \(.headers)"' "$records" >&2
    exit 1
fi
commit=$(head -1 "$records" | jq -r '.built.commit')
dav1d=$(head -1 "$records" | jq -r '.built.dav1d')
patches=$(head -1 "$records" | jq -r '.built.patches')

# Records each patch line of a build as the file committed here: name, SHA-1 and SHA-256.
#   record_patches <ffmpeg|dav1d> <lines> <who carries them>
patch_records="$work/patches.jsonl"
: > "$patch_records"
record_patches() {
    local library="$1" lines="$2" who="$3" name digest_field recorded sha1 sha256
    [ -n "$lines" ] || return 0
    while read -r name digest_field; do
        recorded="${digest_field#sha256=}"
        [ -f "$PATCHES/$library/$name" ] || refuse "$who carry $name, which native/patches/$library does not hold"
        sha256=$(shasum -a 256 "$PATCHES/$library/$name" | cut -d' ' -f1)
        [ "$sha256" = "$recorded" ] ||
            refuse "$who carry $name with digest $recorded, but native/patches/$library holds $sha256"
        sha1=$(shasum -a 1 "$PATCHES/$library/$name" | cut -d' ' -f1)
        jq -cn --arg library "$library" --arg name "$name" --arg sha1 "$sha1" --arg sha256 "$sha256" \
            '{library: $library, name: $name, sha1: $sha1, sha256: $sha256}' >> "$patch_records"
    done <<<"$lines"
}
record_patches ffmpeg "$patches" "The archives"

if [ -n "$windows_jar" ]; then
    [ -f "$windows_jar" ] || refuse "no Windows jar at $windows_jar"
    unzip -o -q "$windows_jar" 'kiteffmpeg-native/windows-x64/*.dll' -d "$work/windows" || refuse "$windows_jar holds no JNI library"
    found=$(strings -a "$work"/windows/kiteffmpeg-native/windows-x64/*.dll | sed -n 's/^.*inflate \([0-9.]*\) Copyright.*$/\1/p' | sort -u)
    [ "$found" = "$zlib_version" ] || refuse "$windows_jar holds zlib '${found:-none}', but BuildZlibTask pins $zlib_version"
fi

# Each web jar, when there is one: the same FFmpeg source as the archives, its own compiler and its
# own dav1d, which takes the patches of native/patches/dav1d.
web_records="$work/web.jsonl"
: > "$web_records"
for web_jar in ${web_jars[@]+"${web_jars[@]}"}; do
    [ -f "$web_jar" ] || refuse "no web jar at $web_jar"
    module=$(basename "$web_jar" "-$version.jar")
    case "$module" in
        kiteffmpeg-web|kiteffmpeg-web-async) ;;
        *) refuse "$web_jar is not a web jar of version $version" ;;
    esac
    web_info=$(unzip -p "$web_jar" build-info/web-build-info.txt) || refuse "$web_jar holds no build-info/web-build-info.txt"
    web_built=$(field "FFmpeg version" <<<"$web_info")
    [ "$web_built" = "$ffmpeg_version" ] || refuse "$web_jar was built from FFmpeg $web_built, but FFMPEG_VERSION is $ffmpeg_version"
    web_commit=$(field "Git commit" <<<"$web_info")
    [ "$web_commit" = "$commit" ] || refuse "$web_jar was built from FFmpeg commit $web_commit, but the archives from $commit"
    emscripten=$(field "Emscripten" <<<"$web_info")
    [ -n "$emscripten" ] && [ "$emscripten" != unknown ] || refuse "$web_jar names no emscripten version"
    web_record=$(unzip -p "$web_jar" build-info/ffmpeg-patches.txt) || refuse "$web_jar holds no build-info/ffmpeg-patches.txt"
    [ "$(patch_lines <<<"$web_record")" = "$patches" ] || refuse "$web_jar carries other FFmpeg patches than the archives"
    dav1d_record=$(unzip -p "$web_jar" build-info/dav1d-patches.txt) || refuse "$web_jar holds no build-info/dav1d-patches.txt"
    web_dav1d=$(patch_lines <<<"$dav1d_record")
    # The codec modules the jar holds, which its package names.
    web_modules=$(unzip -Z1 "$web_jar" | grep -E '^[^/]+\.(mjs|wasm)$' | sort | paste -sd' ' -)
    [ -n "$web_modules" ] || refuse "$web_jar holds no codec module"
    web_digest=$(shasum -a 256 "$web_jar" | cut -d' ' -f1)
    jq -cn --arg module "$module" --arg digest "$web_digest" --arg dav1d "$web_dav1d" \
        --arg emscripten "$emscripten" --arg modules "$web_modules" \
        '{module: $module, digest: $digest, emscripten: $emscripten, modules: $modules, dav1d: $dav1d}' >> "$web_records"
done
if [ -s "$web_records" ]; then
    [ "$(jq -c '[.emscripten, .dav1d]' "$web_records" | sort -u | wc -l | tr -d ' ')" = 1 ] ||
        refuse "the web jars disagree on emscripten or on the dav1d patches"
    record_patches dav1d "$(head -1 "$web_records" | jq -r '.dav1d')" "The web jars"
fi

namespace_id=$(uuidgen 2>/dev/null | tr 'A-Z' 'a-z' || true)
mkdir -p "$(dirname "$out")"
jq -n --slurpfile archives "$records" --slurpfile patches "$patch_records" --slurpfile web "$web_records" \
    --arg version "$version" --arg ffmpeg "$ffmpeg_version" --arg release "$asset_tag" \
    --arg commit "$commit" --arg dav1d_tag "$dav1d_tag" --arg dav1d "$dav1d" \
    --arg opus_version "$opus_version" --arg opus_url "$opus_url" --arg opus_sha "$opus_sha" \
    --arg lame_version "$lame_version" --arg lame_url "$lame_url" --arg lame_sha "$lame_sha" \
    --arg vpx_version "$vpx_version" --arg vpx_url "$vpx_url" --arg vpx_sha "$vpx_sha" \
    --arg nv_version "$nv_version" --arg nv_url "$nv_url" --arg nv_sha "$nv_sha" \
    --arg libva_version "$libva_version" --arg libva_url "$libva_url" --arg libva_sha "$libva_sha" \
    --arg amf_version "$amf_version" --arg amf_url "$amf_url" --arg amf_sha "$amf_sha" \
    --arg zlib_version "$zlib_version" --arg zlib_url "$zlib_url" --arg zlib_sha "$zlib_sha" \
    --arg entries "$entries" --arg libiconv "$WINDOWS_LIBICONV" --arg libssp "$WINDOWS_LIBSSP" \
    --arg compiler_rt "$compiler_rt" --arg ndk "$ndk" \
    --arg namespace "${namespace_id:-$(date -u +%Y%m%d%H%M%S)}" \
    --arg created "$(date -u +%Y-%m-%dT%H:%M:%SZ)" '
    def plain: sub("^n"; "");
    def spdxid: gsub("[^A-Za-z0-9.-]"; "-");
    def libraries: [
        {id: "ffmpeg", name: "FFmpeg", tag: $ffmpeg, version: ($ffmpeg | plain),
         source: "https://github.com/FFmpeg/FFmpeg", homepage: "https://ffmpeg.org",
         download: "git+https://github.com/FFmpeg/FFmpeg@\($ffmpeg)",
         licence: "LGPL-2.1-or-later", cpe: "cpe:2.3:a:ffmpeg:ffmpeg:\($ffmpeg | plain):*:*:*:*:*:*:*",
         sourceInfo: ("Built from the \($ffmpeg) tag of https://github.com/FFmpeg/FFmpeg, commit \($commit), configured without --enable-gpl, --enable-nonfree or --enable-version3. "
             + (if any($patches[]; .library == "ffmpeg") then "The files that are PATCH_APPLIED to this package were applied to the source before configure."
                else "No patch was applied." end))},
        {id: "dav1d", name: "dav1d", tag: $dav1d_tag, version: $dav1d_tag,
         source: "https://code.videolan.org/videolan/dav1d.git", homepage: "https://code.videolan.org/videolan/dav1d",
         download: "git+https://code.videolan.org/videolan/dav1d.git@\($dav1d_tag)",
         licence: "BSD-2-Clause", cpe: "cpe:2.3:a:videolan:dav1d:\($dav1d_tag):*:*:*:*:*:*:*",
         sourceInfo: "Built from the \($dav1d_tag) tag of https://code.videolan.org/videolan/dav1d.git. The libdav1d.a in every archive reports \($dav1d)."},
        {id: "libopus", name: "libopus", version: $opus_version, download: $opus_url, sha256: $opus_sha,
         homepage: "https://opus-codec.org",
         licence: "BSD-3-Clause", cpe: "cpe:2.3:a:opus-codec:opus:\($opus_version):*:*:*:*:*:*:*",
         sourceInfo: "Built unchanged from the release tarball \($opus_url) (SHA-256 \($opus_sha)), without its DNN features. Only its encoder is used."},
        {id: "lame", name: "LAME", version: $lame_version, download: $lame_url, sha256: $lame_sha,
         homepage: "https://lame.sourceforge.io",
         licence: "LGPL-2.0-or-later", cpe: "cpe:2.3:a:lame_project:lame:\($lame_version):*:*:*:*:*:*:*",
         sourceInfo: "Built unchanged from the release tarball \($lame_url) (SHA-256 \($lame_sha)): the libmp3lame library only. The KiteFFmpeg release attaches the same tarball."},
        {id: "libvpx", name: "libvpx", version: $vpx_version, download: $vpx_url, sha256: $vpx_sha, desktopOnly: true,
         homepage: "https://www.webmproject.org",
         licence: "BSD-3-Clause", cpe: "cpe:2.3:a:webmproject:libvpx:\($vpx_version):*:*:*:*:*:*:*",
         sourceInfo: "Built unchanged from the release tarball \($vpx_url) (SHA-256 \($vpx_sha)), with the VP9 encoder only: no VP8 and no decoder. Only the desktop archives carry it."},
        {id: "nv-codec-headers", name: "nv-codec-headers", version: $nv_version, download: $nv_url, sha256: $nv_sha, nvidiaOnly: true,
         homepage: "https://github.com/FFmpeg/nv-codec-headers",
         licence: "MIT", cpe: "cpe:2.3:a:ffmpeg:nv-codec-headers:\($nv_version):*:*:*:*:*:*:*",
         sourceInfo: "Headers only, unchanged from the release tarball \($nv_url) (SHA-256 \($nv_sha)). FFmpeg compiles NVDEC and NVENC against them and opens the NVIDIA libraries at run time. Only the Linux and Windows archives carry code from them."},
        {id: "amf-headers", name: "AMF headers", version: $amf_version, download: $amf_url, sha256: $amf_sha, amdOnly: true,
         homepage: "https://github.com/GPUOpen-LibrariesAndSDKs/AMF",
         licence: "MIT", cpe: "cpe:2.3:a:amd:amf:\($amf_version):*:*:*:*:*:*:*",
         sourceInfo: "Headers only, unchanged from the release tarball \($amf_url) (SHA-256 \($amf_sha)). FFmpeg compiles its AMF encoders against them and opens amfrt64.dll at run time. Only the Windows archive carries code from them."},
        {id: "libva", name: "libva headers", version: $libva_version, download: $libva_url, sha256: $libva_sha, linuxOnly: true,
         homepage: "https://github.com/intel/libva",
         licence: "MIT", cpe: "cpe:2.3:a:intel:libva:\($libva_version):*:*:*:*:*:*:*",
         sourceInfo: "Headers only, unchanged from the release tarball \($libva_url) (SHA-256 \($libva_sha)). FFmpeg and the libva loader of native/vaapi-shim compile against them. The loader opens libva.so.2 at run time. Only the Linux archives carry code from them."},
        {id: "zlib", name: "zlib", version: $zlib_version, download: $zlib_url, sha256: $zlib_sha, windowsOnly: true,
         homepage: "https://zlib.net",
         licence: "Zlib", cpe: "cpe:2.3:a:zlib:zlib:\($zlib_version):*:*:*:*:*:*:*",
         sourceInfo: "Built unchanged from the release tarball \($zlib_url) (SHA-256 \($zlib_sha)). Only the Windows archive carries it. Every other target takes zlib from the platform."},
        {id: "libiconv", name: "GNU libiconv", version: $libiconv, sysroot: "mingw-x64",
         download: "https://ftp.gnu.org/pub/gnu/libiconv/libiconv-\($libiconv).tar.gz", homepage: "https://www.gnu.org/software/libiconv/",
         licence: "LGPL-2.0-or-later", cpe: "cpe:2.3:a:gnu:libiconv:\($libiconv):*:*:*:*:*:*:*",
         sourceInfo: "The libiconv.a of the MSYS2 mingw-w64 sysroot that Kotlin/Native ships (msys2-mingw-w64-x86_64-2). The Windows JNI library holds it, and a mingwX64 app links it from there. The FFmpeg release attaches the source tarball."},
        {id: "libssp", name: "GCC libssp", version: $libssp, sysroot: "mingw-x64",
         download: "https://ftp.gnu.org/gnu/gcc/gcc-\($libssp)/gcc-\($libssp).tar.xz", homepage: "https://gcc.gnu.org",
         licence: "GPL-3.0-or-later WITH GCC-exception-3.1",
         sourceInfo: "The libssp.a of the MSYS2 mingw-w64 sysroot that Kotlin/Native ships (msys2-mingw-w64-x86_64-2), the support code of the stack protector. The Windows JNI library holds it, and a mingwX64 app links it from there."},
        {id: "compiler-rt", name: "LLVM compiler-rt", version: $compiler_rt, klibOf: "android-arm64",
         download: "NOASSERTION", homepage: "https://compiler-rt.llvm.org",
         licence: "Apache-2.0 WITH LLVM-exception",
         sourceInfo: "The outline atomics helpers out of the compiler-rt builtins of Android NDK \($ndk). The androidNativeArm64 klib holds them."}
    ];
    # The libraries that only the web jars hold, when the document records web jars.
    def web_libraries: if ($web | length) == 0 then [] else [
        {id: "dav1d-web", name: "dav1d", version: $dav1d_tag,
         homepage: "https://code.videolan.org/videolan/dav1d",
         download: "git+https://code.videolan.org/videolan/dav1d.git@\($dav1d_tag)",
         licence: "BSD-2-Clause", cpe: "cpe:2.3:a:videolan:dav1d:\($dav1d_tag):*:*:*:*:*:*:*",
         sourceInfo: "Built with emscripten from the \($dav1d_tag) tag of https://code.videolan.org/videolan/dav1d.git for the web jars. The files that are PATCH_APPLIED to this package were applied to the source before configure."},
        {id: "emscripten", name: "Emscripten system libraries", version: $web[0].emscripten,
         homepage: "https://emscripten.org", download: "git+https://github.com/emscripten-core/emscripten@\($web[0].emscripten)",
         licence: "(MIT OR NCSA) AND MIT AND CC0-1.0 AND (Apache-2.0 WITH LLVM-exception)",
         sourceInfo: "The JavaScript runtime of Emscripten and the parts of musl, dlmalloc and compiler-rt that it links into each module. licenses/THIRD-PARTY.txt of each web jar names every part."}
    ] end;
    # The libraries that the archive given as input holds.
    def held: . as $archive | [libraries[] | select(.sysroot == null and .klibOf == null)
        | select((($archive.desktop) or (.desktopOnly | not)) and (($archive.linux) or (.linuxOnly | not))
            and (($archive.nvidia) or (.nvidiaOnly | not)) and (($archive.amd) or (.amdOnly | not))
            and (($archive.triple == "mingw-x64") or (.windowsOnly | not))) | .id];
    # Each published artifact with native code: its name, the archives inside it, and what else it
    # holds (contains) or links from the sysroot of the app that uses it (links).
    def artifacts:
        ($entries | split("\n") | map(split(" ") | {key: .[1], value: (.[0] | ascii_downcase)}) | from_entries) as $names
        | [$archives[] | .triple as $triple
            | {name: "kiteffmpeg-\($names[$triple] | sub("^android"; "androidnative"))", archives: [.], klib: true,
               contains: [libraries[] | select(.klibOf == $triple) | .id],
               links: [libraries[] | select(.sysroot == $triple) | .id],
               about: "The klib for \($triple). It is a part of the Kotlin Archive of kiteffmpeg."}]
        + [$archives[] | select(.desktop) | .triple as $triple
            | {name: "kiteffmpeg-natives-\(if $triple == "mingw-x64" then "windows-x64" else $triple end)", archives: [.],
               contains: [libraries[] | select(.sysroot == $triple) | .id], links: [],
               about: "The JNI library of the JVM for \($triple)."}]
        + [{name: "kiteffmpeg-android-natives", archives: [$archives[] | select(.triple | startswith("android-"))],
            contains: [], links: [], about: "The JNI libraries of the Android app ABIs."}]
        | map(. + {contains: (([.archives[] | held[]] | unique) + .contains)});
    def package($name): {
        SPDXID: "SPDXRef-\($name)",
        name: "io.github.yuroyami:\($name)",
        versionInfo: $version,
        downloadLocation: "https://repo1.maven.org/maven2/io/github/yuroyami/\($name)/\($version)/",
        homepage: "https://github.com/yuroyami/KiteFFmpeg",
        licenseDeclared: "Apache-2.0",
        licenseConcluded: "NOASSERTION",
        copyrightText: "NOASSERTION",
        filesAnalyzed: false,
        externalRefs: [{referenceCategory: "PACKAGE-MANAGER", referenceType: "purl",
            referenceLocator: "pkg:maven/io.github.yuroyami/\($name)@\($version)"}]
    };
    # A native klib is not an artifact of its own: it is a part of the Kotlin Archive (KAR) of kiteffmpeg.
    def in_kar($name): package($name) + {
        downloadLocation: "https://repo1.maven.org/maven2/io/github/yuroyami/kiteffmpeg/\($version)/kiteffmpeg-\($version).kar.xz",
        externalRefs: [{referenceCategory: "PACKAGE-MANAGER", referenceType: "purl",
            referenceLocator: "pkg:maven/io.github.yuroyami/kiteffmpeg@\($version)?type=kar.xz"}]
    };
    def relation($from; $type; $to): {spdxElementId: "SPDXRef-\($from)", relationshipType: $type, relatedSpdxElement: "SPDXRef-\($to)"};
    {
        spdxVersion: "SPDX-2.3",
        dataLicense: "CC0-1.0",
        SPDXID: "SPDXRef-DOCUMENT",
        name: "KiteFFmpeg \($version) embedded native code",
        documentNamespace: "https://github.com/yuroyami/KiteFFmpeg/spdx/kiteffmpeg-\($version)-native-\($namespace)",
        creationInfo: {created: $created, creators: ["Tool: KiteFFmpeg scripts/native-sbom.sh"]},
        packages: (
            [package("kiteffmpeg") + {comment: "The multiplatform module. Its Kotlin Archive holds the klib of every native target. On the JVM and Android, the packages it depends on hold the native code. Each package names what it holds. An app for the web adds one of the web jars."},
             package("kiteffmpeg-desktop-natives") + {comment: "No native code itself: it brings the kiteffmpeg-natives package of every desktop platform."}]
            + [artifacts[] | (if .klib then in_kar(.name) else package(.name) end) + {comment: "\(.about) It holds the libraries that it CONTAINS, linked statically. Each of those packages names its own licence."}]
            + [$web[] | package(.module) + {
                checksums: [{algorithm: "SHA256", checksumValue: .digest}],
                comment: "Web codec modules: \(.modules). Each embeds FFmpeg \($ffmpeg) at commit \($commit), with the same patches as the archives, and dav1d, compiled and linked by the publish workflow with emscripten \(.emscripten)."
            }]
            + [(libraries + web_libraries)[] | {
                SPDXID: "SPDXRef-\(.id)",
                name: .name,
                versionInfo: .version,
                downloadLocation: .download,
                homepage: .homepage,
                sourceInfo: .sourceInfo,
                licenseDeclared: .licence,
                licenseConcluded: .licence,
                copyrightText: "NOASSERTION",
                filesAnalyzed: false
            } + (if .cpe then {externalRefs: [{referenceCategory: "SECURITY", referenceType: "cpe23Type", referenceLocator: .cpe}]} else {} end)]
            + [$archives[] | {
                SPDXID: "SPDXRef-archive-\(.triple)",
                name: .asset,
                versionInfo: $release,
                downloadLocation: .url,
                checksums: [{algorithm: "SHA256", checksumValue: .digest}],
                licenseDeclared: "NOASSERTION",
                licenseConcluded: "NOASSERTION",
                copyrightText: "NOASSERTION",
                filesAnalyzed: false,
                comment: "Static FFmpeg, dav1d, libopus and LAME libraries\(if .desktop then ", and libvpx," else "" end)\(if .linux then " with the libva loader," else "" end)\(if .triple == "mingw-x64" then " with zlib," else "" end) for \(.triple), built by the release-binaries workflow of this repository. Its BUILD-INFO.txt names the FFmpeg commit, the configure line and the releases of the bundled libraries. Its FFmpeg configure enabled these libraries outside FFmpeg: \(.libraries); for hardware acceleration: \(.hardware). Apart from the bundled ones, they come from the platform and are not in the archive."
            }]
        ),
        files: [$patches[] | {
            SPDXID: "SPDXRef-patch-\(.library)-\(.name | spdxid)",
            fileName: "./native/patches/\(.library)/\(.name)",
            checksums: [{algorithm: "SHA1", checksumValue: .sha1}, {algorithm: "SHA256", checksumValue: .sha256}],
            licenseConcluded: "NOASSERTION",
            copyrightText: "NOASSERTION",
            comment: "Applied to the source of \(.library) before configure, in name order. Committed in this repository."
        }],
        relationships: (
            [relation("DOCUMENT"; "DESCRIBES"; "kiteffmpeg", "kiteffmpeg-desktop-natives", artifacts[].name, $web[].module)]
            + [relation("kiteffmpeg"; "DEPENDS_ON"; "kiteffmpeg-desktop-natives", "kiteffmpeg-android-natives")]
            + [relation("kiteffmpeg"; "CONTAINS"; artifacts[] | select(.klib) | .name)]
            + [relation("kiteffmpeg-desktop-natives"; "DEPENDS_ON"; artifacts[].name | select(startswith("kiteffmpeg-natives-")))]
            + [artifacts[] | relation(.name; "CONTAINS"; .contains[])]
            + [artifacts[] | relation(.name; "STATIC_LINK"; .links[])]
            + [$archives[] | relation("archive-\(.triple)"; "CONTAINS"; held[])]
            + [artifacts[] | relation("archive-\(.archives[].triple)"; "BUILD_DEPENDENCY_OF"; .name)]
            + [$web[] | relation(.module; "CONTAINS"; "ffmpeg", web_libraries[].id)]
            + [$web[] | relation(.module; "PACKAGE_OF"; "kiteffmpeg")]
            + [$patches[] | relation("patch-\(.library)-\(.name | spdxid)"; "PATCH_APPLIED";
                if .library == "ffmpeg" then "ffmpeg" else "\(.library)-web" end)]
        )
    }' > "$out"

echo "native-sbom.sh: $(jq '.packages | length' "$out") packages and $(jq '.files | length' "$out") patches from $(wc -l < "$records" | tr -d ' ') archives$( [ -s "$web_records" ] && echo " and $(wc -l < "$web_records" | tr -d ' ') web jars") in $out"
