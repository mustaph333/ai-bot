package com.jinxxs.phonecat

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Locale

/**
 * Comprehension layer (Isaac 2026-12-18: "make him know what i
 * said not just reply randomly").
 *
 * Before anything reaches the Gemini brain, a heard phrase goes
 * through here:
 *  1. Mishearing dictionary — accent/common-app fixes
 *     ("whats app" -> whatsapp, "ark readers" -> arc raiders),
 *     plus corrections Isaac taught him (persisted on phone).
 *  2. Intent router — open app / call / search / weather / timer /
 *     reminder / alarm / battery / time / date / memory / notes /
 *     sleep / stop / greeting / calc / question. Only true
 *     questions (and plain chat) may reach the brain.
 *  3. Confidence check — recognition alternatives + scores. If
 *     the alternatives disagree on intent, the top score is low,
 *     or the phrase looks garbled, xs asks "did you mean …?" or
 *     "say again" instead of answering randomly. A command-looking
 *     phrase is NEVER answered with chat.
 */
object Comprehension {

    enum class Intent {
        STOP, OPEN_APP, CALL, SEARCH, WEATHER, TIMER, REMINDER,
        ALARM, BATTERY, TIME, DATE, MEMORY, NOTES, SLEEP,
        GREETING, CALC, QUESTION, COMMAND_UNKNOWN, CHAT,
        PHONE_CONTROL, NOTIFICATION, EYES, JARVIS, JARVIS2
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
    // Whole-phrase / word-boundary replacements, longest first.
    // Tuned for Isaac's accent + the words he actually says.
    private val BUILT_IN: List<Pair<String, String>> = listOf(
        // apps
        "whats app" to "whatsapp", "what's app" to "whatsapp",
        "whatsap" to "whatsapp", "watsapp" to "whatsapp",
        "watch app" to "whatsapp", "whats up app" to "whatsapp",
        "you tube" to "youtube", "u tube" to "youtube",
        "tik tok" to "tiktok", "tick tock" to "tiktok",
        "insta gram" to "instagram", "insta" to "instagram",
        "face book" to "facebook", "tele gram" to "telegram",
        "snap chat" to "snapchat", "playstore" to "play store",
        "google play store" to "play store",
        "messanger" to "messenger", "massenger" to "messenger",
        "chrom" to "chrome", "g mail" to "gmail",
        "spotifi" to "spotify", "netflex" to "netflix",
        // his world
        "ark raiders" to "arc raiders", "arc readers" to "arc raiders",
        "ark readers" to "arc raiders", "arc rider" to "arc raiders",
        "arc riders" to "arc raiders", "our raiders" to "arc raiders",
        "anime nana" to "animenana", "anima nana" to "animenana",
        "enemy nana" to "animenana", "anemi" to "anime",
        "black clover" to "black clover", "black cover" to "black clover",
        "tokyo revengers" to "tokyo revengers",
        "tokyo revenger" to "tokyo revengers",
        // commands / abilities
        "remind her" to "remind me", "remind air" to "remind me",
        "remainder" to "reminder", "reminders" to "reminders",
        "time her" to "timer", "timers" to "timers",
        "whether" to "weather", "wether" to "weather",
        "pomo doro" to "pomodoro", "flash light" to "flashlight",
        "s o s" to "sos", "mug rib" to "maghrib",
        "prayer thyme" to "prayer time",
        "batterie" to "battery", "batery" to "battery",
        "open up" to "open", "opened" to "open",
        "wake me up at" to "wake me at",
        "go to sleep" to "go to sleep", "sleep now" to "sleep",
        "what do you remember" to "what do you remember",
        "remember that" to "remember",
        "search for" to "search", "google for" to "search",
        "call me" to "call", // "call me X" mishear of "call X" is rare; keep? no-op guard below
        "my notes" to "my notes", "my note" to "my notes",
        // eyes
        "what do u see" to "what do you see",
        "look at dis" to "look at this",
        "reed this" to "read this",
        "explain dis screen" to "explain this screen",
        // jarvis
        "breifing" to "briefing", "morning breifing" to "morning briefing",
        "madrid" to "madrid", "real madrid score" to "madrid score",
        "german drill" to "german drill", "jerman" to "german",
        "subscribtions" to "subscriptions",
        "video ideea" to "video idea"
    ).filter { it.first != it.second && it.first != "call me" }

