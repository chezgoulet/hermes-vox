package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * #388 Settings wiring: the visible speed control is the one persisted speech_rate axis,
 * the seekbar extension resyncs programmatically and previews on release, and the
 * displayed/rounded value is the stored value and the effective value at WARM.
 */
class SpeechRateUiTest {

    private val layoutFile = File("src/main/res/layout/activity_settings.xml")
    private val layout = layoutFile.readText()
    private val settings = File("src/main/java/com/hermesvox/SettingsActivity.kt").readText()
    private val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(layoutFile)

    private fun Element.id(): String? = when {
        hasAttribute("android:id") -> getAttribute("android:id")
        hasAttribute("id") -> getAttribute("id")
        else -> null
    }?.removePrefix("@+id/")?.removePrefix("@id/")

    private fun elements(root: Element = document.documentElement): Sequence<Element> = sequence {
        yield(root)
        val kids = root.childNodes
        for (i in 0 until kids.length) (kids.item(i) as? Element)?.let { yieldAll(elements(it)) }
    }

    private val ids: Map<String, Element> by lazy {
        elements().mapNotNull { e -> e.id()?.let { it to e } }.toMap()
    }

    private fun inside(e: Element, ancestorId: String): Boolean {
        var p: Node? = e.parentNode
        while (p is Element) {
            if (p.id() == ancestorId) return true
            p = p.parentNode
        }
        return false
    }

