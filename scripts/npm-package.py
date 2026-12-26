#!/usr/bin/env python3
"""Makes the npm package from the two web jars (#562).

    scripts/npm-package.py [--version V] [--out DIR] [<kiteffmpeg-web jar> <kiteffmpeg-web-async jar>]

The package holds every file of the jars except META-INF/, with the same paths and bytes. It adds
package.json and README.md from kiteffmpeg-web/npm/, and LICENSE and NOTICE of this repository.
Without arguments, it takes the jars that `./kotlin build -m kiteffmpeg-web -m kiteffmpeg-web-async`
made and the version of the library, and it writes the folder build/npm/package and the tarball
build/npm/kiteffmpeg-web-<version>.tgz. The same jars give the same tarball on one machine.
It never talks to npm. scripts/check-npm-package.py compares the tarball with the jars.
"""
import argparse
import gzip
import io
import json
import shutil
import sys
import tarfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / "kiteffmpeg-web/npm"
JARS = [ROOT / f"build/tasks/_{name}_jarJvm/{name}-jvm.jar" for name in ("kiteffmpeg-web", "kiteffmpeg-web-async")]
REQUIRED = [f"{module}.{kind}" for module in ("kite", "kite-full", "kite-jspi", "kite-asyncify") for kind in ("mjs", "wasm")]
REQUIRED += ["licenses/THIRD-PARTY.txt"]


def library_version():
    """The `version:` line under `publishing:` (the one under `kotlin:` is the Kotlin version)."""
    publishing = (ROOT / "library.module-template.yaml").read_text().split("  publishing:", 1)[1]
    return next(line.split()[1] for line in publishing.splitlines() if line.startswith("    version:"))


def jar_files(jars):
    files = {}
    for path in jars:
        with zipfile.ZipFile(path) as jar:
            for entry in jar.infolist():
                if entry.is_dir() or entry.filename.startswith("META-INF/"):
                    continue
                data = jar.read(entry)
                if files.setdefault(entry.filename, data) != data:
                    raise ValueError(f"the two jars hold different bytes for {entry.filename}, so they come from two builds")
    missing = [name for name in REQUIRED if name not in files]
    if missing:
        raise ValueError(f"the jars carry no {', '.join(missing)}. Build the web FFmpeg tree first (`./kotlin do buildFFmpegForWasm`).")
    return files


def tarball(files):
    """The bytes of a .tgz as npm packs one: every path under package/, and no time or owner of this machine."""
    packed = io.BytesIO()
    with gzip.GzipFile(fileobj=packed, mode="wb", compresslevel=9, mtime=0, filename="") as zipped:
        with tarfile.open(fileobj=zipped, mode="w", format=tarfile.USTAR_FORMAT) as archive:
            for name in sorted(files):
                member = tarfile.TarInfo(f"package/{name}")
                member.size = len(files[name])
                member.mode = 0o644
                archive.addfile(member, io.BytesIO(files[name]))
    return packed.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--version", help="the version of the package (default: that of the library)")
    parser.add_argument("--out", type=Path, default=ROOT / "build/npm")
    parser.add_argument("jars", nargs="*", type=Path, default=JARS)
    args = parser.parse_args()
    version = args.version or library_version()

    files = jar_files(args.jars)
    manifest = json.loads((SOURCES / "package.json").read_text(encoding="utf-8"))
    name = manifest["name"]
    own = {
        "package.json": (json.dumps({"name": name, "version": version, **manifest}, indent=2) + "\n").encode(),
        "README.md": (SOURCES / "README.md").read_bytes(),
        "LICENSE": (ROOT / "LICENSE").read_bytes(),
        "NOTICE": (ROOT / "NOTICE").read_bytes(),
    }
    taken = sorted(files.keys() & own.keys())
    if taken:
        raise ValueError(f"a jar holds {', '.join(taken)}, which the package writes itself")
    files.update(own)

    folder = args.out / "package"
    shutil.rmtree(folder, ignore_errors=True)
    for path, data in files.items():
        target = folder / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
    package = args.out / f"{name}-{version}.tgz"
    package.write_bytes(tarball(files))
    print(f"{package}: {len(files)} files, {package.stat().st_size} bytes")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        print(f"npm-package.py: {error}", file=sys.stderr)
        sys.exit(1)
