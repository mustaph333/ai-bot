package com.jinxxs.phonecat

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.SharedPreferences
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Jarvis wave 2: prayer times (Tangier), focus Pomodoro +
 * anti-scroll / screen-time, money diary, shopping list,
 * cooking helper, health reminders, workout coach, mood log,
 * code tutor quiz, interview practice, journal, people memory
 * (birthdays/gifts), system control (flashlight/brightness/
 * music), find-my-phone ring, emergency SOS guidance, outfit
 * weather, proactive morning/evening suggestion.
 *
 * Everything stored here is local to the phone (own prefs file
 * "xs_jarvis2"). Prayer times come from the free Aladhan API
 * (Morocco method 21, Tangier coordinates) and are cached for
 * the day; outfit uses Open-Meteo like the weather ability.
 * Screen-time needs Android "usage access", brightness needs
 * "modify system settings" — both are special permissions
 * Isaac grants in settings; without them xs says so honestly
 * and never fakes a number. SOS never auto-calls: it asks for
 * his spoken yes, then opens the dialer prefilled for him.
 */
object Jarvis2 {

    sealed class Command {
        object PrayerTimes : Command()
        object NextPrayer : Command()
        data class PrayerWhen(val name: String) : Command()
        data class FocusStart(val minutes: Int) : Command()
        object FocusStop : Command()
        object FocusStatus : Command()
        object ScreenTime : Command()
        data class Spent(val amount: Double, val what: String) : Command()
        object MoneyWeek : Command()
        object MoneyUndo : Command()
        data class ShopAdd(val item: String) : Command()
        data class ShopRemove(val item: String) : Command()
        object ShopList : Command()
        object ShopClear : Command()
        data class Cook(val dish: String) : Command()
        object CookNext : Command()
        object CookStop : Command()
        data class HealthToggle(val on: Boolean) : Command()
        object WaterNow : Command()
        data class Workout(val kind: String) : Command()
        data class MoodLog(val mood: String) : Command()
        object MoodCheck : Command()
        object MoodWeek : Command()
        data class Quiz(val topic: String) : Command()
        data class Teach(val topic: String) : Command()
        object InterviewStart : Command()
        object InterviewStop : Command()
        data class JournalAdd(val text: String) : Command()
        object JournalToday : Command()
        object JournalSummary : Command()
        data class BirthdaySet(val name: String, val date: String) : Command()
        object Birthdays : Command()
        data class GiftSet(val name: String, val idea: String) : Command()
        data class GiftAsk(val name: String) : Command()
        data class Flashlight(val on: Boolean) : Command()
        data class Brightness(val level: String) : Command()
        data class Music(val action: String) : Command()
        data class Volume(val up: Boolean) : Command()
        object FindPhone : Command()
        object StopRinging : Command()
        object Sos : Command()
        object Outfit : Command()
        object Suggestion : Command()
    }

