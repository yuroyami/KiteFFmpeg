#!/usr/bin/env python3
"""Compares each file of the npm package with the one in the web jars (#562).

    scripts/check-npm-package.py [--version V] <package .tgz> <kiteffmpeg-web jar> <kiteffmpeg-web-async jar>

It fails when a file of a jar is missing or has other bytes, when the package holds a file that no jar
has, when its version is not V, or when package.json names a script or a dependency. It shares no code
with scripts/npm-package.py, so a mistake there cannot hide here.
"""
import argparse
import json
import sys
import tarfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
# The files that the package adds, and the file of this repository that each one equals.
OWN = {"package.json": None, "README.md": "kiteffmpeg-web/npm/README.md", "LICENSE": "LICENSE", "NOTICE": "NOTICE"}


def problems(package, jars, version):
    packed = {}
    with tarfile.open(package, "r:gz") as archive:
        for member in archive:
            name = member.name.removeprefix("package/")
            if not member.isfile() or name == member.name or name in packed:
                yield f"{member.name} is no plain file under package/, or is there twice"
                continue
            packed[name] = archive.extractfile(member).read()

    in_jars = set()
    for path in jars:
        with zipfile.ZipFile(path) as jar:
            names = [name for name in jar.namelist() if not name.endswith("/") and not name.startswith("META-INF/")]
            if not names:
                yield f"{path} holds no file to compare"
            for name in names:
                in_jars.add(name)
                if name not in packed:
                    yield f"the package has no {name}, which is in {path.name}"
                elif packed[name] != jar.read(name):
                    yield f"{name} has other bytes in the package than in {path.name}"

    for name in sorted(packed.keys() - in_jars - OWN.keys()):
        yield f"the package holds {name}, which is in no jar"
    for name, source in OWN.items():
        if name not in packed:
            yield f"the package has no {name}"
        elif source and packed[name] != (ROOT / source).read_bytes():
            yield f"{name} of the package is not {source}"

    manifest = json.loads(packed.get("package.json", b"{}"))
    if version and manifest.get("version") != version:
        yield f"the package has version {manifest.get('version')}, not {version}"
    for key in ("scripts", "dependencies", "optionalDependencies", "peerDependencies"):
        if key in manifest:
            yield f"package.json names {key}, and these files need none"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--version", help="the version that the package must have")
    parser.add_argument("package", type=Path)
    parser.add_argument("jars", nargs="+", type=Path)
    args = parser.parse_args()
    found = list(problems(args.package, args.jars, args.version))
    for line in found:
        print(f"check-npm-package.py: {line}", file=sys.stderr)
    if found:
        sys.exit(1)
    print(f"{args.package.name} holds the files of {' and '.join(jar.name for jar in args.jars)}, byte for byte")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, tarfile.TarError, zipfile.BadZipFile) as error:
        print(f"check-npm-package.py: {error}", file=sys.stderr)
        sys.exit(1)
