#!/usr/bin/env python3
"""speech_rms_bench.py — speech-active RMS/gain handoff on the #651 exported chunk schedule.

This is the Python side of the #202/#635 speech-evidence lane:

  * it consumes `testdata/speech/chunk-schedule.json`, which is exported from the Kotlin
    `SpeechChunker`/`TtsProfile` (#651) — it NEVER reimplements the chunker;
  * it computes per-utterance/chunk expected durations with the effective-speed formula
    `max(1.1, chars / (conservative_chars_per_second × effective_speed))`;
  * it measures speech-active RMS and gain from optional rendered PCM/WAV files with the
    same recipe as `SpeechLevel.kt` (20 ms frames, active gate = max(0.003, 0.1 × peak frame),
    gain dB relative to 0.10 nominal speech RMS);
  * numeric values are recorded as evidence, never a hard gate: the accept decision is the
    owner listening pass (D7/D69). With no `--owner-listening` argument the decision is
    `pending-owner-listening`.

Usage:
    python3 scripts/speech_rms_bench.py
    python3 scripts/speech_rms_bench.py --json results/speech/0.11-profile-rms.json
    python3 scripts/speech_rms_bench.py --audio-dir PATH --owner-listening pending
    python3 scripts/speech_rms_bench.py --selftest

Stdlib only, deterministic, no network/device.
"""
from __future__ import annotations

import argparse
import array
import json
import math
import sys
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCHEDULE = ROOT / "testdata" / "speech" / "chunk-schedule.json"
SCHEDULE_REL = "testdata/speech/chunk-schedule.json"
RESULTS_JSON = ROOT / "results" / "speech" / "0.11-profile-rms.json"
RESULTS_MD = ROOT / "results" / "speech" / "0.11-profile-rms.md"

FRAME_MS = 20
ABSOLUTE_FLOOR = 0.003
RELATIVE_GATE = 0.1
TARGET_SPEECH_RMS = 0.10
CLIP_LEVEL = 0.999
FLOOR_DB = -120.0
FRAGMENT_FLOOR_S = 1.1


