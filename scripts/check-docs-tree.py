#!/usr/bin/env python3
"""check-docs-tree.py — historical documents belong in docs/archive, and the count is enforced.

A document that says it is historical but sits in docs/ is how a session re-derives what the tree
already settled: 126 files were in that state on 2026-11-13. Two rules, both cheap:

  1. a file under docs/ (not docs/archive/) may not carry the historical banner;
  2. the count of current documents is printed and enforced: at most 60 current files.

Escape hatch: none. If a document becomes historical, move it — that is the whole point.
"""
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DOCS = ROOT / "docs"
ARCHIVE = DOCS / "archive"
BANNER = "Historical — kept as a record"
MAX_CURRENT = 60


def check(docs: Path, archive: Path, root: Path, max_current: int = MAX_CURRENT):
    """Return (exit_code, summary_line, error_lines) for a docs tree."""
    current = [p for p in docs.glob("*.md") if p.parent == docs]
    archived = list(archive.glob("*.md")) if archive.is_dir() else []
    strays = [p for p in current if BANNER in p.read_text(errors="replace")[:600]]
    over = len(current) > max_current
    errors = []
    for p in strays:
        try:
            where = p.relative_to(root)
        except ValueError:
            where = p
        errors.append(f"check-docs-tree: {where} is marked historical but is not archived")
    if over:
        errors.append(f"check-docs-tree: {len(current)} current documents exceed the cap of {max_current}")
    summary = (
        f"check-docs-tree: {len(current)} current, {len(archived)} archived, "
        f"{len(strays)} stray (cap {max_current})"
    )
    return (1 if (strays or over) else 0), summary, errors


def self_test() -> None:
    """Synthetic temp tree: a clean tree passes, 61 current docs trip the cap."""
    with tempfile.TemporaryDirectory() as d:
        root = Path(d)
        docs = root / "docs"
        archive = docs / "archive"
        docs.mkdir()
        archive.mkdir()
        code, summary, errors = check(docs, archive, root)
        assert code == 0, (code, summary, errors)
        assert "0 current" in summary and "cap 60" in summary, summary
        for n in range(61):
            (docs / f"doc-{n:02d}.md").write_text("current document\n")
        code, summary, errors = check(docs, archive, root)
        assert code == 1, (code, summary, errors)
        assert any("exceed the cap of 60" in e for e in errors), errors
        # Exactly at the cap is still clean.
        (docs / "doc-60.md").unlink()
        code, summary, errors = check(docs, archive, root)
        assert code == 0, (code, summary, errors)
        # The banner rule still trips independently of the count.
        (docs / "doc-00.md").write_text(BANNER + "\nold\n")
        code, summary, errors = check(docs, archive, root)
        assert code == 1, (code, summary, errors)
        assert any("marked historical" in e for e in errors), errors


def main() -> int:
    if "--self-test" in sys.argv[1:]:
        self_test()
        print("check-docs-tree self-test: OK")
        return 0
    self_test()
    code, summary, errors = check(DOCS, ARCHIVE, ROOT, MAX_CURRENT)
    for e in errors:
        print(e, file=sys.stderr)
    print(summary)
    return code


if __name__ == "__main__":
    sys.exit(main())
