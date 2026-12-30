#!/usr/bin/env python3
"""count-literals.py — the literal families, counted and ratcheted in the gate (G0.5/#528).

Stdlib only, deterministic (sorted paths, no timestamps). Prints the counts and the rule each
one uses:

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

  kotlin_ui_literal_sites
      Kotlin UI assignments whose value is a quoted string literal (`.text = "…"`,
      `setText("…")`, `setTitle("…")`, `setMessage("…")`, `Toast.makeText(..., "…")`,
      `contentDescription = "…"`), counted with a simple source regex.
  layout_user_visible_literals
      Literal `android:text`, `android:hint` and `android:contentDescription` attributes
      in layouts (not `@resource` references).

The ratchet reads `scripts/localisation-baseline.json` and fails (exit 1) when a hard-coded
family rises above the recorded baseline; it accepts the recorded baseline and any decrease.
It never translates or fixes a literal.
"""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
KOTLIN_ROOT = ROOT / "android/app/src/main/java"
LAYOUT_ROOT = ROOT / "android/app/src/main/res/layout"
VALUES_ROOT = ROOT / "android/app/src/main/res"
BASELINE = ROOT / "scripts/localisation-baseline.json"

TEXT_ATTR = re.compile(r'\bandroid:text\s*=\s*"([^"]*)"')
USER_ATTR = re.compile(r'\bandroid:(?:text|hint|contentDescription)\s*=\s*"([^"]*)"')
STRING_TAG = re.compile(r"<string\b")
KOTLIN_UI_LITERAL = re.compile(
    r'(?:\.text\s*=\s*|setText\(\s*|setTitle\(\s*|setMessage\(\s*|'
    r'Toast\.makeText\([^,]+,\s*|contentDescription\s*=\s*)'
    r'("(?:[^"\\]|\\.)*")'
)
RATCHET_FAMILIES = (
    "kotlin_sentence_literals",
    "layout_android_text_literals",
    "kotlin_ui_literal_sites",
    "layout_user_visible_literals",
)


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


def _skip_line_comment(text: str, i: int) -> int:
    j = text.find("\n", i + 2)
    return len(text) if j < 0 else j + 1


def _skip_block_comment(text: str, i: int) -> int:
    """Skip a Kotlin block comment; Kotlin allows nesting, so track depth."""
    n = len(text)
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
    return i


def _skip_char(text: str, i: int) -> int:
    n = len(text)
    j = i + 1
    while j < n:
        if text[j] == "\\":
            j += 2
            continue
        if text[j] == "'":
            return j + 1
        j += 1
    return j


def _scan_template_expression(text: str, start: int, found: list[str]) -> int:
    """Scan the code after `${` in a template, collecting nested string literals, and
    return the index just past its matching `}` (or len(text) if unterminated)."""
    n = len(text)
    depth = 1
    i = start
    while i < n:
        c = text[i]
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            i = _skip_line_comment(text, i)
        elif c == "/" and i + 1 < n and text[i + 1] == "*":
            i = _skip_block_comment(text, i)
        elif text.startswith('"""', i):
            i = _scan_raw_string(text, i, found)
        elif c == '"':
            i = _scan_regular_string(text, i, found)
        elif c == "'":
            i = _skip_char(text, i)
        elif c == "{":
            depth += 1
            i += 1
        elif c == "}":
            depth -= 1
            i += 1
            if depth == 0:
                return i
        else:
            i += 1
    return i


def _scan_regular_string(text: str, i: int, found: list[str]) -> int:
    """Scan a double-quoted Kotlin string (with escapes and `${...}` templates)."""
    n = len(text)
    j = i + 1
    buf: list[str] = []
    while j < n:
        if text[j] == "\\" and j + 1 < n:
            buf.append(text[j:j + 2])
            j += 2
            continue
        if text[j] == '"':
            found.append(_decode_escapes("".join(buf)))
            return j + 1
        if text[j] == "$" and j + 1 < n and text[j + 1] == "{":
            end = _scan_template_expression(text, j + 2, found)
            buf.append(text[j:end])
            j = end
            continue
        buf.append(text[j])
        j += 1
    found.append(_decode_escapes("".join(buf)))
    return j


def _scan_raw_string(text: str, i: int, found: list[str]) -> int:
    """Scan a triple-quoted Kotlin raw string (no escapes; templates allowed)."""
    n = len(text)
    j = i + 3
    buf: list[str] = []
    while j < n:
        if text.startswith('"""', j):
            found.append("".join(buf))
            return j + 3
        if text[j] == "$" and j + 1 < n and text[j + 1] == "{":
            end = _scan_template_expression(text, j + 2, found)
            buf.append(text[j:end])
            j = end
            continue
        buf.append(text[j])
        j += 1
    found.append("".join(buf))
    return j


def kotlin_literals(text: str) -> list[str]:
    """Extract string literal values from Kotlin source, skipping comments/char literals
    and handling raw strings and string templates (including nested literals in `${...}`)."""
    found: list[str] = []
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            i = _skip_line_comment(text, i)
            continue
        if c == "/" and i + 1 < n and text[i + 1] == "*":
            i = _skip_block_comment(text, i)
            continue
        if text.startswith('"""', i):
            i = _scan_raw_string(text, i, found)
            continue
        if c == '"':
            i = _scan_regular_string(text, i, found)
            continue
        if c == "'":
            i = _skip_char(text, i)
            continue
        i += 1
    return found


def is_sentence(s: str) -> bool:
    t = s.strip()
    if not t or t.startswith("event="):
        return False
    return any(ch.isspace() for ch in t) and any(ch.isalpha() for ch in t)


