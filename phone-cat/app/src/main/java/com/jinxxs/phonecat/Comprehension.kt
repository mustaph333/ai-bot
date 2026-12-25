package com.jinxxs.phonecat

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Locale

/**
 * Comprehension layer: understand what the user meant,
 * never reply randomly.
 *
 * Before anything reaches the Gemini brain, a heard phrase
 * goes through here:
 *  1. Mishearing dictionary — accent/common-app fixes
 *     ("whats app" -> whatsapp), plus corrections the user
 *     taught Bro (persisted on phone, accent learning).
 *  2. Intent router — core commands (email draft, calendar,
 *     YouTube, dictation, edit), open/close apps, call,
 *     search, weather, timer, reminder, alarm, battery,
 *     time, date, memory, notes, sleep, stop, greeting,
 *     calc, question. Only true questions/chat reach the
 *     brain; a command is never answered with chat.
 *  3. Confidence check — alternatives + scores. Disagreement,
 *     low score or garbled speech gets "did you mean ...?"
 *     or "say again" instead of a random answer.
 */
object Comprehension {

    enum class Intent {
        STOP, CORE, OPEN_APP, CALL, SEARCH, WEATHER, TIMER,
        REMINDER, ALARM, BATTERY, TIME, DATE, MEMORY, NOTES,
        SLEEP, GREETING, CALC, QUESTION, COMMAND_UNKNOWN,
        CHAT, PHONE_CONTROL, AGENT
    }

    /** What to do with a heard phrase. */
    sealed class Verdict {
        /** Clear enough: act on [text] (dictionary-normalized). */
        data class Act(val text: String, val intent: Intent) : Verdict()
        /** Alternatives disagree: ask "did you mean [candidate]?" */
        data class Clarify(val heard: String, val candidate: String) : Verdict()
        /** Garbled / too short / command-like but unparseable. */
        data class SayAgain(val heard: String) : Verdict()
    }

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("xs_comprehension", Context.MODE_PRIVATE)

