#!/usr/bin/env bash
# Compares each pinned native library with the newest release tag of its upstream repository.
#
# The pins come from the build recipes: FFmpeg and dav1d from their DEFAULT_SOURCE_REF, libopus,
# LAME, libvpx, zlib and the header packages from the version of their PinnedTarball, the libass chain
# from BuildAssChainTask.SOURCES. GNU libiconv comes into the Windows library from the toolchain of
# Kotlin/Native, and native-sbom.sh names its version. The script prints a Markdown table with one row per library. LAME has no git repository, so its
# releases are the version folders of its SourceForge file list, read from the RSS feed.
#
# Below the table, scripts/upstream-news.py lists the commits on the release branch of a library after
# its pin, and the advisories of its pinned version. scripts/upstream-read.txt holds what a person read.
#
# Exit code: 0 when every pin is the newest release and nothing is unread, 2 when a pin is behind or
# something is unread, 1 on an error (a pin that the recipes do not hold, or an upstream that does not
# answer).
#
# Usage: scripts/check-upstream-pins.sh [--root DIR] [--tags-from DIR] [--read FILE]
#   --root DIR       read the recipes under DIR instead of this repository (for tests)
#   --tags-from DIR  read the tags of each library from DIR/<library> instead of git ls-remote, and what
#                    upstream-news.py asks from the files that it describes
#   --read FILE      the list of what was read, instead of scripts/upstream-read.txt
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
tags_from=""
read_list="$(cd "$(dirname "$0")" && pwd)/upstream-read.txt"
while [ $# -gt 0 ]; do
    case "$1" in
        --root) root="$2"; shift 2 ;;
        --tags-from) tags_from="$2"; shift 2 ;;
        --read) read_list="$2"; shift 2 ;;
        *) echo "unknown argument: $1" >&2; exit 1 ;;
    esac
done

src="$root/build-plugins/native-build/src"
error() { echo "check-upstream-pins: $*" >&2; exit 1; }

# "name<TAB>url<TAB>tag" for each pin.
pins() {
    local ffmpeg dav1d
    ffmpeg=$(sed -n 's/.*const val DEFAULT_SOURCE_REF = "\([^"]*\)".*/\1/p' "$src/BuildFFmpegTask.kt")
    dav1d=$(sed -n 's/.*const val DEFAULT_SOURCE_REF = "\([^"]*\)".*/\1/p' "$src/BuildDav1dTask.kt")
    [ -n "$ffmpeg" ] || error "BuildFFmpegTask.kt holds no DEFAULT_SOURCE_REF"
    [ -n "$dav1d" ] || error "BuildDav1dTask.kt holds no DEFAULT_SOURCE_REF"
    printf 'FFmpeg\thttps://github.com/FFmpeg/FFmpeg.git\t%s\n' "$ffmpeg"
    printf 'dav1d\thttps://code.videolan.org/videolan/dav1d.git\t%s\n' "$dav1d"
    local opus lame vpx
    opus=$(sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/BuildOpusTask.kt")
    lame=$(sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/BuildLameTask.kt")
    vpx=$(sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/BuildVpxTask.kt")
    [ -n "$opus" ] || error "BuildOpusTask.kt holds no PinnedTarball version"
    [ -n "$lame" ] || error "BuildLameTask.kt holds no PinnedTarball version"
    [ -n "$vpx" ] || error "BuildVpxTask.kt holds no PinnedTarball version"
    printf 'libopus\thttps://gitlab.xiph.org/xiph/opus.git\tv%s\n' "$opus"
    printf 'LAME\thttps://sourceforge.net/projects/lame/rss?path=/lame\t%s\n' "$lame"
    printf 'libvpx\thttps://chromium.googlesource.com/webm/libvpx\tv%s\n' "$vpx"
    local nv amf va zlib iconv
    nv=$(sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/NvCodecHeaders.kt")
    amf=$(sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/AmfHeaders.kt")
    va=$(sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/LibvaHeaders.kt")
    zlib=$(sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/BuildZlibTask.kt")
    iconv=$(sed -n 's/^WINDOWS_LIBICONV="\([^"]*\)"$/\1/p' "$root/scripts/native-sbom.sh")
    [ -n "$nv" ] && [ -n "$amf" ] && [ -n "$va" ] || error "a header package has no PinnedTarball version"
    [ -n "$zlib" ] || error "BuildZlibTask.kt holds no PinnedTarball version"
    [ -n "$iconv" ] || error "native-sbom.sh names no libiconv version"
    printf 'nv-codec-headers\thttps://github.com/FFmpeg/nv-codec-headers.git\tn%s\n' "$nv"
    printf 'AMF\thttps://github.com/GPUOpen-LibrariesAndSDKs/AMF.git\tv%s\n' "$amf"
    printf 'libva\thttps://github.com/intel/libva.git\t%s\n' "$va"
    printf 'zlib\thttps://github.com/madler/zlib.git\tv%s\n' "$zlib"
    printf 'libiconv\thttps://git.savannah.gnu.org/git/libiconv.git\tv%s\n' "$iconv"
    # PinnedSource("name", "url", "tag", "commit") entries, which span several lines.
    perl -0777 -ne 'while (/PinnedSource\(\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)"/g) { print "$1\t$2\t$3\n" }' \
        "$src/BuildAssChainTask.kt"
}

# The release tags of a library match this pattern. The first group is its version.
release_pattern() {
    case "$1" in
        FFmpeg) echo '^n([0-9]+(\.[0-9]+)*)$' ;;
        fribidi) echo '^v([0-9]+\.[0-9]+\.[0-9]+)$' ;;
        libopus) echo '^v([0-9]+\.[0-9]+(\.[0-9]+)?)$' ;;
        libvpx) echo '^v([0-9]+\.[0-9]+\.[0-9]+)$' ;;
        LAME) echo '^([0-9]+\.[0-9]+(\.[0-9]+)?)$' ;;
        freetype) echo '^VER-([0-9]+-[0-9]+-[0-9]+)$' ;;
        nv-codec-headers) echo '^n([0-9]+(\.[0-9]+)+)$' ;;
        AMF) echo '^v([0-9]+\.[0-9]+\.[0-9]+)$' ;;
        zlib) echo '^v([0-9]+\.[0-9]+(\.[0-9]+){0,2})$' ;;
        libiconv) echo '^v([0-9]+\.[0-9]+(\.[0-9]+)?)$' ;;
        dav1d | harfbuzz | libass | libva) echo '^([0-9]+\.[0-9]+\.[0-9]+)$' ;;
        *) error "no release pattern for $1" ;;
    esac
}

