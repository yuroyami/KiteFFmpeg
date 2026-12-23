#!/usr/bin/env bash
# Stops release-binaries.yml when its release tag exists already and names another commit (#313).
#
# The publish job adds the missing zips to a release that exists, so that a rerun of failed jobs can
# finish it. A second dispatch from a later commit did the same, and the release then held trees of
# two recipes. The publish job makes the tag at the commit that built the zips, so a tag at another
# commit is a release of other sources.
#
# Usage: check-release-tag.sh <repository-url> <tag> <commit>
set -euo pipefail
url="${1:?repository URL}"
tag="${2:?release tag}"
commit="${3:?commit}"
refs="$(git ls-remote "$url" "refs/tags/$tag" "refs/tags/$tag^{}")"
# An annotated tag has a second line with the commit that it names.
found="$(printf '%s\n' "$refs" | awk -v peeled="refs/tags/$tag^{}" 'NF { if (!sha || $2 == peeled) sha = $1 } END { print sha }')"
if [ -z "$found" ]; then
    echo "check-release-tag.sh: no tag $tag yet"
elif [ "$found" = "$commit" ]; then
    echo "check-release-tag.sh: $tag was made from $commit, so this run can finish it"
else
    echo "::error::$tag was made from $found, and this run builds $commit. A rebuild goes to a new tag." >&2
    exit 1
fi
