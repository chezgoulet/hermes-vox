#!/usr/bin/env python3
"""Focused tests for speech_profile_bench.py (#651 Lane 0).

Covers the arithmetic that the 0.11 speech-profile baseline depends on and the
CLI/report hook (`--report`, `--json`, `--selftest`).  Stdlib only, no phone.

    python3 scripts/test_speech_profile_bench.py
"""
from __future__ import annotations

import importlib.util
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT = HERE / "speech_profile_bench.py"

_spec = importlib.util.spec_from_file_location("speech_profile_bench", SCRIPT)
assert _spec and _spec.loader, "cannot load speech_profile_bench.py"
spb = importlib.util.module_from_spec(_spec)
sys.modules["speech_profile_bench"] = spb  # dataclass introspection needs the module
_spec.loader.exec_module(spb)


class Arithmetic(unittest.TestCase):
    def test_speed_grid_is_the_full_three_by_four_by_fourteen_matrix(self):
        speeds = spb.effective_speeds()
        self.assertEqual(len(speeds), 3 * 4 * 14)
        self.assertEqual(
            sorted({r["speech_rate"] for r in speeds}),
            [round(0.7 + 0.1 * i, 1) for i in range(14)],
        )
        # Spot checks across all three axes: deep * TENSE * 0.7 and natural * LIVELY * 2.0.
        by_key = {(r["delivery"], r["mood"], r["speech_rate"]): r["multiplier"]
                  for r in speeds}
        self.assertAlmostEqual(by_key[("deep", "TENSE", 0.7)], 0.5796, places=6)
        self.assertAlmostEqual(by_key[("deep", "CALM", 1.0)], 0.846, places=6)
        self.assertAlmostEqual(by_key[("natural", "LIVELY", 2.0)], 2.12, places=6)
        self.assertAlmostEqual(by_key[("bright", "WARM", 1.5)], 1.5, places=6)

        worst, fastest = spb.worst_and_fastest(speeds)
        self.assertEqual((worst["delivery"], worst["mood"], worst["speech_rate"]),
                         ("deep", "TENSE", 0.7))
        self.assertEqual((fastest["mood"], fastest["speech_rate"]), ("LIVELY", 2.0))

    def test_schedule_targets_follow_first_cap_and_growth(self):
        shaped = spb.SCHEDULES[2]
        self.assertEqual(shaped.first_chunk_target, 20)
        self.assertEqual(shaped.max_chunk, 45)
        self.assertEqual(shaped.growth, 3.0)
        self.assertEqual(spb.schedule_lengths(300, shaped),
                         [20, 45, 45, 45, 45, 45, 45, 10])
        self.assertEqual(spb.schedule_lengths(10, shaped), [10])
        self.assertEqual(spb.schedule_lengths(0, shaped), [])

        flat = spb.SCHEDULES[0]
        self.assertEqual(spb.schedule_lengths(50, flat), [12, 12, 12, 12, 2])

    def test_duration_and_headroom_arithmetic(self):
        # 30 chars at 12 cps = 2.5 s; 4 s / 2.5 s = 1.6x headroom.
        d = spb.predicted_audio_s(30, 12.0, 1.0, use_fragment_floor=False)
        self.assertAlmostEqual(d, 2.5, places=9)
        h = spb.headroom(d)
        self.assertAlmostEqual(h["headroom_s"], 1.5, places=9)
        self.assertAlmostEqual(h["headroom_ratio"], 1.6, places=9)
        self.assertAlmostEqual(h["required_track_for_1_5x_s"], 3.75, places=9)
        self.assertTrue(h["fits_track"])
        self.assertTrue(h["meets_1_5x_headroom"])

        # Effective speed slows the audio down proportionally.
        slow = spb.predicted_audio_s(30, 12.0, 0.5796, use_fragment_floor=False)
        self.assertAlmostEqual(slow, 30 / (12.0 * 0.5796), places=9)
        self.assertFalse(spb.headroom(slow)["fits_track"])
        # Measured 1.1 s floor dominates tiny fragments.
        self.assertEqual(spb.predicted_audio_s(3, 20.0, 2.0), 1.1)

    def test_rates_separate_measured_points_from_conservative_bounds(self):
        report = spb.build_report(spb.ROOT)
        rates = {(r["provider"], r["language"]): r for r in report["rates"]}
        en = rates[("supertonic", "en")]
        self.assertEqual(en["measurement_status"], "measured")
        self.assertAlmostEqual(en["measured_cps"], 13.7947, places=3)
        self.assertEqual(en["conservative_cps"], 12.0)
        self.assertAlmostEqual(rates[("piper", "en")]["measured_cps"], 20.9127, places=3)
        self.assertAlmostEqual(rates[("piper", "en")]["conservative_cps"], 17.5926, places=3)

        # French/Spanish are explicitly declared bounds, not measurements.
        fr = rates[("supertonic", "fr")]
        self.assertIsNone(fr["measured_cps"])
        self.assertEqual(fr["measurement_status"], "unavailable-measurement/declared-bound")
        self.assertIn("NOT a device measurement", fr["bound_basis"])
        self.assertAlmostEqual(fr["conservative_cps"], 9.6, places=4)
        self.assertFalse(rates[("piper", "es")]["voice_available"])
        self.assertEqual(rates[("piper", "es")]["measurement_status"], "unavailable")
        self.assertIsNone(rates[("piper", "es")]["conservative_cps"])

    def test_profile_matrix_worst_case_and_caps(self):
        report = spb.build_report(spb.ROOT)
        self.assertEqual(len(report["profiles"]), 6)
        profiles = {p["profile"]: p for p in report["profiles"]}

        live = profiles["supertonic/live-0.10-flat"]
        en = next(r for r in live["languages"] if r["language"] == "en")
        # 30 chars / (12 cps * 0.5796) = 4.313 s, over the 4 s track.
        self.assertAlmostEqual(en["worst_duration_s"], 4.313, places=2)
        self.assertFalse(en["fits_track"])
        self.assertFalse(en["meets_1_5x_headroom"])
        self.assertEqual(en["max_chunk_that_fits_track_at_worst"], 27)
        self.assertEqual(en["max_chunk_keeping_1_5x_at_worst"], 18)

        fr = next(r for r in live["languages"] if r["language"] == "fr")
        self.assertAlmostEqual(fr["worst_duration_s"], 5.392, places=2)
        self.assertEqual(fr["max_chunk_that_fits_track_at_worst"], 22)
        self.assertEqual(fr["max_chunk_keeping_1_5x_at_worst"], 14)

        piper = profiles["piper/0.11-shaped-45"]
        self.assertEqual(piper["languages"][-1]["status"], "unavailable")
        pin = next(r for r in piper["languages"] if r["language"] == "en")
        self.assertAlmostEqual(pin["worst_duration_s"], 4.413, places=2)
        self.assertFalse(pin["fits_track"])

        shaped = profiles["supertonic/0.11-shaped-45"]
        self.assertEqual(shaped["schedule"]["first_chunk_target"], 20)
        self.assertEqual(shaped["schedule"]["max_chunk"], 45)
        self.assertEqual(shaped["schedule"]["growth"], 3.0)
        self.assertAlmostEqual(
            next(r for r in shaped["languages"] if r["language"] == "en")
            ["first_target_worst_duration_s"], 2.875, places=2)


