#!/usr/bin/env python3
"""truncation-triage.py — read a log against the lines that decide a truncation report (#202).

"Speech stops before the sentence ends" has two candidate causes the issue keeps apart:
playback retirement (the track closed before its last chunk played) and synthesis (the voice
produced less audio than the text). This reads every cut in a log and says which the log
points at, using only the app's own lines:

  event=speech-env version=… profile=… engine=… voice=… rate=… route=… volume=…
  event=tts-speak / event=tts-stop / event=tts-drain / event=tts-drop / event=tts-fail
  event=tts-retire gen=N chunks=C ms=M queued=Q wrote=W full=…
  event=reveal-freeze reason=R chars=HEARD of=TOTAL        where playback actually stopped
  <model> chunk S smp @SR Hz (L ch) rate=… profile=…       one chunk synthesized
  event=reply-end gen=N reason=done|cancelled cause=…

The verdict precedence is ONE contract, mirrored by SpeechVerdicts in Kotlin:
  1 user-cut           a stop was asked for (barge/hush/stop/focus-loss/ER) -> user-cut
  2 worker-break       worker broke with no stop asked for                 -> retirement
  3 drain              drain timeout/not-playing, or frozen short with every chunk
                       synthesized                                           -> retirement
  4 drop               a chunk dropped, or retire full=false               -> retirement
  5 synth-failure      explicit synth failure, or per-utterance duration short against the
                       effective-speed formula                             -> synthesis
  6 natural completion reply ended naturally and played every chunk      -> heard-whole
  7 not-enough-log     a line the verdict needs is missing                -> not-enough-log

Per-utterance duration uses the #651 effective-speed formula:
  expected_s = max(1.1, chars / (conservative_chars_per_second × effective_speed))
A clip shorter than 40 % of expected_s is the synthesizer losing audio (the old flat
1/25 s/char threshold is still the default-speed approximation of this).

  python3 scripts/truncation-triage.py log.txt

Verdicts, per reply:
  user-cut        a stop was asked for (barge / hush / hang-up): not a truncation
  retirement      a worker-break with no stop asked for, drain cut, drop, or audio frozen
                  short while every chunk was synthesized — the audio was cut
  synthesis       the reply ended naturally but the chunks were short for the text
  heard-whole     frozen at (or near) the end: nothing was lost
  not-enough-log  a line the verdict needs is missing; says which
"""
import re
import sys
from pathlib import Path

CHUNK = re.compile(r" chunk (\d+) smp @(\d+)Hz \((\d+) ch\)")
KV = re.compile(r"(\w+)=([^\s]+)")
USER_CUT_REASONS = ("barge-in", "hush", "stop", "focus-loss")
PROFILE_CPS = {"supertonic": 9.6, "piper": 14.07, "system": None}
FRAGMENT_FLOOR_S = 1.1
SHORT_AUDIO_RATIO = 0.4
MIN_FREEZE_RATIO = 0.95
EVENT_STARTS = (
    "speech-env", "tts-stop", "reveal-freeze", "tts-retire", "reply-end",
    "tts-drain", "tts-drop", "tts-fail",
)
PRECEDENCE = (
    "user-cut", "worker-break", "drain", "drop", "synth-failure",
    "natural-completion", "not-enough-log",
)


def expected_audio_s(chars, profile="supertonic", effective_speed=1.0):
    cps = PROFILE_CPS.get((profile or "supertonic").lower(), PROFILE_CPS["supertonic"])
    if not chars or chars <= 0 or not cps or effective_speed <= 0:
        return 0.0
    return max(FRAGMENT_FLOOR_S, chars / (cps * effective_speed))


def _is_user_cut(reason):
    r = (reason or "").strip().lower()
    return r in USER_CUT_REASONS or r.startswith("er-")


