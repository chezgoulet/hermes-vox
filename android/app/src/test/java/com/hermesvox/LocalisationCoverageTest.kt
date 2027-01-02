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

    @Test fun covered_layouts_reference_only_present_resources_and_no_longer_keep_visible_literals() {
        val all = strings("values").keys
        val fr = strings("values-fr").keys
        val es = strings("values-es").keys
        val layouts = File(res, "layout").listFiles { f -> f.name.endsWith(".xml") }!!.sortedBy { it.name }
        assertTrue("no layout files scanned", layouts.size >= 8)
        for (file in layouts) {
            val name = file.name
            val layout = file.readText()
            val refs = Regex("""@string/([A-Za-z0-9_]+)""").findAll(layout).map { it.groupValues[1] }
            for (r in refs) {
                assertTrue("$name references missing $r", r in all)
                assertTrue("$name: $r has no French resource", r in fr)
                assertTrue("$name: $r has no Spanish resource", r in es)
            }
            // Symbols, punctuation and numeric runtime defaults may stay literal; any
            // visible word must come from a string resource.
            val literals = Regex("""android:(?:text|hint|contentDescription)="([^"]*)"""").findAll(layout)
                .map { it.groupValues[1] }
                .filter { it.isNotBlank() && !it.startsWith("@") && it.any { c -> c.isLetter() } }
                .toList()
            for (lit in literals) {
                assertTrue("$name still has a hardcoded visible word: $lit", false)
            }
        }
    }

    @Test fun no_resource_or_layout_keeps_a_double_escaped_ampersand() {
        val files = File("src/main").walkTopDown()
            .filter { it.isFile && it.extension == "xml" }
            .toList()
        assertTrue("no XML resources scanned", files.size >= 20)
        for (f in files) {
            assertTrue("${f.path} still has &amp;amp;", !f.readText().contains("&amp;amp;"))
        }
    }

    @Test fun french_uses_parametres_not_reglages_for_the_app_settings_screen() {
        val fr = strings("values-fr")
        assertEquals("Paramètres", fr.getValue("hv_ui_settings"))
        assertEquals("Paramètres", fr.getValue("hv_settings_title"))
        assertTrue(fr.getValue("hv_ui_android_s_digital_assistant_settings").contains("Paramètres"))
        assertEquals("Paramètres rétablis", fr.getValue("hv_settings_alerts"))
        for ((key, value) in fr) {
            assertFalse("fr:$key still says Réglages", value.contains("Réglages"))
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
            "hv_hint_row_tts", "hv_hint_row_entity", "hv_s_presence_warm_title",
            "hv_s_speech_summary", "hv_s_tts_summary",
            "hv_shelf_hearing_title", "hv_shelf_hearing_blurb",
            "hv_shelf_voice_title", "hv_shelf_voice_blurb",
            "hv_shelf_being_title", "hv_shelf_being_blurb",
            "hv_shelf_other_title", "hv_shelf_other_blurb",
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

    @Test fun semantic_endpoint_decision_path_receives_the_locale() {
        val e = SemanticEndpoint.Eagerness.BALANCED
        // The production path: decide/probability and the EndpointWatch wiring, not only
        // finished(). A French/Spanish turn that trails off on a dangling word must not be
        // committed at the finished-sentence threshold (400 ms + stability 300 ms).
        assertTrue(SemanticEndpoint.probability(400, "je viens et", 400, e, "fr") < 1f)
        assertTrue(SemanticEndpoint.probability(400, "vamos y", 400, e, "es") < 1f)
        assertNotEquals(SemanticEndpoint.Verdict.FINAL,
            SemanticEndpoint.decide(400, "je viens et", 400, e, "fr"))
        assertNotEquals(SemanticEndpoint.Verdict.FINAL,
            SemanticEndpoint.decide(400, "vamos y", 400, e, "es"))
        // English still commits a finished sentence on the production path.
        assertEquals(SemanticEndpoint.Verdict.FINAL,
            SemanticEndpoint.decide(600, "what time is it", 600, e, "en"))

        val french = EndpointWatch(e, "fr")
        french.onSpeech(1_000L)
        french.onPartial("je viens et", 1_100L)
        assertNotEquals(SemanticEndpoint.Verdict.FINAL, french.verdict(400L, 1_450L))
        val spanish = EndpointWatch(e, "es")
        spanish.onSpeech(1_000L)
        spanish.onPartial("vamos y", 1_100L)
        assertNotEquals(SemanticEndpoint.Verdict.FINAL, spanish.verdict(400L, 1_450L))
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
        assertEquals(Overlap.Kind.BACKCHANNEL, Overlap.classify("prends ton temps", "fr"))
        assertEquals(Overlap.Kind.BACKCHANNEL, Overlap.classify("tomate tu tiempo", "es"))
    }

    @Test fun live_call_sites_wire_the_resolved_locale_into_helpers() {
        val voice = File("src/main/java/com/hermesvox/VoiceController.kt").readText()
        assertTrue("on-device approval voice must pass the resolved locale",
            voice.contains("ApprovalVoice.resolve(said, request.choices, AppLocale.current(context))"))
        assertTrue("platform approval voice must pass the resolved locale",
            voice.contains("ApprovalVoice.resolve(text, request.choices, AppLocale.current(context))"))
        assertTrue("barge carry classification must pass the resolved locale",
            voice.contains("Overlap.classify(cleaned, AppLocale.current(context))"))
        assertTrue("wait voice must pass the resolved locale",
            voice.contains("WaitPrompt.resolve(text, AppLocale.current(context))"))

        val overlap = File("src/main/java/com/hermesvox/Overlap.kt").readText()
        assertTrue("Overlap.classify needs a locale parameter",
            overlap.contains("fun classify(heard: String?, locale: String = AppLocale.FALLBACK)"))
        assertTrue("Overlap must thread the locale into ErIntent",
            overlap.contains("ErIntent.classify(t, locale)"))

        val settings = File("src/main/java/com/hermesvox/SettingsActivity.kt").readText()
        for (snippet in listOf(
            "MemoryBudget.kvLabel(tokens, locale)",
            "MemoryBudget.unloadLabel(unloadChecked, locale)",
            "MemoryBudget.unloadLabel(on, locale)",
            "MemoryBudget.delayLabel(delayMin, locale)",
            "MemoryBudget.delayLabel(0, locale)",
            "MemoryBudget.delayLabel(it, locale)",
            "MemoryBudget.hearsLabel(hearsOn, locale)",
            "MemoryBudget.hearsLabel(on, locale)",
            "MemoryBudget.lazyLabel(lazyOn, locale)",
            "MemoryBudget.lazyLabel(on, locale)",
            "MemoryBudget.idleOpenLabel(openMin, locale)",
            "MemoryBudget.idleOpenLabel(it, locale)",
            "SttLanguage.choices(locale)",
            "SttLanguage.label(codes[which], locale)",
            "SttLanguage.label(prefs.getString(ModelCatalog.KEY_STT_LANGUAGE, SttLanguage.AUTO),",
            "SttLanguage.label(code, locale)",
            "ModelRowState.sizeLabel(sibling.sizeMB, locale)",
            "VoxThreads.label(prefs.getInt(VoxThreads.PREF, VoxThreads.AUTO), AppLocale.current(this, prefs))",
        )) {
            assertTrue("SettingsActivity missing localised call: $snippet", settings.contains(snippet))
        }
        for (snippet in listOf(
            "SttLanguage.CHOICES.map",
            "MemoryBudget.kvLabel(tokens)",
            "MemoryBudget.unloadLabel(unloadChecked)",
            "MemoryBudget.delayLabel(delayMin)",
            "MemoryBudget.hearsLabel(hearsOn)",
            "MemoryBudget.lazyLabel(lazyOn)",
            "MemoryBudget.idleOpenLabel(openMin)",
            "ModelRowState.sizeLabel(sibling.sizeMB)",
            "VoxThreads.label(prefs.getInt(VoxThreads.PREF, VoxThreads.AUTO))",
            "SttLanguage.label(codes[which])",
        )) {
            assertFalse("SettingsActivity still has an unwired call: $snippet", settings.contains(snippet))
        }

        val downloads = File("src/main/java/com/hermesvox/ModelDownloadService.kt").readText()
        assertTrue("download notification must resolve the app locale",
            downloads.contains("val locale = AppLocale.current(this)"))
        for (snippet in listOf(
            "ModelProgress.fetching(st.done, st.total, locale)",
            "ModelProgress.waiting(st.done, locale)",
            "ModelProgress.verifying(locale)",
            "ModelProgress.unpacking(locale)",
            "ModelProgress.paused(st.done, st.reason, locale)",
            "getString(R.string.hv_dl_pause)",
            "getString(R.string.hv_dl_starting)",
            "getString(R.string.hv_dl_preparing)",
        )) {
            assertTrue("ModelDownloadService missing localised text: $snippet", downloads.contains(snippet))
        }
        assertFalse("download notification still hardcodes Pause", downloads.contains("\"Pause\""))
        assertFalse("download notification still hardcodes Starting", downloads.contains("\"Starting…\""))

        val main = File("src/main/java/com/hermesvox/MainActivity.kt").readText()
        assertTrue("Commands content description must be rebound from resources",
            main.contains("contentDescription = getString(R.string.hv_commands)"))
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
        for (on in listOf(true, false)) {
            assertNotEquals("fr warm label on=$on",
                MemoryBudget.warmChargingLabel(on), MemoryBudget.warmChargingLabel(on, "fr"))
            assertNotEquals("es warm label on=$on",
                MemoryBudget.warmChargingLabel(on), MemoryBudget.warmChargingLabel(on, "es"))
        }
    }

    @Test fun covered_shelf_settings_and_warm_row_bindings_use_localised_resources() {
        val models = File("src/main/java/com/hermesvox/ModelsActivity.kt").readText()
        for (key in listOf("hv_shelf_hearing_title", "hv_shelf_voice_title",
            "hv_shelf_being_title", "hv_shelf_hearing_blurb", "hv_shelf_voice_blurb",
            "hv_shelf_being_blurb")) {
            assertTrue("ModelsActivity must bind $key", models.contains("R.string.$key"))
        }
        val settings = File("src/main/java/com/hermesvox/SettingsActivity.kt").readText()
        assertTrue(settings.contains("R.id.title_presence_warm_charging"))
        assertTrue(settings.contains("R.string.hv_s_presence_warm_title"))
        assertTrue(settings.contains("R.string.hv_s_speech_summary"))
        assertTrue(settings.contains("R.string.hv_s_tts_summary"))
        val layout = File(res, "layout/activity_settings.xml").readText()
        assertTrue(layout.contains("android:id=\"@+id/title_presence_warm_charging\""))
    }

    @Test fun locale_intent_vocabularies_fit_the_three_word_match_cap() {
        for (locale in listOf("fr", "es")) {
            val lists = listOf(
                ApprovalVoice.denyWords(locale), ApprovalVoice.approveWords(locale),
                ApprovalVoice.negationWords(locale), ApprovalVoice.questionWords(locale),
            )
            for (phrase in lists.flatten()) {
                assertTrue("$locale '$phrase' exceeds MAX_WORDS",
                    phrase.split(' ').size <= ApprovalVoice.MAX_WORDS)
            }
        }
    }

    @Test fun no_new_hard_coded_locale_us_outside_formatting_boundaries() {
        val main = File("src/main/java/com/hermesvox")
        val offenders = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("Locale.US") }
            .map { it.name }.toList()
        // These are protocol/log/formatter boundaries, not UI language decisions.
        val allowed = setOf("CrashLog.kt", "FileOffer.kt", "FileServer.kt", "MtlsConfig.kt",
            "ShareSurface.kt", "Tailnet.kt", "VoxLog.kt")
        val unexpected = offenders.filter { it !in allowed }
        assertTrue("unexpected Locale.US: $unexpected", unexpected.isEmpty())
    }
}
