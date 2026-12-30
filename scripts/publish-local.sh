#!/usr/bin/env bash
#
# Publishes modules to Maven Local, as a release holds them. A module that enables the kar-publish plugin
# becomes a Kotlin Archive (KAR): one file with the common code and every JS, Wasm and native platform. The
# JVM and Android keep their own artifacts, and so does a module that has no other platform.
#
#   scripts/publish-local.sh                                          # every published module
#   scripts/publish-local.sh kiteffmpeg kiteffmpeg-android-natives    # these modules only
#   scripts/publish-local.sh --list                                   # print the published modules
#   scripts/publish-local.sh --dry-run                                # print the commands, run nothing
#
# The signing key comes from the caller, for example scripts/test-signing-key.sh. A KAR needs every platform
# of its module, so the FFmpeg tree of each native target must be there.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

published() { grep -l '^  - \.\./library\.module-template\.yaml' ./*/module.yaml | cut -d/ -f2; }

dry_run=false
case "${1:-}" in
    --list) published; exit 0 ;;
    --dry-run) dry_run=true; shift ;;
esac
# shellcheck disable=SC2046 # one module name per word
[ $# -gt 0 ] || set -- $(published)

kotlin() { if [ "$dry_run" = true ]; then echo "./kotlin $*"; else ./kotlin "$@"; fi; }

kar=()
standard=()
for module in "$@"; do
    if grep -q '^  kar-publish: enabled' "$module/module.yaml"; then kar+=(-m "$module"); else standard+=(-m "$module"); fi
done
[ ${#standard[@]} -eq 0 ] || kotlin publish mavenLocal --non-transitive "${standard[@]}"
# `do` is a command of the kotlin script here, not the shell keyword.
# shellcheck disable=SC1010
[ ${#kar[@]} -eq 0 ] || kotlin do publishKarToMavenLocal "${kar[@]}"