def triage(lines):
    replies, cur = [], None

    def new():
        return {
            "chunks": [], "stop_asked": None, "worker_break": None, "retired": None,
            "freeze": None, "drops": 0, "synth_failures": 0, "drains": [],
            "natural_complete": False, "retire_full": None, "ended": False,
            "utt": None, "profile": "supertonic", "rate": 1.0,
        }

    def close():
        nonlocal cur
        if cur is not None:
            replies.append(cur)
            cur = None

    def bind(kv):
        nonlocal cur
        utt = kv.get("utt")
        if utt and cur is not None and cur["utt"] and cur["utt"] != utt:
            close()
        if cur is None:
            cur = new()
        if utt:
            cur["utt"] = utt
        if kv.get("profile"):
            cur["profile"] = kv["profile"]
        if kv.get("rate"):
            try:
                cur["rate"] = float(kv["rate"])
            except ValueError:
                pass
        return cur

    for line in lines:
        m = CHUNK.search(line)
        if m:
            kv = dict(KV.findall(line))
            utt = kv.get("utt")
            if cur is not None and (
                cur["freeze"] or cur["stop_asked"] or cur["ended"] or cur["retired"] is not None
                or (utt and cur["utt"] and utt != cur["utt"])
            ):
                close()
            r = bind(kv)
            smp, sr, ch = (int(x) for x in m.groups())
            sec = smp / sr if sr else 0.0
            r["chunks"].append((sec, ch))
            continue
        if "event=" not in line:
            continue
        kv = dict(KV.findall(line))
        ev = kv.get("event")
        if cur is None and ev in EVENT_STARTS:
            r = bind(kv)
        elif cur is None:
            continue
        else:
            r = bind(kv)
        if ev == "speech-env":
            continue
        if ev == "tts-stop" and "worker-break" in line:
            r["worker_break"] = int(kv.get("chunkIdx", "-1"))
        elif ev == "tts-stop" and "reason" in kv:
            r["stop_asked"] = kv["reason"]
        elif ev == "tts-drop":
            r["drops"] += 1
        elif ev == "tts-fail":
            code = kv.get("code") or kv.get("reason") or ""
            if code != "track-unavailable":
                r["synth_failures"] += 1
        elif ev == "tts-drain":
            r["drains"].append(kv.get("result", "unknown"))
        elif ev == "reveal-freeze":
            r["freeze"] = (int(kv.get("chars", "0")), int(kv.get("of", "0")), kv.get("reason", ""))
        elif ev == "tts-retire":
            r["retired"] = int(kv.get("chunks", "0"))
            if "full" in kv:
                r["retire_full"] = kv["full"].lower() == "true"
        elif ev == "reply-end":
            # #240's one end line; a cancel names who asked. The group stays open for the
            # tts-stop and reveal-freeze lines that the same cut writes next.
            r["ended"] = True
            if kv.get("reason") == "done":
                r["natural_complete"] = True
            elif kv.get("reason") == "cancelled":
                cause = kv.get("cause")
                if r["stop_asked"] is None:
                    r["stop_asked"] = cause
    close()
    return [verdict(r) for r in replies]


def verdict(r):
    if _is_user_cut(r["stop_asked"]):
        return "user-cut", f"stop asked: {r['stop_asked']}"
    if r["worker_break"] is not None:
        return "retirement", f"worker broke at chunk {r['worker_break']} with no stop asked for"
    if any(d in ("timeout", "not-playing") for d in r["drains"]):
        return "retirement", "drain result: " + ",".join(
            d for d in r["drains"] if d in ("timeout", "not-playing"))
    if r["freeze"]:
        heard, total, _ = r["freeze"]
        freeze_short = bool(total and heard < total * MIN_FREEZE_RATIO)
        if freeze_short and r["retired"] is not None and r["chunks"] and r["retired"] >= len(r["chunks"]):
            return "retirement", f"froze at {heard} of {total} characters with all {len(r['chunks'])} chunks synthesized"
    total_chars = sum(c for _, c in r["chunks"])
    total_sec = sum(s for s, _ in r["chunks"])
    short_audio = False
    if r["chunks"] and total_chars:
        exp = expected_audio_s(total_chars, r["profile"], r["rate"])
        short_audio = exp > 0 and total_sec < exp * SHORT_AUDIO_RATIO
    if r["drops"] > 0 or (r["retire_full"] is False and r["synth_failures"] == 0 and not short_audio):
        if r["drops"] > 0:
            return "retirement", f"{r['drops']} chunk(s) dropped"
        return "retirement", "tts-retire reported full=false"
    if r["synth_failures"] > 0:
        return "synthesis", f"{r['synth_failures']} synth failure(s)"
    if short_audio:
        exp = expected_audio_s(total_chars, r["profile"], r["rate"])
        return "synthesis", (
            f"{len(r['chunks'])} chunk(s) short for {total_chars} characters "
            f"({total_sec:.2f} s vs {exp:.2f} s expected at {r['profile']} rate {r['rate']:.4g})"
        )
    if r["freeze"]:
        heard, total, _ = r["freeze"]
        if total and heard >= total * MIN_FREEZE_RATIO:
            return "heard-whole", f"froze at {heard} of {total} characters"
    if r["chunks"] and r["retired"] is not None and not r["freeze"]:
        return "heard-whole", f"retired after {r['retired']} chunks, nothing cut"
    if r["natural_complete"] and r["chunks"] and r["retired"] is not None:
        return "heard-whole", f"reply ended done after {r['retired']} chunks"
    missing = [n for n, k in (("reveal-freeze", "freeze"), ("tts-retire", "retired")) if r[k] is None]
    if not r["chunks"]:
        missing.append("chunk lines")
    return "not-enough-log", "missing " + (", ".join(missing) or "evidence")


def main(argv):
    if not argv:
        print(__doc__.strip().splitlines()[0]); return 2
    lines = []
    for p in argv:
        lines += Path(p).read_text(errors="replace").splitlines()
    out = triage(lines)
    for i, (v, why) in enumerate(out, 1):
        print(f"reply {i}: {v} — {why}")
    counts = {}
    for v, _ in out:
        counts[v] = counts.get(v, 0) + 1
    print("summary: " + (", ".join(f"{k}={n}" for k, n in sorted(counts.items())) or "no replies in log"))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
