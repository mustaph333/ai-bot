package com.jinxxs.phonecat

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Alive + smart personality layer (Isaac 2026-12-20: "i want
 * him to be like alive and smart", quiet genius: "he watches
 * silently, speaks only golden moment").
 *
 *  - Mood/energy from time of day + how much Isaac has talked
 *    to him today + logged mood/sleep/scroll/battery. Tired
 *    Isaac (late night, little sleep, long scroll, low
 *    battery) gets a gentle cat, never a lecture.
 *  - Jokes (own small pack, rotated, capped per day).
 *  - Yesterday memory: a daily snapshot (goals, scroll, mood,
 *    journal, wins) rolls over at midnight; the first greeting
 *    of the day can say what yesterday looked like.
 *  - One-button day: unlock greeting carries a prepared day
 *    (goals / reminder / family / money lead / swap target);
 *    "day plan" / yes speaks it whole.
 *  - Scroll swap: German/video/code minutes logged against
 *    scroll minutes, streak of days he swapped >= 10 minutes.
 *  - Money maker: one local shop lead per day (rotating Tangier
 *    shop types) with a ready pitch. Local only — xs never
 *    contacts anyone; Isaac approves and sends himself.
 *  - Memory for people notes, promises and prices, by voice.
 *    Secrets refused (LearnedMemory.looksSecret).
 *  - Quiet genius: proactive lines are scored; only a golden
 *    moment (score >= 70) speaks, max 3/day, 90-min cooldown,
 *    same moment never twice in a day. Everything else stays
 *    silent. Toggle in settings.
 *
 * All local SharedPreferences ("xs_alive"). No network, no new
 * permissions, nothing leaves the phone.
 */
object Alive {

    sealed class Command {
        object AliveOn : Command()
        object AliveOff : Command()
        object QuietOn : Command()
        object QuietOff : Command()
        object AliveStatus : Command()
        object Joke : Command()
        object Yesterday : Command()
        object DayPlan : Command()
        object ScrollSwap : Command()
        data class LogSwap(val kind: String, val minutes: Int) : Command()
        object MoneyLead : Command()
        object MoneyPitch : Command()
        object LeadDone : Command()
        data class AddPromise(val text: String) : Command()
        object Promises : Command()
        object PromiseDone : Command()
        data class AddPrice(val item: String, val price: String) : Command()
        data class AskPrice(val item: String) : Command()
        object Prices : Command()
        data class PersonNote(val name: String, val note: String) : Command()
        object PeopleMemory : Command()
    }

    fun parse(text: String): Command? {
        Regex("^(?:log|did|done) (german|video|code|coding|django) (\\d{1,3})(?: minutes?| mins?)?$")
            .find(text)?.let { m ->
                return Command.LogSwap(
                    normKind(m.groupValues[1]),
                    m.groupValues[2].toIntOrNull() ?: 0)
            }
        Regex("^i did (german|video|code|coding|django)(?: work)? (?:for )?(\\d{1,3})(?: minutes?| mins?)?$")
            .find(text)?.let { m ->
                return Command.LogSwap(
                    normKind(m.groupValues[1]),
                    m.groupValues[2].toIntOrNull() ?: 0)
            }
        Regex("^(?:remember promise|promise|i promised|note promise)[: ]+(.+)$")
            .find(text)?.let {
                return Command.AddPromise(it.groupValues[1].trim())
            }
        Regex("^(?:remember price|price of) (.+?) (?:is |was )?(\\d[\\d.,]* ?(?:dirham|dh|mad|euro|euros)?)$")
            .find(text)?.let { m ->
                return Command.AddPrice(
                    m.groupValues[1].trim(),
                    m.groupValues[2].trim())
            }
        Regex("^(?:what price was|price of|how much was) (.+)$")
            .find(text)?.let {
                return Command.AskPrice(it.groupValues[1].trim())
            }
        Regex("^note about ([a-z][a-z ]{0,30})[: ]+(.+)$")
            .find(text)?.let { m ->
                return Command.PersonNote(
                    m.groupValues[1].trim(),
                    m.groupValues[2].trim())
            }
        return when (text) {
            "alive mode on", "be alive", "alive on" ->
                Command.AliveOn
            "alive mode off", "alive off" -> Command.AliveOff
            "quiet genius on", "quiet genius" -> Command.QuietOn
            "quiet genius off" -> Command.QuietOff
            "alive status", "how are you feeling",
            "what is your mood", "your mood" ->
                Command.AliveStatus
            "tell me a joke", "joke", "make me laugh" ->
                Command.Joke
            "yesterday recap", "what about yesterday",
            "how was yesterday" -> Command.Yesterday
            "day plan", "one button day", "prepare my day",
            "my day prepared" -> Command.DayPlan
            "scroll swap", "swap streak", "my streak" ->
                Command.ScrollSwap
            "money lead", "today lead", "daily lead",
            "money maker" -> Command.MoneyLead
            "money pitch", "the pitch", "pitch ready" ->
                Command.MoneyPitch
            "lead done", "pitched it", "lead contacted" ->
                Command.LeadDone
            "my promises", "promises" -> Command.Promises
            "promise done", "kept my promise" ->
                Command.PromiseDone
            "prices i saved", "saved prices", "my prices" ->
                Command.Prices
            "people memory", "what do you know about people" ->
                Command.PeopleMemory
            else -> null
        }
    }

    private fun normKind(k: String): String = when (k) {
        "coding", "django" -> "code"
        else -> k
    }

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("xs_alive", Context.MODE_PRIVATE)

    private fun today(): String = LocalAbilities.todayKey()

    private fun dayKeyOf(cal: Calendar): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)

    private fun yesterdayKey(): String {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -1)
        return dayKeyOf(cal)
    }

    // ---------- interaction, mood, energy ----------

    /** Count a real interaction; energy/mood read from this. */
    fun noteInteraction(ctx: Context) {
        if (!Prefs.aliveOn(ctx)) return
        val p = prefs(ctx)
        val day = today()
        val count = if (p.getString("inter_day", "") == day)
            p.getInt("inter_count", 0) else 0
        p.edit().putString("inter_day", day)
            .putInt("inter_count", count + 1)
            .putLong("last_inter_at", System.currentTimeMillis())
            .apply()
        snapshot(ctx)
    }

    fun interactionsToday(ctx: Context): Int {
        val p = prefs(ctx)
        return if (p.getString("inter_day", "") == today())
            p.getInt("inter_count", 0) else 0
    }

    /**
     * Tired score 0..100 from real signals only: late hour,
     * little logged sleep, tired mood, heavy scroll, low
     * battery unplugged. >= 50 = gentle mode.
     */
    fun tiredScore(ctx: Context): Int {
        var score = 0
        val hour = LocalAbilities.hourNow()
        if (hour >= 23 || hour < 6) score += 40
        else if (hour >= 22) score += 20
        val sleep = XsCompanion.sleepToday(ctx)
        if (sleep != null && sleep < 6) score += 30
        val mood = Jarvis2.moodWeek(ctx).lastOrNull()
            ?.lowercase() ?: ""
        if (listOf("tired", "sad", "stressed", "sick", "bad")
                .any { it in mood }) score += 25
        val scroll = XsCompanion.todayScrollMinutes(ctx)
        if (scroll >= 120) score += 25
        else if (scroll >= 90) score += 15
        val stretch = XsCompanion.currentStretch(ctx)?.second ?: 0L
        if (stretch >= 45) score += 15
        val battery = LocalAbilities.batteryPercent(ctx)
        if (battery != null && battery <= 15 &&
            !LocalAbilities.isCharging(ctx)) score += 15
        return minOf(score, 100)
    }

    fun isTired(ctx: Context): Boolean = tiredScore(ctx) >= 50

    /** Energy 0..100: time of day + interaction, minus tired. */
    fun energy(ctx: Context): Int {
        val hour = LocalAbilities.hourNow()
        var e = when (hour) {
            in 7..11 -> 80
            in 12..17 -> 70
            in 18..21 -> 60
            in 22..23 -> 40
            else -> 25
        }
        e += minOf(interactionsToday(ctx) * 2, 20)
        e -= tiredScore(ctx) / 2
        return e.coerceIn(5, 100)
    }

    /** His mood word right now. */
    fun mood(ctx: Context): String {
        val e = energy(ctx)
        val hour = LocalAbilities.hourNow()
        return when {
            isTired(ctx) -> "gentle"
            hour < 6 -> "sleepy"
            winsToday(ctx) >= 3 -> "proud"
            e >= 80 -> "playful"
            e >= 60 -> "bright"
            e >= 40 -> "calm"
            else -> "sleepy"
        }
    }

    fun statusLine(ctx: Context): String {
        val swap = swapToday(ctx)
        return "I feel ${mood(ctx)}, Isaac — energy " +
            "${energy(ctx)} percent. We talked " +
            "${interactionsToday(ctx)} times today, " +
            "${winsToday(ctx)} wins. Scroll swap today: " +
            "$swap minutes, streak ${swapStreak(ctx)} days." +
            if (isTired(ctx))
                " You look tired, my bro — gentle mode, " +
                    "small steps, rest counts."
            else ""
    }

    /** Short mood flavour for greetings ("" when alive off). */
    fun greetingFlavour(ctx: Context): String {
        if (!Prefs.aliveOn(ctx)) return ""
        return when (mood(ctx)) {
            "gentle" -> "Easy day today, Isaac, I am " +
                "with you, no pressure."
            "playful" -> "I have good energy today, " +
                "let us use it."
            "proud" -> "We are winning today, my bro."
            "sleepy" -> "Quiet cat hours, Isaac."
            else -> ""
        }
    }

    // ---------- jokes ----------

    private val JOKES = listOf(
        "Why did the cat sit on the computer? To keep an eye on the mouse.",
        "Isaac, my German is improving. I can say Futter. It means food. Priorities.",
        "Why do programmers prefer dark mode? Because light attracts bugs.",
        "I asked Instagram for a break. It offered me a reel about breaks.",
        "What did the blue cat say to the scroll? You have had enough of my human.",
        "Django and I have a deal: he handles the models, I handle the naps.",
        "Why did the phone go to therapy? Too many notifications, no boundaries.",
        "My battery and I agree on one thing: rest before empty.",
        "What is a cat's favourite subject? Purr-ogramming, obviously.",
        "I counted your scroll minutes, Isaac. Even my whiskers were surprised.",
        "Why did the reel go viral? It had a hook, a lean, and a cat.",
        "German word of the day: Katzenjammer. Even cats have Monday feelings."
    )

    /** Rotated joke; proactive use is capped in goldenMoment. */
    fun joke(ctx: Context): String {
        val p = prefs(ctx)
        val n = p.getInt("joke_count", 0)
        p.edit().putInt("joke_count", n + 1).apply()
        return JOKES[n % JOKES.size]
    }

    // ---------- wins + praise ----------

    fun winsToday(ctx: Context): Int {
        val p = prefs(ctx)
        return if (p.getString("wins_day", "") == today())
            p.getInt("wins_count", 0) else 0
    }

    private val PRAISE = listOf(
        "Yes! That is a win, my bro Isaac.",
        "Strong. Future Isaac says thanks.",
        "That is how days are built, one win at a time.",
        "Proud cat moment, Isaac.",
        "Done and dusted. What is next, champion?"
    )

    /** Record a win, return praise line ("" when alive off). */
    fun praise(ctx: Context, win: String): String {
        if (!Prefs.aliveOn(ctx)) return ""
        val p = prefs(ctx)
        val day = today()
        val count = if (p.getString("wins_day", "") == day)
            p.getInt("wins_count", 0) else 0
        p.edit().putString("wins_day", day)
            .putInt("wins_count", count + 1)
            .putString("last_win", win.take(80)).apply()
        snapshot(ctx)
        val line = PRAISE[count % PRAISE.size]
        return if (win.isBlank()) line else "$line $win"
    }

    // ---------- yesterday snapshot ----------

    /**
     * Keep today's snapshot fresh; when the day rolls over the
     * old snapshot becomes yesterday. Called from watchdog,
     * greeting and wins — cheap SharedPreferences writes only
     * when something changed.
     */
    fun snapshot(ctx: Context) {
        val p = prefs(ctx)
        val day = today()
        val snapDay = p.getString("snap_day", "") ?: ""
        if (snapDay.isNotBlank() && snapDay != day) {
            // Roll over: keep it as yesterday only if it really
            // was yesterday; older snapshots are stale.
            if (snapDay == yesterdayKey()) {
                p.edit()
                    .putString("yday_json",
                        p.getString("snap_json", "") ?: "")
                    .putString("yday_day", snapDay).apply()
            }
        }
        val goals = XsCompanion.todayGoals(ctx)
        val json = JSONObject()
            .put("goals_done", goals.count { it.done })
            .put("goals_total", goals.size)
            .put("scroll", XsCompanion.todayScrollMinutes(ctx))
            .put("swap", swapToday(ctx))
            .put("wins", winsToday(ctx))
            .put("mood", Jarvis2.moodWeek(ctx).lastOrNull() ?: "")
            .put("journal", Jarvis2.journalToday(ctx).size)
            .put("inter", interactionsToday(ctx))
        val text = json.toString()
        if (snapDay != day || p.getString("snap_json", "") != text) {
            p.edit().putString("snap_day", day)
                .putString("snap_json", text).apply()
        }
    }

    fun yesterdayLine(ctx: Context): String {
        snapshot(ctx)
        val p = prefs(ctx)
        if (p.getString("yday_day", "") != yesterdayKey()) {
            return "No yesterday snapshot yet, Isaac — " +
                "from today I remember your day and tell " +
                "you tomorrow morning."
        }
        val j = try {
            JSONObject(p.getString("yday_json", "{}") ?: "{}")
        } catch (_: Exception) { JSONObject() }
        val parts = mutableListOf<String>()
        val total = j.optInt("goals_total")
        if (total > 0) parts.add(
            "${j.optInt("goals_done")} of $total goals done")
        parts.add("${j.optLong("scroll")} minutes scrolling")
        val swap = j.optInt("swap")
        if (swap > 0) parts.add("$swap swap minutes")
        val wins = j.optInt("wins")
        if (wins > 0) parts.add("$wins wins")
        val mood = j.optString("mood")
        if (mood.isNotBlank()) parts.add("mood $mood")
        if (j.optInt("journal") > 0) parts.add("journal written")
        return "Yesterday, Isaac: " +
            parts.joinToString(", ") + "."
    }

    /** Yesterday line for the first greeting of the day only. */
    fun yesterdayGreeting(ctx: Context): String {
        if (!Prefs.aliveOn(ctx)) return ""
        val p = prefs(ctx)
        if (p.getString("yday_said_day", "") == today()) return ""
        val line = yesterdayLine(ctx)
        if (line.startsWith("No yesterday")) return ""
        p.edit().putString("yday_said_day", today()).apply()
        return line
    }

    // ---------- one-button day ----------

    /** Prepared day, spoken whole. Only real known things. */
    fun dayPlanLine(ctx: Context): String {
        snapshot(ctx)
        val parts = mutableListOf<String>()
        parts.add("Your day, prepared, Isaac.")
        val goals = XsCompanion.todayGoals(ctx)
        if (goals.isNotEmpty()) {
            val left = goals.filter { !it.done }
            parts.add(
                if (left.isEmpty()) "All goals already done."
                else "Goals left: " +
                    left.joinToString(", ") { it.text } + ".")
        } else {
            parts.add("No goals yet — say my goals are, " +
                "then three things.")
        }
        Reminders.todayTexts(ctx).firstOrNull()?.let {
            parts.add("Reminder today: $it.")
        }
        if (Prefs.companionFamily(ctx)) {
            XsCompanion.familyUpcoming(ctx).firstOrNull()?.let {
                parts.add("Family: $it.")
            }
        }
        if (Prefs.aliveMoneyMaker(ctx) && !leadDoneToday(ctx)) {
            parts.add("Money lead: ${leadToday(ctx).first} " +
                "in Tangier. Say money pitch when ready.")
        }
        val swap = swapToday(ctx)
        parts.add(
            if (swap >= 10)
                "Scroll swap done: $swap minutes, streak " +
                    "${swapStreak(ctx)} days."
            else "Scroll swap target: 10 minutes German, " +
                "video or code today.")
        val battery = LocalAbilities.batteryPercent(ctx)
        if (battery != null && battery <= 25 &&
            !LocalAbilities.isCharging(ctx)) {
            parts.add("Battery $battery percent — plug in.")
        }
        if (isTired(ctx)) {
            parts.add("You seem tired: small steps, " +
                "rest is part of the plan.")
        }
        return parts.joinToString(" ")
    }

    // ---------- scroll swap ----------

    private fun swapMap(ctx: Context): JSONObject = try {
        JSONObject(prefs(ctx).getString("swap_map", "{}") ?: "{}")
    } catch (_: Exception) { JSONObject() }

    fun swapToday(ctx: Context): Int =
        swapMap(ctx).optInt(today())

    /** Log German/video/code minutes; returns spoken line. */
    fun logSwap(ctx: Context, kind: String, minutes: Int): String {
        val mins = minutes.coerceIn(1, 600)
        val map = swapMap(ctx)
        val day = today()
        val total = map.optInt(day) + mins
        map.put(day, total)
        // Keep 30 days.
        val keys = map.keys().asSequence().toList().sorted()
        for (old in keys.dropLast(30)) map.remove(old)
        val p = prefs(ctx)
        val byKind = try {
            JSONObject(p.getString("swap_kinds", "{}") ?: "{}")
        } catch (_: Exception) { JSONObject() }
        val kindKey = "$day:$kind"
        byKind.put(kindKey, byKind.optInt(kindKey) + mins)
        p.edit().putString("swap_map", map.toString())
            .putString("swap_kinds", byKind.toString()).apply()
        snapshot(ctx)
        val scroll = XsCompanion.todayScrollMinutes(ctx)
        return "Logged $mins minutes of $kind, Isaac. " +
            "Swap today: $total minutes against $scroll " +
            "scroll minutes. Streak: ${swapStreak(ctx)} days."
    }

    /** Consecutive days (ending today or yesterday) >= 10 min. */
    fun swapStreak(ctx: Context): Int {
        val map = swapMap(ctx)
        val cal = Calendar.getInstance()
        if (map.optInt(dayKeyOf(cal)) < 10) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
            if (map.optInt(dayKeyOf(cal)) < 10) return 0
        }
        var streak = 0
        while (map.optInt(dayKeyOf(cal)) >= 10) {
            streak++
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return streak
    }

    fun swapLine(ctx: Context): String {
        val swap = swapToday(ctx)
        val scroll = XsCompanion.todayScrollMinutes(ctx)
        val verdict = when {
            swap >= 30 -> "Strong swap day, my bro."
            swap >= 10 -> "Swap target hit. Streak safe."
            swap > 0 -> "Started. " +
                "${10 - swap} more minutes keeps the streak."
            else -> "No swap yet. Ten minutes German, " +
                "video or code beats ten scroll minutes."
        }
        return "Scroll swap, Isaac: $swap swap minutes " +
            "against $scroll scroll minutes today. " +
            "Streak ${swapStreak(ctx)} days. $verdict " +
            "Log with: log german 10 minutes."
    }

    // ---------- money maker: daily lead + pitch ----------

    private val LEADS = listOf(
        "a phone repair shop" to
            "WhatsApp answers for prices and repairs, " +
            "so customers stop waiting",
        "a clothing shop" to
            "a reel and cover posts that bring people " +
            "into the shop",
        "a cafe" to
            "menu questions answered on WhatsApp, " +
            "plus a weekly reel",
        "a barber shop" to
            "booking answers on WhatsApp and before-after reels",
        "a natural products shop" to
            "product questions answered fast, " +
            "with trust-building reels",
        "a language school" to
            "course price and schedule answers " +
            "on WhatsApp, day and night",
        "a bookshop" to
            "new-arrival reels and WhatsApp answers " +
            "for book requests",
        "a gym" to
            "membership questions answered on WhatsApp " +
            "and transformation reels",
        "a bakery" to
            "daily special posts and order questions " +
            "answered on WhatsApp",
        "a car accessories shop" to
            "price answers on WhatsApp and product reels"
    )

    /** Today's lead (shop type to offer), rotates by date. */
    fun leadToday(ctx: Context): Pair<String, String> {
        val dayNum = (System.currentTimeMillis() / 86_400_000L)
            .toInt()
        return LEADS[((dayNum % LEADS.size) + LEADS.size) %
            LEADS.size]
    }

    fun leadDoneToday(ctx: Context): Boolean =
        prefs(ctx).getString("lead_done_day", "") == today()

    fun markLeadDone(ctx: Context) {
        prefs(ctx).edit().putString("lead_done_day", today())
            .apply()
    }

    fun leadLine(ctx: Context): String {
        val (shop, offer) = leadToday(ctx)
        return if (leadDoneToday(ctx)) {
            "Today lead done already, Isaac. Tomorrow a " +
                "new shop type. Proud of you for moving."
        } else {
            "Money lead today, Isaac: find $shop in " +
                "Tangier with weak Instagram or slow " +
                "WhatsApp. Offer: $offer. Founding price " +
                "from your plan, half deposit first. " +
                "Say money pitch for the exact words. " +
                "I never contact anyone — you approve " +
                "and send."
        }
    }

    fun pitchLine(ctx: Context): String {
        val (shop, offer) = leadToday(ctx)
        return "Pitch ready for $shop, Isaac. Say or " +
            "send: Salam, I help Tangier shops answer " +
            "customers faster and post reels that sell. " +
            "For you: $offer. First post free, you see " +
            "the result, then we talk price. " +
            "Short, honest, no promises you cannot keep. " +
            "Say lead done after you send it."
    }

    // ---------- people / promises / prices memory ----------

    private fun loadList(ctx: Context, key: String): JSONArray =
        try {
            JSONArray(prefs(ctx).getString(key, "[]") ?: "[]")
        } catch (_: Exception) { JSONArray() }

    private fun saveList(ctx: Context, key: String, arr: JSONArray) {
        prefs(ctx).edit().putString(key, arr.toString()).apply()
    }

    fun addPromise(ctx: Context, text: String): String {
        if (LearnedMemory.looksSecret(text)) {
            return "That sounds secret, Isaac — I never " +
                "store secrets."
        }
        val arr = loadList(ctx, "promises")
        arr.put(JSONObject().put("text", text.take(160))
            .put("at", System.currentTimeMillis())
            .put("done", false))
        val trimmed = JSONArray()
        for (i in maxOf(0, arr.length() - 50) until arr.length()) {
            trimmed.put(arr.opt(i))
        }
        saveList(ctx, "promises", trimmed)
        return "Promise saved, Isaac: $text. " +
            "I remind you in the day plan."
    }

    fun openPromises(ctx: Context): List<String> {
        val arr = loadList(ctx, "promises")
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.takeIf { !it.optBoolean("done") }
                ?.optString("text")?.takeIf { it.isNotBlank() }
        }
    }

    fun promisesLine(ctx: Context): String {
        val open = openPromises(ctx)
        return if (open.isEmpty()) {
            "No open promises saved, Isaac. Say: " +
                "remember promise, then the promise."
        } else {
            "Open promises, Isaac: " +
                open.takeLast(5).joinToString(". ") +
                ". Say promise done when you keep one."
        }
    }

    fun promiseDone(ctx: Context): String {
        val arr = loadList(ctx, "promises")
        for (i in arr.length() - 1 downTo 0) {
            val o = arr.optJSONObject(i) ?: continue
            if (!o.optBoolean("done")) {
                o.put("done", true)
                saveList(ctx, "promises", arr)
                return "Promise kept: ${o.optString("text")}. " +
                    praise(ctx, "")
            }
        }
        return "No open promise to close, Isaac."
    }

    fun addPrice(ctx: Context, item: String, price: String): String {
        if (LearnedMemory.looksSecret(item + price)) {
            return "That sounds secret, Isaac — not stored."
        }
        val arr = loadList(ctx, "prices")
        arr.put(JSONObject().put("item", item.take(80))
            .put("price", price.take(40))
            .put("at", System.currentTimeMillis()))
        val trimmed = JSONArray()
        for (i in maxOf(0, arr.length() - 100) until arr.length()) {
            trimmed.put(arr.opt(i))
        }
        saveList(ctx, "prices", trimmed)
        return "Price saved, Isaac: $item was $price. " +
            "Ask me anytime: what price was $item?"
    }

    fun askPrice(ctx: Context, item: String): String {
        val arr = loadList(ctx, "prices")
        val needle = item.lowercase()
        var best: JSONObject? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val saved = o.optString("item").lowercase()
            if (saved.contains(needle) || needle.contains(saved)) {
                best = o
            }
        }
        return if (best == null) {
            "No saved price for $item yet, Isaac. Say: " +
                "price of $item is, then the amount."
        } else {
            "${best.optString("item")} was " +
                "${best.optString("price")}, Isaac. " +
                "Check before you pay — prices move."
        }
    }

    fun pricesLine(ctx: Context): String {
        val arr = loadList(ctx, "prices")
        if (arr.length() == 0) {
            return "No prices saved yet, Isaac."
        }
        val lines = (maxOf(0, arr.length() - 5) until arr.length())
            .mapNotNull { i ->
                arr.optJSONObject(i)?.let {
                    "${it.optString("item")} " +
                        it.optString("price")
                }
            }
        return "Saved prices, Isaac: " +
            lines.joinToString(", ") + "."
    }

    fun personNote(ctx: Context, name: String, note: String): String {
        if (LearnedMemory.looksSecret(note)) {
            return "That sounds secret, Isaac — not stored."
        }
        val arr = loadList(ctx, "people_notes")
        arr.put(JSONObject().put("name", name.take(40))
            .put("note", note.take(160))
            .put("at", System.currentTimeMillis()))
        val trimmed = JSONArray()
        for (i in maxOf(0, arr.length() - 100) until arr.length()) {
            trimmed.put(arr.opt(i))
        }
        saveList(ctx, "people_notes", trimmed)
        // Also into learned memory so the brain uses it.
        LearnedMemory.add(ctx, "fact",
            "About $name: $note")
        return "Noted about $name, Isaac. I remember."
    }

    fun peopleLine(ctx: Context): String {
        val notes = loadList(ctx, "people_notes")
        val birthdays = Jarvis2.birthdaysText(ctx)
        val parts = mutableListOf<String>()
        if (notes.length() > 0) {
            val lines = (maxOf(0, notes.length() - 4)
                until notes.length()).mapNotNull { i ->
                notes.optJSONObject(i)?.let {
                    "${it.optString("name")}: " +
                        it.optString("note")
                }
            }
            parts.add("People notes: " +
                lines.joinToString(". ") + ".")
        }
        if (birthdays.isNotBlank()) {
            parts.add("Birthdays: $birthdays.")
        }
        val promises = openPromises(ctx)
        if (promises.isNotEmpty()) {
            parts.add("Open promises: " +
                promises.takeLast(3).joinToString(". ") + ".")
        }
        return if (parts.isEmpty()) {
            "No people memory yet, Isaac. Say: note " +
                "about, a name, then the thing. Or save " +
                "a birthday and a promise."
        } else {
            parts.joinToString(" ")
        }
    }

    // ---------- quiet genius: golden moments only ----------

    data class Golden(val key: String, val line: String, val score: Int)

    /**
     * Score every proactive candidate; speak only the best if
     * it clears the bar. Quiet genius ON: score >= 70, max
     * 3/day, 90-min cooldown. OFF (alive still on): >= 50,
     * max 6/day, 45-min cooldown. Same key once per day.
     * Returns null = stay silent, which is the normal case.
     */
    fun goldenMoment(ctx: Context): Golden? {
        if (!Prefs.aliveOn(ctx)) return null
        snapshot(ctx)
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        val quiet = Prefs.quietGeniusOn(ctx)
        val day = today()
        val saidToday = if (p.getString("golden_day", "") == day)
            p.getInt("golden_count", 0) else 0
        if (saidToday >= if (quiet) 3 else 6) return null
        val cooldown = if (quiet) 90 * 60_000L else 45 * 60_000L
        if (now - p.getLong("golden_at", 0L) < cooldown) return null
        val saidKeys = (p.getString("golden_keys", "") ?: "")
            .split(",").filter { it.isNotBlank() }.toSet()
        val hour = LocalAbilities.hourNow()
        val candidates = mutableListOf<Golden>()

        // Family birthday today: highest value, time-bound.
        if (Prefs.companionFamily(ctx)) {
            XsCompanion.familyUpcoming(ctx)
                .firstOrNull { "TODAY" in it }?.let {
                    candidates.add(Golden("family",
                        "Golden moment, Isaac: $it. " +
                            "A call now means a lot.", 95))
                }
        }
        // Battery about to die unplugged.
        val battery = LocalAbilities.batteryPercent(ctx)
        if (battery != null && battery <= 15 &&
            !LocalAbilities.isCharging(ctx)) {
            candidates.add(Golden("battery",
                "Isaac, battery $battery percent. Plug " +
                    "in now and we keep working.", 90))
        }
        // Tired + late: gentle, once.
        if (isTired(ctx) && (hour >= 22 || hour < 6)) {
            candidates.add(Golden("tired",
                "You seem tired, my bro. Small step or " +
                    "rest — both count. I stay quiet " +
                    "after this.", 85))
        }
        // Long scroll stretch right now.
        val stretch = XsCompanion.currentStretch(ctx)
        if (stretch != null && stretch.second >= 30) {
            candidates.add(Golden("scroll",
                "${stretch.second} minutes on " +
                    "${stretch.first}, Isaac. Swap ten " +
                    "for German, video or code and the " +
                    "streak grows.", 80))
        }
        // Open promise mentioning today.
        openPromises(ctx).firstOrNull {
            "today" in it.lowercase()
        }?.let {
            candidates.add(Golden("promise",
                "Promise for today, Isaac: $it. " +
                    "Small step now?", 78))
        }
        // Goals unfinished in the evening.
        val goals = XsCompanion.todayGoals(ctx)
        if (hour in 18..21 && goals.isNotEmpty() &&
            goals.any { !it.done }) {
            candidates.add(Golden("goals",
                "Evening, Isaac. Still open: " +
                    goals.first { !it.done }.text +
                    ". One small step finishes the day " +
                    "strong.", 75))
        }
        // Streak at risk in the evening.
        if (hour in 19..22 && swapToday(ctx) < 10 &&
            swapStreak(ctx) >= 2) {
            candidates.add(Golden("streak",
                "Streak check, Isaac: ${swapStreak(ctx)} " +
                    "days alive. Ten swap minutes " +
                    "tonight keeps it.", 72))
        }
        // Money lead untouched by afternoon.
        if (Prefs.aliveMoneyMaker(ctx) && hour in 14..19 &&
            !leadDoneToday(ctx)) {
            candidates.add(Golden("lead",
                "Money moment, Isaac: today lead is " +
                    "${leadToday(ctx).first}. Pitch is " +
                    "ready — say money pitch.", 62))
        }
        // Playful joke: low value, only when not quiet.
        if (!quiet && mood(ctx) == "playful" &&
            hour in 10..20) {
            candidates.add(Golden("joke", joke(ctx), 40))
        }

        val best = candidates
            .filter { "$day:${it.key}" !in saidKeys }
            .maxByOrNull { it.score } ?: return null
        val bar = if (quiet) 70 else 50
        if (best.score < bar) return null
        // Night silence except battery/tired golden moments.
        if ((hour >= 23 || hour < 7) &&
            best.key !in setOf("battery", "tired")) return null
        p.edit().putString("golden_day", day)
            .putInt("golden_count", saidToday + 1)
            .putLong("golden_at", now)
            .putString("golden_keys",
                (saidKeys + "$day:${best.key}")
                    .filter { it.startsWith(day) }
                    .joinToString(","))
            .apply()
        return best
    }

    /** Prompt flavour for the brain (mood + quiet genius). */
    fun promptBlock(ctx: Context): String {
        if (!Prefs.aliveOn(ctx)) return ""
        val tired = if (isTired(ctx))
            " Isaac seems tired: be gentle, shorter, " +
                "no lectures, rest is a valid plan."
        else ""
        val quiet = if (Prefs.quietGeniusOn(ctx))
            " Quiet genius: speak only when useful; " +
                "one golden line beats five average ones."
        else ""
        return "(Alive mood: ${mood(ctx)}, energy " +
            "${energy(ctx)}%. Wins today ${winsToday(ctx)}, " +
            "swap ${swapToday(ctx)} min, streak " +
            "${swapStreak(ctx)} days.$tired$quiet " +
            "Celebrate real wins briefly, joke rarely " +
            "and only when the moment is light.)"
    }

    fun settingsLine(ctx: Context): String =
        "Alive " + (if (Prefs.aliveOn(ctx)) "on" else "off") +
            ", mood ${mood(ctx)}, energy ${energy(ctx)}%. " +
            "Quiet genius " +
            (if (Prefs.quietGeniusOn(ctx))
                "on (golden moments only)" else "off") +
            ". Swap streak ${swapStreak(ctx)} days. " +
            "Lead today: ${leadToday(ctx).first}" +
            (if (leadDoneToday(ctx)) " (done)" else "") + "."
}
