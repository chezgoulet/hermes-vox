package com.hermesvox

import android.content.Context
import java.io.File
import java.io.RandomAccessFile

/**
 * SampleStore — the success sampler (#596, D54).
 *
 * Every fifth completed call, and the first call after an install or upgrade, writes one
 * bounded local copy of the runtime log tail under `filesDir/samples/`, stamped with
 * `build=`, `gate=`, `turns=` and `outcome=`. Ten samples are kept; writing the eleventh
 * evicts the oldest. Nothing is uploaded, shared or exported here — D54 keeps every sample
 * on the phone until the owner has seen one and decided otherwise.
 *
 * The storage/rotation half is pure JVM (unit-tested off-device); [recordCall] is the thin
 * Android adapter that reads prefs and the log file and delegates here.
 */
object SampleStore {

    const val DIR = "samples"
    const val KEEP = 10
    const val MAX_BYTES = 64 * 1024
    const val PREF_CALLS = "sample_calls"
    const val PREF_BUILD = "sample_build"
    private const val PREFIX = "sample-"
    private const val SUFFIX = ".txt"
    private val lock = Any()

    /** The header fields every kept sample carries. */
    data class Call(
        val build: String,
        val gate: String,
        val turns: Long,
        val outcome: String,
    )

    fun header(call: Call): String =
        "build=${call.build}\ngate=${call.gate}\nturns=${call.turns}\noutcome=${call.outcome}\n"

    /** The sample body: the header plus the log tail, bounded to [MAX_BYTES] characters. */
    fun body(call: Call, logTail: String): String {
        val h = header(call)
        val room = (MAX_BYTES - h.length).coerceAtLeast(0)
        return h + logTail.takeLast(room)
    }

    /** Every fifth call (1-based) or the first call after an install/upgrade (build changed/missing). */
    fun eligible(callNumber: Long, lastBuild: String?, build: String): Boolean =
        callNumber > 0L && (callNumber % 5L == 0L || lastBuild.isNullOrEmpty() || lastBuild != build)

    /** The persisted call counter state the sampler decides from. */
    data class Counter(val calls: Long, val lastBuild: String?)

    /** The next counter state plus whether this call is sampled. */
    data class Decision(val counter: Counter, val sampled: Boolean)

    /**
     * Pure recordCall decision. A stop with no started call is not a call: it leaves the
     * counter and lastBuild untouched (so it neither counts nor consumes the first-after-
     * install slot) and writes nothing.
     */
    fun decide(counter: Counter, build: String, started: Boolean): Decision {
        if (!started) return Decision(counter, false)
        val n = counter.calls + 1L
        return Decision(Counter(n, build), eligible(n, counter.lastBuild, build))
    }

    /** What a controller stop means for the sampler: the call genuinely ended, or a
     *  route rebuild is replacing this line while the call stays live. */
    enum class StopSignal { ENDED, REPLACED }

    /**
     * Pure per-line sampler state across one call. A call can span several controllers
     * when an audio-route change rebuilds the line; [started] means this line actually
     * opened its listening loop, [recorded] fences a terminal write, and [carried] is a
     * snapshot from a line a route rebuild replaced. [startListening] and [stop] return
     * the decisions VoiceController applies, so the multi-rebuild sequence is unit-tested
     * off-device:
     *  - REPLACED never writes mid-call: a started line carries its snapshot, a line that
     *    never started passes the carried snapshot through untouched;
     *  - ENDED writes exactly once, synchronously: a started line writes its own snapshot,
     *    a never-started line writes only the carried snapshot (the call did start in the
     *    replaced line), and an aborted warming line with neither writes nothing.
     */
    data class Line<T>(
        val started: Boolean = false,
        val recorded: Boolean = false,
        val carried: T? = null,
    ) {
        fun startListening(): Line<T> =
            if (recorded) this else copy(started = true, carried = null)

        /** Returns this line's next state and the sample to write now (null = none). */
        fun stop(signal: StopSignal, snapshot: () -> T): Pair<Line<T>, T?> {
            if (recorded) return this to null
            return when (signal) {
                StopSignal.REPLACED ->
                    if (started) copy(started = false, recorded = true, carried = snapshot()) to null
                    else copy(started = false) to null
                StopSignal.ENDED -> {
                    val write = if (started) snapshot() else carried
                    copy(started = false, recorded = true, carried = null) to write
                }
            }
        }
    }

