package com.hermesvox

import com.hermesvox.core.JArr
import com.hermesvox.core.JObj
import com.hermesvox.core.JStr
import com.hermesvox.core.Json
import com.hermesvox.core.ProfileReach

/**
 * ProfilesAsk — the profile list asked in conversation (#384, SPEC-conversational-bridge §A).
 *
 * A Hermes gateway multiplexes profiles at `/p/<name>/…` but has no route that lists them,
 * and patching Hermes is not on the table. So the app asks the agent itself: one ordinary
 * streamed chat turn carrying a reserved marker, and the agent — which does have
 * `hermes profile list` — answers with one fenced `vox-profiles` block.
 *
 * The **list is a hint; a probe is the proof**. A name only becomes a usable profile when
 * `GET <base>/v1/models` (the default) or `GET <base>/p/<name>/v1/models` (a named one)
 * answers 200 with the same bearer. A hallucinated or stale name is therefore marked
 * unavailable rather than added as a broken entry; nothing is ever deleted, repointed or
 * re-keyed.
 *
 * The transport is deliberately *not* a voice turn: the ask goes to
 * `POST <base>/v1/chat/completions`, so the reply is never spoken and never enters the call
 * transcript. Only the assistant's text is read — tool calls, refusals, refusals in prose,
 * HTTP errors and timeouts all land on one stated fallback line.
 *
 * `GET /v1/profiles` (#382) is kept as an opportunistic fast path: try it first, and if it
 * answers 200 in the documented shape, use it. It costs one request and means the day Hermes
 * ships the route nothing here has to change.
 *
 * Everything in this file is pure JVM: the ask text, the request body, the parser, the
 * fallback decision, the probe plan and the cache rules are all proven off-device.
 */
object ProfilesAsk {

    /** The reserved first token, so the agent can key on it and a log line can name it. */
    const val MARKER = "[[vox:profiles]]"

    /** The one fence label the parser accepts. */
    const val LABEL = "vox-profiles"

    /**
     * The exact user turn: a question with a boundary, not a task with an implied latitude.
     *
     * Whoever reads this may be a full operator with a terminal, so the turn says what it
     * is (a question), what an answer looks like, and what must not happen on the way to
     * one. The marker and [LABEL] stay byte-identical — the parser and the skill key on
     * them — and the wording deliberately carries no verb that asks for a change.
     */
    const val ASK =
        "$MARKER This is a question, not a task. Which Hermes profiles does this gateway " +
            "serve to this key? Reply with one fenced $LABEL block and nothing else. Inside " +
            "it: one optional `default=<name>` line and one `profile=<name>` line per " +
            "profile, including the default. Names are lowercase letters, digits, `-` or " +
            "`_`, at most 64 characters. No other lines, no commentary, no table. If you " +
            "cannot answer, say plainly that the list cannot be produced. Do not modify " +
            "this host, its configuration, its profiles, its memories, its sessions or its " +
            "files. Do not run any command that changes them. If producing the list appears " +
            "to need a change to the host, do not make it: say what would be needed instead."

    /** The OpenAI-shaped chat route on the gateway the app already holds. */
    const val PATH = "/v1/chat/completions"

    /** The ask's whole network budget. */
    const val TIMEOUT_MS = 45_000

    /** One probe leg. A slow profile is unavailable, not a reason to hang the refresh. */
    const val PROBE_TIMEOUT_MS = 10_000

    /** Transport slack added on top of the per-leg timeout budget for one probe. */
    const val PROBE_TIMEOUT_SLACK_MS = 2_000L

    /** At most eight probes in flight (SPEC §A: "at most 8 at a time"). */
    const val PROBE_CONCURRENCY = 8

    /**
     * How much of a failed probe's body is read. The only thing the body is asked for is the
     * host's missing-profile marker (`Unknown or unconfigured profile`); a kilobyte holds it
     * with room to spare, and a gateway answering an error page cannot flood the log.
     */
    const val PROBE_BODY_MAX = 1024

    /** A manual refresh inside this window of the last ask is refused. */
    const val REFRESH_MIN_MS = 60_000L

    /**
     * A cached answer younger than this is rendered with its age and no turn is sent.
     * The ask is a turn the user pays for, so a connect inside the window reads the cache
     * too; only an explicit refresh (or a connect after the window) asks again.
     */
    const val CACHE_FRESH_MS = 15 * 60_000L

    /**
     * A chat reply used to be a small JSON document. Streamed (#533) it is not: every chunk
     * carries the object envelope, and a reasoning model's reasoning deltas run long before
     * the answer arrives — a live ask measured 158 KB of stream for a 53-character block.
     * The cap guards against a runaway reply, so it sits well above that: past a megabyte the
     * answer is not a profile list whatever it says.
     */
    const val BODY_MAX = 1024 * 1024

    const val DEFAULT_MODEL = "hermes-agent"

    // The failure lines, each naming one distinct failure (SPEC §A "Failure, stated plainly").
    const val FALLBACK_NO_BLOCK = "this host did not answer with a profile list"
    const val FALLBACK_EMPTY_BLOCK = "the host's reply had a block but no profile names"
    const val FALLBACK_TIMEOUT = "the host did not answer in time"

