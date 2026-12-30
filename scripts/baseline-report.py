#!/usr/bin/env python3
"""baseline-report.py — the per-release performance baseline from a call log (#209).

Reads one or more exported logs (Settings -> Share full log, or logcat) and prints the
baseline table the issue asks for, from the app's own event lines:

  event=turn ... stt=MS firstByte=MS firstText=MS firstAudio=MS fullReply=MS outcome=O
               firstText and firstAudio are both anchored at the turn's start, so
               firstAudio - firstText is the app-owned interval: first reply token seen
               -> first audible sample. That is the split documented in docs/PLAN-MVP.md
               §2 — the app owns the first sound, the mind owns the first token.
               gapP95=MS is the per-turn p95 gap between consecutive reply speech
               segments (SherpaTts segments only: a turn spoken by the fallback/system
               voice reports segs=0 and gapP95=- even though speech played); it is
               aggregated into the app_gap block (absent stays absent).
  event=lat label=cold metric=first-frame ms=MS (ColdFrame: the app's own cold start)
  event=er-soul ... ms=MS                      (a Presence render)
  event=res rssMb=… availMb=… thermal=…         (ResourceProbe, every 10 s of a call)
  event=res-summary peakRssMb=… minAvailMb=… thermalStart=… thermalEnd=… ms=…
  <leg> loaded: … loadMs=… warmMs=…             (a model warmed)
  event=turn-dropped / event=stream-turn-failed (a dropped turn)

  python3 scripts/baseline-report.py log.txt [log2.txt …]
  python3 scripts/baseline-report.py --json log.txt
  python3 scripts/baseline-report.py --json --label 0.9.1.4-gateoff log.txt

A row the log cannot fill says "not in log" — the point is drift between cuts, so an
absent number is reported as absent, never estimated.

`--label` names the run in the JSON (`"label"`), so the row a cut is judged against says
which build and which configuration produced it. Without a label the first file's name is
used; the JSON cannot invent a build it was not told.
"""
import json
import re
import sys
from pathlib import Path

KV = re.compile(r"(\w+)=([^\s]+)")
# event=turn outcomes that are failures (the skill's "cut outcomes" minus the user's own cuts:
# a barge-in, a hush or a hang-up is the caller deciding, not the build failing).
FAILED = {"reply-error", "stream-lost", "empty-reply"}


def pct(xs, p):
    if not xs:
        return None
    s = sorted(xs)
    return s[int((len(s) - 1) * p)]


def num(v):
    try:
        return int(v)
    except (TypeError, ValueError):
        return None


def parse(lines):
    turns = {k: [] for k in ("stt", "firstByte", "firstText", "firstAudio", "fullReply")}
    renders, rss, avail, thermal, warm, summaries, cold = [], [], [], [], {}, [], []
    app_first, brain_first, app_gap = [], [], []
    dropped = failed = total_turns = 0
    for line in lines:
        if "event=turn " in line:
            kv = dict(KV.findall(line))
            total_turns += 1
            for k in turns:
                n = num(kv.get(k))
                if n is not None:
                    turns[k].append(n)
            # App-owned: first reply token -> first audible sample. Brain-owned: request ->
            # first token. Kept apart because the second is the server's and must never gate.
            ft, fa = num(kv.get("firstText")), num(kv.get("firstAudio"))
            if ft is not None:
                brain_first.append(ft)
            if ft is not None and fa is not None and fa >= ft:
                app_first.append(fa - ft)
            # G0.2 app-gap: p95 of gaps between consecutive speech segments in the reply.
            # A missing or "-" field is not measured, never a zero.
            gap = num(kv.get("gapP95"))
            if gap is not None and gap >= 0:
                app_gap.append(gap)
            if kv.get("outcome") in FAILED:
                failed += 1
        elif "event=lat " in line:
            # ColdFrame's own row: the app measuring itself, not `am start -W`'s clock.
            kv = dict(KV.findall(line))
            n = num(kv.get("ms"))
            if kv.get("label") == "cold" and kv.get("metric") == "first-frame" and n is not None:
                cold.append(n)
        elif "event=turn-dropped" in line or "event=stream-turn-failed" in line:
            dropped += 1
        elif "event=er-soul " in line:
            n = num(dict(KV.findall(line)).get("ms"))
            if n is not None:
                renders.append(n)
        elif "event=res-summary" in line:
            summaries.append(dict(KV.findall(line)))
        elif "event=res " in line:
            kv = dict(KV.findall(line))
            if num(kv.get("rssMb")) is not None and num(kv["rssMb"]) >= 0:
                rss.append(num(kv["rssMb"]))
            if num(kv.get("availMb")) is not None and num(kv["availMb"]) >= 0:
                avail.append(num(kv["availMb"]))
            if kv.get("thermal"):
                thermal.append(kv["thermal"])
        elif " loaded: " in line:
            leg = line.split(" loaded: ")[0].split()[-1]
            kv = dict(KV.findall(line))
            warm[leg] = {k: num(kv[k]) for k in ("loadMs", "warmMs") if k in kv}
    return {
        "turns": total_turns,
        "cold_start": {"p50": pct(cold, 0.5), "p95": pct(cold, 0.95), "n": len(cold)},
        "app_first_sound": {"p50": pct(app_first, 0.5), "p95": pct(app_first, 0.95), "n": len(app_first)},
        "app_gap": {"p50": pct(app_gap, 0.5), "p95": pct(app_gap, 0.95), "n": len(app_gap)},
        "brain_first_token": {"p50": pct(brain_first, 0.5), "p95": pct(brain_first, 0.95), "n": len(brain_first)},
        "latency": {k: {"p50": pct(v, 0.5), "p95": pct(v, 0.95), "n": len(v)} for k, v in turns.items()},
        "presence_render": {"p50": pct(renders, 0.5), "p95": pct(renders, 0.95), "n": len(renders)},
        "peak_rss_mb": max(rss) if rss else None,
        "min_avail_mb": min(avail) if avail else None,
        "thermal_start": thermal[0] if thermal else None,
        "thermal_end": thermal[-1] if thermal else None,
        "calls": len(summaries),
        "warm": warm,
        "dropped_turns": dropped,
        "failed_turns": failed,
    }


