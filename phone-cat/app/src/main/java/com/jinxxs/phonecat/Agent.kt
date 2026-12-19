package com.jinxxs.phonecat

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Do-anything layer (Isaac 2026-12-18: "add all commands so xs
 * can do literally anything he says").
 *
 * Two parts:
 *  1. Direct commands parsed here (lock, screenshot, volume,
 *     toggles, clipboard, directions, currency, define/spell,
 *     calendar/email intents, song search, uninstall, clear
 *     notifications, split screen, "what can you do").
 *  2. Generic agent fallback: an unknown command goes to
 *     Gemini, which plans steps using ONLY the tool list below;
 *     OverlayService executes them one by one through
 *     accessibility, captions each step, asks Isaac's spoken
 *     yes before dangerous taps (send/delete/pay/install/
 *     uninstall/allow), stops on "stop", max [MAX_STEPS] steps,
 *     and fails honestly when a step cannot be done.
 */
object Agent {

    const val MAX_STEPS = 8

    /** One planned step from the brain. [arg] = app/text/query. */
    data class Step(val tool: String, val arg: String)

    val TOOLS = listOf(
        "open_app", "tap", "type", "scroll_down", "scroll_up",
        "back", "home", "recents", "search", "wait",
        "read_screen", "close_app", "say"
    )

    /** Parse the brain's plan JSON. Tolerant: finds the first
     *  JSON array in the reply; unknown tools dropped; capped. */
    fun parsePlan(reply: String): List<Step> {
        val start = reply.indexOf('[')
        val end = reply.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val arr = try {
            JSONArray(reply.substring(start, end + 1))
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<Step>()
        for (i in 0 until arr.length()) {
            val obj: JSONObject = arr.optJSONObject(i) ?: continue
            val tool = obj.optString("tool").lowercase(Locale.US).trim()
            if (tool !in TOOLS) continue
            val arg = obj.optString("arg").trim()
            if (tool in setOf("open_app", "tap", "type", "search",
                    "close_app", "say") && arg.isBlank()) continue
            if (LearnedMemory.looksSecret(arg)) continue
            out.add(Step(tool, arg))
            if (out.size >= MAX_STEPS) break
        }
        return out
    }

    /** Is this planned step dangerous (needs spoken yes)? */
    fun stepIsDangerous(step: Step): Boolean =
        step.tool == "tap" && PhoneControl.isDangerousTap(step.arg)

    // ---------- direct commands ----------
    sealed class Direct {
        object LockScreen : Direct()
        object Screenshot : Direct()
        data class Volume(val action: String) : Direct() // up/down/mute/unmute
        /** wifi/bluetooth/airplane/dnd/rotate: settings + toggle. */
        data class Toggle(val what: String, val on: Boolean?) : Direct()
        data class Clipboard(val action: String) : Direct() // copy/paste/select_all/share
        data class Directions(val place: String) : Direct()
        data class Currency(val amount: Double, val from: String, val to: String) : Direct()
        data class Define(val word: String, val spell: Boolean) : Direct()
        data class CalendarEvent(val title: String) : Direct()
        data class EmailDraft(val to: String, val subject: String) : Direct()
        data class RecordNote(val text: String) : Direct()
        data class PlaySong(val query: String) : Direct()
        object Wallpaper : Direct()
        data class Uninstall(val app: String) : Direct()
        object ClearNotifications : Direct()
        object SplitScreen : Direct()
        object WhatCanYouDo : Direct()
    }

    fun parseDirect(raw: String): Direct? {
        val t = raw.lowercase(Locale.US).trim()
            .replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return null

        if (t in setOf(
                "what can you do", "what can u do", "your commands",
                "command list", "list commands", "help me",
                "show commands", "what commands do you know"
            )
        ) return Direct.WhatCanYouDo

        if (t in setOf(
                "lock screen", "lock the screen", "lock phone",
                "lock my phone", "screen off", "turn off screen"
            )
        ) return Direct.LockScreen

        if (t in setOf(
                "screenshot", "take screenshot", "take a screenshot",
                "screen shot", "capture screen"
            )
        ) return Direct.Screenshot

        Regex("""^(?:volume|sound) (up|down|mute|unmute)$""")
            .find(t)?.let { return Direct.Volume(it.groupValues[1]) }
        if (t in setOf("mute", "mute volume", "silence phone")) {
            return Direct.Volume("mute")
        }
        if (t in setOf("unmute", "volume up please")) {
            return Direct.Volume("unmute")
        }
        if (t == "louder") return Direct.Volume("up")
        if (t == "quieter" || t == "lower volume") {
            return Direct.Volume("down")
        }

        // Toggles: wifi/bluetooth/airplane/dnd/rotate on|off.
        Regex(
            pattern = """^(?:turn )?(wifi|wi fi|bluetooth|airplane mode|flight mode|do not disturb|dnd|auto rotate|rotate)(?: (on|off))?$"""
        ).find(t)?.let { m ->
            val what = when (m.groupValues[1]) {
                "wi fi" -> "wifi"
                "flight mode" -> "airplane mode"
                "dnd" -> "do not disturb"
                "rotate" -> "auto rotate"
                else -> m.groupValues[1]
            }
            val on = when (m.groupValues[2]) {
                "on" -> true
                "off" -> false
                else -> null
            }
            return Direct.Toggle(what, on)
        }
        Regex(
            pattern = """^(?:turn )?(on|off) (wifi|wi fi|bluetooth|airplane mode|flight mode|do not disturb|dnd)$"""
        ).find(t)?.let { m ->
            val what = when (m.groupValues[2]) {
                "wi fi" -> "wifi"
                "flight mode" -> "airplane mode"
                "dnd" -> "do not disturb"
                else -> m.groupValues[2]
            }
            return Direct.Toggle(what, m.groupValues[1] == "on")
        }

        if (t in setOf("copy", "copy that", "copy text")) {
            return Direct.Clipboard("copy")
        }
        if (t in setOf("paste", "paste that", "paste text")) {
            return Direct.Clipboard("paste")
        }
        if (t in setOf("select all", "select everything")) {
            return Direct.Clipboard("select_all")
        }
        if (t in setOf("share", "share this", "share it")) {
            return Direct.Clipboard("share")
        }

        Regex("""^(?:directions to|navigate to|take me to|how do i get to) (.+)$""")
            .find(t)?.let { return Direct.Directions(it.groupValues[1].trim()) }

        // Currency: "100 dollars in dirham", "convert 50 euro to mad"
        Regex(
            pattern = """^(?:convert )?(\d+(?:\.\d+)?) (dollars?|usd|euros?|eur|dirhams?|mad|pounds?|gbp) (?:in|to) (dollars?|usd|euros?|eur|dirhams?|mad|pounds?|gbp)$"""
        ).find(t)?.let { m ->
            return Direct.Currency(
                m.groupValues[1].toDoubleOrNull() ?: return null,
                currencyCode(m.groupValues[2]),
                currencyCode(m.groupValues[3])
            )
        }

        Regex("""^define (.+)$""").find(t)?.let {
            return Direct.Define(it.groupValues[1].trim(), spell = false)
        }
        Regex("""^(?:what does|meaning of) (.+?)(?: mean)?$""")
            .find(t)?.let {
                if (it.groupValues[1].split(" ").size <= 3) {
                    return Direct.Define(it.groupValues[1].trim(), false)
                }
            }
        Regex("""^spell (.+)$""").find(t)?.let {
            return Direct.Define(it.groupValues[1].trim(), spell = true)
        }
        Regex("""^how do you spell (.+)$""").find(t)?.let {
            return Direct.Define(it.groupValues[1].trim(), spell = true)
        }

        Regex(
            pattern = """^(?:add (?:a )?(?:calendar )?event|calendar event|add to calendar) (.+)$"""
        ).find(t)?.let {
            return Direct.CalendarEvent(it.groupValues[1].trim())
        }

        Regex("""^(?:email|send email to|write email to) (.+)$""")
            .find(t)?.let { m ->
                val rest = m.groupValues[1].trim()
                val parts = rest.split(" about ", limit = 2)
                return Direct.EmailDraft(
                    parts[0].trim(),
                    parts.getOrNull(1)?.trim().orEmpty()
                )
            }

        Regex("""^(?:record note|voice note|note this) (.+)$""")
            .find(t)?.let {
                return Direct.RecordNote(it.groupValues[1].trim())
            }

        Regex("""^(?:play|play song|play music) (.+)$""")
            .find(t)?.let { m ->
                val q = m.groupValues[1].trim()
                // "play arc raiders" is a game, not a song.
                if ("arc raiders" !in q && q != "music") {
                    return Direct.PlaySong(q)
                }
            }

        if (t in setOf(
                "set wallpaper", "change wallpaper", "wallpaper",
                "new wallpaper"
            )
        ) return Direct.Wallpaper

        Regex("""^uninstall (.+?)(?: app)?$""").find(t)?.let {
            return Direct.Uninstall(
                AppCommands.normalizeAppName(it.groupValues[1])
            )
        }
        Regex("""^(?:delete|remove) (.+?) app$""").find(t)?.let {
            return Direct.Uninstall(
                AppCommands.normalizeAppName(it.groupValues[1])
            )
        }

        if (t in setOf(
                "clear notifications", "clear all notifications",
                "dismiss notifications", "clear notification"
            )
        ) return Direct.ClearNotifications

        if (t in setOf(
                "split screen", "split the screen",
                "two apps", "multi window"
            )
        ) return Direct.SplitScreen

        return null
    }

    private fun currencyCode(word: String): String = when {
        word.startsWith("dollar") || word == "usd" -> "USD"
        word.startsWith("euro") || word == "eur" -> "EUR"
        word.startsWith("dirham") || word == "mad" -> "MAD"
        word.startsWith("pound") || word == "gbp" -> "GBP"
        else -> word.uppercase(Locale.US)
    }
}
