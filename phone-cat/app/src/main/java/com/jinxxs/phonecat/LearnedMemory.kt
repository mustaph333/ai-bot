package com.jinxxs.phonecat

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * xs's learned memory — local only, on this phone.
 *
 * After each conversation exchange xs extracts durable facts,
 * preferences, routines and corrections (local rules here, plus a
 * Gemini extraction pass in OverlayService when a key is present)
 * and saves them here. Relevant memories are injected into the
 * Gemini prompt so answers use what he has learned, Siri-style.
 *
 * Hard rule: secrets are NEVER stored. Anything that looks like a
 * password, key, card number, seed words, PIN or token is refused
 * by [looksSecret] before it can be saved, from any source.
 * Isaac can hear it ("what do you remember"), drop the last item
 * ("forget that"), clear it all in settings, or turn learning off.
 */
object LearnedMemory {

    private const val MAX_ENTRIES = 120

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("xs_learned_memory", Context.MODE_PRIVATE)

    // ---------- secret guard ----------
    private val SECRET_WORDS = listOf(
        "password", "passcode", "api key", "apikey", "secret key",
        "card number", "credit card", "debit card", "seed phrase",
        "seed words", "recovery phrase", "pin code", "my pin",
        "private key", "access token", "auth token", "cvv",
        "one time code", "verification code", "otp"
    )

