#!/usr/bin/env bash
# Tests scripts/check-upstream-pins.sh and scripts/upstream-news.py without the network. Each upstream
# answers from a file of tags, a list of branch commits and an OSV answer, and the pins come from a copy
# of the build recipes with one pin set back.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }

# A copy of the recipes that hold the pins.
src="$work/root/build-plugins/native-build/src"
mkdir -p "$src"
for f in BuildFFmpegTask.kt BuildDav1dTask.kt BuildOpusTask.kt BuildLameTask.kt BuildVpxTask.kt BuildZlibTask.kt BuildAssChainTask.kt NvCodecHeaders.kt AmfHeaders.kt LibvaHeaders.kt; do
    cp "$repo/build-plugins/native-build/src/$f" "$src/$f"
done
mkdir -p "$work/root/scripts"
cp "$repo/scripts/native-sbom.sh" "$work/root/scripts/"

# Tags that each upstream answers: its pin as the newest release, plus noise that is not a release.
tags="$work/tags"
mkdir -p "$tags"
ffmpeg=$(sed -n 's/.*const val DEFAULT_SOURCE_REF = "\(n[^"]*\)".*/\1/p' "$src/BuildFFmpegTask.kt")
dav1d=$(sed -n 's/.*const val DEFAULT_SOURCE_REF = "\([0-9][^"]*\)".*/\1/p' "$src/BuildDav1dTask.kt")
[ -n "$ffmpeg" ] && [ -n "$dav1d" ] || fail "the recipes hold no FFmpeg or dav1d pin"
printf '%s\n' n4.4 "$ffmpeg" n10.0-dev n9.0.2 > "$tags/ffmpeg"
printf '%s\n' 1.0.0 "$dav1d" 1.4.3 > "$tags/dav1d"
opus=$(sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/BuildOpusTask.kt")
lame=$(sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/BuildLameTask.kt")
[ -n "$opus" ] && [ -n "$lame" ] || fail "the recipes hold no libopus or LAME pin"
printf '%s\n' v1.4 "v$opus" v1.7-rc1 v1.5.2 > "$tags/libopus"
printf '%s\n' 3.99.5 "$lame" > "$tags/lame"
vpx=$(sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/BuildVpxTask.kt")
[ -n "$vpx" ] || fail "the recipes hold no libvpx pin"
printf '%s\n' v1.8.2 "v$vpx" v1.99.0-rc1 > "$tags/libvpx"
printf '%s\n' v1.0.17 v1.0.18 > "$tags/fribidi"
printf '%s\n' VER-2-14-3 VER-2-15-0 VER-2-15-0-rc1 > "$tags/freetype"
printf '%s\n' 14.0.0 15.2.0 > "$tags/harfbuzz"
printf '%s\n' 0.17.4 0.17.5 > "$tags/libass"
version() { sed -n 's/^ *version = "\([^"]*\)",$/\1/p' "$src/$1"; }
printf '%s\n' n8.1.24.15 "n$(version NvCodecHeaders.kt)" > "$tags/nv-codec-headers"
printf '%s\n' v1.4.36 "v$(version AmfHeaders.kt)" > "$tags/amf"
printf '%s\n' 2.0.0 "$(version LibvaHeaders.kt)" 2.99.0.pre1 > "$tags/libva"
zlib=$(version BuildZlibTask.kt)
iconv=$(sed -n 's/^WINDOWS_LIBICONV="\([^"]*\)"$/\1/p' "$repo/scripts/native-sbom.sh")
[ -n "$zlib" ] && [ -n "$iconv" ] || fail "the repository names no zlib or libiconv version"
printf '%s\n' v1.0.9 "v$zlib" v1.2.3.4-pre > "$tags/zlib"
printf '%s\n' v1.9 "v$iconv" > "$tags/libiconv"
# The release branches that must exist, with no commit after the pin.
: > "$tags/ffmpeg.branch"
: > "$tags/libvpx.branch"
read_list="$work/read.txt"
echo "# nothing read" > "$read_list"

check() { bash "$repo/scripts/check-upstream-pins.sh" --root "$work/root" --tags-from "$tags" --read "$read_list"; }

# Every pin is the newest release: the check passes and reports nothing behind.
out=$(check) || fail "a check with every pin current exited $?: $out"
grep -q "behind" <<<"$out" && fail "a current pin was reported behind: $out"
for name in FFmpeg dav1d libopus LAME libvpx nv-codec-headers AMF libva zlib libiconv fribidi freetype harfbuzz libass; do
    grep -q "^| $name |" <<<"$out" || fail "the report has no row for $name: $out"
done

# dav1d set back on purpose: the check exits 2 and names that pin, and only that pin.
sed -i.bak "s/const val DEFAULT_SOURCE_REF = \"$dav1d\"/const val DEFAULT_SOURCE_REF = \"1.4.3\"/" "$src/BuildDav1dTask.kt"
set +e
out=$(check)
code=$?
set -e
[ "$code" = 2 ] || fail "a check with dav1d set back exited $code, not 2: $out"
grep -q "^| dav1d | 1.4.3 | $dav1d | behind |" <<<"$out" || fail "dav1d is not reported behind: $out"
[ "$(grep -c "| behind |" <<<"$out")" = 1 ] || fail "more than dav1d was reported behind: $out"

# A newer LAME release upstream: LAME is reported behind with the folder name of that release.
# The release is one major version past the pin, so the test stays valid when the pin moves.
newer_lame="$(( ${lame%%.*} + 1 )).0"
cp "$tags/lame" "$tags/lame.current"
printf '%s\n' "$newer_lame" >> "$tags/lame"
sed -i.bak "s/const val DEFAULT_SOURCE_REF = \"1.4.3\"/const val DEFAULT_SOURCE_REF = \"$dav1d\"/" "$src/BuildDav1dTask.kt"
set +e
out=$(check)
code=$?
set -e
[ "$code" = 2 ] || fail "a check with a newer LAME exited $code, not 2: $out"
grep -q "^| LAME | $lame | $newer_lame | behind |" <<<"$out" || fail "LAME is not reported behind: $out"
[ "$(grep -c "| behind |" <<<"$out")" = 1 ] || fail "more than LAME was reported behind: $out"

# libiconv tags its releases with two numbers or with three. A newer one of either kind is reported.
cp "$tags/libiconv" "$tags/libiconv.current"
cp "$tags/lame" "$tags/lame.newer"
cp "$tags/lame.current" "$tags/lame"
printf '%s\n' "v$iconv.1" >> "$tags/libiconv"
set +e
out=$(check)
set -e
grep -q "^| libiconv | v$iconv | v$iconv.1 | behind |" <<<"$out" || fail "a libiconv release with three numbers is not reported: $out"
mv "$tags/libiconv.current" "$tags/libiconv"
mv "$tags/lame.newer" "$tags/lame"

# A person read that release and decided against it: the pin no longer fails the check, until the next one.
echo "LAME $newer_lame no fix for this build" >> "$read_list"
out=$(check) || fail "a check with the newer LAME read exited $?: $out"
grep -q "^| LAME | $lame | $newer_lame | behind, read: no fix for this build |" <<<"$out" || fail "the decision is not in the table: $out"
mv "$tags/lame.current" "$tags/lame"

# A release branch with one commit that was read and one new commit: only the new one is reported (#387).
known=1111111111111111111111111111111111111111
new=2222222222222222222222222222222222222222
printf '%s\t2026-01-02\tavcodec/new: check the @size of a <b>\n%s\t2026-01-01\tavcodec/known: read before\n' "$new" "$known" > "$tags/ffmpeg.branch"
echo "FFmpeg ${known:0:12} not built" >> "$read_list"
set +e
out=$(check)
code=$?
set -e
[ "$code" = 2 ] || fail "a check with a new branch commit exited $code, not 2: $out"
grep -q "${new:0:12}.*avcodec/new" <<<"$out" || fail "the new commit is not reported: $out"
grep -q "avcodec/known" <<<"$out" && fail "a commit that was read is reported: $out"
grep -q "@size\|<b>" <<<"$out" && fail "a commit title can notify a person or inject markup: $out"
grep -q "| behind |" <<<"$out" && fail "a new branch commit made a pin behind: $out"
echo "FFmpeg $new patch 0099" >> "$read_list"
out=$(check) || fail "a check with every commit read exited $?: $out"

# Advisories: one read under its alias, one new.
cat > "$tags/zlib.osv" <<'JSON'
{"vulns": [{"id": "CVE-1", "aliases": ["GHSA-known"], "summary": "read before"}, {"id": "CVE-2", "details": "a new one"}]}
JSON
echo "zlib GHSA-known not reachable" >> "$read_list"
set +e
out=$(check)
code=$?
set -e
[ "$code" = 2 ] || fail "a check with a new advisory exited $code, not 2: $out"
grep -q "CVE-2.*a new one" <<<"$out" || fail "the new advisory is not reported: $out"
grep -q "CVE-1" <<<"$out" && fail "an advisory that was read is reported: $out"
rm "$tags/zlib.osv"

# A line without a decision, and a release branch that is gone, are errors and not a pass.
expect_error() {
    set +e
    out=$(check 2>&1)
    code=$?
    set -e
    [ "$code" = 1 ] || fail "$1 exited $code, not 1: $out"
}
cp "$read_list" "$read_list.good"
echo "FFmpeg $known" >> "$read_list"
expect_error "a read line without a decision"
mv "$read_list.good" "$read_list"
rm "$tags/ffmpeg.branch"
expect_error "a missing release branch"
: > "$tags/ffmpeg.branch"

# A pin that the recipes no longer hold is an error, not a pass.
sed -i.bak 's/"libass", "https:\/\/github.com\/libass\/libass.git"/"libass-gone", "x"/' "$src/BuildAssChainTask.kt"
set +e
out=$(check 2>&1)
code=$?
set -e
[ "$code" = 1 ] || fail "a check with a missing pin exited $code, not 1: $out"

echo "test-upstream-pins: all cases passed"
