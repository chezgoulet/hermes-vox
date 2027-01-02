package com.hermesvox

/**
 * CommandCatalog — the commands the app offers, grouped by what they do (#226).
 *
 * The stock list said `/compress` and nothing else; a person had to know the command to use
 * it. Each entry here states its effect in plain language, names the group a person would
 * look under (this conversation, the agent — never the subsystem that does the work), states
 * what it loses when it loses something, and declares a [Category] — the closed
 * vocabulary the being animates a command from (#227), so a new command inherits its motion
 * by saying what kind of thing it does.
 *
 * It also says how a command can report itself. A command that runs in place reports
 * queued / running / done / failed on its own row; one that opens a card reports nothing on
 * the row — the card is its report, and the tap itself says where it went. (#226 printed
 * "opens a card" on every such row; the owner's rule is no helper line that says what the
 * control already says.) No spinner, no invented percentage — the same rule as the
 * operations line, #281.
 *
 * Pure JVM, so the catalogue's copy and its rules are proven off-device.
 */
object CommandCatalog {

    /**
     * What the command is *for*, in the words a person uses — the groups the screen shows, in
     * screen order (labels come from [CommandCopy]). Two, not four: the commands under four headers left two headers holding
     * one row each, which is a heading per command, not a grouping. The label is what the
     * header prints, so a command cannot appear without one.
     */
    enum class Group(val labelKey: String) {
        CONVERSATION("hv_cmd_group_conversation"),
        AGENT("hv_cmd_group_agent"),
    }

    /** What a command does to the world, in the being's terms (#227). */
    enum class Category { CLEAR, CONDENSE, CONNECT, INSPECT, CHOOSE, INFORM }

    /** [INLINE] runs in place and reports running → done / failed on its row; [CARD] opens
     *  its own view (a chooser, a status card) and closes the sheet. */
    enum class Kind { INLINE, CARD }

    data class Command(
        val name: String,
        val aliases: List<String>,
        val group: Group,
        /** Resource key for what it does, in one line. */
        val effectKey: String,
        /** Resource key for what it loses, in one line — null when nothing is lost, or when
         *  the row states nothing beyond its name and its effect. The line is always quiet
         *  ink: no command row is drawn as a warning (owner, 2026-11-06). */
        val costKey: String?,
        val category: Category,
        val kind: Kind,
        /** #284: the words a person uses for what they want, not for the command. */
        val keywords: List<String> = emptyList(),
        /** Whether the sheet lists it. `/help` answers a typed or spoken "/help", but on the
         *  sheet it would be a row that opens a copy of the sheet. */
        val listed: Boolean = true,
        /** The row's own drawing, when its category's still would say the wrong thing (#3).
         *  Null means "the category's still" ([CommandMotion.verbFor]). `/clear` and `/new`
         *  are both CLEAR to the being — one empties the screen, one starts a thread — so
         *  `/new` names [Marks.Mark.NEW_THREAD] and the two rows stop looking identical. */
        val glyph: Marks.Mark? = null,
        /** Resource key for a visible row title that is not a slash command (the share row).
         *  Slash command names stay literal above. */
        val titleKey: String? = null,
    )

    /** Every command the catalogue has. Nothing is optional any more — the bug-report command
     *  and its switch are gone: the sheet, /help and a typed word all read this list. */
    fun commands(): List<Command> = ALL

