package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The command menu follows the selected app language: every visible word resolves through
 * resource keys, all keys exist in en/fr/es, and no visible English command copy is baked
 * into the catalogue or its sheet.
 */
class CommandLocalisationTest {

    private val en = TestStrings.copy("en")
    private val fr = TestStrings.copy("fr")
    private val es = TestStrings.copy("es")

    @Test fun frenchAndSpanishCommandMenuCopyResolves() {
        val conversationFr = "Cette conversation"
        val conversationEs = "Esta conversación"
        assertEquals(conversationFr, fr.groupLabel(CommandCatalog.Group.CONVERSATION))
        assertEquals(conversationEs, es.groupLabel(CommandCatalog.Group.CONVERSATION))
        assertNotEquals(en.groupLabel(CommandCatalog.Group.CONVERSATION),
            fr.groupLabel(CommandCatalog.Group.CONVERSATION))
        assertNotEquals(en.groupLabel(CommandCatalog.Group.AGENT), fr.groupLabel(CommandCatalog.Group.AGENT))
        assertNotEquals(en.groupLabel(CommandCatalog.Group.AGENT), es.groupLabel(CommandCatalog.Group.AGENT))

        for (c in CommandCatalog.ALL + CommandCatalog.SHARE) {
            val englishEffect = en.effect(c)
            assertTrue("${c.name} has no English effect", englishEffect.isNotBlank())
            for ((tag, copy) in listOf("fr" to fr, "es" to es)) {
                val effect = copy.effect(c)
                assertTrue("$tag:${c.name} effect missing", effect.isNotBlank())
                assertNotEquals("$tag:${c.name} effect is still English", englishEffect, effect)
                if (c.costKey != null) {
                    val englishCost = en.cost(c)
                    val cost = copy.cost(c)
                    assertTrue("$tag:${c.name} cost missing", !cost.isNullOrBlank())
                    assertNotEquals("$tag:${c.name} cost is still English", englishCost, cost)
                }
            }
        }
        assertNotEquals(en.title(CommandCatalog.SHARE), fr.title(CommandCatalog.SHARE))
        assertNotEquals(en.title(CommandCatalog.SHARE), es.title(CommandCatalog.SHARE))

        for (state in CommandCatalog.RunState.values()) {
            if (state.labelKey == null) continue
            assertNotEquals("fr:${state.name}", en.stateLabel(state), fr.stateLabel(state))
            assertNotEquals("es:${state.name}", en.stateLabel(state), es.stateLabel(state))
        }
        val clear = CommandCatalog.find("/clear")!!
        assertNotEquals("fr still working",
            en.stateText(clear, CommandCatalog.RunState.RUNNING, Operations.LONG_MS),
            fr.stateText(clear, CommandCatalog.RunState.RUNNING, Operations.LONG_MS))
        assertNotEquals("es still working",
            en.stateText(clear, CommandCatalog.RunState.RUNNING, Operations.LONG_MS),
            es.stateText(clear, CommandCatalog.RunState.RUNNING, Operations.LONG_MS))
        assertNotEquals(en.fitsNow(), fr.fitsNow())
        assertNotEquals(en.fitsNow(), es.fitsNow())

        assertEquals("COMMANDES", fr.text(CommandCopy.SHEET_TITLE_KEY))
        assertEquals("COMANDOS", es.text(CommandCopy.SHEET_TITLE_KEY))
        assertNotEquals(en.text(CommandCopy.CLOSE_KEY), fr.text(CommandCopy.CLOSE_KEY))
        assertNotEquals(en.text(CommandCopy.CLOSE_KEY), es.text(CommandCopy.CLOSE_KEY))

        val helpFr = CommandCatalog.helpText(fr)
        assertTrue(helpFr.contains(conversationFr))
        assertTrue(helpFr.contains(fr.effect(CommandCatalog.find("/compress")!!)))
        val helpEs = CommandCatalog.helpText(es)
        assertTrue(helpEs.contains(conversationEs))
        assertTrue(helpEs.contains(es.effect(CommandCatalog.find("/compress")!!)))
    }

    @Test fun everyCommandMenuResourceKeyExistsInAllThreeLocales() {
        val keys = LinkedHashSet<String>()
        keys += CommandCatalog.Group.values().map { it.labelKey }
        for (c in CommandCatalog.ALL + CommandCatalog.SHARE) {
            keys += c.effectKey
            c.costKey?.let { keys += it }
            c.titleKey?.let { keys += it }
        }
        keys += CommandCatalog.RunState.values().mapNotNull { it.labelKey }
        keys += listOf(
            CommandCopy.SHEET_TITLE_KEY, CommandCopy.CLOSE_KEY,
            CommandCopy.STILL_WORKING_KEY, CommandCopy.FITS_NOW_KEY,
        )
        // Any resource referenced by the Android adapter must be in every locale too.
        val adapter = File("src/main/java/com/hermesvox/CommandCopyAndroid.kt").readText()
        keys += Regex("""R\.string\.([a-z0-9_]+)""").findAll(adapter).map { it.groupValues[1] }

        for (locale in listOf("en", "fr", "es")) {
            val table = TestStrings.table(locale)
            for (key in keys) {
                assertTrue("$locale is missing command string $key", table.containsKey(key))
                assertTrue("$locale:$key is blank", !table.getValue(key).isBlank())
            }
        }
        assertTrue("too few command resources checked: ${keys.size}", keys.size >= 24)
    }

    @Test fun noVisibleEnglishCommandCopyIsHardcoded() {
        val files = listOf(
            "CommandCatalog.kt", "CommandsSheet.kt", "CommandCopy.kt", "CommandCopyAndroid.kt",
        ).map { File("src/main/java/com/hermesvox/$it") }
        val visibleEnglish = listOf(
            "This conversation", "The agent",
            "Fold a long thread into a summary", "Older detail survives only in the summary",
            "Clear the screen; the agent keeps the thread",
            "Start a fresh thread; the agent forgets this one",
            "Pick up a thread the agent already has",
            "Choose the model the agent thinks with", "Switching starts a fresh thread",
            "Talk to another of this host's agents", "Switching starts a fresh conversation",
            "Reach the gateway again; a live call re-dials",
            "Whether the agent is up, and its version", "What each command does",
            "The clipboard, a file, or what another app shared",
            "Share with agent",
            "COMMANDS", "Close commands",
            "queued", "running…", "done", "failed", "still working…", "fits now",
        )
        for (file in files) {
            val source = file.readText()
            val code = source
                .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ")
                .replace(Regex("""//[^\n]*"""), " ")
                // Log lines are not visible copy and keep their stable English tokens.
                .lines().filter { "VoxLog." !in it }.joinToString("\n")
            for (text in visibleEnglish) {
                assertTrue("${file.name} still hardcodes visible command copy: $text",
                    !code.contains("\"$text\""))
            }
        }
    }
}