def self_test() -> None:
    """Synthetic parser fixtures: comments, raw strings, templates, event= exclusion,
    UI-literal counting, and the ratchet (baseline passes, a new literal fails)."""
    src = (
        '// "line comment sentence ignored"\n'
        '/* "block comment sentence ignored" /* nested "still ignored" */ */\n'
        'val raw = """raw "quoted" sentence\nsecond line"""\n'
        'val name = "world"\n'
        'val greet = "hello $name"\n'
        'val pick = "value ${if (name == "x") "yes it is" else "no it is not"}"\n'
        'val log = "event=turn label=$label outcome=done"\n'
        "val quote = '\"'\n"
        'val one = "hello"\n'
    )
    found = kotlin_literals(src)
    assert not any("ignored" in s for s in found), found
    assert 'raw "quoted" sentence\nsecond line' in found, found
    assert "hello $name" in found, found
    assert "yes it is" in found and "no it is not" in found, found
    assert "event=turn label=$label outcome=done" in found, found
    assert "hello" in found, found
    assert not is_sentence("event=turn label=$label outcome=done")
    assert is_sentence("hello world")
    assert not is_sentence("hello")
    assert sum(1 for s in found if is_sentence(s)) == 5, [
        s for s in found if is_sentence(s)
    ]
    # UI literal sites are counted even for single-word labels.
    ui_src = 'view.text = "Settings"\nToast.makeText(this, "Saved", Toast.LENGTH_SHORT)\nview.text = label\n'
    assert len(_ui_literals(ui_src)) == 2, _ui_literals(ui_src)
    # Ratchet: equal/lower passes, a new literal in any family fails.
    base = {"kotlin_sentence_literals": 2, "layout_android_text_literals": 1,
            "kotlin_ui_literal_sites": 1, "layout_user_visible_literals": 1}
    assert ratchet_errors(dict(base), base) == []
    assert ratchet_errors({**base, "kotlin_sentence_literals": 3}, base)
    assert ratchet_errors({**base, "kotlin_ui_literal_sites": 2}, base)
    assert ratchet_errors({**base, "layout_android_text_literals": 2}, base)
    assert ratchet_errors({**base, "layout_user_visible_literals": 2}, base)


def _ui_literals(text: str) -> list[str]:
    return [m.group(1) for m in KOTLIN_UI_LITERAL.finditer(text) if len(m.group(1)) > 2]


def count_kotlin_ui_literals() -> int:
    total = 0
    for path in sorted(KOTLIN_ROOT.rglob("*.kt")):
        text = path.read_text(encoding="utf-8", errors="replace")
        total += len(_ui_literals(text))
    return total


def count_layout_user_visible() -> int:
    total = 0
    for path in sorted(LAYOUT_ROOT.rglob("*.xml")):
        text = path.read_text(encoding="utf-8", errors="replace")
        for m in USER_ATTR.finditer(text):
            value = m.group(1).strip()
            if value and not value.startswith("@"):
                total += 1
    return total


def ratchet_errors(current: dict[str, int], baseline: dict[str, int]) -> list[str]:
    errors: list[str] = []
    for family in RATCHET_FAMILIES:
        if family not in baseline:
            errors.append(f"count-literals ratchet: baseline is missing {family}")
            continue
        if family not in current:
            errors.append(f"count-literals ratchet: current counts are missing {family}")
            continue
        limit = int(baseline[family])
        now = int(current[family])
        if now > limit:
            errors.append(
                f"count-literals ratchet: {family} rose to {now} (baseline {limit}); "
                "move the new user-visible text into a string resource instead of raising the baseline"
            )
    return errors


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
    if "--self-test" in sys.argv[1:]:
        self_test()
        print("count-literals self-test: OK")
        return 0
    self_test()
    kotlin = count_kotlin()
    layout = count_layout()
    strings = count_strings()
    ui = count_kotlin_ui_literals()
    visible = count_layout_user_visible()
    current = {
        "kotlin_sentence_literals": kotlin,
        "layout_android_text_literals": layout,
        "kotlin_ui_literal_sites": ui,
        "layout_user_visible_literals": visible,
    }
    print(
        f"count-literals: kotlin_sentence_literals={kotlin} "
        f"layout_android_text_literals={layout} string_resources={strings}"
    )
    print(
        f"count-literals: kotlin_ui_literal_sites={ui} "
        f"layout_user_visible_literals={visible}"
    )
    print(
        "count-literals rule: kotlin_sentence_literals = quoted/raw Kotlin string literals in "
        "android/app/src/main/java/**/*.kt containing whitespace and a letter, excluding "
        "`event=` log templates; layout_android_text_literals = literal android:text=\"...\" "
        "in res/layout/**/*.xml (not @resource references); string_resources = <string> "
        "entries in res/values*/strings.xml; kotlin_ui_literal_sites = Kotlin UI "
        "assignments with a quoted literal; layout_user_visible_literals = literal "
        "android:text/hint/contentDescription in layouts"
    )
    if "--write-baseline" in sys.argv[1:]:
        baseline = {
            "baseline": "0.11 localisation foundation (#528 LOC0-LOC2)",
            "recorded": "2026-12-30",
            **current,
        }
        BASELINE.write_text(json.dumps(baseline, indent=2, sort_keys=True) + "\n")
        print(f"count-literals ratchet: wrote {BASELINE.relative_to(ROOT)}")
        return 0
    if not BASELINE.is_file():
        print(f"count-literals ratchet: baseline {BASELINE.relative_to(ROOT)} is missing", file=sys.stderr)
        return 2
    baseline = json.loads(BASELINE.read_text())
    errors = ratchet_errors(current, baseline)
    if errors:
        for e in errors:
            print(e, file=sys.stderr)
        return 1
    print(
        "count-literals ratchet: OK "
        + " ".join(f"{f}={current[f]}<={int(baseline[f])}" for f in RATCHET_FAMILIES)
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
