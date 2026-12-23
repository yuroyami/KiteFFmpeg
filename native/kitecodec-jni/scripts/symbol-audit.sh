#!/bin/sh
# Symbol audit of one built libkitecodec_jni. Usage:
#   symbol-audit.sh <shared-library> [nm-binary]
# Asserts the dynamic defined-symbol set is exactly JNI_OnLoad (after platform decoration) and
# never Java_*, kc_*, ffkmp_* or av_*. The JVM finds JNI_OnLoad by name, and JNI_OnLoad registers
# every native method, so nothing else needs an export. CI runs this on the Windows DLL. The build
# checks the Linux and Android libraries itself, with their segment alignment (ElfHardening.kt).
#
# nm cannot read the export table of a Windows DLL, so a PE file is read with `llvm-objdump -p`
# (#301). Set OBJDUMP to choose the tool; Apple's /usr/bin/objdump is an llvm-objdump.
set -u
LIB="${1:?usage: symbol-audit.sh <shared-library> [nm]}"
NM="${2:-nm}"
[ -f "$LIB" ] || { echo "symbol-audit.sh (kitecodec-jni): no library at $LIB" >&2; exit 1; }

# The only names the library may export.
ALLOWED="JNI_OnLoad"

if [ "$(head -c 2 "$LIB")" = "MZ" ]; then
    OBJDUMP="${OBJDUMP:-$(command -v llvm-objdump || command -v objdump || true)}"
    [ -n "$OBJDUMP" ] || { echo "symbol-audit.sh (kitecodec-jni): no objdump found; set OBJDUMP" >&2; exit 1; }
    "$OBJDUMP" --version 2>/dev/null | grep -q LLVM ||
        { echo "symbol-audit.sh (kitecodec-jni): $OBJDUMP is not llvm-objdump; set OBJDUMP" >&2; exit 1; }
    # llvm-objdump prints one "<ordinal> <rva> <name>" row per export under "Export Table:".
    DEFINED=$("$OBJDUMP" -p "$LIB" | tr -d '\r' | awk '
        /^Export Table:/ { inside = 1; next }
        inside && /^[^ ]/ { inside = 0 }
        inside && $1 ~ /^[0-9]+$/ && $2 ~ /^0x/ { print $3 }' | sort -u)
    [ -n "$DEFINED" ] || { echo "FAIL: $OBJDUMP found no export table in $LIB" >&2; exit 1; }
else
    # ELF (llvm-nm/GNU nm) first; Mach-O (system nm) fallback. Both mean "defined, externally
    # visible" and both matter: the Android arms are ELF, the test-only macOS dylib is Mach-O.
    DEFINED=$("$NM" -D --defined-only "$LIB" 2>/dev/null | awk 'NF>=3 {print $3} NF==2 {print $2}' | sort -u)
    [ -n "$DEFINED" ] || DEFINED=$("$NM" -gU "$LIB" 2>/dev/null | awk 'NF>=3 {print $3}' | sort -u)
    [ -n "$DEFINED" ] || { echo "FAIL: nm returned no defined dynamic symbols" >&2; exit 1; }
fi

STRIPPED=$(printf '%s\n' "$DEFINED" | sed 's/^_//' )
if [ "$STRIPPED" != "$ALLOWED" ]; then
    echo "symbol-audit.sh (kitecodec-jni): FAIL, dynamic defined set is not exactly $ALLOWED:"
    printf '%s\n' "$DEFINED"
    exit 1
fi
if printf '%s\n' "$DEFINED" | grep -qE 'Java_|(^|_)(kc_|ffkmp_|av_)'; then
    echo "symbol-audit.sh (kitecodec-jni): FAIL, forbidden name visible"
    exit 1
fi
echo "symbol-audit.sh (kitecodec-jni): PASS, exactly $ALLOWED is exported by $LIB"