# The version in a tag, with dots, or nothing when the tag is not a release.
version_of() {
    printf '%s\n' "$2" | perl -ne "if (/$(release_pattern "$1")/) { (\$v = \$1) =~ s/-/./g; print \$v }"
}

upstream_tags() {
    if [ -n "$tags_from" ]; then
        local file
        file="$tags_from/$(echo "$1" | tr '[:upper:]' '[:lower:]')"
        [ -f "$file" ] || error "no tag file for $1 in $tags_from"
        cat "$file"
    elif [ "$1" = LAME ]; then
        # Each release is a folder: .../files/lame/<version>/<file>/download.
        curl -fsSL --retry 3 --retry-all-errors "$2" | grep -oE '/files/lame/[0-9][0-9.]*/' | cut -d/ -f4 | sort -u ||
            error "$2 did not answer"
    else
        git ls-remote --tags --refs "$2" | sed 's#.*refs/tags/##' || error "$2 did not answer"
    fi
}

expected="FFmpeg dav1d libopus LAME libvpx nv-codec-headers AMF libva zlib libiconv fribidi freetype harfbuzz libass"
all=$(pins)
for name in $expected; do
    grep -q "^$name	" <<<"$all" || error "the recipes hold no pin for $name"
done

behind=0
echo "| Library | Pin | Latest release | State |"
echo "| --- | --- | --- | --- |"
while IFS=$'\t' read -r name url tag; do
    pinned=$(version_of "$name" "$tag")
    [ -n "$pinned" ] || error "the $name pin $tag is not a release tag"
    tags=$(upstream_tags "$name" "$url")
    latest_tag=""
    latest=""
    while IFS= read -r candidate; do
        v=$(version_of "$name" "$candidate")
        [ -n "$v" ] || continue
        if [ -z "$latest" ] || [ "$(printf '%s\n%s\n' "$latest" "$v" | sort -V | tail -1)" = "$v" ]; then
            latest="$v"
            latest_tag="$candidate"
        fi
    done <<<"$tags"
    [ -n "$latest" ] || error "$url has no release tag"
    if [ "$pinned" = "$latest" ] || [ "$(printf '%s\n%s\n' "$pinned" "$latest" | sort -V | tail -1)" = "$pinned" ]; then
        state="current"
    elif decision=$(awk -v name="$name" -v tag="$latest_tag" \
        '$1 == name && $2 == tag { $1 = $2 = ""; sub(/^ */, ""); print; found = 1; exit } END { exit !found }' "$read_list"); then
        state="behind, read: $decision"
    else
        state="behind"
        behind=1
    fi
    echo "| $name | $tag | $latest_tag | $state |"
done <<<"$(grep -E "^($(echo "$expected" | tr ' ' '|'))	" <<<"$all")"

news=(python3 "$(dirname "$0")/upstream-news.py" --read "$read_list")
[ -z "$tags_from" ] || news+=(--from "$tags_from")
status=0
"${news[@]}" <<<"$all" || status=$?
case "$status" in
    0) ;;
    2) behind=1 ;;
    *) error "upstream-news.py failed" ;;
esac

[ "$behind" = 0 ] || exit 2
