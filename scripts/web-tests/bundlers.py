#!/usr/bin/env python3
"""Build the page of kiteffmpeg-web-npm-sample with Vite and with webpack, and run both in headless Chrome (#562).

    scripts/web-tests/bundlers.py [<package .tgz>]

The page takes kite.mjs and kite.wasm from the npm package that scripts/npm-package.py wrote to build/npm, so
no file of it is copied by hand. A page passes when it decodes every picture of a clip. The bundlers come from
the npm registry, at the versions in kiteffmpeg-web-npm-sample/package-lock.json, and no install script runs.
"""
import json
import shutil
import subprocess
import sys
from pathlib import Path

from run import HERE, ROOT, kotlin, node, run

SAMPLE = "kiteffmpeg-web-npm-sample"
CLIP = ROOT / "kiteffmpeg-android-check/res/raw/check_clip.mp4"
EXPECTED = "decoded 30 frames of h264"


def package():
    if len(sys.argv) > 1:
        return Path(sys.argv[1]).resolve()
    found = list((ROOT / "build/npm").glob("*.tgz"))
    if len(found) != 1:
        raise RuntimeError(f"build/npm holds {len(found)} packages. Run scripts/npm-package.py, or name one.")
    return found[0]


def main():
    tarball = package()
    kotlin("build", "-m", SAMPLE)
    page = ROOT / "build/npm-sample"
    shutil.rmtree(page, ignore_errors=True)
    page.mkdir(parents=True)
    for name in ("package.json", "package-lock.json", "index.html", "main.mjs"):
        shutil.copy(ROOT / SAMPLE / name, page)
    shutil.copytree(ROOT / f"build/tasks/_{SAMPLE}_buildWasmJsAppWasmJsDebug", page / "app")

    npm = [shutil.which("npm") or "npm", "--prefix", page]
    run(*npm, "ci", "--ignore-scripts", "--no-audit", "--no-fund")
    run(*npm, "install", "--no-save", "--ignore-scripts", "--no-audit", "--no-fund", tarball)
    run(*npm, "exec", "--", "vite", "build", page, "--base", "./", "--outDir", page / "vite")
    run(*npm, "exec", "--", "webpack", "--mode", "production", "--context", page, "--entry", "./main.mjs", "-o", page / "webpack")
    html = (page / "index.html").read_text()
    (page / "webpack/index.html").write_text(html.replace("./main.mjs", "./main.js"))

    pages = []
    mounts = []
    for bundler in ("vite", "webpack"):
        shutil.copy(CLIP, page / bundler / "clip.mp4")
        pages.append({"name": bundler, "url": f"/{bundler}/index.html", "expected": EXPECTED})
        mounts.append(f"/{bundler}/={page / bundler}")
    config = page / "pages.json"
    config.write_text(json.dumps({"pages": pages}))
    run(node(), HERE / "browser.mjs", HERE / "bundled_page_test.mjs", config, *mounts)


if __name__ == "__main__":
    try:
        main()
    except (subprocess.CalledProcessError, RuntimeError, OSError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
