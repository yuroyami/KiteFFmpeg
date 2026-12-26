#!/usr/bin/env python3
"""Publishes the npm package of scripts/npm-package.py, for publish.yml only (#562).

    scripts/publish-npm-package.py <package .tgz>

npm takes a version once and for ever. When it serves this version already, with the same bytes, the script says so
and stops, so the job can run again. Other bytes under the version are an error. A version such as 1.0.0-rc.1 goes
to the tag `next`, so `npm install kiteffmpeg-web` keeps the last release.

npm signs in by itself: with trusted publishing, or with the token in ~/.npmrc.
KITEFFMPEG_NPM_REGISTRY names another registry to ask, for the test.
"""
import base64
import hashlib
import json
import os
import subprocess
import sys
import tarfile
import urllib.error
import urllib.request
from pathlib import Path

REGISTRY = os.environ.get("KITEFFMPEG_NPM_REGISTRY", "https://registry.npmjs.org")


def served(name, version):
    """The integrity of the package that npm serves at [version], or None when it has no such version."""
    try:
        with urllib.request.urlopen(f"{REGISTRY}/{name.replace('/', '%2f')}/{version}", timeout=60) as answer:
            return json.load(answer)["dist"]["integrity"]
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return None
        raise


def main():
    if len(sys.argv) != 2:
        raise ValueError("usage: scripts/publish-npm-package.py <package .tgz>")
    package = Path(sys.argv[1]).resolve()
    with tarfile.open(package, "r:gz") as archive:
        manifest = json.load(archive.extractfile("package/package.json"))
    name, version = manifest["name"], manifest["version"]
    integrity = "sha512-" + base64.b64encode(hashlib.sha512(package.read_bytes()).digest()).decode()
    there = served(name, version)
    if there == integrity:
        print(f"npm serves {name} {version} already, with the same bytes")
        return
    if there is not None:
        raise ValueError(f"npm serves other bytes for {name} {version}: {there}, not {integrity}")
    tag = "next" if "-" in version else "latest"
    subprocess.run(["npm", "publish", str(package), "--access", "public", "--provenance", "--tag", tag], check=True)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, tarfile.TarError, subprocess.CalledProcessError) as error:
        print(f"publish-npm-package.py: {error}", file=sys.stderr)
        sys.exit(1)