    private fun clean(raw: String): String = raw.lowercase(Locale.US)
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    /** Parse a normalized (lowercase) phrase. Null = not wave 2. */
    fun parse(raw: String): Command? {
        val t = clean(raw)
        if (t.isEmpty()) return null
        // Questions stay with the brain, except the exact asks
        // below ("when is maghrib", "what should i wear").
        val question = t.startsWith("how ") || t.startsWith("why ") ||
            t.startsWith("what is ") || t.startsWith("what are ")

        // ---- prayer ----
        if (t in setOf(
                "prayer times", "prayer time", "prayers",
                "prayer times today", "todays prayers",
                "today prayer times", "salah times", "salat times"
            )
        ) return Command.PrayerTimes
        if (t in setOf(
                "next prayer", "when is the next prayer",
                "when is next prayer", "next salah", "next salat"
            )
        ) return Command.NextPrayer
        Regex(
            "^(?:when is|what time is) " +
                "(fajr|sunrise|dhuhr|dohr|asr|maghrib|isha|icha)$"
        ).find(t)?.let {
            return Command.PrayerWhen(it.groupValues[1])
        }

        // ---- focus / pomodoro ----
        if (t in setOf(
                "focus", "focus mode", "pomodoro", "start focus",
                "start pomodoro", "focus session", "start focusing"
            )
        ) return Command.FocusStart(25)
        Regex(
            "^(?:focus|pomodoro|focus mode) (?:for )?(\\d+) ?" +
                "(?:minutes|minute|min)?$"
        ).find(LocalAbilities.digitsFromWords(t))?.let {
            val m = it.groupValues[1].toIntOrNull() ?: 25
            return Command.FocusStart(m.coerceIn(5, 120))
        }
        if (t in setOf(
                "stop focus", "end focus", "cancel focus",
                "stop pomodoro", "focus done", "end pomodoro"
            )
        ) return Command.FocusStop
        if (t in setOf(
                "focus status", "how long focus",
                "focus time left", "how much focus left"
            )
        ) return Command.FocusStatus
        if (t in setOf(
                "screen time", "my screen time",
                "screen time today", "how much screen time",
                "phone usage", "app usage", "usage report"
            )
        ) return Command.ScreenTime

        // ---- money diary ----
        if (t in setOf(
                "money diary", "my spending", "spending this week",
                "how much did i spend", "how much did i spend this week",
                "weekly spending", "spent this week"
            )
        ) return Command.MoneyWeek
        if (t in setOf(
                "undo spending", "undo last spending",
                "delete last expense", "undo expense"
            )
        ) return Command.MoneyUndo
        val digits = LocalAbilities.digitsFromWords(t)
        Regex(
            "^(?:i )?(?:spent|paid|bought for) (\\d+(?:\\.\\d+)?) " +
                "(?:dirham|dirhams|dh|mad)? ?(?:on |for )?(.*)$"
        ).find(digits)?.let { m ->
            val amount = m.groupValues[1].toDoubleOrNull()
            if (amount != null && amount > 0) {
                return Command.Spent(
                    amount, m.groupValues[2].trim()
                        .ifBlank { "something" })
            }
        }
        Regex(
            "^expense (\\d+(?:\\.\\d+)?) ?(?:dirham|dh)? ?(.*)$"
        ).find(digits)?.let { m ->
            val amount = m.groupValues[1].toDoubleOrNull()
            if (amount != null && amount > 0) {
                return Command.Spent(
                    amount, m.groupValues[2].trim()
                        .ifBlank { "something" })
            }
        }

        // ---- shopping list ----
        if (t in setOf(
                "shopping list", "my shopping list",
                "show shopping list", "what is on my shopping list"
            )
        ) return Command.ShopList
        if (t in setOf(
                "clear shopping list", "empty shopping list",
                "delete shopping list"
            )
        ) return Command.ShopClear
        Regex(
            "^add (.+) to (?:my |the )?shopping list$"
        ).find(t)?.let {
            return Command.ShopAdd(it.groupValues[1].trim())
        }
        Regex(
            "^(?:shopping|buy) add (.+)$"
        ).find(t)?.let {
            return Command.ShopAdd(it.groupValues[1].trim())
        }
        Regex(
            "^remove (.+) from (?:my |the )?shopping list$"
        ).find(t)?.let {
            return Command.ShopRemove(it.groupValues[1].trim())
        }

        // ---- cooking ----
        if (t in setOf(
                "next step", "next cooking step", "continue cooking",
                "what is the next step", "and then", "then what"
            )
        ) return Command.CookNext
        if (t in setOf(
                "stop cooking", "cooking done", "end cooking"
            )
        ) return Command.CookStop
        Regex(
            "^(?:cook|cooking|recipe for|how to cook|make) (.+)$"
        ).find(t)?.let { m ->
            val dish = m.groupValues[1].trim()
            // "make a timer / make me laugh" are not cooking.
            if (dish.isNotBlank() && !question &&
                !dish.startsWith("a timer") &&
                !dish.startsWith("me ") &&
                !dish.startsWith("it ")
            ) return Command.Cook(dish)
        }

        // ---- health ----
        if (t in setOf(
                "health reminders on", "remind me to drink water",
                "water reminders on", "turn on health reminders"
            )
        ) return Command.HealthToggle(true)
        if (t in setOf(
                "health reminders off", "stop water reminders",
                "water reminders off", "turn off health reminders"
            )
        ) return Command.HealthToggle(false)
        if (t in setOf(
                "i drank water", "drank water", "water done"
            )
        ) return Command.WaterNow
        Regex(
            "^(?:workout|exercise|training)(?: for)? ?(.*)$"
        ).find(t)?.let { m ->
            if (!question) {
                return Command.Workout(
                    m.groupValues[1].trim().ifBlank { "full body" })
            }
        }
        if (t in setOf("give me a workout", "workout please")) {
            return Command.Workout("full body")
        }

        // ---- mood ----
        if (t in setOf(
                "mood check", "check my mood", "how is my mood"
            )
        ) return Command.MoodCheck
        if (t in setOf(
                "my mood", "mood this week", "mood log",
                "mood summary"
            )
        ) return Command.MoodWeek
        Regex(
            "^(?:log mood|mood is|i feel|i am feeling|feeling) (.+)$"
        ).find(t)?.let { m ->
            val mood = m.groupValues[1].trim()
            if (mood.isNotBlank() && mood.split(" ").size <= 4) {
                return Command.MoodLog(mood)
            }
        }

        // ---- code tutor / interview ----
        if (t in setOf(
                "quiz me", "code quiz", "django quiz",
                "python quiz", "quiz", "test me", "coding quiz"
            )
        ) return Command.Quiz(
            when {
                "django" in t -> "django"
                "python" in t -> "python"
                else -> "mixed"
            }
        )
        Regex(
            "^(?:teach me|explain) (django|python) ?(.*)$"
        ).find(t)?.let { m ->
            return Command.Teach(
                (m.groupValues[1] + " " + m.groupValues[2]).trim())
        }
        if (t in setOf(
                "interview practice", "practice interview",
                "job interview", "mock interview",
                "start interview", "interview me"
            )
        ) return Command.InterviewStart
        if (t in setOf(
                "stop interview", "end interview",
                "interview done", "finish interview"
            )
        ) return Command.InterviewStop

        // ---- journal ----
        if (t in setOf(
                "my journal", "journal today", "read my journal",
                "todays journal", "today journal"
            )
        ) return Command.JournalToday
        if (t in setOf(
                "journal summary", "week summary",
                "summarize my week", "summarise my week",
                "my week summary"
            )
        ) return Command.JournalSummary
        Regex(
            "^(?:journal|dear diary|diary)[: ]+(.+)$"
        ).find(t)?.let { m ->
            val text = m.groupValues[1].trim()
            if (text.isNotBlank()) return Command.JournalAdd(text)
        }

        // ---- people: birthdays / gifts ----
        if (t in setOf(
                "birthdays", "my birthdays", "birthday list",
                "upcoming birthdays"
            )
        ) return Command.Birthdays
        Regex(
            "^(.+?) birthday is (?:on )?(.+)$"
        ).find(t)?.let { m ->
            val name = m.groupValues[1].trim()
                .removePrefix("remember ").trim()
            if (name.isNotBlank() && name.split(" ").size <= 3) {
                return Command.BirthdaySet(
                    name, m.groupValues[2].trim())
            }
        }
        Regex(
            "^gift idea for (.+?) is (.+)$"
        ).find(t)?.let { m ->
            return Command.GiftSet(
                m.groupValues[1].trim(), m.groupValues[2].trim())
        }
        Regex(
            "^gift ideas? for (.+)$"
        ).find(t)?.let { m ->
            return Command.GiftAsk(m.groupValues[1].trim())
        }

        // ---- system control ----
        if (t in setOf(
                "flashlight on", "torch on", "turn on flashlight",
                "turn on the flashlight", "light on"
            )
        ) return Command.Flashlight(true)
        if (t in setOf(
                "flashlight off", "torch off",
                "turn off flashlight", "turn off the flashlight",
                "light off"
            )
        ) return Command.Flashlight(false)
        Regex(
            "^brightness (up|down|max|maximum|min|minimum|half|full)$"
        ).find(t)?.let {
            return Command.Brightness(it.groupValues[1])
        }
        if (t in setOf(
                "brighter", "screen brighter", "more brightness"
            )
        ) return Command.Brightness("up")
        if (t in setOf(
                "dimmer", "screen dimmer", "less brightness",
                "dim screen"
            )
        ) return Command.Brightness("down")
        if (t in setOf(
                "play music", "resume music", "music play",
                "play song", "continue music"
            )
        ) return Command.Music("play")
        if (t in setOf(
                "pause music", "music pause", "pause song",
                "stop music"
            )
        ) return Command.Music("pause")
        if (t in setOf(
                "next song", "next track", "skip song",
                "music next"
            )
        ) return Command.Music("next")
        if (t in setOf(
                "previous song", "previous track", "last song",
                "music previous"
            )
        ) return Command.Music("previous")
        if (t in setOf("volume up", "louder", "turn it up")) {
            return Command.Volume(true)
        }
        if (t in setOf("volume down", "quieter", "turn it down")) {
            return Command.Volume(false)
        }

        // ---- find phone / SOS / outfit / suggestion ----
        if (t in setOf(
                "find my phone", "ring my phone", "ring loud",
                "where is my phone", "find phone"
            )
        ) return Command.FindPhone
        if (t in setOf(
                "stop ringing", "stop ring", "found it",
                "found my phone"
            )
        ) return Command.StopRinging
        if (t in setOf(
                "sos", "s o s", "emergency", "emergency help",
                "help emergency", "i need help now"
            )
        ) return Command.Sos
        if (t in setOf(
                "what should i wear", "outfit", "what to wear",
                "what do i wear today", "clothes today",
                "jacket today", "do i need a jacket"
            )
        ) return Command.Outfit
        if (t in setOf(
                "suggestion", "any suggestion", "suggest something",
                "what do you suggest", "proactive suggestion"
            )
        ) return Command.Suggestion
        return null
    }

