#!/usr/bin/env bash
# Compiles the first transcode of docs/getting-started.md in a new Kotlin JVM project whose only
# dependency is the documented line, so a type of the public API that does not come with it fails (#422).
# The library must be in the local Maven repository. Gradle must be on the PATH.
# Usage: check-jvm-consumer.sh <new empty folder> [<gradle argument> ...]
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
project="$1"; shift

# The publishing version and the Kotlin version are the `version:` lines of the two blocks.
version_of() { awk -v block="^  $1:" '$0 ~ block { p = 1 } p && /^    version:/ { print $2; exit }' "$root/library.module-template.yaml"; }
version="$(version_of publishing)"
kotlin="$(version_of kotlin)"
page="$root/docs/getting-started.md"
line="$(grep -m 1 'implementation("io.github.yuroyami:kiteffmpeg:' "$page")" || { echo "$page names no dependency line" >&2; exit 1; }

mkdir -p "$project/src/main/kotlin"
cat > "$project/settings.gradle.kts" <<SETTINGS
pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { mavenLocal(); mavenCentral() } }
rootProject.name = "jvm-consumer"
SETTINGS
{
    echo "plugins { id(\"org.jetbrains.kotlin.jvm\") version \"$kotlin\" }"
    echo "dependencies {"
    # The page names the last release, and this project tests the version of this tree.
    sed "s/kiteffmpeg:[^\"]*\"/kiteffmpeg:$version\"/" <<<"$line"
    echo "}"
} > "$project/build.gradle.kts"
# The code block below the heading "Your first transcode".
awk '/^## / { here = ($0 == "## Your first transcode") } here && /^```/ { if (code) exit; code = 1; next } code' \
    "$page" > "$project/src/main/kotlin/Main.kt"
grep -q 'fun main' "$project/src/main/kotlin/Main.kt" || { echo "$page has no first transcode with a main" >&2; exit 1; }
cat "$project/build.gradle.kts"
gradle -p "$project" compileKotlin --stacktrace "$@"
