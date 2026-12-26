#!/usr/bin/env python3
"""Tests npm-package.py, check-npm-package.py and publish-npm-package.py with small made-up jars (#562).

It needs no build and never talks to npm: the last script gets a registry and an `npm` made here.
"""
import base64
import hashlib
import http.server
import io
import json
import os
import subprocess
import sys
import tarfile
import tempfile
import threading
import unittest
import zipfile
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parent
WEB = {
    "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n",
    "kite.mjs": b"export default 1;\n",
    "kite.wasm": b"\0asm\xff\x80",
    "kite-full.mjs": b"full",
    "kite-full.wasm": b"\0asm3",
    "build-info/web-build-info.txt": b"emcc\n",
    "licenses/THIRD-PARTY.txt": b"terms\n",
}
ASYNC = {
    "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n",
    "kite-jspi.mjs": b"jspi",
    "kite-jspi.wasm": b"\0asm1",
    "kite-asyncify.mjs": b"asyncify",
    "kite-asyncify.wasm": b"\0asm2",
    "build-info/web-build-info.txt": b"emcc\n",
    "licenses/THIRD-PARTY.txt": b"terms\n",
}


class Fixture(unittest.TestCase):
    """Two jars and the scripts."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.work = Path(folder.name)
        self.web = self.jar("web.jar", WEB)
        self.web_async = self.jar("web-async.jar", ASYNC)

    def jar(self, name, files):
        path = self.work / name
        with zipfile.ZipFile(path, "w") as jar:
            jar.writestr("licenses/", b"")
            for entry, data in files.items():
                jar.writestr(entry, data)
        return path

    def run_script(self, script, *args):
        return subprocess.run([sys.executable, str(SCRIPTS / script), *map(str, args)], capture_output=True, text=True)

    def make(self, *jars, out="out"):
        return self.run_script("npm-package.py", "--version", "1.2.3", "--out", self.work / out, *(jars or (self.web, self.web_async)))

    def made(self, out="out"):
        result = self.make(out=out)
        self.assertEqual(result.returncode, 0, result.stderr)
        return self.work / out / "kiteffmpeg-web-1.2.3.tgz"

    def check(self, package):
        return self.run_script("check-npm-package.py", "--version", "1.2.3", package, self.web, self.web_async)

    def changed(self, change):
        """The package with its files, as a map of name and bytes, put through [change]."""
        with tarfile.open(self.made()) as archive:
            files = {member.name: archive.extractfile(member).read() for member in archive}
        change(files)
        path = self.work / "changed.tgz"
        with tarfile.open(path, "w:gz") as archive:
            for name, data in files.items():
                member = tarfile.TarInfo(name)
                member.size = len(data)
                archive.addfile(member, io.BytesIO(data))
        return path

    def refused(self, result, words):
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn(words, result.stderr)


class PackageTest(Fixture):
    """The package that the scripts make and compare."""

    def test_the_package_holds_the_files_of_both_jars(self):
        package = self.made()
        result = self.check(package)
        self.assertEqual(result.returncode, 0, result.stderr)
        with tarfile.open(package) as archive:
            names = set(archive.getnames())
            manifest = json.load(archive.extractfile("package/package.json"))
        jars = {f"package/{name}" for name in {**WEB, **ASYNC} if not name.startswith("META-INF/")}
        self.assertEqual(names - jars, {"package/package.json", "package/README.md", "package/LICENSE", "package/NOTICE"})
        self.assertEqual(jars - names, set())
        self.assertEqual((manifest["name"], manifest["version"]), ("kiteffmpeg-web", "1.2.3"))
        self.assertEqual((self.work / "out/package/kite.wasm").read_bytes(), WEB["kite.wasm"])

    def test_the_same_jars_give_the_same_bytes(self):
        self.assertEqual(self.made("one").read_bytes(), self.made("two").read_bytes())

    def test_a_second_run_leaves_no_old_file(self):
        (self.work / "out/package").mkdir(parents=True)
        (self.work / "out/package/old.wasm").write_bytes(b"old")
        self.made()
        self.assertFalse((self.work / "out/package/old.wasm").exists())

    def test_the_version_comes_from_the_library(self):
        result = self.run_script("npm-package.py", "--out", self.work / "out", self.web, self.web_async)
        self.assertEqual(result.returncode, 0, result.stderr)
        template = (SCRIPTS.parent / "library.module-template.yaml").read_text().split("  publishing:", 1)[1]
        version = next(line.split()[1] for line in template.splitlines() if line.startswith("    version:"))
        self.assertTrue((self.work / f"out/kiteffmpeg-web-{version}.tgz").is_file())

    def test_a_jar_without_its_module_is_refused(self):
        empty = self.jar("empty.jar", {"META-INF/MANIFEST.MF": b""})
        self.refused(self.make(empty, self.web_async), "kite.mjs")

    def test_jars_that_disagree_are_refused(self):
        other = self.jar("other.jar", {**ASYNC, "licenses/THIRD-PARTY.txt": b"other terms\n"})
        self.refused(self.make(self.web, other), "licenses/THIRD-PARTY.txt")

    def test_the_check_refuses_another_byte(self):
        self.refused(self.check(self.changed(lambda files: files.update({"package/kite.wasm": b"\0asm"}))), "kite.wasm")

    def test_the_check_refuses_a_missing_file(self):
        self.refused(self.check(self.changed(lambda files: files.pop("package/licenses/THIRD-PARTY.txt"))), "THIRD-PARTY.txt")

    def test_the_check_refuses_a_file_that_no_jar_has(self):
        self.refused(self.check(self.changed(lambda files: files.update({"package/more.js": b""}))), "more.js")

    def test_the_check_refuses_another_version(self):
        def older(files):
            files["package/package.json"] = files["package/package.json"].replace(b"1.2.3", b"1.2.2")
        self.refused(self.check(self.changed(older)), "1.2.2")

    def test_the_check_refuses_a_script_that_npm_would_run(self):
        def scripted(files):
            manifest = json.loads(files["package/package.json"])
            files["package/package.json"] = json.dumps({**manifest, "scripts": {"install": "true"}}).encode()
        self.refused(self.check(self.changed(scripted)), "scripts")


class PublishTest(Fixture):
    """What the release does with the tarball."""

    def setUp(self):
        super().setUp()
        self.served = {}
        self.status = 404
        test = self

        class Registry(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                answer = test.served.get(self.path)
                self.send_response(200 if answer else test.status)
                self.end_headers()
                self.wfile.write(json.dumps(answer or {}).encode())

            def log_message(self, *_):
                pass

        server = http.server.HTTPServer(("127.0.0.1", 0), Registry)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        self.registry = f"http://127.0.0.1:{server.server_port}"
        self.calls = self.work / "calls"
        npm = self.work / "bin/npm"
        npm.parent.mkdir()
        npm.write_text(f'#!/bin/sh\necho "$@" >> "{self.calls}"\n')
        npm.chmod(0o755)

    def publish(self, package):
        path = f"{self.work / 'bin'}{os.pathsep}{os.environ['PATH']}"
        env = {**os.environ, "PATH": path, "KITEFFMPEG_NPM_REGISTRY": self.registry, "no_proxy": "127.0.0.1", "NO_PROXY": "127.0.0.1"}
        return subprocess.run([sys.executable, str(SCRIPTS / "publish-npm-package.py"), str(package)],
                              capture_output=True, text=True, env=env)

    def test_a_new_version_is_published(self):
        package = self.made()
        result = self.publish(package)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.calls.read_text(), f"publish {package} --access public --provenance --tag latest\n")

    def test_a_version_before_a_release_does_not_become_the_latest(self):
        self.run_script("npm-package.py", "--version", "1.3.0-rc.1", "--out", self.work / "rc", self.web, self.web_async)
        result = self.publish(self.work / "rc/kiteffmpeg-web-1.3.0-rc.1.tgz")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("--tag next", self.calls.read_text())

    def test_a_second_run_finds_the_version_and_stops(self):
        package = self.made()
        digest = base64.b64encode(hashlib.sha512(package.read_bytes()).digest()).decode()
        self.served["/kiteffmpeg-web/1.2.3"] = {"dist": {"integrity": f"sha512-{digest}"}}
        result = self.publish(package)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(self.calls.exists())

    def test_another_package_under_the_version_is_an_error(self):
        self.served["/kiteffmpeg-web/1.2.3"] = {"dist": {"integrity": "sha512-other"}}
        self.refused(self.publish(self.made()), "other bytes")
        self.assertFalse(self.calls.exists())

    def test_a_registry_that_fails_is_no_new_version(self):
        self.status = 503
        self.refused(self.publish(self.made()), "503")
        self.assertFalse(self.calls.exists())


if __name__ == "__main__":
    unittest.main()