    // ---------- local stores (phone only) ----------
    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("xs_jarvis2", Context.MODE_PRIVATE)

    private fun loadList(ctx: Context, key: String): JSONArray =
        try {
            JSONArray(prefs(ctx).getString(key, "[]") ?: "[]")
        } catch (_: Exception) { JSONArray() }

    private fun saveList(ctx: Context, key: String, list: JSONArray) {
        prefs(ctx).edit().putString(key, list.toString()).apply()
    }

    private fun dayKey(at: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(at))

    // ---- money diary ----
    fun addExpense(ctx: Context, amount: Double, what: String) {
        val list = loadList(ctx, "expenses")
        list.put(JSONObject().apply {
            put("at", System.currentTimeMillis())
            put("amount", amount)
            put("what", what.take(80))
        })
        // Keep the last 300 entries.
        val trimmed = JSONArray()
        for (i in maxOf(0, list.length() - 300) until list.length()) {
            trimmed.put(list.opt(i))
        }
        saveList(ctx, "expenses", trimmed)
    }

    fun undoExpense(ctx: Context): String? {
        val list = loadList(ctx, "expenses")
        if (list.length() == 0) return null
        val last = list.optJSONObject(list.length() - 1)
        val out = JSONArray()
        for (i in 0 until list.length() - 1) out.put(list.opt(i))
        saveList(ctx, "expenses", out)
        return last?.let {
            "${LocalAbilities.formatNumber(it.optDouble("amount"))} " +
                "dirham on ${it.optString("what")}"
        }
    }

