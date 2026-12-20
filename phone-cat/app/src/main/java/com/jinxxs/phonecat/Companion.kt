package com.jinxxs.phonecat

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Calendar

/**
 * Unlock companion + scroll guard (Isaac 2026-12-20: "imagine
 * its yours i want him to talk while opening phone and tell me
 * what i want to do and i spend a lot of time scrolling on
 * Instagram the perfect ai like u").
 *
 * Two behaviours, both kind, never nagging:
 *  1. Unlock companion — when Isaac unlocks (USER_PRESENT) xs
 *     greets him varied by time of day, adds ONE useful thing
 *     he actually knows (reminder today, usual app now, low
 *     battery, scroll total, German, anime drop), asks "what
 *     do you want to do?" and listens. Cooldown from settings
 *     (every unlock / 30 min / 2 hours / morning only / off)
 *     so it never talks on every single unlock. Night hours
 *     stay quiet. The morning first unlock keeps the richer
 *     briefing greeting and now ends with the same question.
 *  2. Scroll guard — continuous foreground time in Instagram /
 *     TikTok / YouTube (plus Facebook/X/Snapchat/Reddit) is
 *     tracked from usage events (or the accessibility
 *     foreground package). Kind nudges at 15 / 30 / 45 minutes
 *     in one stretch (10 / 20 / 30 during a focus session),
 *     each offering a real choice: break, German drill, video
 *     idea, snooze 30 minutes, or keep scrolling. Daily totals
 *     are kept on-phone and reported by voice ("scroll
 *     report") and once in the evening when the day was heavy.
 *
 * Everything is local: no scroll data leaves the phone, no
 * content is read, only which app is in front and for how long.
 */
// NOTE: named XsCompanion, not Companion — inside any class
// with a companion object, unqualified `Companion` resolves to
// that companion object and shadows a top-level object of the
// same name (that broke OverlayService: every member unresolved).
object XsCompanion {

    sealed class Command {
        object UnlockOn : Command()
        object UnlockOff : Command()
        object ScrollGuardOn : Command()
        object ScrollGuardOff : Command()
        object ScrollStatus : Command()
        object ScrollReport : Command()
        object SnoozeScroll : Command()
        object DailyPlan : Command()
        data class SetGoals(val goals: List<String>) : Command()
        data class GoalDone(val which: Int) : Command() // 0=all
        object EveningCheck : Command()
        object NightRecap : Command()
        object LearnBeforeScrollOn : Command()
        object LearnBeforeScrollOff : Command()
        object MoneyGuardOn : Command()
        object MoneyGuardOff : Command()
        object CompanionStatus : Command()
        data class ReelSave(val idea: String) : Command()
        object ReelIdeas : Command()
        data class ReelCoach(val kind: String, val topic: String) : Command()
        data class ShopCompare(val item: String) : Command()
        object FamilyToday : Command()
        object HealthStatus : Command()
        data class SleepLog(val hours: Double) : Command()
        object StepsToday : Command()
        data class ScamCheck(val text: String) : Command()
        object SecurityStatus : Command()
    }

