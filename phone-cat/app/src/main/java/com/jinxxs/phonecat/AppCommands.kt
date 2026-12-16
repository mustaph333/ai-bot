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
 * Voice/text app commands for xs: "open WhatsApp", "call <name>", "search <query>".
 *
 * App opening, in order:
 *  1. Known-app map below (common apps + Samsung/Google system apps).
 *  2. Fuzzy match over every installed launcher app by its label.
 *  3. Not found -> say so, never guess-launch something unrelated.
 *
 * Safety: "call" only opens the dialer (ACTION_DIAL). It never places a call
 * itself; Isaac taps the call button. No CALL_PHONE permission needed.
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
        "calculator" to listOf("com.sec.android.app.popupcalculator", "com.google.android.calculator"),
        "camera" to listOf("com.sec.android.app.camera", "com.google.android.GoogleCamera"),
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
        "camera" to "Camera", "settings" to "Settings"
    )

    /** Clean a spoken app name: "the WhatsApp app please" -> "whatsapp". */
    fun normalizeAppName(raw: String): String {
        var name = raw.lowercase(Locale.US).trim().trim('.', '!', '?')
        name = name.removeSuffix(" please").trim()
        name = name.removePrefix("the ").trim()
        name = name.removeSuffix(" app").trim()
        return name
    }

    /**
     * Try to open the named app. Returns the display name on success,
     * null if nothing installed matches.
     */
    fun openApp(context: Context, rawName: String): String? {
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
        }

        // 2) Known-app map.
        val candidates = KNOWN[name]
        if (candidates != null) {
            for (pkg in candidates) {
                val intent = pm.getLaunchIntentForPackage(pkg) ?: continue
                if (launch(context, intent)) return DISPLAY[name] ?: name
            }
            // Known app but not installed: still try fuzzy (e.g. a clone),
            // otherwise report not found below.
        }

        // 3) Fuzzy match over installed launcher apps by label.
        val match = fuzzyLauncherApp(context, name) ?: return null
        val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return null
        return if (launch(context, intent)) match.loadLabel(pm).toString() else null
    }

    private fun fuzzyLauncherApp(context: Context, name: String): ResolveInfo? {
        val pm = context.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps: List<ResolveInfo> = try {
            pm.queryIntentActivities(query, PackageManager.MATCH_ALL)
        } catch (_: Exception) {
            return null
        }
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
     * A number-like target is pre-filled; a name opens the dialer so Isaac
     * can search the contact himself. xs never places the call.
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
            !ok -> "I could not open the dialer, Isaac."
            numberLike -> "Dialer open with $digits. Tap call when you are ready — I never call by myself."
            target.isEmpty() -> "Dialer open, Isaac."
            else -> "Dialer open. Search $target there and tap call yourself — I never call by myself."
        }
    }

    /** "search <query>": web search, with a browser fallback. */
    fun webSearch(context: Context, rawQuery: String): String {
        val query = rawQuery.trim().trim('.', '!', '?')
        if (query.isEmpty()) return "Search what, Isaac? Say: search, then the thing."
        val searchIntent = Intent(Intent.ACTION_WEB_SEARCH)
            .putExtra(SearchManager.QUERY, query)
        if (launch(context, searchIntent)) return "Searching for $query."
        val browser = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))
        )
        return if (launch(context, browser)) "Searching for $query."
        else "I could not open a browser to search, Isaac."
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
