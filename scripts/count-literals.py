#!/usr/bin/env python3
"""count-literals.py — the three literal families, counted in the gate (G0.5).

Stdlib only, deterministic (sorted paths, no timestamps). Prints the three counts and the
rule each one uses:

  kotlin_sentence_literals
      String literals (double-quoted or raw triple-quoted) in
      `android/app/src/main/java/**/*.kt` whose unescaped text contains at least one
      whitespace character and at least one letter, excluding comments and log/event
      templates (literals whose trimmed text starts with `event=`).
  layout_android_text_literals
      `android:text="..."` attributes in `android/app/src/main/res/layout/**/*.xml` whose
      value is a literal (does not start with `@`, i.e. not a resource reference).
  string_resources
      `<string ...>` entries in `android/app/src/main/res/values*/strings.xml`.

This script only counts; it fixes no literal.
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
KOTLIN_ROOT = ROOT / "android/app/src/main/java"
LAYOUT_ROOT = ROOT / "android/app/src/main/res/layout"
VALUES_ROOT = ROOT / "android/app/src/main/res"

TEXT_ATTR = re.compile(r'\bandroid:text\s*=\s*"([^"]*)"')
STRING_TAG = re.compile(r"<string\b")


def _decode_escapes(raw: str) -> str:
    """Enough unescaping to classify prose without depending on a compiler."""
    out = []
    i = 0
    simple = {"n": "\n", "t": "\t", "r": "\r", '"': '"', "'": "'", "\\": "\\", "$": "$"}
    while i < len(raw):
        c = raw[i]
        if c == "\\" and i + 1 < len(raw):
            nxt = raw[i + 1]
            if nxt == "u" and i + 5 < len(raw):
                try:
                    out.append(chr(int(raw[i + 2:i + 6], 16)))
                    i += 6
                    continue
                except ValueError:
                    pass
            out.append(simple.get(nxt, nxt))
            i += 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def kotlin_literals(text: str) -> list[str]:
    """Extract string literal values from Kotlin source, skipping comments/char literals."""
    found: list[str] = []
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        # line comment
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            j = text.find("\n", i + 2)
            i = n if j < 0 else j + 1
            continue
        # block comment (Kotlin allows nesting; track depth)
        if c == "/" and i + 1 < n and text[i + 1] == "*":
            depth, i = 1, i + 2
            while i < n and depth:
                if text.startswith("/*", i):
                    depth += 1
                    i += 2
                elif text.startswith("*/", i):
                    depth -= 1
                    i += 2
                else:
                    i += 1
            continue
        # raw string
        if text.startswith('"""', i):
            j = text.find('"""', i + 3)
            if j < 0:
                break
            found.append(text[i + 3:j])
            i = j + 3
            continue
        # regular string
        if c == '"':
            j = i + 1
            buf = []
            while j < n:
                if text[j] == "\\" and j + 1 < n:
                    buf.append(text[j:j + 2])
                    j += 2
                    continue
                if text[j] == '"':
                    break
                buf.append(text[j])
                j += 1
            found.append(_decode_escapes("".join(buf)))
            i = j + 1
            continue
        # char literal
        if c == "'":
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == "'":
                    j += 1
                    break
                j += 1
            i = j
            continue
        i += 1
    return found


def is_sentence(s: str) -> bool:
    t = s.strip()
    if not t or t.startswith("event="):
        return False
    return any(ch.isspace() for ch in t) and any(ch.isalpha() for ch in t)


def count_kotlin() -> int:
    total = 0
    for path in sorted(KOTLIN_ROOT.rglob("*.kt")):
        text = path.read_text(encoding="utf-8", errors="replace")
        total += sum(1 for s in kotlin_literals(text) if is_sentence(s))
    return total


def count_layout() -> int:
    total = 0
    for path in sorted(LAYOUT_ROOT.rglob("*.xml")):
        text = path.read_text(encoding="utf-8", errors="replace")
        for m in TEXT_ATTR.finditer(text):
            value = m.group(1).strip()
            if value and not value.startswith("@"):
                total += 1
    return total


def count_strings() -> int:
    total = 0
    for path in sorted(VALUES_ROOT.glob("values*/strings.xml")):
        text = path.read_text(encoding="utf-8", errors="replace")
        total += len(STRING_TAG.findall(text))
    return total


def main() -> int:
    kotlin = count_kotlin()
    layout = count_layout()
    strings = count_strings()
    print(
        f"count-literals: kotlin_sentence_literals={kotlin} "
        f"layout_android_text_literals={layout} string_resources={strings}"
    )
    print(
        "count-literals rule: kotlin_sentence_literals = quoted/raw Kotlin string literals in "
        "android/app/src/main/java/**/*.kt containing whitespace and a letter, excluding "
        "`event=` log templates; layout_android_text_literals = literal android:text=\"...\" "
        "in res/layout/**/*.xml (not @resource references); string_resources = <string> "
        "entries in res/values*/strings.xml"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