    /** Exact phrases only — chat about scrolling stays chat. */
    fun parse(text: String): Command? {
        Regex("^(?:my goals are|today goals are|goals are|my plan is) (.+)$")
            .find(text)?.let { m ->
                val goals = m.groupValues[1]
                    .split(Regex("\\s+(?:and|then)\\s+"))
                    .map { it.trim() }.filter { it.isNotBlank() }
                    .take(3)
                if (goals.isNotEmpty()) return Command.SetGoals(goals)
            }
        Regex("^goal (one|two|three|1|2|3) done$")
            .find(text)?.let { m ->
                val n = when (m.groupValues[1]) {
                    "one", "1" -> 1; "two", "2" -> 2; else -> 3
                }
                return Command.GoalDone(n)
            }
        Regex("^(?:save reel idea|reel idea save|save idea) (.+)$")
            .find(text)?.let {
                return Command.ReelSave(it.groupValues[1].trim())
            }
        Regex("^(?:reel hook|caption for reel|reel caption) (?:for )?(.+)$")
            .find(text)?.let {
                val kind = if (text.contains("caption"))
                    "caption" else "hook"
                return Command.ReelCoach(kind, it.groupValues[1].trim())
            }
        Regex("^(?:compare prices? (?:for|of)|shop compare) (.+)$")
            .find(text)?.let {
                return Command.ShopCompare(it.groupValues[1].trim())
            }
        Regex("^(?:i slept|slept) (\\d+(?:\\.\\d+)?) hours?$")
            .find(text)?.let {
                return Command.SleepLog(
                    it.groupValues[1].toDoubleOrNull() ?: 0.0)
            }
        Regex("^(?:is this (?:a )?scam|scam check|check this link) ?(.*)$")
            .find(text)?.let {
                return Command.ScamCheck(it.groupValues[1].trim())
            }
        return when (text) {
        "unlock greeting on", "greet me on unlock",
        "talk when i unlock", "unlock companion on" ->
            Command.UnlockOn
        "unlock greeting off", "stop greeting me",
        "do not greet me on unlock", "unlock companion off" ->
            Command.UnlockOff
        "scroll guard on", "watch my scrolling",
        "guard my scrolling" -> Command.ScrollGuardOn
        "scroll guard off", "stop watching my scrolling" ->
            Command.ScrollGuardOff
        "scroll guard status", "scroll status",
        "how long have i been scrolling",
        "how long scrolling" -> Command.ScrollStatus
        "scroll report", "my scroll time", "scrolling report",
        "how much did i scroll today" -> Command.ScrollReport
        "snooze scroll", "snooze scrolling", "snooze nudges",
        "snooze scroll guard" -> Command.SnoozeScroll
        "daily plan", "my daily plan", "my goals",
        "today plan", "my plan today" -> Command.DailyPlan
        "all goals done", "goals done" -> Command.GoalDone(0)
        "evening check", "check my day", "day check" ->
            Command.EveningCheck
        "night recap", "recap my day", "day recap" ->
            Command.NightRecap
        "learn before scroll on", "learn before scrolling on" ->
            Command.LearnBeforeScrollOn
        "learn before scroll off",
        "learn before scrolling off" ->
            Command.LearnBeforeScrollOff
        "money guard on", "shopping guard on" ->
            Command.MoneyGuardOn
        "money guard off", "shopping guard off" ->
            Command.MoneyGuardOff
        "companion status", "how is my day going" ->
            Command.CompanionStatus
        "my reel ideas", "reel ideas saved", "saved ideas" ->
            Command.ReelIdeas
        "reel coach", "coach my reel" ->
            Command.ReelCoach("coach", "")
        "family today", "birthdays today",
        "who should i call" -> Command.FamilyToday
        "health status", "my health" -> Command.HealthStatus
        "steps today", "my steps", "how many steps" ->
            Command.StepsToday
        "security status", "security check",
        "check my permissions" -> Command.SecurityStatus
        else -> null
        }
    }

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("xs_companion", Context.MODE_PRIVATE)

    // ---------- unlock companion ----------

    /** What xs can offer to DO after the greeting; yes runs it. */
    enum class Offer { NONE, USUAL_APP, BRIEFING, GERMAN, FOCUS, SCROLL_REPORT, DAY_PLAN }

    data class Greeting(val line: String, val offer: Offer)

    fun lastUnlockGreetAt(ctx: Context): Long =
        prefs(ctx).getLong("last_unlock_greet_at", 0L)

    /** Unlock message check counts as the unlock greeting
     *  for cooldown, so he is not greeted twice in a row. */
    fun markUnlockGreeted(ctx: Context) {
        prefs(ctx).edit()
            .putLong("last_unlock_greet_at",
                System.currentTimeMillis()).apply()
    }

    /**
     * Should the unlock greeting speak now? Cooldown from
     * settings; night (23:00–06:59) stays quiet so a 3am unlock
     * never gets a speech. Morning first unlock is handled by
     * the richer morning greeting before this is asked.
     */
    fun unlockDue(ctx: Context, nowMs: Long): Boolean {
        if (!Prefs.unlockCompanionOn(ctx)) return false
        val hour = Calendar.getInstance()
            .get(Calendar.HOUR_OF_DAY)
        if (hour >= 23 || hour < 7) return false
        val freqMin = Prefs.unlockGreetFreqMin(ctx)
        if (freqMin < 0) return false // morning only
        if (freqMin == 0) return true // every unlock
        return nowMs - lastUnlockGreetAt(ctx) >=
            freqMin * 60_000L
    }

