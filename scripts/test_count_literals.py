#!/usr/bin/env python3
"""Tests for scripts/count-literals.py (ROADMAP G0.5): each rule counts what it names, and nothing else."""
from __future__ import annotations

import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CHECK = ROOT / "scripts" / "count-literals.py"
failures: list[str] = []

KT = '''package x
// "a comment with words" is not counted
val a = "Hello there"                       // 1
val b = "nobody by that name"               // 2
val c = "ok"                                // single word: no
val d = "event=stt-remote err=http-$code"   // structured log: no
fun f() { Log.i("Tag", "a log line here") } // Log call: no
val e = "Calling ${name} now"               // no: template removed leaves no adjacent pair
val g = """
raw block with many words
"""
val h = "two words" + "and more words"      // 3, 4
'''
LAYOUT = '''<LinearLayout>
  <TextView android:text="HERMES VOX" />
  <TextView android:text="@string/title" />
  <TextView android:text="?attr/label" />
  <TextView android:text="00:00" />
</LinearLayout>
'''
STRINGS = '''<resources>
  <string name="a">A</string>
  <string name="b">B</string>
  <plurals name="p"><item quantity="one">x</item></plurals>
</resources>
'''


def build() -> Path:
    root = Path(tempfile.mkdtemp())
    main = root / "android" / "app" / "src" / "main"
    (main / "java" / "x").mkdir(parents=True)
    (main / "res" / "layout").mkdir(parents=True)
    (main / "res" / "values").mkdir(parents=True)
    (main / "java" / "x" / "A.kt").write_text(KT)
    (main / "res" / "layout" / "a.xml").write_text(LAYOUT)
    (main / "res" / "values" / "strings.xml").write_text(STRINGS)
    return root


p = subprocess.run([sys.executable, str(CHECK), "--root", str(build())], capture_output=True, text=True)
# "Calling ${name} now" -> "Calling   now": no two adjacent words, so it is NOT counted.
want = "literals: kotlin=4 (KT-SENTENCE/1) layout=2 (LAYOUT-TEXT/1) strings=2 (STRING-RES/1)"
if p.returncode != 0 or p.stdout.strip() != want:
    failures.append(f"fixture: rc={p.returncode} got {p.stdout.strip()!r} want {want!r} {p.stderr}")

missing = subprocess.run([sys.executable, str(CHECK), "--root", tempfile.mkdtemp()], capture_output=True, text=True)
if missing.returncode != 2:
    failures.append(f"missing tree: rc={missing.returncode}, want 2 (must refuse to print zeros)")

real = subprocess.run([sys.executable, str(CHECK)], capture_output=True, text=True)
if real.returncode != 0 or not real.stdout.startswith("literals: kotlin="):
    failures.append(f"real tree: rc={real.returncode} {real.stdout!r}")

if failures:
    print("test_count_literals: FAIL\n" + "\n".join(failures))
    sys.exit(1)
print("test_count_literals: 3/3 OK")
