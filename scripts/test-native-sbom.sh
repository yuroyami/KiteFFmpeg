#!/usr/bin/env bash
# Tests scripts/native-sbom.sh on small fixture archives, without the network (#317).
#
# The fixture is a copy of the files that the script reads its versions from, with archives and jars
# of a few bytes that name those versions. So the test also fails when a version moves in this
# repository and the script cannot follow it. Needs jq, unzip, zip and shasum.
set -euo pipefail

repo="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }

root="$work/repo"
mkdir -p "$root/scripts" "$root/.github/workflows" "$root/build-plugins/native-build" "$root/native"
cp "$repo/scripts/native-sbom.sh" "$root/scripts/"
cp "$repo/library.module-template.yaml" "$root/"
cp "$repo/.github/workflows/publish.yml" "$root/.github/workflows/"
cp "$repo/.github/android-ndk-version.txt" "$root/.github/"
cp -R "$repo/build-plugins/native-build/src" "$root/build-plugins/native-build/"
cp -R "$repo/native/patches" "$root/native/"
src="$root/build-plugins/native-build/src"

workflow_value() { sed -n "s/^  $1: *//p" "$repo/.github/workflows/publish.yml"; }
ffmpeg="$(workflow_value FFMPEG_VERSION)"
modules="$(sed -n 's/^ *KITE_MODULES: *//p' "$repo/.github/workflows/publish.yml")"
# These two hold Kotlin alone, so the document about native code has no package for them.
modules="$(tr ' ' '\n' <<< "$modules" | grep -vx -e kiteffmpeg-java -e kiteffmpeg-command | xargs)"
[ -n "$ffmpeg" ] && [ -n "$modules" ] || fail "publish.yml names no FFMPEG_VERSION or no KITE_MODULES"
version="$(awk '/^  publishing:/ { inside = 1; next } /^  [a-z]/ { inside = 0 }
    inside && /^    version:/ { print $2 }' "$repo/library.module-template.yaml")"
dav1d="$(sed -n 's/^ *const val DEFAULT_SOURCE_REF = "\(.*\)"$/\1/p' "$src/BuildDav1dTask.kt")"
# "<version> (<file name>, SHA-256 <digest>)", as package-ffmpeg.sh writes a pinned tarball.
pinned() {
    local url; value() { sed -n "s/^ *$1 = \"\(.*\)\",\$/\1/p" "$src/$2.kt"; }
    url="$(value url "$1")"
    printf '%s (%s, SHA-256 %s)' "$(value version "$1")" "${url##*/}" "$(value sha256 "$1")"
}
# The patch record that a build of ffmpeg or dav1d writes.
for library in ffmpeg dav1d; do
    (echo "# Source patches, in order."; cd "$repo/native/patches/$library" &&
        shasum -a 256 -- *.patch | awk '{ print $2 "  sha256=" $1 }') > "$work/$library-patches.txt"
done

archives="$work/archives"
mkdir -p "$archives"
: > "$root/.github/prebuilt-ffmpeg.sha256"
# Each target with its libraries: MacosArm64 libdav1d zlib | audiotoolbox videotoolbox
while read -r entry spec; do
    triple="$(sed -n "s/^    $entry(\"\([a-z0-9-]*\)\".*/\1/p" "$src/FFmpegPaths.kt")"
    tree="$work/trees/$triple"
    mkdir -p "$tree/lib/kiteffmpeg" "$tree/include/libavutil"
    echo "#define FFMPEG_VERSION \"${ffmpeg#n}\"" > "$tree/include/libavutil/ffversion.h"
    cp "$work/ffmpeg-patches.txt" "$tree/lib/kiteffmpeg/ffmpeg-patches.txt"
    printf '%s\n' "$dav1d" > "$tree/lib/libdav1d.a"
    printf 'libopus %s\n' "$(pinned BuildOpusTask | cut -d' ' -f1)" > "$tree/lib/libopus.a"
    echo "the MP3 encoder" > "$tree/lib/libmp3lame.a"
    printf 'WebM Project VP9 Encoder v%s\n' "$(pinned BuildVpxTask | cut -d' ' -f1)" > "$work/libvpx.a"
    {
        echo "FFmpeg version:   $ffmpeg"
        echo "Git commit:       0123456789abcdef"
        echo "Configure:        ./configure --enable-static"
        echo "External libraries: ${spec%%|*}"
        hardware="$(xargs <<< "${spec#*|}")"
        echo "Hardware acceleration libraries: ${hardware:-(none)}"
        echo "libopus:          $(pinned BuildOpusTask)"
        echo "LAME:             $(pinned BuildLameTask)"
        case " $spec " in *" libvpx "*) echo "libvpx:           $(pinned BuildVpxTask)"; cp "$work/libvpx.a" "$tree/lib/" ;; esac
        case " $spec " in *" ffnvcodec "*) echo "nv-codec-headers: $(pinned NvCodecHeaders)" ;; esac
        case " $spec " in *" amf "*) echo "AMF headers:      $(pinned AmfHeaders)" ;; esac
        if [ "$triple" = mingw-x64 ]; then
            echo "zlib:             $(pinned BuildZlibTask)"
            printf ' inflate %s Copyright 1995-2026 Mark Adler \n' "$(pinned BuildZlibTask | cut -d' ' -f1)" > "$tree/lib/libz.a"
        fi
        case " $spec " in *" vaapi "*) echo "libva headers:    $(pinned LibvaHeaders)"; echo loader > "$tree/lib/libkiteffmpeg_va.a" ;; esac
    } > "$tree/BUILD-INFO.txt"
    asset="ffmpeg-$ffmpeg-lgpl-$triple.zip"
    (cd "$tree" && zip -q -r "$archives/$asset" .)
    (cd "$archives" && shasum -a 256 "$asset" | tee "$asset.sha256" >> "$root/.github/prebuilt-ffmpeg.sha256")
