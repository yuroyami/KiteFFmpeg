#!/usr/bin/env python3
"""Checks that the guides say what the source says, where a text search can tell.

  python3 scripts/check-docs.py            check everything, and exit 1 when something is wrong
  python3 scripts/check-docs.py --update   write the list of public members that no guide names again

- A signature that a guide shows has the parameters and the defaults of the source, and the table below it names
  each parameter. Mark it with `<!-- not compiled: the signature of Transcoder.transcode -->` above the code.
- A table marked with `<!-- the fields of TranscodeProgress -->` names each property of that class (#393).
- Only docs/platforms.md says that something was "built, not run", because its tables hold the evidence (#378).
- No page names a folder of the time before the Kotlin Toolchain, such as `nativeMain` (#393).
- Code marked with `<!-- not compiled: a part of path/to/File.kt -->` stands in that file, which a build compiles (#571).
- Each public member is in a guide, or in scripts/members-without-a-guide.txt (#428).
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SOURCES = ROOT / "kiteffmpeg/src/io/github/yuroyami/kiteffmpeg"
API = ROOT / "kiteffmpeg/api/jvm/kiteffmpeg.api"
UNGUIDED = ROOT / "scripts/members-without-a-guide.txt"

pages = sorted((ROOT / "docs").glob("*.md")) + [ROOT / "README.md"]
problems = []


def problem(path, line, text):
    problems.append(f"{path.relative_to(ROOT)}:{line}: {text}")


def closing(text, start):
    """The index of the parenthesis that closes the one at start."""
    depth = 0
    for at in range(start, len(text)):
        depth += {"(": 1, ")": -1}.get(text[at], 0)
        if depth == 0:
            return at
    raise ValueError("no closing parenthesis")


def parameters(text):
    """The parameters in text, one by one, with the white space, the comments and `public val` gone."""
    text = re.sub(r"/\*.*?\*/|//[^\n]*", "", text, flags=re.S)
    parts, depth, start = [], 0, 0
    for at, char in enumerate(text):
        if char in "(<{[":
            depth += 1
        elif char in ")}]" or (char == ">" and text[at - 1] != "-"):
            depth -= 1
        elif char == "," and depth == 0:
            parts.append(text[start:at])
            start = at + 1
    parts.append(text[start:])
    return [re.sub(r"^public val ", "", " ".join(part.split())) for part in parts if part.strip()]


def declared(name):
    """The parameter lists of every declaration of name in the common source: `Owner.function` or a class."""
    owner, _, function = name.partition(".")
    pattern = rf"public (?:suspend )?fun {function}\(" if function else rf"public (?:data )?class {owner}\b[^(\n]*\("
    lists = []
    for path in sorted(SOURCES.rglob("*.kt")):
        text = path.read_text()
        if function and not re.search(rf"\b(?:object|class|interface) {owner}\b", text):
            continue
        for match in re.finditer(pattern, text):
            before = text[: match.start()].rstrip().splitlines()[-3:]
            if any("DeprecationLevel.HIDDEN" in line for line in before):
                continue
            lists.append(parameters(text[match.end(): closing(text, match.end() - 1)]))
    return lists


def table_names(lines, start):
    """The names in the first column of the first table after line start."""
    at = next((i for i in range(start, len(lines)) if lines[i].startswith("|")), None)
    names = set()
    while at is not None and at < len(lines) and lines[at].startswith("|"):
        names.update(re.findall(r"`(\w+)`", lines[at].split("|")[1]))
        at += 1
    return names


def check_quotes(path, lines):
    for at, line in enumerate(lines):
        quote = re.fullmatch(r"<!-- not compiled: a part of (\S+) -->", line.strip())
        if not quote:
            continue
        open_fence = next(i for i in range(at, len(lines)) if lines[i].startswith("```"))
        close_fence = next(i for i in range(open_fence + 1, len(lines)) if lines[i].startswith("```"))
        source = ROOT / quote.group(1)
        if not source.is_file() or "\n".join(lines[open_fence + 1: close_fence]) not in source.read_text(encoding="utf-8"):
            problem(path, at + 1, f"the code below differs from {quote.group(1)}")


def check_signatures(path, lines):
    for at, line in enumerate(lines):
        signature = re.fullmatch(r"<!-- not compiled: the signature of ([\w.]+) -->", line.strip())
        fields = re.fullmatch(r"<!-- the fields of (\w+) -->", line.strip())
        if not signature and not fields:
            continue
        name = (signature or fields).group(1)
        real = declared(name)
        if not real:
            problem(path, at + 1, f"the source has no public {name}")
            continue
        if signature:
            open_fence = next(i for i in range(at, len(lines)) if lines[i].startswith("```"))
            close_fence = next(i for i in range(open_fence + 1, len(lines)) if lines[i].startswith("```"))
            code = "\n".join(lines[open_fence + 1: close_fence])
            start = code.index("(")
            shown = parameters(code[start + 1: closing(code, start)])
            if shown not in real:
                nearest = max(real, key=lambda one: len(set(one) & set(shown)))
                extra = [one for one in shown if one not in nearest]
                missing = [one for one in nearest if one not in shown]
                problem(path, at + 1, f"the signature of {name} differs from the source. Missing here: {missing}. Not there: {extra}")
                continue
            wanted, after = shown, close_fence
        else:
            wanted, after = real[0], at
        named = table_names(lines, after)
        absent = [one for one in (part.split(":")[0].strip() for part in wanted) if one not in named]
        if absent:
            problem(path, at + 1, f"the table of {name} does not name {', '.join(absent)}")


def check_words(path, lines):
    for at, line in enumerate(lines):
        if path.name != "platforms.md" and re.search(r"built,? (?:but )?not\s+run", line, re.I):
            problem(path, at + 1, "only docs/platforms.md says what was built and not run. Link to it")
        old = re.search(r"\b(?:nativeMain|jvmMain|androidMain|wasmJsMain|appleMain|jsMain|webMain|commonTest)\b|src/nativeInterop", line)
        if old and path.name in ("about.md", "building-from-source.md", "PULL_REQUEST_TEMPLATE.md"):
            problem(path, at + 1, f"this repository has no {old.group(0)}. Its folders are src, src@native and so on")


def public_members():
    """`Class.member` for each class, function and property of the API dump that is not synthetic."""
    members, owner = set(), None
    for line in API.read_text().splitlines():
        head = re.match(r"public .*(?:class|interface) \S*/([\w$]+)(?: |$)", line)
        if head:
            owner = head.group(1).replace("$Companion", "").replace("$", ".")
            if not owner.endswith("DefaultImpls"):
                if "Kt" != owner[-2:]:
                    members.add(owner)
            else:
                owner = None
            continue
        member = re.match(r"\t(public .*)(?:fun|field) ([\w<>$-]+)", line)
        if not member or not owner or "synthetic" in member.group(1):
            continue
        name = member.group(2).split("-")[0]
        if name.startswith("<") or "$" in name or re.fullmatch(r"component\d+|equals|hashCode|toString|copy|values|valueOf|compareTo|INSTANCE|Companion|getEntries|close|invoke|box|unbox|constructor", name):
            continue
        name = re.sub(r"^get(?=[A-Z])", "", name)
        if name != member.group(2):
            name = name[0].lower() + name[1:] if not name[1:2].isupper() else name
        members.add(f"{owner}.{name}")
    # The setter of a property is the property.
    def owned_by_a_property(one):
        name = one.rpartition(".")
        base = name[2][3:4].lower() + name[2][4:]
        return re.match(r"set[A-Z]", name[2]) and f"{name[0]}.{base}" in members
    return {one for one in members if not owned_by_a_property(one)}


def without_guide():
    words = set(re.findall(r"\w+", "\n".join(page.read_text() for page in pages)))
    lower = {word.lower() for word in words}
    return sorted(one for one in public_members() if one.rpartition(".")[2].lower() not in lower)


def check_members():
    listed = {line for line in UNGUIDED.read_text().splitlines() if line and not line.startswith("#")}
    for one in without_guide():
        if one not in listed:
            problems.append(f"{one} is public and no guide names it. Name it in docs/, or add it to {UNGUIDED.relative_to(ROOT)}")
    for one in sorted(listed - public_members()):
        problems.append(f"{UNGUIDED.relative_to(ROOT)} lists {one}, which is not public any more")


if "--update" in sys.argv:
    head = [line for line in UNGUIDED.read_text().splitlines() if line.startswith("#")]
    UNGUIDED.write_text("\n".join(head + without_guide()) + "\n")

for page in pages + [ROOT / ".github/PULL_REQUEST_TEMPLATE.md"]:
    content = page.read_text().splitlines()
    check_quotes(page, content)
    check_signatures(page, content)
    check_words(page, content)
check_members()
if problems:
    print("\n".join(problems))
    sys.exit(1)
print(f"{len(pages)} pages say what the source says.")
