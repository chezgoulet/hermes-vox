package com.hermesvox

/**
 * #202: the bounded, copyable speech report.
 *
 * It carries a header (version/build/device) and only speech-related log lines, newest last.
 * The raw runtime log is capped separately; this report is bounded again by [MAX_LINES] and
 * [MAX_BYTES] so a paste into an issue never carries an unbounded transcript of the session.
 * No transcript text is added here: the report is a filter of existing diagnostic lines.
 *
 * Pure JVM; the Android edge that reads the log files and the header is [SpeechReportCollect].
 */
object SpeechReport {
    const val MARKER = "vox-speech"
    const val MAX_LINES = 120
    const val MAX_BYTES = 24_000

    private val EVENTS = listOf(
        "event=speech-env",
        "event=tts-speak",
        "event=tts-stop",
        "event=tts-retire",
        "event=tts-drain",
        "event=tts-drop",
        "event=tts-fail",
        "event=tts-track",
        "event=tts-speak-drop",
        "event=tts-speak-cut",
        "event=tts-cut",
        "event=tts-fallback",
        "event=tts-degrade",
        "event=tts-ready",
        "event=tts-stream-adopt",
        "event=tts-teardown",
        "event=reveal-freeze",
        "event=reveal-hold",
        "event=reply-end",
        "event=voice-preview",
        "event=settle-retire",
    )

    /** True for the speech evidence lines (and the per-chunk synthesis line). */
    fun isSpeechLine(line: String): Boolean {
        if (EVENTS.any { line.contains(it) }) return true
        return line.contains(" " + "chunk") && line.contains(" " + "smp" + " @")
    }

    /**
     * Build the copyable report. `log` may be the whole merged runtime log; only speech lines
     * are kept, then bounded to the newest [maxLines] lines and [maxBytes] UTF-8 bytes **total,
     * including the header, `truncated=` line and separator**. The header itself is always
     * kept, so a caller passing a [maxBytes] smaller than the header cannot go below it.
     */
    fun build(
        header: SpeechHeader,
        log: String,
        maxLines: Int = MAX_LINES,
        maxBytes: Int = MAX_BYTES,
    ): String {
        val kept = ArrayList<String>()
        for (line in log.lineSequence()) if (isSpeechLine(line)) kept += line
        var dropped = maxOf(0, kept.size - maxOf(0, maxLines))
        val window = if (dropped > 0) kept.subList(dropped, kept.size) else kept
        var start = 0
        fun render(): String {
            val body = if (start >= window.size) "" else window.subList(start, window.size).joinToString("\n")
            return buildString {
                appendLine(MARKER)
                appendLine(label("version", header.version.ifBlank { "unknown" }))
                appendLine(label("build", header.build.ifBlank { "unknown" }))
                appendLine(label("device", header.device.ifBlank { "unknown" }))
                if (dropped > 0) appendLine("truncated=" + dropped)
                appendLine("---")
                if (body.isNotEmpty()) appendLine(body)
            }.trimEnd()
        }
        var out = render()
        while (start < window.size && out.toByteArray(Charsets.UTF_8).size > maxBytes) {
            start++
            dropped++
            out = render()
        }
        return out
    }

    private fun label(name: String, value: String): String = name + ": " + value
}
