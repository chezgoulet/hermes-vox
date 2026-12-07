#!/usr/bin/env python3
"""count-literals.py — the localisation number is counted, not remembered (ROADMAP G0.5).

Prints three families, each with the rule that counted it, so the number in the gate output can
be re-derived by anyone who reads this file:

  kotlin   KT-SENTENCE/1  a single-line double-quoted literal in android/app/src/main Kotlin whose
                          text, with ${...} and $name templates removed, holds two adjacent words of
                          two or more letters separated by one space. Not counted: raw \"\"\" strings,
                          comment lines, literals starting with "event=" (the structured log format),
                          and lines that call Log.x( — logs are not user-facing text.
  layout   LAYOUT-TEXT/1  an android:text attribute in res/layout*/ whose value does not start with
                          @ or ? (a literal, not a resource or theme reference).
  strings  STRING-RES/1   <string name=...> elements in res/values/strings*.xml (the default
                          locale; plurals and arrays are not counted).

It is a counter, not a gate: it exits 0 whatever the numbers are (fixing literals is not G0.5).
It exits 2 only if the source tree it was pointed at does not exist, so a moved tree cannot print
zeros that look like progress. --root exists for scripts/test_count_literals.py.
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LITERAL = re.compile(r'"((?:[^"\\\n]|\\.)*)"')
TEMPLATE = re.compile(r"\$\{[^}]*\}|\$[A-Za-z_][A-Za-z0-9_]*")
SENTENCE = re.compile(r"[A-Za-z]{2,} [A-Za-z]{2,}")
LOGCALL = re.compile(r"\bLog\.[vdiwe]\(")
LAYOUT_TEXT = re.compile(r'android:text\s*=\s*"([^"]*)"')
STRING_RES = re.compile(r"<string\s+name=")


def kotlin_sentences(main: Path) -> int:
    n = 0
    for kt in sorted(main.rglob("*.kt")):
        in_raw = False
        for line in kt.read_text(errors="replace").splitlines():
            if line.count('"""') % 2 == 1:
                in_raw = not in_raw
                continue
            stripped = line.lstrip()
            if in_raw or '"""' in line or stripped.startswith(("//", "*", "/*")) or LOGCALL.search(line):
                continue
            for m in LITERAL.finditer(line):
                text = m.group(1)
                if text.startswith("event="):
                    continue
                if SENTENCE.search(TEMPLATE.sub(" ", text)):
                    n += 1
    return n


def layout_literals(res: Path) -> int:
    n = 0
    for xml in sorted(res.glob("layout*/*.xml")):
        for value in LAYOUT_TEXT.findall(xml.read_text(errors="replace")):
            if not value.startswith(("@", "?")):
                n += 1
    return n


def string_resources(res: Path) -> int:
    return sum(len(STRING_RES.findall(x.read_text(errors="replace"))) for x in sorted((res / "values").glob("strings*.xml")))


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--root", type=Path, default=ROOT)
    args = ap.parse_args(argv)
    main_dir = args.root / "android" / "app" / "src" / "main"
    res = main_dir / "res"
    if not main_dir.is_dir() or not res.is_dir():
        print(f"count-literals: {main_dir} not found — refusing to print zeros", file=sys.stderr)
        return 2
    kt, lay, res_n = kotlin_sentences(main_dir), layout_literals(res), string_resources(res)
    print(f"literals: kotlin={kt} (KT-SENTENCE/1) layout={lay} (LAYOUT-TEXT/1) strings={res_n} (STRING-RES/1)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
