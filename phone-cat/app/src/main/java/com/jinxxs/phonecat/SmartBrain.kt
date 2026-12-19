package com.jinxxs.phonecat

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Smart-as-possible layer (Isaac 2026-12-19: "just make him
 * smart as possible"), free only: same free Gemini key/quota,
 * spent where it matters.
 *
 *  - Hard-question detection: complex why/how, plans, compare,
 *    code, maths, money and multi-part questions get deeper
 *    Hydrogen thinking and (budget permitting) a critic
 *    self-check pass before xs speaks.
 *  - Grounding: questions about current facts (news, scores,
 *    prices, weather, latest/today) are routed to local tools
 *    or a web search BEFORE the brain, and the brain is told
 *    never to invent dates/prices/scores it cannot verify.
 *  - Feedback learning: "good answer" / "bad answer" /
 *    "wrong" saves a style/topic lesson on the phone; relevant
 *    lessons join later prompts.
 *  - Ambiguity: a question with no clear referent gets ONE
 *    clarifying question instead of a guess.
 *  - Quota guard: the critic pass is capped per day in
 *    settings, so hard questions cannot eat the free quota.
 *
 * Everything here is local rules + local storage. Secrets are
 * refused by LearnedMemory.looksSecret before any lesson saves.
 */
object SmartBrain {

    enum class Grounding { NONE, NEWS, ANIME_NEWS, SCORE, WEATHER, PRICE, CURRENT }

    data class Assessment(
        val hard: Boolean,
        val score: Int,
        val reasons: List<String>,
        val grounding: Grounding,
        /** Non-null = ask this one question instead of guessing. */
        val clarify: String?
    )

    data class Feedback(val positive: Boolean, val note: String)

    private fun clean(raw: String): String = raw.lowercase(Locale.US)
        .replace(Regex("[.,!?;:'\"]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private val STOP = setOf(
        "the", "a", "an", "and", "or", "to", "of", "in", "on", "for",
        "is", "are", "was", "were", "i", "you", "me", "my", "it",
        "that", "this", "what", "how", "why", "when", "where", "who",
        "do", "does", "did", "can", "could", "should", "would",
        "please", "xs", "isaac", "tell", "give", "say"
    )

    fun keywords(text: String): Set<String> =
        clean(text).split(" ")
            .filter { it.length > 2 && it !in STOP }
            .map { stem(it) }.toSet()

    /** Crude stem so "prices/pricing" match "price". */
    fun stem(word: String): String {
        var w = word
        for (suffix in listOf("ing", "edly", "ed", "es", "s")) {
            if (w.length > suffix.length + 3 && w.endsWith(suffix)) {
                w = w.dropLast(suffix.length)
                break
            }
        }
        return w
    }

    /**
     * Judge one brain-bound phrase. [history] resolves pronouns:
     * "what about him?" after a real exchange is a follow-up,
     * the same words cold are ambiguous.
     */
    fun assess(
        raw: String,
        history: List<Pair<String, String>>
    ): Assessment {
        val t = clean(raw)
        val words = t.split(" ").filter { it.isNotBlank() }
        var score = 0
        val reasons = mutableListOf<String>()

        fun hit(points: Int, reason: String, vararg phrases: String) {
            if (phrases.any { phrase ->
                    Regex("\\b" + Regex.escape(phrase) + "\\b")
                        .containsMatchIn(t)
                }
            ) {
                score += points
                reasons.add(reason)
            }
        }

        if (words.size >= 18) { score += 1; reasons.add("long question") }
        if (words.size >= 32) { score += 1; reasons.add("very long") }
        hit(2, "explicit deep think",
            "think hard", "think deeply", "deep think", "max smart",
            "be smart", "smart answer", "best answer")
        // A real why/how question (not "why not" chat) is hard.
        if (words.size >= 4) {
            hit(3, "why/how reasoning",
                "why", "how does", "how do", "how can",
                "how should", "explain", "reason", "cause")
        }
        hit(2, "plan/decision",
            "plan", "strategy", "should i", "decide", "decision",
            "best way", "how to start", "roadmap", "steps to")
        hit(2, "compare",
            "compare", "versus", " vs ", "difference between",
            "better than", "pros and cons", "which is better",
            "which one should")
        hit(3, "code",
            "code", "python", "django", "kotlin", "javascript",
            "debug", "bug", "error", "function", "api", "database",
            "algorithm", "programming", "github", "sql")
        hit(2, "maths",
            "calculate", "probability", "percent of", "equation",
            "how many", "how much will", "interest", "average")
        hit(2, "money",
            "money", "buy", "price", "cost", "budget", "invest",
            "salary", "loan", "tax", "business", "sell", "profit",
            "dirham", "subscription", "pay")
        hit(2, "risky topic",
            "legal", "contract", "visa", "medical", "health",
            "doctor", "symptom", "medicine")
        if (Regex("\\d\\s*[-+*/x]\\s*\\d").containsMatchIn(t)) {
            score += 2; reasons.add("arithmetic")
        }
        if (t.count { it == '?' } > 1 ||
            Regex("\\band (also|then)\\b").containsMatchIn(t)
        ) {
            score += 1; reasons.add("multi-part")
        }
        // Code-looking text pasted/spoken with symbols.
        if (raw.any { it in "{}();=<>[]" } && words.size >= 4) {
            score += 2; reasons.add("code symbols")
        }

        val grounding = groundingOf(t)
        if (grounding != Grounding.NONE) {
            score += 1; reasons.add("needs current facts")
        }

        return Assessment(
            hard = score >= 3,
            score = score,
            reasons = reasons.distinct(),
            grounding = grounding,
            clarify = ambiguityOf(t, words, history)
        )
    }

    /** Current-fact questions must be grounded, not remembered. */
    private fun groundingOf(t: String): Grounding {
        fun has(vararg phrases: String) = phrases.any {
            Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(t)
        }
        return when {
            has("anime news", "new anime episode",
                "anime episodes") -> Grounding.ANIME_NEWS
            has("headlines", "latest news",
                "what happened today", "world news") ||
                (has("news") && has("today", "latest",
                    "current", "world")) -> Grounding.NEWS
            has("score", "who won", "match result") ||
                (has("madrid") && has("score", "won", "result",
                    "match", "playing", "next game",
                    "next match")) -> Grounding.SCORE
            has("weather", "forecast", "temperature outside",
                "rain today", "rain tomorrow") ->
                Grounding.WEATHER
            has("price of", "how much is", "how much does",
                "current price", "cheapest", "price in morocco",
                "price check") -> Grounding.PRICE
            // Latest/current/release asks are fact lookups;
            // casual "today" chat ("story today") is not.
            has("latest", "current", "currently",
                "newest version", "release date") ||
                (has("today", "yesterday", "this week") &&
                    has("happened", "changed", "announced",
                        "released", "won", "news")) ->
                Grounding.CURRENT
            else -> Grounding.NONE
        }
    }

    /**
     * One clarifying question when the referent is missing.
     * Conservative: only fires cold (no recent history to
     * resolve it) or when a comparison names one side only.
     */
    private fun ambiguityOf(
        t: String,
        words: List<String>,
        history: List<Pair<String, String>>
    ): String? {
        val cold = history.isEmpty()
        if (cold && t in setOf(
                "what about him", "what about her", "what about it",
                "what about that", "and then", "what next",
                "is it good", "is that good", "should i do it",
                "do that thing", "the other one", "which one",
                "tell me more", "more about it", "why is that"
            )
        ) {
            return "About what exactly, Isaac? One detail and " +
                "I will answer properly instead of guessing."
        }
        if (cold && words.size <= 4 &&
            Regex("^(what|how|why) about (him|her|it|that|them)$")
                .matches(t)
        ) {
            return "About who or what, Isaac? Give me the name " +
                "or the topic and I will answer properly."
        }
        // "compare X" with no second side named.
        val compare = Regex("^compare (.+)$").find(t)
        if (compare != null &&
            !Regex("\\b(and|with|to|versus|vs)\\b")
                .containsMatchIn(compare.groupValues[1])
        ) {
            return "Compare ${compare.groupValues[1].trim()} " +
                "with what, Isaac?"
        }
        if (Regex("^which is better$").matches(t) ||
            (t == "which is better" && cold)
        ) {
            return "Which two things, Isaac? Name both and I " +
                "will compare them properly."
        }
        return null
    }

    // ---------- feedback learning ----------
    /**
     * Parse "good answer", "bad answer because too long",
     * "wrong", "that's wrong", "too long/short" etc. Exact-ish:
     * ordinary chat containing "wrong" is not feedback.
     */
    fun parseFeedback(raw: String): Feedback? {
        val t = clean(raw)
        val positive = listOf(
            "good answer", "great answer", "perfect answer",
            "correct answer", "that is correct", "thats correct",
            "good job", "well done", "nice answer", "exactly right"
        )
        val negative = listOf(
            "bad answer", "wrong answer", "that is wrong",
            "thats wrong", "wrong", "incorrect", "not correct",
            "bad reply", "terrible answer"
        )
        fun noteAfter(marker: String): String {
            val idx = t.indexOf(marker)
            if (idx < 0) return ""
            return t.substring(idx + marker.length)
                .removePrefix(" because").removePrefix(" but")
                .trim().take(120)
        }
        for (marker in positive) {
            if (t == marker || t.startsWith("$marker ")) {
                return Feedback(true, noteAfter(marker))
            }
        }
        for (marker in negative) {
            if (t == marker || t.startsWith("$marker ")) {
                return Feedback(false, noteAfter(marker))
            }
        }
        if (t in setOf("too long", "too short", "too vague",
                "too complicated", "too simple")
        ) {
            return Feedback(false, t)
        }
        return null
    }

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("xs_smart", Context.MODE_PRIVATE)

    private data class Lesson(
        val positive: Boolean, val topic: String,
        val note: String, val at: Long
    )

    private fun loadLessons(ctx: Context): MutableList<Lesson> {
        val raw = prefs(ctx).getString("feedback_lessons", "[]") ?: "[]"
        val out = mutableListOf<Lesson>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(Lesson(
                    o.optBoolean("p"), o.optString("t"),
                    o.optString("n"), o.optLong("at", 0L)))
            }
        } catch (_: Exception) { /* start clean */ }
        return out
    }

    private fun saveLessons(ctx: Context, lessons: List<Lesson>) {
        val arr = JSONArray()
        for (l in lessons.takeLast(40)) {
            arr.put(JSONObject().apply {
                put("p", l.positive); put("t", l.topic)
                put("n", l.note); put("at", l.at)
            })
        }
        prefs(ctx).edit()
            .putString("feedback_lessons", arr.toString()).apply()
    }

    fun lessonCount(ctx: Context): Int = loadLessons(ctx).size

    fun clearLessons(ctx: Context) =
        prefs(ctx).edit().remove("feedback_lessons").apply()

    /**
     * Save one feedback lesson about the last exchange. Topic =
     * the question's keywords; the note (or a default style
     * lesson) is what future prompts obey. Returns false when
     * the text looks secret — never stored.
     */
    fun recordFeedback(
        ctx: Context, feedback: Feedback,
        question: String, answer: String
    ): Boolean {
        if (LearnedMemory.looksSecret(question) ||
            LearnedMemory.looksSecret(feedback.note)
        ) return false
        val topic = keywords(question).take(6).joinToString(" ")
            .ifBlank { "general answers" }
        val note = feedback.note.ifBlank {
            if (feedback.positive) {
                "Isaac liked this style/depth — keep it for " +
                    "similar questions."
            } else {
                "Isaac marked this wrong/bad — double-check " +
                    "facts, be concrete, state uncertainty."
            }
        }.take(180)
        val lessons = loadLessons(ctx)
        // Same topic + same verdict replaces the older lesson.
        lessons.removeAll { it.topic == topic &&
            it.positive == feedback.positive }
        lessons.add(Lesson(
            feedback.positive, topic, note,
            System.currentTimeMillis()))
        saveLessons(ctx, lessons)
        // Also a learned-memory entry so "what do you remember"
        // and contradiction handling see it.
        LearnedMemory.add(
            ctx, "feedback",
            (if (feedback.positive) "Isaac liked answers about "
             else "Isaac disliked answers about ") + topic)
        return true
    }

    /** Relevant feedback lessons for the prompt, newest first. */
    fun feedbackBlock(ctx: Context, query: String, max: Int = 5): String {
        val lessons = loadLessons(ctx)
        if (lessons.isEmpty()) return ""
        val q = keywords(query)
        val ranked = lessons.sortedWith(
            compareByDescending<Lesson> { lesson ->
                lesson.topic.split(" ").count { it in q } * 10 +
                    // Negative lessons always matter a little.
                    (if (lesson.positive) 0 else 2)
            }.thenByDescending { it.at }
        ).take(max)
        return ranked.joinToString("\n") { lesson ->
            "- " + (if (lesson.positive) "Keep doing: "
                    else "Avoid/fix: ") +
                "[${lesson.topic}] ${lesson.note}"
        }
    }

    // ---------- retrieval helpers ----------
    /**
     * Pick the history exchanges that matter for [query]:
     * keyword overlap + recency, always keeping the last two
     * for follow-ups, returned in conversation order.
     */
    fun relevantHistory(
        history: List<Pair<String, String>>,
        query: String, max: Int
    ): List<Pair<String, String>> {
        if (history.size <= max) return history
        val q = keywords(query)
        val scored = history.mapIndexed { index, exchange ->
            val overlap = keywords(
                exchange.first + " " + exchange.second)
                .count { it in q }
            val recency = index.toDouble() / history.size
            index to (overlap * 3.0 + recency)
        }
        val keep = scored.sortedByDescending { it.second }
            .take(max - 2).map { it.first }.toMutableSet()
        keep.add(history.lastIndex)
        keep.add(history.lastIndex - 1)
        return history.filterIndexed { index, _ -> index in keep }
            .takeLast(max)
    }

    /** Notes relevant to the query (all notes if few). */
    fun relevantNotes(notes: String, query: String, max: Int = 6): String {
        val lines = notes.lines().map { it.trim() }
            .filter { it.isNotBlank() }
        if (lines.size <= max) return notes
        val q = keywords(query)
        return lines.sortedWith(
            compareByDescending<String> { line ->
                keywords(line).count { it in q }
            }
        ).take(max).joinToString("\n")
    }

    // ---------- critic quota guard ----------
    private fun todayKey(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun selfChecksToday(ctx: Context): Int {
        val p = prefs(ctx)
        return if (p.getString("self_check_day", "") == todayKey()) {
            p.getInt("self_check_count", 0)
        } else 0
    }

    /**
     * Claim one critic pass against today's cap. False when
     * self-check is off or the cap is spent — the draft answer
     * is then spoken as-is, honestly labelled in the caption.
     */
    fun claimSelfCheck(ctx: Context): Boolean {
        if (!Prefs.smartSelfCheckOn(ctx)) return false
        val cap = Prefs.smartSelfCheckDailyCap(ctx)
        if (cap in 1..999 && selfChecksToday(ctx) >= cap) return false
        prefs(ctx).edit()
            .putString("self_check_day", todayKey())
            .putInt("self_check_count", selfChecksToday(ctx) + 1)
            .apply()
        return true
    }

    /** Caption confidence line; never overclaims. */
    fun confidenceLine(
        hard: Boolean, selfChecked: Boolean,
        grounded: Boolean, groundingNeeded: Boolean
    ): String = when {
        groundingNeeded && !grounded ->
            "Confidence: low — live facts not verified."
        selfChecked && grounded ->
            "Confidence: high — checked + grounded in live data."
        selfChecked ->
            "Confidence: medium-high — self-checked before speaking."
        hard ->
            "Confidence: medium — hard question, no self-check " +
                "(quota guard or Fast mode)."
        grounded ->
            "Confidence: high — grounded in live data."
        else -> "Confidence: medium."
    }
}