def speech_active_measure(samples: list[float], sample_rate: int) -> dict:
    """Speech-active RMS/gain, matching SpeechLevel.measure() in Kotlin."""
    if not samples or sample_rate <= 0:
        return {
            "sample_rate": sample_rate, "samples": len(samples), "duration_s": 0.0,
            "frames": 0, "active_frames": 0, "active_s": 0.0, "active_fraction": 0.0,
            "active_samples": 0, "speech_active_rms": 0.0, "peak_abs": 0.0,
            "peak_dbfs": FLOOR_DB, "gain_db": FLOOR_DB, "clipping_fraction": 0.0,
        }
    frame_samples = max(1, sample_rate * FRAME_MS // 1000)
    frames = (len(samples) + frame_samples - 1) // frame_samples
    frame_rms: list[float] = []
    peak = 0.0
    clipped = 0
    for f in range(frames):
        lo = f * frame_samples
        hi = min(len(samples), lo + frame_samples)
        s = 0.0
        for v in samples[lo:hi]:
            s += v * v
            a = abs(v)
            if a > peak:
                peak = a
            if a >= CLIP_LEVEL:
                clipped += 1
        n = max(1, hi - lo)
        frame_rms.append(math.sqrt(s / n))
    peak_frame = max(frame_rms) if frame_rms else 0.0
    gate = max(ABSOLUTE_FLOOR, peak_frame * RELATIVE_GATE)
    active_frames = 0
    active_sq = 0.0
    active_n = 0
    for f, rms in enumerate(frame_rms):
        if rms >= gate and rms > 0.0:
            active_frames += 1
            lo = f * frame_samples
            hi = min(len(samples), lo + frame_samples)
            for v in samples[lo:hi]:
                active_sq += v * v
                active_n += 1
    active_rms = math.sqrt(active_sq / active_n) if active_n else 0.0

    def db(x: float) -> float:
        return 20.0 * math.log10(x) if x > 0.0 else FLOOR_DB

    return {
        "sample_rate": sample_rate,
        "samples": len(samples),
        "duration_s": round(len(samples) / sample_rate, 4),
        "frames": frames,
        "active_frames": active_frames,
        "active_s": round(active_n / sample_rate, 4),
        "active_fraction": round(active_n / len(samples), 4),
        "active_samples": active_n,
        "speech_active_rms": round(active_rms, 6),
        "peak_abs": round(peak, 6),
        "peak_dbfs": round(db(peak), 3),
        "gain_db": round(db(active_rms / TARGET_SPEECH_RMS), 3),
        "clipping_fraction": round(clipped / len(samples), 6),
    }


def read_audio(path: Path, sample_rate: int = 44100) -> tuple[list[float], int]:
    """Read a mono WAV (16/32-bit PCM) or raw little-endian float32 `.f32` file.

    `.pcm` conventionally means signed 16-bit PCM, so it is rejected rather than measured as
    float32 garbage; render raw float audio as `.f32`.
    """
    suffix = path.suffix.lower()
    if suffix == ".wav":
        with wave.open(str(path), "rb") as w:
            ch = w.getnchannels()
            sw = w.getsampwidth()
            sr = w.getframerate()
            raw = w.readframes(w.getnframes())
        if sw == 2:
            vals = array.array("h")
            vals.frombytes(raw)
            if sys.byteorder == "big":
                vals.byteswap()
            scale = 32768.0
        elif sw == 4:
            vals = array.array("i")
            vals.frombytes(raw)
            if sys.byteorder == "big":
                vals.byteswap()
            scale = 2147483648.0
        else:
            raise ValueError(f"unsupported WAV sample width {sw} in {path}")
        floats = [float(v) / scale for v in vals]
        if ch > 1:
            floats = [
                sum(floats[i:i + ch]) / ch
                for i in range(0, len(floats) - ch + 1, ch)
            ]
        return floats, sr
    if suffix == ".f32":
        vals = array.array("f")
        vals.frombytes(path.read_bytes())
        if sys.byteorder == "big":
            vals.byteswap()
        return [float(v) for v in vals], sample_rate
    raise ValueError(f"unsupported audio file {path.name}; use .wav or .f32 (raw float32)")


def expected_audio_s(chars: int, cps: float, speed: float) -> float:
    if chars <= 0 or cps <= 0 or speed <= 0:
        return 0.0
    return max(FRAGMENT_FLOOR_S, chars / (cps * speed))


def load_schedule(path: Path = SCHEDULE) -> dict:
    data = json.loads(path.read_text(encoding="utf-8"))
    if "profile" not in data or "utterances" not in data:
        raise ValueError("schedule has no profile/utterances")
    for u in data["utterances"]:
        if not isinstance(u.get("chunks"), list):
            raise ValueError(f"utterance {u.get('id')} has no exported chunks list")
    return data


def _measure_files(files: list[Path], sample_rate: int) -> dict:
    measured = []
    active_sq = 0.0
    active_n = 0
    total_samples = 0
    sr0 = sample_rate
    for p in files:
        samples, sr = read_audio(p, sample_rate)
        sr0 = sr
        m = speech_active_measure(samples, sr)
        m["file"] = p.name
        measured.append(m)
        total_samples += m["samples"]
        # Re-weight the aggregate by active samples; gain recomputed from active RMS below.
        active_sq += (m["speech_active_rms"] ** 2) * m["active_samples"]
        active_n += m["active_samples"]
    active_rms = math.sqrt(active_sq / active_n) if active_n else 0.0
    gain = 20.0 * math.log10(active_rms / TARGET_SPEECH_RMS) if active_rms > 0 else FLOOR_DB
    return {
        "files": measured,
        "duration_s": round(total_samples / sr0, 4) if sr0 > 0 else 0.0,
        "speech_active_rms": round(active_rms, 6),
        "gain_db": round(gain, 3),
    }


def analyze(schedule: dict, audio_dir: Path | None = None,
            effective_speed: float | None = None, sample_rate: int = 44100) -> dict:
    profile = schedule["profile"]
    speed = effective_speed if effective_speed is not None else float(
        profile.get("worstEffectiveSpeed", 0.56672))
    en_cps = float(profile.get("measuredCharsPerSecond", 12.0))
    multi_cps = float(profile.get("multilingualCharsPerSecond", 9.6))
    per_utterance = []
    all_chunks: list[str] = []
    total_worst = 0.0
    total_default = 0.0
    audio_measured = 0
    audio_missing = 0
    for u in schedule["utterances"]:
        lang = u.get("language", "en")
        cps = en_cps if lang == "en" else multi_cps
        chunks = list(u["chunks"])
        all_chunks.extend(chunks)
        chunk_rows = []
        u_worst = 0.0
        u_default = 0.0
        for i, chunk in enumerate(chunks):
            chars = len(chunk)
            worst_s = expected_audio_s(chars, cps, speed)
            default_s = expected_audio_s(chars, cps, 1.0)
            u_worst += worst_s
            u_default += default_s
            chunk_rows.append({
                "index": i,
                "chars": chars,
                "expected_worst_s": round(worst_s, 3),
                "expected_default_s": round(default_s, 3),
            })
        row = {
            "id": u.get("id", f"utterance-{len(per_utterance) + 1}"),
            "language": lang,
            "utterance_chars": sum(len(c) for c in chunks),
            "chunk_count": len(chunks),
            "chunks": chunk_rows,
            "expected_worst_s": round(u_worst, 3),
            "expected_default_s": round(u_default, 3),
            "audio": None,
        }
        if audio_dir is not None:
            whole = audio_dir / f"{row['id']}.wav"
            f32 = audio_dir / f"{row['id']}.f32"
            files: list[Path] = []
            if whole.is_file():
                files = [whole]
            elif f32.is_file():
                files = [f32]
            else:
                for i in range(len(chunks)):
                    for ext in (".wav", ".f32"):
                        p = audio_dir / f"{row['id']}__{i}{ext}"
                        if p.is_file():
                            files.append(p)
                            break
            if files:
                m = _measure_files(files, sample_rate)
                m["status"] = "measured"
                row["audio"] = m
                audio_measured += 1
            else:
                row["audio"] = {"status": "missing-device-audio"}
                audio_missing += 1
        else:
            row["audio"] = {"status": "missing-device-audio"}
            audio_missing += 1
        per_utterance.append(row)
        total_worst += u_worst
        total_default += u_default
    return {
        "schema": 1,
        "title": "0.11 speech profile RMS/gain handoff (#202/#635)",
        "schedule_source": SCHEDULE_REL,
        "schedule_source_note": "chunks exported by SpeechChunker.chunkAll (Kotlin #651); no Python chunker",
        "schedule_fixture": schedule.get("fixture", "unknown"),
        "profile": {k: profile.get(k) for k in (
            "id", "provider", "chunked", "wholeUtterance", "measuredCharsPerSecond",
            "multilingualCharsPerSecond", "firstChunkTarget", "minChunkChars",
            "maxChunkChars", "growth", "silenceScale", "audioTrackSeconds",
            "minHeadroomRatio", "worstEffectiveSpeed", "fragmentFloorSeconds",
        )},
        "formula": {
            "expected_audio_s": "max(1.1, chars / (conservative_chars_per_second * effective_speed))",
            "effective_speed": speed,
            "default_speed": 1.0,
            "speech_active_rms": "RMS over 20 ms frames >= max(0.003, 0.1 * peak frame RMS)",
            "gain_db": "20 * log10(speech_active_rms / 0.10)",
            "numeric_is_gate": False,
        },
        "numeric_results": {
            "utterances": len(per_utterance),
            "chunks": len(all_chunks),
            "min_chunk_chars": min((len(c) for c in all_chunks), default=0),
            "max_chunk_chars": max((len(c) for c in all_chunks), default=0),
            "total_expected_worst_s": round(total_worst, 3),
            "total_expected_default_s": round(total_default, 3),
            "audio_measured_utterances": audio_measured,
            "audio_missing_utterances": audio_missing,
            "per_utterance": per_utterance,
        },
        "missing_device_checks": [
            "no phone speech render in this worktree: speech-active RMS/gain not measured",
            "S24 #635 chunk-cap pacing / loudness report needs reporter device evidence",
            "Piper measurement and acceptance are owned by the piper-restore lane (#653)",
        ],
        "acceptance": {
            "decision": "pending-owner-listening",
            "decided_by": "pending",
            "numeric_is_gate": False,
            "owner_listening_required": True,
            "note": "D7/D69: numeric values are evidence; owner listening is the acceptance",
        },
    }


def render_markdown(result: dict) -> str:
    nr = result["numeric_results"]
    prof = result["profile"]
    lines = [
        "# Speech evidence RMS/gain handoff — #202 / #635",
        "",
        f"Schedule: `{result['schedule_source']}` ({result['schedule_source_note']}).",
        f"Profile: **{prof.get('id')}** — conservative rates {prof.get('measuredCharsPerSecond')} en / "
        f"{prof.get('multilingualCharsPerSecond')} fr-es; worst effective speed "
        f"{result['formula']['effective_speed']:.5f}.",
        "",
        "## Numeric results (evidence, not a gate)",
        "",
        f"- Utterances: **{nr['utterances']}**, chunks: **{nr['chunks']}**, "
        f"chunk chars: **{nr['min_chunk_chars']}–{nr['max_chunk_chars']}**",
        f"- Expected total audio at worst speed: **{nr['total_expected_worst_s']:.2f} s**; "
        f"default speed: **{nr['total_expected_default_s']:.2f} s**",
        f"- Audio measurements: {nr['audio_measured_utterances']} measured, "
        f"{nr['audio_missing_utterances']} missing-device-audio",
        "",
        "| Utterance | Lang | Chars | Chunks | Expected worst s | Expected default s | Audio |",
        "|---|---|---:|---:|---:|---:|---|",
    ]
    for u in nr["per_utterance"]:
        a = u["audio"] or {}
        audio = (f"{a.get('speech_active_rms')} RMS / {a.get('gain_db')} dB"
                 if a.get("status") == "measured" else "missing-device-audio")
        lines.append(
            f"| {u['id']} | {u['language']} | {u['utterance_chars']} | {u['chunk_count']} | "
            f"{u['expected_worst_s']:.2f} | {u['expected_default_s']:.2f} | {audio} |"
        )
    lines += [
        "",
        "## Missing device checks",
        "",
    ]
    for m in result["missing_device_checks"]:
        lines.append(f"- {m}")
    acc = result["acceptance"]
    lines += [
        "",
        "## Acceptance",
        "",
        f"- Decision: **{acc['decision']}** ({acc['note']}).",
        "",
    ]
    return "\n".join(lines)


def selftest() -> int:
    # Speech-active RMS ignores leading/trailing silence and measures the voiced part.
    sr = 1000
    voiced = [0.1 * math.sin(2 * math.pi * 100 * i / sr) for i in range(200)]
    clip = [0.0] * 1000 + voiced + [0.0] * 1000
    m = speech_active_measure(clip, sr)
    assert m["active_samples"] > 0
    assert abs(m["speech_active_rms"] - 0.1 / math.sqrt(2)) < 0.01, m
    expected_gain = 20.0 * math.log10((0.1 / math.sqrt(2)) / TARGET_SPEECH_RMS)
    assert abs(m["gain_db"] - expected_gain) < 0.1, m
    quiet = speech_active_measure([v * 0.05 for v in voiced], sr)
    assert quiet["gain_db"] < m["gain_db"] - 20, (quiet, m)
    silent = speech_active_measure([0.0] * 500, sr)
    assert silent["speech_active_rms"] == 0.0 and silent["gain_db"] == FLOOR_DB
    # Expected duration uses the fragment floor and effective speed.
    assert expected_audio_s(3, 12.0, 2.0) == 1.1
    assert abs(expected_audio_s(60, 9.6, 0.56672) - 11.03) < 0.02
    # Schedule handoff: chunks come from the export, no Python chunking.
    sched = load_schedule(SCHEDULE)
    assert sched["profile"]["id"] == "supertonic"
    assert sched["utterances"] and all(u["chunks"] for u in sched["utterances"])
    result = analyze(sched)
    assert result["numeric_results"]["chunks"] == sum(len(u["chunks"]) for u in sched["utterances"])
    assert result["acceptance"]["decision"] == "pending-owner-listening"
    assert result["acceptance"]["numeric_is_gate"] is False
    assert "Speech evidence" in render_markdown(result)
    print("speech-rms-bench self-test: OK")
    return 0


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="speech-active RMS/gain bench handoff (#202/#635)")
    ap.add_argument("--schedule", default=str(SCHEDULE), help="exported #651 chunk schedule JSON")
    ap.add_argument("--audio-dir", help="optional dir with <id>.wav or <id>__<chunk>.wav/f32")
    ap.add_argument("--sample-rate", type=int, default=44100, help="rate for raw .f32 files")
    ap.add_argument("--effective-speed", type=float, default=None,
                    help="override the schedule's worst effective speed")
    ap.add_argument("--json", metavar="PATH", help="write result JSON to PATH (- for stdout)")
    ap.add_argument("--report", metavar="PATH", help="write Markdown report to PATH (- for stdout)")
    ap.add_argument("--owner-listening", choices=["pending", "accept", "reject"], default="pending",
                    help="owner listening pass decision; numeric values never decide it")
    ap.add_argument("--owner-note", default="", help="optional owner listening note")
    ap.add_argument("--check", action="store_true",
                    help="verify results/speech/0.11-profile-rms.{json,md} match current output")
    ap.add_argument("--selftest", action="store_true")
    args = ap.parse_args(argv)
    if args.selftest:
        return selftest()
    schedule = load_schedule(Path(args.schedule))
    result = analyze(
        schedule,
        audio_dir=Path(args.audio_dir) if args.audio_dir else None,
        effective_speed=args.effective_speed,
        sample_rate=args.sample_rate,
    )
    if args.check:
        expected_json = json.dumps(result, indent=2) + "\n"
        expected_md = render_markdown(result)
        mismatches = []
        for path, expected in ((RESULTS_JSON, expected_json), (RESULTS_MD, expected_md)):
            actual = path.read_text(encoding="utf-8") if path.is_file() else None
            if actual != expected:
                mismatches.append(path.relative_to(ROOT).as_posix())
        if mismatches:
            print("speech-rms-bench --check: DRIFT in " + ", ".join(mismatches), file=sys.stderr)
            return 1
        print("speech-rms-bench --check: OK (checked-in RMS results match current bench output)")
        return 0
    result["acceptance"]["decision"] = {
        "pending": "pending-owner-listening",
        "accept": "accepted-by-owner-listening",
        "reject": "rejected-by-owner-listening",
    }[args.owner_listening]
    result["acceptance"]["decided_by"] = (
        "owner-listening" if args.owner_listening != "pending" else "pending")
    if args.owner_note:
        result["acceptance"]["note"] = args.owner_note
    if args.json:
        text = json.dumps(result, indent=2) + "\n"
        if args.json == "-":
            sys.stdout.write(text)
        else:
            Path(args.json).parent.mkdir(parents=True, exist_ok=True)
            Path(args.json).write_text(text, encoding="utf-8")
    if args.report:
        md = render_markdown(result)
        if args.report == "-":
            sys.stdout.write(md)
        else:
            Path(args.report).parent.mkdir(parents=True, exist_ok=True)
            Path(args.report).write_text(md, encoding="utf-8")
    if not args.json and not args.report:
        sys.stdout.write(render_markdown(result))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
