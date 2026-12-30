package com.hermesvox

import com.hermesvox.core.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * #528 LOC0–LOC2: the 0.11 localisation foundation — one resolver with the `auto` sentinel
 * and migration path, recognition following locale (existing `stt_language` values kept),
 * voice capability declarations that only warn, and the contract's structural rules.
 */
class LocalisationTest {

    // ---- C1/C2/C3: the resolver, supported set and auto sentinel --------------------

    @Test fun the_supported_set_is_english_french_spanish_with_english_fallback() {
        assertEquals(listOf("en", "fr", "es"), AppLocale.SUPPORTED)
        assertEquals(listOf("auto", "en", "fr", "es"), AppLocale.CHOICES)
        assertEquals("en", AppLocale.FALLBACK)
        // auto follows the first supported device language, whatever its region.
        assertEquals("fr", AppLocale.resolve(AppLocale.AUTO, "fr-FR"))
        assertEquals("es", AppLocale.resolve("auto", "es_ES"))
        assertEquals("fr", AppLocale.resolve("auto", listOf("de-DE", "fr-CA", "en-US")))
        // no supported device language -> English.
        assertEquals("en", AppLocale.resolve("auto", listOf("de-DE", "it-IT")))
        assertEquals("en", AppLocale.resolve(null, emptyList()))
        // an explicit override wins over the device.
        assertEquals("en", AppLocale.resolve("en", "fr-FR"))
        assertEquals("fr", AppLocale.resolve("fr-FR", "en-US"))
        assertEquals("es", AppLocale.resolve("ES", "en-US"))
        // unsupported explicit values fall back to English, never to another device locale.
        assertEquals("en", AppLocale.resolve("de", "fr-FR"))
        assertEquals("en", AppLocale.localeOf("ja").language)
    }

    @Test fun migration_writes_auto_once_normalises_tags_and_keeps_valid_overrides() {
        val fresh = FakeSharedPreferences()
        AppLocale.migrate(fresh)
        assertEquals("auto", fresh.getString(AppLocale.KEY, null))
        // Idempotent: a second run leaves a valid stored choice alone.
        fresh.edit().putString(AppLocale.KEY, "fr").apply()
        AppLocale.migrate(fresh)
        assertEquals("fr", fresh.getString(AppLocale.KEY, null))

        val tag = FakeSharedPreferences()
        tag.edit().putString(AppLocale.KEY, "fr-FR").apply()
        AppLocale.migrate(tag)
        assertEquals("fr", tag.getString(AppLocale.KEY, null))

        val unknown = FakeSharedPreferences()
        unknown.edit().putString(AppLocale.KEY, "de").apply()
        AppLocale.migrate(unknown)
        assertEquals("auto", unknown.getString(AppLocale.KEY, null))
    }

    // ---- C4: recognition follows locale, existing stt_language values stay valid ----

    @Test fun stt_language_existing_values_are_preserved_and_auto_follows_the_ui_locale() {
        // Missing key / auto -> the resolved UI locale.
        assertEquals("fr", SttLanguage.effectiveCode(null, "fr"))
        assertEquals("es", SttLanguage.effectiveCode(SttLanguage.AUTO, "es"))
        assertEquals("en", SttLanguage.effectiveCode(" auto ", "en"))
        // Every existing stored value survives unchanged, including "" (Whisper auto-detect).
        assertEquals("", SttLanguage.effectiveCode("", "fr"))
        for (code in listOf("fr", "en", "es", "de", "it")) {
            assertEquals(code, SttLanguage.effectiveCode(code, "es"))
        }
        // The existing choices still pass through ModelCatalog.whisperLanguage untouched.
        for (choice in SttLanguage.CHOICES) {
            for (id in listOf("whisper-tiny-multi", "whisper-base-multi", "whisper-small-multi")) {
                assertEquals("$id / '${choice.code}'", choice.code,
                    ModelCatalog.whisperLanguage(id, " ${choice.code.uppercase()} "))
            }
        }
        // English-only models still decode English only.
        assertEquals("en", ModelCatalog.whisperLanguage("whisper-base", "fr"))
    }

