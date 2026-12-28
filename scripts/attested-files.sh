#!/usr/bin/env bash
# Reads the list of attested Maven files, which scripts/attestation-subjects.sh writes, by module.
#
#   scripts/attested-files.sh select  <list> "<all modules>" "<modules>"
#       prints the lines of the list that belong to the named modules
#   scripts/attested-files.sh central <list> "<all modules>" "<modules>"
#       downloads each of those files from Maven Central and fails when one differs from the list
#
# The upload job of publish.yml uses both. It leaves out each module that Central serves already, and
# the second form proves that such a module was built from this commit: an upload that stopped halfway
# and was started again from a later commit would otherwise give one version two sources (#318).
#
# A module publishes the artifact with its name and one for each platform, <module>-<platform>. So an
# artifact belongs to the module with the longest name that it starts with. KITEFFMPEG_CENTRAL names another repository URL, for the tests.
set -euo pipefail

mode="${1:-}"
[ $# -eq 4 ] || { echo "usage: scripts/attested-files.sh select|central <list> <all modules> <modules>" >&2; exit 2; }
list="$2"
lines="$(awk -v all=" $3 " -v wanted=" $4 " '{
    split($2, path, "/"); module = path[4]
    while (!index(all, " " module " ") && sub(/-[^-]*$/, "", module)) { }
    if (index(wanted, " " module " ")) print
}' "$list")"
if [ -z "$lines" ]; then
    echo "attested-files.sh: $list holds no file of: $4" >&2
    exit 1
fi

case "$mode" in
    select) printf '%s\n' "$lines" ;;
    central)
        export CENTRAL="${KITEFFMPEG_CENTRAL:-https://repo1.maven.org/maven2}"
        # Four files at a time, because the klibs of one version come to more than a gigabyte.
        # The single quotes keep the variables for the inner shell.
        # shellcheck disable=SC2016
        printf '%s\n' "$lines" | xargs -P 4 -L 1 bash -c '
            set -euo pipefail
            digest() { if command -v sha256sum > /dev/null; then sha256sum; else shasum -a 256; fi | cut -d" " -f1; }
            if ! found="$(curl -fsSL --retry 8 --retry-all-errors "$CENTRAL/$2" | digest)"; then
                echo "::error::cannot read $CENTRAL/$2" >&2
                exit 1
            fi
            if [ "$found" != "$1" ]; then
                echo "::error::Central serves other bytes for $2 than the attested ones" >&2
                exit 1
            fi' check
        echo "attested-files.sh: Central serves the $(printf '%s\n' "$lines" | wc -l | tr -d ' ') attested files of: $4"
        ;;
    *) echo "attested-files.sh: unknown mode $mode" >&2; exit 2 ;;
esac
