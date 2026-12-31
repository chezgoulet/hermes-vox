package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * #651: the sentence-aware chunker's shape, growth, resets, buffer-end dot handling and
 * delta-independence. The profile under test is the compiled Supertonic profile.
 */
class SpeechChunkerTest {

    private val profile = TtsProfiles.SUPERTONIC

    @Test
    fun first_chunk_is_short_a_complete_sentence_or_the_first_clause() {
        val shortSentence = "Bonjour tout le monde. La suite arrive après."
        val chunks = SpeechChunker(profile).chunkAll(shortSentence)
        assertEquals("Bonjour tout le monde.", chunks.first())
        assertTrue("first piece should be short: ${chunks.first()}", chunks.first().length <= profile.firstChunkTarget + 2)

        val clauseFirst = "Voici la première étape, puis la deuxième étape se termine ici."
        val clauses = SpeechChunker(profile).chunkAll(clauseFirst)
        assertEquals("Voici la première étape,", clauses.first())
        assertTrue("clause fallback must respect the minimum", clauses.first().length >= profile.minChunkChars)
    }

    @Test
    fun later_chunks_prefer_a_sentence_over_an_earlier_clause() {
        val text = "Bonjour tout le monde. Voici une phrase avec une virgule, puis la fin arrive ici."
        val chunks = SpeechChunker(profile).chunkAll(text)
        assertEquals(2, chunks.size)
        assertEquals("Bonjour tout le monde.", chunks[0])
        assertEquals("Voici une phrase avec une virgule, puis la fin arrive ici.", chunks[1])
    }

    @Test
    fun growth_is_bounded_by_the_profile_cap_and_resets_between_streams() {
        val long = "un texte sans aucune ponctuation qui continue encore et encore pendant longtemps " +
            "pour verifier la croissance bornee des morceaux successifs du discours"
        val chunker = SpeechChunker(profile)
        val chunks = chunker.chunkAll(long)
        assertTrue("expected several chunks: $chunks", chunks.size >= 3)
        assertTrue(
            "first chunk over the first target: <${chunks.first()}>",
            chunks.first().length <= profile.firstChunkTarget,
        )
        for (c in chunks) {
            assertTrue("chunk over max ${profile.maxChunkChars}: <$c>", c.length <= profile.maxChunkChars)
        }
        assertTrue("chunks should grow past the first target: ${chunks.map { it.length }}",
            chunks.drop(1).any { it.length > chunks.first().length })
        // chunkAll ends with flush, which resets the schedule to the first target.
        assertEquals(profile.firstChunkTarget, chunker.currentTargetChars())

        val acc = StringBuilder(long)
        val out = ArrayList<String>()
        chunker.drain(acc) { out += it }
        assertTrue(out.isNotEmpty())
        chunker.reset()
        assertEquals(profile.firstChunkTarget, chunker.currentTargetChars())
        val again = ArrayList<String>()
        chunker.drain(StringBuilder(long)) { again += it }
        assertEquals("reset reproduces the same first chunks", out, again)
    }

    @Test
    fun buffer_end_dot_waits_below_target_and_settles_at_target_without_stalling() {
        val live = SpeechChunker(profile)
        val acc = StringBuilder("Le serveur est prêt.")
        assertEquals("a live buffer-end dot below target waits", -1, live.nextChunkEnd(acc))
        acc.append(" ")
        assertEquals(-1, live.nextChunkEnd(acc))
        acc.append("On continue.")
        assertEquals(acc.indexOf('.') + 1, live.nextChunkEnd(acc))

        // A word-final dot at the live buffer end waits for the next delta even at target,
        // then settles once whitespace proves the token is complete: no mid-reply stall.
        val atTarget = SpeechChunker(profile)
        val targetEndingDot = "Bonjour à tous les amis."
        assertEquals(profile.firstChunkTarget, targetEndingDot.length)
        assertEquals(-1, atTarget.nextChunkEnd(targetEndingDot))
        val settled = StringBuilder(targetEndingDot).append(" ")
        assertEquals(targetEndingDot.length, atTarget.nextChunkEnd(settled))

        // An abbreviation at a buffer end is still not a sentence end.
        val abbrev = SpeechChunker(profile)
        val dr = "Voir avec le Dr."
        assertEquals(-1, abbrev.nextChunkEnd(dr))
        val withDr = SpeechChunker(profile).chunkAll("Voir le Dr. Chen arrive ici.")
        assertEquals("Voir le Dr. Chen arrive ici.", withDr.joinToString(" "))
        assertFalse(withDr.any { it.trimEnd().endsWith("Dr.") })
    }

