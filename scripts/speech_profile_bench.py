#!/usr/bin/env python3
"""speech_profile_bench.py — 0.11 speech-profile baseline (#651 Lane 0).

This is a checked-in measurement/model harness, not a product-code change.  It
turns the facts the repo already has (or explicitly declares when it has none)
into the arithmetic Lane 1 must keep inside the playback track:

  * the chunk schedule: first chunk target, max chunk, growth;
  * chars/sec per provider and language, measured where checked in and
    declared conservative bounds where not;
  * the effective speed matrix Delivery register x mood x user speech_rate;
  * the predicted worst-case audio duration of a chunk;
  * the required AudioTrack headroom (the live track is 4 s).

No device or model is needed.  The only measured speech-rate input is the
checked-in `results/tts-fidelity/sweep-v3.json` (English, one piece), plus the
device range recorded in `StreamTextChunker.kt`'s comment.  French and Spanish
have no checked-in render measurement here, so their rates are *declared
conservative bounds* (80 % of the provider's English lower bound), labelled
that way everywhere.  A bound is not a measurement.

Usage:
    python3 scripts/speech_profile_bench.py              # Markdown summary
    python3 scripts/speech_profile_bench.py --json PATH  # machine-readable report
    python3 scripts/speech_profile_bench.py --report PATH  # Markdown report hook
    python3 scripts/speech_profile_bench.py --selftest
    python3 scripts/speech_profile_bench.py --check       # verify the shipped TtsProfile

Stdlib only, deterministic, no network.
"""
from __future__ import annotations

import argparse
import json
import math
import re
import sys
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SWEEP_PATH = ROOT / "results" / "tts-fidelity" / "sweep-v3.json"
SWEEP_REL = "results/tts-fidelity/sweep-v3.json"

# Live playback facts (read from the code and documented in the baseline).
TRACK_BUFFER_S = 4.0                    # SherpaTts.STREAM_BUFFER_SECS
HEADROOM_TARGET_RATIO = 1.5             # SherpaTts: "~1.5-2x headroom"
FRAGMENT_FLOOR_S = 1.1                  # StreamTextChunker.kt: measured 3-5 char floor
DEVICE_SUPERTONIC_LOWER_CPS = 12.0      # StreamTextChunker.kt: device 12-16 chars/s
LANGUAGE_BOUND_FACTOR = 0.80            # declared, not measured: fr/es safety factor
DEVICE_SWEEP_SOURCE = (
    "android/app/src/main/java/com/hermesvox/StreamTextChunker.kt: "
    "device measurement 12-16 chars/s (11 real chunks, mean 14.2)"
)
TTS_PROFILE_REL = "android/app/src/main/java/com/hermesvox/TtsProfile.kt"
# The shipped WarmTts Deep register is 0.88 (stricter than the baseline's modeled 0.9).
SHIPPED_DELIVERY_DEEP_FACTOR = 0.88
SHIPPED_TENSE_MOOD_FACTOR = 0.92
SHIPPED_MIN_SPEECH_RATE = 0.7
SHIPPED_HEADROOM_TARGET = 1.5
SHIPPED_FRAGMENT_FLOOR_S = 1.1
SHIPPED_SUPERTONIC_FIELDS = {
    "measuredCharsPerSecond": 12.0,
    "multilingualCharsPerSecond": 9.6,
    "firstChunkTarget": 24,
    "minChunkChars": 12,
    "maxChunkChars": 60,
    "growth": 3.0,
    "silenceScale": 0.2,
    "leadTrimMs": 20,
    "tailTrimMs": 30,
    "seamGapMs": 30,
    "audioTrackSeconds": 17.0,
}

# #388 context from BRIEF.md: user speech_rate 0.7-2.0 in 0.1 steps, Delivery
# presets Bright 1.0 / Deep 0.9.  Natural is the neutral 1.0.  The current
# 0.10 WarmTts voiceRegister (1.12/0.88) is intentionally not changed here.
SPEECH_RATE_TENTHS = tuple(range(7, 21))          # 0.7 .. 2.0
DELIVERY_REGISTERS = (
    ("natural", 1.0),
    ("bright", 1.0),
    ("deep", 0.9),
)
MOODS = (
    ("CALM", 0.94),      # VoiceMood.kt
    ("WARM", 1.0),
    ("LIVELY", 1.06),
    ("TENSE", 0.92),
)


