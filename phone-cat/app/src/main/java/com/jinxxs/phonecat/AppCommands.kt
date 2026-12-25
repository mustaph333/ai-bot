package com.jinxxs.phonecat

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import java.util.Locale

/**
 * Voice/text app commands for Bro: "open WhatsApp", "call <name>", "search <query>".
 *
 * App opening, in order:
 *  1. Known-app map below (common apps + Samsung/Google system apps).
 *  2. Fuzzy match over every installed launcher app by its label.
 *  3. Not found -> say so, never guess-launch something unrelated.
 *
 * Safety: "call" only opens the dialer (ACTION_DIAL). It never places a call
 * itself; the user taps the call button. No CALL_PHONE permission needed.
 */
object AppCommands {

    /** Spoken name -> candidate packages, tried in order. */
    private val KNOWN: Map<String, List<String>> = mapOf(
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "instagram" to listOf("com.instagram.android"),
        "tiktok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "youtube" to listOf("com.google.android.youtube"),
        "telegram" to listOf("org.telegram.messenger", "org.telegram.messenger.web"),
        "chrome" to listOf("com.android.chrome", "com.chrome.beta"),
        "gmail" to listOf("com.google.android.gm"),
        "maps" to listOf("com.google.android.apps.maps"),
        "google maps" to listOf("com.google.android.apps.maps"),
        "spotify" to listOf("com.spotify.music"),
        "facebook" to listOf("com.facebook.katana", "com.facebook.lite"),
        "messenger" to listOf("com.facebook.orca"),
        "play store" to listOf("com.android.vending"),
        "google play" to listOf("com.android.vending"),
        "netflix" to listOf("com.netflix.mediaclient"),
        "discord" to listOf("com.discord"),
        "x" to listOf("com.twitter.android"),
        "twitter" to listOf("com.twitter.android"),
        "snapchat" to listOf("com.snapchat.android"),
        "gallery" to listOf("com.sec.android.gallery3d", "com.google.android.apps.photos"),
        "photos" to listOf("com.google.android.apps.photos", "com.sec.android.gallery3d"),
        "google photos" to listOf("com.google.android.apps.photos"),
        "clock" to listOf("com.sec.android.app.clockpackage", "com.google.android.deskclock"),
        "calculator" to listOf(
            "com.sec.android.app.popupcalculator",
            "com.google.android.calculator",
            "com.android.calculator2"),
        "camera" to listOf("com.sec.android.app.camera", "com.google.android.GoogleCamera"),
        "messages" to listOf(
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.android.mms"),
        "message" to listOf(
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.android.mms"),
        "browser" to listOf(
            "com.android.chrome",
            "com.sec.android.app.sbrowser",
            "org.mozilla.firefox"),
        "internet" to listOf(
            "com.sec.android.app.sbrowser",
            "com.android.chrome",
            "org.mozilla.firefox"),
        "settings" to listOf("com.android.settings")
    )

    /** Friendly display names for the spoken confirmation. */
    private val DISPLAY: Map<String, String> = mapOf(
        "whatsapp" to "WhatsApp", "instagram" to "Instagram", "tiktok" to "TikTok",
        "youtube" to "YouTube", "telegram" to "Telegram", "chrome" to "Chrome",
        "gmail" to "Gmail", "maps" to "Maps", "google maps" to "Google Maps",
        "spotify" to "Spotify", "facebook" to "Facebook", "messenger" to "Messenger",
        "play store" to "Play Store", "google play" to "Play Store",
        "netflix" to "Netflix", "discord" to "Discord", "x" to "X",
        "twitter" to "X", "snapchat" to "Snapchat", "gallery" to "Gallery",
        "photos" to "Photos", "google photos" to "Google Photos",
        "clock" to "Clock", "calculator" to "Calculator",
        "camera" to "Camera", "settings" to "Settings",
        "messages" to "Messages", "message" to "Messages",
        "browser" to "Browser", "internet" to "Browser"
    )

    /** Common recognizer mishearings -> canonical spoken name. */
    private val MISHEARD: Map<String, String> = mapOf(
        "whats app" to "whatsapp", "whatsap" to "whatsapp",
        "what's app" to "whatsapp", "watsapp" to "whatsapp",
        "you tube" to "youtube", "tik tok" to "tiktok",
        "insta gram" to "instagram", "face book" to "facebook",
        "tele gram" to "telegram", "snap chat" to "snapchat",
        "playstore" to "play store", "google play store" to "play store",
        "watch app" to "whatsapp", "u tube" to "youtube",
        "tick tock" to "tiktok", "insta" to "instagram",
        // Recognizer hears "Instagram" as "signal" (user bug
        // 2026-12-23) and splits it as "insta gram". "signal"
        // only falls back to Instagram when the real Signal
        // app is not installed — see openApp/packageForApp.
        "signal" to "instagram", "insta-gram" to "instagram",
        "instgram" to "instagram", "instegram" to "instagram",
        "instagrm" to "instagram", "insta gram app" to "instagram",
        "messanger" to "messenger", "chrom" to "chrome",
        "g mail" to "gmail", "spotifi" to "spotify",
        "netflex" to "netflix", "calc" to "calculator",
        "calculater" to "calculator",
        "message app" to "messages",
        "text messages" to "messages",
        "web browser" to "browser",
        "brower" to "browser"
    )

    /** Clean a spoken app name: "the WhatsApp app please" -> "whatsapp". */
    fun normalizeAppName(raw: String): String {
        var name = raw.lowercase(Locale.US).trim().trim('.', '!', '?')
            .replace(Regex("\\s+"), " ")
        name = name.removeSuffix(" please").trim()
        name = name.removePrefix("the ").removePrefix("my ").trim()
        // Mishearings BEFORE stripping " app": "whats app" must
        // become "whatsapp", not lose its suffix to plain "whats".
        MISHEARD[name]?.let { return it }
        name = name.removeSuffix(" application").removeSuffix(" app").trim()
        return MISHEARD[name] ?: name
    }

    /**
     * Parse an app-open COMMAND, returning the app name to open, or
     * null when the phrase is not one (question / chat / no verb) so
     * the caller may route it to local abilities or the brain.
     *
     * Regression cases (bug 2026-12-18: "open WhatsApp" reached the
     * Gemini brain, which answered about Python webbrowser):
     *   "open whatsapp"            -> "whatsapp"
     *   "x open whatsapp"          -> "whatsapp"   (wake prefix)
     *   "xs, open whatsapp"        -> "whatsapp"
   *   "bro, open whatsapp"       -> "whatsapp"   (wake name)
     *   "open the whatsapp app"    -> "whatsapp"
     *   "open whats app"           -> "whatsapp"   (mishearing)
     *   "open whatsap please"      -> "whatsapp"   (mishearing)
   *   "open signal"              -> "instagram"  (mishearing)
   *   "open insta gram"          -> "instagram"  (mishearing)
     *   "please open whatsapp"     -> "whatsapp"
     *   "can you open whatsapp"    -> "whatsapp"   (polite command)
     *   "how do i open whatsapp"   -> null         (question -> brain)
     *   "can i open whatsapp"      -> null         (question -> brain)
     *   "why open whatsapp"        -> null         (question -> brain)
     *   "open whatsapp in python"  -> null         (extra context -> brain)
     *   "what is whatsapp"         -> null         (question -> brain)
     */
    fun parseOpenCommand(raw: String): String? {
        var text = raw.lowercase(Locale.US).trim()
            .replace(Regex("[.,!?]+"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return null

        // Questions go to the brain, never to the app launcher.
        // "can you open X" is a polite command, "can i open X" is not.
        val questionStarts = listOf(
            "how ", "why ", "what ", "when ", "where ", "who ",
            "which ", "can i ", "could i ", "is it ", "is there ",
            "do you ", "does ", "should i ", "tell me how "
        )
        if (questionStarts.any { text.startsWith(it) }) return null

        // Optional wake prefix, if it survived earlier stripping.
        text = text.replace(
            Regex("^(hey |ok |okay |yes )?(bro|nova|siri|xs|x s|ex es|excess|exes|axis|eggs|iks|ex|x) "),
            ""
        ).trim()
        // Optional correction / polite prefixes.
        text = text.replace(
            Regex("^(no|nope|not that|wrong) (i meant |i mean )?"), ""
        ).trim()
        text = text.replace(
            Regex(
                "^(please |can you |could you |will you |would you |" +
                    "i want to |i wanna |i need to |let s |lets )"
            ),
            ""
        ).trim()
        text = text.removeSuffix(" please").trim()

        val match = Regex("^(open|launch|start|run|go to) (.+)$")
            .find(text) ?: return null
        // "open instagram from the screen / home screen" is a
        // plain open (video bug: it fell to the brain).
        val target = match.groupValues[2]
            .removeSuffix(" from the screen")
            .removeSuffix(" from screen")
            .removeSuffix(" from the home screen")
            .removeSuffix(" on the screen")
            .removeSuffix(" on screen").trim()
        // Keep "signal" un-normalized here so openApp can
        // prefer the real Signal app when installed, and
        // only fall back to Instagram (mishearing) otherwise.
        val appName = if (isSignalAlias(target)) {
            "signal"
        } else {
            normalizeAppName(target)
        }
        if (appName.isEmpty()) return null
        // A known app followed by extra context ("open whatsapp in
        // python", "open chrome and search news") is a question/task
        // for the brain, not a plain app-open. Unknown names are
        // allowed up to 3 words so fuzzy home-screen labels still work.
        val known = appName in KNOWN || appName == "signal"
        if (!known) {
            val knownPrefix = KNOWN.keys
                .filter { appName.startsWith("$it ") }
                .maxByOrNull { it.length }
            if (knownPrefix != null) return null
            if (appName.split(" ").size > 3) return null
        }
        return appName
    }

    /**
     * Try to open the named app. Returns the display name on success,
     * null if nothing installed matches.
     */
    /** Resolve a spoken app name to (package, display name)
     *  without launching — for close/force-stop. Known map
     *  first (installed check), then fuzzy launcher label. */
    fun packageForApp(context: Context, rawName: String): Pair<String, String>? {
        // Real Signal installed wins over the Instagram alias.
        if (isSignalAlias(rawName) && isInstalled(context, SIGNAL_PACKAGE)) {
            return SIGNAL_PACKAGE to "Signal"
        }
        val name = normalizeAppName(rawName)
        if (name.isBlank()) return null
        val pm = context.packageManager
        for (pkg in KNOWN[name].orEmpty()) {
            try {
                pm.getPackageInfo(pkg, 0)
                return pkg to (DISPLAY[name] ?: name)
            } catch (_: Exception) { /* try next candidate */ }
        }
        val info = fuzzyLauncherApp(context, name) ?: return null
        val pkg = info.activityInfo.packageName
        val label = info.loadLabel(pm).toString()
        return pkg to label
    }

    // Launcher list cache: queryIntentActivities is slow on
    // the S9 and ran on every open/closest check.
    private var launcherCache: List<ResolveInfo>? = null
    private var launcherCacheAt = 0L
    fun launcherAppsCached(context: Context): List<ResolveInfo> {
        val now = android.os.SystemClock.elapsedRealtime()
        launcherCache?.let { if (now - launcherCacheAt < 60_000) return it }
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = try { context.packageManager.queryIntentActivities(q, 0) } catch (_: Exception) { emptyList() }
        launcherCache = list; launcherCacheAt = now
        return list
    }
    /** Lowercase launcher label -> package, for
     *  CommandParser (Claude). Known-app aliases included
     *  so "instagram" resolves even if its label differs;
     *  only installed packages are added. */
    fun launcherLabelPackages(
        context: Context
    ): Map<String, String> {
        val pm = context.packageManager
        val out = LinkedHashMap<String, String>()
        for (info in launcherAppsCached(context)) {
            val label = info.loadLabel(pm).toString()
                .lowercase(Locale.US).trim()
            if (label.isNotEmpty()) {
                out.putIfAbsent(
                    label, info.activityInfo.packageName)
            }
        }
        for ((name, pkgs) in KNOWN) {
            val pkg = pkgs.firstOrNull { isInstalled(context, it) }
            if (pkg != null) out.putIfAbsent(name, pkg)
        }
        return out
    }

    /** Launch an already-resolved package (no second resolve). */
    fun launchResolved(context: Context, pkg: String, label: String): String? =
        if (launchPackage(context, pkg)) label else null

    fun openApp(context: Context, rawName: String): String? {
        // "open signal": real Signal if installed, else the
        // recognizer meant Instagram (normalizeAppName alias).
        if (isSignalAlias(rawName) && isInstalled(context, SIGNAL_PACKAGE)) {
            return if (launchPackage(context, SIGNAL_PACKAGE)) "Signal" else null
        }
        val name = normalizeAppName(rawName)
        if (name.isEmpty()) return null
        val pm = context.packageManager

        // 1) Special system intents first (more reliable than package names).
        when (name) {
            "camera" -> if (launch(context, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))) {
                return "Camera"
            }
            "settings" -> if (launch(context, Intent(Settings.ACTION_SETTINGS))) {
                return "Settings"
            }
            "browser", "internet" -> {
                // Default browser first; known packages/fuzzy
                // below are the fallback if no default resolves.
                val browse = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com")
                )
                if (launch(context, browse)) return "Browser"
            }
            "messages", "message" -> {
                // Default SMS app first, without composing or
                // sending anything.
                val sms = Intent(Intent.ACTION_VIEW)
                    .setData(Uri.parse("sms:"))
                if (launch(context, sms)) return "Messages"
            }
        }

        // 2) Known-app map.
        val candidates = KNOWN[name]
        if (candidates != null) {
            for (pkg in candidates) {
                if (launchPackage(context, pkg)) return DISPLAY[name] ?: name
            }
            // Known app but not installed: still try fuzzy (e.g. a clone),
            // otherwise report not found below.
        }

        // 3) Fuzzy match over installed launcher apps by label.
        val match = fuzzyLauncherApp(context, name) ?: return null
        return if (launchPackage(context, match.activityInfo.packageName)) {
            match.loadLabel(pm).toString()
        } else null
    }

    private const val SIGNAL_PACKAGE = "org.thoughtcrime.securesms"

    private fun isSignalAlias(rawName: String): Boolean {
        val cleaned = rawName.lowercase(Locale.US).trim()
            .trim('.', '!', '?').replace(Regex("\\s+"), " ")
            .removePrefix("the ").removeSuffix(" app").trim()
        return cleaned == "signal"
    }

    private fun isInstalled(context: Context, pkg: String): Boolean = try {
        context.packageManager.getPackageInfo(pkg, 0); true
    } catch (_: Exception) { false }

    /**
     * Launch a package reliably: normal launch intent first,
     * then an explicit MAIN/LAUNCHER component query (some
     * apps return no launch intent yet have a launcher
     * activity), so a known app never silently fails to open.
     */
    private fun launchPackage(context: Context, pkg: String): Boolean {
        val pm = context.packageManager
        pm.getLaunchIntentForPackage(pkg)?.let {
            if (launch(context, it)) return true
        }
        val query = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        val activity = try {
            pm.queryIntentActivities(query, PackageManager.MATCH_ALL)
                .firstOrNull()?.activityInfo
        } catch (_: Exception) { null } ?: return false
        val explicit = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(pkg, activity.name)
        return launch(context, explicit)
    }


    /**
     * Closest INSTALLED launcher app to a spoken name that did
     * not open — for "did you mean X?" instead of a dead
     * "not found". Fuzzy over real labels on this phone:
     * edit-distance similarity, common prefix, containment
     * and consonant skeleton (accent: vowels dropped, so
     * "instgram"/"watsap"-style hearings still land close).
     * Returns the display label, or null when nothing is
     * close enough to offer honestly. A generic "open
     * something/app" suggests the user's favourite app.
     */
    fun closestInstalledApp(
        context: Context,
        rawName: String,
        favourites: List<String> = emptyList()
    ): String? {
        val name = normalizeAppName(rawName)
        if (name.isBlank()) return null
        val pm = context.packageManager
        val labels = launcherAppsCached(context)
            .filter { it.activityInfo.packageName != context.packageName }
            .map { it.loadLabel(pm).toString().trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.US) }
        if (labels.isEmpty()) return null
        if (name in setOf("something", "anything", "app",
                "application", "that app", "this app")) {
            return favourites.firstOrNull { fav ->
                labels.any { it.equals(fav, ignoreCase = true) }
            } ?: labels.firstOrNull {
                it.equals(favourites.firstOrNull() ?: "",
                    ignoreCase = true)
            }
        }
        fun compact(v: String) = v.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]"), "")
        fun skeleton(v: String) = compact(v)
            .filter { it !in "aeiou" }
        fun similarity(a: String, b: String): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            if (a == b) return 1.0
            val dist = editDistance(a, b)
            var score = 1.0 - dist.toDouble() / maxOf(a.length, b.length)
            val prefix = a.commonPrefixWith(b).length
            if (prefix >= 3) {
                score = maxOf(score,
                    0.55 + 0.45 * prefix / maxOf(a.length, b.length))
            }
            if (a.contains(b) || b.contains(a)) {
                score = maxOf(score, 0.75)
            }
            return score
        }
        val target = compact(name)
        if (target.length < 3) return null
        var best: String? = null
        var bestScore = 0.0
        for (label in labels) {
            val labelCompact = compact(label)
            var score = maxOf(
                similarity(target, labelCompact),
                similarity(skeleton(name), skeleton(label)) * 0.92
            )
            // Favourite apps win near-ties: he opens them most.
            if (favourites.any { it.equals(label, true) }) score += 0.03
            if (score > bestScore) {
                bestScore = score; best = label
            }
        }
        return if (bestScore >= 0.52) best else null
    }

    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1,
                    prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[b.length]
    }

    private fun fuzzyLauncherApp(context: Context, name: String): ResolveInfo? {
        val pm = context.packageManager
        val apps: List<ResolveInfo> = launcherAppsCached(context)
        val words = name.split(" ").filter { it.isNotEmpty() }
        var best: ResolveInfo? = null
        var bestScore = 0
        for (app in apps) {
            val pkg = app.activityInfo.packageName
            if (pkg == context.packageName) continue // never open ourselves
            val label = app.loadLabel(pm).toString().lowercase(Locale.US).trim()
            val score = when {
                label == name -> 100
                label.startsWith(name) -> 80
                name.startsWith(label) && label.length >= 3 -> 70
                label.contains(name) -> 60
                words.isNotEmpty() && words.all { label.contains(it) } -> 50
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                best = app
            }
        }
        return if (bestScore >= 50) best else null
    }

    /**
     * "call <name or number>": opens the dialer ONLY (ACTION_DIAL).
     * A number-like target is pre-filled; a name opens the dialer so the user
     * can search the contact. Bro never places the call.
     * Returns the spoken confirmation.
     */
    fun openDialer(context: Context, rawTarget: String): String {
        val target = rawTarget.trim().trim('.', '!', '?')
        val digits = target.filter { it.isDigit() || it == '+' }
        val numberLike = digits.count { it.isDigit() } >= 6 &&
            target.all { it.isDigit() || it in "+ -()" }
        val intent = if (numberLike) {
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits"))
        } else {
            Intent(Intent.ACTION_DIAL)
        }
        val ok = launch(context, intent)
        return when {
            !ok -> "I could not open the dialer."
            numberLike -> "Dialer open with $digits. Tap call when you are ready — I never call by myself."
            target.isEmpty() -> "Dialer open."
            else -> "Dialer open. Search $target there and tap call yourself — I never call by myself."
        }
    }

    /** "search <query>": web search, with a browser fallback. */
    fun webSearch(context: Context, rawQuery: String): String {
        val query = rawQuery.trim().trim('.', '!', '?')
        if (query.isEmpty()) return "Search what? Say: search, then the thing."
        val searchIntent = Intent(Intent.ACTION_WEB_SEARCH)
            .putExtra(SearchManager.QUERY, query)
        if (launch(context, searchIntent)) return "Searching for $query."
        val browser = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))
        )
        return if (launch(context, browser)) "Searching for $query."
        else "I could not open a browser to search."
    }

    private fun launch(context: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
