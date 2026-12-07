#!/usr/bin/env python3
"""Tests for scripts/check-docs-tree.py (ROADMAP G0.4): the docs count is a gate, not a habit.

A checker whose refusals are never exercised is a table, not an instrument. Each case builds a
throwaway docs/ tree and asserts on the exit code.
"""
from __future__ import annotations

import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CHECK = ROOT / "scripts" / "check-docs-tree.py"
BANNER = "Historical — kept as a record"
failures: list[str] = []


def tree(n_current: int, stray: bool = False) -> Path:
    root = Path(tempfile.mkdtemp())
    (root / "docs" / "archive").mkdir(parents=True)
    for i in range(n_current):
        (root / "docs" / f"doc{i}.md").write_text(f"# doc {i}\n")
    (root / "docs" / "archive" / "old.md").write_text(f"> {BANNER}\n")
    if stray:
        (root / "docs" / "doc0.md").write_text(f"> {BANNER}\n")
    return root


def case(name: str, root: Path, want: int, *extra: str) -> None:
    p = subprocess.run([sys.executable, str(CHECK), "--root", str(root), *extra], capture_output=True, text=True)
    if p.returncode != want:
        failures.append(f"{name}: exit {p.returncode}, want {want}\n{p.stdout}{p.stderr}")


case("at the limit passes", tree(60), 0)
case("one over the limit refuses", tree(61), 1)
case("a stray historical doc refuses", tree(3, stray=True), 1)
case("a lower limit is honoured", tree(5), 1, "--limit", "4")
real = subprocess.run([sys.executable, str(CHECK)], capture_output=True, text=True)
if "(limit 60)" not in real.stdout:
    failures.append(f"real tree: limit not printed: {real.stdout!r}")

if failures:
    print("test_check_docs_tree: FAIL\n" + "\n".join(failures))
    sys.exit(1)
print("test_check_docs_tree: 5/5 OK")