    @Test
    fun numbers_emails_and_abbreviations_are_not_seams() {
        val text = "Le Dr. Chen a écrit à pierre.cosson@exemple.fr avant 9h30, " +
            "avec 71.5% de réussite et 1,000 essais."
        val chunks = SpeechChunker(profile).chunkAll(text)
        assertTrue(chunks.any { it.contains("pierre.cosson@exemple.fr") })
        assertTrue(chunks.any { it.contains("71.5%") })
        assertTrue(chunks.any { it.contains("1,000") })
        assertFalse(chunks.any { it.trimEnd().endsWith("Dr.") })
    }

    @Test
    fun no_word_is_lost_or_split_and_punctuation_only_is_never_spoken() {
        val texts = listOf(
            "Bonjour. Comment vas-tu aujourd'hui ? J'ai vérifié le serveur NUC1 : la charge " +
                "CPU est de 71.5%, la mémoire va bien.",
            "C'est exact — la version 1.2.3 est stable ; il reste deux points à voir, dont " +
                "le déploiement et les tests.",
            "Un texte sans aucune ponctuation qui continue longtemps et qui doit tout de même " +
                "être découpé par le profil de soixante caractères.",
            "pierre.cosson@a-very-long-domain.example.com fin",
            "— ! ... Bonjour tout le monde",
            "   ",
            "",
        )
        val chunker = SpeechChunker(profile)
        for (text in texts) {
            val chunks = chunker.chunkAll(text)
            val want = text.trim().replace(Regex("\\s+"), " ")
            if (want.isEmpty()) {
                assertEquals(emptyList<String>(), chunks)
                continue
            }
            assertEquals("<$text>", want, chunks.joinToString(" "))
            for (c in chunks) {
                assertTrue("punctuation-only chunk <$c>", c.any { it.isLetterOrDigit() })
            }
        }
        val longEmail = "pierre.cosson@a-very-long-domain.example.com"
        val withEmail = SpeechChunker(profile).chunkAll("Écris à $longEmail demain")
        assertTrue("email must stay one token: $withEmail", withEmail.any { it == longEmail })
    }

    @Test
    fun chunking_is_independent_of_delta_packing() {
        val texts = listOf(
            "Bonjour. Comment vas-tu aujourd'hui ? J'ai vérifié le serveur NUC1 : la charge CPU est de 71.5%.",
            "Le Dr. Chen a envoyé un courriel à pierre.cosson@gmail.com avant 9h30. Peux-tu le rappeler ?",
            "Voici un texte, fin. Suite arrive ensuite ici.",
            "Oui.",
            "Un texte sans aucune ponctuation qui continue longtemps et qui doit être découpé.",
            "— ! ... Bonjour tout le monde",
        )
        val rnd = Random(0x651)
        for (text in texts) {
            val whole = SpeechChunker(profile).chunkAll(text)
            for (maxPart in listOf(1, 2, 4, 8)) {
                repeat(300) {
                    val acc = StringBuilder()
                    val out = ArrayList<String>()
                    val chunker = SpeechChunker(profile)
                    var i = 0
                    while (i < text.length) {
                        val end = minOf(text.length, i + 1 + rnd.nextInt(maxPart))
                        acc.append(text, i, end)
                        chunker.drain(acc) { out += it }
                        i = end
                    }
                    out += chunker.flush(acc)
                    assertEquals("text=<$text> maxPart=$maxPart", whole, out)
                }
            }
        }
    }

