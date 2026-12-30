package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #651 compiled profiles, track headroom arithmetic, profile extensibility, speech_rate
 * normalisation, and the boundary-sound trim/gap with no word loss.
 */
class TtsProfileTest {

    @Test
    fun supertonic_profile_carries_every_required_field_and_invariants() {
        val p = TtsProfiles.SUPERTONIC
        assertEquals(TtsProvider.SUPERTONIC, p.provider)
        assertTrue(p.chunked)
        assertFalse(p.wholeUtterance)
        assertTrue("min", p.minChunkChars > 0)
        assertTrue("min <= first", p.minChunkChars <= p.firstChunkTarget)
        assertTrue("first <= max", p.firstChunkTarget <= p.maxChunkChars)
        assertTrue("bounded growth", p.growth > 1f)
        assertTrue("silenceScale", p.silenceScale > 0f)
        assertTrue("lead trim", p.leadTrimMs in 0..100)
        assertTrue("tail trim", p.tailTrimMs in 0..100)
        assertTrue("seam gap", p.seamGapMs in 0..100)
        assertTrue("track", p.audioTrackSeconds > 0f)
        assertEquals(TtsSizing.HEADROOM_TARGET, p.minHeadroomRatio, 0f)
        // Conservative measured rate: lower end of device 12–16, below host 14.5.
        assertEquals(12.0f, p.measuredCharsPerSecond, 0.0001f)
        assertTrue(p.measuredCharsPerSecond in 12f..16f)
        assertTrue(p.measuredCharsPerSecond < 14.5f)
        assertEquals(p.measuredCharsPerSecond * 0.80f, p.multilingualCharsPerSecond, 0.0001f)
    }

    @Test
    fun audio_track_is_sized_from_worst_case_delivery_mood_and_speech_rate() {
        val p = TtsProfiles.SUPERTONIC
        // deep 0.88 × TENSE 0.92 × speech_rate 0.7 = 0.56672
        assertEquals(0.56672f, TtsSizing.WORST_EFFECTIVE_SPEED, 0.000001f)
        val worstAudio = p.maxChunkChars / (p.multilingualCharsPerSecond * TtsSizing.WORST_EFFECTIVE_SPEED)
        assertEquals(worstAudio, p.worstChunkAudioSeconds, 0.01f)
        assertTrue("track ${p.audioTrackSeconds}s must fit worst audio ${p.worstChunkAudioSeconds}s",
            p.audioTrackSeconds > p.worstChunkAudioSeconds)
        assertTrue("track must keep >= 1.5x headroom, got ${p.audioTrackHeadroomRatio}",
            p.audioTrackHeadroomRatio >= p.minHeadroomRatio)
        assertEquals(
            TtsSizing.roundedTrackSeconds(p.maxChunkChars, p.multilingualCharsPerSecond),
            p.audioTrackSeconds,
            0.0001f,
        )
        // The first chunk must also fit the same track with headroom.
        val firstWorst = maxOf(
            TtsSizing.FRAGMENT_FLOOR_SECS,
            p.firstChunkTarget / (p.multilingualCharsPerSecond * TtsSizing.WORST_EFFECTIVE_SPEED),
        )
        assertTrue(p.audioTrackSeconds / firstWorst >= p.minHeadroomRatio)
    }

    @Test
    fun system_profile_is_whole_utterance_and_piper_is_the_documented_extension_point() {
        val s = TtsProfiles.SYSTEM
        assertEquals(TtsProvider.SYSTEM, s.provider)
        assertFalse(s.chunked)
        assertTrue(s.wholeUtterance)
        assertEquals(Int.MAX_VALUE, s.maxChunkChars)
        assertEquals(0f, s.worstChunkAudioSeconds, 0f)

        assertEquals(TtsProfiles.SUPERTONIC, TtsProfiles.forVoice(SherpaVoice.SUPERTONIC))
        assertNull("Piper's own measured profile lands in the piper-restore lane",
            TtsProfiles.forVoice(SherpaVoice.PIPER))
        assertNull(TtsProfiles.forVoice(SherpaVoice.PIPER_SIWIS))

        val fakeSystem = object : VoxTts {
            override val name = "system"
            override val isWarm = false
            override val warmReason = ""
            override val profile: TtsProfile = TtsProfiles.SYSTEM
            override fun init(onReady: (Boolean) -> Unit) = onReady(true)
            override fun speak(text: String, onDone: () -> Unit) = onDone()
            override fun stop() {}
            override fun shutdown() {}
        }
        assertNull("a whole-utterance profile is never chunked",
            TtsProfiles.chunkProfileFor(fakeSystem))
        assertNull(TtsProfiles.chunkProfileFor(null))
    }

    @Test
    fun speech_rate_is_clamped_to_the_0_7_to_2_0_grid() {
        assertEquals(1.0f, normalizeSpeechRate(Float.NaN), 0f)
        assertEquals(0.7f, normalizeSpeechRate(0.1f), 0f)
        assertEquals(2.0f, normalizeSpeechRate(9f), 0f)
        assertEquals(1.3f, normalizeSpeechRate(1.26f), 0f)
        assertEquals(0.7f, normalizeSpeechRate(0.74f), 0f)
        assertEquals(2.0f, normalizeSpeechRate(2.0f), 0f)
    }

    @Test
    fun audio_seam_trims_silence_to_short_margins_and_keeps_every_word_sample() {
        val sr = 1000
        val speech = FloatArray(100) { 0.5f }
        val samples = FloatArray(500 + 100 + 500).also {
            speech.copyInto(it, 500)
        }
        val p = TtsProfiles.SUPERTONIC   // lead 20 ms, tail 30 ms, seam 30 ms
        val trimmed = AudioSeam.prepare(samples, sr, p)

        // 20 ms lead + 100 ms speech + 30 ms tail = 150 samples.
        assertEquals(150, trimmed.size)
        // Every speech sample is unchanged: the trim/fade only touched silence.
        for (i in 0 until 100) {
            assertEquals("speech sample $i", 0.5f, trimmed[20 + i], 0f)
        }
        // Kept silence edges are faded without touching the voiced region.
        assertEquals(0f, trimmed[0], 0f)
        assertEquals(0f, trimmed[trimmed.size - 1], 0f)

        // Streamed seam: the gap is prepended to the following chunk and counted in its samples.
        val next = AudioSeam.prepare(samples, sr, p, gapBeforeMs = p.seamGapMs)
        assertEquals(30 + trimmed.size, next.size)
        for (i in 0 until 30) assertEquals(0f, next[i], 0f)
        for (i in 0 until trimmed.size) assertEquals(trimmed[i], next[30 + i], 0f)
        assertFalse(audioIsSilent(next))

        // Null profile (legacy/Piper) and all-silent buffers are left alone.
        val raw = FloatArray(10) { 0.25f }
        assertEquals(raw, AudioSeam.prepare(raw, sr, null))
        val silent = FloatArray(200)
        assertTrue(audioIsSilent(AudioSeam.prepare(silent, sr, p)))
    }
}
