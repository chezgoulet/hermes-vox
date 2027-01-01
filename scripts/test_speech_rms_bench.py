#!/usr/bin/env python3
"""Focused tests for speech_rms_bench.py (#202/#635).

The bench must consume the #651 exported schedule (never reimplement the chunker), measure
speech-active RMS/gain consistently, and leave the acceptance decision to the owner listening
pass — numeric values are evidence, not a hard gate.
"""
from __future__ import annotations

import importlib.util
import json
import math
import subprocess
import sys
import tempfile
import unittest
import wave
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT = HERE / "speech_rms_bench.py"
SCHEDULE = HERE.parent / "testdata" / "speech" / "chunk-schedule.json"

_spec = importlib.util.spec_from_file_location("speech_rms_bench", SCRIPT)
assert _spec and _spec.loader
srb = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(srb)


class Measurement(unittest.TestCase):
    def test_speech_active_ignores_silence_and_scales_gain(self):
        sr = 1000
        voiced = [0.1 * math.sin(2 * math.pi * 100 * i / sr) for i in range(200)]
        clip = [0.0] * 1000 + voiced + [0.0] * 1000
        m = srb.speech_active_measure(clip, sr)
        self.assertGreater(m["active_samples"], 0)
        self.assertAlmostEqual(m["speech_active_rms"], 0.1 / math.sqrt(2), places=2)
        self.assertLess(m["active_fraction"], 0.2)
        self.assertAlmostEqual(m["gain_db"], 20 * math.log10((0.1 / math.sqrt(2)) / 0.1), places=1)
        quiet = srb.speech_active_measure([v * 0.05 for v in voiced], sr)
        self.assertLess(quiet["gain_db"], m["gain_db"] - 20)
        silent = srb.speech_active_measure([0.0] * 500, sr)
        self.assertEqual(silent["speech_active_rms"], 0.0)
        self.assertEqual(silent["gain_db"], srb.FLOOR_DB)

    def test_pcm_is_rejected_not_misread_as_float32(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "en-synthetic.pcm"
            p.write_bytes(b"\x01\x00\x02\x00" * 16)
            with self.assertRaises(ValueError):
                srb.read_audio(p)
            schedule = srb.load_schedule(SCHEDULE)
            result = srb.analyze(schedule, audio_dir=Path(d))
            self.assertTrue(all(
                u["audio"]["status"] == "missing-device-audio"
                for u in result["numeric_results"]["per_utterance"]
            ))
            f32 = Path(d) / "probe.f32"
            f32.write_bytes(b"\x00\x00\x00\x00" * 4)
            samples, _ = srb.read_audio(f32)
            self.assertEqual(len(samples), 4)

    def test_expected_duration_uses_effective_speed_and_fragment_floor(self):
        self.assertEqual(srb.expected_audio_s(3, 12.0, 2.0), 1.1)
        self.assertAlmostEqual(srb.expected_audio_s(60, 9.6, 0.56672), 11.028, places=2)

    def test_wav_measurement_file_is_measured_and_gain_recorded(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "en-synthetic.wav"
            sr = 8000
            samples = []
            for i in range(sr // 2):
                v = 0.0 if i < sr // 10 else 0.08 * math.sin(2 * math.pi * 200 * i / sr)
                samples.append(int(max(-1.0, min(1.0, v)) * 32767))
            import array
            arr = array.array("h", samples)
            with wave.open(str(p), "wb") as w:
                w.setnchannels(1)
                w.setsampwidth(2)
                w.setframerate(sr)
                w.writeframes(arr.tobytes())
            got, rate = srb.read_audio(p)
            self.assertEqual(rate, sr)
            result = srb.analyze(srb.load_schedule(SCHEDULE), audio_dir=Path(d))
            u = result["numeric_results"]["per_utterance"][0]
            self.assertEqual(u["audio"]["status"], "measured")
            self.assertGreater(u["audio"]["speech_active_rms"], 0.01)
            self.assertLess(u["audio"]["gain_db"], 0)
            others = result["numeric_results"]["per_utterance"][1:]
            self.assertTrue(all(u["audio"]["status"] == "missing-device-audio" for u in others))


class ScheduleAndAcceptance(unittest.TestCase):
    def test_schedule_is_the_kotlin_export_and_chunks_are_not_recomputed(self):
        data = srb.load_schedule(SCHEDULE)
        self.assertEqual(data["profile"]["id"], "supertonic")
        self.assertEqual(data["profile"]["maxChunkChars"], 60)
        self.assertEqual(data["fixture"], "synthetic")
        self.assertTrue(all(isinstance(u["chunks"], list) and u["chunks"] for u in data["utterances"]))
        self.assertFalse(hasattr(srb, "chunk_all"))
        self.assertFalse(hasattr(srb, "split"))

    def test_numeric_results_never_decide_acceptance(self):
        result = srb.analyze(srb.load_schedule(SCHEDULE))
        self.assertEqual(result["acceptance"]["decision"], "pending-owner-listening")
        self.assertFalse(result["acceptance"]["numeric_is_gate"])
        self.assertTrue(result["acceptance"]["owner_listening_required"])
        self.assertEqual(result["numeric_results"]["audio_measured_utterances"], 0)
        self.assertTrue(any("S24" in m for m in result["missing_device_checks"]))
        self.assertTrue(any("Piper" in m and "#653" in m for m in result["missing_device_checks"]))

    def test_cli_records_owner_listening_and_json_report(self):
        with tempfile.TemporaryDirectory() as d:
            jp = Path(d) / "r.json"
            mp = Path(d) / "r.md"
            proc = subprocess.run(
                [sys.executable, str(SCRIPT), "--json", str(jp), "--report", str(mp),
                 "--owner-listening", "accept", "--owner-note", "owner pass"],
                capture_output=True, text=True,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr)
            data = json.loads(jp.read_text())
            self.assertEqual(data["acceptance"]["decision"], "accepted-by-owner-listening")
            self.assertEqual(data["acceptance"]["decided_by"], "owner-listening")
            self.assertIn("Speech evidence RMS/gain handoff", mp.read_text())

    def test_selftest(self):
        proc = subprocess.run([sys.executable, str(SCRIPT), "--selftest"],
                              capture_output=True, text=True)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertIn("speech-rms-bench self-test: OK", proc.stdout)

    def test_check_compares_checked_in_results(self):
        proc = subprocess.run([sys.executable, str(SCRIPT), "--check"],
                              capture_output=True, text=True)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertIn("speech-rms-bench --check: OK", proc.stdout)
        with tempfile.TemporaryDirectory() as d:
            data = json.loads(SCHEDULE.read_text())
            chunks = data["utterances"][0]["chunks"]
            chunks[0] = chunks[0] + " drift"
            other = Path(d) / "schedule.json"
            other.write_text(json.dumps(data))
            drifted = subprocess.run(
                [sys.executable, str(SCRIPT), "--schedule", str(other), "--check"],
                capture_output=True, text=True,
            )
            self.assertNotEqual(drifted.returncode, 0)
            self.assertIn("DRIFT", drifted.stderr)


if __name__ == "__main__":
    unittest.main(verbosity=1)