    private fun loadLearned(ctx: Context): JSONObject {
        val raw = prefs(ctx).getString("mishearings", "{}") ?: "{}"
        return try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
    }

    /**
     * Learn a correction: when the recognizer hears [heard],
     * Isaac meant [meant]. Stored on phone only; secrets refused.
     * Whole-phrase mapping (his exact mishearing), so it cannot
     * rewrite unrelated sentences.
     */
    fun learnCorrection(ctx: Context, heard: String, meant: String): Boolean {
        val key = clean(heard)
        val value = clean(meant)
        if (key.length < 2 || value.length < 2 || key == value) return false
        if (LearnedMemory.looksSecret(value)) return false
        val dict = loadLearned(ctx)
        dict.put(key, value)
        prefs(ctx).edit().putString("mishearings", dict.toString()).apply()
        return true
    }

    fun learnedCount(ctx: Context): Int = loadLearned(ctx).length()

    fun clean(raw: String): String = raw.lowercase(Locale.US)
        .replace(Regex("[.,!?;:'\"]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    /**
     * Apply learned whole-phrase correction first, then the
     * built-in dictionary (word-boundary, longest first).
     * Returns the understood phrase (lowercase, clean).
     */
    fun normalize(ctx: Context, raw: String): String {
        var text = clean(raw)
        if (text.isEmpty()) return text
        loadLearned(ctx).optString(text).takeIf { it.isNotBlank() }
            ?.let { return clean(it) }
        for ((heard, meant) in BUILT_IN.sortedByDescending { it.first.length }) {
            text = text.replace(
                Regex("(?<![a-z0-9])${Regex.escape(heard)}(?![a-z0-9])"), meant
            )
        }
        return text.replace(Regex("\\s+"), " ").trim()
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
        "look", "read", "translate"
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
                "shut up", "stop it", "enough", "cancel that")
        ) return Intent.STOP
        // Jarvis pack: briefing/routines, translate/German,
        // money guard, call helper, location, video, PC link,
        // news/football. Before greetings so "good night" is
        // the routine, and before eyes/brain so none of these
        // commands become chat. Parser excludes questions and
        // "translate this" (camera eyes).
        // Jarvis wave 2: prayer/focus/money diary/shopping/
        // cooking/health/mood/tutor/journal/people/system/
        // find-phone/SOS/outfit. Before wave 1 so "stop
        // interview" / "next step" land here, never chat.
        if (Jarvis2.parse(t) != null) return Intent.JARVIS2
        if (Jarvis.parse(t) != null) return Intent.JARVIS
        if (t in GREETINGS) return Intent.GREETING
        if (t == "sleep" || t == "go to sleep") return Intent.SLEEP

        // Notification answers. In notification context (xs just
        // asked "Reply, open, or ignore?") short answers count;
        // "reply …" / "ignore" / "snooze" count anywhere so the
        // phrase is never answered as random chat.
        if (lastTopic == "notification" && t in setOf(
                "reply", "open", "open it", "ignore", "snooze",
                "later", "dismiss", "yes open", "open chat",
                "open the chat", "read it", "show me"
            )
        ) return Intent.NOTIFICATION
        if (Regex("""^reply\b.*""").matches(t) ||
            t in setOf("ignore it", "ignore that", "snooze it",
                "snooze notifications", "mute notifications")
        ) return Intent.NOTIFICATION

        // Eyes: camera ("what is this", "look at this", "read
        // this", "translate this") + screen vision ("explain
        // this screen"). Before phone control so "read this"
        // is the camera, and before questions so "what is
        // this" is not chat. "read screen" stays local control.
        if (Eyes.parse(t) != null) return Intent.EYES

        // Phone control (accessibility): tap/type/scroll/back/
        // home/recents/read screen/open-then-tap/WhatsApp send.
        // Before app-open so "open whatsapp and tap chats" and
        // "send whatsapp to … saying …" are control, not chat.
        if (PhoneControl.parse(t) != null) return Intent.PHONE_CONTROL

        // App-open: parser already excludes questions/extra context.
        if (AppCommands.parseOpenCommand(t) != null) return Intent.OPEN_APP
        if (t.contains("anime") && ("watch" in t || "open" in t)) {
            return Intent.OPEN_APP
        }
        if (t.contains("arc raiders") &&
            !QUESTION_STARTS.any { t.startsWith("$it ") }
        ) return Intent.OPEN_APP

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
        // Plain statement/chat ("i like arc raiders", "that was fun").
        return Intent.CHAT
    }