    /**
     * Varied greeting + one real suggestion + the question.
     * Rotates openers so it never sounds like a recording, and
     * the suggestion comes from what xs knows: today's
     * reminders first, then the usual app for this hour, low
     * battery, a heavy scroll day, anime drop today, German,
     * or a focus session in work hours.
     */
    fun greeting(ctx: Context): Greeting {
        val p = prefs(ctx)
        val n = p.getInt("greet_count", 0)
        p.edit().putInt("greet_count", n + 1)
            .putLong("last_unlock_greet_at",
                System.currentTimeMillis()).apply()
        val hour = LocalAbilities.hourNow()
        val openers = when (hour) {
            in 7..11 -> listOf(
                "Morning, my bro Isaac.",
                "Welcome back, Isaac.",
                "Hey Isaac, good morning energy.")
            in 12..17 -> listOf(
                "Welcome back, my bro Isaac.",
                "Hey Isaac, back again.",
                "There you are, Isaac.")
            in 18..22 -> listOf(
                "Evening, my bro Isaac.",
                "Welcome back, Isaac.",
                "Hey Isaac, how was the day?")
            else -> listOf("Welcome back, Isaac.")
        }
        var opener = openers[n % openers.size]
        // Mood tone: last logged mood colours the greeting.
        if (Prefs.companionMoodTone(ctx)) {
            val mood = Jarvis2.moodWeek(ctx).lastOrNull()
                ?.lowercase() ?: ""
            opener = when {
                listOf("tired", "sad", "stressed", "bad",
                    "sick", "angry").any { it in mood } ->
                    "Hey Isaac, easy does it today."
                listOf("happy", "good", "great", "motivated",
                    "strong").any { it in mood } ->
                    "Yes Isaac, strong energy today."
                else -> opener
            }
        }
        var (suggestion, offer) = suggestion(ctx, hour)
        // Alive layer: yesterday memory once a day, mood
        // flavour, and the one-button prepared day offer
        // when nothing more urgent is on the table.
        val aliveParts = mutableListOf<String>()
        val yesterday = Alive.yesterdayGreeting(ctx)
        if (yesterday.isNotBlank()) aliveParts.add(yesterday)
        val flavour = Alive.greetingFlavour(ctx)
        if (flavour.isNotBlank()) aliveParts.add(flavour)
        if (offer == Offer.NONE && Prefs.aliveOn(ctx) &&
            hour in 7..12) {
            suggestion = "Your day is prepared — say yes " +
                "for the one-button day plan."
            offer = Offer.DAY_PLAN
        }
        if (aliveParts.isNotEmpty()) {
            suggestion = (aliveParts + suggestion)
                .filter { it.isNotBlank() }.joinToString(" ")
        }
        // Phone greeting: Instagram/WhatsApp (ARC Raiders is
        // PC-only and never offered here).
        val ask = when (n % 3) {
            0 -> "Instagram, WhatsApp, or what do you " +
                "want to do?"
            1 -> "WhatsApp, Instagram, or something else?"
            else -> "Instagram, WhatsApp, or tell me " +
                "what you need."
        }
        val line = listOf(opener, suggestion, ask)
            .filter { it.isNotBlank() }.joinToString(" ")
        return Greeting(line, offer)
    }

    private fun suggestion(
        ctx: Context, hour: Int
    ): Pair<String, Offer> {
        if (!Prefs.companionSuggestions(ctx)) return "" to Offer.NONE
        val reminders = Reminders.todayTexts(ctx)
        if (reminders.isNotEmpty()) {
            return "Today you asked me to remind you: " +
                reminders.first() + "." to Offer.NONE
        }
        val battery = LocalAbilities.batteryPercent(ctx)
        if (battery != null && battery <= 20 &&
            !LocalAbilities.isCharging(ctx)
        ) {
            return "Battery is $battery percent — " +
                "plug in soon." to Offer.NONE
        }
        val scrollMin = todayScrollMinutes(ctx)
        if (scrollMin >= 90) {
            return "You scrolled about " +
                "${scrollMin / 60} hours ${scrollMin % 60} " +
                "minutes today already. Say yes for the " +
                "full report, or give me a task instead." to
                Offer.SCROLL_REPORT
        }
        when (Calendar.getInstance().get(Calendar.DAY_OF_WEEK)) {
            Calendar.SATURDAY -> if (hour < 16) return "Black Clover drops today at 16:30." to Offer.NONE
            Calendar.FRIDAY -> if (hour < 19) return "Tokyo Revengers drops today at 19:30." to Offer.NONE
        }
        UsagePatterns.predict(ctx)?.let { pred ->
            return "You usually open ${pred.label} around " +
                "now — say yes and I open it." to Offer.USUAL_APP
        }
        if (hour in 9..17) {
            return "Want a focus session? Say yes and we " +
                "work 25 minutes, no scrolling." to Offer.FOCUS
        }
        if (hour in 18..22) {
            val (de, en) = Jarvis.germanToday()
            return "German for today: $de It means: $en " +
                "Say yes for a drill." to Offer.GERMAN
        }
        return "" to Offer.NONE
    }

    // ---------- scroll guard ----------

    /** Scroll apps: package -> spoken name. */
    val SCROLL_APPS = mapOf(
        "com.instagram.android" to "Instagram",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok",
        "com.google.android.youtube" to "YouTube",
        "com.facebook.katana" to "Facebook",
        "com.twitter.android" to "X",
        "com.snapchat.android" to "Snapchat",
        "com.reddit.frontpage" to "Reddit"
    )

    data class Nudge(
        val appLabel: String,
        val minutes: Long,
        val level: Int, // 1, 2, 3
        val focus: Boolean
    )

    fun snoozeUntil(ctx: Context): Long =
        prefs(ctx).getLong("scroll_snooze_until", 0L)

    fun snooze(ctx: Context, minutes: Long = 30) {
        prefs(ctx).edit().putLong(
            "scroll_snooze_until",
            System.currentTimeMillis() + minutes * 60_000L
        ).apply()
    }

    fun currentStretch(ctx: Context): Pair<String, Long>? {
        val pkg = prefs(ctx).getString("scroll_pkg", "") ?: ""
        val since = prefs(ctx).getLong("scroll_since", 0L)
        if (pkg.isBlank() || since <= 0L) return null
        val label = SCROLL_APPS[pkg] ?: return null
        return label to
            ((System.currentTimeMillis() - since) / 60_000L)
    }