@dataclass(frozen=True)
class ChunkSchedule:
    name: str
    first_chunk_target: int
    min_chunk: int
    max_chunk: int
    growth: float
    source: str


SCHEDULES = (
    ChunkSchedule(
        "live-0.10-flat",
        first_chunk_target=12,
        min_chunk=12,
        max_chunk=30,
        growth=1.0,
        source=(
            "StreamTextChunker.kt: MIN_CHUNK_CHARS=12, CHUNK_CAP_CHARS=30; "
            "flat cap (no shaped growth); first value is the earliest seam, "
            "worst-case uses max_chunk=30"
        ),
    ),
    ChunkSchedule(
        "0.11-shaped-30",
        first_chunk_target=20,
        min_chunk=0,
        max_chunk=30,
        growth=3.0,
        source=(
            "PLAN-MVP.md section 5 / REVIEW-KYLLENE.md 2c: first piece ~20 chars, "
            "grow 3x to max 30 (modeled candidate, not shipped)"
        ),
    ),
    ChunkSchedule(
        "0.11-shaped-45",
        first_chunk_target=20,
        min_chunk=0,
        max_chunk=45,
        growth=3.0,
        source=(
            "PLAN-MVP.md section 5 / REVIEW-KYLLENE.md 2c + D48 45-char ceiling "
            "at default Supertonic (modeled candidate, not shipped)"
        ),
    ),
)

PROVIDER_DISPLAY = {
    "supertonic": "Supertonic 3",
    "piper": "Piper",
}
PROVIDER_LANGUAGES = {
    "supertonic": ("en", "fr", "es"),
    "piper": ("en", "fr", "es"),
}
# Voice availability: Supertonic 3 is multilingual (fr/es supported); the
# catalogue ships Piper en-US and fr-FR voices, but no Spanish Piper voice.
LANGUAGE_VOICE_AVAILABLE = {
    ("supertonic", "en"): True,
    ("supertonic", "fr"): True,
    ("supertonic", "es"): True,
    ("piper", "en"): True,
    ("piper", "fr"): True,
    ("piper", "es"): False,
}


def load_sweep_rates(path: Path = SWEEP_PATH) -> dict:
    """Compute measured English aggregate/point and worst-sentence rates.

    `seconds` in sweep-v3.json is the rendered audio duration; text length over
    summed seconds is the effective chars/s for the ten 1-piece sentences.
    """
    data = json.loads(path.read_text(encoding="utf-8"))
    out: dict[str, dict] = {}
    for voice in ("supertonic", "control-vits"):
        rows = [r for r in data.get("rows", [])
                if r.get("voice") == voice and r.get("way") == "1piece"
                and "error" not in r and float(r.get("seconds", 0)) > 0]
        if not rows:
            raise ValueError(f"no {voice} 1piece rows in {path}")
        chars = sum(len(r["sentence"]) for r in rows)
        seconds = sum(float(r["seconds"]) for r in rows)
        per_sentence = [len(r["sentence"]) / float(r["seconds"]) for r in rows]
        out[voice] = {
            "sentences": len(rows),
            "chars": chars,
            "seconds": round(seconds, 4),
            "point_cps": chars / seconds,
            "min_sentence_cps": min(per_sentence),
            "max_sentence_cps": max(per_sentence),
            "source": (
                f"{SWEEP_REL} ({voice}, way=1piece, {len(rows)} sentences, "
                f"{chars} chars / {seconds:.2f} s)"
            ),
        }
    return out


def effective_speeds() -> list[dict]:
    """The full Delivery x mood x user speech_rate matrix (168 combinations)."""
    out = []
    for delivery, d_factor in DELIVERY_REGISTERS:
        for mood, m_factor in MOODS:
            for tenths in SPEECH_RATE_TENTHS:
                rate = tenths / 10.0
                out.append({
                    "delivery": delivery,
                    "mood": mood,
                    "speech_rate": rate,
                    "multiplier": round(d_factor * m_factor * rate, 6),
                })
    return out


def worst_and_fastest(speeds: list[dict]) -> tuple[dict, dict]:
    worst = min(speeds, key=lambda r: r["multiplier"])
    fastest = max(speeds, key=lambda r: r["multiplier"])
    return worst, fastest


