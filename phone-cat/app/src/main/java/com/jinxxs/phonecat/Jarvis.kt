package com.jinxxs.phonecat

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

/**
 * Jarvis pack (Isaac 2026-12-18: "add all that — I want him to
 * be like Jarvis"). Pure parsing, small on-phone stores and
 * free-source fetchers here; OverlayService speaks/acts.
 *
 *  1. Briefing + routines (good night / game mode / wake up)
 *  2. Live translation + German B1 tutor
 *  3. Money guard (buy advice, subscriptions, price check)
 *  4. Call helper (announce, answer/reject, call back)
 *  5. Location reminders (home / leave home, coarse only)
 *  6. Video helper for JINX XS (hook/title/keywords/ideas)
 *  7. PC link (local network HTTP to desktop xs, honest queue)
 *  8. News + Real Madrid + anime news (free RSS / free API)
 *
 * Privacy: everything stored here stays on the phone. News and
 * football fetch public feeds only. The PC link talks only to
 * the address Isaac types in settings, on his own network.
 * Nothing here fakes a result: unreachable PC = queued, no
 * location permission = honest fallback, no score = search.
 */
object Jarvis {

    sealed class Command {
        object Briefing : Command()
        data class GoodNight(val alarmText: String = "") : Command()
        data class GameMode(val on: Boolean) : Command()
        object WakeRoutine : Command()
        data class Translate(val text: String, val lang: String) : Command()
        /** lang null = leave translate mode. */
        data class TranslateMode(val lang: String?) : Command()
        object GermanDrill : Command()
        object GermanPhrase : Command()
        data class MoneyBuy(val item: String, val price: String) : Command()
        object SubsList : Command()
        data class SubAdd(val name: String, val price: String) : Command()
        data class SubRemove(val name: String) : Command()
        data class PriceCheck(val item: String) : Command()
        object CallAnswer : Command()
        object CallReject : Command()
        object CallBack : Command()
        data class LocRemind(val whenHome: Boolean, val what: String) : Command()
        object SetHome : Command()
        object LocList : Command()
        data class Video(val kind: String, val topic: String) : Command()
        data class PcSend(val command: String) : Command()
        object PcQueue : Command()
        object News : Command()
        object Football : Command()
        object AnimeNews : Command()
    }