    /** Garbled = likely recognizer noise, not Isaac's words. */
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

    /**
     * Confidence verdict from recognition alternatives + scores
     * (scores may be empty/-1 when the recognizer gives none —
     * then intent agreement between alternatives decides).
     *
     * Act only when the top alternative is clear: decent score,
     * or alternatives agree on intent, or it is a clean command/
     * question with no rival. Otherwise Clarify with the best
     * rival candidate, or SayAgain when nothing is usable.
     */
    fun judge(
        ctx: Context,
        alternatives: List<String>,
        scores: List<Float>,
        lastTopic: String = ""
    ): Verdict {
        val alts = alternatives.map { it.trim() }.filter { it.isNotEmpty() }
        if (alts.isEmpty()) return Verdict.SayAgain("")
        val normalized = alts.map { normalize(ctx, it) }
        val intents = normalized.map { classify(it, lastTopic) }
        val top = normalized[0]
        val topIntent = intents[0]
        val topScore = scores.getOrNull(0)?.takeIf { it >= 0f }

        // Garbled top with a clean rival -> offer the rival.
        if (looksGarbled(top)) {
            val rival = normalized.drop(1).firstOrNull { !looksGarbled(it) }
            return if (rival != null) Verdict.Clarify(alts[0], rival)
            else Verdict.SayAgain(alts[0])
        }
        // Command-looking but unparseable: check rivals before
        // giving up; never send it to the brain as chat.
        if (topIntent == Intent.COMMAND_UNKNOWN) {
            val rivalIdx = intents.drop(1).indexOfFirst {
                it != Intent.COMMAND_UNKNOWN && it != Intent.CHAT
            }
            return if (rivalIdx >= 0) {
                Verdict.Clarify(alts[0], normalized[rivalIdx + 1])
            } else Verdict.SayAgain(alts[0])
        }
        // Low confidence + a rival with a DIFFERENT clear intent:
        // ask, do not guess. (Same-intent rivals are fine.)
        val rivalIdx = (1 until intents.size).firstOrNull { i ->
            intents[i] != topIntent &&
                intents[i] != Intent.CHAT &&
                intents[i] != Intent.COMMAND_UNKNOWN &&
                normalized[i] != top
        }?.minus(1) ?: -1
        val lowConfidence = topScore != null && topScore < 0.45f
        val noScoreDisagreement = topScore == null && rivalIdx >= 0 &&
            intents[0] == Intent.CHAT
        if ((lowConfidence || noScoreDisagreement) && rivalIdx >= 0) {
            return Verdict.Clarify(alts[0], normalized[rivalIdx + 1])
        }
        // Very low score on chat/question: likely misheard words.
        if (topScore != null && topScore < 0.25f &&
            (topIntent == Intent.CHAT || topIntent == Intent.QUESTION) &&
            top.split(" ").size <= 3
        ) {
            val rival = normalized.drop(1).firstOrNull { it != top }
            return if (rival != null) Verdict.Clarify(alts[0], rival)
            else Verdict.SayAgain(alts[0])
        }
        return Verdict.Act(top, topIntent)
    }
}
