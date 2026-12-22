#!/usr/bin/env bash
#
# Fails when a helper that reads data from a media file is in no fuzz target.
#
# A reader is a function of include/kitecodec_helpers.h whose first parameter is an object that
# FFmpeg fills from the input (a context, stream, codec parameters, packet, frame, subtitle or
# dictionary), or that takes a `const uint8_t *data`. The type alone cannot tell a read from a
# write, so fuzz/not-fuzzed.txt lists the functions that need no target, each with its reason. A
# name in that list which a target calls, or which the header no longer has, fails too.
#
# It also fails when a target has no corpus directory, when a corpus directory has no target, and when
# a seed is longer than run-fuzz.sh allows for one input.
#
# Usage:  ./scripts/check-fuzz-readers.sh
#
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

python3 - "$ROOT" <<'PY'
import glob
import os
import re
import sys

root = sys.argv[1]
TYPES = ("kc_fmt_ctx|kc_stream|kc_codec_par|kc_packet|kc_frame|kc_subtitle|"
         "kc_subtitle_converter|kc_dict|kc_dict_entry")


def code(path):
    text = open(path).read()
    return re.sub(r"/\*.*?\*/|//[^\n]*", " ", text, flags=re.S)


header = code(os.path.join(root, "include/kitecodec_helpers.h"))
declared = re.findall(r"\bKC_API\b[^;(]*?(\w+)\s*\(([^;]*)\)\s*;", header)
if len(declared) < 100:
    sys.exit("check-fuzz-readers.sh: found only %d functions in the header" % len(declared))
readers = {name for name, params in declared
           if re.match(r"\s*(?:const\s+)?(?:%s)\s*\*\s*\w+\s*(?:,|$)" % TYPES, params)
           or re.search(r"const uint8_t\s*\*\s*data\b", params)}

targets = sorted(glob.glob(os.path.join(root, "fuzz/fuzz_*.c")))
called = set()
for path in targets + [os.path.join(root, "fuzz/kc_fuzz.c")]:
    called |= set(re.findall(r"\b(ffkmp_\w+)\s*\(", code(path)))

failures = []
excepted = set()
for line in open(os.path.join(root, "fuzz/not-fuzzed.txt")):
    line = line.strip()
    if not line or line.startswith("#"):
        continue
    name, _, reason = line.partition(" ")
    excepted.add(name)
    if not reason.strip():
        failures.append("%s: fuzz/not-fuzzed.txt gives no reason" % name)
    if name not in readers:
        failures.append("%s: in fuzz/not-fuzzed.txt, but the header has no such reader" % name)
    elif name in called:
        failures.append("%s: in fuzz/not-fuzzed.txt, but a target calls it" % name)
for name in sorted(readers - called - excepted):
    failures.append("%s: reads data from the input, and no fuzz target calls it" % name)

names = {os.path.basename(p)[len("fuzz_"):-len(".c")] for p in targets}
corpora = set(os.listdir(os.path.join(root, "fuzz/corpus")))
for name in sorted(names ^ corpora):
    failures.append("%s: has a fuzz target or a fuzz/corpus directory, and not both" % name)

# libFuzzer cuts a longer seed at the -max_len of run-fuzz.sh.
limit = int(re.search(r"KC_FUZZ_MAX_LEN:-(\d+)",
                      open(os.path.join(root, "scripts/run-fuzz.sh")).read()).group(1))
for path in sorted(glob.glob(os.path.join(root, "fuzz/corpus/*/*"))):
    if os.path.getsize(path) > limit:
        failures.append("%s: longer than the %d bytes that run-fuzz.sh allows for one input"
                        % (os.path.relpath(path, root), limit))

if failures:
    print("check-fuzz-readers.sh: FAILED", file=sys.stderr)
    for failure in failures:
        print("  " + failure, file=sys.stderr)
    print("  Call a new reader from the target of its kind, or give the reason in "
          "fuzz/not-fuzzed.txt.", file=sys.stderr)
    sys.exit(1)
print("check-fuzz-readers.sh: %d readers, %d in the targets, %d with a reason not to be"
      % (len(readers), len(readers & called), len(excepted)))
PY