def schedule_lengths(total_chars: int, schedule: ChunkSchedule) -> list[int]:
    """Model a reply's chunk targets under first/max/growth arithmetic.

    The model is deliberately simple: first chunk = first_chunk_target (clamped
    to max and to the remaining text), then each target grows by `growth` and is
    clamped to `max_chunk`.  It models the schedule envelope, not punctuation.
    """
    if total_chars <= 0:
        return []
    remaining = int(total_chars)
    first = max(1, min(schedule.first_chunk_target, schedule.max_chunk, remaining))
    out = [first]
    remaining -= first
    target = float(first)
    while remaining > 0:
        nxt = max(1, int(round(target * schedule.growth)))
        target = min(schedule.max_chunk, nxt)
        take = min(int(target), remaining)
        out.append(take)
        remaining -= take
    return out


def predicted_audio_s(chars: int, cps: float, speed_multiplier: float,
                      use_fragment_floor: bool = True) -> float:
    """Worst-case audio duration for `chars` at a chars/s rate and speed."""
    if chars <= 0 or cps <= 0 or speed_multiplier <= 0:
        raise ValueError("chars, cps and speed_multiplier must be positive")
    raw = chars / (cps * speed_multiplier)
    return max(FRAGMENT_FLOOR_S, raw) if use_fragment_floor else raw


def headroom(duration_s: float, track_s: float = TRACK_BUFFER_S) -> dict:
    """Track headroom facts for one worst-case audio duration."""
    if duration_s <= 0:
        raise ValueError("duration must be positive")
    ratio = track_s / duration_s
    return {
        "track_buffer_s": track_s,
        "headroom_s": track_s - duration_s,
        "headroom_ratio": ratio,
        "required_track_for_1_5x_s": duration_s * HEADROOM_TARGET_RATIO,
        "fits_track": duration_s <= track_s,
        "meets_1_5x_headroom": ratio >= HEADROOM_TARGET_RATIO,
    }


def build_rates(sweep: dict) -> list[dict]:
    """Provider x language rate table with explicit measured/unavailable status."""
    rows: list[dict] = []
    supertonic_en_point = sweep["supertonic"]["point_cps"]
    piper_en_point = sweep["control-vits"]["point_cps"]
    supertonic_en_bound = DEVICE_SUPERTONIC_LOWER_CPS
    piper_en_bound = sweep["control-vits"]["min_sentence_cps"]

    for provider in ("supertonic", "piper"):
        for lang in PROVIDER_LANGUAGES[provider]:
            voice_available = LANGUAGE_VOICE_AVAILABLE[(provider, lang)]
            if lang == "en":
                if provider == "supertonic":
                    rows.append({
                        "provider": provider,
                        "language": lang,
                        "voice_available": voice_available,
                        "measured_cps": round(supertonic_en_point, 4),
                        "conservative_cps": round(supertonic_en_bound, 4),
                        "measurement_status": "measured",
                        "bound_basis": (
                            "device-measured 12-16 chars/s; lower bound 12.0 used for worst-case"
                        ),
                        "source": (
                            f"{sweep['supertonic']['source']}; lower bound: {DEVICE_SWEEP_SOURCE}"
                        ),
                    })
                else:
                    rows.append({
                        "provider": provider,
                        "language": lang,
                        "voice_available": voice_available,
                        "measured_cps": round(piper_en_point, 4),
                        "conservative_cps": round(piper_en_bound, 4),
                        "measurement_status": "measured",
                        "bound_basis": (
                            "slowest measured 1-piece sentence in sweep-v3 (conservative lower bound)"
                        ),
                        "source": f"{sweep['control-vits']['source']}",
                    })
                continue

            if not voice_available:
                rows.append({
                    "provider": provider,
                    "language": lang,
                    "voice_available": False,
                    "measured_cps": None,
                    "conservative_cps": None,
                    "measurement_status": "unavailable",
                    "bound_basis": "unavailable: no shipped Piper Spanish voice and no checked-in measurement",
                    "source": "ModelCatalog.kt (no Spanish Piper row)",
                })
                continue

            en_bound = supertonic_en_bound if provider == "supertonic" else piper_en_bound
            bound = en_bound * LANGUAGE_BOUND_FACTOR
            if provider == "supertonic":
                voice_note = f"Supertonic 3 supports {lang}"
            else:
                voice_note = f"Piper {lang}-FR voices ship" if lang == "fr" else ""
            voice_note = voice_note or f"no shipped Piper {lang} voice"
            rows.append({
                "provider": provider,
                "language": lang,
                "voice_available": voice_available,
                "measured_cps": None,
                "conservative_cps": round(bound, 4),
                "measurement_status": "unavailable-measurement/declared-bound",
                "bound_basis": (
                    f"declared conservative bound: {LANGUAGE_BOUND_FACTOR:.2f} x "
                    f"{provider} English lower bound {en_bound:.2f}; NOT a device measurement"
                ),
                "source": (
                    f"{voice_note}; no checked-in {lang} render measurement in results/ or docs/"
                ),
            })
    return rows