    val ALL: List<Command> = listOf(
        Command(CompressCommand.NAME, listOf(CompressCommand.ALIAS), Group.CONVERSATION,
            effectKey = "hv_cmd_compress_effect",
            costKey = "hv_cmd_compress_cost",
            category = Category.CONDENSE, kind = Kind.INLINE,
            listOf("slow", "too long", "summarize", "summarise", "shorten", "memory full", "context")),
        // The owner removed this row's caution line on 2026-11-06: the row keeps its name and
        // its one-line description, and nothing else. `/clear` is told apart from `/new` by
        // what it says and the mark it draws, never by a warning colour.
        Command("/clear", listOf("/reset"), Group.CONVERSATION,
            effectKey = "hv_cmd_clear_effect",
            costKey = null,
            category = Category.CLEAR, kind = Kind.INLINE,
            listOf("wipe", "clean", "erase", "screen")),
        Command("/new", emptyList(), Group.CONVERSATION,
            effectKey = "hv_cmd_new_effect",
            costKey = null,
            category = Category.CLEAR, kind = Kind.INLINE,
            listOf("start over", "fresh", "new topic", "forget", "begin again"),
            glyph = Marks.Mark.NEW_THREAD),
        // #437: the other half of /new — pick up a thread that already exists. It left Alpha
        // with the Sessions set, so it is in the catalogue for every install (#437, D39).
        Command(Sessions.COMMAND, emptyList(), Group.CONVERSATION,
            effectKey = "hv_cmd_sessions_effect",
            costKey = null,   // nothing is lost: the session keeps its history, and so does this app
            category = Category.CHOOSE, kind = Kind.CARD,
            listOf("session", "conversation", "thread", "history", "resume", "pick up",
                "earlier", "desktop", "before", "past"),
            // #3: a list of the threads the host already has. /models chose the PULSE nucleus
            // too, and the two rows sat one above the other in the sheet looking identical.
            glyph = Marks.Mark.SESSIONS),
        Command("/models", emptyList(), Group.AGENT,
            effectKey = "hv_cmd_models_effect",
            costKey = "hv_cmd_models_cost",
            category = Category.CHOOSE, kind = Kind.CARD,
            listOf("smarter", "faster", "cheaper", "switch", "brain", "llm", "model")),
        // Profiles left Alpha on 2026-11-06 (#436, D39), so the switcher is a command every
        // install has.
        Command("/profiles", emptyList(), Group.AGENT,
            effectKey = "hv_cmd_profiles_effect",
            costKey = "hv_cmd_profiles_cost",
            category = Category.CHOOSE, kind = Kind.CARD,
            listOf("profile", "agent", "another agent", "who am i talking to", "switch agent",
                "connection", "home", "work"),
            // #3: /models chooses and draws PULSE; this row chooses an *agent*, and the two are
            // neighbours on the sheet now that profiles is ungated.
            glyph = Marks.Mark.SWITCH),
        Command("/reconnect", emptyList(), Group.AGENT,
            effectKey = "hv_cmd_reconnect_effect",
            costKey = null,   // nothing is lost: the thread and the call both survive
            category = Category.CONNECT, kind = Kind.INLINE,
            listOf("offline", "not working", "can't reach", "cannot reach", "disconnected", "retry", "stuck", "frozen")),
        Command("/health", listOf("/status"), Group.AGENT,
            effectKey = "hv_cmd_health_effect",
            costKey = null,   // it asks and reports; nothing changes
            category = Category.INSPECT, kind = Kind.CARD,
            listOf("is it working", "server", "gateway", "up", "down", "version", "status")),
        Command("/help", emptyList(), Group.AGENT,
            effectKey = "hv_cmd_help_effect",
            costKey = null,
            category = Category.INFORM, kind = Kind.CARD,
            listOf("how", "what can i", "list", "help"),
            listed = false),
    )

    /**
     * #370: the share row. It is deliberately **not** in [ALL]: its resource title is an
     * artifact action, not a slash command, so the catalogue's command invariants (names,
     * groups, aliases, `/help`) stay true. It still uses the same row grammar, the same cost
     * line and one of the six motions ([Category.CHOOSE] → pulse).
     */
    val SHARE: Command = Command(
        name = "share",
        aliases = emptyList(),
        group = Group.CONVERSATION,
        effectKey = "hv_cmd_share_effect",
        costKey = null,   // nothing is sent from this row; the share card asks before anything goes
        category = Category.CHOOSE,
        kind = Kind.CARD,
        keywords = listOf("share", "file", "clipboard", "attach", "document", "send file"),
        // #3: the platform's share mark, not the nucleus the CHOOSE motion would give it —
        // this row opens Android's share, and the owners' eyes already know that drawing.
        glyph = Marks.Mark.SHARE,
        titleKey = "hv_cmd_share_title",
    )

    /** The command a typed or spoken name means, by its name or an alias. Null for a name no
     *  build answers to, exactly like `/nope`. */
    fun find(name: String): Command? {
        val n = name.trim().lowercase()
        return (commands() + SHARE).firstOrNull { it.name.lowercase() == n || n in it.aliases }
    }

    /** The sheet in screen order: groups in [Group] order, listed commands in catalogue order.
     *  [all] includes the unlisted ones (the /help card is written from every command). */
    fun grouped(all: Boolean = false): List<Pair<Group, List<Command>>> =
        Group.values().map { g -> g to commands().filter { it.group == g && (all || it.listed) } }
            .filter { it.second.isNotEmpty() }

    /** Whether the row can report this command's own progress. A card command's work happens
     *  in the view it opens, so its row says where to look instead of showing a state it
     *  cannot see (#226). */
    fun reportsOnRow(c: Command): Boolean = c.kind == Kind.INLINE

