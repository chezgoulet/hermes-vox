package com.hermesvox

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import java.io.File
import java.io.RandomAccessFile

/**
 * Android edge of [SpeechReport]: reads the bounded tail of the runtime log files and hands
 * it to the pure filter/header builder. The report is one door in Settings → Debug.
 */
object SpeechReportCollect {
    /** Only the newest bytes of each log generation are read, so the copy stays bounded. */
    const val TAIL_BYTES = 512 * 1024

    fun collect(context: Context, prefs: SharedPreferences): String = SpeechReport.build(
        header = SpeechEnvCollect.header(context),
        log = runtimeTail(context),
    )

    private fun runtimeTail(context: Context): String {
        val logs = File(context.filesDir, "logs")
        val older = tail(File(logs, "hermes-vox.log.1"))
        val current = tail(File(logs, "hermes-vox.log"))
        return if (older.isEmpty()) current else if (current.isEmpty()) older else older + current
    }

    private fun tail(file: File): String {
        if (!file.isFile) return ""
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                val take = minOf(len, TAIL_BYTES.toLong()).toInt()
                val buf = ByteArray(take)
                raf.seek(len - take)
                raf.readFully(buf)
                val text = buf.toString(Charsets.UTF_8)
                if (take.toLong() < len) text.substringAfter('\n', text) else text
            }
        } catch (_: Throwable) { "" }
    }
}

/** Copies the bounded speech report and reports the outcome in the app's own strings. */
object SpeechReportClipboard {
    const val LABEL = SpeechReport.MARKER

    fun copy(activity: Activity, prefs: SharedPreferences): Boolean {
        val text = try { SpeechReportCollect.collect(activity, prefs) } catch (_: Throwable) { "" }
        if (text.isBlank()) {
            Toast.makeText(activity, R.string.hv_s_speech_report_failed, Toast.LENGTH_SHORT).show()
            return false
        }
        return try {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(LABEL, text))
            Toast.makeText(activity, R.string.hv_s_speech_report_copied, Toast.LENGTH_SHORT).show()
            true
        } catch (_: Throwable) {
            Toast.makeText(activity, R.string.hv_s_speech_report_failed, Toast.LENGTH_SHORT).show()
            false
        }
    }
}