    /**
     * A host profile name the client will accept. Hermes enforces lowercase ids with
     * `[a-z0-9][a-z0-9_-]{0,63}` (`_PROFILE_NAME_RULE`), so 64 characters is the host's own
     * ceiling. Everything else is dropped before it reaches the registry: no slashes, no
     * dots, no whitespace, no traversal (SPEC §A "The reply", "Security").
     */
    private val NAME = Regex("[a-z0-9][a-z0-9_-]{0,63}")

    // A fenced block whose info string is exactly the label. Other fences (an example, a
    // command) are prose and are ignored.
    private val OPEN = Regex("""^\s*```[ \t]*vox-profiles[ \t]*$""")
    private val CLOSE = Regex("""^\s*```[ \t]*$""")

    /** Where a usable list came from. Both are "this host"; the log names which one. */
    enum class Source { FAST_PATH, CONVERSATION }

    /** The four ways a conversational ask fails, each with the one line the switcher says. */
    enum class Failure {
        /** No labelled block, or prose instead of one. */
        NO_BLOCK,

        /** A block was present but contained no profile names at all. */
        EMPTY_BLOCK,

        /** Names were present but every one failed the charset. */
        UNUSABLE,

        /** The 45 s budget expired. */
        TIMEOUT,
    }

    /** The outcome of one ask: a usable list, or a stated failure with its counts. */
    sealed class Result {
        data class Named(
            val served: List<HostProfiles.Served>,
            val default: String = "",
            val source: Source = Source.CONVERSATION,
            /** Names dropped for the charset — kept for the log, never for a profile. */
            val dropped: Int = 0,
            /** Non-empty lines in the block — the diagnosis when [dropped] is not enough. */
            val seen: Int = 0,
        ) : Result()

        data class Failed(
            val failure: Failure,
            val code: Int = -1,
            /** Names the reply carried but the charset rejected. */
            val dropped: Int = 0,
            /** Non-empty lines seen in the labelled block. */
            val seen: Int = 0,
        ) : Result()
    }

    /** A parsed block: the names that survived, the default, and how many lines were seen. */
    data class Block(
        val served: List<HostProfiles.Served>,
        val default: String,
        val dropped: Int = 0,
        val seen: Int = 0,
    )

    /**
     * What a reply's text parsed as. [Echoed] is "a block was there but named nothing
     * usable"; [None] is "no block at all". The two say different things to the user, and
     * [Echoed.dropped] separates "no names offered" from "every name rejected".
     */
    sealed class Parsed {
        data class Ok(val block: Block) : Parsed()
        data class Echoed(val dropped: Int, val seen: Int) : Parsed()
        object None : Parsed()
    }

    /**
     * The exact POST body: one user turn, non-streaming, on the model route the connection
     * already uses. No tools, no temperature, no history — the ask is self-contained.
     */
    fun requestBody(model: String = DEFAULT_MODEL, stream: Boolean = true): String = Json.encode(
        linkedMapOf(
            "model" to model.ifBlank { DEFAULT_MODEL },
            "messages" to listOf(linkedMapOf("role" to "user", "content" to ASK)),
            // #533: streaming, because that is the route that registers the approval
            // notifier. A non-streaming turn could make a tool call that the phone never
            // saw and could not have answered.
            "stream" to stream,
        )
    )

    /**
     * The assistant's text from an OpenAI chat completion, or null when there is none.
     * Tool calls are not text; a refusal is text and is left for [parse] to reject.
     */
    fun assistantText(body: String): String? {
        val root = try { Json.parse(body) as? JObj } catch (_: Throwable) { null } ?: return null
        val first = (root["choices"] as? JArr)?.items?.firstOrNull() as? JObj ?: return null
        val message = first["message"] as? JObj ?: return null
        return when (val content = message["content"]) {
            is JStr -> content.value
            // The multimodal shape: [{type:"text", text:"…"}]. Only the text parts are read.
            is JArr -> content.items.mapNotNull { (it as? JObj)?.let { o -> (o["text"] as? JStr)?.value } }
                .joinToString("")
                .ifBlank { null }
            else -> null
        }
    }

    /**
     * The assistant's text from a streamed reply (#533): Server-Sent Events, one JSON object
     * per `data:` line, `[DONE]` at the end. A server that ignores `stream: true` and answers
     * with a whole completion is read by [assistantText] instead, so both shapes work.
     *
     * Only the deltas' text is accumulated; a tool call carries no text and contributes
     * nothing, which is correct — the notifier is what makes it visible, not this parser.
     */
    /** What a bounded read got: the text, and the failure that ended it early (null = clean). */
    data class Read(val text: String, val error: Throwable?)