def build_profiles(rates: list[dict], speeds: list[dict]) -> list[dict]:
    """Provider x schedule profile matrix with worst-case duration/headroom."""
    worst, _ = worst_and_fastest(speeds)
    rate_index = {(r["provider"], r["language"]): r for r in rates}
    profiles: list[dict] = []
    for provider in ("supertonic", "piper"):
        for schedule in SCHEDULES:
            lang_rows = []
            for lang in PROVIDER_LANGUAGES[provider]:
                rate = rate_index[(provider, lang)]
                if not rate["voice_available"] or rate["conservative_cps"] is None:
                    lang_rows.append({
                        "language": lang,
                        "status": "unavailable",
                        "reason": rate["bound_basis"],
                    })
                    continue
                cps = rate["conservative_cps"]
                worst_dur = predicted_audio_s(schedule.max_chunk, cps, worst["multiplier"])
                first_dur = predicted_audio_s(
                    schedule.first_chunk_target, cps, worst["multiplier"])
                nominal_dur = predicted_audio_s(schedule.max_chunk, cps, 1.0)
                h = headroom(worst_dur)
                # Largest whole-char chunk that still fits the 4 s track, and
                # the largest that keeps the 1.5x headroom target, at worst speed.
                eff_cps = cps * worst["multiplier"]
                cap_fit = max(1, int(math.floor(eff_cps * TRACK_BUFFER_S)))
                cap_1_5x = max(
                    1,
                    int(math.floor(eff_cps * TRACK_BUFFER_S / HEADROOM_TARGET_RATIO)),
                )
                lang_rows.append({
                    "language": lang,
                    "status": "modeled",
                    "rate_status": rate["measurement_status"],
                    "conservative_cps": cps,
                    "worst_effective_speed": worst["multiplier"],
                    "worst_duration_s": round(worst_dur, 3),
                    "first_target_worst_duration_s": round(first_dur, 3),
                    "nominal_max_chunk_duration_s": round(nominal_dur, 3),
                    **{k: (round(v, 3) if isinstance(v, float) else v)
                       for k, v in h.items()},
                    "max_chunk_that_fits_track_at_worst": cap_fit,
                    "max_chunk_keeping_1_5x_at_worst": cap_1_5x,
                })
            profiles.append({
                "profile": f"{provider}/{schedule.name}",
                "provider": provider,
                "provider_display": PROVIDER_DISPLAY[provider],
                "schedule": {
                    "name": schedule.name,
                    "first_chunk_target": schedule.first_chunk_target,
                    "min_chunk": schedule.min_chunk,
                    "max_chunk": schedule.max_chunk,
                    "growth": schedule.growth,
                    "source": schedule.source,
                },
                "languages": lang_rows,
            })
    return profiles