    @Test
    fun boundary_aligned_decimal_and_domain_dots_are_independent_of_delta_packing() {
        val firstTarget = "The CPU load rose to 71.5 percent today"
        assertEquals(profile.firstChunkTarget, firstTarget.indexOf('.') + 1)
        val firstDomain = "Send this log to pierre.cosson@example.com today"
        assertEquals(profile.firstChunkTarget, firstDomain.indexOf('.') + 1)

        // Emit a 17-char first sentence (seam past the 12-char minimum): 17 * 3x growth
        // => a 51-char next target that is actually reached by the schedule.
        val firstSentence = "Bonjour le monde."
        val grownPrefix = "$firstSentence "
        val grownTarget = Math.round(firstSentence.length * profile.growth)
        assertEquals(51, grownTarget)
        assertNotEquals(profile.firstChunkTarget, grownTarget)
        assertEquals(listOf(firstSentence), SpeechChunker(profile).chunkAll(grownPrefix.trim()).take(1))
        val grownDecimal = grownPrefix + "The CPU load on the production server today was 71.5 percent today"
        val grownDecimalRest = grownDecimal.removePrefix(grownPrefix)
        assertEquals(grownTarget, grownDecimalRest.indexOf('.') + 1)
        val grownDomain = grownPrefix + "Could you send this log file to jean.dupont@hermes.example.com today"
        val grownDomainRest = grownDomain.removePrefix(grownPrefix)
        val domainBoundaryDot = grownDomainRest.indexOf('.', grownDomainRest.indexOf('.') + 1)
        assertEquals(grownTarget, domainBoundaryDot + 1)

        for (grown in listOf(grownDecimal, grownDomain)) {
            assertEquals("the grown target must follow a real 17-char first chunk",
                firstSentence, SpeechChunker(profile).chunkAll(grown).first())
        }
        val cases = listOf(
            firstTarget to "71.5",
            firstDomain to "pierre.cosson@example.com",
            grownDecimal to "71.5",
            grownDomain to "jean.dupont@hermes.example.com",
        )
        val rnd = Random(0x6511)
        for ((text, token) in cases) {
            val whole = SpeechChunker(profile).chunkAll(text)
            assertTrue("token split in <$text>: $whole", whole.any { it.contains(token) })
            assertFalse("decimal/domain split at dot: $whole",
                whole.any { it.trimEnd().endsWith("71.") || it.trimEnd().endsWith("pierre.") })
            assertEquals("char-by-char <$text>", whole, streamIn(text) { _, _ -> 1 })
            for (maxPart in listOf(2, 4, 8)) {
                repeat(200) {
                    val out = streamIn(text) { i, len -> minOf(len - i, 1 + rnd.nextInt(maxPart)) }
                    assertEquals("text=<$text> maxPart=$maxPart", whole, out)
                }
            }
        }
    }

    @Test
    fun clause_before_a_sentence_dot_agrees_for_whole_text_and_any_delta_packing() {
        val text = "Voici un texte, fin. Suite arrive ensuite ici."
        val want = listOf("Voici un texte, fin.", "Suite arrive ensuite ici.")
        assertEquals(want, SpeechChunker(profile).chunkAll(text))
        assertEquals("char-by-char", want, streamIn(text) { _, _ -> 1 })
        val rnd = Random(0x6512)
        for (maxPart in listOf(2, 4, 8)) {
            repeat(200) {
                val out = streamIn(text) { i, len -> minOf(len - i, 1 + rnd.nextInt(maxPart)) }
                assertEquals("maxPart=$maxPart", want, out)
            }
        }
    }