done < <(sed -n 's/^ *TargetTriple\.\([A-Za-z0-9]*\) to of("\([^"]*\)"),$/\1 \2/p' "$src/ExternalLibraries.kt")

# web_jar <module> <folder>: a web jar with the two records of its patches.
web_jar() {
    local tree="$work/web/$1"
    mkdir -p "$tree/build-info" "$2"
    echo module > "$tree/kite.mjs"; echo module > "$tree/kite.wasm"
    printf 'FFmpeg version:   %s\nGit commit:       0123456789abcdef\nEmscripten:       7.0.1\n' "$ffmpeg" > "$tree/build-info/web-build-info.txt"
    cp "$work/ffmpeg-patches.txt" "$tree/build-info/ffmpeg-patches.txt"
    cp "$work/dav1d-patches.txt" "$tree/build-info/dav1d-patches.txt"
    rm -f "$2/$1-$version.jar"
    (cd "$tree" && zip -q -r "$2/$1-$version.jar" .)
}
web_jar kiteffmpeg-web "$work/jars"
web_jar kiteffmpeg-web-async "$work/jars"
# windows_jar <zlib version> <file>
windows_jar() {
    local tree="$work/windows-$1"
    mkdir -p "$tree/kiteffmpeg-native/windows-x64"
    printf ' inflate %s Copyright 1995-2017 Mark Adler \n' "$1" > "$tree/kiteffmpeg-native/windows-x64/kitecodec_jni.dll"
    (cd "$tree" && zip -q -r "$2" .)
}
windows_jar "$(pinned BuildZlibTask | cut -d' ' -f1)" "$work/jars/windows.jar"
# The zlib of the MSYS2 sysroot, which a link takes when the tree lacks its own.
windows_jar 1.2.11 "$work/jars/windows-other.jar"

out="$work/sbom.json"
sbom() { "$root/scripts/native-sbom.sh" --archives "$archives" --out "$out" "$@"; }
refuses() {
    local words="$1"; shift
    if sbom "$@" > "$work/log" 2>&1; then fail "this passed: $*"; fi
    grep -qF -- "$words" "$work/log" || { cat "$work/log" >&2; fail "no '$words' in the refusal"; }
}

# The form that runs before the web jars exist.
sbom > /dev/null
[ "$(jq '[.packages[] | select(.name | test("kiteffmpeg-web"))] | length' "$out")" = 0 ] || fail "a web package without a web jar"

sbom --web-jar "$work/jars/kiteffmpeg-web-$version.jar" --web-jar "$work/jars/kiteffmpeg-web-async-$version.jar" \
    --windows-jar "$work/jars/windows.jar" > /dev/null

holds() {
    jq -r --arg from "SPDXRef-$1" --arg type "${2:-CONTAINS}" '(.packages | map({key: .SPDXID, value: "\(.name) \(.versionInfo)"}) | from_entries) as $names
        | [.relationships[] | select(.spdxElementId == $from and .relationshipType == $type) | $names[.relatedSpdxElement]] | sort | join(", ")' "$out"
}
same() { [ "$2" = "$3" ] || fail "$1: expected '$2', found '$3'"; }

for module in $modules; do
    same "the purl of $module" "pkg:maven/io.github.yuroyami/$module@$version" \
        "$(jq -r --arg name "io.github.yuroyami:$module" '.packages[] | select(.name == $name) | .externalRefs[] | select(.referenceType == "purl") | .referenceLocator' "$out")"
