package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.11 Alpha slide-out localisation: every visible string in the panel path (the panel
 * chrome, [AlphaGate.FeatureSet] label/blurb and the hardware-check advice) resolves from
 * string resources in en/fr/es, with no visible English literal left in the Kotlin path.
 */
class AlphaLocalisationTest {

    private val src = File("src/main/java/com/hermesvox")

    private fun source(name: String) = File(src, name).readText()

    private fun keysIn(source: String): List<String> =
        Regex("""R\.string\.([a-z0-9_]+)""").findAll(source).map { it.groupValues[1] }.toList()

    private fun panelPathKeys(): Set<String> {
        val keys = LinkedHashSet<String>()
        keys += keysIn(source("AlphaPanel.kt"))
        keys += keysIn(source("AlphaGate.kt"))
        keys += keysIn(source("HardwareCheck.kt"))
        for (set in AlphaGate.FeatureSet.entries) {
            keys += set.labelKey
            keys += set.blurbKey
        }
        return keys
    }

    @Test fun alphaPanelAndFeatureSetCopyResolveInFrenchAndSpanish() {
        val en = TestStrings.table("en")
        val fr = TestStrings.table("fr")
        val es = TestStrings.table("es")
        for (key in panelPathKeys()) {
            for ((tag, table) in listOf("en" to en, "fr" to fr, "es" to es)) {
                assertTrue("$tag is missing $key", key in table)
                assertTrue("$tag:$key is blank", table.getValue(key).isNotBlank())
            }
            assertNotEquals("fr:$key is still English", en.getValue(key), fr.getValue(key))
            assertNotEquals("es:$key is still English", en.getValue(key), es.getValue(key))
        }

        assertEquals("ALPHA FEATURES", en.getValue("hv_alpha_title"))
        assertEquals("FONCTIONS ALPHA", fr.getValue("hv_alpha_title"))
        assertEquals("FUNCIONES ALFA", es.getValue("hv_alpha_title"))
        assertTrue(fr.getValue("hv_alpha_close").contains("fonctions alpha"))
        assertTrue(es.getValue("hv_alpha_close").contains("funciones alfa"))
        assertTrue(fr.getValue("hv_alpha_intro").isNotBlank())
        assertTrue(es.getValue("hv_alpha_intro").isNotBlank())
        assertEquals("Presence", en.getValue("hv_alpha_set_presence_label"))
        assertEquals("Présence", fr.getValue("hv_alpha_set_presence_label"))
        assertEquals("Presencia", es.getValue("hv_alpha_set_presence_label"))
        assertTrue(fr.getValue("hv_alpha_set_presence_blurb").contains("300 Mo"))
        assertTrue(es.getValue("hv_alpha_set_presence_blurb").contains("300 MB"))
        assertTrue(fr.getValue("hv_alpha_switch_cd").contains("%1\$s"))
        assertTrue(es.getValue("hv_alpha_switch_cd").contains("%1\$s"))
    }

    @Test fun alphaPanelBindsChromeAndSetCopyFromResources() {
        val panel = source("AlphaPanel.kt")
        for (key in listOf(
            "hv_alpha_title", "hv_alpha_close", "hv_alpha_intro",
            "hv_alpha_switch_cd", "hv_alpha_set_presence_label", "hv_alpha_set_presence_blurb",
        )) {
            assertTrue("AlphaPanel must bind R.string.$key", panel.contains("R.string.$key"))
        }
        assertTrue(panel.contains("set.labelKey"))
        assertTrue(panel.contains("set.blurbKey"))
        assertTrue(panel.contains("act.getString(R.string.hv_alpha_switch_cd, label)"))
    }

    @Test fun hardwareCheckAdviceAndFirstRunResolveLocalisedResources() {
        val carries = Store().also { HardwareCheck.runOnce(it, 7_680, 4_096) }
        for ((locale, phrase) in listOf(
            "en" to "meets Presence's bar",
            "fr" to "atteint le seuil de Présence",
            "es" to "cumple el requisito de Presencia",
        )) {
            val copy = HardwareCheck.Copy { key -> TestStrings.value(locale, key) }
            val line = HardwareCheck.advice(carries, locale, copy)
            assertTrue("$locale advice missing", line != null && line.contains(phrase))
        }
        val low = Store().also { HardwareCheck.runOnce(it, 5_600, 3_000) }
        val firstFr = HardwareCheck.firstRunLine(
            low, "fr", HardwareCheck.Copy { key -> TestStrings.value("fr", key) })
        val firstEs = HardwareCheck.firstRunLine(
            low, "es", HardwareCheck.Copy { key -> TestStrings.value("es", key) })
        assertTrue(firstFr, firstFr.contains("Paramètres → Fonctions alpha → Présence"))
        assertTrue(firstEs, firstEs.contains("Ajustes → Funciones alfa → Presencia"))
    }

    @Test fun noVisibleEnglishLiteralRemainsInTheAlphaPanelPath() {
        val visibleEnglish = listOf(
            "ALPHA FEATURES", "Close alpha features", "Unfinished features, for testers",
            "Presence stays off until you select it",
            "The being on the phone", "it speaks its own short lines while your agent works",
            "This phone meets Presence's bar", "This phone has",
            "Settings → Alpha features → Presence",
            "Presence could not start on this phone on its first call",
            "the being's own voice on your phone",
        )
        for (name in listOf("AlphaPanel.kt", "AlphaGate.kt", "HardwareCheck.kt")) {
            val code = source(name)
                .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ")
                .replace(Regex("""//[^\n]*"""), " ")
                .lines().filter { "VoxLog." !in it }.joinToString("\n")
            for (text in visibleEnglish) {
                assertFalse("$name still hardcodes visible Alpha copy: $text", code.contains(text))
            }
            // Visible prose belongs in resources: no quoted literal with a word and whitespace
            // may remain outside comments/log templates in the panel path.
            val literals = Regex("""["]([^"]*)["]""").findAll(code).map { it.groupValues[1] }
            for (lit in literals) {
                if (lit.trim().startsWith("event=")) continue
                assertFalse(
                    "$name still has a hardcoded visible sentence literal: $lit",
                    lit.any { it.isWhitespace() } && lit.any { it.isLetter() },
                )
            }
        }
    }

    private class Store(val m: MutableMap<String, Any> = HashMap()) : HardwareCheck.Store {
        override fun contains(key: String) = m.containsKey(key)
        override fun getLong(key: String) = (m[key] as? Long) ?: -1L
        override fun getString(key: String) = m[key] as? String
        override fun putLong(key: String, value: Long) { m[key] = value }
        override fun putString(key: String, value: String) { m[key] = value }
        override fun putBoolean(key: String, value: Boolean) { m[key] = value }
    }
}
