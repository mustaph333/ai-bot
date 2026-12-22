package com.jinxxs.phonecat

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.util.Calendar
import java.util.Locale

/**
 * Natural core commands, parsed locally (no key, no quota):
 * email draft (never sent by Bro), calendar add/move (editor
 * opens, the user confirms the save), YouTube search/open,
 * dictation and text editing. Phrasing is deliberately natural:
 * "can you let my boss know I am sick tomorrow",
 * "move my movie to Friday 11am", "open up a YouTube mukbang".
 * OverlayService executes; every result gets an instant
 * acknowledgement and a short confirmation.
 */
object CoreCommands {

    sealed class Command {
        /** Draft only: recipient may be a name/role, never sent. */
        data class EmailDraft(
            val to: String, val subject: String, val body: String
        ) : Command()
        /** [beginMs] null = open editor with title only. */
        data class CalendarAdd(
            val title: String, val beginMs: Long?
        ) : Command()
        /** Open the calendar so the user can move [title];
         *  Bro never edits an existing event silently. */
        data class CalendarMove(
            val title: String, val whenText: String,
            val beginMs: Long?
        ) : Command()
        data class YouTube(val query: String) : Command()
        object DictateStart : Command()
        object DictateStop : Command()
        data class DictateText(val text: String) : Command()
        /** Rewrite the clipboard text per [instruction]. */
        data class EditClipboard(val instruction: String) : Command()
        /** Rewrite [text] per [instruction]. */
        data class EditText(
            val text: String, val instruction: String
        ) : Command()
    }

    private val WEEKDAYS = mapOf(
        "sunday" to Calendar.SUNDAY, "monday" to Calendar.MONDAY,
        "tuesday" to Calendar.TUESDAY,
        "wednesday" to Calendar.WEDNESDAY,
        "thursday" to Calendar.THURSDAY,
        "friday" to Calendar.FRIDAY, "saturday" to Calendar.SATURDAY
    )

    /** Parse a normalized (lowercase, cleaned) phrase. */
    fun parse(raw: String): Command? {
        var t = raw.lowercase(Locale.US).trim()
            .replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return null
        // Polite lead-ins are still commands.
        t = t.replace(
            Regex(
                "^(please |can you |could you |will you |" +
                    "would you |hey bro |bro |hey nova |nova )"
            ), ""
        ).trim().removeSuffix(" please").trim()
        if (t.isEmpty()) return null

        parseDictation(t)?.let { return it }
        parseEdit(t)?.let { return it }
        parseYouTube(t)?.let { return it }
        parseEmail(t)?.let { return it }
        parseCalendarMove(t)?.let { return it }
        parseCalendarAdd(t)?.let { return it }
        return null
    }

    // ---------- dictation / edit ----------

    private fun parseDictation(t: String): Command? {
        if (t in setOf(
                "start dictation", "dictation mode",
                "take dictation", "dictate mode",
                "start dictating"
            )
        ) return Command.DictateStart
        if (t in setOf(
                "stop dictation", "finish dictation",
                "end dictation", "stop dictating",
                "dictation done"
            )
        ) return Command.DictateStop
        Regex("^dictate[: ]+(.+)$").find(t)?.let { m ->
            val text = m.groupValues[1].trim()
            if (text.isNotBlank() && text != "mode") {
                return Command.DictateText(text)
            }
        }
        return null
    }

    private fun parseEdit(t: String): Command? {
        // "edit this: <text>" / "rewrite: <text>"
        Regex(
            "^(edit|rewrite|fix|polish|shorten) " +
                "(?:this|that)[: ]+(.+)$"
        ).find(t)?.let { m ->
            return Command.EditText(
                m.groupValues[2].trim(),
                "Edit this text: make it clear and correct, " +
                    "keep the meaning and tone."
            )
        }
        Regex("^(rewrite|edit|fix|polish)[: ]+(.+)$")
            .find(t)?.let { m ->
                val rest = m.groupValues[2].trim()
                if (rest.split(" ").size >= 4) {
                    return Command.EditText(
                        rest,
                        "Edit this text: make it clear and " +
                            "correct, keep the meaning and tone."
                    )
                }
            }
        // Clipboard edits: "make my clipboard shorter",
        // "fix the grammar of my copied text", ...
        if (("clipboard" in t || "copied text" in t ||
                "copied" in t) &&
            listOf(
                "edit", "rewrite", "fix", "polish", "shorten",
                "shorter", "grammar", "formal", "translate",
                "summarise", "summarize", "improve"
            ).any { it in t }
        ) {
            return Command.EditClipboard(
                "Follow this instruction for the text: $t. " +
                    "Keep the meaning unless asked otherwise."
            )
        }
        if (t in setOf(
                "edit this", "rewrite this", "fix this text",
                "polish this", "make this shorter",
                "fix the grammar", "edit my text"
            )
        ) {
            return Command.EditClipboard(
                "Edit this text: make it clear and correct, " +
                    "keep the meaning and tone."
            )
        }
        return null
    }