    private fun strings(locale: String): Map<String, String> {
        val xml = File("src/main/res/$locale/strings.xml").readText()
        return Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test fun theSpeedControlLivesInVoiceWithTheRightRangeAndAccessibility() {
        val row = ids["row_speech_rate"] ?: error("row_speech_rate is missing")
        val seek = ids["set_seek_speech_rate"] ?: error("set_seek_speech_rate is missing")
        val value = ids["set_speech_rate_val"] ?: error("set_speech_rate_val is missing")
        val title = ids["set_speech_rate_title"] ?: error("set_speech_rate_title is missing")
        assertTrue("the speed row belongs in Voice & sounds", inside(row, "sec_tts"))
        assertTrue("the seekbar is inside the row", inside(seek, "row_speech_rate"))
        assertTrue("the value label is inside the row", inside(value, "row_speech_rate"))
        assertEquals("SeekBar", seek.tagName)
        assertEquals(SpeechRateControl.STEPS.toString(), seek.getAttribute("android:max"))
        assertEquals(13, SpeechRateControl.STEPS)
        assertEquals("the seekbar initial reading is localised copy",
            "@string/hv_ui_speech_rate", seek.getAttribute("android:contentDescription"))
        assertEquals("the title labels the seekbar for TalkBack",
            "@+id/set_seek_speech_rate", title.getAttribute("android:labelFor"))
        assertEquals("@string/hv_s_speech_rate_default", value.getAttribute("android:text"))

        // Delivery, then speed: the preset row sits right above the axis it moves.
        val ordered = elements().mapNotNull { it.id() }.toList()
        assertTrue(ordered.indexOf("row_voice") in 0 until ordered.indexOf("row_speech_rate"))
        assertTrue(ordered.indexOf("row_speech_rate") < ordered.indexOf("row_tts_speaker"))
    }

    @Test fun theSpeedControlIsWiredToTheOnePolicyAndProfileScope() {
        assertTrue("Settings must bind the speed row", settings.contains("bindSpeechRate()"))
        assertTrue("the binding uses SpeechRate.PREF, not a second key",
            settings.contains("R.id.set_seek_speech_rate, R.id.set_speech_rate_val, SpeechRate.PREF"))
        assertTrue("the slider steps come from the control", settings.contains("SpeechRateControl.STEPS"))
        assertTrue("position -> rate is SpeechRateControl.rateAt",
            settings.contains("fromProgress = SpeechRateControl::rateAt"))
        assertTrue("rate -> position is SpeechRateControl.progressOf",
            settings.contains("toProgress = SpeechRateControl::progressOf"))
        assertTrue("the label is SpeechRateControl.label",
            settings.contains("SpeechRateControl.label(rate, AppLocale.current(this, prefs))"))
        assertTrue(settings.contains("read = { SpeechRate.resolve(storedSpeechRate(this), currentVoiceRegister(this)) }"))
        assertFalse("Settings must not re-implement the slider mapping",
            settings.substringAfter("private fun bindSpeechRate()")
                .substringBefore("private fun speechRateLabel").contains("SpeechRate.snap"))
        // The row says it is the active profile's, and the key is in the profile registry.
        assertTrue("row_speech_rate is a profile setting", "row_speech_rate" in SettingsHints.SCOPED)
        assertTrue(ProfileScope.KEYS.any { it.key == SpeechRate.PREF && it.kind == ProfileScope.Kind.NUMBER && it.group == ProfileScope.Group.VOICE })
        assertFalse("no second speed preference may be introduced",
            Regex(""""(?:speech|voice|tts)_?(?:speed|playback_rate)""").containsMatchIn(settings))
    }

    @Test
    fun deliveryPresetsMoveTheSliderAndTheBindingResyncsWithoutWriting() {
        assertTrue(settings.contains("speechRateBinding?.sync()"))
        val resume = settings.substringAfter("override fun onResume()").substringBefore("override fun onPause()")
        assertTrue("onResume resyncs the speed slider after an external profile switch",
            resume.contains("speechRateBinding?.sync()"))
        val pick = settings.substringAfter("private fun pickDelivery()").substringBefore("/** The `voice` pref")
        assertTrue("Delivery writes the one axis", pick.contains(".putFloat(SpeechRate.PREF, SpeechRate.presetFor(token))"))
        assertTrue("Delivery resyncs the visible slider/value", pick.contains("speechRateBinding?.sync()"))
        assertTrue("the binding exposes programmatic sync", settings.contains("return SeekBinding(seek, sync)"))
        // Programmatic sync sets progress and renders; only fromUser writes the pref.
        val floatBind = settings.substringAfter("private fun bindFloatSeekBar(")
            .substringBefore("private fun snapInt")
        assertTrue(floatBind.contains("seek.progress = p"))
        assertTrue(floatBind.contains("if (!fromUser) return"))
    }

    @Test
    fun releasingOrAdjustingTheSliderWithoutTouchPreviewsTheVoiceOnce() {
        val rangeBind = settings.substringAfter("private fun bindRangedSeekBar(")
            .substringBefore("private fun snapInt")
        assertTrue("onStopTrackingTouch invokes the release callback",
            rangeBind.contains("override fun onStopTrackingTouch(s: SeekBar)") &&
                rangeBind.contains("onRelease?.invoke()"))
        assertTrue("touch drags mark tracking so ticks do not preview",
            rangeBind.contains("var tracking = false") &&
                rangeBind.contains("override fun onStartTrackingTouch(s: SeekBar) { tracking = true }"))
        assertTrue("keyboard/switch/TalkBack adjustments preview without touch tracking",
            rangeBind.contains("if (!tracking) onRelease?.invoke()"))
        assertTrue("the speed slider previews on release", settings.contains("onRelease = { previewVoice() }"))
        val speed = settings.substringAfter("private fun bindSpeechRate()").substringBefore("private fun speechRateLabel")
        assertFalse("the slider must not preview on every drag tick", speed.contains("onProgressChanged"))
    }

    @Test
    fun roundingAndLabelFormattingMatchThePolicyOnEveryGridValue() {
        assertEquals(13, SpeechRateControl.STEPS)
        assertEquals(SpeechRate.MIN, SpeechRateControl.rateAt(0))
        assertEquals(SpeechRate.MAX, SpeechRateControl.rateAt(SpeechRateControl.STEPS))
        assertEquals("half-up rounds to the nearest 0.1", 5, SpeechRateControl.progressOf(1.15f))
        assertEquals(1.2f, SpeechRateControl.rateAt(5))
        assertEquals(3, SpeechRateControl.progressOf(1.04f))
        assertEquals(1.0f, SpeechRateControl.rateAt(3))
        assertEquals("clamps high", SpeechRateControl.STEPS, SpeechRateControl.progressOf(9f))
        assertEquals("clamps low", 0, SpeechRateControl.progressOf(0.1f))
        assertEquals("1.3×", SpeechRateControl.label(1.3f, "en"))
        assertEquals("1,3×", SpeechRateControl.label(1.3f, "fr"))
        assertEquals("1,3×", SpeechRateControl.label(1.3f, "es"))
        assertEquals("1.2×", SpeechRateControl.label(1.15f, "en"))

        // Displayed = stored = effective at WARM for every slider position.
        var tenths = 7
        while (tenths <= 20) {
            val progress = tenths - 7
            val rate = SpeechRateControl.rateAt(progress)
            assertEquals(tenths / 10f, rate, 1e-4f)
            assertEquals(progress, SpeechRateControl.progressOf(rate))
            val stored = SpeechRate.format(rate)
            assertEquals(rate, SpeechRate.parse(stored), 0f)
            assertEquals(SpeechRateControl.label(rate, "en"), "${stored}×")
            assertEquals("Supertonic WARM/base 1", rate,
                SpeechRate.supertonicSpeed(stored, "system", VoiceMood.WARM, TtsProfiles.SUPERTONIC.speechRateBase), 1e-5f)
            assertEquals("System WARM/base 1", rate,
                SpeechRate.systemSpeechFor(stored, "system", TtsProfiles.SYSTEM.speechRateBase).speed, 1e-5f)
            tenths++
        }
    }

    @Test
    fun deliveryPresetsLandOnTheSliderGrid() {
        assertEquals(3, SpeechRateControl.progressOf(SpeechRate.NATURAL))
        assertEquals(4, SpeechRateControl.progressOf(SpeechRate.BRIGHT))
        assertEquals(2, SpeechRateControl.progressOf(SpeechRate.DEEP))
        assertEquals(SpeechRate.NATURAL, SpeechRateControl.rateAt(SpeechRateControl.progressOf(SpeechRate.presetFor("system"))))
        assertEquals(SpeechRate.BRIGHT, SpeechRateControl.rateAt(SpeechRateControl.progressOf(SpeechRate.presetFor("bright"))))
        assertEquals(SpeechRate.DEEP, SpeechRateControl.rateAt(SpeechRateControl.progressOf(SpeechRate.presetFor("deep"))))
    }

    @Test
    fun theSpeedRowAndItsHintExistInAllThreeLocales() {
        for (locale in listOf("values", "values-fr", "values-es")) {
            val table = strings(locale)
            for (key in listOf(
                "hv_ui_speech_rate", "hv_s_speech_rate_default", "hv_s_speech_rate_value",
                "hv_s_speech_rate_label", "hv_s_speech_rate_range", "hv_s_speech_rate_a11y",
                "hv_hint_row_speech_rate",
            )) assertNotNull("$locale missing $key", table[key])
        }
        assertEquals("Speech playback speed", strings("values")["hv_ui_speech_rate"])
        assertTrue(strings("values-fr").getValue("hv_ui_speech_rate") != "Speech playback speed")
        assertTrue(strings("values-es").getValue("hv_ui_speech_rate") != "Speech playback speed")
    }

    @Test
    fun theProviderSeamStillCarriesTheBaseFactorAndSystemIgnoresMood() {
        assertEquals(1.0f, TtsProfiles.SUPERTONIC.speechRateBase, 0f)
        assertEquals(1.0f, TtsProfiles.SYSTEM.speechRateBase, 0f)
        val sherpa = File("src/main/java/com/hermesvox/SherpaTts.kt").readText()
        assertTrue("Supertonic passes the provider base through the #651 seam",
            sherpa.contains("SpeechRate.supertonicSpeed(storedRate, register, m, p.speechRateBase)"))
        val warm = File("src/main/java/com/hermesvox/WarmTts.kt").readText()
        assertTrue("System passes its provider base through the #651 seam",
            warm.contains("SpeechRate.systemSpeechFor(") && warm.contains("profile.speechRateBase"))
        // Mood never enters the System TTS math: the system policy has no mood parameter.
        assertFalse(Regex("""systemSpeechFor\([^)]*mood""").containsMatchIn(warm))
    }
}
