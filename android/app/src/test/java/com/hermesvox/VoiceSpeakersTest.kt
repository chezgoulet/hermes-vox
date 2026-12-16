package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #59: the built-in-voice (speaker id) policy for the on-device engine.
 *
 * Every guarantee here is about the id being clamped to the range the engine
 * reports and surviving a process restart. Pure JVM — VoiceSpeakers has no
 * Android deps.
 */
class VoiceSpeakersTest {

    /** The persisted side of SharedPreferences, shared across "restarts". */
    private class MapPrefs(val map: MutableMap<String, Int> = HashMap()) : SpeakerPrefs {
        override fun getInt(key: String): Int? = map[key]
        override fun putInt(key: String, value: Int) { map[key] = value }
    }

    @Test fun clamp_negative_is_zero() {
        assertEquals(0, VoiceSpeakers.clamp(-1, 10))
        assertEquals(0, VoiceSpeakers.clamp(-500, 10))
        assertEquals(0, VoiceSpeakers.clamp(0, 904))
    }

    @Test fun clamp_oversized_is_the_last_speaker() {
        assertEquals(9, VoiceSpeakers.clamp(10, 10))
        assertEquals(9, VoiceSpeakers.clamp(350, 10))
        assertEquals(9, VoiceSpeakers.clamp(5000, 10))
    }

    @Test fun clamp_zero_speakers_reads_as_zero() {
        // An engine that has not reported its speaker count (or reports none) must
        // not produce a negative id for the native generate() call.
        assertEquals(0, VoiceSpeakers.clamp(7, 0))
        assertEquals(0, VoiceSpeakers.clamp(-7, 0))
    }

    @Test fun clamp_in_range_is_untouched() {
        assertEquals(0, VoiceSpeakers.clamp(0, 10))
        assertEquals(9, VoiceSpeakers.clamp(9, 10))
    }

    @Test fun per_engine_default_is_used_when_nothing_is_stored() {
        assertEquals(1, VoiceSpeakers.defaultId(SherpaVoice.SUPERTONIC))
        val store = MapPrefs()
        assertEquals(1, VoiceSpeakers.resolve(store, SherpaVoice.SUPERTONIC, 10))
    }

    @Test fun default_is_clamped_by_a_tiny_engine() {
        // Defensive: an engine that reports a single speaker still gets a valid id.
        assertEquals(0, VoiceSpeakers.resolve(MapPrefs(), SherpaVoice.SUPERTONIC, 1))
    }

    @Test fun a_stored_id_survives_a_restart() {
        val map = HashMap<String, Int>()
        VoiceSpeakers.save(MapPrefs(map), SherpaVoice.SUPERTONIC, 7)

        // "Restart": a fresh store over the same persisted map.
        val afterRestart = MapPrefs(map)
        assertEquals(7, VoiceSpeakers.resolve(afterRestart, SherpaVoice.SUPERTONIC, 10))
        assertEquals(7, VoiceSpeakers.read(afterRestart, SherpaVoice.SUPERTONIC))
    }

    @Test fun legacy_shared_key_migrates_for_supertonic() {
        val map = hashMapOf(VoiceSpeakers.LEGACY_KEY to 7)
        assertEquals(7, VoiceSpeakers.resolve(MapPrefs(map), SherpaVoice.SUPERTONIC, 10))
    }

    @Test fun an_out_of_range_stored_id_is_clamped_and_written_back() {
        val map = HashMap<String, Int>()
        VoiceSpeakers.save(MapPrefs(map), SherpaVoice.SUPERTONIC, 5000)
        assertEquals(9, VoiceSpeakers.resolve(MapPrefs(map), SherpaVoice.SUPERTONIC, 10))

        VoiceSpeakers.noteCount(MapPrefs(map), SherpaVoice.SUPERTONIC, 8)
        assertEquals(7, VoiceSpeakers.read(MapPrefs(map), SherpaVoice.SUPERTONIC))
    }

    @Test fun speaker_count_falls_back_to_the_shipped_model() {
        val store = MapPrefs()
        assertEquals(10, VoiceSpeakers.speakerCount(store, SherpaVoice.SUPERTONIC))
        VoiceSpeakers.noteCount(store, SherpaVoice.SUPERTONIC, 7)
        assertEquals(7, VoiceSpeakers.speakerCount(store, SherpaVoice.SUPERTONIC))   // observed wins
    }

    @Test fun restore_defaults_clears_the_engines_and_the_legacy_key() {
        val store = MapPrefs()
        VoiceSpeakers.save(store, SherpaVoice.SUPERTONIC, 7)
        store.putInt(VoiceSpeakers.LEGACY_KEY, 3)
        VoiceSpeakers.allKeys().forEach { store.map.remove(it) }
        assertTrue(store.map.isEmpty())
        assertNull(VoiceSpeakers.read(store, SherpaVoice.SUPERTONIC))
        assertEquals(1, VoiceSpeakers.resolve(store, SherpaVoice.SUPERTONIC, 10))
    }
}