    /**
     * One watchdog tick (called ~every 30s while screen on).
     * Tracks the continuous stretch + today's totals, returns
     * a Nudge when a threshold is crossed and not snoozed.
     * Foreground source: usage events give the true continuous
     * minutes; without usage access the accessibility package
     * + our own since-time still works.
     */
    fun tick(ctx: Context, focusActive: Boolean): Nudge? {
        val now = System.currentTimeMillis()
        val p = prefs(ctx)
        val fg = Jarvis2.foregroundApp(ctx)
        val pkg = fg?.first
            ?: UsagePatterns.currentForeground(ctx)
        val label = pkg?.let { SCROLL_APPS[it] }
        val lastTick = p.getLong("scroll_last_tick", 0L)
        val edit = p.edit().putLong("scroll_last_tick", now)
        if (pkg == null || label == null) {
            // Left the scroll app: stretch ends, levels reset.
            edit.putString("scroll_pkg", "")
                .putLong("scroll_since", 0L)
                .putInt("scroll_nudged_level", 0).apply()
            return null
        }
        // Daily total: add the slice since the last tick
        // (capped, so a killed service never invents hours).
        if (lastTick > 0L && now > lastTick) {
            val sliceMs = minOf(now - lastTick, 120_000L)
            addTodayMs(ctx, pkg, sliceMs)
        }
        val prevPkg = p.getString("scroll_pkg", "") ?: ""
        var since = p.getLong("scroll_since", 0L)
        var nudged = p.getInt("scroll_nudged_level", 0)
        if (prevPkg != pkg || since <= 0L) {
            // New stretch. Usage events know the real start
            // (app may have been open before xs restarted).
            val realMin = fg?.second ?: 0L
            since = now - realMin * 60_000L
            nudged = 0
        }
        val minutes = (now - since) / 60_000L
        val thresholds = if (focusActive)
            listOf(10L, 20L, 30L) else listOf(15L, 30L, 45L)
        val level = thresholds.count { minutes >= it }
        edit.putString("scroll_pkg", pkg)
            .putLong("scroll_since", since)
        if (level > nudged && now >= snoozeUntil(ctx) &&
            Prefs.scrollGuardOn(ctx)
        ) {
            edit.putInt("scroll_nudged_level", level).apply()
            return Nudge(label, minutes, level, focusActive)
        }
        edit.putInt("scroll_nudged_level",
            maxOf(nudged, if (now < snoozeUntil(ctx)) level else nudged)
        ).apply()
        return null
    }

    /** Escalating, kind nudge lines with a real choice. */
    fun nudgeLine(nudge: Nudge): String {
        val focusNote = if (nudge.focus)
            " Your focus session is running, Isaac." else ""
        return when (nudge.level) {
            1 -> "Isaac, ${nudge.minutes} minutes on " +
                "${nudge.appLabel}.$focusNote Quick check: " +
                "is this rest, or is it eating your day? " +
                "Say break, german, video idea, snooze, " +
                "or keep scrolling."
            2 -> "${nudge.minutes} minutes scrolling " +
                "${nudge.appLabel}, my bro.$focusNote " +
                "Future Isaac is asking for one small step: " +
                "say break for a focus session, german " +
                "for a drill, video idea, snooze, or " +
                "keep scrolling."
            else -> "${nudge.minutes} minutes on " +
                "${nudge.appLabel}, Isaac.$focusNote " +
                "That is real time. I will stop asking " +
                "after this one — say break, german, " +
                "video idea, snooze, or keep scrolling " +
                "and I leave you in peace."
        }
    }

    // ---------- daily totals + report ----------

    private fun todayKey(): String = LocalAbilities.todayKey()

    private fun addTodayMs(ctx: Context, pkg: String, ms: Long) {
        val p = prefs(ctx)
        val day = todayKey()
        val totals = try {
            JSONObject(p.getString("scroll_totals", "{}") ?: "{}")
        } catch (_: Exception) { JSONObject() }
        val today = totals.optJSONObject(day) ?: JSONObject()
        today.put(pkg, today.optLong(pkg) + ms)
        totals.put(day, today)
        // Keep only the last 7 days.
        val keys = totals.keys().asSequence().toList().sorted()
        for (old in keys.dropLast(7)) totals.remove(old)
        p.edit().putString("scroll_totals", totals.toString())
            .apply()
    }

    fun todayTotals(ctx: Context): Map<String, Long> {
        val totals = try {
            JSONObject(
                prefs(ctx).getString("scroll_totals", "{}") ?: "{}")
        } catch (_: Exception) { JSONObject() }
        val today = totals.optJSONObject(todayKey())
            ?: return emptyMap()
        val byLabel = mutableMapOf<String, Long>()
        for (pkg in today.keys()) {
            val label = SCROLL_APPS[pkg] ?: continue
            byLabel[label] = (byLabel[label] ?: 0L) +
                today.optLong(pkg) / 60_000L
        }
        return byLabel.filterValues { it > 0 }
    }

    fun todayScrollMinutes(ctx: Context): Long =
        todayTotals(ctx).values.sum()

