package com.jinxxs.phonecat

import android.content.Context
import java.util.Calendar
import java.util.Locale

/**
 * Max automation (Isaac 2026-12-20: "i just want to do as
 * much as he can i automation" — send messages, research on
 * YouTube/Instagram, routines, drafts, schedule, daily queue).
 *
 * The rule never changes: xs does every step himself and
 * only stops for Isaac's spoken yes on send / post / pay /
 * delete (and buy / transfer / uninstall). Everything here
 * is local storage; research summaries and reply drafts use
 * his own Gemini key, screen text is secret-masked first,
 * and nothing is ever sent/posted/paid/deleted blind.
 */
object Automation {

    sealed class Command {
        data class CreateRoutine(
            val name: String, val steps: List<String>
        ) : Command()
        data class RunRoutine(val name: String) : Command()
        object ListRoutines : Command()
        data class DeleteRoutine(val name: String) : Command()
        /** app = "youtube" | "instagram" | "" (ask/both). */
        data class Research(
            val app: String, val query: String
        ) : Command()
        object DraftReply : Command()
        data class SchedulePost(
            val what: String, val whenText: String
        ) : Command()
        object ListPosts : Command()
        data class QueueAdd(val task: String) : Command()
        object QueueList : Command()
        object QueueRun : Command()
        object QueueClear : Command()
        object Status : Command()
    }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("xs_automation", Context.MODE_PRIVATE)

    // ---------- parse (normalized lower-case text) ----------

    fun parse(text: String): Command? {
        val t = text.trim()
        if (t.isBlank()) return null
        // Jarvis owns these exact phrases.
        if (t in setOf("morning routine", "wake up routine")) {
            return null
        }
        // Questions are chat, never automation.
        if (t.startsWith("how ") || t.startsWith("what is") ||
            t.startsWith("why ") || t.startsWith("can you explain")
        ) return null

        // ---- routines ----
        if (t in setOf(
                "my routines", "list routines", "routines",
                "show routines", "what routines do i have"
            )
        ) return Command.ListRoutines
        Regex("""^(?:create|make|save|new) routine (?:called |named )?(.+)$""")
            .find(t)?.let { m ->
                val rest = m.groupValues[1].trim()
                // "morning do weather then briefing" /
                // "morning weather then briefing" (name = first
                // word) / "my morning steps weather then …".
                val split = Regex(
                    """^(.+?)\s+(?:do|steps?|with)\s+(.+)$"""
                ).find(rest)
                val (name, stepsText) = if (split != null) {
                    split.groupValues[1].trim() to
                        split.groupValues[2].trim()
                } else {
                    val words = rest.split(" ")
                    if (words.size < 3) return@let
                    words.first() to words.drop(1).joinToString(" ")
                }
                val steps = splitSteps(stepsText)
                if (name.isNotBlank() && steps.isNotEmpty()) {
                    return Command.CreateRoutine(
                        name.take(40), steps.take(8))
                }
                return@let
            }
        Regex("""^(?:delete|remove) routine (.+)$""").find(t)?.let {
            return Command.DeleteRoutine(it.groupValues[1].trim())
        }
        Regex("""^(?:run|start|do) (?:my )?routine (.+)$""")
            .find(t)?.let {
                return Command.RunRoutine(it.groupValues[1].trim())
            }
        Regex("""^routine (.+)$""").find(t)?.let {
            return Command.RunRoutine(it.groupValues[1].trim())
        }

        // ---- research YouTube / Instagram ----
        Regex(
            """^(?:research|search|find|look up|check) """ +
                """(?:on )?(youtube|instagram|insta) """ +
                """(?:for |about )?(.+)$"""
        ).find(t)?.let { m ->
            val app = if (m.groupValues[1] == "insta") {
                "instagram"
            } else m.groupValues[1]
            return Command.Research(app, m.groupValues[2].trim())
        }
        Regex(
            """^(?:research|look into) (.+?) on """ +
                """(youtube|instagram|insta)$"""
        ).find(t)?.let { m ->
            val app = if (m.groupValues[2] == "insta") {
                "instagram"
            } else m.groupValues[2]
            return Command.Research(app, m.groupValues[1].trim())
        }
        Regex("""^research (.+)$""").find(t)?.let {
            val q = it.groupValues[1].trim()
            // "research queue" is the offline queue command.
            if (q != "queue") return Command.Research("", q)
        }

        // ---- auto-reply drafts ----
        if (t in setOf(
                "draft a reply", "draft reply", "suggest a reply",
                "suggest reply", "auto reply", "write a reply",
                "reply draft"
            )
        ) return Command.DraftReply

        // ---- schedule post reminders ----
        if (t in setOf(
                "my posts", "scheduled posts", "post reminders",
                "my post reminders", "posting schedule"
            )
        ) return Command.ListPosts
        Regex(
            """^(?:schedule|remind me to) post (.+?) """ +
                """(?:at|on|tomorrow|today|tonight)\b(.*)$"""
        ).find(t)?.let { m ->
            val tail = t.substring(
                t.indexOf(m.groupValues[1]) +
                    m.groupValues[1].length).trim()
            return Command.SchedulePost(
                m.groupValues[1].trim(), tail)
        }
        Regex("""^schedule post (.+)$""").find(t)?.let {
            return Command.SchedulePost(it.groupValues[1].trim(), "")
        }

        // ---- daily task queue ----
        if (t in setOf(
                "my queue", "task queue", "daily queue",
                "my tasks", "today queue", "queue list",
                "show queue", "what is in my queue"
            )
        ) return Command.QueueList
        if (t in setOf(
                "run my queue", "run queue", "do my queue",
                "run my tasks", "do my tasks", "start queue",
                "execute queue", "run daily queue"
            )
        ) return Command.QueueRun
        if (t in setOf(
                "clear queue", "clear my queue", "empty queue",
                "delete queue"
            )
        ) return Command.QueueClear
        Regex(
            """^(?:add to (?:my )?queue|queue|add task|""" +
                """add to (?:my )?tasks) (.+)$"""
        ).find(t)?.let {
            return Command.QueueAdd(it.groupValues[1].trim())
        }

        if (t in setOf(
                "automation status", "automation",
                "max automation", "what can you automate"
            )
        ) return Command.Status
        return null
    }