def build_report(root: Path = ROOT) -> dict:
    """Build the full machine-readable report (also the test/report hook)."""
    sweep = load_sweep_rates(root / SWEEP_REL)
    speeds = effective_speeds()
    worst, fastest = worst_and_fastest(speeds)
    rates = build_rates(sweep)
    profiles = build_profiles(rates, speeds)
    return {
        "schema": 1,
        "title": "0.11 speech profile baseline (#651 Lane 0)",
        "method": {
            "duration": "max(fragment_floor, chars / (conservative_cps * effective_speed))",
            "effective_speed": "delivery_register x mood_speed x user_speech_rate",
            "headroom_ratio": "track_buffer_s / worst_duration_s",
            "fragment_floor_s": FRAGMENT_FLOOR_S,
            "track_buffer_s": TRACK_BUFFER_S,
            "headroom_target_ratio": HEADROOM_TARGET_RATIO,
            "language_bound_factor": LANGUAGE_BOUND_FACTOR,
            "notes": [
                "English point rates are computed from results/tts-fidelity/sweep-v3.json 1-piece audio.",
                "French/Spanish rates are declared conservative bounds, not measurements.",
                "silenceScale changes with mood are not modeled; the 1.5x headroom target is the margin.",
                "D7/D69: numbers are recorded evidence; owner listening is the acceptance, not a numeric gate.",
            ],
        },
        "inputs": {
            "sweep_source": SWEEP_REL,
            "sweep": sweep,
            "speed_grid_size": len(speeds),
            "speech_rate_min": SPEECH_RATE_TENTHS[0] / 10.0,
            "speech_rate_max": SPEECH_RATE_TENTHS[-1] / 10.0,
            "speech_rate_step": 0.1,
            "delivery_registers": [
                {"name": n, "factor": f} for n, f in DELIVERY_REGISTERS
            ],
            "moods": [{"name": n, "factor": f} for n, f in MOODS],
            "worst_effective_speed": worst,
            "fastest_effective_speed": fastest,
        },
        "rates": rates,
        "speed_matrix": speeds,
        "profiles": profiles,
    }


def render_markdown(report: dict) -> str:
    """Render the report as the Markdown baseline (the `--report` hook)."""
    inp = report["inputs"]
    rates = report["rates"]
    worst = inp["worst_effective_speed"]
    fastest = inp["fastest_effective_speed"]
    lines = [
        "# Speech profile baseline — #651 Lane 0",
        "",
        "Generated by `scripts/speech_profile_bench.py`. This is a measurement/model baseline, "
        "not a product change.",
        "",
        "## Inputs",
        "",
        f"- Track buffer: **{TRACK_BUFFER_S:.1f} s** (`SherpaTts.STREAM_BUFFER_SECS`).",
        f"- Headroom target: **{HEADROOM_TARGET_RATIO:.1f}x** "
        "(`SherpaTts.kt` comment: ~1.5–2x).",
        f"- Fragment floor: **{FRAGMENT_FLOOR_S:.1f} s** "
        "(`StreamTextChunker.kt`, measured on device for 3–5 char fragments).",
        f"- Speed grid: **{inp['speed_grid_size']}** combinations "
        f"(speech_rate {inp['speech_rate_min']:.1f}–{inp['speech_rate_max']:.1f} step "
        f"{inp['speech_rate_step']:.1f} × {len(inp['delivery_registers'])} Delivery × "
        f"{len(inp['moods'])} moods).",
        f"- Slowest effective speed: **{worst['multiplier']:.4f}** "
        f"({worst['delivery']} {worst['speech_rate']:.1f} × {worst['mood']}).",
        f"- Fastest effective speed: **{fastest['multiplier']:.4f}** "
        f"({fastest['delivery']} {fastest['speech_rate']:.1f} × {fastest['mood']}).",
        "",
        "### Effective chars/sec",
        "",
        "| Provider | Lang | Voice | Measured chars/s | Conservative chars/s | Status | Source |",
        "|---|---|---|---:|---:|---|---|",
    ]
    for r in rates:
        measured = "n/a" if r["measured_cps"] is None else f"{r['measured_cps']:.2f}"
        bound = "n/a" if r["conservative_cps"] is None else f"{r['conservative_cps']:.2f}"
        voice = "yes" if r["voice_available"] else "no"
        source = r["source"].replace("|", "/")
        lines.append(
            f"| {PROVIDER_DISPLAY[r['provider']]} | {r['language']} | {voice} | "
            f"{measured} | {bound} | {r['measurement_status']} | {source} |"
        )
    lines += [
        "",
        "French/Spanish values are declared conservative bounds ("
        f"{LANGUAGE_BOUND_FACTOR:.2f} x English lower bound), not measurements. "
        "Piper Spanish is unavailable because no Spanish Piper voice ships.",
        "",
        "## Chunk schedule × provider matrix",
        "",
        "| Profile | First target | Min | Max | Growth | Lang | Nominal max s | First worst s | "
        "Worst audio s | Headroom s | Ratio | Fits 4 s | 1.5x target | Max fits worst | Max 1.5x worst |",
        "|---|---:|---:|---:|---:|---|---:|---:|---:|---:|---:|---|---|---:|---:|",
    ]
    for p in report["profiles"]:
        s = p["schedule"]
        for lr in p["languages"]:
            if lr["status"] != "modeled":
                lines.append(
                    f"| {p['profile']} | {s['first_chunk_target']} | {s['min_chunk']} | "
                    f"{s['max_chunk']} | {s['growth']:.1f} | {lr['language']} | "
                    f"unavailable | — | — | — | — | — | — | — | — |"
                )
                continue
            lines.append(
                f"| {p['profile']} | {s['first_chunk_target']} | {s['min_chunk']} | "
                f"{s['max_chunk']} | {s['growth']:.1f} | {lr['language']} | "
                f"{lr['nominal_max_chunk_duration_s']:.2f} | "
                f"{lr['first_target_worst_duration_s']:.2f} | "
                f"{lr['worst_duration_s']:.2f} | {lr['headroom_s']:.2f} | "
                f"{lr['headroom_ratio']:.2f} | "
                f"{'yes' if lr['fits_track'] else 'NO'} | "
                f"{'yes' if lr['meets_1_5x_headroom'] else 'NO'} | "
                f"{lr['max_chunk_that_fits_track_at_worst']} | "
                f"{lr['max_chunk_keeping_1_5x_at_worst']} |"
            )
    lines += [
        "",
        "Worst-case audio = max(1.1 s, max_chunk / (conservative chars/s × slowest "
        f"effective speed {worst['multiplier']:.4f})).",
        "",
        "## Speed grid (min/max per Delivery register)",
        "",
        "| Delivery | Factor | Min effective | Max effective |",
        "|---|---:|---:|---:|",
    ]
    matrix = report["speed_matrix"]
    for name, factor in DELIVERY_REGISTERS:
        vals = [r["multiplier"] for r in matrix if r["delivery"] == name]
        lines.append(f"| {name} | {factor:.1f} | {min(vals):.4f} | {max(vals):.4f} |")
    lines += [
        "",
        "## Report hook",
        "",
        "`build_report()` returns this JSON shape; `render_markdown()` / `--report PATH` "
        "writes the Markdown; `--json PATH` writes JSON; `--selftest` proves the arithmetic.",
        "",
    ]
    return "\n".join(lines)