    fun reportLine(ctx: Context): String {
        val totals = todayTotals(ctx)
        val stretch = currentStretch(ctx)
        if (totals.isEmpty()) {
            return "No scrolling tracked today yet, Isaac. " +
                "Instagram, TikTok and YouTube time counts " +
                "here while I am running."
        }
        val total = totals.values.sum()
        val parts = totals.entries
            .sortedByDescending { it.value }
            .joinToString(", ") { "${it.key} ${it.value} minutes" }
        val stretchText = if (stretch != null &&
            stretch.second >= 1
        ) " Right now: ${stretch.second} minutes straight " +
            "on ${stretch.first}." else ""
        val verdict = when {
            total >= 180 -> " That is over 3 hours, my bro. " +
                "Tomorrow we take some of it back."
            total >= 90 -> " Over an hour and a half. " +
                "One focus session balances it."
            total >= 30 -> " Not bad. Keep it under " +
                "an hour and you win the day."
            else -> " Light day, good control, Isaac."
        }
        return "Scroll report today: $total minutes total. " +
            "$parts.$stretchText$verdict"
    }

    fun statusLine(ctx: Context): String {
        val stretch = currentStretch(ctx)
        val snoozed = System.currentTimeMillis() < snoozeUntil(ctx)
        val freq = when (Prefs.unlockGreetFreqMin(ctx)) {
            0 -> "every unlock"
            30 -> "at most every 30 minutes"
            120 -> "at most every 2 hours"
            else -> "morning only"
        }
        return "Unlock greeting " +
            (if (Prefs.unlockCompanionOn(ctx))
                "on ($freq)" else "off") +
            ". Scroll guard " +
            (if (Prefs.scrollGuardOn(ctx)) "on" else "off") +
            (if (snoozed) ", snoozed" else "") +
            ". Today: ${todayScrollMinutes(ctx)} minutes " +
            "scrolling" +
            (if (stretch != null)
                ", now ${stretch.second} minutes on " +
                    stretch.first else "") + "."
    }

    /** Evening daily report due? Once, 21:00–22:30, heavy day. */
    fun eveningReportDue(ctx: Context): Boolean {
        if (!Prefs.scrollDailyReport(ctx)) return false
        val hour = LocalAbilities.hourNow()
        if (hour !in 21..22) return false
        if (prefs(ctx).getString("scroll_report_day", "") ==
            todayKey()) return false
        return todayScrollMinutes(ctx) >= 30
    }

    fun markEveningReport(ctx: Context) {
        prefs(ctx).edit()
            .putString("scroll_report_day", todayKey()).apply()
    }

    // ---------- daily plan: 3 goals, morning/evening ----------

    data class Goal(val text: String, val done: Boolean)