    /** (total last 7 days, spoken lines of recent entries). */
    fun moneyWeek(ctx: Context): Pair<Double, List<String>> {
        val list = loadList(ctx, "expenses")
        val since = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        var total = 0.0
        val lines = mutableListOf<String>()
        for (i in 0 until list.length()) {
            val e = list.optJSONObject(i) ?: continue
            if (e.optLong("at") >= since) {
                total += e.optDouble("amount")
                lines.add(
                    "${LocalAbilities.formatNumber(e.optDouble("amount"))} " +
                        "on ${e.optString("what")}")
            }
        }
        return total to lines.takeLast(5)
    }

    // ---- shopping list ----
    fun shopping(ctx: Context): List<String> {
        val list = loadList(ctx, "shopping")
        return (0 until list.length()).mapNotNull {
            list.optString(it).takeIf { s -> s.isNotBlank() }
        }
    }

    fun shopAdd(ctx: Context, item: String): Boolean {
        val items = shopping(ctx).toMutableList()
        if (items.any { it.equals(item, ignoreCase = true) }) {
            return false
        }
        items.add(item.take(60))
        saveList(ctx, "shopping", JSONArray(items))
        return true
    }

    fun shopRemove(ctx: Context, item: String): Boolean {
        val items = shopping(ctx).toMutableList()
        val removed = items.removeAll {
            it.contains(item, ignoreCase = true) ||
                item.contains(it, ignoreCase = true)
        }
        if (removed) saveList(ctx, "shopping", JSONArray(items))
        return removed
    }

    fun shopClear(ctx: Context) =
        saveList(ctx, "shopping", JSONArray())

    // ---- journal ----
    fun journalAdd(ctx: Context, text: String) {
        val list = loadList(ctx, "journal")
        list.put(JSONObject().apply {
            put("at", System.currentTimeMillis())
            put("text", text.take(600))
        })
        val trimmed = JSONArray()
        for (i in maxOf(0, list.length() - 200) until list.length()) {
            trimmed.put(list.opt(i))
        }
        saveList(ctx, "journal", trimmed)
    }

    fun journalToday(ctx: Context): List<String> {
        val today = dayKey(System.currentTimeMillis())
        val list = loadList(ctx, "journal")
        val out = mutableListOf<String>()
        for (i in 0 until list.length()) {
            val e = list.optJSONObject(i) ?: continue
            if (dayKey(e.optLong("at")) == today) {
                out.add(e.optString("text"))
            }
        }
        return out
    }

    /** Last 7 days as "yyyy-MM-dd: text" lines for the brain. */
    fun journalWeekText(ctx: Context): String {
        val since = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        val list = loadList(ctx, "journal")
        val lines = mutableListOf<String>()
        for (i in 0 until list.length()) {
            val e = list.optJSONObject(i) ?: continue
            if (e.optLong("at") >= since) {
                lines.add("${dayKey(e.optLong("at"))}: " +
                    e.optString("text"))
            }
        }
        return lines.joinToString("\n").take(3000)
    }

    // ---- mood ----
    fun moodAdd(ctx: Context, mood: String) {
        val list = loadList(ctx, "mood")
        list.put(JSONObject().apply {
            put("at", System.currentTimeMillis())
            put("mood", mood.take(40))
        })
        val trimmed = JSONArray()
        for (i in maxOf(0, list.length() - 200) until list.length()) {
            trimmed.put(list.opt(i))
        }
        saveList(ctx, "mood", trimmed)
    }

    fun moodWeek(ctx: Context): List<String> {
        val since = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        val list = loadList(ctx, "mood")
        val out = mutableListOf<String>()
        for (i in 0 until list.length()) {
            val e = list.optJSONObject(i) ?: continue
            if (e.optLong("at") >= since) {
                out.add(e.optString("mood"))
            }
        }
        return out
    }

    // ---- people: birthdays + gift ideas ----
    fun people(ctx: Context): List<JSONObject> {
        val list = loadList(ctx, "people")
        return (0 until list.length()).mapNotNull {
            list.optJSONObject(it)
        }
    }

