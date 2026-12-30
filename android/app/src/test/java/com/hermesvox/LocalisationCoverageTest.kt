package com.hermesvox

import com.hermesvox.core.ApprovalChoices
import com.hermesvox.core.ApprovalCopy
import com.hermesvox.core.ApprovalRequest
import com.hermesvox.core.ApprovalVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.regex.Pattern

/**
 * #528 LOC3–LOC5: French and Spanish coverage for the covered surface, key parity between
 * resources, no fallback gaps in layouts/screens, per-locale speech intents and the locale
 * formatting rules. English stays the fallback and all existing English behaviour is pinned
 * by the foundation tests.
 */
class LocalisationCoverageTest {

    private val res = File("src/main/res")
    private val locales = listOf("values", "values-fr", "values-es")

    private fun strings(locale: String): Map<String, String> {
        val xml = File(res, "$locale/strings.xml").readText()
        val out = LinkedHashMap<String, String>()
        val m = Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(xml)
        for (x in m) out[x.groupValues[1]] = x.groupValues[2]
        return out
    }

    private fun placeholders(value: String): Set<String> =
        Regex("""%(?:\d+\$)?[sd]""").findAll(value).map { it.value }.toSet()

    @Test fun string_resources_have_full_key_and_placeholder_parity_for_all_three_locales() {
        val en = strings("values")
        val fr = strings("values-fr")
        val es = strings("values-es")
        assertTrue("the English table is the baseline", en.size > 500)
        assertEquals("French keys must match English", en.keys, fr.keys)
        assertEquals("Spanish keys must match English", en.keys, es.keys)
        for ((key, english) in en) {
            for ((tag, table) in listOf("fr" to fr, "es" to es)) {
                val value = table.getValue(key)
                assertTrue("$tag:$key must not be blank", value.isNotBlank())
                assertEquals("$tag:$key placeholders", placeholders(english), placeholders(value))
            }
        }
    }