    /**
     * Read at most [max] bytes, KEEPING what arrived when the read throws (field-2, item 3).
     *
     * Streamed (#533) the ask's connection stays open for the whole turn, so a transport that
     * drops it at the end — a reset, or a chunked body closed without its last chunk — used to
     * throw away an answer that had already arrived, and the log said only `status=-1`. The
     * caller decides what a partial body is worth; [fromChat]'s one-fenced-block rule already
     * refuses an unterminated block, so a cut-off list can never be read as a shorter one.
     */
    fun readAtMost(stream: java.io.InputStream, max: Int): Read {
        val buf = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        var error: Throwable? = null
        try {
            while (buf.size() < max) {
                val n = stream.read(chunk, 0, minOf(chunk.size, max - buf.size()))
                if (n < 0) break
                buf.write(chunk, 0, n)
            }
        } catch (t: Throwable) {
            error = t
        }
        return Read(buf.toByteArray().toString(Charsets.UTF_8), error)
    }

    /** Did a streamed body reach its end marker? (For the log: a cut before or after the answer.) */
    fun streamDone(body: String): Boolean =
        body.lineSequence().any { it.trim() == "data: [DONE]" || it.trim() == "data:[DONE]" }

    fun assistantTextFromStream(body: String): String? {
        if (body.isBlank()) return null
        if (!body.contains("data:")) return assistantText(body)
        val out = StringBuilder()
        body.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (!line.startsWith("data:")) return@forEach
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") return@forEach
            val root = try { Json.parse(payload) as? JObj } catch (_: Throwable) { null } ?: return@forEach
            val choice = (root["choices"] as? JArr)?.items?.firstOrNull() as? JObj ?: return@forEach
            val text = ((choice["delta"] as? JObj)?.get("content") as? JStr)?.value
                ?: ((choice["message"] as? JObj)?.get("content") as? JStr)?.value
            if (text != null) out.append(text)
        }
        return out.toString().ifBlank { null }
    }

    /**
     * Parse one assistant reply into a block, or say which kind of nothing it was.
     *
     * Rules, and the interpretations this client chose:
     *  * exactly one fenced block labelled [LABEL] — none, an unterminated one, or two of
     *    them are [Parsed.None] (two blocks are ambiguous, and guessing would be inventing);
     *  * the lines an agent plausibly writes are normalised before they are read: a leading
     *    bullet or `◆`, `=` or `:` as the separator, wrapping backticks/quotes, a trailing
     *    `,`/`;`, and a leading `◆` on the value;
     *  * names are lowercased — Hermes enforces lowercase ids, so `Geek` is `geek`, not an
     *    illegal name — then must match [NAME] (1–64 characters);
     *  * `default=<name>` alone is a one-profile host: that name is the whole served list;
     *  * when a block has no `profile=`/`default=` line at all, each surviving bare line
     *    that matches [NAME] is read as a name; when keyed lines exist, bare lines are
     *    ignored rather than guessed at. The probe still proves every name before it is saved;
     *  * duplicates are read once, first wins;
     *  * a default only means something when the same reply lists that profile — otherwise
     *    the block's names stand and no default is claimed;
     *  * prose around the block is ignored. Prose *instead of* a block reaches here as
     *    [Parsed.None], which is the fallback case.
     */
    fun parse(text: String): Parsed {
        val blocks = mutableListOf<List<String>>()
        // An agent on any platform may end its lines with CRLF; the block is the same block.
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var i = 0
        while (i < lines.size) {
            if (!OPEN.matches(lines[i])) { i++; continue }
            val content = mutableListOf<String>()
            var j = i + 1
            var closed = false
            while (j < lines.size) {
                if (CLOSE.matches(lines[j])) { closed = true; break }
                content += lines[j]
                j++
            }
            // An unterminated fence is not a reply we can trust; nor is a second block.
            if (!closed) return Parsed.None
            blocks += content
            i = j + 1
        }
        if (blocks.size != 1) return Parsed.None

        val content = blocks.single()
        val seen = content.count { it.trim().isNotEmpty() }
        val names = LinkedHashSet<String>()
        var dropped = 0
        var namedDefault: String? = null
        var keyed = 0

        for (raw in content) {
            val line = unbulleted(raw)
            if (line.isEmpty()) continue
            val sep = separator(line)
            if (sep < 0) continue                      // a bare line: read only by the fallback
            val key = line.substring(0, sep).trim().lowercase()
            if (key != "profile" && key != "default") continue   // no other line types honoured
            keyed++
            val value = cleanValue(line.substring(sep + 1)).lowercase()
            when (key) {
                "profile" -> if (NAME.matches(value)) names.add(value) else dropped++
                "default" -> when {
                    namedDefault != null -> Unit       // zero or one line: extras ignored
                    NAME.matches(value) -> namedDefault = value
                    else -> dropped++
                }
            }
        }

        // No keyed line at all: the agent may have written the names bare, one per line.
        // This is only a hint — every name is still probed before it is saved.
        if (keyed == 0) {
            for (raw in content) {
                val line = cleanValue(unbulleted(raw)).lowercase()
                if (line.isNotEmpty() && NAME.matches(line)) names.add(line)
            }
        }

        // A one-profile host may answer with only its default line.
        if (names.isEmpty() && namedDefault != null) names.add(namedDefault!!)
        if (names.isEmpty()) return Parsed.Echoed(dropped, seen)
        // A default names a profile in this reply, or it names nothing: never invent one.
        val default = namedDefault?.takeIf { names.contains(it) }.orEmpty()
        return Parsed.Ok(Block(names.map { HostProfiles.Served(it, it == default) }, default, dropped, seen))
    }

    private val BULLET = Regex("^[-*+]\\s+")
    private val QUOTE = mapOf(
        '`' to '`', '"' to '"', '\'' to '\'', '“' to '”', '‘' to '’',
    )

    /** Strip a leading bullet and the `◆` marker `hermes profile list` prints. */
    private fun unbulleted(raw: String): String {
        var s = BULLET.replace(raw.trim(), "").trim()
        if (s.startsWith("◆")) s = s.removePrefix("◆").trim()
        return s
    }

    /** The key/value separator an agent may use; -1 when the line is not keyed. */
    private fun separator(line: String): Int {
        val eq = line.indexOf('=')
        val colon = line.indexOf(':')
        return when {
            eq < 0 -> colon
            colon < 0 -> eq
            else -> minOf(eq, colon)
        }
    }

    /** Strip wrapping backticks/quotes and a trailing `,`/`;` from a value or bare line. */
    private fun cleanValue(raw: String): String {
        var v = raw.trim()
        if (v.startsWith("◆")) v = v.removePrefix("◆").trim()
        fun trimTail() {
            while (v.isNotEmpty() && (v.last() == ',' || v.last() == ';')) v = v.dropLast(1).trimEnd()
        }
        trimTail()
        var changed = true
        while (changed && v.length >= 2) {
            val close = QUOTE[v.first()]
            if (close != null && v.last() == close) {
                v = v.substring(1, v.length - 1).trim()
                if (v.startsWith("◆")) v = v.removePrefix("◆").trim()
                trimTail()
            } else changed = false
        }
        return v
    }

    /**
     * The decision for one chat exchange. [status] is -1 when there was no answer at all;
     * [timedOut] distinguishes the 45 s budget expiring from any other transport failure,
     * because the spec gives those two different lines.
     */
    fun fromChat(status: Int, body: String, timedOut: Boolean = false): Result {
        if (timedOut) return Result.Failed(Failure.TIMEOUT)
        if (status != 200) return Result.Failed(Failure.NO_BLOCK, status)
        // #533: the ask is streamed, so read the SSE deltas; a server that answers with
        // a whole completion anyway is still read correctly.
        val text = assistantTextFromStream(body) ?: return Result.Failed(Failure.NO_BLOCK, status)
        return when (val p = parse(text)) {
            is Parsed.Ok -> Result.Named(
                p.block.served, p.block.default, Source.CONVERSATION, p.block.dropped, p.block.seen,
            )
            is Parsed.Echoed ->
                if (p.dropped > 0) Result.Failed(Failure.UNUSABLE, status, p.dropped, p.seen)
                else Result.Failed(Failure.EMPTY_BLOCK, status, 0, p.seen)
            Parsed.None -> Result.Failed(Failure.NO_BLOCK, status)
        }
    }

    /**
     * The opportunistic #382 route: a 200 in the documented shape is used as-is; anything
     * else is silence, and the caller falls through to [fromChat].
     */
    fun fastPath(code: Int, body: String): Result.Named? {
        val a = HostProfiles.answer(code, body) as? HostProfiles.Answer.Advertised ?: return null
        // The same charset rule as the conversational list: a host-supplied name never
        // carries a slash or a dot into a probe URL or the registry. If nothing survives,
        // this is not a usable fast-path answer and the conversational ask takes over.
        val served = a.served.filter { allowed(it.name) }
        if (served.isEmpty()) return null
        val default = served.firstOrNull { it.name == a.default }?.name.orEmpty()
        return Result.Named(served, default, Source.FAST_PATH)
    }

    /** Whether [name] is the spec's profile-name charset. */
    fun allowed(name: String): Boolean = NAME.matches(name)

    /**
     * What one refresh does after the host's own route was tried. [Answered] ends it: the
     * conversational turn is not sent at all. [Ask] is the only branch that may send one.
     * Kept here, beside [fastPath], so the suppression is a pure decision a test can pin.
     */
    sealed class Step {
        data class Answered(val result: Result.Named) : Step()
        object Ask : Step()
    }

    /** The route comes first, always: a fast-path answer means the ask never happens. */
    fun step(fastCode: Int, fastBody: String): Step =
        fastPath(fastCode, fastBody)?.let { Step.Answered(it) } ?: Step.Ask

    // ---- probes: the list is a hint, a probe is the proof ----

    /**
     * One proof: the URL a served profile must answer `/v1/models` at, and the stored keys
     * the probe may use. [keyEnc] is the profile's own saved key when there is one, else the
     * active connection's stored key; [fallbackKeyEnc] is the active connection's key when
     * it differs from the profile's own (the own→active trial chain for a stale saved key).
     * Both are stored forms (normally [SecureStore.PREFIX] ciphertext; a Keystore refusal
     * may leave the reported [SecureStore.seal] fallback, which is never logged).
     */
    data class Probe(
        val name: String,
        val url: String,
        val isDefault: Boolean,
        val keyEnc: String = "",
        val fallbackKeyEnc: String = "",
        /** Stable id of the saved profile (or the id its new record will get). */
        val profileId: String = "",
    ) {
        /** The host root's `/v1/models` for this probe's host (never the profile route). */
        val rootUrl: String get() = rootModelsUrl(url)
    }

    /**
     * The probe for each served name. The default answers at the host itself; a named
     * profile at `/p/<name>/…` — the addressing rule the registry already documents — and
     * each is asked at exactly one `/v1/models`. Built through [HostProfiles.modelsUrl], so
     * the plan is idempotent: `probes(base, served)` and `probes(base + "/v1/models",
     * served)` are the same URLs, in both directions.
     *
     * [local] is the saved registry: a profile that already has a stored key is probed with
     * **its own** key first, and only a refusal falls through to [activeKeyEnc]. A profile
     * with no saved key uses the active connection's key directly. The keys are threaded
     * through as stored forms so the probe runner can decrypt each one for its request and
     * [settle] can persist the key that actually proved the profile.
     */
    fun probes(
        base: String,
        served: List<HostProfiles.Served>,
        local: List<Profiles.Profile> = emptyList(),
        activeKeyEnc: String = "",
    ): List<Probe> = served.map { s ->
        val url = HostProfiles.modelsUrl(HostProfiles.urlFor(base, s.name, s.isDefault))
        val addr = HostProfiles.address(url).lowercase()
        // The saved key belongs to the saved connection, which is its address — never a
        // same-named profile on another gateway. A name match alone could send that host's
        // credential here.
        val saved = local.firstOrNull { p -> HostProfiles.address(p.url).lowercase() == addr }
        val own = saved?.keyEnc.orEmpty()
        val primary = own.ifBlank { activeKeyEnc }
        val fallback = if (own.isNotBlank() && own != activeKeyEnc) activeKeyEnc else ""
        Probe(
            name = s.name,
            url = url,
            isDefault = s.isDefault,
            keyEnc = primary,
            fallbackKeyEnc = fallback,
            // A saved profile keeps its identity (and its certificate binding); a candidate
            // that will be saved gets the same deterministic id [HostProfiles.entry] assigns.
            profileId = saved?.let { Profiles.withId(it).id }
                ?: Profiles.idFor(s.name.trim(), url),
        )
    }

    /**
     * The host root's `/v1/models` URL for [url], computed from the connection address —
     * not by appending `/v1/models` to the already-probed profile URL. The old root
     * fallback did the latter (`modelsUrl(p.url) == p.url`), so it re-asked the profile
     * route and called a 404 a root answer. Pure, so the URL rule is pinned off-device.
     */
    fun rootModelsUrl(url: String): String = HostProfiles.modelsUrl(HostProfiles.rootBase(url))

    /**
     * The stored key of the saved profile that addresses the host root — the only
     * credential the root fallback may send. It is deliberately not the active
     * connection's key when the active connection is a named profile: the root fallback
     * must never probe the host root with another profile's credential.
     */
    fun rootKeyEnc(local: List<Profiles.Profile>, base: String): String {
        val root = HostProfiles.address(HostProfiles.rootBase(base)).lowercase()
        return local.firstOrNull { p ->
            HostProfiles.address(p.url).lowercase() == root
        }?.keyEnc.orEmpty()
    }

    /** At most [PROBE_CONCURRENCY] probes per wave; the caller runs the waves in order. */
    fun batches(probes: List<Probe>, size: Int = PROBE_CONCURRENCY): List<List<Probe>> =
        probes.chunked(size.coerceAtLeast(1))

    /** The stored keys a single probe may try, in own→active order. */
    private fun attemptsFor(p: Probe): List<String> = buildList {
        if (p.keyEnc.isNotBlank()) add(p.keyEnc)
        if (p.fallbackKeyEnc.isNotBlank() && p.fallbackKeyEnc != p.keyEnc) add(p.fallbackKeyEnc)
    }.ifEmpty { listOf("") }

    /**
     * How many HTTP legs one probe can run at most: every key attempt asks the profile
     * route, and may then ask the root once when a root profile key is available.
     */
    fun probeLegs(p: Probe, rootKeyPresent: Boolean): Int {
        val perAttempt = if (rootKeyPresent && p.rootUrl.isNotBlank() && p.rootUrl != p.url) 2 else 1
        return attemptsFor(p).size * perAttempt
    }

    /**
     * The per-probe wait budget for the whole chain — not a fixed two-leg number. An
     * own→active trial with a root fallback can run four legs; timing it out early would
     * drop a completed key refusal and report the profile as merely unreachable.
     */
    fun probeBudgetMs(p: Probe, rootKeyPresent: Boolean): Long =
        probeLegs(p, rootKeyPresent) * PROBE_TIMEOUT_MS.toLong() + PROBE_TIMEOUT_SLACK_MS

    /** A probe's verdict: a 200 is the only proof a profile is usable. */
    fun probeSucceeded(status: Int): Boolean = status == 200

    /**
     * One probe's verdict, and the route that produced it — the #579 field-log line.
     *
     * `status` is what the profile's own route answered, or what the root answered when the
     * profile route did not exist; `reason` says which of those it was, so a log reader can
     * tell "this profile is gone" from "this gateway has no per-profile route".
     */
    data class Probed(
        val name: String,
        val host: String,
        val status: Int,
        val reason: String,
        /** The stored key that produced this verdict (or the last one tried). Never logged. */
        val keyEnc: String = "",
    ) {
        val reachable: Boolean get() = status == 200

        /**
         * 401/403 from **this profile's own route**: the host refused this profile's saved
         * credential. A root-fallback 401/403 is the root profile's credential, not this one.
         */
        val keyRefused: Boolean get() =
            (status == 401 || status == 403) && reason != "root-status"

        /** 401/403 from the root fallback: the root credential was refused, not this profile's. */
        val rootRefused: Boolean get() =
            reason == "root-status" && (status == 401 || status == 403)

        /** Alias used by the picker's refused-row state and the refused accounting. */
        val refused: Boolean get() = keyRefused

        /**
         * The stored key a profile-route 200 proved for this profile, or null. A root-fallback
         * 200 proves the gateway root with the root profile's credential, not this profile's
         * key, so it must never re-key the saved row.
         */
        val provedKeyEnc: String? get() =
            keyEnc.takeIf { reachable && reason != "root-fallback" && it.isNotBlank() }
    }

    /**
     * Whether a failed probe should ask the root before the profile is called unreachable.
     *
     * Only a 404 that is **not** the host's own missing-profile answer proves anything about
     * the route: a gateway that serves `/v1/models` and not `/p/<name>/v1/models` answers a
     * generic 404, and that 404 is a fact about the gateway, not about the profile. Every
     * other failure (401, 403, 500, a refused connection, a timeout) is an answer about the
     * profile and is taken as one.
     *
     * The guard the probe exists for survives: on a host that *does* serve `/p/<name>`
     * routes, a name the agent invented answers 404 **with** `Unknown or unconfigured
     * profile`, and is never rescued by the root.
     */
    fun rootProbeNeeded(profileStatus: Int, profileBody: String): Boolean =
        profileStatus == 404 && !ProfileReach.isMissingAnswer(profileStatus, profileBody)

    /**
     * Fold one probe's answers into a verdict. [rootStatus] is null when the root was not
     * asked (it is only asked when [rootProbeNeeded]).
     */
    fun probeVerdict(
        name: String,
        host: String,
        profileStatus: Int,
        profileBody: String,
        rootStatus: Int? = null,
        keyEnc: String = "",
    ): Probed = when {
        profileStatus == 200 -> Probed(name, host, 200, "profile-route", keyEnc)
        ProfileReach.isMissingAnswer(profileStatus, profileBody) ->
            Probed(name, host, profileStatus, "unknown-profile", keyEnc)
        // A 401/403 from the profile route is a credential refusal and is never rescued by
        // the root, even if a caller hands us a root status: the profile's own refusal wins.
        profileStatus == 401 || profileStatus == 403 ->
            Probed(name, host, profileStatus, "status", keyEnc)
        // A root 401/403 is likewise a refusal, never a fallback success; pin its precedence
        // over a root 200 (a root status is one value, but the rule is stated explicitly).
        rootStatus == 401 || rootStatus == 403 ->
            Probed(name, host, rootStatus, "root-status", keyEnc)
        rootStatus == 200 -> Probed(name, host, 200, "root-fallback", keyEnc)
        rootStatus != null -> Probed(name, host, rootStatus, "root-status", keyEnc)
        profileStatus < 0 -> Probed(name, host, profileStatus, "timeout", keyEnc)
        else -> Probed(name, host, profileStatus, "status", keyEnc)
    }

    /**
     * Run one probe's whole own→active trial chain against [probeOnce], resolving stored
     * key forms through [resolve]. Pure so the trial order, root credential, and preserved
     * refusal can be pinned off-device.
     *
     * The root fallback always carries the root profile's saved key ([rootKeyEnc]), never
     * the active named profile's. A root 401/403 refuses the root credential; it neither
     * marks this profile's saved key refused nor stops the own→active trial.
     */
    fun runProbe(
        p: Probe,
        local: List<Profiles.Profile>,
        resolve: (String) -> String,
        probeOnce: (String, String) -> Pair<Int, String>,
    ): Probed = runProbeFor(p, local, resolve) { _, url, key -> probeOnce(url, key) }

    /**
     * Same own→active trial chain, but the request callback also receives the [Probe] so the
     * transport can select that candidate profile's own `(profileId, origin)` certificate.
     */
    fun runProbeFor(
        p: Probe,
        local: List<Profiles.Profile>,
        resolve: (String) -> String,
        probeOnce: (Probe, String, String) -> Pair<Int, String>,
    ): Probed {
        val attempts = attemptsFor(p)
        val host = hostOf(p.url)
        var last = Probed(p.name, host, -1, "timeout")
        var refusedVerdict: Probed? = null
        val rootUrl = p.rootUrl
        val rootEnc = rootKeyEnc(local, HostProfiles.rootBase(p.url))
        for (enc in attempts) {
            val plain = resolve(enc)
            val (code, body) = probeOnce(p, p.url, plain)
            // Only a route that does not exist is re-asked at the root: the root answers
            // 200 for any working gateway, so using it for every failure would turn a
            // refused profile into a working one. The root fallback is the host root URL,
            // not modelsUrl(p.url) (which is p.url itself), and carries the root profile's
            // saved key, not the active connection key.
            val rootStatus = if (rootProbeNeeded(code, body) && rootUrl != p.url &&
                rootEnc.isNotBlank()) {
                val rootPlain = resolve(rootEnc)
                probeOnce(p, rootUrl, rootPlain).first
            } else null
            val verdict = probeVerdict(
                p.name, host, code, body, rootStatus, keyEnc = enc,
            )
            last = verdict
            if (verdict.reachable) break
            if (verdict.keyRefused || verdict.rootRefused) {
                if (verdict.keyRefused && verdict.reason == "status" && refusedVerdict == null) {
                    refusedVerdict = verdict
                }
                continue
            }
            break
        }
        // Any non-reachable fallback outcome (timeout, 404, a root-route refusal, or the
        // fallback key's own refusal) is not evidence about an own key that was already proven
        // refused; keep the own-key verdict so its key is the one recorded.
        return if (!last.reachable && refusedVerdict != null) refusedVerdict else last
    }

    /** The one line a probe writes: no key, no route, no body — the host and the verdict. */
    fun probeLine(p: Probed, ms: Long): String =
        "event=profiles-probe name=${p.name} host=${p.host} status=${p.status} " +
            "reason=${p.reason} reachable=${p.reachable} ms=$ms"

    /** A URL reduced to `host:port`, for a log line that must carry no path and no key. */
    fun hostOf(url: String): String {
        val noScheme = url.substringAfter("://", url)
        return noScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    }

    /** The registry after one proven answer, with the line the switcher should say. */
    data class Applied(
        val merge: HostProfiles.Merge,
        /** The names that answered their probe, in served order — what "Add" may offer. */
        val usable: List<HostProfiles.Served>,
        /** Served names whose probe failed for a non-key reason — never added. */
        val unreachable: List<String>,
        val added: Int,
        val line: String,
        /** Served names whose probe was a 401/403 key refusal — never added. */
        val refused: List<String> = emptyList(),
    )

    /**
     * Fold only the *proven* names into [local]. Outcomes are keyed by name: a
     * [ProfilesAsk.Probed] carries status/reason/key, and the legacy `Map<String, Boolean>`
     * shape is still accepted (true = 200, false = unavailable). Only a 200 is usable; a
     * 401/403 is reported in [Applied.refused], every other failure in
     * [Applied.unreachable]. A saved profile it matches is kept and marked unavailable by
     * [HostProfiles.merge] — nothing is removed or repointed — and the key that actually
     * proved a profile is persisted, which is how an own→active trial on a stale key heals.
     */
    fun settle(
        local: List<Profiles.Profile>,
        base: String,
        keyEnc: String,
        result: Result.Named,
        model: String = "",
        reachable: Map<String, *> = emptyMap<String, Any>(),
        probed: Map<String, Probed> = emptyMap(),
        text: LineText,
    ): Applied {
        fun outcomeFor(name: String): Probed {
            probed[name]?.let { return it }
            probed.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.let { return it.value }
            val raw = reachable[name]
                ?: reachable.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
            return when (raw) {
                is Probed -> raw
                is Boolean -> if (raw) Probed(name, "", 200, "profile-route")
                else Probed(name, "", -1, "unreachable")
                else -> Probed(name, "", -1, "unreachable")
            }
        }
        val outcomes = result.served.associate { it.name to outcomeFor(it.name) }
        val usable = result.served.filter { outcomes[it.name]?.reachable == true }
        val refused = result.served.filter {
            val o = outcomes[it.name]
            o != null && !o.reachable && o.keyRefused
        }.map { it.name }
        val unreachable = result.served.filter {
            val o = outcomes[it.name]
            o != null && !o.reachable && !o.keyRefused
        }.map { it.name }
        val default = usable.firstOrNull { it.name == result.default }?.name.orEmpty()
        val provedKeys = usable.mapNotNull { s ->
            outcomes[s.name]?.provedKeyEnc?.let { k -> s.name to k }
        }.toMap()
        val merged = HostProfiles.merge(
            local, base, keyEnc,
            HostProfiles.Answer.Advertised(usable, default), model,
            provedKeys = provedKeys,
        )
        return Applied(
            merged, usable, unreachable, merged.added.size,
            line(result, merged.added.size, unreachable.size, unreachable, refused.size, refused, text),
            refused = refused,
        )
    }

    /** The wording [line] needs; the UI supplies it from string resources. */
    interface LineText {
        fun added(count: Int): String
        fun notReachable(names: String): String
        fun refusedKey(names: String): String
        fun whole(count: Int): String
        fun noBlock(): String
        fun emptyBlock(): String
        fun unusable(count: Int): String
        fun timeout(): String
    }

    /**
     * The switcher's one line for a result. A partial refresh names both halves; a full one
     * is the familiar count. Each failure names which failure it was, never an empty list.
     *
     * [unreachableNames] / [refusedNames] make the partial line actionable. A 401/403 is
     * named as a **key refusal** (`harry refused the key`), never as "not reachable"; a
     * mixed result names the unreachable group first and the refused group second, both
     * truncated by [named] to three names plus `and N more`. Empty names fall back to the
     * count rather than inventing a name.
     */
    fun line(
        result: Result,
        added: Int = 0,
        unreachable: Int = 0,
        unreachableNames: List<String> = emptyList(),
        refused: Int = 0,
        refusedNames: List<String> = emptyList(),
        text: LineText,
    ): String = when (result) {
        is Result.Failed -> when (result.failure) {
            Failure.NO_BLOCK -> text.noBlock()
            Failure.EMPTY_BLOCK -> text.emptyBlock()
            Failure.UNUSABLE -> text.unusable(result.dropped)
            Failure.TIMEOUT -> text.timeout()
        }
        is Result.Named ->
            if (unreachable > 0 || refused > 0) {
                val parts = mutableListOf(text.added(added))
                if (unreachable > 0) parts += text.notReachable(named(unreachableNames, unreachable))
                if (refused > 0) parts += text.refusedKey(named(refusedNames, refused))
                parts.joinToString(" · ")
            } else text.whole(result.served.size)
    }

    /**
     * The names behind "not reachable" / "refused the key": up to three, then a count. A
     * count alone told the owner of #579 that something was wrong and nothing about what to
     * do, and the profile name is the one word that sends him to the right place on the host.
     */
    private fun named(names: List<String>, count: Int): String {
        val shown = names.take(3)
        if (shown.isEmpty()) return "$count"
        if (names.size > shown.size) return shown.joinToString(", ") + " and ${names.size - shown.size} more"
        return if (shown.size == 1) shown[0] else shown.dropLast(1).joinToString(", ") + " and " + shown.last()
    }

    /**
     * The ask line's `reason=`: why this refresh ended the way it did. The status says what
     * the host answered; this says what the app made of it, which is the half the field log
     * could not state for #579.
     *
     * Named results: `whole` (everything proved), `partial` (some unreachable), `refused`
     * (only key refusals) or `mixed` (both refusals and other unreachable names).
     */
    fun reasonOf(result: Result, unreachable: Int = 0, refused: Int = 0): String = when (result) {
        is Result.Named -> when {
            unreachable > 0 && refused > 0 -> "mixed"
            refused > 0 -> "refused"
            unreachable > 0 -> "partial"
            else -> "whole"
        }
        is Result.Failed -> when (result.failure) {
            Failure.NO_BLOCK -> "no-block"
            Failure.EMPTY_BLOCK -> "empty-block"
            Failure.UNUSABLE -> "unusable"
            Failure.TIMEOUT -> "timeout"
        }
    }

    // ---- cache and refresh ----

    /** What the user did. Only two of these may ever cost a turn. */
    enum class AskKind { CONNECT, REFRESH, SWITCHER_OPEN }

    /** What the caller should do now. */
    enum class AskDecision {
        /** Run the ask. */
        NOW,

        /** Render the cache instantly — the switcher opened, or a fresh answer exists. */
        READ_CACHE,

        /** A manual refresh inside [REFRESH_MIN_MS] of the last ask: refused. */
        REFUSE_RECENT,

        /** A call is live: remember it and run when the call ends. */
        DEFER,
    }

    /**
     * The whole refresh policy in one pure function:
     *  * opening the switcher never asks — it reads the cache (the reason a cache exists);
     *  * a live call defers any ask, so a refresh can never disturb a conversation;
     *  * a connect asks only when there is no answer younger than [CACHE_FRESH_MS]: a fresh
     *    cache is rendered with its age and costs nothing;
     *  * a manual refresh is what sends the turn, and asks only when the last ask is at
     *    least [REFRESH_MIN_MS] old.
     *
     * [lastAskedAt] is the cache's clock: 0 means the host was never asked, so there is no
     * answer to render.
     */
    fun decide(kind: AskKind, lastAskedAt: Long, now: Long, callLive: Boolean): AskDecision {
        if (kind == AskKind.SWITCHER_OPEN) return AskDecision.READ_CACHE
        if (callLive) return AskDecision.DEFER
        val fresh = lastAskedAt > 0L && now - lastAskedAt < CACHE_FRESH_MS
        if (kind == AskKind.CONNECT) return if (fresh) AskDecision.READ_CACHE else AskDecision.NOW
        return if (lastAskedAt <= 0L || now - lastAskedAt >= REFRESH_MIN_MS) AskDecision.NOW
        else AskDecision.REFUSE_RECENT
    }

    /** `profiles from this host · checked 4 min ago` — freshness shown, never hidden. */
    fun freshness(askedAt: Long, now: Long): String {
        val mins = (now - askedAt).coerceAtLeast(0L) / 60_000L
        val age = when {
            mins < 1L -> "just now"
            mins < 60L -> "$mins min ago"
            else -> "${mins / 60L} h ago"
        }
        return "profiles from this host · checked $age"
    }
}
