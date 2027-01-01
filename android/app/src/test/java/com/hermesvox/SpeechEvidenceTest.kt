package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.sin

/** #202/#635: speech environment, report, RMS/gain and verdict precedence. */
class SpeechEvidenceTest {

    private val header = SpeechHeader("0.10.1", "0.10.1(155)", "Google Pixel 7, Android 14")

    private fun env() = SpeechEnv(
        header = header,
        profile = "supertonic",
        engine = "supertonic",
        voice = "supertonic",
        effectiveRate = 0.5667f,
        route = "speaker",
        volume = "8/15",
        presenceGate = "on",
        utteranceId = "gen13",
        chunkId = "gen13-c2",
        chunkIdx = 2,
    )

    @Test fun speech_env_carries_identity_profile_voice_rate_route_volume_and_gate() {
        val f = env().fields()
        for (want in listOf(
            "utt=gen13", "chunk=gen13-c2", "chunkIdx=2", "profile=supertonic",
            "engine=supertonic", "voice=supertonic", "rate=0.5667", "route=speaker",
            "volume=8/15", "presenceGate=on",
        )) assertTrue("$want missing from $f", f.contains(want))
        val line = env().envLine()
        assertTrue(line.startsWith("event=speech-env "))
        assertTrue(line.contains("version=0.10.1"))
        assertTrue(line.contains("build=0.10.1(155)"))
        assertTrue(line.contains("device=google_pixel_7_android_14"))
    }

    @Test fun piper_is_captured_as_a_profile_token_even_before_its_measured_profile_lands() {
        assertEquals("piper", SpeechEnv.profileId(null, "piper-siwis", "piper"))
        assertEquals("piper", SpeechEnv.profileId(null, "piper-lessac", "piper"))
        assertEquals("supertonic", SpeechEnv.profileId(TtsProfiles.SUPERTONIC, "supertonic", "supertonic"))
        assertEquals("system", SpeechEnv.profileId(TtsProfiles.SYSTEM, "system", "system"))
    }

    @Test fun effective_speed_follows_delivery_mood_and_user_rate() {
        assertEquals(0.79f * 0.92f * 0.7f, SpeechSpeed.effective(0.79f, 0.92f, 0.7f), 0.00001f)
        // Supertonic applies mood; System TTS ignores it.
        val supertonic = SpeechSpeed.effectiveFor("supertonic", "deep", VoiceMood.TENSE, 0.7f, true)
        val system = SpeechSpeed.effectiveFor("system", "deep", VoiceMood.TENSE, 0.7f, true)
        // #388: the delivery register is only the legacy fallback, never a second multiplier.
        assertEquals(0.7f * 0.92f, supertonic, 0.0001f)
        assertEquals(0.7f, system, 0.0001f)
    }

    @Test fun the_speech_report_has_a_header_is_filtered_and_bounded() {
        val log = buildString {
            appendLine("10-20 14:20:51.000 [D] event=turn-slow noise")
            appendLine("10-20 14:20:51.100 [D] event=speech-env profile=supertonic utt=gen1")
            appendLine("10-20 14:20:51.200 [D] supertonic chunk 44100 smp @44100Hz (20 ch) utt=gen1")
            appendLine("10-20 14:20:51.300 [D] event=tts-retire gen=1 chunks=1 full=true")
            appendLine("10-20 14:20:51.400 [D] event=tts-drain result=played")
        }
        val report = SpeechReport.build(header, log, maxLines = 3, maxBytes = 24_000)
        val lines = report.lines()
        assertEquals("vox-speech", lines[0])
        assertEquals("version: 0.10.1", lines[1])
        assertEquals("build: 0.10.1(155)", lines[2])
        assertEquals("device: Google Pixel 7, Android 14", lines[3])
        assertTrue("the turn line is not speech evidence", report.contains("turn-slow").not())
        assertTrue(lines.any { it == "truncated=1" })
        assertEquals("the newest three speech lines are kept",
            3, lines.count { it.contains("14:20:51.2") || it.contains("14:20:51.3") || it.contains("14:20:51.4") })
        val tiny = SpeechReport.build(header, log, maxLines = 100, maxBytes = 260)
        assertTrue("total report is bounded, header included",
            tiny.toByteArray(Charsets.UTF_8).size <= 260)
        assertTrue(tiny.contains("truncated="))
        assertTrue(tiny.startsWith("vox-speech\n"))
    }

    @Test fun speech_active_rms_ignores_silence_and_reports_gain_and_clipping() {
        val sr = 1000
        val voiced = FloatArray(200) { (0.1 * sin(2.0 * Math.PI * 100.0 * it / sr)).toFloat() }
        val clip = FloatArray(2200)
        voiced.copyInto(clip, 1000)
        val m = SpeechLevel.measure(clip, sr)
        assertTrue("active samples: ${m.activeSeconds}", m.activeSeconds > 0.15 && m.activeSeconds < 0.25)
        assertEquals(0.1 / Math.sqrt(2.0), m.speechActiveRms, 0.01)
        assertEquals(20.0 * Math.log10(m.speechActiveRms / 0.1), m.gainDb, 0.2)
        val quiet = SpeechLevel.measure(FloatArray(2200) { clip[it] * 0.05f }, sr)
        assertTrue(quiet.gainDb < m.gainDb - 20.0)
        val clipped = FloatArray(100) { 1.0f }
        assertEquals(1.0, SpeechLevel.measure(clipped, sr).clippingFraction, 0.0001)
        val silent = SpeechLevel.measure(FloatArray(500), sr)
        assertEquals(0.0, silent.speechActiveRms, 0.0)
        assertEquals(SpeechLevel.FLOOR_DB, silent.gainDb, 0.0)
        assertTrue(silent.fields().contains("rmsActive=0.0000"))
    }