    /** Routine steps split on then / and then / commas. */
    fun splitSteps(text: String): List<String> =
        text.split(Regex("""\s*(?:,|;|\band then\b|\bthen\b)\s*"""))
            .map { it.trim().removePrefix("and ").trim() }
            .filter { it.length >= 2 }
            .take(8)

    // ---------- routines storage ----------

    fun routineNames(ctx: Context): List<String> =
        (prefs(ctx).getString("routine_names", "") ?: "")
            .split("\n").filter { it.isNotBlank() }

    fun routineSteps(ctx: Context, name: String): List<String> {
        val key = routineNames(ctx).firstOrNull {
            it.equals(name, ignoreCase = true) ||
                it.contains(name, ignoreCase = true) ||
                name.contains(it, ignoreCase = true)
        } ?: return emptyList()
        return (prefs(ctx).getString("routine_$key", "") ?: "")
            .split("\n").filter { it.isNotBlank() }
    }

    fun saveRoutine(
        ctx: Context, name: String, steps: List<String>
    ): Boolean {
        val clean = steps.filter {
            !LearnedMemory.looksSecret(it)
        }.take(8)
        if (name.isBlank() || clean.isEmpty()) return false
        val names = routineNames(ctx).toMutableList()
        if (names.none { it.equals(name, ignoreCase = true) }) {
            names.add(name)
        }
        prefs(ctx).edit()
            .putString("routine_names", names.take(20)
                .joinToString("\n"))
            .putString("routine_$name", clean.joinToString("\n"))
            .apply()
        return true
    }

    fun deleteRoutine(ctx: Context, name: String): Boolean {
        val key = routineNames(ctx).firstOrNull {
            it.equals(name, ignoreCase = true) ||
                it.contains(name, ignoreCase = true)
        } ?: return false
        prefs(ctx).edit()
            .putString(
                "routine_names",
                routineNames(ctx).filter { it != key }
                    .joinToString("\n"))
            .remove("routine_$key")
            .apply()
        return true
    }