    @Test fun stt_language_migration_only_fills_a_missing_key() {
        val fresh = FakeSharedPreferences()
        SttLanguage.migrate(fresh)
        assertEquals(SttLanguage.AUTO, fresh.getString(ModelCatalog.KEY_STT_LANGUAGE, null))

        val explicitAutoDetect = FakeSharedPreferences()
        explicitAutoDetect.edit().putString(ModelCatalog.KEY_STT_LANGUAGE, "").apply()
        SttLanguage.migrate(explicitAutoDetect)
        assertEquals("a stored auto-detect value is not rewritten", "",
            explicitAutoDetect.getString(ModelCatalog.KEY_STT_LANGUAGE, null))

        val explicitFrench = FakeSharedPreferences()
        explicitFrench.edit().putString(ModelCatalog.KEY_STT_LANGUAGE, "fr").apply()
        SttLanguage.migrate(explicitFrench)
        assertEquals("fr", explicitFrench.getString(ModelCatalog.KEY_STT_LANGUAGE, null))
    }

    @Test fun english_only_mismatch_resolves_auto_against_the_app_locale() {
        assertTrue(SttLanguage.englishOnlyMismatch("whisper-base", "", SttLanguage.AUTO, "fr"))
        assertFalse(SttLanguage.englishOnlyMismatch("whisper-base", "", SttLanguage.AUTO, "en"))
        // A stored "" remains Whisper auto-detect, not a language mismatch.
        assertFalse(SttLanguage.englishOnlyMismatch("whisper-base", "", "", "fr"))
    }

    @Test fun both_hard_coded_locale_sites_now_use_the_resolver() {
        val warm = File("src/main/java/com/hermesvox/WarmTts.kt").readText()
        val voice = File("src/main/java/com/hermesvox/VoiceController.kt").readText()
        assertFalse("WarmTts must not hard-code Locale.US", warm.contains("Locale.US"))
        assertTrue(warm.contains("AppLocale.locale(context)"))
        assertFalse("platform recogniser must not hard-code Locale.US", voice.contains("Locale.US"))
        assertTrue(voice.contains("AppLocale.languageTag(context)"))
        assertTrue(voice.contains("RecognizerIntent.EXTRA_LANGUAGE"))
    }

