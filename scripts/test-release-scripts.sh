#!/usr/bin/env bash
# Tests the scripts that guard a release, without the network and without a publish:
# .github/scripts/check-release-tag.sh and scripts/attested-files.sh. It also tests the key of CI's
# toolchain cache, .github/scripts/toolchain-key.sh, and that build-sanitized-ffmpeg.sh leaves its
# source alone. CI runs it on every push.
set -euo pipefail

repo="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
# refuses <words of the message> <command...>
refuses() {
    local words="$1"; shift
    if "$@" > "$work/out" 2>&1; then fail "this passed: $*"; fi
    grep -qF -- "$words" "$work/out" || { cat "$work/out" >&2; fail "no '$words' in the message of: $*"; }
}

# --- a release tag belongs to one commit (#313) ---------------------------------------------------
git init -q "$work/repo"
in_repo() { git -C "$work/repo" -c user.name=test -c user.email=test@localhost -c tag.gpgsign=false -c commit.gpgsign=false "$@"; }
in_repo commit -q --allow-empty -m first
first="$(in_repo rev-parse HEAD)"
in_repo tag plain
in_repo tag -a annotated -m "a tag with a message"
in_repo commit -q --allow-empty -m second
second="$(in_repo rev-parse HEAD)"
check_tag="$repo/.github/scripts/check-release-tag.sh"
"$check_tag" "$work/repo" new "$second" > /dev/null
for tag in plain annotated; do
    "$check_tag" "$work/repo" "$tag" "$first" > /dev/null
    refuses "was made from $first" "$check_tag" "$work/repo" "$tag" "$second"
done
refuses "" "$check_tag" "$work/no-repository" plain "$first"
echo "check-release-tag.sh: ok"

# --- the files that Central serves are the attested ones (#318) -----------------------------------
central="$work/central"
all="kiteffmpeg kiteffmpeg-web kiteffmpeg-web-async kiteffmpeg-command"
for artifact in kiteffmpeg kiteffmpeg-command kiteffmpeg-command-jvm kiteffmpeg-jvm kiteffmpeg-wasm-js kiteffmpeg-web kiteffmpeg-web-async; do
    folder="io/github/yuroyami/$artifact/1.0.0"
    mkdir -p "$central/$folder"
    echo "the POM of $artifact" > "$central/$folder/$artifact-1.0.0.pom"
    printf '%s  %s\n' "$( { sha256sum "$central/$folder/$artifact-1.0.0.pom" 2> /dev/null ||
        shasum -a 256 "$central/$folder/$artifact-1.0.0.pom"; } | cut -d' ' -f1)" "$folder/$artifact-1.0.0.pom" >> "$work/list"
done
attested="$repo/scripts/attested-files.sh"
names() { sed 's#.*/\([^/]*\)-1.0.0.pom#\1#' | tr '\n' ' '; }
[ "$("$attested" select "$work/list" "$all" "kiteffmpeg" | names)" = "kiteffmpeg kiteffmpeg-jvm kiteffmpeg-wasm-js " ] || fail "kiteffmpeg owns every artifact that no other module is named like"
[ "$("$attested" select "$work/list" "$all" "kiteffmpeg-web" | names)" = "kiteffmpeg-web " ] || fail "one module gives its own files only"
[ "$("$attested" select "$work/list" "$all" "kiteffmpeg-command" | names)" = "kiteffmpeg-command kiteffmpeg-command-jvm " ] || fail "a module owns the artifact of each of its platforms"
refuses "holds no file" "$attested" select "$work/list" "$all kiteffmpeg-other" "kiteffmpeg-other"
export KITEFFMPEG_CENTRAL="file://$central"
"$attested" central "$work/list" "$all" "$all" > /dev/null
echo "built from another commit" > "$central/io/github/yuroyami/kiteffmpeg-jvm/1.0.0/kiteffmpeg-jvm-1.0.0.pom"
refuses "other bytes for io/github/yuroyami/kiteffmpeg-jvm/" "$attested" central "$work/list" "$all" "kiteffmpeg"
"$attested" central "$work/list" "$all" "kiteffmpeg-web kiteffmpeg-web-async" > /dev/null
echo "attested-files.sh: ok"

# --- the key of the toolchain cache follows the downloads only (#394) -----------------------------
tree="$work/tree"
git init -q "$tree"
git -C "$repo" ls-files -- kotlin libs.versions.toml project.yaml '*module.yaml' '*plugin.yaml' '*.module-template.yaml' |
    while IFS= read -r file; do mkdir -p "$tree/$(dirname "$file")"; cp "$repo/$file" "$tree/$file"; done
git -C "$tree" add .
key() { bash "$repo/.github/scripts/toolchain-key.sh" "$tree"; }
edit() { perl -0pi -e "$1" "$tree/$2"; cmp -s "$tree/$2" "$repo/$2" && fail "the edit changed nothing in $2: $1" || true; }
before="$(key)"
edit 's/description: >-/description: >-\n  A new sentence./' kiteffmpeg/module.yaml
edit 's/(group: [^\n]*\n    version: )[^\n]*/${1}99.0.0/' library.module-template.yaml
[ "$(key)" = "$before" ] || fail "a new sentence and a new version of the library changed the toolchain key"
for change in 's/(kotlin:\n    version: )[^\n]*/${1}99.0.0/ library.module-template.yaml' \
    's/(dokka-cli:)[0-9.]+/${1}99.0.0/ build-plugins/dokka/plugin.yaml' \
    's/(coroutines = )[^\n]*/${1}"99.0.0"/ libs.versions.toml'; do
    edit "${change% *}" "${change##* }"
    after="$(key)"
    [ "$after" != "$before" ] || fail "this left the toolchain key as it was: $change"
    before="$after"
done
echo "toolchain-key.sh: ok"

# --- a source behind a symbolic link is copied, not changed ---------------------------------------
# The source is no FFmpeg, so the script stops at the first patch, after it took .git out of its copy.
recipe="$work/recipe/lib/kiteffmpeg"
mkdir -p "$recipe" "$work/source/.git"
touch "$recipe/ffmpeg-configure.txt" "$work/source/configure" "$work/source/.git/HEAD"
chmod +x "$work/source/configure"
ln -s "$work/source" "$work/linked"
before="$(cd "$work/source" && find . | sort)"
if "$repo/scripts/build-sanitized-ffmpeg.sh" "$work/recipe" "$work/linked" "$work/installed" > "$work/out" 2>&1; then
    fail "a source without FFmpeg was built"
fi
grep -qi "patch" "$work/out" || { cat "$work/out" >&2; fail "the script did not reach the patches"; }
[ "$(cd "$work/source" && find . | sort)" = "$before" ] || fail "build-sanitized-ffmpeg.sh changed the source behind a link"
echo "build-sanitized-ffmpeg.sh: ok"