    // ---------- daily task queue ----------

    fun queue(ctx: Context): List<String> =
        (prefs(ctx).getString("queue", "") ?: "")
            .split("\n").filter { it.isNotBlank() }

    fun queueAdd(ctx: Context, task: String): Int {
        if (LearnedMemory.looksSecret(task)) return -1
        val next = (queue(ctx) + task.trim()).take(20)
        prefs(ctx).edit()
            .putString("queue", next.joinToString("\n")).apply()
        return next.size
    }

    fun queueClear(ctx: Context) =
        prefs(ctx).edit().remove("queue").apply()

    /** Steps that must stop for Isaac's spoken yes. */
    fun dangerousSteps(steps: List<String>): List<String> =
        steps.filter { step ->
            val s = step.lowercase(Locale.US)
            Regex(
                """\b(send|post|publish|pay|buy|delete|""" +
                    """remove|transfer|uninstall|share)\b"""
            ).containsMatchIn(s) ||
                PhoneControl.parse(s)?.let {
                    it is PhoneControl.Command.Tap &&
                        PhoneControl.isDangerousTap(it.target)
                } == true
        }

    // ---------- post reminder time ----------

    /**
     * "at 18:00" / "tomorrow at 9 am" / "tonight" -> epoch ms.
     * Null when no usable time (caller asks / defaults +3h).
     */
    fun postTimeMillis(whenText: String): Long? {
        val t = whenText.lowercase(Locale.US)
        val cal = Calendar.getInstance()
        val clock = LocalAbilities.parseClockTime(t)
        when {
            "tomorrow" in t -> {
                cal.add(Calendar.DAY_OF_YEAR, 1)
                val (h, m) = clock ?: (18 to 0)
                cal.set(Calendar.HOUR_OF_DAY, h)
                cal.set(Calendar.MINUTE, m)
            }
            clock != null -> {
                cal.set(Calendar.HOUR_OF_DAY, clock.first)
                cal.set(Calendar.MINUTE, clock.second)
                if (cal.timeInMillis <= System.currentTimeMillis()) {
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                }
            }
            "tonight" in t -> {
                cal.set(Calendar.HOUR_OF_DAY, 20)
                cal.set(Calendar.MINUTE, 0)
                if (cal.timeInMillis <= System.currentTimeMillis()) {
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                }
            }
            else -> return null
        }
        cal.set(Calendar.SECOND, 0)
        return cal.timeInMillis
    }

    // ---------- prompts (his Gemini key, masked input) ----------

    fun researchPrompt(
        app: String, query: String, screenTexts: List<String>
    ): String = """
        You are xs, Isaac's phone assistant. He asked you to
        research "$query" on $app. Below is text read from the
        $app screen (titles, channels/accounts, captions),
        secret-masked. Summarise what is actually there in
        3-5 short spoken sentences: the best 2-3 results,
        what they seem to teach/show, and ONE video/reel idea
        Isaac (JINX XS, Arabic animated stories) could make
        from it. Never invent views, dates or facts not in
        the text. If the text is thin, say so honestly.
        Plain English, no markdown, no lists, no emoji.
        Screen text:
        ${screenTexts.take(40).joinToString(" | ").take(3500)}
    """.trimIndent()

    fun draftPrompt(
        appLabel: String, sender: String, message: String
    ): String = """
        You are xs drafting a reply for Isaac. New $appLabel
        message from $sender: "$message"
        Write ONE short natural reply Isaac could send, in
        his voice: direct, friendly, lowercase street style,
        1-2 lines, no emoji unless the message used one.
        Match the message language (English, French or
        Arabic). Reply with ONLY the draft text, nothing else.
        Never include passwords, codes or personal data.
    """.trimIndent()

    fun statusLine(ctx: Context): String {
        val routines = routineNames(ctx)
        val q = queue(ctx)
        return "Automation: ${routines.size} routine(s)" +
            (if (routines.isNotEmpty()) {
                " (${routines.joinToString(", ")})"
            } else "") +
            ", ${q.size} queued task(s). " +
            "Say run routine, research on YouTube, " +
            "draft a reply, schedule post, run my queue."
    }
}
