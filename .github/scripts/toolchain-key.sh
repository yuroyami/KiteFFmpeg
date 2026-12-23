#!/usr/bin/env bash
# Prints a hash of what decides which files the Kotlin Toolchain downloads: the wrapper, the version
# catalog, the modules, and each version that a module, template or plugin file names. A new sentence
# in a POM and a new version of this library change no download, so they must not change the key of the
# toolchain cache (#394).
# Usage: toolchain-key.sh [<repository root>]
set -euo pipefail
cd "${1:-$(dirname "$0")/../..}"

{
  cat kotlin libs.versions.toml project.yaml
  # `version:` lines, without the one of the publishing block, and "group:artifact:version" dependencies.
  git ls-files -- '*module.yaml' '*plugin.yaml' '*.module-template.yaml' | LC_ALL=C sort | while IFS= read -r file; do
    awk '
      match($0, /^ */) { depth = RLENGTH }
      publishing && NF && depth <= inside { publishing = 0 }
      /^ *publishing:/ { publishing = 1; inside = depth }
      publishing { next }
      /^ *([a-z]+[vV]ersion|version|apiLevel|minorApiLevel): / || /^ *- [A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[0-9]/ { print }
    ' "$file"
  done | LC_ALL=C sort -u
} | tr -d '\r' | git hash-object --stdin
