package com.hermesvox.avatar

import com.hermesvox.core.FakeSharedPreferences
import com.hermesvox.ProfileScope
import com.hermesvox.avatar.AvatarControls.Preset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AvatarControlsTest {
    @Test fun anAvatarDecidesByItselfUnlessToldOtherwise() {
        assertEquals(WorkStyle.AUTO, AvatarSettings().work)
        assertEquals(WorkStyle.AUTO, AvatarControls.read(FakeSharedPreferences()).work)
        assertEquals(WorkStyle.AUTO, WorkStyle.of("something else"))
    }

    @Test fun nothingStoredReadsAsTheDefaults() = assertEquals(AvatarSettings(), AvatarControls.read(FakeSharedPreferences()))

    @Test fun aNewInstallStartsWithTheAxolotl() {
        val p = FakeSharedPreferences()
        AvatarControls.settle(p)
        assertEquals("axolotl", AvatarControls.avatar(p))
        p.edit().putString("url", "x").apply()
        AvatarControls.settle(p)   // every later start, when it is no longer empty
        assertEquals("axolotl", AvatarControls.avatar(p))
        p.edit().putString(AvatarControls.KEY_AVATAR, AvatarForms.NOTHING).apply()
        assertEquals(AvatarForms.NOTHING, AvatarControls.avatar(p))
        AvatarControls.reset(p.edit()).apply()
        assertEquals("axolotl", AvatarControls.avatar(p))
    }

    @Test fun anUpdateKeepsTheShapes() {
        val p = FakeSharedPreferences()
        p.edit().putInt("last_seen_version_code", 150).apply()
        AvatarControls.settle(p)
        assertEquals(AvatarForms.SHAPES, AvatarControls.avatar(p))
    }

    /** The rule only works while nothing has written a preference before it. */
    @Test fun theStarterIsSettledBeforeAnythingElse() {
        val body = File("src/main/java/com/hermesvox/VoxApplication.kt").readText().substringAfter("super.onCreate()")
        val first = body.lines().map { it.trim() }.first { it.isNotEmpty() && !it.startsWith("//") }
        assertTrue(first, "AvatarControls.settle(" in first)
    }

    @Test fun everySliderLandsOnItsDefaultAndStaysInRange() {
        for (s in AvatarControls.SLIDERS) {
            assertEquals(s.key, s.default, s.at(s.progressOf(s.default)), 1e-4f)
            assertEquals(s.key, s.max, s.at(s.steps), 1e-4f)
            assertEquals(s.key, s.max, s.safe(99999f), 0f)
            assertEquals(s.key, s.default, s.safe(Float.NaN), 0f)
        }
    }

    @Test fun whatIsStoredIsWhatIsRead() {
        val p = FakeSharedPreferences()
        val e = p.edit()
        for (s in AvatarControls.SLIDERS) e.putFloat(s.key, s.min)
        e.putString(AvatarControls.KEY_WORK, WorkStyle.PLAY.token).putBoolean(AvatarControls.KEY_NOTICE, false)
            .putBoolean(AvatarControls.KEY_HELPERS, false).putString(AvatarControls.KEY_BODY, BodyColour.ROSE.token)
            .putString(AvatarControls.KEY_ACCENT, AccentColour.VIOLET.token).apply()
        val r = AvatarControls.read(p)
        assertEquals(AvatarSettings(WorkStyle.PLAY, after = 5f, looseness = 0f, hands = 0f, head = 0f, smell = 0f, tail = 0f, voice = 0f,
            pace = 0.4f, habits = 0f, notice = false, helpers = false, body = BodyColour.ROSE, accent = AccentColour.VIOLET,
            glow = 0.4f, size = 0.7f, detail = 0.3f), r)
        AvatarControls.reset(p.edit()).apply()
        assertEquals(AvatarSettings(), AvatarControls.read(p))
    }

    @Test fun aPresetIsRecognisedAndAnOwnMixIsNot() {
        val p = FakeSharedPreferences()
        assertEquals(Preset.NATURAL, Preset.of(p))
        for (q in Preset.values()) {
            assertEquals("$q sets every movement slider", AvatarControls.MOVEMENT.toSet(), q.values.keys)
            for ((s, v) in q.values) { assertEquals(v, s.safe(v), 0f); p.edit().putFloat(s.key, v).apply() }
            assertEquals(q, Preset.of(p))
        }
        p.edit().putFloat(AvatarControls.TAIL.key, 0.1f).apply()
        assertNull(Preset.of(p))
    }

    @Test fun aProfileCarriesTheWholeAvatar() {
        for ((k, kind) in AvatarControls.KEYS) assertEquals(k, kind, ProfileScope.scoped(k)?.kind)
    }

    @Test fun everyBodyPartHasItsSlider() {
        for (a in Ability.values()) assertNotNull("$a", AvatarControls.MOVEMENT.firstOrNull { it.ability == a })
    }

    @Test fun everyChoiceHasATranslatedName() {
        for (dir in listOf("values", "values-fr", "values-es")) {
            val xml = File("src/main/res/$dir/strings.xml").readText()
            for (id in AvatarForms.CHOICES) for (part in listOf("name", "about"))
                assertTrue("$dir: hv_avatar_${id}_$part", "name=\"hv_avatar_${id}_$part\"" in xml)
        }
    }
}