    private fun upsertPerson(
        ctx: Context, name: String, field: String, value: String
    ) {
        val list = loadList(ctx, "people")
        var found: JSONObject? = null
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            if (p.optString("name").equals(name, ignoreCase = true)) {
                found = p; break
            }
        }
        if (found == null) {
            found = JSONObject().put("name", name.take(40))
            list.put(found)
        }
        found.put(field, value.take(120))
        saveList(ctx, "people", list)
    }

    fun birthdaySet(ctx: Context, name: String, date: String) =
        upsertPerson(ctx, name, "birthday", date)

    fun giftSet(ctx: Context, name: String, idea: String) =
        upsertPerson(ctx, name, "gift", idea)

    fun person(ctx: Context, name: String): JSONObject? =
        people(ctx).firstOrNull {
            it.optString("name").contains(name, ignoreCase = true) ||
                name.contains(it.optString("name"), ignoreCase = true)
        }

    fun birthdaysText(ctx: Context): String {
        val withDays = people(ctx).filter {
            it.optString("birthday").isNotBlank()
        }
        if (withDays.isEmpty()) return ""
        return withDays.joinToString(", ") {
            "${it.optString("name")} on ${it.optString("birthday")}"
        }
    }

    // ---- focus session ----
    fun focusEndsAt(ctx: Context): Long =
        prefs(ctx).getLong("focus_ends_at", 0L)
    fun setFocusEndsAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("focus_ends_at", at).apply()
    fun focusAnnounced(ctx: Context): Boolean =
        prefs(ctx).getBoolean("focus_announced", true)
    fun setFocusAnnounced(ctx: Context, done: Boolean) =
        prefs(ctx).edit().putBoolean("focus_announced", done).apply()

    // ---- health / proactive / prayer-reminder bookkeeping ----
    fun lastWaterAt(ctx: Context): Long =
        prefs(ctx).getLong("last_water_at", 0L)
    fun setLastWaterAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("last_water_at", at).apply()
    fun lastPostureAt(ctx: Context): Long =
        prefs(ctx).getLong("last_posture_at", 0L)
    fun setLastPostureAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("last_posture_at", at).apply()
    fun lastSuggestionKey(ctx: Context): String =
        prefs(ctx).getString("last_suggestion", "") ?: ""
    fun setLastSuggestionKey(ctx: Context, key: String) =
        prefs(ctx).edit().putString("last_suggestion", key).apply()
    fun lastPrayerAnnounced(ctx: Context): String =
        prefs(ctx).getString("last_prayer_announced", "") ?: ""
    fun setLastPrayerAnnounced(ctx: Context, key: String) =
        prefs(ctx).edit().putString("last_prayer_announced", key)
            .apply()
    fun lastScrollNudgeAt(ctx: Context): Long =
        prefs(ctx).getLong("last_scroll_nudge_at", 0L)
    fun setLastScrollNudgeAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("last_scroll_nudge_at", at).apply()

    // ---------- prayer times (Aladhan, Tangier, cached) ----------
    val PRAYER_NAMES = listOf(
        "Fajr", "Sunrise", "Dhuhr", "Asr", "Maghrib", "Isha")

    /**
     * Today's Tangier prayer times as name -> "HH:mm", from the
     * day cache when present, else the free Aladhan API
     * (method 21 = Morocco). Background thread only. Null when
     * offline with no cache — caller says so honestly.
     */
    fun prayerTimes(ctx: Context): Map<String, String>? {
        val today = dayKey(System.currentTimeMillis())
        val cachedDay = prefs(ctx).getString("prayer_day", "")
        val cached = prefs(ctx).getString("prayer_times", "")
        if (cachedDay == today && !cached.isNullOrBlank()) {
            parsePrayerJson(cached)?.let { return it }
        }
        val date = SimpleDateFormat("dd-MM-yyyy", Locale.US)
            .format(Date())
        val url = URL(
            "https://api.aladhan.com/v1/timings/$date" +
                "?latitude=35.7595&longitude=-5.8340&method=21")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 10000
            setRequestProperty("User-Agent", "xs-phone-cat")
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            val text = BufferedReader(
                InputStreamReader(conn.inputStream, Charsets.UTF_8)
            ).use { it.readText() }
            val timings = JSONObject(text)
                .optJSONObject("data")?.optJSONObject("timings")
                ?: return null
            val clean = JSONObject()
            for (name in PRAYER_NAMES) {
                // Values look like "05:12" or "05:12 (WEST)".
                val raw = timings.optString(name)
                val m = Regex("(\\d{1,2}):(\\d{2})").find(raw)
                    ?: continue
                clean.put(name, "%02d:%02d".format(
                    m.groupValues[1].toInt(),
                    m.groupValues[2].toInt()))
            }
            if (clean.length() == 0) return null
            prefs(ctx).edit()
                .putString("prayer_day", today)
                .putString("prayer_times", clean.toString())
                .apply()
            parsePrayerJson(clean.toString())
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun parsePrayerJson(json: String): Map<String, String>? =
        try {
            val obj = JSONObject(json)
            val out = linkedMapOf<String, String>()
            for (name in PRAYER_NAMES) {
                val v = obj.optString(name)
                if (v.isNotBlank()) out[name] = v
            }
            out.ifEmpty { null }
        } catch (_: Exception) { null }

    /** Cached times only (no network) — for watchdog checks. */
    fun cachedPrayerTimes(ctx: Context): Map<String, String>? {
        val today = dayKey(System.currentTimeMillis())
        if (prefs(ctx).getString("prayer_day", "") != today) {
            return null
        }
        val cached = prefs(ctx).getString("prayer_times", "")
        return if (cached.isNullOrBlank()) null
        else parsePrayerJson(cached)
    }

    /** "Maghrib at 18:42, in about 2 hours 10 minutes." */
    fun nextPrayerLine(times: Map<String, String>): String {
        val now = Calendar.getInstance()
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 +
            now.get(Calendar.MINUTE)
        for ((name, hhmm) in times) {
            if (name == "Sunrise") continue
            val parts = hhmm.split(":")
            val at = (parts.getOrNull(0)?.toIntOrNull() ?: continue) * 60 +
                (parts.getOrNull(1)?.toIntOrNull() ?: continue)
            if (at >= nowMin) {
                val diff = at - nowMin
                val whenText = when {
                    diff == 0 -> "now"
                    diff < 60 -> "in $diff minutes"
                    else -> "in ${diff / 60} hours ${diff % 60} minutes"
                }
                return "Next prayer is $name at $hhmm, $whenText."
            }
        }
        val fajr = times["Fajr"]
        return if (fajr != null) {
            "All prayers done today. Fajr tomorrow at $fajr."
        } else {
            "All prayers done today."
        }
    }

    fun prayerTimesLine(times: Map<String, String>): String =
        "Prayer times in Tangier today: " + times.entries
            .joinToString(", ") { "${it.key} ${it.value}" } + "."

    // ---------- outfit weather (Open-Meteo) ----------
    /** Spoken outfit advice. Background thread only. */
    fun outfitLine(): String? {
        val url = URL(
            "https://api.open-meteo.com/v1/forecast" +
                "?latitude=35.7595&longitude=-5.8340" +
                "&current=temperature_2m,weather_code," +
                "wind_speed_10m" +
                "&daily=temperature_2m_max,temperature_2m_min," +
                "precipitation_probability_max" +
                "&timezone=Africa%2FCasablanca&forecast_days=1")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 10000
            setRequestProperty("User-Agent", "xs-phone-cat")
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            val text = BufferedReader(
                InputStreamReader(conn.inputStream, Charsets.UTF_8)
            ).use { it.readText() }
            val root = JSONObject(text)
            val current = root.optJSONObject("current")
            val daily = root.optJSONObject("daily")
            val now = current?.optDouble("temperature_2m")
            val code = current?.optInt("weather_code", -1) ?: -1
            val wind = current?.optDouble("wind_speed_10m") ?: 0.0
            val max = daily?.optJSONArray("temperature_2m_max")
                ?.optDouble(0)
            val rain = daily
                ?.optJSONArray("precipitation_probability_max")
                ?.optInt(0, -1) ?: -1
            if (now == null || now.isNaN()) return null
            val advice = when {
                now < 10 -> "Heavy jacket, it is cold."
                now < 15 -> "Wear a jacket."
                now < 20 -> "Light jacket or hoodie is enough."
                now < 26 -> "T-shirt weather, light layers."
                else -> "Shorts and t-shirt, drink water."
            }
            val rainText = when {
                code in 51..82 || code in 95..99 ->
                    " It is raining — take an umbrella or hood."
                rain >= 50 ->
                    " Rain chance $rain percent — umbrella is smart."
                rain >= 0 -> " Rain chance $rain percent."
                else -> ""
            }
            val windText = if (!wind.isNaN() && wind >= 25) {
                " Windy too, ${wind.roundToInt()} kilometres per hour."
            } else ""
            val maxText = if (max != null && !max.isNaN()) {
                " Up to ${max.roundToInt()} degrees today."
            } else ""
            "Tangier now ${now.roundToInt()} degrees. " +
                "$advice$rainText$windText$maxText"
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    // ---------- screen time / anti-scroll (usage access) ----------
    /** True when Isaac granted Android "usage access". */
    fun hasUsageAccess(ctx: Context): Boolean = try {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE)
            as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(), ctx.packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) { false }

    private fun appLabel(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))
            .toString()
    } catch (_: Exception) { pkg.substringAfterLast('.') }

    /**
     * Spoken screen-time report for today, or null when usage
     * access is missing / no data (caller guides honestly).
     */
    fun screenTimeLine(ctx: Context): String? {
        if (!hasUsageAccess(ctx)) return null
        return try {
            val usm = ctx.getSystemService(
                Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val stats = usm.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                cal.timeInMillis, System.currentTimeMillis())
            val used = stats.filter {
                it.totalTimeInForeground > 60_000 &&
                    it.packageName != ctx.packageName
            }.sortedByDescending { it.totalTimeInForeground }
            if (used.isEmpty()) {
                return "No app usage recorded today yet, Isaac."
            }
            val totalMin = used.sumOf {
                it.totalTimeInForeground
            } / 60000
            val top = used.take(3).joinToString(", ") {
                "${appLabel(ctx, it.packageName)} " +
                    "${it.totalTimeInForeground / 60000} minutes"
            }
            "Screen time today: about ${totalMin / 60} hours " +
                "${totalMin % 60} minutes. Top apps: $top."
        } catch (_: Exception) { null }
    }

    private val SCROLL_APPS = setOf(
        "com.instagram.android", "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill", "com.google.android.youtube",
        "com.facebook.katana", "com.twitter.android",
        "com.snapchat.android", "com.reddit.frontpage")

    /**
     * Package in the foreground right now + minutes it has been
     * there continuously (from usage events), or null. Used by
     * the anti-scroll nudge; needs usage access.
     */
    fun foregroundApp(ctx: Context): Pair<String, Long>? {
        if (!hasUsageAccess(ctx)) return null
        return try {
            val usm = ctx.getSystemService(
                Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            val events = usm.queryEvents(now - 2 * 3600_000L, now)
            val event = UsageEvents.Event()
            var pkg: String? = null
            var since = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType ==
                    UsageEvents.Event.MOVE_TO_FOREGROUND
                ) {
                    pkg = event.packageName
                    since = event.timeStamp
                }
            }
            val p = pkg ?: return null
            p to ((now - since) / 60000)
        } catch (_: Exception) { null }
    }

    fun isScrollApp(pkg: String): Boolean = pkg in SCROLL_APPS

    // ---------- system control ----------
    /** Torch on/off. Returns spoken result line. */
    fun setFlashlight(ctx: Context, on: Boolean): String = try {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE)
            as CameraManager
        val id = cm.cameraIdList.firstOrNull { camId ->
            cm.getCameraCharacteristics(camId).get(
                CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "This phone reports no flashlight, Isaac."
        cm.setTorchMode(id, on)
        if (on) "Flashlight on." else "Flashlight off."
    } catch (_: Exception) {
        "I could not switch the flashlight, Isaac — " +
            "maybe the camera app is using it."
    }

    fun canWriteSettings(ctx: Context): Boolean =
        Settings.System.canWrite(ctx)

    /** Brightness up/down/max/min/half. Spoken result line. */
    fun setBrightness(ctx: Context, level: String): String {
        if (!canWriteSettings(ctx)) {
            return "Brightness needs one permission, Isaac: " +
                "long-press me, Jarvis section, tap " +
                "\"Allow brightness control\", switch it on."
        }
        return try {
            val resolver = ctx.contentResolver
            Settings.System.putInt(
                resolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            val current = Settings.System.getInt(
                resolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            val next = when (level) {
                "up" -> (current + 64).coerceAtMost(255)
                "down" -> (current - 64).coerceAtLeast(10)
                "max", "maximum", "full" -> 255
                "min", "minimum" -> 10
                "half" -> 128
                else -> current
            }
            Settings.System.putInt(
                resolver, Settings.System.SCREEN_BRIGHTNESS, next)
            "Brightness ${next * 100 / 255} percent."
        } catch (_: Exception) {
            "I could not change brightness, Isaac."
        }
    }

    /** Media key to whatever player is active. Spoken line. */
    fun musicKey(ctx: Context, action: String): String {
        val code = when (action) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return "I do not know that music action."
        }
        return try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE)
                as AudioManager
            am.dispatchMediaKeyEvent(
                KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(
                KeyEvent(KeyEvent.ACTION_UP, code))
            when (action) {
                "play" -> "Music playing."
                "pause" -> "Music paused."
                "next" -> "Next song."
                else -> "Previous song."
            }
        } catch (_: Exception) {
            "No music player answered, Isaac."
        }
    }

    fun volumeKey(ctx: Context, up: Boolean): String = try {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE)
            as AudioManager
        am.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (up) AudioManager.ADJUST_RAISE
            else AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI)
        if (up) "Volume up." else "Volume down."
    } catch (_: Exception) {
        "I could not change the volume, Isaac."
    }

    // ---------- workout coach (local plans) ----------
    fun workoutLine(kind: String): String {
        val k = kind.lowercase(Locale.US)
        val plan = when {
            "arm" in k || "push" in k ->
                "Push day: 4 sets of push-ups to near failure, " +
                    "3 sets of chair dips, 3 sets of pike " +
                    "push-ups. Rest 90 seconds between sets."
            "leg" in k ->
                "Leg day: 4 sets of 15 squats, 3 sets of 10 " +
                    "lunges each leg, 3 sets of calf raises, " +
                    "1 minute wall sit to finish."
            "core" in k || "abs" in k ->
                "Core: 3 rounds — 30 seconds plank, 15 leg " +
                    "raises, 20 bicycle crunches, 30 seconds " +
                    "side plank each side."
            "cardio" in k || "run" in k ->
                "Cardio: 5 minutes easy warm-up, then 8 rounds " +
                    "of 1 minute fast, 1 minute easy. " +
                    "Walk 5 minutes to cool down."
            "stretch" in k || "mobility" in k ->
                "Stretching: neck rolls, shoulder circles, " +
                    "cat-cow, hip flexor stretch 30 seconds " +
                    "each side, hamstring stretch, deep breaths."
            else ->
                "Full body, no equipment: 3 rounds — 12 " +
                    "push-ups, 15 squats, 10 lunges, 30 " +
                    "seconds plank. Rest 1 minute between rounds."
        }
        return "$plan Say workout arms, legs, core, cardio " +
            "or stretch for another plan. Stop if anything hurts."
    }

    // ---------- code tutor quiz bank (local) ----------
    data class QuizItem(
        val topic: String, val question: String,
        val answer: String, val keywords: List<String>)

    private val QUIZ = listOf(
        QuizItem("python",
            "In Python, what does a list comprehension do?",
            "It builds a new list in one line, like " +
                "x squared for x in range 10.",
            listOf("list", "one line", "build")),
        QuizItem("python",
            "What is the difference between a list and a tuple?",
            "A list can change after creation, a tuple cannot.",
            listOf("change", "immutable", "mutable", "cannot")),
        QuizItem("python",
            "What does the len function return?",
            "The number of items in a list, string or dict.",
            listOf("number", "count", "items", "length")),
        QuizItem("python",
            "How do you handle an error in Python?",
            "With try and except blocks.",
            listOf("try", "except")),
        QuizItem("python",
            "What is a dictionary in Python?",
            "Key-value pairs, like a name pointing to a value.",
            listOf("key", "value")),
        QuizItem("django",
            "In Django, what does get_object_or_404 do?",
            "It gets one object or returns a 404 page " +
                "if it does not exist.",
            listOf("404", "not exist", "one object")),
        QuizItem("django",
            "What is a Django model?",
            "A Python class that defines a database table.",
            listOf("database", "table", "class")),
        QuizItem("django",
            "What command creates database tables from models?",
            "python manage.py migrate, after makemigrations.",
            listOf("migrate", "makemigrations")),
        QuizItem("django",
            "What does a Django view return?",
            "An HTTP response, often a rendered template.",
            listOf("response", "template", "http")),
        QuizItem("django",
            "How do you define a URL route in Django?",
            "With path in urls.py, pointing to a view.",
            listOf("path", "urls", "view")),
        QuizItem("mixed",
            "What does an API do?",
            "It lets two programs talk to each other " +
                "with requests and responses.",
            listOf("talk", "request", "programs")),
        QuizItem("mixed",
            "What is Git used for?",
            "Tracking code changes and working with others " +
                "without losing versions.",
            listOf("changes", "versions", "track"))
    )

    fun quizItem(topic: String): QuizItem {
        val pool = QUIZ.filter {
            topic == "mixed" || it.topic == topic ||
                it.topic == "mixed"
        }.ifEmpty { QUIZ }
        val day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        val seed = Math.floorMod(
            day * 7 + (System.currentTimeMillis() / 60000),
            pool.size.toLong()).toInt()
        return pool[seed]
    }

    fun quizScore(item: QuizItem, heard: String): Boolean {
        val h = clean(heard)
        return item.keywords.any { it in h }
    }

    // ---------- brain prompts ----------
    fun cookPrompt(dish: String, step: Int): String =
        "You are xs, Isaac's pocket Jarvis in Tangier. He is " +
            "cooking $dish hands-free. Give ONLY step $step " +
            "of the recipe, one or two short spoken sentences, " +
            "simple ingredients he can find in Morocco. No " +
            "markdown, no list of all steps. End with: " +
            "\"Say next step when ready.\" " +
            if (step == 1) {
                "Start with ingredients and prep in step 1."
            } else {
                "This is a later step; do not repeat earlier steps."
            }

    fun teachPrompt(topic: String): String =
        "You are xs, Isaac's pocket Jarvis and code tutor. " +
            "Teach $topic in simple spoken English, 3 to 5 " +
            "short sentences, one tiny example he can picture. " +
            "He is learning Python and Django toward a " +
            "developer job in Europe. No markdown, no code " +
            "blocks read aloud. End with one small question " +
            "to check he understood."

    fun interviewPrompt(answer: String, first: Boolean): String =
        if (first) {
            "You are xs running a mock job interview for " +
                "Isaac, a Moroccan Python and Django learner " +
                "aiming for a developer job in Europe, " +
                "possibly a German Ausbildung. Greet him in " +
                "one sentence, then ask ONE first interview " +
                "question, spoken style, no markdown."
        } else {
            "You are xs running a mock job interview for " +
                "Isaac (Python/Django, Europe goal). He just " +
                "answered: \"$answer\". Give one sentence of " +
                "honest feedback, one tip to say it better, " +
                "then ask the NEXT interview question. " +
                "Spoken style, no markdown, keep it short."
        }

    fun journalSummaryPrompt(weekText: String): String =
        "You are xs, Isaac's pocket Jarvis. Here is his " +
            "journal from the last 7 days:\n$weekText\n" +
            "Summarise his week in 3 to 5 warm spoken " +
            "sentences: what he did, mood pattern if visible, " +
            "one encouragement, one small suggestion. " +
            "No markdown. Never invent days not in the text."

    fun giftPrompt(name: String, known: String): String =
        "You are xs, Isaac's pocket Jarvis in Tangier. " +
            "Suggest 3 gift ideas for $name, cheap and " +
            "findable in Morocco, spoken style, no markdown. " +
            if (known.isNotBlank()) {
                "What Isaac saved about them: $known. Use it."
            } else {
                "He saved nothing about them yet; keep ideas " +
                    "general and ask what they like."
            }

    // ---------- proactive suggestion ----------
    /**
     * One useful suggestion from what xs knows locally:
     * reminders, shopping, journal/mood, birthdays, spending,
     * German. Morning vs evening flavour by [evening].
     */
    fun suggestionLine(
        ctx: Context, evening: Boolean
    ): String {
        val reminders = Reminders.todayTexts(ctx)
        if (reminders.isNotEmpty()) {
            return (if (evening) "Evening check, Isaac: " else
                "Morning idea, Isaac: ") +
                "you still have \"${reminders.first()}\" today. " +
                "Want me to keep reminding you?"
        }
        val shop = shopping(ctx)
        if (shop.isNotEmpty()) {
            return "Your shopping list has ${shop.size} items: " +
                shop.take(3).joinToString(", ") +
                ". Good time to buy them?"
        }
        val days = birthdaysText(ctx)
        if (days.isNotBlank()) {
            return "Birthday memory: $days. " +
                "Say gift ideas for them and I will help."
        }
        val (total, _) = moneyWeek(ctx)
        if (total > 0) {
            return "Money diary: " +
                "${LocalAbilities.formatNumber(total)} dirham " +
                "spent this week. Say money diary for details."
        }
        val moods = moodWeek(ctx)
        if (moods.isNotEmpty()) {
            return "You logged mood \"${moods.last()}\" " +
                "recently. How are you feeling now? " +
                "Say mood check."
        }
        if (journalToday(ctx).isEmpty() && evening) {
            return "No journal today yet, Isaac. Say journal, " +
                "then one sentence about your day."
        }
        val (de, en) = Jarvis.germanToday()
        return "German for today: $de It means: $en " +
            "Say german drill to practice."
    }
}
