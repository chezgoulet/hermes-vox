package com.hermesvox

/**
 * #651 → #202/#635 bench handoff: exports an actual `SpeechChunker` schedule as JSON.
 *
 * This calls [SpeechChunker] itself — the Python bench consumes the exported chunks and never
 * reimplements the chunker. The sample utterances are supplied by the caller (the checked-in
 * export is generated from clearly-labelled synthetic fixture text).
 */
object SpeechScheduleExport {
    data class Utterance(val id: String, val language: String, val text: String)

    fun build(
        profile: TtsProfile = TtsProfiles.SUPERTONIC,
        utterances: List<Utterance>,
    ): String {
        val chunker = SpeechChunker(profile)
        val sb = StringBuilder()
        sb.append('{').append('\n')
        val q = '"'
        fun key(name: String, indent: Int) {
            sb.append("  ".repeat(indent)).append(q).append(name).append(q).append(':')
        }
        key("schema", 1); sb.append("1,\n")
        key("source", 1); sb.append(q).append("SpeechChunker.chunkAll(TtsProfiles.").append(profile.id.uppercase()).append(")").append(q).append(",\n")
        key("fixture", 1); sb.append(q).append("synthetic").append(q).append(",\n")
        key("profile", 1); sb.append("{\n")
        val profileFields = listOf(
            "id" to q + profile.id + q,
            "provider" to q + profile.provider.name + q,
            "chunked" to profile.chunked.toString(),
            "wholeUtterance" to profile.wholeUtterance.toString(),
            "measuredCharsPerSecond" to smooth(profile.measuredCharsPerSecond),
            "multilingualCharsPerSecond" to smooth(profile.multilingualCharsPerSecond),
            "firstChunkTarget" to profile.firstChunkTarget.toString(),
            "minChunkChars" to profile.minChunkChars.toString(),
            "maxChunkChars" to profile.maxChunkChars.toString(),
            "growth" to smooth(profile.growth),
            "silenceScale" to smooth(profile.silenceScale),
            "leadTrimMs" to profile.leadTrimMs.toString(),
            "tailTrimMs" to profile.tailTrimMs.toString(),
            "seamGapMs" to profile.seamGapMs.toString(),
            "audioTrackSeconds" to smooth(profile.audioTrackSeconds),
            "minHeadroomRatio" to smooth(profile.minHeadroomRatio),
            "worstEffectiveSpeed" to smooth(TtsSizing.WORST_EFFECTIVE_SPEED, 5),
            "fragmentFloorSeconds" to smooth(TtsSizing.FRAGMENT_FLOOR_SECS),
        )
        profileFields.forEachIndexed { i, (name, value) ->
            key(name, 2); sb.append(value)
            sb.append(if (i == profileFields.lastIndex) "\n" else ",\n")
        }
        sb.append("  ").append("},\n")
        key("utterances", 1); sb.append("[\n")
        utterances.forEachIndexed { ui, u ->
            val chunks = chunker.chunkAll(u.text)
            sb.append("    ").append('{').append('\n')
            key("id", 3); sb.append(quote(u.id)).append(",\n")
            key("language", 3); sb.append(quote(u.language)).append(",\n")
            key("text", 3); sb.append(quote(u.text)).append(",\n")
            key("chunks", 3); sb.append("[")
            chunks.forEachIndexed { ci, c ->
                if (ci > 0) sb.append(',')
                sb.append(quote(c))
            }
            sb.append("]\n")
            sb.append("    ").append('}').append(if (ui == utterances.lastIndex) "\n" else ",\n")
        }
        sb.append("  ").append("]\n")
        sb.append('}').append('\n')
        return sb.toString()
    }

    private fun smooth(f: Float, digits: Int = 4): String {
        val s = String.format(java.util.Locale.ROOT, "%.${digits}f", f)
        return s.trimEnd('0').trimEnd('.')
    }

    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", c.code)) else append(c)
        }
        append('"')
    }
}
