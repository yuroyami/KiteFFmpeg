#!/usr/bin/env bash
# Tests the scripts that guard a release, without the network and without a publish:
# .github/scripts/check-release-tag.sh and scripts/attested-files.sh. CI runs it on every push.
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
all="kiteffmpeg kiteffmpeg-web kiteffmpeg-web-async"
for artifact in kiteffmpeg kiteffmpeg-jvm kiteffmpeg-web kiteffmpeg-web-async; do
    folder="io/github/yuroyami/$artifact/1.0.0"
    mkdir -p "$central/$folder"
    echo "the POM of $artifact" > "$central/$folder/$artifact-1.0.0.pom"
    printf '%s  %s\n' "$( { sha256sum "$central/$folder/$artifact-1.0.0.pom" 2> /dev/null ||
        shasum -a 256 "$central/$folder/$artifact-1.0.0.pom"; } | cut -d' ' -f1)" "$folder/$artifact-1.0.0.pom" >> "$work/list"
done
attested="$repo/scripts/attested-files.sh"
names() { sed 's#.*/\([^/]*\)-1.0.0.pom#\1#' | tr '\n' ' '; }
[ "$("$attested" select "$work/list" "$all" "kiteffmpeg" | names)" = "kiteffmpeg kiteffmpeg-jvm " ] || fail "kiteffmpeg owns every artifact that no other module is named like"
[ "$("$attested" select "$work/list" "$all" "kiteffmpeg-web" | names)" = "kiteffmpeg-web " ] || fail "one module gives its own files only"
refuses "holds no file" "$attested" select "$work/list" "$all kiteffmpeg-other" "kiteffmpeg-other"
export KITEFFMPEG_CENTRAL="file://$central"
"$attested" central "$work/list" "$all" "$all" > /dev/null
echo "built from another commit" > "$central/io/github/yuroyami/kiteffmpeg-jvm/1.0.0/kiteffmpeg-jvm-1.0.0.pom"
refuses "other bytes for io/github/yuroyami/kiteffmpeg-jvm/" "$attested" central "$work/list" "$all" "kiteffmpeg"
"$attested" central "$work/list" "$all" "kiteffmpeg-web kiteffmpeg-web-async" > /dev/null
echo "attested-files.sh: ok"