    // ---------- YouTube ----------

    private fun parseYouTube(t: String): Command? {
        // "search youtube for X" / "youtube search X"
        Regex(
            "^(?:search|find)(?: on)? youtube(?: for)? (.+)$"
        ).find(t)?.let {
            return Command.YouTube(cleanQuery(it.groupValues[1]))
        }
        Regex("^youtube (?:search )?(?:for )?(.+)$")
            .find(t)?.let {
                val q = cleanQuery(it.groupValues[1])
                if (q.isNotBlank()) return Command.YouTube(q)
            }
        // "open up a youtube mukbang" / "open youtube X"
        Regex(
            "^(?:open|play|watch|find)(?: up)? " +
                "(?:a |an |the )?youtube (.+)$"
        ).find(t)?.let {
            return Command.YouTube(cleanQuery(it.groupValues[1]))
        }
        // "play X on youtube" / "watch X on youtube" /
        // "search X on youtube"
        Regex(
            "^(?:play|watch|search|find) (.+?) on youtube$"
        ).find(t)?.let {
            return Command.YouTube(cleanQuery(it.groupValues[1]))
        }
        return null
    }

    private fun cleanQuery(q: String): String =
        q.trim().removePrefix("for ").removePrefix("a ")
            .removePrefix("an ").removePrefix("the ")
            .removeSuffix(" please").trim()

    // ---------- email draft (never send) ----------

    private fun parseEmail(t: String): Command? {
        // "draft/write/compose an email to X about Y"
        Regex(
            "^(?:draft|write|compose|create|prepare) " +
                "(?:an? )?(?:email|mail|message) to (.+)$"
        ).find(t)?.let { m ->
            val (to, about) = splitAbout(m.groupValues[1])
            return emailDraft(to, about)
        }
        // "email X about Y" / "send an email to X about Y"
        // (still draft-only; Bro never sends email).
        Regex(
            "^(?:send )?(?:an? )?(?:email|mail)(?: to)? (.+)$"
        ).find(t)?.let { m ->
            val rest = m.groupValues[1].trim()
            // Bare "email" with no recipient is not a command.
            if (rest.isNotBlank() && rest != "app") {
                val (to, about) = splitAbout(rest)
                if (to.isNotBlank()) return emailDraft(to, about)
            }
        }
        // "let my boss know I am sick tomorrow"
        Regex("^let (.+?) know (?:that )?(.+)$")
            .find(t)?.let { m ->
                return emailDraft(
                    m.groupValues[1].trim(),
                    m.groupValues[2].trim()
                )
            }
        // "tell my boss I am sick" — only for work recipients,
        // so ordinary "tell him ..." chat is never hijacked.
        Regex(
            "^tell (my boss|my manager|my team|my teacher|" +
                "my professor|the boss|the manager|hr) " +
                "(?:that )?(.+)$"
        ).find(t)?.let { m ->
            return emailDraft(
                m.groupValues[1].trim(),
                m.groupValues[2].trim()
            )
        }
        return null
    }

    private fun splitAbout(rest: String): Pair<String, String> {
        val parts = rest.split(
            Regex(" (?:about|saying|that) "), limit = 2)
        return parts[0].trim() to
            parts.getOrNull(1)?.trim().orEmpty()
    }