    @Test fun covered_layouts_reference_only_present_resources_and_keep_only_pinned_literals() {
        val all = strings("values").keys
        val fr = strings("values-fr").keys
        val es = strings("values-es").keys
        // The test-pinned static labels (tests read the XML attribute verbatim); Settings
        // localises them at bind time from resources. Kept deliberately narrow.
        val pinned = setOf(
            "Hearing", "Voice &amp; sounds", "Presence", "Appearance", "Being",
            "Set Digital Assistant to Hermes Vox", "Command icon", "Clanker",
            "Keep presence warm while charging", "Commands", "00:00",
            "Density", "Speed", "Trail", "Hue", "Motion energy", "Glow / bloom",
            "100 % · 30–100 %", "1.0× · 0.5–1.8 ×", "0° · −180° … 180°",
            "1.0× · 0.5–1.6 ×", "1.0× · 0.4–1.6 ×", "the category's · 0–90 %",
        )
        for (name in listOf(
            "activity_main.xml", "activity_settings.xml", "activity_models.xml",
            "activity_onboarding.xml", "model_item.xml", "model_group_header.xml",
            "mtls_certificate.xml", "dialog_entity.xml")) {
            val layout = File(res, "layout/$name").readText()
            val refs = Regex("""@string/([A-Za-z0-9_]+)""").findAll(layout).map { it.groupValues[1] }
            for (r in refs) {
                assertTrue("$name references missing $r", r in all)
                assertTrue("$name: $r has no French resource", r in fr)
                assertTrue("$name: $r has no Spanish resource", r in es)
            }
            val literals = Regex("""android:(?:text|hint|contentDescription)="([^"]*)"""").findAll(layout)
                .map { it.groupValues[1] }
                .filter { it.isNotBlank() && !it.startsWith("@") && it.any { c -> c.isLetter() } }
                .toList()
            for (lit in literals) {
                assertTrue("$name still has an extracted-away literal: $lit", lit in pinned)
            }
        }
    }

    @Test fun covered_screens_have_translated_resources_not_english_fallbacks() {
        val en = strings("values")
        val fr = strings("values-fr")
        val es = strings("values-es")
        val samples = listOf(
            "hv_ui_approval_needed", "hv_ui_settings", "hv_ui_voicemodels",
            "hv_status_listening", "hv_status_working", "hv_status_approval_wait",
            "hv_wait_title", "hv_wait_question", "hv_wait_keep", "hv_wait_stop",
            "hv_approval_denied", "hv_approval_sending", "hv_s_soul_narration_on",
            "hv_models_subtitle", "hv_onboard_skip_title", "hv_voice_language_warning",
            "hv_s_restore_title", "hv_look_speed_title", "hv_hint_row_theme",
            "hv_hint_row_tts", "hv_hint_row_entity",
        )
        for (key in samples) {
            assertTrue("$key missing", key in en)
            assertNotEquals("fr:$key is still English", en.getValue(key), fr.getValue(key))
            assertNotEquals("es:$key is still English", en.getValue(key), es.getValue(key))
        }
    }

    @Test fun settings_hints_are_translated_for_every_hinted_row() {
        val fr = strings("values-fr")
        val es = strings("values-es")
        for (row in SettingsHints.HINTS.keys) {
            val key = "hv_hint_$row"
            assertTrue("French hint missing for $row", key in fr)
            assertTrue("Spanish hint missing for $row", key in es)
        }
    }

    @Test fun store_metadata_exists_in_french_and_spanish_with_the_disclaimer() {
        for (locale in listOf("fr-FR", "es-ES")) {
            val dir = File("../../fastlane/metadata/android/$locale")
            for (f in listOf("title.txt", "short_description.txt", "full_description.txt")) {
                val file = File(dir, f)
                assertTrue("$locale/$f missing", file.isFile && file.readText().isNotBlank())
            }
            val full = File(dir, "full_description.txt").readText()
            assertTrue("$locale disclaimer", full.contains("Nous Research"))
            assertTrue("$locale says independent", full.contains("indépendante") || full.contains("independiente"))
        }
        assertFalse("0.10.0 release note is not translated here",
            File("../../fastlane/metadata/android/fr-FR/changelogs/150.txt").exists())
    }

    // ---- per-locale speech intent (C7) ----------------------------------------------

    @Test fun er_intent_backchannels_and_barges_work_in_french_and_spanish() {
        for ((locale, holds) in listOf(
            "en" to listOf("take your time", "okay", "go on"),
            "fr" to listOf("prends ton temps", "d'accord", "vas-y", "continue"),
            "es" to listOf("tómate tu tiempo", "de acuerdo", "sigue", "dale"),
        )) {
            for (t in holds) {
                assertEquals("$locale '$t'", ErIntent.Route.HOLD_ONLY, ErIntent.classify(t, locale).route)
                assertFalse("$locale '$t' must not barge", ErIntent.isGenuineBarge(t, locale))
            }
        }
        for ((locale, barges) in listOf(
            "en" to listOf("never mind", "stop"),
            "fr" to listOf("laisse tomber", "arrête", "annule"),
            "es" to listOf("olvídalo", "para", "cancela"),
        )) {
            for (t in barges) {
                assertTrue("$locale '$t' should barge", ErIntent.isGenuineBarge(t, locale))
            }
        }
    }

    @Test fun semantic_endpoint_dangling_words_are_per_locale() {
        assertFalse(SemanticEndpoint.finished("et alors", "fr"))
        assertFalse(SemanticEndpoint.finished("y entonces", "es"))
        assertTrue(SemanticEndpoint.finished("il est parti", "fr"))
        assertTrue(SemanticEndpoint.finished("ya terminó", "es"))
        // English remains the default.
        assertFalse(SemanticEndpoint.finished("and then the"))
    }

    @Test fun approval_and_wait_voice_answers_are_understood_per_locale() {
        val choices = listOf("once", "session", "always", "deny")
        assertEquals("once", ApprovalVoice.resolve("approuve", choices, "fr"))
        assertEquals("once", ApprovalVoice.resolve("sí aprueba", choices, "es"))
        assertEquals("deny", ApprovalVoice.resolve("non merci", choices, "fr"))
        assertEquals("deny", ApprovalVoice.resolve("no gracias", choices, "es"))
        assertNull(ApprovalVoice.resolve("je ne suis pas sûr", choices, "fr"))
        assertNull(ApprovalVoice.resolve("no estoy seguro", choices, "es"))
        assertEquals(WaitPrompt.Answer.KEEP, WaitPrompt.resolve("continue", "fr"))
        assertEquals(WaitPrompt.Answer.KEEP, WaitPrompt.resolve("sigue esperando", "es"))
        assertEquals(WaitPrompt.Answer.STOP, WaitPrompt.resolve("arrête", "fr"))
        assertEquals(WaitPrompt.Answer.STOP, WaitPrompt.resolve("para", "es"))
    }

    @Test fun approval_and_wait_copy_is_localised_for_both_locales() {
        val req = ApprovalRequest("r1", "q1", "rm -rf /tmp/x", "recursive delete", "destructive", listOf("once", "deny"))
        for (locale in listOf("fr", "es")) {
            assertNotEquals("$locale approval line", req.line(), req.line(locale))
            assertNotEquals("$locale choice label", ApprovalChoices.label("once"), ApprovalChoices.label("once", locale))
            assertNotEquals("$locale spoken deny", ApprovalChoices.spoken("deny"), ApprovalChoices.spoken("deny", locale))
            assertNotEquals("$locale card title", WaitPromptCard().title, WaitPromptCard(locale).title)
            assertNotEquals("$locale card question", WaitPromptCard().question, WaitPromptCard(locale).question)
            assertNotEquals("$locale keep label", WaitPromptCard().label(WaitPrompt.Answer.KEEP),
                WaitPromptCard(locale).label(WaitPrompt.Answer.KEEP))
            assertNotEquals("$locale stopped line", WaitPrompt.LINE_STOPPED, WaitPrompt.lineStopped(locale))
        }
        assertTrue(req.line("fr").startsWith("Approuver"))
        assertTrue(req.line("es").startsWith("Aprobar"))
    }

    @Test fun repair_wait_checkin_and_filler_lines_have_french_and_spanish_variants() {
        for (locale in listOf("fr", "es")) {
            assertNotEquals("$locale repair", TurnRepair.LINE, TurnRepair.line(TurnRepair.REASON_EMPTY, false, locale))
            assertNotEquals("$locale uncertain", TurnRepair.LINE_UNCERTAIN,
                TurnRepair.line(TurnRepair.REASON_EMPTY, true, locale))
            val first = TurnWait.checkIn(15_000, 0, false, false, false, 60_000, locale)
            assertTrue("$locale check-in", first != null && first != TurnWait.LINE_FIRST)
            val filled = ErFillers.tick(
                nowMs = 15_000, mindStartedAt = 10_000, recentCount = 0,
                userGoneMs = 0, lagSaidCount = 0, preambleSaid = 0, locale = locale)
            assertTrue("$locale filler", filled.speak != null &&
                filled.speak != "my mind's a bit slow right now, give me a sec" &&
                filled.speak != "still working on it — one more moment" &&
                filled.speak != "this one's taking a little longer")
        }
    }

    // ---- units, decimals and labels follow the locale -------------------------------

    @Test fun numbers_sizes_and_rate_labels_follow_the_app_locale() {
        assertEquals("82,0 Mo", ModelRowState.sizeLabel(82.0, "fr"))
        assertEquals("82,0 MB", ModelRowState.sizeLabel(82.0, "es"))
        assertEquals("82.0 MB", ModelRowState.sizeLabel(82.0, "en"))
        assertEquals("1,5", AppText.decimal(1.5, "fr"))
        assertEquals("1,5", AppText.decimal(1.5, "es"))
        assertEquals("1.5", AppText.decimal(1.5, "en"))
        assertTrue(ModelProgress.waiting(120L * 1048576L, "fr").contains("120,0 Mo"))
        assertNotEquals(Backchannel.Rate.SPARSE.label, Backchannel.Rate.SPARSE.localizedLabel("fr"))
        assertNotEquals(Backchannel.Rate.SPARSE.label, Backchannel.Rate.SPARSE.localizedLabel("es"))
        assertNotEquals(SttLanguage.label("en"), SttLanguage.label("en", "fr"))
        assertNotEquals(MemoryBudget.delayLabel(2), MemoryBudget.delayLabel(2, "es"))
    }

    @Test fun no_new_hard_coded_locale_us_outside_formatting_boundaries() {
        val main = File("src/main/java/com/hermesvox")
        val offenders = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("Locale.US") }
            .map { it.name }.toList()
        // These are protocol/log/formatter boundaries, not UI language decisions.
        val allowed = setOf("ModelProgress.kt", "ModelRowState.kt", "HardwareCheck.kt",
            "VoxLog.kt", "CrashLog.kt", "ShareSurface.kt", "FileOffer.kt", "ModelRowState.kt",
            "Tailnet.kt", "FileServer.kt", "MtlsConfig.kt")
        val unexpected = offenders.filter { it !in allowed }
        assertTrue("unexpected Locale.US: $unexpected", unexpected.isEmpty())
    }
}