    private fun clean(raw: String): String = raw.lowercase(Locale.US)
        .replace(Regex("[.,!?;:'\"]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private val LANGS = setOf(
        "french", "german", "arabic", "english", "spanish",
        "darija", "italian", "portuguese", "turkish", "japanese"
    )

    /**
     * Parse a normalized phrase. Exact-ish on purpose: real
     * questions ("how do i translate this") and chat stay with
     * the brain; "translate this" stays camera eyes.
     */
    fun parse(raw: String): Command? {
        val t = clean(raw)
        if (t.isEmpty()) return null

        // ---- 1. briefing + routines ----
        if (t in setOf(
                "briefing", "morning briefing", "my briefing",
                "daily briefing", "give me my briefing",
                "what is my day", "plan my day"
            )
        ) return Command.Briefing
        Regex("""^good night(?: wake me(?: up)? at (.+))?$""")
            .find(t)?.let {
                return Command.GoodNight(it.groupValues[1].trim())
            }
        if (t in setOf("game mode on", "gaming mode on", "quiet game mode")) {
            return Command.GameMode(true)
        }
        if (t in setOf("game mode off", "gaming mode off")) {
            return Command.GameMode(false)
        }
        if (t in setOf(
                "i am awake", "i m awake", "wake up routine",
                "morning routine", "start my day"
            )
        ) return Command.WakeRoutine

        // ---- 4. call helper (before generic call/search) ----
        if (t in setOf(
                "answer", "answer call", "answer the call",
                "pick up", "pick up the call", "accept call"
            )
        ) return Command.CallAnswer
        if (t in setOf(
                "reject", "reject call", "reject the call",
                "decline call", "hang up", "end call", "end the call"
            )
        ) return Command.CallReject
        if (t in setOf(
                "call back", "call him back", "call her back",
                "call them back", "callback"
            )
        ) return Command.CallBack

        // ---- 5. location reminders (before remind-me timer) ----
        Regex("""^remind me when i (?:get|arrive|am) home(?: to (.+))?$""")
            .find(t)?.let {
                return Command.LocRemind(
                    true, it.groupValues[1].trim()
                        .ifBlank { "your home reminder" })
            }
        Regex("""^remind me when i leave home(?: to (.+))?$""")
            .find(t)?.let {
                return Command.LocRemind(
                    false, it.groupValues[1].trim()
                        .ifBlank { "your leaving reminder" })
            }
        if (t in setOf(
                "set home here", "this is home", "save home",
                "set my home", "remember home"
            )
        ) return Command.SetHome
        if (t in setOf("my location reminders", "location reminders")) {
            return Command.LocList
        }

        // ---- 2. translation + German tutor ----
        if (t in setOf(
                "stop translating", "stop translate mode",
                "translation mode off", "translate mode off"
            )
        ) return Command.TranslateMode(null)
        Regex("""^(?:translate mode|translation mode|conversation translate)(?: to)? (\w+)$""")
            .find(t)?.let {
                val lang = it.groupValues[1]
                if (lang in LANGS) return Command.TranslateMode(lang)
            }
        // "translate hello to french" — but not "translate this"
        // (camera) and not questions.
        Regex("""^translate (.+?) (?:to|in) (\w+)$""").find(t)?.let { m ->
            val words = m.groupValues[1].trim()
            val lang = m.groupValues[2]
            if (lang in LANGS && words !in setOf(
                    "this", "that", "the text", "this text"
                ) && !words.startsWith("this ")
            ) return Command.Translate(words, lang)
        }
        if (t in setOf(
                "german drill", "german quiz", "german lesson",
                "teach me german", "practice german",
                "german practice", "quiz my german"
            )
        ) return Command.GermanDrill
        if (t in setOf(
                "german phrase", "phrase of the day",
                "german phrase of the day", "today german phrase"
            )
        ) return Command.GermanPhrase

        // ---- 3. money guard ----
        Regex("""^should i buy (.+?)(?: for (\d+) ?(?:dirham|dirhams|mad|dh)?)?$""")
            .find(t)?.let {
                return Command.MoneyBuy(
                    it.groupValues[1].trim(), it.groupValues[2].trim())
            }
        if (t in setOf(
                "my subscriptions", "subscriptions",
                "list subscriptions", "what subscriptions do i have"
            )
        ) return Command.SubsList
        Regex("""^(?:add subscription|new subscription) (.+?)(?: (\d+) ?(?:dirham|dirhams|mad|dh)?)?$""")
            .find(t)?.let {
                return Command.SubAdd(
                    it.groupValues[1].trim(), it.groupValues[2].trim())
            }
        Regex("""^(?:remove|delete|cancel) subscription (.+)$""")
            .find(t)?.let { return Command.SubRemove(it.groupValues[1].trim()) }
        Regex("""^(?:price check|check price of|check the price of) (.+)$""")
            .find(t)?.let { return Command.PriceCheck(it.groupValues[1].trim()) }
        Regex("""^how much is (.+?) in morocco$""").find(t)?.let {
            return Command.PriceCheck(it.groupValues[1].trim())
        }

        // ---- 6. video helper JINX XS ----
        Regex("""^(?:video idea|video ideas|idea) for (.+)$""").find(t)?.let {
            return Command.Video("idea", it.groupValues[1].trim())
        }
        Regex("""^(?:hook|video hook) for (.+)$""").find(t)?.let {
            return Command.Video("hook", it.groupValues[1].trim())
        }
        Regex("""^(?:title|video title) for (.+)$""").find(t)?.let {
            return Command.Video("title", it.groupValues[1].trim())
        }
        Regex("""^(?:keywords|tags|hashtags) for (.+)$""").find(t)?.let {
            return Command.Video("keywords", it.groupValues[1].trim())
        }
        if (t in setOf("video idea", "give me a video idea", "next video idea")) {
            return Command.Video("idea", "")
        }

        // ---- 7. PC link ----
        Regex("""^(?:send to pc|tell my pc to|tell pc to|pc) (.+)$""")
            .find(t)?.let {
                val cmd = it.groupValues[1].trim()
                if (cmd == "queue" || cmd == "what is queued") {
                    return Command.PcQueue
                }
                if (cmd.length >= 2) return Command.PcSend(cmd)
            }
        if (t in setOf("pc queue", "my pc queue")) return Command.PcQueue

        // ---- 8. news + football + anime ----
        if (t in setOf(
                "anime news", "anime headlines", "new anime episodes"
            )
        ) return Command.AnimeNews
        if (t.contains("madrid") &&
            (t.contains("score") || t.contains("match") ||
                t.contains("result") || t == "real madrid")
        ) return Command.Football
        if (t in setOf(
                "news", "headlines", "the news", "what is the news",
                "today news", "world news"
            )
        ) return Command.News

        return null
    }

    // ---------- German B1 phrases (daily rotation) ----------
    // German + English meaning. Spoken by the English voice, so
    // the caption carries the exact spelling.
    val GERMAN: List<Pair<String, String>> = listOf(
        "Ich möchte einen Termin vereinbaren." to
            "I would like to make an appointment.",
        "Könnten Sie mir bitte helfen?" to
            "Could you please help me?",
        "Ich lerne jeden Tag Deutsch." to
            "I learn German every day.",
        "Wo ist der nächste Bahnhof?" to
            "Where is the nearest train station?",
        "Ich habe gestern gearbeitet." to
            "I worked yesterday.",
        "Das ist zu teuer für mich." to
            "That is too expensive for me.",
        "Ich freue mich auf morgen." to
            "I am looking forward to tomorrow.",
        "Können wir uns morgen treffen?" to
            "Can we meet tomorrow?",
        "Ich brauche ein bisschen Zeit." to
            "I need a little time.",
        "Wie lange dauert die Fahrt?" to
            "How long does the trip take?",
        "Ich wohne in einer kleinen Wohnung." to
            "I live in a small apartment.",
        "Mein Ziel ist eine Ausbildung in Deutschland." to
            "My goal is an apprenticeship in Germany.",
        "Ich habe Erfahrung mit Computern." to
            "I have experience with computers.",
        "Sprechen Sie bitte langsamer." to
            "Please speak more slowly.",
        "Ich verstehe das nicht ganz." to
            "I do not fully understand that.",
        "Was bedeutet dieses Wort?" to
            "What does this word mean?",
        "Ich suche eine Arbeit als Programmierer." to
            "I am looking for a job as a programmer.",
        "Heute ist das Wetter schön." to
            "The weather is nice today.",
        "Ich muss früh aufstehen." to
            "I have to get up early.",
        "Könnten Sie das wiederholen?" to
            "Could you repeat that?",
        "Ich habe eine Frage an Sie." to
            "I have a question for you.",
        "Das klingt gut, machen wir das." to
            "That sounds good, let's do it.",
        "Ich bin seit zwei Jahren hier." to
            "I have been here for two years.",
        "Wie viel kostet das zusammen?" to
            "How much is that altogether?",
        "Ich möchte mich vorstellen." to
            "I would like to introduce myself.",
        "Meine Stärken sind Geduld und Fleiß." to
            "My strengths are patience and hard work.",
        "Ich arbeite gern im Team." to
            "I like working in a team.",
        "Wann beginnt der Kurs?" to
            "When does the course begin?",
        "Ich habe den Bus verpasst." to
            "I missed the bus.",
        "Vielen Dank für Ihre Hilfe." to
            "Thank you very much for your help."
    )

    fun germanToday(): Pair<String, String> {
        val day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        return GERMAN[day % GERMAN.size]
    }

    /** Word-overlap score 0..1 for the repeat-after-me drill.
     *  The recognizer hears English, so this is forgiving. */
    fun germanScore(expected: String, heard: String): Double {
        fun words(s: String) = clean(s)
            .replace("ä", "a").replace("ö", "o")
            .replace("ü", "u").replace("ß", "ss")
            .split(" ").filter { it.length > 1 }.toSet()
        val want = words(expected)
        if (want.isEmpty()) return 0.0
        val got = words(heard)
        return want.count { it in got }.toDouble() / want.size
    }

    // ---------- prompts (raw Gemini via vision(null image)) ----
    private val SPOKEN =
        "You are xs, Isaac's blue cat. Warm plain spoken English " +
        "like a big brother, verdict first. No markdown, lists, " +
        "links or emoji — your words are read aloud."

    fun translatePrompt(text: String, lang: String): String =
        "Translate this into $lang: \"$text\". Reply with ONLY " +
        "the translation, nothing else, no quotes. If $lang is " +
        "Arabic or Darija, write it in Arabic letters."

    fun moneyPrompt(item: String, price: String, subs: String): String =
        SPOKEN + "\n\nIsaac asks: should I buy $item" +
        (if (price.isNotBlank()) " for $price dirham" else "") +
        "? He lives in Tangier, Morocco, money is tight, and " +
        "subscriptions have surprised him before (queued card " +
        "charges). His tracked subscriptions: " +
        subs.ifBlank { "none tracked" } +
        ". Give an honest buy / wait / skip verdict in 3 to 5 " +
        "sentences: is the price fair in Morocco, what to check " +
        "first (used price on Avito, warranty, total cost with " +
        "delivery or subscription traps), and the one question " +
        "that decides it. Never tell him to pay blindly."

    fun videoPrompt(kind: String, topic: String): String {
        val subject = topic.ifBlank {
            "a surprising true story for his Arabic animated " +
            "documentary channel JINX XS — pick a strong topic"
        }
        val ask = when (kind) {
            "hook" -> "Write ONE triple-hook opening for a short " +
                "video about $subject: context said in the first " +
                "sentence, one true stat or shock (lean), then a " +
                "snapback that reverses the expectation. Arabic, " +
                "Modern Standard Arabic only. Then one English " +
                "sentence saying why it works."
            "title" -> "Give THREE Arabic video titles for " +
                "$subject, Modern Standard Arabic, big curiosity, " +
                "best search keywords inside the title, no " +
                "clickbait lies. Number them in speech: first, " +
                "second, third."
            "keywords" -> "Give the best keywords for a video " +
                "about $subject: spoken Arabic search terms, " +
                "hashtags, and English tags, strongest first. " +
                "Keep it to the best twelve."
            else -> "Give ONE strong video idea about $subject " +
                "for his channel: the stakes, the big question, " +
                "the head fake and the rehook (dopamine loop), " +
                "in 4 to 6 spoken sentences. Arabic title idea " +
                "at the end, Modern Standard Arabic."
        }
        return SPOKEN + "\n\n" + ask
    }

    // ---------- on-phone stores ----------
    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("xs_jarvis", Context.MODE_PRIVATE)

    private fun loadList(ctx: Context, key: String): JSONArray =
        try {
            JSONArray(prefs(ctx).getString(key, "[]") ?: "[]")
        } catch (_: Exception) { JSONArray() }

    private fun saveList(ctx: Context, key: String, list: JSONArray) {
        prefs(ctx).edit().putString(key, list.toString()).apply()
    }

    // Subscriptions: [{name, price}]
    fun subscriptions(ctx: Context): List<Pair<String, String>> {
        val list = loadList(ctx, "subscriptions")
        val out = mutableListOf<Pair<String, String>>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            out.add(o.optString("name") to o.optString("price"))
        }
        return out
    }