    @Test
    fun at_target_sentence_dot_with_preceding_clause_prefers_the_sentence() {
        // First target (24): comma at 13, sentence dot exactly at the target boundary.
        val firstText = "Vois le texte, fini ici. La suite arrive."
        assertEquals(profile.firstChunkTarget, firstText.indexOf('.') + 1)
        assertTrue(firstText.indexOf(',') in profile.minChunkChars until profile.firstChunkTarget)
        val firstChunks = SpeechChunker(profile).chunkAll(firstText)
        assertEquals("Vois le texte, fini ici.", firstChunks.first())
        assertEquals("char-by-char first target", firstChunks, streamIn(firstText) { _, _ -> 1 })

        // Grown target (51 after the 17-char first sentence): comma at 14, sentence dot at 51.
        val firstSentence = "Bonjour le monde."
        val grownPrefix = "$firstSentence "
        val grownTarget = Math.round(firstSentence.length * profile.growth)
        assertEquals(51, grownTarget)
        val grownRest = "Voici un texte, puis encore du texte et c'est fini."
        assertEquals(grownTarget, grownRest.indexOf('.') + 1)
        assertTrue(grownRest.indexOf(',') in profile.minChunkChars until grownTarget)
        val grownText = grownPrefix + grownRest
        val grownChunks = SpeechChunker(profile).chunkAll(grownText)
        assertEquals(firstSentence, grownChunks.first())
        assertEquals(grownRest, grownChunks[1])
        assertEquals("char-by-char grown target", grownChunks, streamIn(grownText) { _, _ -> 1 })

        val rnd = Random(0x6513)
        for (text in listOf(firstText, grownText)) {
            val whole = SpeechChunker(profile).chunkAll(text)
            for (maxPart in listOf(2, 4, 8)) {
                repeat(200) {
                    val out = streamIn(text) { i, len -> minOf(len - i, 1 + rnd.nextInt(maxPart)) }
                    assertEquals("text=<$text> maxPart=$maxPart", whole, out)
                }
            }
        }
    }

    @Test
    fun a_single_token_longer_than_max_is_the_documented_whole_token_exception() {
        val longToken = "https://example.com/" + "a".repeat(70)
        assertTrue(longToken.length > profile.maxChunkChars)
        val chunks = SpeechChunker(profile).chunkAll("Voir $longToken maintenant")
        assertTrue("token must stay whole: $chunks", chunks.any { it == longToken })
        assertTrue("the over-max exception is deliberate: ${chunks.map { it.length }}",
            chunks.any { it.length > profile.maxChunkChars })
        assertEquals("char-by-char", chunks, streamIn("Voir $longToken maintenant") { _, _ -> 1 })
    }

    private fun streamIn(text: String, nextSize: (Int, Int) -> Int): List<String> {
        val acc = StringBuilder()
        val out = ArrayList<String>()
        val chunker = SpeechChunker(profile)
        var i = 0
        while (i < text.length) {
            val end = minOf(text.length, i + nextSize(i, text.length))
            acc.append(text, i, end)
            chunker.drain(acc) { out += it }
            i = end
        }
        out += chunker.flush(acc)
        return out
    }

    @Test
    fun profile_adoption_resets_the_schedule() {
        val chunker = SpeechChunker(profile)
        val acc = StringBuilder("Un texte suffisamment long pour faire avancer la cible de départ au-delà de vingt-quatre caractères ")
        val out = ArrayList<String>()
        // Consume enough whole chunks to grow the target.
        repeat(3) {
            acc.append("un autre morceau de texte sans ponctuation qui avance encore ")
            chunker.drain(acc) { out += it }
        }
        assertTrue(out.isNotEmpty())
        val before = chunker.currentTargetChars()
        assertNotEquals(profile.firstChunkTarget, before)
        chunker.use(profile)
        assertEquals(profile.firstChunkTarget, chunker.currentTargetChars())
    }
}