def parse_supertronic_profile(source: str) -> dict[str, float]:
    """Extract the compiled SUPER... numeric fields from TtsProfile.kt."""
    marker = "val SUPERTONIC = TtsProfile("
    if marker not in source:
        raise ValueError("TtsProfile.kt has no SUPERTONIC profile")
    block = source.split(marker, 1)[1].split("val SYSTEM", 1)[0]
    out: dict[str, float] = {}
    for key in SHIPPED_SUPERTONIC_FIELDS:
        m = re.search(rf"\b{re.escape(key)}\s*=\s*(-?[0-9]+(?:\.[0-9]+)?)f?", block)
        if m:
            out[key] = float(m.group(1))
    return out


def check_shipped_profile(root: Path = ROOT, profile_path: Path | None = None) -> list[str]:
    """Validate the compiled TtsProfile against the baseline's worst-case arithmetic."""
    path = profile_path or (root / TTS_PROFILE_REL)
    issues: list[str] = []
    if not path.is_file():
        return [f"missing compiled profile: {path}"]
    try:
        fields = parse_supertronic_profile(path.read_text(encoding="utf-8"))
    except ValueError as e:
        return [str(e)]
    for key, want in SHIPPED_SUPERTONIC_FIELDS.items():
        if key not in fields:
            issues.append(f"TtsProfile.SUPERTONIC is missing {key}")
        elif abs(fields[key] - want) > 1e-6:
            issues.append(
                f"TtsProfile.SUPERTONIC.{key}={fields[key]:g}, expected {want:g} "
                "(update the baseline and --check together)")
    if issues:
        return issues
    first = int(fields["firstChunkTarget"])
    lo = int(fields["minChunkChars"])
    hi = int(fields["maxChunkChars"])
    growth = fields["growth"]
    if not (lo <= first <= hi):
        issues.append(f"chunk bounds out of order: min {lo} <= first {first} <= max {hi}")
    if growth <= 1.0:
        issues.append(f"Supertonic growth must be bounded growth > 1.0, got {growth}")
    worst_speed = (SHIPPED_DELIVERY_DEEP_FACTOR * SHIPPED_TENSE_MOOD_FACTOR
                   * SHIPPED_MIN_SPEECH_RATE)
    cps = fields["multilingualCharsPerSecond"]
    worst_audio = max(SHIPPED_FRAGMENT_FLOOR_S, hi / (cps * worst_speed))
    required = worst_audio * SHIPPED_HEADROOM_TARGET
    track = fields["audioTrackSeconds"]
    if track + 1e-6 < required:
        issues.append(
            f"AudioTrack {track:.2f}s < required {required:.2f}s "
            f"(max {hi} chars / ({cps:.2f} cps x {worst_speed:.5f}) x 1.5 headroom)")
    if track / worst_audio + 1e-6 < SHIPPED_HEADROOM_TARGET:
        issues.append(
            f"AudioTrack headroom {track / worst_audio:.2f}x < {SHIPPED_HEADROOM_TARGET:.1f}x")
    if fields["measuredCharsPerSecond"] > 14.5:
        issues.append("measuredCharsPerSecond is above the host prose rate; choose conservative")
    return issues