    private fun emailDraft(to: String, about: String): Command {
        val reason = about.trim().trim('.', '!')
        val subject = when {
            reason.isBlank() -> ""
            "sick" in reason || "ill" in reason -> "Sick day"
            "late" in reason -> "Running late"
            "meeting" in reason -> "Meeting"
            "reschedule" in reason -> "Rescheduling"
            "thank" in reason -> "Thank you"
            else -> reason.split(" ").take(5)
                .joinToString(" ")
                .replaceFirstChar { it.uppercase() }
        }
        val body = if (reason.isBlank()) {
            "Hi,\n\n"
        } else {
            "Hi,\n\nI wanted to let you know " +
                sentence(reason) + "\n\nThanks,\n"
        }
        return Command.EmailDraft(to.trim(), subject, body)
    }

    /** "i m sick tomorrow" -> "I am sick tomorrow." */
    private fun sentence(reason: String): String {
        var s = reason
            .replace(Regex("\\bi m\\b"), "I am")
            .replace(Regex("\\bi ll\\b"), "I will")
            .replace(Regex("\\bi ve\\b"), "I have")
            .replace(Regex("\\bcan t\\b"), "cannot")
            .replace(Regex("\\bwon t\\b"), "will not")
            .replace(Regex("\\bi\\b"), "I")
        s = s.replaceFirstChar { it.lowercase() }
        if (!s.endsWith(".") && !s.endsWith("!")) s += "."
        return s
    }

    // ---------- calendar ----------

    private fun parseCalendarMove(t: String): Command? {
        Regex(
            "^(?:move|reschedule|shift|change) " +
                "(?:my |the )?(.+?) to (.+)$"
        ).find(t)?.let { m ->
            val title = m.groupValues[1].trim()
                .removeSuffix(" event").trim()
            val whenText = m.groupValues[2].trim()
            // Only when the target looks like a day/time, so
            // "change the volume to ..." is never hijacked.
            if (title.isNotBlank() && looksLikeWhen(whenText)) {
                return Command.CalendarMove(
                    title, whenText, beginMs(whenText))
            }
        }
        return null
    }

    private fun parseCalendarAdd(t: String): Command? {
        Regex(
            "^(?:add|put|schedule|create|book) " +
                "(?:a |an |the )?" +
                "(?:calendar )?(?:event |meeting |appointment )?" +
                "(.+)$"
        ).find(t)?.let { m ->
            val rest = m.groupValues[1].trim()
            // Require a day/time or an explicit calendar word,
            // so "add milk to the list" stays chat/agent work.
            val explicit = t.contains("calendar") ||
                t.contains("event") || t.contains("meeting") ||
                t.contains("appointment") ||
                t.startsWith("schedule")
            if (rest.isBlank()) return null
            if (!explicit && !looksLikeWhen(rest)) return null
            // "book a table tomorrow" is not a calendar event.
            if (t.startsWith("book") && !explicit) return null
            val title = stripWhen(rest)
            if (title.isBlank()) return null
            return Command.CalendarAdd(title, beginMs(rest))
        }
        // "remind me" is Reminders, not calendar; leave it.
        return null
    }

    private fun looksLikeWhen(text: String): Boolean {
        val t = text.lowercase(Locale.US)
        if ("tomorrow" in t || "today" in t || "tonight" in t) {
            return true
        }
        if (WEEKDAYS.keys.any { Regex("\\b$it\\b").containsMatchIn(t) }) {
            return true
        }
        return Regex(
            "\\b\\d{1,2}(:\\d{2})?\\s*(am|pm)\\b").containsMatchIn(t)
    }

    /** Title with day/time phrases removed. */
    private fun stripWhen(text: String): String {
        var s = text
        s = s.replace(
            Regex(
                "\\b(on |for |at )?(tomorrow|today|tonight|" +
                    WEEKDAYS.keys.joinToString("|") + ")\\b"
            ), " "
        )
        s = s.replace(
            Regex("\\bat \\d{1,2}(:\\d{2})?\\s*(am|pm)?\\b"), " ")
        s = s.replace(
            Regex("\\b\\d{1,2}(:\\d{2})\\s*(am|pm)?\\b"), " ")
        s = s.replace(Regex("\\s+"), " ").trim()
            .removeSuffix(" on").removeSuffix(" at")
            .removeSuffix(" for").trim()
        return s.replaceFirstChar { it.uppercase() }
    }