    @Test fun the_api_level_paths_are_covered_for_device_locales_and_per_app_locales() {
        val locale = File("src/main/java/com/hermesvox/AppLocale.kt").readText()
        assertTrue("API 33 LocaleManager path", locale.contains("Build.VERSION.SDK_INT >= 33"))
        assertTrue(locale.contains("LocaleManager"))
        assertTrue("pre-33 AppCompat backport", locale.contains("AppCompatDelegate.setApplicationLocales"))
        assertTrue("device locale list from Configuration.locales", locale.contains("configuration.locales"))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:localeConfig=\"@xml/locales_config\""))
        val config = File("src/main/res/xml/locales_config.xml").readText()
        for (lang in AppLocale.SUPPORTED) assertTrue(config.contains("android:name=\"$lang\""))
    }

    // ---- C5: voice capability declarations warn only -------------------------------

    @Test fun the_voice_capability_set_includes_piper_supertonic_and_system() {
        assertEquals(listOf("piper", "supertonic", "system"), VoiceCapability.ENGINES)
        assertEquals(VoiceCapability.ENGINES.toSet(), TtsPolicy.capabilities().keys)
        assertEquals(VoiceCapability.ENGINES.toSet(), TtsPolicy.capabilities().keys)
        // Piper is in the set with its per-voice capability, alongside Supertonic and system.
        assertTrue(VoiceCapability.supports("piper", "en"))
        assertFalse(VoiceCapability.supports("piper", "fr"))
        assertTrue(VoiceCapability.supports("piper-siwis", "fr"))
        assertFalse(VoiceCapability.supports("piper-tom", "es"))
        assertTrue(VoiceCapability.supports("supertonic", "fr"))
        assertTrue(VoiceCapability.supports("supertonic", "es"))
        assertTrue(VoiceCapability.supports("system", "fr"))
    }

    @Test fun a_language_mismatch_only_warns_and_never_changes_the_voice_plan() {
        assertNull(VoiceCapability.warning("piper", "en"))
        assertNull(VoiceCapability.warning("supertonic", "es"))
        assertNull(VoiceCapability.warning("system", "fr"))
        val warning = VoiceCapability.warning("piper", "fr")
        assertNotNull(warning)
        assertTrue(warning!!.startsWith("event=voice-language-mismatch"))
        assertEquals(warning, TtsPolicy.languageWarning("piper", "fr"))
        // The plan still speaks with the selected voice; mismatch does not block or rewrite it.
        val plan = TtsPolicy.plan("piper", modelInstalled = true, engineReady = true,
            engineIssue = "", systemReady = true)
        assertEquals(TtsPlan.Action.SPEAK, plan.action)
        assertEquals("piper", plan.engine)
    }

    // ---- C6/C8/C9: resources, one surface, structural layout rules ------------------

    @Test fun the_contract_document_has_all_nine_clauses() {
        val doc = File("../../docs/LOCALISATION.md").readText()
        for (n in 1..9) assertTrue("C$n missing", doc.contains("## C$n —"))
        assertTrue(doc.contains("English, French and Spanish"))
        assertTrue(doc.contains("auto"))
        assertTrue(doc.contains("Piper, Supertonic and system"))
        assertTrue(doc.contains("scripts/localisation-baseline.json"))
    }

    @Test fun approval_and_wait_share_one_card_surface() {
        val layout = File("src/main/res/layout/activity_main.xml").readText()
        assertEquals(1, Regex("@\\+id/approval_card").findAll(layout).count())
        val main = File("src/main/java/com/hermesvox/MainActivity.kt").readText()
        val onApproval = main.substringAfter("override fun onApproval(prompt: ApprovalPrompt)")
            .substringBefore("override fun onApprovalResolved")
        val onWait = main.substringAfter("override fun onWaitPrompt(card: WaitPromptCard)")
            .substringBefore("override fun onWaitPromptResolved")
        assertTrue(onApproval.contains("approvalCard.visibility = View.VISIBLE"))
        assertTrue(onWait.contains("approvalCard.visibility = View.VISIBLE"))
        assertTrue(onApproval.contains("buildApprovalButtons(prompt)"))
        assertTrue(onWait.contains("buildWaitButtons(card)"))
    }

    @Test fun translated_labels_use_structural_layout_rules_not_character_caps() {
        val layoutDir = File("src/main/res/layout")
        for (file in layoutDir.listFiles { f -> f.name.endsWith(".xml") }!!) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val all = doc.getElementsByTagName("*")
            for (i in 0 until all.length) {
                val e = all.item(i) as org.w3c.dom.Element
                assertFalse("${file.name} ${e.tagName} has maxLength",
                    e.hasAttribute("android:maxLength"))
                val tag = e.tagName
                val id = e.getAttribute("android:id")
                val text = e.getAttribute("android:text")
                val translated = text.startsWith("@string/") || text.any { it.isLetter() }
                // Fixed squares are glyph targets (help chips, call/settings buttons); a
                // translated label must wrap or share width by weight instead.
                if ((tag == "TextView" || tag == "Button" || tag == "EditText") &&
                    translated && !id.contains("help_")) {
                    val width = e.getAttribute("android:layout_width")
                    assertTrue("${file.name} ${e.tagName} fixed width '$width' for '$text'",
                        width.isEmpty() || width in setOf("wrap_content", "match_parent", "0dp"))
                }
            }
        }
        // The new language row carries its own description line in resources, no new literal.
        val settings = File("src/main/res/layout/activity_settings.xml").readText()
        assertTrue(settings.contains("android:id=\"@+id/row_app_language\""))
        assertTrue(settings.contains("android:text=\"@string/hv_app_language\""))
        assertTrue(settings.contains("android:text=\"@string/hv_app_language_hint\""))
        assertTrue(File("src/main/res/values-fr/strings.xml").isFile)
        assertTrue(File("src/main/res/values-es/strings.xml").isFile)
    }
}
