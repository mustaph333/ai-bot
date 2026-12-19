package com.jinxxs.phonecat

import android.content.Context

/**
 * Multi-task in one breath (Isaac 2026-12-19, Jarvis reel):
 * "remind me to call Jack at 4, add milk to shopping list,
 * flashlight on and what is 20 percent of 140" splits on
 * commas / "then" / "and" and runs each command in order,
 * captioned Task 1/4, 2/4… Dangerous steps still ask their
 * spoken yes (the queue waits), "stop" cancels the rest.
 *
 * All-or-nothing safety: EVERY segment must classify as a
 * real command, otherwise nothing splits — so chat ("i like
 * anime and arc raiders"), free text ("remember milk and
 * eggs", "journal today was good and long") and single
 * flows that contain "and" ("open whatsapp and tap chats",
 * "send whatsapp to … saying …") are never chopped up.
 */
object MultiTask {

    const val MAX_TASKS = 5

    // Whole-phrase prefixes whose text is free-form: an "and"
    // inside belongs to the sentence, not a new task.
    private val FREE_TEXT_STARTS = listOf(
        "remember", "journal", "type", "write", "send whatsapp",
        "when i say", "cook", "teach me", "translate mode",
        "record note", "note this", "gift idea", "i feel",
        "i spent", "add subscription", "video idea",
        "video hook", "title for", "keywords for"
    )

    private val ONE_WORD_COMMANDS = setOf(
        "weather", "battery", "time", "date", "news",
        "briefing", "reminders", "timers", "suggestion",
        "workout", "sos"
    )

    /**
     * Split an already-normalized phrase on "and then" /
     * "then" / "and". Returns the task list (2..MAX_TASKS)
     * or empty when it is not a clean multi-command.
     * Used by Comprehension.classify so the judge lets a
     * multi-command through as one Act verdict.
     */
    fun segments(normalized: String): List<String> {
        val t = normalized.trim()
        if (!t.contains(" and ") && !t.contains(" then ")) {
            return emptyList()
        }
        if (FREE_TEXT_STARTS.any { t.startsWith(it) }) {
            return emptyList()
        }
        // Single flows that legitimately contain "and".
        if (PhoneControl.parse(t) != null) return emptyList()
        val parts = t.split(
            Regex("\\s+(?:and then|then|and)\\s+")
        ).map { it.trim().trimStart(',', ' ') }
            .filter { it.isNotBlank() }
        return validate(parts)
    }

    /**
     * Split the RAW heard phrase (commas still present —
     * normalize() strips them) and normalize each segment.
     * This is the entry OverlayService uses, so comma lists
     * work too: "flashlight on, weather, battery".
     */
    fun splitRaw(ctx: Context, raw: String): List<String> {
        val whole = Comprehension.normalize(ctx, raw)
        if (FREE_TEXT_STARTS.any { whole.startsWith(it) }) {
            return emptyList()
        }
        if (PhoneControl.parse(whole) != null) return emptyList()
        val marked = raw.replace(Regex("[,;]"), " then ")
        val parts = marked.split(
            Regex(
                "\\s+(?:and then|then|and)\\s+",
                RegexOption.IGNORE_CASE
            )
        ).map { Comprehension.normalize(ctx, it) }
            .map { it.removePrefix("please ").trim() }
            .filter { it.isNotBlank() }
        if (parts.size < 2) return segments(whole)
        return validate(parts)
    }

    /** Every segment must be a real command, else no split. */
    private fun validate(parts: List<String>): List<String> {
        if (parts.size < 2 || parts.size > MAX_TASKS) {
            return emptyList()
        }
        val deduped = mutableListOf<String>()
        for (part in parts) {
            if (deduped.lastOrNull() != part) deduped.add(part)
        }
        if (deduped.size < 2) return emptyList()
        for (part in deduped) {
            val words = part.split(" ").filter { it.isNotBlank() }
            if (words.size < 2 && part !in ONE_WORD_COMMANDS) {
                return emptyList()
            }
            val intent = Comprehension.classify(part)
            if (intent in setOf(
                    Comprehension.Intent.CHAT,
                    Comprehension.Intent.QUESTION,
                    Comprehension.Intent.COMMAND_UNKNOWN,
                    Comprehension.Intent.GREETING,
                    Comprehension.Intent.STOP,
                    Comprehension.Intent.MULTI_TASK
                )
            ) return emptyList()
        }
        return deduped
    }
}
