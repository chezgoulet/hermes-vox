#!/usr/bin/env python3
"""check-dco.py — DCO 1.1 sign-off check for commits in a pull request.

Every non-merge commit in the range must carry a
`Signed-off-by: Name <email>` trailer matching the commit author identity.
Merge commits are skipped (`git rev-list --no-merges`): a routine merge
commit need not be signed off.

    python3 scripts/check-dco.py --base <sha> --head <sha>
    python3 scripts/check-dco.py --self-test

Exit codes: 0 pass, 1 a commit is missing a matching sign-off, 2 usage error.
Stdlib only, no network.
"""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

SIGNOFF_RE = re.compile(r"(?im)^Signed-off-by:\s*(.+?)\s*$")
IDENTITY_RE = re.compile(r"^(.*?)\s*<([^<>]+)>\s*$")


def git(repo: str | Path, *args: str) -> str:
    return subprocess.run(
        ["git", *args], check=True, capture_output=True, text=True, cwd=repo
    ).stdout


def check_commits(repo: str | Path, base: str, head: str) -> tuple[list[str], int]:
    """Return (failure lines, number of commits checked)."""
    shas = [
        line
        for line in git(repo, "rev-list", "--reverse", "--no-merges", f"{base}..{head}").splitlines()
        if line
    ]
    failures: list[str] = []

    for sha in shas:
        author_name = git(repo, "show", "-s", "--format=%an", sha).strip()
        author_email = git(repo, "show", "-s", "--format=%ae", sha).strip()
        message = git(repo, "show", "-s", "--format=%B", sha)
        subject = git(repo, "show", "-s", "--format=%s", sha).strip()
        signoffs = SIGNOFF_RE.findall(message)

        matched = False
        for signoff in signoffs:
            parsed = IDENTITY_RE.match(signoff.strip())
            if not parsed:
                continue
            name = " ".join(parsed.group(1).split())
            email = parsed.group(2).strip()
            if (
                email.lower() == author_email.lower()
                and name.casefold() == " ".join(author_name.split()).casefold()
            ):
                matched = True
                break

        if not matched:
            if not signoffs:
                reason = "missing Signed-off-by trailer"
            else:
                reason = f"no sign-off matches author {author_name} <{author_email}>"
            failures.append(f"{sha[:7]} {subject}: {reason}")

    return failures, len(shas)


def report(failures: list[str], checked: int) -> int:
    if failures:
        print(
            "DCO check failed: sign every commit with `git commit -s` "
            "(DCO 1.1: https://developercertificate.org):",
            file=sys.stderr,
        )
        for failure in failures:
            print(f"  - {failure}", file=sys.stderr)
        return 1
    print(f"DCO check passed: {checked} commit(s) signed off.")
    return 0


def _run(repo: Path, *args: str) -> str:
    env = dict(os.environ)
    env.update(
        {
            "GIT_AUTHOR_NAME": "Self Test",
            "GIT_AUTHOR_EMAIL": "selftest@example.com",
            "GIT_COMMITTER_NAME": "Self Test",
            "GIT_COMMITTER_EMAIL": "selftest@example.com",
        }
    )
    # Override any inherited author/committer identity in the child environment;
    # keep config local so the self-test never touches the caller's repos.
    return subprocess.run(
        ["git", *args], check=True, capture_output=True, text=True, cwd=repo, env=env
    ).stdout


def _new_repo(root: Path) -> Path:
    repo = root / "repo"
    repo.mkdir(parents=True)
    _run(repo, "init", "-q", "-b", "main")
    _run(repo, "config", "user.name", "Self Test")
    _run(repo, "config", "user.email", "selftest@example.com")
    _run(repo, "config", "commit.gpgsign", "false")
    return repo


def _commit(repo: Path, subject: str, signed: bool) -> str:
    args = ["commit", "-q", "--allow-empty", "-m", subject]
    if signed:
        args.insert(2, "-s")
    _run(repo, *args)
    return _run(repo, "rev-parse", "HEAD").strip()


def self_test() -> int:
    with tempfile.TemporaryDirectory(prefix="check-dco-") as tmp:
        root = Path(tmp)

        # 1. Signed commit passes.
        repo = _new_repo(root / "signed")
        base = _commit(repo, "base", signed=True)
        _commit(repo, "signed change", signed=True)
        failures, checked = check_commits(repo, base, "HEAD")
        if failures or checked != 1:
            print(f"self-test failed: signed commit should pass: {failures}", file=sys.stderr)
            return 1

        # 2. Unsigned commit fails.
        repo = _new_repo(root / "unsigned")
        base = _commit(repo, "base", signed=True)
        _commit(repo, "unsigned change", signed=False)
        failures, checked = check_commits(repo, base, "HEAD")
        if len(failures) != 1 or "missing Signed-off-by" not in failures[0]:
            print(f"self-test failed: unsigned commit should fail: {failures}", file=sys.stderr)
            return 1

        # 3. Unsigned merge commit is skipped.
        repo = _new_repo(root / "merge")
        base = _commit(repo, "base", signed=True)
        _run(repo, "checkout", "-q", "-b", "feature")
        _commit(repo, "feature change", signed=True)
        _run(repo, "checkout", "-q", "main")
        _commit(repo, "main change", signed=True)
        _run(repo, "merge", "-q", "--no-ff", "--no-edit", "feature")
        merge = _run(repo, "rev-parse", "HEAD").strip()
        parents = _run(repo, "show", "-s", "--format=%P", merge).split()
        merge_msg = _run(repo, "show", "-s", "--format=%B", merge)
        if len(parents) < 2 or "Signed-off-by" in merge_msg:
            print("self-test failed: merge fixture is not an unsigned merge commit", file=sys.stderr)
            return 1
        failures, checked = check_commits(repo, base, "HEAD")
        if failures or checked != 2:
            print(f"self-test failed: merge commit should be skipped: {failures}", file=sys.stderr)
            return 1

    print("check-dco self-test passed: signed passes, unsigned fails, merge skipped.")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base")
    parser.add_argument("--head")
    parser.add_argument("--repo", default=".")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    if args.self_test:
        return self_test()
    if not args.base or not args.head:
        parser.error("--base and --head are required (or use --self-test)")
    try:
        failures, checked = check_commits(args.repo, args.base, args.head)
    except subprocess.CalledProcessError as exc:
        print(f"check-dco: git failed: {exc.stderr.strip()}", file=sys.stderr)
        return 2
    return report(failures, checked)


if __name__ == "__main__":
    sys.exit(main())
