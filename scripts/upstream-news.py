#!/usr/bin/env python3
"""List what happened upstream since each pin and that nobody read yet (#387).

Reads one "name<TAB>url<TAB>tag" line per pinned library from the standard input, which
scripts/check-upstream-pins.sh takes from the recipes, and prints Markdown:

- the commits of the library's release branch after the pinned tag. An upstream commits a fix there
  first and tags a release later, so a pin can be the newest release and still miss the fix.
- the advisories that OSV (https://osv.dev) lists for the commit of the pinned tag.

scripts/upstream-read.txt holds the commits and advisories that a person read, with the decision. They
are left out. Exit code: 0 when nothing is new, 2 when something is, 1 on an error.

--from DIR answers from files instead of the network (for tests): DIR/<library>.branch holds
"<commit><TAB><date><TAB><title>" lines and DIR/<library>.osv the JSON of an OSV answer.
"""
import argparse
import functools
import json
import re
import subprocess
import sys
import tempfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OSV = "https://api.osv.dev/v1/query"

# The release branch of a version. A name in OPTIONAL exists for some releases only.
REQUIRED = {"FFmpeg": "release/{major}.{minor}"}
OPTIONAL = {"dav1d": "{major}.{minor}.x", "libass": "{version}-branch", "libva": "v{major}.{minor}-branch"}
# libvpx names its release branches after ducks. A new pin needs a new line here.
LIBVPX = {"1.17": "yellowbilled"}


def fail(message):
    print(f"upstream-news: {message}", file=sys.stderr)
    sys.exit(1)


def git(*args, cwd=None):
    try:
        result = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True, timeout=300)
    except subprocess.TimeoutExpired:
        return 1, "", "no answer in 5 minutes"
    return result.returncode, result.stdout, result.stderr


def branch_of(name, tag):
    """The name of the release branch that [tag] came from and whether it must exist, or None."""
    version = re.sub(r"^\D*", "", tag)
    major, minor = (version.split(".") + ["0"])[:2]
    if name == "libvpx":
        if f"{major}.{minor}" not in LIBVPX:
            fail(f"name the release branch of libvpx {major}.{minor} in LIBVPX of {Path(__file__).name}")
        return LIBVPX[f"{major}.{minor}"], True
    for table, must_exist in ((REQUIRED, True), (OPTIONAL, False)):
        if name in table:
            return table[name].format(major=major, minor=minor, version=version), must_exist
    return None


def branch_commits(name, url, tag, answers):
    """The branch and its (commit, date, title) after [tag], or None when there is no such branch."""
    found = branch_of(name, tag)
    if found is None:
        return None
    branch, must_exist = found
    if answers:
        file = answers / f"{name.lower()}.branch"
        text = file.read_text() if file.is_file() else None
    else:
        code, heads, error = git("ls-remote", "--heads", url, f"refs/heads/{branch}")
        if code != 0:
            fail(f"{url} did not answer: {error.strip()}")
        text = commits_after(url, tag, branch, heads.split("\t")[0]) if heads.strip() else None
    if text is None:
        if must_exist:
            fail(f"{name} has no branch {branch}")
        return None
    return branch, [tuple(line.split("\t", 2)) for line in text.splitlines() if line]


def commits_after(url, tag, branch, head):
    """Fetches only the commits of [branch] that [tag] does not hold, with no files."""
    if head == commit_of(url, tag):
        return ""
    with tempfile.TemporaryDirectory() as scratch:
        git("init", "-q", "--bare", scratch)
        code, _, error = git(
            "fetch", "-q", "--filter=tree:0", f"--shallow-exclude=refs/tags/{tag}", url, f"refs/heads/{branch}", cwd=scratch)
        if code != 0:
            fail(f"could not read {branch} of {url}: {error.strip()}")
        code, log, error = git("log", "--format=%H%x09%cs%x09%s", "FETCH_HEAD", cwd=scratch)
        if code != 0:
            fail(f"could not list {branch} of {url}: {error.strip()}")
        return log