class ReportHook(unittest.TestCase):
    def test_build_report_and_markdown_include_the_baseline(self):
        report = spb.build_report(spb.ROOT)
        self.assertEqual(report["inputs"]["speed_grid_size"], 168)
        self.assertAlmostEqual(
            report["inputs"]["worst_effective_speed"]["multiplier"], 0.5796, places=6)
        md = spb.render_markdown(report)
        self.assertIn("Speech profile baseline", md)
        self.assertIn("supertonic/live-0.10-flat", md)
        self.assertIn("Max 1.5x worst", md)
        self.assertIn("declared conservative bounds", md)
        self.assertIn("Report hook", md)

    def test_cli_report_and_json_hooks_write_files(self):
        with tempfile.TemporaryDirectory() as d:
            md_path = Path(d) / "baseline.md"
            json_path = Path(d) / "baseline.json"
            proc = subprocess.run(
                [sys.executable, str(SCRIPT), "--report", str(md_path),
                 "--json", str(json_path)],
                capture_output=True, text=True)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(md_path.is_file())
            self.assertTrue(json_path.is_file())
            md = md_path.read_text(encoding="utf-8")
            self.assertIn("Chunk schedule × provider matrix", md)
            data = json.loads(json_path.read_text(encoding="utf-8"))
            self.assertEqual(data["schema"], 1)
            self.assertEqual(len(data["profiles"]), 6)
            self.assertEqual(len(data["speed_matrix"]), 168)

    def test_selftest_cli_passes(self):
        proc = subprocess.run(
            [sys.executable, str(SCRIPT), "--selftest"],
            capture_output=True, text=True)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertIn("speech-profile-bench self-test: OK", proc.stdout)

    def test_check_mode_verifies_the_shipped_profile(self):
        proc = subprocess.run(
            [sys.executable, str(SCRIPT), "--check"],
            capture_output=True, text=True)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertIn("speech-profile-bench --check: OK", proc.stdout)
        self.assertEqual([], spb.check_shipped_profile(spb.ROOT))

    def test_check_mode_fails_when_the_track_shrinks_or_fields_drift(self):
        src = (spb.ROOT / spb.TTS_PROFILE_REL).read_text(encoding="utf-8")
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "TtsProfile.kt"
            p.write_text(src.replace("audioTrackSeconds = 17.0f", "audioTrackSeconds = 4.0f"),
                         encoding="utf-8")
            issues = spb.check_shipped_profile(spb.ROOT, p)
            self.assertTrue(any("audioTrackSeconds=4" in i for i in issues), issues)
            p.write_text(src.replace("maxChunkChars = 60", "maxChunkChars = 61"),
                         encoding="utf-8")
            issues = spb.check_shipped_profile(spb.ROOT, p)
            self.assertTrue(any("maxChunkChars=61" in i for i in issues), issues)


if __name__ == "__main__":
    unittest.main(verbosity=1)