def table(r):
    def f(v, unit=" ms"):
        return "not in log" if v is None else f"{v}{unit}"
    rows = ["| Measure | Value |", "|---|---|"]
    c = r.get("cold_start") or {"p50": None, "p95": None, "n": 0}
    rows.append(f"| cold start → first frame p50 / p95 (n={c['n']}) | {f(c['p50'])} / {f(c['p95'])} |")
    for leg, w in sorted(r["warm"].items()):
        rows.append(f"| warm: {leg} | " + (", ".join(f"{k} {v} ms" for k, v in w.items()) or "logged, no time") + " |")
    if not r["warm"]:
        rows.append("| model warm | not in log |")
    for k, label in (("stt", "speech → text"), ("firstByte", "first byte"), ("firstText", "first text"),
                     ("firstAudio", "first audio"), ("fullReply", "full reply")):
        l = r["latency"][k]
        rows.append(f"| {label} p50 / p95 (n={l['n']}) | {f(l['p50'])} / {f(l['p95'])} |")
    a = r.get("app_first_sound") or {"p50": None, "p95": None, "n": 0}
    rows.append(f"| app first sound p50 / p95 (n={a['n']}) | {f(a['p50'])} / {f(a['p95'])} |")
    g = r.get("app_gap") or {"p50": None, "p95": None, "n": 0}
    rows.append(f"| app gap p50 / p95 (n={g['n']}) | {f(g['p50'])} / {f(g['p95'])} |")
    b = r.get("brain_first_token") or {"p50": None, "p95": None, "n": 0}
    rows.append(f"| brain first token p50 / p95 (n={b['n']}) — reported, not gated | {f(b['p50'])} / {f(b['p95'])} |")
    p = r["presence_render"]
    rows.append(f"| presence render p50 / p95 (n={p['n']}) | {f(p['p50'])} / {f(p['p95'])} |")
    rows.append(f"| peak RSS | {f(r['peak_rss_mb'], ' MB')} |")
    rows.append(f"| lowest MemAvailable | {f(r['min_avail_mb'], ' MB')} |")
    rows.append(f"| thermal start → end | {r['thermal_start'] or 'not in log'} → {r['thermal_end'] or 'not in log'} |")
    rows.append(f"| turns / dropped / failed | {r['turns']} / {r['dropped_turns']} / {r['failed_turns']} |")
    return "\n".join(rows)


def main(argv):
    as_json = "--json" in argv
    label, paths, it = "", [], iter(argv)
    for a in it:
        if a == "--label":
            label = next(it, "")
        elif a.startswith("--label="):
            label = a.split("=", 1)[1]
        elif a.startswith("--"):
            continue
        else:
            paths.append(a)
    if not paths:
        print(__doc__.strip().splitlines()[0]); return 2
    lines = []
    for p in paths:
        lines += Path(p).read_text(errors="replace").splitlines()
    r = parse(lines)
    # Which run this is, so a row carried into a cut document cannot be read as another
    # build's. A name is provenance; an unnamed row is a number with no build behind it.
    r["label"] = label or Path(paths[0]).name
    r["sources"] = [str(p) for p in paths]
    print(json.dumps(r, indent=2) if as_json else table(r))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