    fun addSubscription(ctx: Context, name: String, price: String) {
        val list = loadList(ctx, "subscriptions")
        for (i in 0 until list.length()) {
            if (list.optJSONObject(i)?.optString("name")
                    .equals(name, ignoreCase = true)
            ) {
                list.put(i, JSONObject()
                    .put("name", name).put("price", price))
                saveList(ctx, "subscriptions", list)
                return
            }
        }
        list.put(JSONObject().put("name", name).put("price", price))
        saveList(ctx, "subscriptions", list)
    }

    fun removeSubscription(ctx: Context, name: String): Boolean {
        val list = loadList(ctx, "subscriptions")
        val kept = JSONArray()
        var removed = false
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            if (o.optString("name").equals(name, ignoreCase = true)) {
                removed = true
            } else kept.put(o)
        }
        saveList(ctx, "subscriptions", kept)
        return removed
    }

    fun subscriptionsText(ctx: Context): String =
        subscriptions(ctx).joinToString(", ") {
            if (it.second.isNotBlank()) "${it.first} ${it.second} dirham"
            else it.first
        }

    // Location reminders: [{whenHome, what, armed}]
    data class LocReminder(
        val whenHome: Boolean, val what: String, val armed: Boolean
    )

    fun locReminders(ctx: Context): List<LocReminder> {
        val list = loadList(ctx, "loc_reminders")
        val out = mutableListOf<LocReminder>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            out.add(LocReminder(
                o.optBoolean("whenHome"), o.optString("what"),
                o.optBoolean("armed", true)))
        }
        return out
    }

    fun addLocReminder(ctx: Context, whenHome: Boolean, what: String) {
        val list = loadList(ctx, "loc_reminders")
        list.put(JSONObject()
            .put("whenHome", whenHome).put("what", what)
            .put("armed", true))
        saveList(ctx, "loc_reminders", list)
    }

    /** Fire-and-clear the reminders matching a home transition. */
    fun takeLocReminders(
        ctx: Context, arrivedHome: Boolean
    ): List<LocReminder> {
        val all = locReminders(ctx)
        val fire = all.filter { it.armed && it.whenHome == arrivedHome }
        if (fire.isEmpty()) return emptyList()
        val kept = JSONArray()
        for (r in all) {
            if (r !in fire) kept.put(JSONObject()
                .put("whenHome", r.whenHome).put("what", r.what)
                .put("armed", r.armed))
        }
        saveList(ctx, "loc_reminders", kept)
        return fire
    }

    // PC queue: [command, ...]
    fun pcQueue(ctx: Context): List<String> {
        val list = loadList(ctx, "pc_queue")
        return (0 until list.length()).map { list.optString(it) }
            .filter { it.isNotBlank() }
    }

    fun pcEnqueue(ctx: Context, command: String) {
        val list = loadList(ctx, "pc_queue")
        list.put(command)
        while (list.length() > 20) list.remove(0)
        saveList(ctx, "pc_queue", list)
    }

    fun pcClearQueue(ctx: Context) = saveList(ctx, "pc_queue", JSONArray())

    // ---------- free fetchers (background thread only) ----------
    private fun fetch(url: String, timeoutMs: Int = 6000): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", "xs-phone-cat")
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun unescape(s: String): String = s
        .replace("<![CDATA[", "").replace("]]>", "")
        .replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&apos;", "'")
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace(Regex("\\s+"), " ").trim()

    /** Top headlines from a public RSS feed, or empty. */
    fun headlines(feedUrl: String, max: Int = 3): List<String> {
        val xml = fetch(feedUrl) ?: return emptyList()
        val titles = Regex(
            "<title>(.*?)</title>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        ).findAll(xml).map { unescape(it.groupValues[1]) }
            .filter { it.length > 12 }.toList()
        // First title is the feed's own name.
        return titles.drop(1).take(max)
    }

    fun newsHeadlines(): List<String> =
        headlines("https://feeds.bbci.co.uk/news/world/rss.xml")

    fun animeHeadlines(): List<String> =
        headlines("https://www.animenewsnetwork.com/all/rss.xml")

    /**
     * Real Madrid last result + next match from TheSportsDB's
     * free API (team id 133738). Null when unreachable — the
     * caller falls back to a web search, never invents a score.
     */
    fun madridLine(): String? {
        val parts = mutableListOf<String>()
        fetch(
            "https://www.thesportsdb.com/api/v1/json/3/" +
                "eventslast.php?id=133738"
        )?.let { body ->
            try {
                val arr = JSONObject(body).optJSONArray("results")
                val e = arr?.optJSONObject(0)
                if (e != null) {
                    val home = e.optString("strHomeTeam")
                    val away = e.optString("strAwayTeam")
                    val hs = e.optString("intHomeScore")
                    val aw = e.optString("intAwayScore")
                    if (home.isNotBlank() && hs.isNotBlank()) {
                        parts.add("Last match: $home $hs, $away $aw.")
                    }
                }
            } catch (_: Exception) { /* fall through */ }
        }
        fetch(
            "https://www.thesportsdb.com/api/v1/json/3/" +
                "eventsnext.php?id=133738"
        )?.let { body ->
            try {
                val arr = JSONObject(body).optJSONArray("events")
                val e = arr?.optJSONObject(0)
                if (e != null) {
                    val home = e.optString("strHomeTeam")
                    val away = e.optString("strAwayTeam")
                    val date = e.optString("dateEvent")
                    if (home.isNotBlank()) {
                        parts.add("Next: $home against $away" +
                            (if (date.isNotBlank()) " on $date." else "."))
                    }
                }
            } catch (_: Exception) { /* fall through */ }
        }
        return parts.joinToString(" ").ifBlank { null }
    }

    /**
     * Send one command to desktop xs on Isaac's own network:
     * POST http://<ip>:<port>/command {"command":"…"}.
     * The PC side must run a small listener (documented in the
     * README); until then this honestly fails and queues.
     * Returns true only on an HTTP 2xx answer.
     */
    fun pcSend(ip: String, port: Int, command: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("http://$ip:$port/command")
                .openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            OutputStreamWriter(conn.outputStream).use {
                it.write(JSONObject().put("command", command).toString())
            }
            conn.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }
}