done
# The 13 klibs, the five desktop jars, the Android jar, the two web jars and the two modules without native code.
same "the published packages" 23 "$(jq '[.packages[] | select(.name | startswith("io.github.yuroyami:"))] | length' "$out")"
same "a described package for each" 23 "$(jq '[.relationships[] | select(.relationshipType == "DESCRIBES")] | length' "$out")"
same "no relation to a missing package" 0 "$(jq '([.packages[].SPDXID, .files[].SPDXID, .SPDXID]) as $ids
    | [.relationships[] | select(([.spdxElementId, .relatedSpdxElement] - $ids) != [])] | length' "$out")"
same "no doubled id" 0 "$(jq '[.packages[].SPDXID, .files[].SPDXID] | (length - (unique | length))' "$out")"

number() { pinned "$1" | cut -d' ' -f1; }
base="FFmpeg ${ffmpeg#n}, LAME $(number BuildLameTask)"
tail="dav1d $dav1d, libopus $(number BuildOpusTask)"
desktop="$tail, libvpx $(number BuildVpxTask)"
same "the Windows JNI library" "AMF headers $(number AmfHeaders), FFmpeg ${ffmpeg#n}, GCC libssp 9.2.0, GNU libiconv 1.16, LAME $(number BuildLameTask), $desktop, nv-codec-headers $(number NvCodecHeaders), zlib $(number BuildZlibTask)" "$(holds kiteffmpeg-natives-windows-x64)"
same "what the Windows klib links" "GCC libssp 9.2.0, GNU libiconv 1.16" "$(holds kiteffmpeg-mingwx64 STATIC_LINK)"
same "the Windows klib" "AMF headers $(number AmfHeaders), FFmpeg ${ffmpeg#n}, LAME $(number BuildLameTask), $desktop, nv-codec-headers $(number NvCodecHeaders), zlib $(number BuildZlibTask)" "$(holds kiteffmpeg-mingwx64)"
same "the Mac JNI library" "$base, $desktop" "$(holds kiteffmpeg-natives-macos-arm64)"
same "the purl of a klib" "pkg:maven/io.github.yuroyami/kiteffmpeg@$version?type=kar.xz" \
    "$(jq -r '.packages[] | select(.name == "io.github.yuroyami:kiteffmpeg-iosarm64") | .externalRefs[0].referenceLocator' "$out")"
same "the klibs in the archive" 13 "$(jq '[.relationships[] | select(.spdxElementId == "SPDXRef-kiteffmpeg" and .relationshipType == "CONTAINS")] | length' "$out")"
same "the iPhone klib" "$base, $tail" "$(holds kiteffmpeg-iosarm64)"
same "the Android klib" "$base, LLVM compiler-rt $(jq -r '.packages[] | select(.SPDXID == "SPDXRef-compiler-rt") | .versionInfo' "$out"), $tail" "$(holds kiteffmpeg-androidnativearm64)"
same "the Android JNI libraries" "$base, $tail" "$(holds kiteffmpeg-android-natives)"
for module in kiteffmpeg-web kiteffmpeg-web-async; do
    same "$module" "Emscripten system libraries 7.0.1, FFmpeg ${ffmpeg#n}, dav1d $dav1d" "$(holds "$module")"
done
same "the dav1d patches of the web" "$(cd "$repo" && echo ./native/patches/dav1d/*.patch)" \
    "$(jq -r '(.files | map({key: .SPDXID, value: .fileName}) | from_entries) as $names
        | [.relationships[] | select(.relationshipType == "PATCH_APPLIED" and .relatedSpdxElement == "SPDXRef-dav1d-web") | $names[.spdxElementId]] | join(" ")' "$out")"

refuses "holds zlib '1.2.11'" --windows-jar "$work/jars/windows-other.jar"
rm "$work/web/kiteffmpeg-web/build-info/dav1d-patches.txt"
(cd "$work/web/kiteffmpeg-web" && mkdir -p "$work/old" && zip -q -r "$work/old/kiteffmpeg-web-$version.jar" .)
refuses "holds no build-info/dav1d-patches.txt" --web-jar "$work/old/kiteffmpeg-web-$version.jar"
echo "31.9.9" > "$root/.github/android-ndk-version.txt"
refuses "name the compiler-rt version of NDK 31.9.9"
echo "native-sbom.sh: ok"

# The POMs name the licence of what is built: the dav1d link carries its tag, never a moving branch.
links="$(cd "$repo" && grep -ho 'dav1d/-/blob/[^/]*' kiteffmpeg*/module.yaml | sort -u)"
same "the dav1d licence link of the POMs" "dav1d/-/blob/$dav1d" "$links"
echo "dav1d licence links: ok"