def selftest() -> int:
    """Pure arithmetic checks, independent of the CLI."""
    speeds = effective_speeds()
    assert len(speeds) == 168, len(speeds)
    worst, fastest = worst_and_fastest(speeds)
    assert abs(worst["multiplier"] - 0.7 * 0.92 * 0.9) < 1e-9, worst
    assert abs(fastest["multiplier"] - 2.0 * 1.06 * 1.0) < 1e-9, fastest
    assert worst["delivery"] == "deep" and worst["mood"] == "TENSE", worst
    assert fastest["mood"] == "LIVELY" and fastest["speech_rate"] == 2.0, fastest

    shaped = SCHEDULES[2]
    assert schedule_lengths(300, shaped) == [20, 45, 45, 45, 45, 45, 45, 10]
    assert schedule_lengths(10, shaped) == [10]
    assert schedule_lengths(0, shaped) == []
    flat = SCHEDULES[0]
    assert schedule_lengths(50, flat) == [12, 12, 12, 12, 2]

    assert abs(predicted_audio_s(30, 12.0, 1.0, use_fragment_floor=False) - 2.5) < 1e-9
    # The 1.1 s floor dominates a very short fast fragment.
    assert predicted_audio_s(3, 20.0, 2.0) == 1.1
    h = headroom(2.5)
    assert abs(h["headroom_s"] - 1.5) < 1e-9
    assert abs(h["headroom_ratio"] - 1.6) < 1e-9
    assert h["fits_track"] and h["meets_1_5x_headroom"]
    assert not headroom(4.31)["fits_track"]

    report = build_report(ROOT)
    assert report["inputs"]["speed_grid_size"] == 168
    assert len(report["profiles"]) == 2 * len(SCHEDULES)
    md = render_markdown(report)
    assert "Speech profile baseline" in md and "Supertonic 3" in md
    assert "declared conservative bound" in md
    issues = check_shipped_profile(ROOT)
    assert not issues, issues
    print("speech-profile-bench self-test: OK")
    return 0


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(
        description="0.11 speech-profile arithmetic/model baseline (#651 Lane 0)")
    ap.add_argument("--selftest", action="store_true", help="run arithmetic self-tests")
    ap.add_argument("--check", action="store_true",
                    help="selftest + verify the compiled TtsProfile invariants")
    ap.add_argument("--json", metavar="PATH", help="write the JSON report to PATH (- for stdout)")
    ap.add_argument("--report", metavar="PATH",
                    help="write the Markdown report to PATH (- for stdout)")
    args = ap.parse_args(argv)

    if args.selftest and not args.check:
        return selftest()
    if args.check:
        rc = selftest()
        if rc:
            return rc
        issues = check_shipped_profile(ROOT)
        if issues:
            for issue in issues:
                print(f"speech-profile-bench --check: FAIL: {issue}", file=sys.stderr)
            return 1
        print("speech-profile-bench --check: OK (compiled TtsProfile matches baseline arithmetic)")
        if not args.json and not args.report:
            return 0

    report = build_report(ROOT)
    if args.json:
        text = json.dumps(report, indent=2) + "\n"
        if args.json == "-":
            sys.stdout.write(text)
        else:
            Path(args.json).write_text(text, encoding="utf-8")
    if args.report:
        md = render_markdown(report)
        if args.report == "-":
            sys.stdout.write(md)
        else:
            Path(args.report).write_text(md, encoding="utf-8")
    if not args.json and not args.report:
        sys.stdout.write(render_markdown(report))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
