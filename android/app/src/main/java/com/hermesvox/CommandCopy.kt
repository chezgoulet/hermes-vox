package com.hermesvox

/**
 * CommandCopy — the resource-backed copy layer for the command menu.
 *
 * The catalogue is pure JVM: names, aliases, groups and runner states are logic, not display
 * text. Every visible word it shows reaches the screen through this layer, which resolves a
 * string-resource key. [CommandCopyAndroid] supplies the Android lookup for the selected app
 * locale; pure-JVM callers (and tests) supply their own lookup table.
 */
class CommandCopy(private val lookup: (String) -> String) {

    fun text(key: String): String = lookup(key)

    fun groupLabel(group: CommandCatalog.Group): String = lookup(group.labelKey)

    /** The row title: slash command names stay literal; the share row is a visible label. */
    fun title(c: CommandCatalog.Command): String = c.titleKey?.let { lookup(it) } ?: c.name

    fun effect(c: CommandCatalog.Command): String = lookup(c.effectKey)

    fun cost(c: CommandCatalog.Command): String? = c.costKey?.let { lookup(it) }

    fun stateLabel(s: CommandCatalog.RunState): String = s.labelKey?.let { lookup(it) } ?: ""

    /** The words in a row's state slot: never a spinner, a percentage or a number. */
    fun stateText(c: CommandCatalog.Command, s: CommandCatalog.RunState, elapsedMs: Long = 0L): String = when {
        !CommandCatalog.reportsOnRow(c) -> ""
        s == CommandCatalog.RunState.RUNNING && elapsedMs >= Operations.LONG_MS ->
            lookup(CommandCopy.STILL_WORKING_KEY)
        else -> stateLabel(s)
    }

    fun fitsNow(): String = lookup(CommandCopy.FITS_NOW_KEY)

    /** The /help card, written from the same catalogue and resource copy as the sheet. */
    fun helpText(): String =
        CommandCatalog.grouped(all = true).joinToString("\n\n") { (g, cmds) ->
            groupLabel(g) + "\n" + cmds.joinToString("\n") { c ->
                (listOf(c.name) + c.aliases).joinToString(" ") + " — " + effect(c)
            }
        }

    companion object {
        const val SHEET_TITLE_KEY = "hv_cmd_sheet_title"
        const val CLOSE_KEY = "hv_cmd_close"
        const val STILL_WORKING_KEY = "hv_cmd_state_still_working"
        const val FITS_NOW_KEY = "hv_cmd_fits_now"
    }
}