@functools.lru_cache
def commit_of(url, tag):
    code, refs, error = git("ls-remote", "--tags", url, f"refs/tags/{tag}", f"refs/tags/{tag}^{{}}")
    if code != 0 or not refs.strip():
        fail(f"{url} has no tag {tag}: {error.strip()}")
    # The peeled line of an annotated tag comes last and names the commit.
    return refs.strip().splitlines()[-1].split("\t")[0]


def advisories(name, url, tag, answers):
    """The advisories of OSV for the commit of [tag]."""
    if answers:
        file = answers / f"{name.lower()}.osv"
        return json.loads(file.read_text()).get("vulns", []) if file.is_file() else []
    query, found = {"commit": commit_of(url, tag)}, []
    while True:
        request = urllib.request.Request(OSV, json.dumps(query).encode(), {"Content-Type": "application/json"})
        for attempt in range(3):
            try:
                with urllib.request.urlopen(request, timeout=60) as answer:
                    page = json.load(answer)
                break
            except OSError as error:
                if attempt == 2:
                    fail(f"{OSV} did not answer for {name}: {error}")
        found += page.get("vulns", [])
        if not page.get("next_page_token"):
            return found
        query["page_token"] = page["next_page_token"]


def read_list(path):
    """What was read of each library: "<library> <commit or advisory> <decision>" lines."""
    read = {}
    for number, line in enumerate(path.read_text().splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        fields = line.split(None, 2)
        if len(fields) < 3:
            fail(f"{path.name}:{number} needs a library, a commit, advisory or release, and the decision")
        read.setdefault(fields[0], set()).add(fields[1])
    return read


def was_read(names, read):
    commit = r"[0-9a-f]{12,40}"
    return any(n == r or (re.fullmatch(commit, r) and re.fullmatch(commit, n) and n.startswith(r)) for n in names for r in read)


def one_line(text):
    """Text of an upstream as plain text: no line break, no Markdown, no @name that would notify a person."""
    return re.sub(r"([\\`*_\[\]<>|#])", r"\\\1", " ".join(text.split())).replace("@", "@\u200b")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--read", type=Path, default=ROOT / "scripts/upstream-read.txt")
    parser.add_argument("--from", dest="answers", type=Path)
    args = parser.parse_args()
    read = read_list(args.read)
    pins = [line.rstrip("\n").split("\t") for line in sys.stdin if line.strip()]
    if not pins:
        fail("no pins on the standard input")
    new = 0
    for name, url, tag in pins:
        # LAME has no git repository, so neither question has an answer.
        if name == "LAME":
            continue
        known = read.get(name, set())
        found = branch_commits(name, url, tag, args.answers)
        if found:
            branch, commits = found
            fresh = [c for c in commits if not was_read([c[0]], known)]
            if fresh:
                new += len(fresh)
                print(f"\n### {name}: {len(fresh)} new commits on `{branch}` after {tag}\n")
                for commit, date, title in fresh:
                    print(f"- `{commit[:12]}` {date} {one_line(title)}")
        fresh = [v for v in advisories(name, url, tag, args.answers) if not was_read([v["id"], *v.get("aliases", [])], known)]
        if fresh:
            new += len(fresh)
            print(f"\n### {name}: {len(fresh)} new advisories for {tag}\n")
            for advisory in fresh:
                text = advisory.get("summary") or advisory.get("details", "")
                aliases = "".join(f", {a}" for a in advisory.get("aliases", []))
                print(f"- [{advisory['id']}](https://osv.dev/vulnerability/{advisory['id']}){aliases}: {one_line(text)[:200]}")
    if new:
        print("\nRead each one, then add it with the decision to scripts/upstream-read.txt.")
        sys.exit(2)
    print("\nNo unread commit on a release branch and no unread advisory.")


if __name__ == "__main__":
    main()