    // ---------- mishearing dictionary ----------
    // Whole-phrase / word-boundary replacements, longest
    // first. Generic app/command/accent fixes only; personal
    // corrections are learned per user on the phone.
    private val BUILT_IN: List<Pair<String, String>> = listOf(
        // apps
        "whats app" to "whatsapp", "what's app" to "whatsapp",
        "whatsap" to "whatsapp", "watsapp" to "whatsapp",
        "watsap" to "whatsapp", "wats up" to "whatsapp",
        "whatsup" to "whatsapp", "wattsapp" to "whatsapp",
        "whatapp" to "whatsapp", "whasapp" to "whatsapp",
        "watssap" to "whatsapp", "watch app" to "whatsapp",
        "you tube" to "youtube", "u tube" to "youtube",
        "youtub" to "youtube", "yutube" to "youtube",
        "tik tok" to "tiktok", "tick tock" to "tiktok",
        "tiktuk" to "tiktok", "tiktoc" to "tiktok",
        "insta gram" to "instagram", "insta" to "instagram",
        "instgram" to "instagram", "instegram" to "instagram",
        "instagrm" to "instagram",
        "face book" to "facebook", "facebok" to "facebook",
        "tele gram" to "telegram", "telegrame" to "telegram",
        "telegrm" to "telegram",
        "snap chat" to "snapchat", "playstore" to "play store",
        "google play store" to "play store",
        "messanger" to "messenger", "massenger" to "messenger",
        "chrom" to "chrome", "chromme" to "chrome",
        "g mail" to "gmail", "gimail" to "gmail",
        "spotifi" to "spotify", "netflex" to "netflix",
        // core commands
        "e mail" to "email", "calender" to "calendar",
        "calandar" to "calendar", "schedul" to "schedule",
        "dictashun" to "dictation", "diktation" to "dictation",
        "remind her" to "remind me", "remind air" to "remind me",
        "remainder" to "reminder", "remindar" to "reminder",
        "remider" to "reminder",
        "time her" to "timer", "timmer" to "timer",
        "taimer" to "timer", "taymer" to "timer",
        "timr" to "timer",
        "whether" to "weather", "wether" to "weather",
        "weater" to "weather", "wheather" to "weather",
        "wedder" to "weather",
        "batterie" to "battery", "batery" to "battery",
        "baterie" to "battery", "batri" to "battery",
        "alarme" to "alarm", "alaram" to "alarm",
        "remimber" to "remember", "forgit" to "forget",
        "scrol" to "scroll", "scrool" to "scroll",
        "school down" to "scroll down",
        "scroll dawn" to "scroll down",
        "school dawn" to "scroll down", "scroll down please" to "scroll down",
        "swipe dawn" to "scroll down", "scroll app" to "scroll up",
        "scroll dan" to "scroll down",
        "hey pro" to "hey bro", "ok pro" to "ok bro",
        "you tub" to "youtube", "insta gramme" to "instagram",
        "open de" to "open the", "close de" to "close the",
        "surch" to "search", "serch" to "search",
        "serach" to "search",
        "cloze" to "close", "klose" to "close",
        "closs" to "close",
        "obin" to "open", "oppin" to "open", "opn" to "open",
        "openne" to "open", "o pen" to "open",
        "hopen" to "open", "opem" to "open",
        "mesage" to "message", "tomorow" to "tomorrow",
        "tommorow" to "tomorrow", "minuts" to "minutes",
        "minit" to "minute", "secnds" to "seconds",
        "wake me up at" to "wake me at",
        "sleep now" to "sleep",
        "remember that" to "remember",
        "search for" to "search", "google for" to "search",
        "my note" to "my notes",
        "reed this" to "read this",
        "listen in arab" to "listen in arabic",
        "listen in franch" to "listen in french",
        "listen in inglish" to "listen in english",
        // Arabic-script basic commands (Arabic recognizer).
        "شنو الجو" to "weather", "كيف الجو" to "weather",
        "الجو" to "weather", "الطقس" to "weather",
        "كم الساعة" to "what time is it",
        "افتح" to "open", "أفتح" to "open",
        "أغلق" to "close", "اغلق" to "close",
        "ذكرني" to "remind me", "المؤقت" to "timer",
        "البطارية" to "battery",
        "واتساب" to "whatsapp", "انستغرام" to "instagram",
        "يوتيوب" to "youtube", "تيك توك" to "tiktok",
        "فيسبوك" to "facebook", "تيليغرام" to "telegram",
        "استمع بالعربية" to "listen in arabic",
        "استمع بالفرنسية" to "listen in french",
        "استمع بالإنجليزية" to "listen in english"
    ).filter { it.first != it.second }

    private fun loadLearned(ctx: Context): JSONObject {
        val raw = prefs(ctx).getString("mishearings", "{}") ?: "{}"
        return try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
    }

    /**
     * Learn a correction: when the recognizer hears [heard],
     * the user meant [meant]. Stored on phone only; secrets refused.
     * Whole-phrase mapping (their exact mishearing), so it cannot
     * rewrite unrelated sentences.
     */
    fun learnCorrection(ctx: Context, heard: String, meant: String): Boolean {
        val key = clean(heard)
        val value = clean(meant)
        if (key.length < 2 || value.length < 2 || key == value) return false
        if (LearnedMemory.looksSecret(key) ||
            LearnedMemory.looksSecret(value)) return false
        val dict = loadLearned(ctx)
        // Accent memory: heard -> {meant, count}. Every repeat
        // correction/training/passive success strengthens it;
        // normalize() applies it before all routing. Old plain
        // string values migrate on first re-learn.
        val prev = dict.opt(key)
        val prevCount = when (prev) {
            is JSONObject -> prev.optInt("count", 1)
            is String -> 1
            else -> 0
        }
        dict.put(key, JSONObject()
            .put("meant", value)
            .put("count", prevCount + 1))
        prefs(ctx).edit().putString("mishearings", dict.toString()).apply()
        return true
    }

    fun learnedCount(ctx: Context): Int = loadLearned(ctx).length()