    fun todayGoals(ctx: Context): List<Goal> {
        val p = prefs(ctx)
        if (p.getString("goals_day", "") != todayKey()) {
            return emptyList()
        }
        val arr = try {
            org.json.JSONArray(p.getString("goals", "[]") ?: "[]")
        } catch (_: Exception) { org.json.JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                Goal(it.optString("text"), it.optBoolean("done"))
            }
        }.filter { it.text.isNotBlank() }
    }

    fun setGoals(ctx: Context, goals: List<String>) {
        val arr = org.json.JSONArray()
        goals.take(3).forEach {
            arr.put(JSONObject().put("text", it.take(80))
                .put("done", false))
        }
        prefs(ctx).edit().putString("goals_day", todayKey())
            .putString("goals", arr.toString()).apply()
    }

    /** which: 1..3 one goal, 0 = all. Returns spoken line. */
    fun markGoalDone(ctx: Context, which: Int): String {
        val goals = todayGoals(ctx)
        if (goals.isEmpty()) {
            return "No goals set today yet, Isaac. Say: " +
                "my goals are, then your three goals."
        }
        val next = goals.mapIndexed { i, g ->
            if (which == 0 || which == i + 1)
                g.copy(done = true) else g
        }
        val arr = org.json.JSONArray()
        next.forEach {
            arr.put(JSONObject().put("text", it.text)
                .put("done", it.done))
        }
        prefs(ctx).edit().putString("goals", arr.toString())
            .apply()
        val doneCount = next.count { it.done }
        return if (doneCount == next.size) {
            "All ${next.size} goals done, my bro Isaac. " +
                "Strong day."
        } else {
            "Marked done. $doneCount of ${next.size} " +
                "goals done today."
        }
    }

    fun planLine(ctx: Context): String {
        val goals = todayGoals(ctx)
        if (goals.isEmpty()) {
            return "No plan yet today, Isaac. Tell me " +
                "your 3 goals: say my goals are, then " +
                "name them."
        }
        val list = goals.mapIndexed { i, g ->
            "${i + 1}. ${g.text}" +
                if (g.done) " — done" else ""
        }.joinToString(". ")
        return "Today plan, Isaac: $list. " +
            "${goals.count { it.done }} of ${goals.size} done."
    }

    fun eveningCheckDue(ctx: Context): Boolean {
        if (!Prefs.companionDailyPlan(ctx)) return false
        val hour = LocalAbilities.hourNow()
        if (hour !in 20..22) return false
        return prefs(ctx).getString("evening_check_day", "") !=
            todayKey() && todayGoals(ctx).isNotEmpty()
    }

    fun markEveningCheck(ctx: Context) {
        prefs(ctx).edit()
            .putString("evening_check_day", todayKey()).apply()
    }

    fun eveningCheckLine(ctx: Context): String {
        val goals = todayGoals(ctx)
        val list = goals.mapIndexed { i, g ->
            "${i + 1} ${g.text}" +
                if (g.done) " done" else ""
        }.joinToString(", ")
        return "Evening check, my bro Isaac. Your goals: " +
            "$list. Which ones did you finish? Say the " +
            "numbers, all, or none. And how are you " +
            "feeling tonight?"
    }

    // ---------- learn-before-scroll + money guard ----------

    val SHOPPING_APPS = mapOf(
        "com.einnovation.temu" to "Temu",
        "com.alibaba.aliexpresshd" to "AliExpress",
        "com.amazon.mShop.android.shopping" to "Amazon",
        "com.jumia.android" to "Jumia",
        "ma.avito.android" to "Avito",
        "com.zzkko" to "SHEIN",
        "com.ebay.mobile" to "eBay"
    )

    sealed class Event {
        data class Scroll(val nudge: Nudge) : Event()
        data class LearnBite(val appLabel: String) : Event()
        data class Money(val appLabel: String) : Event()
    }

    /**
     * Foreground-transition events for learn-before-scroll and
     * shopping money guard. Called from the same watchdog tick
     * as [tick]; each has its own cooldown so opening Instagram
     * ten times never means ten lessons.
     */
    fun foregroundEvent(ctx: Context): Event? {
        val now = System.currentTimeMillis()
        val p = prefs(ctx)
        val fg = Jarvis2.foregroundApp(ctx)
        val pkg = fg?.first
            ?: UsagePatterns.currentForeground(ctx)
            ?: return null
        val prev = p.getString("companion_fg_pkg", "") ?: ""
        if (pkg == prev) return null
        p.edit().putString("companion_fg_pkg", pkg).apply()
        // Money guard: shopping app just opened.
        SHOPPING_APPS[pkg]?.let { label ->
            if (Prefs.companionMoneyGuard(ctx) &&
                now - p.getLong("money_guard_at", 0L) >
                4 * 3600_000L
            ) {
                p.edit().putLong("money_guard_at", now).apply()
                return Event.Money(label)
            }
            return null
        }
        // Learn-before-scroll: scroll app just opened.
        SCROLL_APPS[pkg]?.let { label ->
            if (!Prefs.companionLearnBeforeScroll(ctx)) {
                return null
            }
            val today = todayKey()
            val count = if (p.getString("learn_bite_day", "") ==
                today) p.getInt("learn_bite_count", 0) else 0
            if (count >= 4) return null
            if (now - p.getLong("learn_bite_at", 0L) <
                90 * 60_000L) return null
            p.edit().putLong("learn_bite_at", now)
                .putString("learn_bite_day", today)
                .putInt("learn_bite_count", count + 1).apply()
            return Event.LearnBite(label)
        }
        return null
    }

    fun moneyGuardLine(ctx: Context, appLabel: String): String {
        val (total, _) = Jarvis2.moneyWeek(ctx)
        val spent = if (total > 0) {
            "You spent ${LocalAbilities.formatNumber(total)} " +
                "dirham this week already."
        } else {
            "Your money diary is empty this week — " +
                "keep it that way if you can."
        }
        return "Money guard, Isaac: $appLabel is open. " +
            "$spent Need it, or just looking? If you buy, " +
            "say I spent, then the amount, and I log it."
    }

    // ---------- night recap + tomorrow step ----------

    fun nightRecapDue(ctx: Context): Boolean {
        if (!Prefs.companionNightRecap(ctx)) return false
        val hour = LocalAbilities.hourNow()
        if (hour !in 21..23) return false
        return prefs(ctx).getString("night_recap_day", "") !=
            todayKey()
    }

    fun markNightRecap(ctx: Context) {
        prefs(ctx).edit()
            .putString("night_recap_day", todayKey()).apply()
    }

    fun nightRecapLine(ctx: Context): String {
        val goals = todayGoals(ctx)
        val goalText = if (goals.isEmpty()) {
            "No goals were set today."
        } else {
            "Goals: ${goals.count { it.done }} of " +
                "${goals.size} done" +
                goals.filter { !it.done }.takeIf {
                    it.isNotEmpty()
                }?.let {
                    ", left: " + it.joinToString(", ") { g ->
                        g.text
                    }
                }.orEmpty() + "."
        }
        val scroll = todayScrollMinutes(ctx)
        val (spent, _) = Jarvis2.moneyWeek(ctx)
        val mood = Jarvis2.moodWeek(ctx).lastOrNull()
        val journal = Jarvis2.journalToday(ctx)
        val tomorrow = when {
            goals.any { !it.done } ->
                "Tomorrow first step: finish " +
                    goals.first { !it.done }.text + "."
            scroll >= 90 ->
                "Tomorrow first step: one focus session " +
                    "before Instagram."
            else ->
                "Tomorrow first step: set your 3 goals " +
                    "with me in the morning."
        }
        return "Night recap, my bro Isaac. $goalText " +
            "Scrolling today: $scroll minutes. " +
            "Spent this week: " +
            "${LocalAbilities.formatNumber(spent)} dirham. " +
            (if (mood != null) "Mood lately: $mood. " else "") +
            (if (journal.isNotEmpty())
                "Journal written, good. "
            else "No journal today — one sentence tomorrow. ") +
            tomorrow + " Sleep well when you go."
    }

    // ---------- reel coach ----------
    fun reelSave(ctx: Context, idea: String): Int {
        val p = prefs(ctx)
        val arr = try {
            org.json.JSONArray(p.getString("reel_ideas", "[]") ?: "[]")
        } catch (_: Exception) { org.json.JSONArray() }
        arr.put(JSONObject().put("idea", idea.take(200))
            .put("at", System.currentTimeMillis()))
        val trimmed = org.json.JSONArray()
        for (i in maxOf(0, arr.length() - 50) until arr.length()) {
            trimmed.put(arr.opt(i))
        }
        p.edit().putString("reel_ideas", trimmed.toString()).apply()
        return trimmed.length()
    }

    fun reelIdeas(ctx: Context): List<String> {
        val arr = try {
            org.json.JSONArray(
                prefs(ctx).getString("reel_ideas", "[]") ?: "[]")
        } catch (_: Exception) { org.json.JSONArray() }
        return (0 until arr.length()).mapNotNull {
            arr.optJSONObject(it)?.optString("idea")
                ?.takeIf { s -> s.isNotBlank() }
        }
    }

    fun reelCoachPrompt(kind: String, topic: String): String {
        val subject = topic.ifBlank { "his next JINX XS video" }
        return "You are xs, Isaac's reel coach for JINX XS " +
            "(Arabic animated documentaries, Fusha). Spoken " +
            "style, no markdown, short. " + when (kind) {
            "caption" -> "Write ONE caption for a reel about " +
                "$subject: first line is the hook, then one " +
                "question that makes people comment, then " +
                "5 hashtags. Arabic Fusha."
            "hook" -> "Give THREE scroll-stopping hooks for " +
                "$subject using context, lean, snapback. " +
                "Arabic Fusha, each under 12 words."
            else -> "Coach Isaac on $subject: one hook, " +
                "the first 3 seconds on screen, one caption " +
                "line, and the comment question. Arabic Fusha."
        }
    }

    // ---------- shop helper ----------
    fun shopComparePrompt(ctx: Context, item: String): String {
        val (spent, _) = Jarvis2.moneyWeek(ctx)
        return "You are xs, Isaac's shop helper in Tangier. " +
            "Spoken style, no markdown. He wants to compare " +
            "prices for $item in Morocco. He spent " +
            "${LocalAbilities.formatNumber(spent)} dirham " +
            "this week. Tell him: check Avito used first, " +
            "then Jumia, then local shops; what a fair " +
            "price range looks like if you know it, total " +
            "cost traps (delivery, warranty, accessories), " +
            "and a buy, wait or skip verdict. Never invent " +
            "an exact live price."
    }

    // ---------- family: birthdays + call reminders ----------
    /** People whose saved birthday is today / within 7 days.
     *  Dates saved as free text ("12 march", "12/03") — parse
     *  what we can, never invent. */
    fun familyUpcoming(ctx: Context): List<String> {
        val months = mapOf(
            "january" to 1, "february" to 2, "march" to 3,
            "april" to 4, "may" to 5, "june" to 6, "july" to 7,
            "august" to 8, "september" to 9, "october" to 10,
            "november" to 11, "december" to 12)
        val now = Calendar.getInstance()
        val out = mutableListOf<String>()
        for (person in Jarvis2.people(ctx)) {
            val name = person.optString("name")
            val raw = person.optString("birthday").lowercase()
            if (name.isBlank() || raw.isBlank()) continue
            var day = -1; var month = -1
            Regex("(\\d{1,2})[/-](\\d{1,2})").find(raw)?.let {
                day = it.groupValues[1].toIntOrNull() ?: -1
                month = it.groupValues[2].toIntOrNull() ?: -1
            }
            if (day < 0) {
                Regex("(\\d{1,2})").find(raw)?.let {
                    day = it.groupValues[1].toIntOrNull() ?: -1
                }
                month = months.entries.firstOrNull {
                    it.key in raw
                }?.value ?: -1
            }
            if (day !in 1..31 || month !in 1..12) continue
            val cal = Calendar.getInstance().apply {
                set(Calendar.MONTH, month - 1)
                set(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, 12)
            }
            var diff = ((cal.timeInMillis - now.timeInMillis) /
                86_400_000L).toInt()
            if (diff < -1) diff += 365
            if (diff in 0..7) {
                val gift = person.optString("gift")
                out.add(
                    name + when (diff) {
                        0 -> " birthday TODAY — call them"
                        1 -> " birthday tomorrow — call them"
                        else -> " birthday in $diff days"
                    } + if (gift.isNotBlank())
                        ", gift idea saved: $gift" else
                        ", say gift ideas for $name")
            }
        }
        return out
    }

    // ---------- health: steps / sleep / workout ----------
    fun noteSteps(ctx: Context, totalSinceBoot: Long): Long {
        val p = prefs(ctx)
        val day = todayKey()
        if (p.getString("steps_day", "") != day ||
            totalSinceBoot < p.getLong("steps_base", 0L)
        ) {
            p.edit().putString("steps_day", day)
                .putLong("steps_base", totalSinceBoot)
                .putLong("steps_today", 0L).apply()
            return 0L
        }
        val today = totalSinceBoot - p.getLong("steps_base", 0L)
        p.edit().putLong("steps_today", today).apply()
        return today
    }

    fun stepsToday(ctx: Context): Long =
        if (prefs(ctx).getString("steps_day", "") == todayKey())
            prefs(ctx).getLong("steps_today", 0L) else 0L

    fun sleepLog(ctx: Context, hours: Double) {
        prefs(ctx).edit().putString("sleep_day", todayKey())
            .putFloat("sleep_hours", hours.toFloat()).apply()
    }

    fun sleepToday(ctx: Context): Double? =
        if (prefs(ctx).getString("sleep_day", "") == todayKey())
            prefs(ctx).getFloat("sleep_hours", 0f).toDouble()
        else null

    fun healthLine(ctx: Context): String {
        val steps = stepsToday(ctx)
        val sleep = sleepToday(ctx)
        val mood = Jarvis2.moodWeek(ctx).lastOrNull()
        return "Health, Isaac: steps today about $steps" +
            (if (steps in 1..3999) " — a short walk helps"
            else if (steps >= 8000) " — strong day"
            else "") + ". " +
            (if (sleep != null)
                "Sleep logged $sleep hours. " +
                    if (sleep < 6) "Too little, rest tonight. "
                    else ""
            else "No sleep logged — say I slept, then hours. ") +
            (if (mood != null) "Mood lately: $mood. " else "") +
            "Say workout arms, legs, core or cardio " +
            "for a plan."
    }

    // ---------- security: scam + permissions ----------
    /** Heuristic scam scan of a link/message Isaac shows xs.
     *  Local only, never opens the link. */
    fun scamCheck(text: String): String {
        val t = text.lowercase()
        if (t.isBlank()) {
            return "Paste or say the link or message, Isaac, " +
                "and I check it. Never tap it first."
        }
        val flags = mutableListOf<String>()
        if (Regex("bit\\.ly|tinyurl|t\\.co/|goo\\.gl|rb\\.gy")
                .containsMatchIn(t)) flags.add("shortened link hides the real site")
        if (listOf("free money", "you won", "prize",
                "claim now", "urgent", "verify your account",
                "password", "code", "otp", "bank",
                "crypto", "investment", "double your")
                .any { it in t }) flags.add("classic scam words")
        if (Regex("https?://[^\\s]*\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}")
                .containsMatchIn(t)) flags.add("link goes to a raw number address")
        if (listOf(".xyz", ".top", ".click", ".buzz", ".loan")
                .any { it in t }) flags.add("suspicious site ending")
        if (listOf("whatsapp", "instagram", "facebook",
                "google", "paypal", "cih", "bank")
                .any { it in t } &&
            !listOf("whatsapp.com", "instagram.com",
                "facebook.com", "google.com", "paypal.com")
                .any { it in t } && "http" in t
        ) flags.add("name looks real but the site is not")
        return if (flags.isEmpty()) {
            "No clear scam signs, Isaac — but I cannot " +
                "prove a link safe. Check the site name " +
                "letter by letter, and never enter a " +
                "password or code from a message link."
        } else {
            "Warning, Isaac — scam signs: " +
                flags.joinToString(", ") +
                ". Do not tap it, do not enter any code " +
                "or password. Delete the message."
        }
    }

    fun securityLine(ctx: Context): String {
        val parts = mutableListOf<String>()
        parts.add("Security check, Isaac.")
        parts.add(
            if (XsAccessibilityService.isEnabled(ctx))
                "Phone control is on — only I should have " +
                    "that power, check no other app does."
            else "Phone control is off.")
        parts.add(
            if (XsNotificationListener.isEnabled(ctx))
                "Message alerts on — codes are masked, " +
                    "text stays on this phone."
            else "Message alerts off.")
        parts.add(
            if (Jarvis2.hasUsageAccess(ctx))
                "Usage access on for scroll guard."
            else "Usage access off — scroll guard is " +
                "limited without it.")
        parts.add(
            "Say scam check, then any link, before " +
                "tapping it.")
        return parts.joinToString(" ")
    }
}
