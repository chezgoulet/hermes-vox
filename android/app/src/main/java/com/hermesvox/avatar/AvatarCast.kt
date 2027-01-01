package com.hermesvox.avatar

/**
 * AvatarCast — which object stands for which work.
 *
 * Keyed by the gateway's own tool names first, then by what a name contains, so a tool this build
 * has never heard of still gets something that fits. Pure, and held by `AvatarCastTest` against
 * the tools [com.hermesvox.Operations] can name.
 */
object AvatarCast {
    private val TOOLS = mapOf(
        "terminal" to "terminal", "process_manage" to "terminal", "execute_code" to "gears",
        "web_search" to "globe", "x_search" to "globe", "web_extract" to "book", "browser_navigate" to "globe",
        "read_file" to "book", "write_file" to "write", "patch" to "write", "search_files" to "radar",
        "memory" to "constellation", "session_search" to "radar",
        "skills_list" to "puzzle", "skill_view" to "puzzle", "skill_manage" to "puzzle",
        "vision_analyze" to "picture", "video_analyze" to "camera", "image_generate" to "picture", "video_generate" to "camera",
        "text_to_speech" to "record", "cronjob_manage" to "clock", "todo_list" to "checklist", "clarify" to "envelope",
    )

    /** Parts of a name, in the order they are tried. */
    private val HINTS = listOf(
        "weather" to "cloud", "calendar" to "calendar", "cron" to "clock", "timer" to "clock", "schedule" to "clock",
        "remind" to "bell", "alarm" to "bell", "notif" to "bell",
        "mail" to "envelope", "message" to "envelope", "telegram" to "envelope", "slack" to "envelope", "discord" to "envelope",
        "ha_" to "house", "home" to "house", "light" to "house",
        "map" to "map", "place" to "map", "route" to "map", "location" to "map", "flight" to "plane", "travel" to "plane",
        "music" to "record", "spotify" to "record", "audio" to "record", "speech" to "record",
        "photo" to "camera", "camera" to "camera", "video" to "camera", "image" to "picture", "vision" to "picture",
        "secret" to "lock", "auth" to "lock", "login" to "lock", "password" to "lock", "vault" to "lock",
        "git" to "branch", "commit" to "branch", "pull_request" to "branch",
        "health" to "heart", "stock" to "chart", "finance" to "chart", "chart" to "chart", "sql" to "chart", "data" to "chart",
        "download" to "vortex", "install" to "parcel", "package" to "parcel", "model" to "vortex",
        "deploy" to "rocket", "launch" to "rocket", "research" to "flask", "experiment" to "flask", "idea" to "bulb",
        "todo" to "checklist", "plan" to "checklist", "skill" to "puzzle",
        "memory" to "constellation", "recall" to "constellation", "ragamuffin" to "constellation",
        "shell" to "terminal", "terminal" to "terminal", "exec" to "terminal", "process" to "terminal",
        "code" to "gears", "build" to "gears", "test" to "gears", "compile" to "gears",
        "write" to "write", "edit" to "write", "patch" to "write", "search_files" to "radar", "find" to "radar", "grep" to "radar",
        "read" to "book", "extract" to "book", "file" to "book", "doc" to "book",
        "web" to "globe", "browser" to "globe", "search" to "globe", "fetch" to "globe", "http" to "globe",
    )

    /** When nothing fits. */
    const val PLAIN = "sphere"

    /** When the gateway has gone quiet in the middle of something. */
    const val WAITING = "hourglass"

    /** Work that is handed to helper agents, which the avatar shows as small ones of its kind. */
    fun isHandOff(tool: String): Boolean = tool.lowercase().let { "delegate" in it || "spawn" in it || "subagent" in it || "run_agent" in it }

    /** The object for a tool, by the gateway's name for it. */
    fun objectFor(tool: String?): String {
        val name = tool?.lowercase()?.trim().orEmpty()
        if (name.isEmpty()) return PLAIN
        TOOLS[name]?.let { return it }
        // a hint counts only where a word begins, so "ha_" is not in "alpha_beta"
        return HINTS.firstOrNull { (h, _) -> name.startsWith(h) || "_$h" in name || "-$h" in name || ".$h" in name || ":$h" in name }?.second ?: PLAIN
    }

    /** The app's shape tokens, for the commands that are shown with one (#227). */
    private val SHAPES = mapOf(
        "waveform" to "jellyfish", "scan" to "globe", "bracket" to "terminal", "infall" to "blackhole",
        "arc" to "lightning", "water" to "ripples", "nucleus" to "atom", "vortex" to "galaxy",
    )
    fun objectForShape(token: String): String = SHAPES[token] ?: token
}
