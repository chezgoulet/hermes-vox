package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #388 review pin: the float SeekBars that are not speech rate (VAD threshold and
 * barge-in RMS) share [SeekBarMath], whose rounding keeps a stored on-step value on its
 * own position instead of truncating it one step below.
 */
class SettingsMicSeekBarTest {

    private val settings = File("src/main/java/com/hermesvox/SettingsActivity.kt").readText()

    @Test fun theFloatSlidersUseTheSharedRoundedMapping() {
        assertTrue("bindFloatSeekBar must size steps through SeekBarMath",
            settings.contains("SeekBarMath.steps(min, max, step)"))
        assertTrue("bindFloatSeekBar must map position through SeekBarMath.progress",
            settings.contains("SeekBarMath.progress(normalize(current.coerceIn(min, max)), min, step, steps)"))
        assertTrue("bindFloatSeekBar must map value through SeekBarMath.value",
            settings.contains("normalize(SeekBarMath.value(p, min, step))"))
    }

    @Test fun vadThresholdRoundsToItsStepAndStartsAtTheDefaultPosition() {
        // bindFloatSeekBar(R.id.set_seek_vad, ..., 0.1f, 0.9f, 0.05f, 0.5f)
        val min = 0.1f
        val max = 0.9f
        val step = 0.05f
        val steps = SeekBarMath.steps(min, max, step)
        assertEquals(16, steps)
        assertEquals("default 0.5 sits at step 8, not 7", 8,
            SeekBarMath.progress(0.5f, min, step, steps))
        assertEquals(0.5f, SeekBarMath.value(8, min, step), 1e-5f)
        assertEquals("a stored on-step 0.45 stays on 0.45", 7,
            SeekBarMath.progress(0.45f, min, step, steps))
        assertEquals(0.45f, SeekBarMath.value(7, min, step), 1e-5f)
        assertEquals("clamps low", 0, SeekBarMath.progress(0.0f, min, step, steps))
        assertEquals("clamps high", steps, SeekBarMath.progress(1.0f, min, step, steps))
        assertEquals(max, SeekBarMath.value(steps, min, step), 1e-5f)
    }

    @Test fun bargeRmsRoundsToItsStepAndCoversTheFullRange() {
        // bindFloatSeekBar(R.id.set_seek_barge_rms, ..., 0.04f, 0.30f, 0.01f, 0.10f)
        val min = 0.04f
        val max = 0.30f
        val step = 0.01f
        val steps = SeekBarMath.steps(min, max, step)
        assertEquals(26, steps)
        assertEquals(26, SeekBarMath.progress(max, min, step, steps))
        assertEquals("default 0.10 sits on step 6", 6,
            SeekBarMath.progress(0.10f, min, step, steps))
        assertEquals(0.10f, SeekBarMath.value(6, min, step), 1e-5f)
        assertEquals("a stored on-step 0.14 stays on 0.14", 10,
            SeekBarMath.progress(0.14f, min, step, steps))
        assertEquals(0.14f, SeekBarMath.value(10, min, step), 1e-5f)
        assertEquals("clamps low", 0, SeekBarMath.progress(0.0f, min, step, steps))
        assertEquals("clamps high", steps, SeekBarMath.progress(1.0f, min, step, steps))
        assertEquals(max, SeekBarMath.value(steps, min, step), 1e-5f)
    }
}