    /** Accent memory entries: (heard, meant, count), strongest
     *  first. For settings view + progress. Local only. */
    fun accentEntries(ctx: Context): List<Triple<String, String, Int>> {
        val dict = loadLearned(ctx)
        val out = mutableListOf<Triple<String, String, Int>>()
        val keys = dict.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when (val v = dict.opt(key)) {
                is JSONObject -> out.add(Triple(
                    key, v.optString("meant"), v.optInt("count", 1)))
                is String -> out.add(Triple(key, v, 1))
            }
        }
        return out.sortedByDescending { it.third }
    }

    fun clearAccentMemory(ctx: Context) {
        prefs(ctx).edit().remove("mishearings").apply()
    }

    /** Training history: sessions, best %, last %. */
    fun recordTraining(ctx: Context, scorePct: Int) {
        val p = prefs(ctx)
        val sessions = p.getInt("accent_sessions", 0) + 1
        val best = maxOf(p.getInt("accent_best", 0), scorePct)
        p.edit()
            .putInt("accent_sessions", sessions)
            .putInt("accent_best", best)
            .putInt("accent_last", scorePct)
            .apply()
    }

    /** (learned phrases, sessions, best %, last %) */
    fun accentStats(ctx: Context): List<Int> {
        val p = prefs(ctx)
        return listOf(
            learnedCount(ctx),
            p.getInt("accent_sessions", 0),
            p.getInt("accent_best", 0),
            p.getInt("accent_last", 0)
        )
    }

    fun clean(raw: String): String = raw.lowercase(Locale.US)
        .replace(Regex("[.,!?;:'\"؟،؛]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    /**
     * Apply learned whole-phrase correction first, then the
     * built-in dictionary (word-boundary, longest first).
     * Returns the understood phrase (lowercase, clean).
     */
    fun normalize(ctx: Context, raw: String): String {
        var text = clean(raw)
        if (text.isEmpty()) return text
        when (val learned = loadLearned(ctx).opt(text)) {
            is JSONObject -> learned.optString("meant")
                .takeIf { it.isNotBlank() }
                ?.let { return clean(it) }
            is String -> learned.takeIf { it.isNotBlank() }
                ?.let { return clean(it) }
        }
        for ((heard, meant) in BUILT_IN.sortedByDescending { it.first.length }) {
            text = text.replace(
                Regex("(?<![a-z0-9])${Regex.escape(heard)}(?![a-z0-9])"), meant
            )
        }
        text = text.replace(Regex("\\s+"), " ").trim()
        return fuzzyCommand(text)
    }

    // ---------- fuzzy command matching (accent) ----------
    // Edit-distance fix for COMMAND-shaped phrases only: a
    // near-miss verb at the start ("obin whatsapp",
    // "clothes instagram", "wether") or a near-miss app name
    // after open/close/call. Unique best match only — if two
    // verbs/apps are equally close it is ambiguous, so the
    // phrase is left alone and judge() clarifies instead of
    // guessing. Plain chat is never rewritten.
    private val FUZZY_VERBS = listOf(
        "open", "close", "call", "search", "timer", "weather",
        "email", "calendar", "youtube", "dictate", "dictation",
        "edit", "rewrite", "move", "schedule", "reminder",
        "battery", "alarm", "sleep", "remember", "forget",
        "scroll", "tap", "listen", "volume", "lock",
        "select", "choose", "pause", "resume", "home", "back"
    )
    private val FUZZY_APPS = listOf(
        "whatsapp", "instagram", "tiktok", "youtube",
        "telegram", "chrome", "gmail", "spotify", "facebook",
        "messenger", "netflix", "discord", "snapchat",
        "camera", "gallery", "settings", "calculator",
        "clock", "maps", "calendar", "messages", "browser"
    )

    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(
                    prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost
                )
            }
            prev = cur
        }
        return prev[b.length]
    }

    /** Unique closest word within tolerance, or null. */
    private fun fuzzyWord(word: String, options: List<String>): String? {
        if (word in options || word.length < 4) return null
        val maxDist = if (word.length >= 7) 2 else 1
        var best: String? = null
        var bestDist = Int.MAX_VALUE
        var tie = false
        for (opt in options) {
            val d = editDistance(word, opt)
            if (d < bestDist) {
                bestDist = d; best = opt; tie = false
            } else if (d == bestDist) {
                tie = true
            }
        }
        return if (!tie && bestDist in 1..maxDist) best else null
    }

    private fun fuzzyCommand(text: String): String {
        val words = text.split(" ").filter { it.isNotBlank() }
            .toMutableList()
        if (words.isEmpty()) return text
        // "clothes/claus instagram" = close, only when an app
        // (or "this/it") follows — chat about clothes is safe.
        if (words[0] in setOf("clothes", "claus", "cloze", "closee") &&
            words.size >= 2 &&
            (words[1] in FUZZY_APPS || words[1] in setOf("this", "it", "the"))
        ) {
            words[0] = "close"
        } else if (words.size <= 5) {
            // Near-miss command verb at the start of a short
            // phrase ("obin whatsapp", "wether", "taimer 5").
            fuzzyWord(words[0], FUZZY_VERBS)?.let { words[0] = it }
        }
        // Near-miss app name after open/close/call/tap.
        if (words.size >= 2 &&
            words[0] in setOf("open", "close", "call", "tap", "launch")
        ) {
            val idx = if (words[1] == "the" && words.size >= 3) 2 else 1
            if (idx < words.size) {
                fuzzyWord(words[idx], FUZZY_APPS)?.let { words[idx] = it }
            }
        }
        return words.joinToString(" ")
    }

    // ---------- intent router ----------
    private val QUESTION_STARTS = listOf(
        "how", "why", "what", "when", "where", "who", "which",
        "can i", "could i", "is it", "is there", "do you", "does",
        "should i", "tell me", "explain", "is", "are", "will",
        "would", "did", "have you"
    )
    private val COMMAND_VERBS = setOf(
        "open", "launch", "start", "run", "call", "search",
        "google", "set", "remind", "timer", "alarm", "play",
        "watch", "remember", "forget", "cancel", "sleep",
        "wake", "show", "find", "send", "message", "text",
        "tap", "click", "press", "type", "write", "scroll", "swipe",
        "select", "choose", "pick", "pause", "resume",
        "look", "read", "close", "listen", "email", "move",
        "dictate", "edit", "rewrite", "weather", "lock",
        "screenshot", "volume", "mute", "copy", "paste",
        "share", "navigate", "directions", "convert", "define",
        "spell", "uninstall", "clear", "split", "turn",
        "enable", "disable", "download", "upload", "book",
        "order", "buy", "pay", "delete", "install", "check",
        "show", "give", "make", "create", "add", "put", "get"
    )
    private val GREETINGS = setOf(
        "hi", "hello", "hey", "salam", "salaam", "good morning",
        "good evening", "good night", "how are you", "how is your day",
        "whats up", "what's up", "yo"
    )

    /** Classify an already-normalized phrase. [lastTopic] lets a
     *  follow-up ("and tomorrow?") stay with its topic. */
    fun classify(text: String, lastTopic: String = ""): Intent {
        val t = clean(text)
        if (t.isEmpty()) return Intent.COMMAND_UNKNOWN
        val words = t.split(" ")
        val first = words.first()

        if (t in setOf("stop", "stop talking", "be quiet", "quiet",
                "shut up", "stop it", "enough", "cancel that",
                "stop session", "end session", "pause",
                "pause session", "resume", "resume session",
                "start session", "continue", "continue please",
                "go on", "keep going", "finish that",
                "what were you saying")
        ) return Intent.STOP
        // Bare session navigation apps.
        if (t in setOf(
                "camera", "messages", "message", "calculator",
                "browser", "internet", "instagram", "insta",
                "insta gram", "signal", "show camera",
                "show messages", "show calculator",
                "show browser"
            )
        ) return Intent.OPEN_APP
        // Natural core commands first: email draft, calendar
        // add/move, YouTube, dictation, edit. Known intent so
        // did-you-mean never blocks them.
        if (CoreCommands.parse(t) != null) return Intent.CORE
        // Direct commands (lock, volume, toggles, directions,
        // currency, uninstall, what can you do...).
        if (Agent.parseDirect(t) != null) return Intent.AGENT
        if (t in GREETINGS) return Intent.GREETING
        if (t == "sleep" || t == "go to sleep") return Intent.SLEEP

        // Phone control (accessibility): tap/type/scroll/back/
        // home/recents/read screen/open-then-tap/WhatsApp send.
        // Before app-open so "open whatsapp and tap chats" and
        // "send whatsapp to … saying …" are control, not chat.
        if (PhoneControl.parse(t) != null) return Intent.PHONE_CONTROL

        // App-open: parser already excludes questions/extra context.
        if (AppCommands.parseOpenCommand(t) != null) return Intent.OPEN_APP

        // Memory / notes before generic verbs ("remember …").
        if (t.startsWith("remember") || t.contains("what do you remember") ||
            t.contains("what have you learned") || t == "your memory" ||
            t.startsWith("forget") || t == "stop learning" ||
            t == "start learning" || t.startsWith("when i say")
        ) return Intent.MEMORY
        if (t == "my notes" || t == "notes") return Intent.NOTES

        // Local abilities.
        if (t.contains("weather") ||
            (lastTopic == "weather" &&
                (t.contains("tomorrow") || t.startsWith("and ")))
        ) return Intent.WEATHER
        if (t.contains("timer")) return Intent.TIMER
        if (t.startsWith("remind me") || t.contains("my reminders") ||
            t == "reminders" ||
            (t.startsWith("cancel") && t.contains("reminder"))
        ) return Intent.REMINDER
        if (t.contains("alarm") || t.startsWith("wake me")) return Intent.ALARM
        if (t.contains("battery")) return Intent.BATTERY
        if (t == "time" || Regex("""\b(what time|the time|time is it)\b""")
                .containsMatchIn(t)
        ) return Intent.TIME
        if (t == "date" || Regex("""\b(what day|what date|the date)\b""")
                .containsMatchIn(t)
        ) return Intent.DATE
        if (Regex("^call\\s+.+").matches(t)) return Intent.CALL
        if (Regex("^(search|google)\\s+.+").matches(t)) return Intent.SEARCH
        if (LocalAbilities.convert(t) != null ||
            LocalAbilities.calculate(t) != null
        ) return Intent.CALC

        // True questions go to the brain.
        if (QUESTION_STARTS.any { t == it || t.startsWith("$it ") }) {
            return Intent.QUESTION
        }
        // Command-looking but unparseable: NEVER chat-answer it.
        if (first in COMMAND_VERBS ||
            Regex("^(please|can you|could you|will you) ").containsMatchIn(t)
        ) return Intent.COMMAND_UNKNOWN
        // Plain statement/chat ("that was fun").
        return Intent.CHAT
    }

    /** Garbled = likely recognizer noise, not real words. */
    fun looksGarbled(text: String): Boolean {
        val t = clean(text)
        if (t.length < 2) return true
        val words = t.split(" ").filter { it.isNotBlank() }
        if (words.isEmpty()) return true
        // Mostly vowel-less fragments = noise ("xkcd brtz").
        val vowelless = words.count { w ->
            w.length >= 3 && w.none { it in "aeiouy" }
        }
        if (words.size >= 2 && vowelless.toFloat() / words.size >= 0.6f) {
            return true
        }
        // One unknown short word is not a command or a question.
        if (words.size == 1 && words[0].length <= 2 &&
            words[0] !in setOf("hi", "yo", "ok", "no", "x", "xs")
        ) return true
        return false
    }

    // ---------- candidate generation ----------
    // When pronunciation/spelling is unclear, Bro must
    // offer his best guess ("did you mean X?") instead of
    // ignoring it or answering randomly. Candidates come from
    // near-miss words (edit distance to command/app vocabulary)
    // and closest known command phrases.
    private val KNOWN_PHRASES = listOf(
        "open whatsapp", "open instagram", "open youtube",
        "open tiktok", "open telegram", "open chrome",
        "open camera", "open messages", "open calculator",
        "open browser", "go home", "scroll down", "scroll up",
        "select the first result", "pause session",
        "stop session",
        "close whatsapp", "close instagram", "close youtube",
        "email my boss", "draft an email", "move my meeting",
        "add a calendar event", "search youtube",
        "start dictation", "stop dictation", "edit this text",
        "weather", "weather tomorrow", "battery",
        "what time is it", "timer 5 minutes",
        "my reminders", "my notes", "what do you remember",
        "train my accent", "accent progress",
        "read screen", "take a screenshot", "lock screen",
        "volume up", "volume down", "turn on wifi",
        "turn off wifi", "what can you do", "lets talk",
        "command mode", "continue", "stop talking"
    )
    private val CANDIDATE_WORDS = (FUZZY_VERBS + FUZZY_APPS + listOf(
        "tomorrow", "minutes", "minute", "seconds", "screen",
        "message", "messages", "browser", "session",
        "accent", "training", "progress", "boss",
        "meeting", "event", "clipboard", "reminders", "notes",
        "memory", "learned", "favourite", "favorite"
    )).distinct()

    /** Best-guess correction of [text], or null if none is close
     *  enough to offer honestly. Never returns [text] itself. */
    fun candidateFor(ctx: Context, text: String): String? {
        val t = normalize(ctx, text)
        if (t.isBlank()) return null
        val words = t.split(" ").toMutableList()
        var changed = false
        for (i in words.indices) {
            val w = words[i]
            if (w.length < 4 || w in CANDIDATE_WORDS) continue
            // Only positions that decide a command: first word,
            // after open/close/call/tap, or short phrases.
            val decides = i == 0 || words.size <= 4 ||
                (i > 0 && words[i - 1] in setOf(
                    "open", "close", "call", "tap", "search"))
            if (!decides) continue
            val maxDist = if (w.length >= 7) 2 else 1
            val near = CANDIDATE_WORDS
                .map { it to editDistance(w, it) }
                .filter { it.second in 1..maxDist }
                .sortedBy { it.second }
            // Unique closest only — a tie is a real ambiguity,
            // offering one at random would be guessing.
            if (near.isNotEmpty() &&
                (near.size == 1 || near[0].second < near[1].second)
            ) {
                words[i] = near[0].first
                changed = true
            }
        }
        if (changed) {
            val fixed = words.joinToString(" ")
            if (fixed != t &&
                classify(fixed) != Intent.COMMAND_UNKNOWN
            ) return fixed
        }
        // Closest known phrase (whole-phrase edit distance).
        val best = KNOWN_PHRASES
            .map { it to editDistance(t, it) }
            .filter { it.first != t }
            .minByOrNull { it.second }
        if (best != null) {
            val limit = maxOf(2, (t.length * 0.4f).toInt())
            if (best.second <= limit) return best.first
        }
        return null
    }

    /**
     * Confidence verdict from recognition alternatives + scores
     * (scores may be empty/-1 when the recognizer gives none —
     * then intent agreement between alternatives decides).
     *
     * Unclear pronunciation/spelling must
     * ALWAYS get "I heard X — did you mean Y? Say yes or no",
     * never a random answer and never silent ignore. So the
     * clarify bar is high: rival intents, low/medium confidence
     * chat/questions, garbled phrases, unknown commands and
     * near-miss command words all clarify with the best
     * candidate (rival alternative first, then generated).
     * Only a clear command/question with agreeing alternatives
     * (or a confident score) acts directly.
     */
    fun judge(
        ctx: Context,
        alternatives: List<String>,
        scores: List<Float>,
        lastTopic: String = ""
    ): Verdict {
        val alts = alternatives.map { it.trim() }.filter { it.isNotEmpty() }
        if (alts.isEmpty()) return Verdict.SayAgain("")
        // Dedupe normalized alternatives, keep first score each.
        val seen = mutableSetOf<String>()
        val rows = mutableListOf<Triple<String, String, Float?>>()
        alts.forEachIndexed { i, alt ->
            val norm = normalize(ctx, alt)
            if (norm.isNotBlank() && seen.add(norm)) {
                rows.add(Triple(
                    alt, norm,
                    scores.getOrNull(i)?.takeIf { it >= 0f }))
            }
        }
        if (rows.isEmpty()) return Verdict.SayAgain(alts[0])
        // Vocabulary re-rank: recognizer order is not truth.
        // An alternative that parses as a clear app/command
        // beats a garbled higher-ranked one; confidence still
        // counts, and a close call still clarifies below.
        fun vocabBoost(norm: String): Double {
            var boost = 0.0
            val intent = classify(norm, lastTopic)
            if (intent != Intent.CHAT &&
                intent != Intent.COMMAND_UNKNOWN
            ) boost += 0.18
            if (AppCommands.parseOpenCommand(norm) != null ||
                PhoneControl.parse(norm) != null
            ) boost += 0.15
            if (looksGarbled(norm)) boost -= 0.35
            return boost
        }
        rows.sortByDescending { row ->
            (row.third?.toDouble() ?: 0.5) + vocabBoost(row.second)
        }
        val topRaw = rows[0].first
        val top = rows[0].second
        val topIntent = classify(top, lastTopic)
        val topScore = rows[0].third
        val rivals = rows.drop(1)
        fun rivalCandidate(): String? = rivals.firstOrNull {
            classify(it.second, lastTopic) != Intent.COMMAND_UNKNOWN &&
                !looksGarbled(it.second)
        }?.second
        fun clarifyOrSayAgain(): Verdict {
            val cand = rivalCandidate() ?: candidateFor(ctx, top)
            return if (cand != null && cand != top) {
                Verdict.Clarify(topRaw, cand)
            } else Verdict.SayAgain(topRaw)
        }

        if (looksGarbled(top)) return clarifyOrSayAgain()
        if (topIntent == Intent.COMMAND_UNKNOWN) {
            return clarifyOrSayAgain()
        }
        // Near-miss command word inside a chat/question phrase
        // ("wether tomorow", "opem watsap"): offer the fix even
        // at high recognizer confidence — the recognizer is
        // confident about the WRONG word.
        if (topIntent == Intent.CHAT ||
            topIntent == Intent.QUESTION
        ) {
            candidateFor(ctx, top)?.let { cand ->
                if (classify(cand, lastTopic) != Intent.CHAT &&
                    classify(cand, lastTopic) != Intent.QUESTION
                ) return Verdict.Clarify(topRaw, cand)
            }
        }
        // .13: a cleanly parseable command ACTS. Samsung/Google
        // often return no confidence scores and wording variants
        // ("scroll down"/"scrolling down"); clarifying those made
        // Bro feel deaf (user repeats, nothing happens). Only a
        // rival naming a DIFFERENT app/target, or very low score,
        // still clarifies below.
        val clearCommand = PhoneControl.parse(top) != null ||
            AppCommands.parseOpenCommand(top) != null ||
            CoreCommands.parse(top) != null
        if (clearCommand && (topScore == null || topScore >= 0.35f)) {
            val topApp = AppCommands.parseOpenCommand(top)
            val rivalApp = rivals.firstNotNullOfOrNull {
                AppCommands.parseOpenCommand(it.second) }
            if (topApp == null || rivalApp == null ||
                rivalApp.equals(topApp, true)) {
                return Verdict.Act(top, topIntent)
            }
        }
        // Rival with a different clear intent: clarify unless
        // the top is confident AND clearly ahead of the rival.
        val rival = rivals.firstOrNull { r ->
            val ri = classify(r.second, lastTopic)
            ri != topIntent && ri != Intent.CHAT &&
                ri != Intent.COMMAND_UNKNOWN && !looksGarbled(r.second)
        }
        if (rival != null) {
            val rivalScore = rival.third
            val confidentLead = topScore != null &&
                topScore >= 0.75f &&
                (rivalScore == null || topScore - rivalScore >= 0.25f)
            if (!confidentLead) {
                return Verdict.Clarify(topRaw, rival.second)
            }
        }
        // Chat/question below solid confidence: likely misheard
        // words — ask, never answer randomly. No score at all
        // + disagreeing alternatives also asks.
        if (topIntent == Intent.CHAT ||
            topIntent == Intent.QUESTION
        ) {
            if (topScore != null && topScore < 0.60f) {
                return clarifyOrSayAgain()
            }
            if (topScore == null && rivals.isNotEmpty() &&
                rivals.any {
                    classify(it.second, lastTopic) != topIntent
                }
            ) return clarifyOrSayAgain()
        }
        // Command below solid confidence: confirm the exact
        // understood command before acting — never act on a
        // maybe. Candidate may equal top ("did you mean open
        // instagram?"); yes then executes it and learns.
        if (topScore != null && topScore < 0.35f &&
            topIntent != Intent.CHAT &&
            topIntent != Intent.QUESTION
        ) {
            val cand = rivalCandidate() ?: candidateFor(ctx, top)
            return Verdict.Clarify(
                topRaw, if (cand != null && cand != top) cand
                else top)
        }
        // .13: no-score wording disagreement alone never blocks a command.
        return Verdict.Act(top, topIntent)
    }
}