    /** Begin time from a day/time phrase, or null. */
    fun beginMs(text: String): Long? {
        val t = text.lowercase(Locale.US)
        val cal = Calendar.getInstance()
        var daySet = false
        when {
            "tomorrow" in t -> {
                cal.add(Calendar.DAY_OF_YEAR, 1); daySet = true
            }
            "today" in t || "tonight" in t -> daySet = true
            else -> {
                val day = WEEKDAYS.entries.firstOrNull {
                    Regex("\\b${it.key}\\b").containsMatchIn(t)
                }?.value
                if (day != null) {
                    var add = (day - cal.get(Calendar.DAY_OF_WEEK) + 7) % 7
                    // Same weekday named again means next week
                    // when no future time today is implied.
                    if (add == 0 && parseTime(t) == null) add = 7
                    cal.add(Calendar.DAY_OF_YEAR, add)
                    daySet = true
                }
            }
        }
        val time = parseTime(t)
        if (!daySet && time == null) return null
        if (time != null) {
            cal.set(Calendar.HOUR_OF_DAY, time.first)
            cal.set(Calendar.MINUTE, time.second)
        } else {
            cal.set(Calendar.HOUR_OF_DAY, 9)
            cal.set(Calendar.MINUTE, 0)
        }
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        // A time already past today rolls to tomorrow.
        if (!daySet && cal.timeInMillis <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun parseTime(t: String): Pair<Int, Int>? {
        val m = Regex(
            "\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)\\b"
        ).find(t) ?: Regex("\\bat (\\d{1,2}):(\\d{2})\\b")
            .find(t) ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        when (m.groupValues.getOrNull(3)) {
            "pm" -> if (hour in 1..11) hour += 12
            "am" -> if (hour == 12) hour = 0
        }
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour to minute
    }

    // ---------- first-run: name + favourite apps ----------

    /** "my name is Sam" / "call me Sam" / bare "Sam" -> "Sam". */
    fun parseUserName(raw: String): String? {
        val t = raw.trim().trim('.', '!', '?')
        if (t.isBlank()) return null
        val lower = t.lowercase(Locale.US)
        for (prefix in listOf(
            "my name is ", "call me ", "i am ", "i m ",
            "this is ", "name is "
        )) {
            if (lower.startsWith(prefix)) {
                val name = t.substring(prefix.length).trim()
                return name.takeIf { it.isNotBlank() }
                    ?.split(" ")?.take(3)?.joinToString(" ")
                    ?.replaceFirstChar { it.uppercase() }
            }
        }
        if (lower in setOf(
                "skip", "no", "later", "not now", "none"
            )
        ) return null
        // Bare name: 1-3 plain words.
        val words = t.split(" ").filter { it.isNotBlank() }
        if (words.size in 1..3 &&
            words.all { w -> w.all { it.isLetter() || it == '-' } }
        ) {
            return words.joinToString(" ") {
                it.replaceFirstChar { c -> c.uppercase() }
            }
        }
        return null
    }

    /** Labels of installed launcher apps, sorted, de-duplicated. */
    fun launcherApps(context: Context): List<String> {
        val pm = context.packageManager
        val query = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = try {
            pm.queryIntentActivities(query, PackageManager.MATCH_ALL)
        } catch (_: Exception) {
            return emptyList()
        }
        return apps
            .filter { it.activityInfo.packageName != context.packageName }
            .map { it.loadLabel(pm).toString().trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedBy { it.lowercase(Locale.US) }
    }

    /**
     * Match spoken favourites ("whatsapp, youtube and spotify")
     * against installed launcher labels. Unmatched names are
     * kept as spoken so the user's words are never dropped.
     */
    fun matchFavourites(
        spoken: String, installed: List<String>
    ): List<String> {
        val parts = spoken.lowercase(Locale.US)
            .split(Regex(",| and |\\band\\b"))
            .map { it.trim().removePrefix("the ").trim() }
            .filter { it.isNotBlank() && it !in setOf(
                "skip", "none", "later", "no") }
        val out = mutableListOf<String>()
        for (part in parts) {
            val normalized = AppCommands.normalizeAppName(part)
            val match = installed.firstOrNull {
                it.lowercase(Locale.US) == normalized ||
                    it.lowercase(Locale.US) == part
            } ?: installed.firstOrNull {
                it.lowercase(Locale.US).contains(normalized) &&
                    normalized.length >= 3
            }
            val name = match ?: part.replaceFirstChar {
                it.uppercase()
            }
            if (name !in out) out.add(name)
        }
        return out.take(8)
    }
}