    /** A command's state on its row (#226): never a toast, an endless spinner or a made-up
     *  percentage. */
    enum class RunState(val labelKey: String?) {
        IDLE(null),
        QUEUED("hv_cmd_state_queued"),
        RUNNING("hv_cmd_state_running"),
        DONE("hv_cmd_state_done"),
        FAILED("hv_cmd_state_failed"),
    }

    /**
     * The words in a row's state slot. A long-running command says the still-working copy after
     * [Operations.LONG_MS] — the same move as the operations line (#281): the first change is
     * the indeterminate phrase, never a number that claims progress.
     */
    fun stateText(copy: CommandCopy, c: Command, s: RunState, elapsedMs: Long = 0L): String =
        copy.stateText(c, s, elapsedMs)

    // ---- #284: find a command by what you want to do -------------------------------------

    /**
     * The commands that match [query], best first. Matched against what a person would say —
     * the effect line and each command's keywords — as well as its name, so "it's slow" finds
     * /compress and "can't reach it" finds /reconnect. A blank query is the whole catalogue.
     *
     * Nothing on a screen searches since #500: the sheet shows its groups. The vocabulary
     * stays because it is the catalogue's own — what a person means, not what a command is
     * called — and this is the single place that reads it.
     */
    fun search(query: String, copy: CommandCopy? = null): List<Command> {
        val q = query.trim().lowercase().removePrefix("/")
        if (q.isEmpty()) return commands()
        val words = q.split(Regex("[^a-z0-9']+")).filter { it.length >= 2 }
        fun score(c: Command): Int {
            var s = 0
            val names = (listOf(c.name) + c.aliases).map { it.removePrefix("/") }
            if (names.any { it.startsWith(q) }) s += 10
            for (k in c.keywords) if (q.contains(k) || k.contains(q)) s += 6
            val effect = copy?.effect(c)?.lowercase().orEmpty()
            for (w in words) {
                if (names.any { it.startsWith(w) }) s += 4
                if (c.keywords.any { k -> k.split(' ').any { it.startsWith(w) } }) s += 2
                if (effect.isNotEmpty() && Regex("\\b" + Regex.escape(w)).containsMatchIn(effect)) s += 1
            }
            return s
        }
        return (commands() + SHARE).map { it to score(it) }.filter { it.second > 0 }
            .sortedByDescending { it.second }.map { it.first }
    }

    /** What the app knows about the moment, for [suggest]. */
    data class Situation(val connected: Boolean, val lastTurnFailed: Boolean, val sessionTurns: Long)

    /** A conversation this long is worth offering a compaction (a heuristic, not a measure:
     *  retire or tune it if the field says the offer comes too early or too late). */
    const val COMPRESS_AFTER_TURNS = 16L

    /**
     * The colour token every command row is drawn in — one token, whatever the command
     * (owner, 2026-11-06). `/clear` and `/new` used to be given their own colour so they
     * stood out from the other rows; they are told apart by their wording and their marks,
     * not by a colour that makes one row look like a warning. [rowInk] answers for every
     * row, so a new command cannot arrive with a colour of its own.
     */
    const val ROW_INK = "hv_cyan"

    /** The token [c]'s row is drawn in: [ROW_INK], the same for every command by design.
     *  The parameter is deliberate — the answer is a property of "a command row", not of
     *  this command, and the test states it that way for `/clear` and `/new` too. */
    @Suppress("UNUSED_PARAMETER")
    fun rowInk(c: Command): String = ROW_INK

    /** What a row says when its command fits the moment (#284/#499) — the row's own state
     *  slot, so the screen marks the row it already has rather than repeating it. */
    const val FITS_NOW = CommandCopy.FITS_NOW_KEY

    /** The commands that fit now — the interface revealing what became relevant (#284).
     *  Never more than two, and nothing when nothing fits. The sheet asks [fitsNow] of each
     *  row, so this list marks rows in place: a command has one home ([Group]) and one row. */
    fun suggest(s: Situation): List<Command> = when {
        !s.connected || s.lastTurnFailed -> listOfNotNull(find("/reconnect"), find("/health"))
        s.sessionTurns >= COMPRESS_AFTER_TURNS -> listOfNotNull(find(CompressCommand.NAME))
        else -> emptyList()
    }

    /** Whether one row fits the moment. The sheet marks the row it already has — its state
     *  slot reads [FITS_NOW] — instead of printing the command a second time under a heading
     *  of its own (#499: the screen showed `/reconnect` and `/health` twice). */
    fun fitsNow(c: Command, s: Situation): Boolean =
        suggest(s).any { it.name == c.name }

    /** The /help card, written from the catalogue so the two cannot disagree. */
    fun helpText(copy: CommandCopy): String = copy.helpText()
}