    /**
     * ENDED arrives when there is no controller line to stop: the route-rebuild window
     * after REPLACED and before the replacement is built. The carried snapshot is the
     * call's only owner, so it is written now, once, and the carry is cleared; a later
     * never-started line then inherits nothing stale. Returns the remaining carry and the
     * sample to write now.
     */
    fun <T> endCarried(carried: T?): Pair<T?, T?> = null to carried

    fun fileName(seq: Long): String = PREFIX + String.format(java.util.Locale.ROOT, "%06d", seq) + SUFFIX

    /** The last [maxBytes] bytes of [source], empty when there is no readable log yet. */
    fun tail(source: File?, maxBytes: Int = MAX_BYTES): String {
        if (source == null || !source.isFile) return ""
        return try {
            val len = source.length()
            val start = (len - maxBytes).coerceAtLeast(0L)
            RandomAccessFile(source, "r").use { raf ->
                raf.seek(start)
                val bytes = ByteArray((len - start).toInt())
                raf.readFully(bytes)
                String(bytes, Charsets.UTF_8)
            }
        } catch (_: Throwable) { "" }
    }

    fun files(dir: File): List<File> =
        (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.startsWith(PREFIX) && it.name.endsWith(SUFFIX) }
            .sortedBy { it.name }

    /** Delete the oldest samples until at most [keep] remain. Returns the kept files, oldest first. */
    fun rotate(dir: File, keep: Int = KEEP): List<File> {
        val all = files(dir)
        val extra = (all.size - keep).coerceAtLeast(0)
        for (i in 0 until extra) {
            try { all[i].delete() } catch (_: Throwable) {}
        }
        return all.drop(extra)
    }

    /** Write one bounded sample and evict the oldest beyond [keep]. */
    fun write(dir: File, seq: Long, content: String, keep: Int = KEEP): File? = synchronized(lock) {
        try {
            dir.mkdirs()
            val f = File(dir, fileName(seq))
            f.writeText(content.take(MAX_BYTES), Charsets.UTF_8)
            rotate(dir, keep)
            f
        } catch (_: Throwable) { null }
    }

    /**
     * Android adapter: count the completed call, decide whether it is sampled, and write
     * the bounded copy. Local only — no network, no share sheet (D54).
     */
    fun recordCall(context: Context, build: String, gate: String, turns: Long, outcome: String, started: Boolean = true) {
        synchronized(lock) {
            try {
                val app = context.applicationContext ?: context
                val prefs = app.getSharedPreferences("hv", Context.MODE_PRIVATE)
                val before = Counter(prefs.getInt(PREF_CALLS, 0).toLong(), prefs.getString(PREF_BUILD, null))
                val decision = decide(before, build, started)
                if (!started) return
                val n = decision.counter.calls
                prefs.edit().putInt(PREF_CALLS, n.toInt()).putString(PREF_BUILD, build).apply()
                if (!decision.sampled) return
                val source = File(app.filesDir, "logs/hermes-vox.log")
                val content = body(Call(build, gate, turns, outcome), tail(source))
                val written = write(File(app.filesDir, DIR), n, content)
                if (written != null) {
                    VoxLog.d("event=sample-written n=$n build=$build gate=$gate turns=$turns outcome=$outcome")
                }
            } catch (t: Throwable) {
                VoxLog.w("event=sample-failed reason=${t.javaClass.simpleName}")
            }
        }
    }
}
