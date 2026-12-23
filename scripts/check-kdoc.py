#!/usr/bin/env python3
"""Lists the public declarations of the library that have no KDoc (#525), and the KDoc that tells how the code was
before (#404). Exits 1 when there is one.

  python3 scripts/check-kdoc.py

An `override` and an `actual` inherit the text of what they implement, and a deprecated declaration that the
compiler hides needs none. A list of names that say everything has one text: the KDoc of a companion object speaks
for its constants, and the KDoc of an enum for its entries, unless one of them has KDoc of its own. A constructor
property may have its text in a `@property` or `@param` line of the class.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
TOKEN = re.compile(r'/\*\*.*?\*/|/\*.*?\*/|//[^\n]*|"""(?:.|\n)*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\])+\'', re.S)
WORDS = r"(?:(?:public|internal|private|protected|override|actual|expect|open|abstract|sealed|final|data|enum|value|inline|annotation|suspend|const|lateinit|operator|infix|external|tailrec|vararg|crossinline|noinline|companion|fun(?= interface)|inner)\s+)*"
HEAD = re.compile(rf"({WORDS})\b(class|interface|object|fun|val|var|typealias|constructor)\b\s*((?:<[^>]*>\s*)?[\w.<>?*, ]*)")

# A reader wants what the code does. What it did belongs in a comment or in the changelog.
HISTORY = re.compile(r"(?<!is )(?<!are )(?<!be )(?<!get )\bused to\b|\buntil now\b|\balways did\b")


def blank(text):
    """text with strings and comments as spaces, and the KDoc comments as (end, text) by their end."""
    docs = {}

    def replace(match):
        if match.group(0).startswith("/**"):
            docs[match.end()] = match.group(0)
        return re.sub(r"[^\n]", " ", match.group(0))

    return TOKEN.sub(replace, text), docs


def scan(path):
    source = path.read_text()
    code, docs = blank(source)
    missing, told = [], []
    entries = {}     # the enum entries: the bracket of their enum to [has KDoc, line, name]
    # One entry for each open bracket: (bracket, kind, visible, documentation of the class, declaration has a body)
    stack = [("", "file", True, "", 0)]
    pending = None   # the class whose constructor or body comes next
    at = start = 0   # start: where the text of the current declaration begins

    def leading(begin, end):
        """The KDoc that belongs to the declaration whose text is code[begin:end]."""
        inside = [docs[one] for one in docs if begin < one <= end]
        return inside[-1] if inside else ""

    def report(position, name):
        missing.append((source.count("\n", 0, position) + 1, name))

    def constant(end):
        """An enum entry ends at end."""
        kind = stack[-1]
        if kind[1] != "enum" or not kind[2]:
            return
        entry = re.search(r"([A-Z]\w*)\s*$", code[start:end])
        if entry and not HEAD.search(code[start:end]):
            line = source.count("\n", 0, start + entry.start(1)) + 1
            entries.setdefault(kind[4], []).append((bool(leading(start, end)), line, entry.group(1)))

    while at < len(code):
        char = code[at]
        bracket, kind, visible, class_doc, _ = stack[-1]
        scope = kind in ("file", "class", "constants", "enum", "constructor")
        if scope and char == "@":                      # an annotation, with its arguments
            match = re.compile(r"@[\w.:]+").match(code, at)
            at = match.end()
            if code[at:at + 1] == "(":
                depth = 0
                while True:
                    depth += {"(": 1, ")": -1}.get(code[at], 0)
                    at += 1
                    if depth == 0:
                        break
            continue
        if scope and (char.isalpha()) and (at == 0 or not (code[at - 1].isalnum() or code[at - 1] in "_.")):
            head = HEAD.match(code, at)
            if head:
                modifiers, what, rest = head.group(1).split(), head.group(2), head.group(3)
                if what == "object" and not rest.strip() and "companion" not in modifiers:
                    pending, at = None, head.end()     # an object expression
                    continue
                hidden = "DeprecationLevel.HIDDEN" in code[start:at]
                public = visible and not hidden and not {"internal", "private", "protected"} & set(modifiers)
                document = leading(start, at)
                name = re.findall(r"\w+", rest)
                name = name[-1] if name else what
                inherited = {"override", "actual"} & set(modifiers)
                old = public and HISTORY.search(re.sub(r"\s*\n\s*\*\s*", " ", document))
                if old:
                    told.append((source.count("\n", 0, head.start(2)) + 1, name, old.group(0)))
                listed = kind == "constructor" and re.search(rf"@(?:property|param) {name}\b", class_doc)
                companion = "companion" in modifiers
                constant_of_companion = kind == "constants" and what == "val"
                if public and not document and not constant_of_companion and not inherited and not listed and not companion:
                    report(head.start(2), name)
                if what in ("class", "interface", "object"):
                    # A documented companion speaks for its constants, and an `actual` type for its entries.
                    scope_kind = "enum" if "enum" in modifiers else "constants" if companion and document else "class"
                    pending = (scope_kind, public and "actual" not in modifiers, document)
                elif what == "constructor":
                    pass
                elif kind != "constructor":            # a constructor property does not end its class
                    pending = None
                at = head.end() if what not in ("class", "interface", "object") else head.start(3) + len(re.match(r"\w*", rest).group(0))
                if kind == "constructor" or what in ("fun", "val", "var"):
                    start = at
                continue
            if kind == "enum":
                at = re.compile(r"\w+").match(code, at).end()
                continue
            at = re.compile(r"\w+").match(code, at).end()
            continue
        if char in "([{":
            if char == "(" and pending and scope:
                stack.append((char, "constructor", pending[1], pending[2], at))
            elif char == "{" and pending and scope:
                stack.append((char, pending[0], pending[1], pending[2], at))
                pending = None
            else:
                constant(at)
                stack.append((char, "code", False, "", at))
            start = at + 1
        elif char in ")]}":
            if char == "}":
                constant(at)
            closed = stack.pop()
            if closed[1] == "constructor" or char == "}" or stack[-1][1] in ("file", "class", "constants", "enum"):
                start = at + 1
        elif char in ",;" and scope:
            if char == "," or kind == "enum":
                constant(at)
            start = at + 1
        at += 1
    for group in entries.values():
        if any(documented for documented, _, _ in group):
            missing.extend((line, name) for documented, line, name in group if not documented)
    return sorted(missing), told


def main():
    total = history = 0
    for folder in sorted((ROOT / "kiteffmpeg").glob("src*")):
        for path in sorted(folder.rglob("*.kt")):
            missing, told = scan(path)
            total += len(missing)
            history += len(told)
            for line, name in missing:
                print(f"{path.relative_to(ROOT)}:{line}: {name} has no KDoc")
            for line, name, words in told:
                print(f'{path.relative_to(ROOT)}:{line}: the KDoc of {name} says "{words}"')
    if total:
        print(f"{total} public declarations have no KDoc.")
    if history:
        print(f"{history} KDoc comments tell how the code was before. Say what it does.")
    if total or history:
        sys.exit(1)
    print("Every public declaration has KDoc that says what it does.")


main()
