#!/usr/bin/env python3
"""Tests scripts/central-bundle.py without the network: a throwaway key, and a portal on this machine."""
import base64
import hashlib
import http.server
import os
import pathlib
import subprocess
import sys
import tempfile
import threading
import urllib.parse
import zipfile
from email.parser import BytesParser

SCRIPT = str(pathlib.Path(__file__).with_name("central-bundle.py"))
PASSPHRASE = "a passphrase"


class Portal(http.server.BaseHTTPRequestHandler):
    states: list = []
    uploads: list = []
    refuses = False

    def log_message(self, *_):
        pass

    def do_POST(self):
        url = urllib.parse.urlparse(self.path)
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        answer, code = b"", 201
        if self.headers["Authorization"] != "Bearer " + base64.b64encode(b"user:word").decode():
            code = 401
        elif url.path.endswith("/upload"):
            message = BytesParser().parsebytes(b"Content-Type: " + self.headers["Content-Type"].encode() + b"\r\n\r\n" + body)
            part = message.get_payload()[0]
            Portal.uploads.append((urllib.parse.parse_qs(url.query), part.get_param("name", header="content-disposition"), part.get_payload(decode=True)))
            answer, code = (b"no", 503) if Portal.refuses else (b"the-id", 201)
        else:
            assert urllib.parse.parse_qs(url.query) == {"id": ["the-id"]}, url
            state = Portal.states.pop(0) if len(Portal.states) > 1 else Portal.states[0]
            answer, code = (b"", 502) if state == "502" else (b'{"deploymentState":"%s","errors":{"a":["it is wrong"]}}' % state.encode(), 200)
        self.send_response(code)
        self.send_header("Content-Length", str(len(answer)))
        self.end_headers()
        self.wfile.write(answer)


def main() -> None:
    with tempfile.TemporaryDirectory() as folder, tempfile.TemporaryDirectory() as ring:
        work = pathlib.Path(folder)
        gpg = ["gpg", "--homedir", ring, "--batch", "--quiet", "--pinentry-mode", "loopback", "--passphrase", PASSPHRASE]
        subprocess.run([*gpg, "--quick-gen-key", "test <test@invalid>", "rsa3072", "sign", "never"], check=True, capture_output=True)
        key = subprocess.run([*gpg, "--armor", "--export-secret-keys"], check=True, capture_output=True, text=True).stdout
        environment = {
            **os.environ, "KITEFFMPEG_POM_REPOSITORY": str(work / "m2"), "KITEFFMPEG_PORTAL_WAIT": "0",
            "KOTLIN_TOOLCHAIN_SIGNING_KEY": key, "KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE": PASSPHRASE,
            "KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_USERNAME": "user", "KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_PASSWORD": "word",
            "no_proxy": "127.0.0.1",
        }

        def run(*arguments, words=None, **changed) -> str:
            done = subprocess.run([sys.executable, SCRIPT, *map(str, arguments)], env={**environment, **changed}, capture_output=True, text=True)
            said = done.stdout + done.stderr
            assert (done.returncode != 0) == (words is not None), said
            assert words is None or words in said, said
            assert PASSPHRASE not in said and "PRIVATE KEY" not in said
            return said

        files = {f"io/github/yuroyami/{name}/1.0.0/{name}-1.0.0.{kind}": os.urandom(3000) for name in ("one", "two") for kind in ("jar", "pom")}
        for name, data in files.items():
            (work / "m2" / name).parent.mkdir(parents=True, exist_ok=True)
            (work / "m2" / name).write_bytes(data)
        # What the list does not name stays out.
        (work / "m2/io/github/yuroyami/one/maven-metadata-local.xml").write_text("local")
        attested = work / "list"
        attested.write_text("".join(f"{hashlib.sha256(data).hexdigest()}  {name}\n" for name, data in files.items()))
        bundle = work / "bundle.zip"
        run("pack", attested, bundle)
        with zipfile.ZipFile(bundle) as archive:
            assert sorted(archive.namelist()) == sorted(name + end for name in files for end in ("", ".asc", ".md5", ".sha1"))
            for name, data in files.items():
                assert archive.read(name) == data
                assert archive.read(name + ".md5").decode() == hashlib.md5(data).hexdigest()
                assert archive.read(name + ".sha1").decode() == hashlib.sha1(data).hexdigest()
                (work / "signature").write_bytes(archive.read(name + ".asc"))
                subprocess.run([*gpg, "--verify", str(work / "signature"), str(work / "m2" / name)], check=True, capture_output=True)
        run("pack", attested, work / "no.zip", words="gpg", KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE="wrong")
        (work / "empty").write_text("")
        run("pack", work / "empty", work / "no.zip", words="names no file")
        changed = work / "m2" / next(iter(files))
        changed.write_bytes(b"other")
        run("pack", attested, work / "no.zip", words="other bytes than the attested ones")
        changed.unlink()
        run("pack", attested, work / "no.zip", words="does not exist")

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Portal)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        environment["KITEFFMPEG_PORTAL"] = f"http://127.0.0.1:{server.server_port}"
        Portal.states = ["PENDING", "502", "VALIDATING", "PUBLISHING", "PUBLISHED"]
        run("upload", bundle, "KiteFFmpeg 1.0.0", "AUTOMATIC")
        assert Portal.states == ["PUBLISHED"]
        assert Portal.uploads == [({"name": ["KiteFFmpeg 1.0.0"], "publishingType": ["AUTOMATIC"]}, "bundle", bundle.read_bytes())]
        Portal.states = ["VALIDATING", "VALIDATED"]
        run("upload", bundle, "KiteFFmpeg 1.0.0", "USER_MANAGED")
        Portal.states = ["VALIDATING", "FAILED"]
        run("upload", bundle, "KiteFFmpeg 1.0.0", "AUTOMATIC", words="it is wrong")
        run("upload", bundle, "KiteFFmpeg 1.0.0", "SOMETIMES", words="neither")
        Portal.uploads.clear()
        Portal.refuses = True
        run("upload", bundle, "KiteFFmpeg 1.0.0", "AUTOMATIC", words="gave no deployment")
        assert len(Portal.uploads) == 1, "a bundle goes out once"
        run("upload", bundle, "KiteFFmpeg 1.0.0", "AUTOMATIC", words="401", KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_PASSWORD="wrong")
        server.shutdown()
    print("central-bundle.py: ok")


if __name__ == "__main__":
    main()