    @Test fun verdict_precedence_table_maps_to_existing_triage_names() {
        assertEquals(
            listOf("user-cut", "worker-break", "drain", "drop", "synth-failure",
                "natural-completion", "not-enough-log"),
            SpeechVerdicts.PRECEDENCE.map { it.key },
        )
        assertEquals(
            listOf("user-cut", "retirement", "retirement", "retirement", "synthesis",
                "heard-whole", "not-enough-log"),
            SpeechVerdicts.PRECEDENCE.map { it.triage },
        )
        val all = SpeechVerdictFacts(
            utteranceId = "gen1",
            stopReason = "barge-in",
            workerBreak = true,
            workerBreakChunk = 2,
            drainResult = "timeout",
            drops = 2,
            synthFailures = 1,
            naturalComplete = true,
            chunksSynthesized = 3,
            chunksQueued = 3,
            retireFull = false,
            textChars = 60,
            audioSeconds = 0.1,
        )
        assertEquals("user-cut", SpeechVerdicts.reduce(all).triage)
        assertEquals("retirement",
            SpeechVerdicts.reduce(all.copy(stopReason = null)).triage)
        assertEquals("retirement",
            SpeechVerdicts.reduce(all.copy(stopReason = null, workerBreak = false)).triage)
        assertEquals("retirement",
            SpeechVerdicts.reduce(all.copy(stopReason = null, workerBreak = false,
                drainResult = null)).triage)
        assertEquals("synthesis",
            SpeechVerdicts.reduce(all.copy(stopReason = null, workerBreak = false,
                drainResult = null, drops = 0, retireFull = true)).triage)
        assertEquals("heard-whole",
            SpeechVerdicts.reduce(all.copy(stopReason = null, workerBreak = false,
                drainResult = null, drops = 0, synthFailures = 0, retireFull = true,
                audioSeconds = 6.0)).triage)
        assertEquals("not-enough-log", SpeechVerdicts.reduce(SpeechVerdictFacts()).triage)
    }

    @Test fun duration_short_uses_the_effective_speed_formula() {
        val expected = SpeechVerdicts.expectedAudioSeconds(60, 9.6, 0.56672)
        assertEquals(11.03, expected, 0.02)
        val base = SpeechVerdictFacts(
            naturalComplete = true, chunksSynthesized = 1, retireFull = true,
            textChars = 60, profile = "supertonic", effectiveSpeed = 0.56672,
        )
        // 6 s is shorter than 40% of 11.03 s, so the synthesizer lost audio.
        assertEquals("synthesis", SpeechVerdicts.reduce(base.copy(audioSeconds = 4.0)).triage)
        // 6 s is above the 40% threshold: natural completion heard whole.
        assertEquals("heard-whole", SpeechVerdicts.reduce(base.copy(audioSeconds = 6.0)).triage)
    }

    @Test fun kotlin_grouping_matches_python_for_multi_utterance_and_lone_speak() {
        val multi = File("../../testdata/speech/multi-utterance-retire.log").readLines()
        assertEquals(
            listOf("synthesis", "heard-whole"),
            SpeechVerdicts.reduceLines(multi).map { it.triage },
        )
        val loneSpeak = listOf(
            "10-20 14:20:51.100 [D] event=tts-speak engine=supertonic reason=stream chars=20 " +
                "utt=gen1 chunk=gen1-c1 chunkIdx=1 profile=supertonic rate=1.0000",
        )
        assertTrue("a lone tts-speak starts no group",
            SpeechVerdicts.reduceLines(loneSpeak).isEmpty())
        val retireBoundary = listOf(
            "10-20 14:20:51.100 [D] supertonic chunk 4410 smp @44100Hz (60 ch)",
            "10-20 14:20:51.200 [D] event=tts-retire gen=1 chunks=1 ms=300 queued=1 wrote=1 full=true",
            "10-20 14:20:51.300 [D] supertonic chunk 88200 smp @44100Hz (30 ch)",
            "10-20 14:20:51.400 [D] event=tts-retire gen=2 chunks=1 ms=2100 queued=1 wrote=1 full=true",
        )
        assertEquals(
            listOf("synthesis", "heard-whole"),
            SpeechVerdicts.reduceLines(retireBoundary).map { it.triage },
        )
    }

    @Test fun kotlin_reducer_agrees_with_the_legacy_fixtures() {
        val expected = mapOf(
            "legacy-user-cut.log" to "user-cut",
            "legacy-worker-break.log" to "retirement",
            "retire-after-break.log" to "retirement",
            "reason-done.log" to "heard-whole",
            "legacy-drain-timeout.log" to "retirement",
            "legacy-drop.log" to "retirement",
            "legacy-synth-failure.log" to "synthesis",
            "legacy-short-audio.log" to "synthesis",
            "legacy-not-enough.log" to "not-enough-log",
            "enriched-env-cut.log" to "user-cut",
            "freeze-complete-no-reply-end.log" to "heard-whole",
            "freeze-short-no-retire.log" to "not-enough-log",
        )
        for ((name, verdict) in expected) {
            val lines = File("../../testdata/speech/$name").readLines()
            val got = SpeechVerdicts.reduceLines(lines).single()
            assertEquals("$name: $got", verdict, got.triage)
            assertFalse(got.reason.isBlank())
        }
    }
}