    /** True if text must never be learned/stored. */
    fun looksSecret(text: String): Boolean {
        val lower = text.lowercase(Locale.US)
        if (SECRET_WORDS.any { it in lower }) return true
        if (Regex("""\b\d[\d -]{7,}\d\b""").containsMatchIn(text)) return true // long digit run
        if (Regex("""AIza[0-9A-Za-z_-]{10,}""").containsMatchIn(text)) return true // Google key shape
        if (Regex("""\b(sk|ghp|gsk)_[0-9A-Za-z]{10,}""").containsMatchIn(text)) return true
        if (Regex("""\b[0-9a-f]{32,}\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) return true
        return false
    }

    // ---------- entries: facts / preferences / routines / corrections ----------
    data class Entry(val type: String, val text: String, val at: Long)

    private fun loadEntries(ctx: Context): MutableList<Entry> {
        val raw = prefs(ctx).getString("entries", "[]") ?: "[]"
        val out = mutableListOf<Entry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val text = o.optString("x").trim()
                if (text.isNotEmpty()) {
                    out.add(Entry(o.optString("t", "fact"), text, o.optLong("at", 0L)))
                }
            }
        } catch (_: Exception) {
            // Corrupt store: start clean rather than crash the cat.
        }
        return out
    }

    private fun saveEntries(ctx: Context, entries: List<Entry>) {
        val arr = JSONArray()
        for (e in entries.takeLast(MAX_ENTRIES)) {
            arr.put(JSONObject().apply {
                put("t", e.type); put("x", e.text); put("at", e.at)
            })
        }
        prefs(ctx).edit().putString("entries", arr.toString()).apply()
    }

    private fun normalize(text: String): String =
        text.lowercase(Locale.US).replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    /**
     * The "slot" a fact fills, for contradiction updates:
     * "Isaac lives in Tangier" and later "Isaac lives in
     * Agadir" share slot "lives"; likes/hates of the same
     * thing share "taste:<thing>". Null = no slot, facts
     * simply accumulate.
     */
    private fun slotOf(text: String): String? {
        val t = normalize(text)
        Regex("^isaac lives in ").find(t)?.let { return "lives" }
        Regex("^isaac is from ").find(t)?.let { return "from" }
        Regex("^call him ").find(t)?.let { return "call-name" }
        Regex("^isaac works (as|at) ").find(t)?.let { return "works" }
        Regex("^isaac s job is ").find(t)?.let { return "works" }
        Regex("^isaac is (learning|studying) ").find(t)
            ?.let { return "learning" }
        Regex("^isaac s favourite (.+?) is ").find(t)?.let {
            return "favourite:" + it.groupValues[1].trim()
        }
        Regex("^isaac (likes|loves|hates|dislikes|prefers) (.+)$")
            .find(t)?.let {
                return "taste:" + it.groupValues[2].trim()
            }
        Regex("^isaac (liked|disliked) answers about (.+)$")
            .find(t)?.let {
                return "feedback:" + it.groupValues[2].trim()
            }
        return null
    }

    /**
     * Save one learned item. Returns true only if it is new.
     * Refuses secrets, empties, over-long text and near-duplicates.
     */
    fun add(ctx: Context, type: String, rawText: String): Boolean {
        val text = rawText.trim().trim('.', '!', '?').take(180)
        if (text.length < 3 || looksSecret(text)) return false
        val entries = loadEntries(ctx)
        val norm = normalize(text)
        if (entries.any { normalize(it.text) == norm }) return false
        // Contradiction update: a newer fact about the same
        // slot (lives in / favourite X / call him / works /
        // learning / likes-vs-hates) REPLACES the older one,
        // so the prompt never carries both sides.
        val slot = slotOf(text)
        if (slot != null) {
            entries.removeAll { slotOf(it.text) == slot }
        }
        entries.add(Entry(type, text, System.currentTimeMillis()))
        saveEntries(ctx, entries)
        return true
    }

    fun entries(ctx: Context): List<Entry> = loadEntries(ctx)
    fun count(ctx: Context): Int = loadEntries(ctx).size

    /** Drop the most recently learned item ("forget that"). */
    fun forgetLast(ctx: Context): Entry? {
        val entries = loadEntries(ctx)
        if (entries.isEmpty()) return null
        val removed = entries.removeAt(entries.lastIndex)
        saveEntries(ctx, entries)
        return removed
    }

    fun clearAll(ctx: Context) {
        prefs(ctx).edit().remove("entries").remove("aliases").apply()
    }

    /** Spoken / settings summary, newest last. */
    fun summary(ctx: Context, max: Int = 8): String {
        val all = loadEntries(ctx)
        if (all.isEmpty()) return "I have not learned anything yet, Isaac. " +
            "Talk to me, or say: remember, then the thing."
        val shown = all.takeLast(max)
        val lines = shown.joinToString(". ") { it.text }
        val more = if (all.size > max) " Plus ${all.size - max} more in settings." else ""
        return "I remember ${all.size} things. $lines.$more"
    }

    /** Weekly long-memory summary: what he learned in the last
     *  7 days, by type, newest first. Spoken on "weekly memory"
     *  and folded into the prompt block so the brain sees the
     *  week's shape, not only keyword matches. */
    fun weeklySummary(ctx: Context): String {
        val all = loadEntries(ctx)
        val weekAgo = System.currentTimeMillis() - 7L * 86_400_000L
        val week = all.filter { it.at >= weekAgo }
        if (week.isEmpty()) return "Nothing new learned this week, " +
            "Isaac. I remember ${all.size} things in total."
        val byType = week.groupingBy { it.type }.eachCount()
            .entries.sortedByDescending { it.value }
            .joinToString(", ") { "${it.value} ${it.key}" }
        val newest = week.takeLast(5).joinToString(". ") { it.text }
        return "This week I learned ${week.size} things ($byType). " +
            "Newest: $newest. Total memory: ${all.size} things."
    }

    /**
     * Prompt block: memories most relevant to [query] first
     * (word overlap), then the newest. Capped so the prompt stays lean.
     */
    fun promptBlock(ctx: Context, query: String, max: Int = 12): String {
        val all = loadEntries(ctx)
        if (all.isEmpty()) return ""
        val qWords = SmartBrain.keywords(query)
        val now = System.currentTimeMillis()
        fun typeWeight(type: String): Double = when (type) {
            "correction" -> 4.0
            "feedback" -> 3.0
            "preference" -> 2.0
            "routine" -> 1.5
            else -> 1.0
        }
        val ranked = all.sortedWith(
            compareByDescending<Entry> { e ->
                val overlap = SmartBrain.keywords(e.text)
                    .count { it in qWords }
                // Age in days, capped: fresh memories edge out
                // stale ones at equal relevance, never dominate.
                val ageDays = ((now - e.at) / 86_400_000L)
                    .coerceIn(0L, 90L).toDouble()
                overlap * 10.0 + typeWeight(e.type) +
                    (90.0 - ageDays) / 90.0
            }.thenByDescending { it.at }
        ).take(max)
        val weekAgo = System.currentTimeMillis() - 7L * 86_400_000L
        val weekCount = all.count { it.at >= weekAgo }
        return ranked.joinToString("\n") {
            "- (${it.type}) ${it.text}"
        } + "\n(Long memory: ${all.size} things total, " +
            "$weekCount learned this week.)" +
            "\n(If two memories conflict, the newer " +
            "correction wins; say what changed.)"
    }

    // ---------- local extraction rules (no key needed) ----------
    /**
     * Learn from what Isaac just said, with plain rules. Returns the
     * texts newly learned (usually empty). Gemini extraction in
     * OverlayService catches the rest when a key is present.
     */
    fun extractLocal(ctx: Context, userText: String): List<String> {
        if (looksSecret(userText)) return emptyList()
        val text = userText.trim().trim('.', '!', '?')
        val lower = text.lowercase(Locale.US)
        val learned = mutableListOf<String>()

        fun learn(type: String, fact: String) {
            if (add(ctx, type, fact)) learned.add(fact)
        }
        fun after(prefix: String): String? =
            if (lower.startsWith(prefix)) text.substring(prefix.length).trim()
                .takeIf { it.length in 2..80 } else null

        after("my name is ")?.let { learn("fact", "Isaac's name is $it") }
        after("call me ")?.let { learn("preference", "Call him $it") }
        after("i live in ")?.let { learn("fact", "Isaac lives in $it") }
        after("i am from ")?.let { learn("fact", "Isaac is from $it") }
        after("i'm from ")?.let { learn("fact", "Isaac is from $it") }
        after("i work as ")?.let { learn("fact", "Isaac works as $it") }
        after("i work at ")?.let { learn("fact", "Isaac works at $it") }
        after("my job is ")?.let { learn("fact", "Isaac's job is $it") }
        after("i am learning ")?.let { learn("fact", "Isaac is learning $it") }
        after("i'm learning ")?.let { learn("fact", "Isaac is learning $it") }
        after("i am studying ")?.let { learn("fact", "Isaac is studying $it") }
        after("i like ")?.let { learn("preference", "Isaac likes $it") }
        after("i love ")?.let { learn("preference", "Isaac loves $it") }
        after("i hate ")?.let { learn("preference", "Isaac hates $it") }
        after("i dislike ")?.let { learn("preference", "Isaac dislikes $it") }
        after("i prefer ")?.let { learn("preference", "Isaac prefers $it") }
        after("i always ")?.let { learn("routine", "Isaac always $it") }
        after("i never ")?.let { learn("preference", "Isaac never $it") }
        after("every morning i ")?.let { learn("routine", "Every morning Isaac $it") }
        after("every evening i ")?.let { learn("routine", "Every evening Isaac $it") }
        after("every day i ")?.let { learn("routine", "Every day Isaac $it") }
        after("every night i ")?.let { learn("routine", "Every night Isaac $it") }

        Regex("""my favou?rite (.+?) is (.+)""").find(lower)?.let { m ->
            val what = m.groupValues[1].trim()
            val value = text.substring(
                text.lowercase(Locale.US).indexOf(m.groupValues[2])
            ).trim()
            if (what.length in 2..30 && value.length in 1..60) {
                learn("preference", "Isaac's favourite $what is $value")
            }
        }
        // Corrections replace the old slot value (slotOf):
        // "actually i live in Agadir now", "i no longer like X".
        after("actually i live in ")?.let {
            learn("correction", "Isaac lives in " +
                it.removeSuffix(" now").trim())
        }
        after("i moved to ")?.let {
            learn("correction", "Isaac lives in $it")
        }
        after("i no longer like ")?.let {
            learn("correction", "Isaac dislikes $it")
        }
        after("i no longer love ")?.let {
            learn("correction", "Isaac dislikes $it")
        }
        after("i stopped learning ")?.let {
            learn("correction", "Isaac is learning " +
                "something else, not $it")
        }
        // "remember that ..." also becomes learned memory (the note
        // itself is saved by the remember command in OverlayService).
        after("remember that ")?.let { learn("fact", it) }
        return learned
    }

    // ---------- command aliases (learned from corrections / teaching) ----------
    private fun loadAliases(ctx: Context): JSONObject {
        val raw = prefs(ctx).getString("aliases", "{}") ?: "{}"
        return try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
    }

    fun aliasFor(ctx: Context, phrase: String): String? {
        val key = normalize(phrase)
        if (key.isEmpty()) return null
        return loadAliases(ctx).optString(key).takeIf { it.isNotBlank() }
    }

    /** "when I say <phrase>, <command>" / correction learning. */
    fun learnAlias(ctx: Context, phrase: String, command: String): Boolean {
        val key = normalize(phrase)
        val cmd = command.trim()
        if (key.length < 2 || cmd.length < 3 || looksSecret(cmd)) return false
        if (key == normalize(cmd)) return false
        val aliases = loadAliases(ctx)
        aliases.put(key, cmd)
        prefs(ctx).edit().putString("aliases", aliases.toString()).apply()
        add(ctx, "correction", "When Isaac says \"$phrase\", he means: $cmd")
        return true
    }

    fun aliasCount(ctx: Context): Int = loadAliases(ctx).length()

    // ---------- usage learning: favourite apps + usual times ----------
    private fun loadUsage(ctx: Context): JSONObject {
        val raw = prefs(ctx).getString("app_usage", "{}") ?: "{}"
        return try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
    }

    /** Count each app xs opens, and at what hour, to learn routines. */
    fun recordAppUse(ctx: Context, appDisplayName: String) {
        val app = appDisplayName.trim()
        if (app.isEmpty()) return
        // Banking/password apps are never learned (usage
        // patterns privacy rule, 2026-12-19).
        if (UsagePatterns.isSensitive("", app)) return
        val usage = loadUsage(ctx)
        usage.put(app, usage.optInt(app, 0) + 1)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val hourKey = "$app@$hour"
        usage.put(hourKey, usage.optInt(hourKey, 0) + 1)
        prefs(ctx).edit().putString("app_usage", usage.toString()).apply()
    }

    /** Top apps by opens (hour keys excluded), most used first. */
    fun favouriteApps(ctx: Context, max: Int = 3): List<Pair<String, Int>> {
        val usage = loadUsage(ctx)
        val apps = mutableListOf<Pair<String, Int>>()
        val keys = usage.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if ("@" !in key) apps.add(key to usage.optInt(key, 0))
        }
        return apps.sortedByDescending { it.second }.take(max)
    }

    /**
     * App Isaac usually opens around this hour (needs 3+ opens in
     * the same hour, or 2+ in each neighbouring hour). Null if no
     * clear routine yet — never invent one.
     */
    fun usualAppNow(ctx: Context): String? {
        val usage = loadUsage(ctx)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        var best: String? = null
        var bestScore = 0
        for ((app, _) in favouriteApps(ctx, 10)) {
            val score = usage.optInt("$app@$hour", 0) * 2 +
                usage.optInt("$app@${(hour + 23) % 24}", 0) +
                usage.optInt("$app@${(hour + 1) % 24}", 0)
            if (score > bestScore) { bestScore = score; best = app }
        }
        return if (bestScore >= 6) best else null
    }

    /** Legacy usage export for UsagePatterns import:
     *  label -> (hour -> opens); hour -1 = total-only. */
    fun legacyUsage(ctx: Context): Map<String, Map<Int, Int>> {
        val usage = loadUsage(ctx)
        val out = mutableMapOf<String, MutableMap<Int, Int>>()
        val keys = usage.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val at = key.lastIndexOf('@')
            if (at > 0) {
                val app = key.substring(0, at)
                val hour = key.substring(at + 1).toIntOrNull()
                    ?: continue
                out.getOrPut(app) { mutableMapOf() }[hour] =
                    usage.optInt(key, 0)
            } else {
                val m = out.getOrPut(key) { mutableMapOf() }
                if (m.isEmpty()) m[-1] = usage.optInt(key, 0)
            }
        }
        return out
    }

    /** Clear legacy app-usage counts (usage memory clear). */
    fun clearUsage(ctx: Context) {
        prefs(ctx).edit().remove("app_usage").apply()
    }
}
