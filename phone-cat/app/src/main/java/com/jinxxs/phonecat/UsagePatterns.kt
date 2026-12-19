package com.jinxxs.phonecat

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * Usage-pattern learning (Isaac 2026-12-19: "watch what i m
 * doing in phone so he knows what app i normally open and open
 * it for me").
 *
 * Sources, both on-phone only:
 *  1. Accessibility window-state events (xs phone control) —
 *     foreground package changes, debounced 2.5s so dialogs /
 *     keyboards / permission sheets never count as an "open".
 *  2. Android usage-stats events (needs "usage access") — a
 *     one-time backfill of the last 7 days before live tracking
 *     started, so routines exist from day one. Never overlaps
 *     live tracking, so nothing double-counts.
 *  3. Legacy counts of apps xs himself opened (LearnedMemory),
 *     imported once.
 *
 * Learned per app: open count, opens by hour, opens by weekday,
 * session count + total foreground time (average session), and
 * A->B sequences ("after WhatsApp he usually opens Instagram").
 * Prediction needs real evidence (repeated opens at this hour /
 * weekday, or a repeated sequence) — never invented.
 *
 * Privacy: everything stays in this app's private storage,
 * never sent to Gemini or anywhere. Banking / wallet / password
 * / authenticator apps are EXCLUDED entirely — not recorded,
 * not suggested, not auto-opened. Isaac can switch watching,
 * suggestions and auto-open separately in settings, and clear
 * the whole usage memory any time.
 */
object UsagePatterns {

    enum class Command {
        USUAL_APPS, USUAL_NOW, OPEN_USUAL, CLEAR,
        WATCH_ON, WATCH_OFF, SUGGEST_ON, SUGGEST_OFF,
        AUTO_OPEN_ON, AUTO_OPEN_OFF, STATUS
    }

    data class AppStat(
        val pkg: String, val label: String, var total: Int,
        val hours: IntArray, val weekdays: IntArray,
        var sessions: Int, var totalMs: Long, var lastAt: Long
    ) {
        fun avgSessionMin(): Long =
            if (sessions > 0) totalMs / sessions / 60000 else 0
    }

    data class Prediction(
        val label: String, val pkg: String?,
        val score: Double, val reason: String
    )

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("xs_usage_patterns", Context.MODE_PRIVATE)

    // ---------- voice phrases ----------
    fun parse(text: String): Command? {
        val t = text.lowercase(Locale.US).trim()
            .replace(Regex("[.,!?]+"), " ")
            .replace(Regex("\\s+"), " ").trim()
        return when (t) {
            "my usual apps", "usual apps", "what apps do i use",
            "what apps do i normally use",
            "what apps do i normally open",
            "my most used apps", "app habits", "my app habits",
            "what do i usually open" -> Command.USUAL_APPS
            "what do i normally open now",
            "what do i usually open now",
            "what app do i open now",
            "what should i open now",
            "my usual app now", "usual app now" -> Command.USUAL_NOW
            "open my usual app", "open usual app",
            "open my normal app", "open what i normally open",
            "open the usual", "open my app" -> Command.OPEN_USUAL
            "clear usage memory", "forget my app habits",
            "clear app habits", "forget usage patterns" ->
                Command.CLEAR
            "watch my apps", "start watching my apps",
            "learn my app habits" -> Command.WATCH_ON
            "stop watching my apps", "dont watch my apps",
            "don't watch my apps" -> Command.WATCH_OFF
            "usage suggestions on", "app suggestions on" ->
                Command.SUGGEST_ON
            "usage suggestions off", "app suggestions off",
            "stop suggesting apps" -> Command.SUGGEST_OFF
            "auto open routine on", "auto open my usual app on" ->
                Command.AUTO_OPEN_ON
            "auto open routine off", "auto open my usual app off" ->
                Command.AUTO_OPEN_OFF
            "usage pattern status", "app habit status" ->
                Command.STATUS
            else -> null
        }
    }

    // ---------- exclusions ----------
    private val SENSITIVE_WORDS = listOf(
        "bank", "banking", "cih", "attijari", "bmce", "barid",
        "cashplus", "cash plus", "wallet", "paypal", "wise",
        "revolut", "1password", "bitwarden", "lastpass",
        "keepass", "authenticator", "password", "binance",
        "coinbase", "crypto wallet", "mobile money", "mtn money"
    )
    private val TRANSIENT = setOf(
        "com.android.systemui",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "android"
    )

    fun isSensitive(pkg: String, label: String): Boolean {
        val hay = (pkg + " " + label).lowercase(Locale.US)
        return SENSITIVE_WORDS.any { it in hay }
    }

    private fun isLauncher(ctx: Context, pkg: String): Boolean {
        if (pkg.contains("launcher") || pkg.contains("home")) {
            // "home" alone is too broad for e.g. com.home.app;
            // only treat known launcher shapes as home screen.
            if (pkg.contains("launcher")) return true
        }
        return try {
            val home = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
            val resolved = ctx.packageManager
                .resolveActivity(home, 0)
            resolved?.activityInfo?.packageName == pkg
        } catch (_: Exception) { false }
    }

    fun appLabel(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))
            .toString()
    } catch (_: Exception) { pkg.substringAfterLast('.') }

    private fun watching(ctx: Context): Boolean =
        Prefs.usageWatchOn(ctx) && Prefs.learningOn(ctx)

    // ---------- storage ----------
    @Synchronized
    private fun loadApps(ctx: Context): MutableMap<String, AppStat> {
        val out = mutableMapOf<String, AppStat>()
        val raw = prefs(ctx).getString("apps", "{}") ?: "{}"
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val o = root.optJSONObject(pkg) ?: continue
                val hours = IntArray(24)
                val weekdays = IntArray(8)
                val h = o.optJSONObject("h")
                if (h != null) for (i in 0..23) {
                    hours[i] = h.optInt(i.toString(), 0)
                }
                val w = o.optJSONObject("w")
                if (w != null) for (i in 1..7) {
                    weekdays[i] = w.optInt(i.toString(), 0)
                }
                out[pkg] = AppStat(
                    pkg, o.optString("label", pkg),
                    o.optInt("total", 0), hours, weekdays,
                    o.optInt("sessions", 0),
                    o.optLong("totalMs", 0L),
                    o.optLong("lastAt", 0L))
            }
        } catch (_: Exception) { /* corrupt: start clean */ }
        return out
    }

    @Synchronized
    private fun saveApps(ctx: Context, apps: Map<String, AppStat>) {
        val root = JSONObject()
        for ((pkg, s) in apps) {
            val h = JSONObject()
            for (i in 0..23) if (s.hours[i] > 0) {
                h.put(i.toString(), s.hours[i])
            }
            val w = JSONObject()
            for (i in 1..7) if (s.weekdays[i] > 0) {
                w.put(i.toString(), s.weekdays[i])
            }
            root.put(pkg, JSONObject().apply {
                put("label", s.label); put("total", s.total)
                put("h", h); put("w", w)
                put("sessions", s.sessions)
                put("totalMs", s.totalMs); put("lastAt", s.lastAt)
            })
        }
        prefs(ctx).edit().putString("apps", root.toString()).apply()
    }

    @Synchronized
    private fun loadSeq(ctx: Context): MutableMap<String, Int> {
        val out = mutableMapOf<String, Int>()
        try {
            val root = JSONObject(
                prefs(ctx).getString("seq", "{}") ?: "{}")
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = root.optInt(k, 0)
            }
        } catch (_: Exception) { }
        return out
    }

    @Synchronized
    private fun saveSeq(ctx: Context, seq: Map<String, Int>) {
        // Keep the strongest 300 sequences only.
        val top = seq.entries.sortedByDescending { it.value }
            .take(300)
        val root = JSONObject()
        for ((k, v) in top) root.put(k, v)
        prefs(ctx).edit().putString("seq", root.toString()).apply()
    }

    // ---------- recording ----------
    // In-memory debounce: a package must stay foreground 2.5s
    // before it counts as an open (dialogs/keyboards excluded).
    @Volatile private var pendingPkg: String = ""
    @Volatile private var pendingAt: Long = 0L

    /** Accessibility window-state event: [pkg] came forward. */
    fun onForegroundSeen(ctx: Context, pkg: String?) {
        if (pkg.isNullOrBlank() || !watching(ctx)) return
        if (pkg == ctx.packageName || pkg in TRANSIENT) return
        if (pkg.contains("inputmethod") ||
            pkg.contains("keyboard")) return
        val current = prefs(ctx).getString("current_pkg", "") ?: ""
        if (pkg == current) { pendingPkg = ""; return }
        if (pkg != pendingPkg) {
            pendingPkg = pkg
            pendingAt = System.currentTimeMillis()
        }
        confirmPending(ctx)
    }

    /** Commit the pending foreground app once it has been
     *  stable 2.5s. Called on accessibility events + watchdog. */
    @Synchronized
    fun confirmPending(ctx: Context) {
        val pkg = pendingPkg
        if (pkg.isEmpty() || !watching(ctx)) return
        val now = System.currentTimeMillis()
        if (now - pendingAt < 2500) return
        pendingPkg = ""
        transitionTo(ctx, pkg, pendingAt)
    }

    /** Screen off: close the current session, forget foreground. */
    @Synchronized
    fun onScreenOff(ctx: Context) {
        pendingPkg = ""
        closeSession(ctx, System.currentTimeMillis())
        prefs(ctx).edit()
            .putString("current_pkg", "")
            .putLong("current_since", 0L).apply()
    }

    @Synchronized
    private fun closeSession(ctx: Context, at: Long) {
        val p = prefs(ctx)
        val current = p.getString("current_pkg", "") ?: ""
        val since = p.getLong("current_since", 0L)
        if (current.isEmpty() || since <= 0) return
        val dur = at - since
        if (dur in 5000..(4 * 3600_000L)) {
            val apps = loadApps(ctx)
            apps[current]?.let { s ->
                s.sessions += 1
                s.totalMs += dur
                saveApps(ctx, apps)
            }
        }
    }

    @Synchronized
    private fun transitionTo(ctx: Context, pkg: String, at: Long) {
        val p = prefs(ctx)
        if (p.getLong("live_since", 0L) == 0L) {
            p.edit().putLong("live_since", at).apply()
        }
        val prev = p.getString("current_pkg", "") ?: ""
        val prevAt = p.getLong("current_since", 0L)
        if (pkg == prev) return
        closeSession(ctx, at)
        val label = appLabel(ctx, pkg)
        val excluded = isSensitive(pkg, label) ||
            isLauncher(ctx, pkg)
        if (!excluded) {
            recordOpen(ctx, pkg, label, at)
            // A->B sequence: previous real app within 10 min.
            val lastReal = p.getString("last_real_pkg", "") ?: ""
            val lastRealAt = p.getLong("last_real_at", 0L)
            if (lastReal.isNotEmpty() && lastReal != pkg &&
                at - lastRealAt in 0..600_000L
            ) {
                val seq = loadSeq(ctx)
                val key = "$lastReal>$pkg"
                seq[key] = (seq[key] ?: 0) + 1
                saveSeq(ctx, seq)
            }
            p.edit()
                .putString("last_real_pkg", pkg)
                .putLong("last_real_at", at).apply()
        }
        // Even excluded apps become "current" (so their session
        // is never attributed to the previous app), but nothing
        // about them is stored in apps/sequences.
        p.edit()
            .putString("current_pkg", pkg)
            .putLong("current_since", at)
            .putLong("last_transition_at", at).apply()
        if (prev.isEmpty() && prevAt == 0L) { /* first ever */ }
    }

    @Synchronized
    private fun recordOpen(
        ctx: Context, pkg: String, label: String, at: Long
    ) {
        val apps = loadApps(ctx)
        val s = apps.getOrPut(pkg) {
            AppStat(pkg, label, 0, IntArray(24), IntArray(8),
                0, 0L, 0L)
        }
        val cal = Calendar.getInstance().apply {
            timeInMillis = at
        }
        s.total += 1
        s.hours[cal.get(Calendar.HOUR_OF_DAY)] += 1
        s.weekdays[cal.get(Calendar.DAY_OF_WEEK)] += 1
        s.lastAt = maxOf(s.lastAt, at)
        saveApps(ctx, apps)
    }

    // ---------- one-time imports ----------
    /** Import legacy "apps xs opened" counts once. */
    @Synchronized
    fun importLegacy(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("legacy_imported", false)) return
        p.edit().putBoolean("legacy_imported", true).apply()
        val legacy = LearnedMemory.legacyUsage(ctx)
        if (legacy.isEmpty()) return
        val apps = loadApps(ctx)
        for ((label, hours) in legacy) {
            if (isSensitive("", label)) continue
            val pkg = "legacy:" + label.lowercase(Locale.US)
            val s = apps.getOrPut(pkg) {
                AppStat(pkg, label, 0, IntArray(24), IntArray(8),
                    0, 0L, 0L)
            }
            for ((hour, count) in hours) {
                if (hour in 0..23) s.hours[hour] += count
                s.total += count
            }
            if (s.total == 0) {
                // Total-only legacy entry (no hour keys).
                s.total = hours[-1] ?: 0
            }
        }
        saveApps(ctx, apps)
    }

    /**
     * One-time usage-stats backfill: last 7 days of foreground
     * events BEFORE live tracking began (or before now if live
     * tracking never ran). Needs usage access; without it this
     * quietly does nothing and live tracking still learns.
     */
    @Synchronized
    fun importUsageStats(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("stats_imported", false)) return
        if (!Jarvis2.hasUsageAccess(ctx)) return
        p.edit().putBoolean("stats_imported", true).apply()
        try {
            val now = System.currentTimeMillis()
            val liveSince = p.getLong("live_since", 0L)
            val end = if (liveSince > 0) liveSince else now
            val start = end - 7 * 24 * 3600_000L
            if (end <= start) return
            val usm = ctx.getSystemService(
                Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val events = usm.queryEvents(start, end)
            val event = UsageEvents.Event()
            var prevPkg = ""
            var prevAt = 0L
            var lastReal = ""
            var lastRealAt = 0L
            val apps = loadApps(ctx)
            val seq = loadSeq(ctx)
            fun closePrev(at: Long) {
                if (prevPkg.isEmpty() || prevAt <= 0) return
                val dur = at - prevAt
                if (dur in 5000..(4 * 3600_000L)) {
                    apps[prevPkg]?.let { s ->
                        s.sessions += 1; s.totalMs += dur
                    }
                }
            }
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType !=
                    UsageEvents.Event.MOVE_TO_FOREGROUND &&
                    event.eventType !=
                    UsageEvents.Event.ACTIVITY_RESUMED
                ) continue
                val pkg = event.packageName ?: continue
                if (pkg == ctx.packageName || pkg in TRANSIENT ||
                    pkg.contains("inputmethod") ||
                    pkg.contains("keyboard")) continue
                if (pkg == prevPkg) continue
                closePrev(event.timeStamp)
                val label = appLabel(ctx, pkg)
                if (!isSensitive(pkg, label) &&
                    !isLauncher(ctx, pkg)
                ) {
                    val s = apps.getOrPut(pkg) {
                        AppStat(pkg, label, 0, IntArray(24),
                            IntArray(8), 0, 0L, 0L)
                    }
                    val cal = Calendar.getInstance().apply {
                        timeInMillis = event.timeStamp
                    }
                    s.total += 1
                    s.hours[cal.get(Calendar.HOUR_OF_DAY)] += 1
                    s.weekdays[cal.get(Calendar.DAY_OF_WEEK)] += 1
                    s.lastAt = maxOf(s.lastAt, event.timeStamp)
                    if (lastReal.isNotEmpty() &&
                        lastReal != pkg &&
                        event.timeStamp - lastRealAt in
                        0..600_000L
                    ) {
                        val key = "$lastReal>$pkg"
                        seq[key] = (seq[key] ?: 0) + 1
                    }
                    lastReal = pkg
                    lastRealAt = event.timeStamp
                }
                prevPkg = pkg
                prevAt = event.timeStamp
            }
            closePrev(end)
            saveApps(ctx, apps)
            saveSeq(ctx, seq)
        } catch (_: Exception) { /* backfill is best-effort */ }
    }

    /** Run both imports (cheap no-ops after the first time). */
    fun ensureImports(ctx: Context) {
        importLegacy(ctx)
        importUsageStats(ctx)
    }

    // ---------- queries ----------
    /** Apps merged by label (legacy + real package = one). */
    @Synchronized
    fun mergedApps(ctx: Context): List<AppStat> {
        ensureImports(ctx)
        val byLabel = mutableMapOf<String, AppStat>()
        for (s in loadApps(ctx).values) {
            if (isSensitive(s.pkg, s.label)) continue
            val key = s.label.lowercase(Locale.US)
            val m = byLabel.getOrPut(key) {
                AppStat(s.pkg, s.label, 0, IntArray(24),
                    IntArray(8), 0, 0L, 0L)
            }
            // m.hours/weekdays are fresh arrays (never s's),
            // so adding s below cannot double-count.
            if (m.pkg.startsWith("legacy:") &&
                !s.pkg.startsWith("legacy:")
            ) {
                // Prefer the real package for launching.
                val merged = AppStat(s.pkg, m.label, m.total,
                    m.hours, m.weekdays, m.sessions, m.totalMs,
                    m.lastAt)
                byLabel[key] = merged
            }
            val t = byLabel[key]!!
            t.total += s.total
            for (i in 0..23) t.hours[i] += s.hours[i]
            for (i in 1..7) t.weekdays[i] += s.weekdays[i]
            t.sessions += s.sessions
            t.totalMs += s.totalMs
            t.lastAt = maxOf(t.lastAt, s.lastAt)
        }
        return byLabel.values.filter { it.total > 0 }
    }

    fun usualApps(ctx: Context, max: Int = 5): List<AppStat> =
        mergedApps(ctx)
            .sortedByDescending {
                it.total + it.totalMs / 3600_000L
            }
            .take(max)

    fun currentForeground(ctx: Context): String? {
        XsAccessibilityService.instance?.foregroundPackage()
            ?.let { return it }
        return Jarvis2.foregroundApp(ctx)?.first
    }

    fun isHomeOrSelf(ctx: Context, pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return true
        return pkg == ctx.packageName || isLauncher(ctx, pkg) ||
            pkg in TRANSIENT
    }

    /**
     * Predict the app Isaac most likely wants now, or null when
     * evidence is too thin. Score = this-hour opens (strong) +
     * neighbouring hours + this-weekday opens + sequence from
     * the app he is in now + overall habit. Needs a real signal:
     * 3+ opens this hour, a 3+ sequence, or 2+ this hour with
     * 5+ total.
     */
    @Synchronized
    fun predict(ctx: Context): Prediction? {
        val apps = mergedApps(ctx)
        if (apps.isEmpty()) return null
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val weekday = cal.get(Calendar.DAY_OF_WEEK)
        val current = currentForeground(ctx)
        val seq = loadSeq(ctx)
        var best: Prediction? = null
        for (s in apps) {
            if (s.pkg == current) continue
            if (current != null &&
                s.label.equals(
                    appLabel(ctx, current), ignoreCase = true)
            ) continue
            val thisHour = s.hours[hour]
            val nearHour = s.hours[(hour + 23) % 24] +
                s.hours[(hour + 1) % 24]
            val thisWeekday = s.weekdays[weekday]
            var seqCount = 0
            if (!current.isNullOrBlank()) {
                seqCount = seq["$current>${s.pkg}"] ?: 0
            }
            val strong = thisHour >= 3 || seqCount >= 3 ||
                (thisHour >= 2 && s.total >= 5) ||
                (seqCount >= 2 && thisHour >= 1)
            if (!strong) continue
            val score = thisHour * 3.0 + nearHour * 1.0 +
                thisWeekday * 0.5 + seqCount * 2.5 +
                minOf(s.total, 50) * 0.1
            val reason = when {
                seqCount >= 3 ->
                    "after ${appLabel(ctx, current ?: "")} " +
                        "you usually open it"
                thisHour >= 3 ->
                    "you opened it $thisHour times " +
                        "around this hour"
                else -> "it is one of your regular apps now"
            }
            if (best == null || score > best.score) {
                best = Prediction(
                    s.label,
                    s.pkg.takeUnless { it.startsWith("legacy:") },
                    score, reason)
            }
        }
        return best
    }

    /** Top A->B habit as a spoken line, or null. */
    fun topSequenceLine(ctx: Context): String? {
        val seq = loadSeq(ctx)
        val top = seq.entries.maxByOrNull { it.value }
            ?: return null
        if (top.value < 3) return null
        val parts = top.key.split(">")
        if (parts.size != 2) return null
        return "After ${appLabel(ctx, parts[0])} you usually " +
            "open ${appLabel(ctx, parts[1])}."
    }

    fun usualAppsLine(ctx: Context): String {
        val apps = usualApps(ctx)
        if (apps.isEmpty()) {
            return "I am still learning your apps, Isaac. " +
                "Use your phone normally with phone control " +
                "on — or allow usage access in settings — " +
                "and in a day or two I will know your " +
                "usual apps. Banking and password apps are " +
                "never watched."
        }
        val list = apps.joinToString(", ") { s ->
            val avg = s.avgSessionMin()
            "${s.label} ${s.total} opens" +
                if (avg > 0) ", about $avg minutes a time"
                else ""
        }
        val seqLine = topSequenceLine(ctx)
        return "Your usual apps: $list." +
            if (seqLine != null) " $seqLine" else ""
    }

    fun statusLine(ctx: Context): String {
        val apps = mergedApps(ctx)
        val totalOpens = apps.sumOf { it.total }
        val control = XsAccessibilityService.isEnabled(ctx)
        val usage = Jarvis2.hasUsageAccess(ctx)
        return "Watching " +
            (if (Prefs.usageWatchOn(ctx)) "on" else "off") +
            ", suggestions " +
            (if (Prefs.usageSuggestOn(ctx)) "on" else "off") +
            (if (Prefs.usageSuggestSpeak(ctx)) " (spoken)"
             else " (caption only)") +
            ", auto-open " +
            (if (Prefs.usageAutoOpen(ctx)) "ON" else "off") +
            ". Learned ${apps.size} apps, $totalOpens opens. " +
            "Phone control " +
            (if (control) "on" else "OFF") +
            ", usage access " +
            (if (usage) "granted" else "not granted") +
            ". Banking/password apps excluded, all local."
    }

    @Synchronized
    fun clear(ctx: Context) {
        pendingPkg = ""
        prefs(ctx).edit().clear()
            // Imports stay marked done so cleared data does
            // not silently come back from legacy/stats.
            .putBoolean("legacy_imported", true)
            .putBoolean("stats_imported", true)
            .apply()
        LearnedMemory.clearUsage(ctx)
    }

    // ---------- proactive slot guard ----------
    /** True once per app per hour-slot per day (max 3/day). */
    @Synchronized
    fun claimSuggestionSlot(ctx: Context, label: String): Boolean {
        val cal = Calendar.getInstance()
        val day = "${cal.get(Calendar.YEAR)}-" +
            "${cal.get(Calendar.DAY_OF_YEAR)}"
        val p = prefs(ctx)
        if (p.getString("suggest_day", "") != day) {
            p.edit().putString("suggest_day", day)
                .putInt("suggest_count", 0)
                .putString("suggest_keys", "").apply()
        }
        if (p.getInt("suggest_count", 0) >= 3) return false
        val key = "$day:${cal.get(Calendar.HOUR_OF_DAY)}:" +
            label.lowercase(Locale.US)
        val keys = (p.getString("suggest_keys", "") ?: "")
            .split("|").filter { it.isNotBlank() }
        if (key in keys) return false
        p.edit()
            .putInt("suggest_count",
                p.getInt("suggest_count", 0) + 1)
            .putString("suggest_keys",
                (keys + key).joinToString("|"))
            .apply()
        return true
    }
}
