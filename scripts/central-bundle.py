#!/usr/bin/env python3
"""Puts a whole release into one bundle and uploads it to the Central Portal as one deployment.

  scripts/central-bundle.py pack <list> <bundle.zip>
      Takes each file that <list> names (the lines of scripts/attestation-subjects.sh maven) out of the
      local Maven repository, stops when one has other bytes than its line says, signs it with the key in
      KOTLIN_TOOLCHAIN_SIGNING_KEY (its passphrase in KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE), and
      writes it with its signature and its md5 and sha1 files.
  scripts/central-bundle.py upload <bundle.zip> <name> AUTOMATIC|USER_MANAGED
      Uploads the bundle under that name, with the token in KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_USERNAME and
      _PASSWORD, and waits until Central has published it. With USER_MANAGED it waits until Central has
      validated it, and a human presses Publish.

`./kotlin publish mavenCentral` makes one deployment for each module, named after its zip file. Central then
showed twelve entries for one release, and refused a module while it still published the one before. One
deployment is published as a whole or not at all.

KITEFFMPEG_POM_REPOSITORY names another local Maven repository than ~/.m2/repository. KITEFFMPEG_PORTAL and
KITEFFMPEG_PORTAL_WAIT are for the tests: another portal, and the seconds between two questions.
"""
import base64
import hashlib
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import time
import urllib.parse
import zipfile

MOST_BYTES = 1_000_000_000  # Central takes an archive of up to 1 GB.
MOST_MINUTES = 60


def fail(message: str) -> None:
    sys.exit(f"::error::central-bundle.py: {message}")


def env(name: str) -> str:
    return os.environ.get(name) or fail(f"{name} is not set")


class Signer:
    """Signs with the key of the environment, in a key ring that goes away with it."""

    def __init__(self, home: str) -> None:
        self.gpg = ["gpg", "--homedir", home, "--batch", "--quiet", "--no-tty", "--pinentry-mode", "loopback"]
        self.passphrase = (os.environ.get("KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE", "") + "\n").encode()
        self.run(["--import"], env("KOTLIN_TOOLCHAIN_SIGNING_KEY").encode())

    def run(self, arguments: list, given: bytes) -> bytes:
        done = subprocess.run([*self.gpg, *arguments], input=given, capture_output=True)
        if done.returncode:
            fail(f"gpg {arguments[0]} failed: {done.stderr.decode(errors='replace').strip()}")
        return done.stdout

    def sign(self, file: pathlib.Path) -> bytes:
        signature = self.run(["--passphrase-fd", "0", "--armor", "--digest-algo", "SHA512", "--detach-sign", "--output", "-", str(file)], self.passphrase)
        self.run(["--verify", "-", str(file)], signature)
        return signature


def pack(listed: str, bundle: str) -> None:
    repository = pathlib.Path(os.environ.get("KITEFFMPEG_POM_REPOSITORY") or pathlib.Path.home() / ".m2/repository")
    lines = [line.split() for line in pathlib.Path(listed).read_text().splitlines() if line.strip()]
    if not lines:
        fail(f"{listed} names no file")
    # The folder of a GnuPG home must have a short path, because the socket of its agent is in it.
    with tempfile.TemporaryDirectory() as home, zipfile.ZipFile(bundle, "w", zipfile.ZIP_STORED) as archive:
        signer = Signer(home)
        try:
            for digest, name in lines:
                file = repository / name
                if not file.is_file():
                    fail(f"{file} does not exist")
                data = file.read_bytes()
                if hashlib.sha256(data).hexdigest() != digest:
                    fail(f"{name} has other bytes than the attested ones")
                archive.writestr(name, data)
                archive.writestr(f"{name}.asc", signer.sign(file))
                archive.writestr(f"{name}.md5", hashlib.md5(data).hexdigest())
                archive.writestr(f"{name}.sha1", hashlib.sha1(data).hexdigest())
        finally:
            subprocess.run(["gpgconf", "--homedir", home, "--kill", "gpg-agent"], capture_output=True)
    size = os.path.getsize(bundle)
    if size > MOST_BYTES:
        fail(f"the bundle has {size} bytes, and Central takes {MOST_BYTES}")
    print(f"central-bundle.py: {len(lines)} attested files, signed, in {size // 1_000_000} MB")


class NoAnswer(Exception):
    pass


def ask(path: str, *arguments: str, seconds: int = 60) -> str:
    """POSTs to the portal with curl, which has the certificates of the system. The token goes in on stdin, so no process list shows it."""
    portal = os.environ.get("KITEFFMPEG_PORTAL", "https://central.sonatype.com")
    token = base64.b64encode(f"{env('KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_USERNAME')}:{env('KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_PASSWORD')}".encode()).decode()
    done = subprocess.run(
        ["curl", "-sS", "--config", "-", "-X", "POST", "--max-time", str(seconds), "-w", "\n%{http_code}", *arguments, f"{portal}/api/v1/publisher/{path}"],
        input=f'header = "Authorization: Bearer {token}"\n', capture_output=True, text=True,
    )
    body, _, code = done.stdout.rpartition("\n")
    if done.returncode or not code.startswith("2"):
        raise NoAnswer(f"HTTP {code} {body} {done.stderr}".strip())
    return body


def upload(bundle: str, name: str, publishing: str) -> None:
    if publishing not in ("AUTOMATIC", "USER_MANAGED"):
        fail(f"{publishing} is neither AUTOMATIC nor USER_MANAGED")
    query = urllib.parse.urlencode({"name": name, "publishingType": publishing})
    try:
        deployment = ask(f"upload?{query}", "--form", f"bundle=@{bundle};type=application/octet-stream", seconds=1800).strip()
    except NoAnswer as failure:
        # Never sent twice: Central can have taken the first one, and it refuses a version that it has.
        fail(f"the upload gave no deployment: {failure}. Look at the deployments on the portal before this job runs again.")
    print(f"central-bundle.py: deployment {deployment}, {name}", flush=True)
    wait(deployment, "PUBLISHED" if publishing == "AUTOMATIC" else "VALIDATED")


def wait(deployment: str, wanted: str) -> None:
    pause = float(os.environ.get("KITEFFMPEG_PORTAL_WAIT", "15"))
    state = ""
    for _ in range(MOST_MINUTES * 4):
        try:
            status = json.loads(ask(f"status?id={urllib.parse.quote(deployment)}"))
        except (NoAnswer, ValueError) as failure:
            print(f"central-bundle.py: Central gave no state: {failure}", flush=True)
            time.sleep(pause)
            continue
        if status.get("deploymentState") != state:
            state = status.get("deploymentState")
            print(f"central-bundle.py: {state}", flush=True)
        if state == "FAILED":
            fail(f"Central refused the deployment, and published nothing of it: {json.dumps(status.get('errors'), indent=1)}")
        if state in (wanted, "PUBLISHED"):
            return
        time.sleep(pause)
    if state == "PUBLISHING":
        print("::warning::Central took the deployment and still publishes it")
        return
    fail(f"after {MOST_MINUTES} minutes the deployment is {state or 'unknown'}; see the portal")


if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "pack":
        pack(*sys.argv[2:])
    elif len(sys.argv) == 5 and sys.argv[1] == "upload":
        upload(*sys.argv[2:])
    else:
        sys.exit(__doc__)
