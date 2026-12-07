#!/usr/bin/env python3
"""check-docs-tree.py — historical documents belong in docs/archive, and the count is enforced.

A document that says it is historical but sits in docs/ is how a session re-derives what the tree
already settled: 126 files were in that state on 2026-11-13. Three rules, all cheap:

  1. a file under docs/ (not docs/archive/) may not carry the historical banner;
  2. the count of current documents is printed, so growth is visible in the gate output;
  3. the count is enforced (ROADMAP G0.4): more than LIMIT current documents exits 1.

Escape hatch: none. If a document becomes historical, move it — that is the whole point.
--root and --limit exist so scripts/test_check_docs_tree.py can prove the refusals; a gate
run uses the defaults.
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BANNER = "Historical — kept as a record"
LIMIT = 60


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--root", type=Path, default=ROOT)
    ap.add_argument("--limit", type=int, default=LIMIT)
    args = ap.parse_args(argv)
    docs = args.root / "docs"
    archive = docs / "archive"
    current = [p for p in docs.glob("*.md") if p.parent == docs]
    archived = list(archive.glob("*.md")) if archive.is_dir() else []
    strays = [p for p in current if BANNER in p.read_text(errors="replace")[:600]]
    for p in strays:
        print(f"check-docs-tree: {p.relative_to(args.root)} is marked historical but is not archived", file=sys.stderr)
    over = len(current) > args.limit
    if over:
        print(f"check-docs-tree: {len(current)} current documents exceeds the limit of {args.limit} — archive before adding", file=sys.stderr)
    print(f"check-docs-tree: {len(current)} current (limit {args.limit}), {len(archived)} archived, {len(strays)} stray")
    return 1 if (strays or over) else 0


if __name__ == "__main__":
    sys.exit(main())
