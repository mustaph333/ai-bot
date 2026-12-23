package com.jinxxs.phonecat

import java.util.Locale

/**
 * Phone-control command parser + safety rules. Pure
 * parsing, no Android UI: OverlayService executes through
 * the accessibility service and captions every action.
 *
 * Safety: send/delete/pay/buy/install/post/confirm-style
 * taps always need the user's spoken yes first; password
 * entry is refused.
 */
object PhoneControl {

    sealed class Command {
        data class Tap(val target: String) : Command()
        /** Select the nth visible tappable item (1-based). */
        data class SelectIndex(val index: Int) : Command()
        data class Type(val text: String) : Command()
        /** Vertical scroll: [down] = see more below.
         *  Horizontal scroll: [horizontal] true, [down] = right. */
        data class Scroll(
            val down: Boolean,
            val horizontal: Boolean = false
        ) : Command()
        object Back : Command()
        object Home : Command()
        object Recents : Command()
        object ReadScreen : Command()
        data class OpenThenTap(val app: String, val target: String) : Command()
        /** "open instagram and scroll down" — two real steps,
         *  executed and verified in order, never brain chat. */
        data class OpenThenScroll(
            val app: String, val down: Boolean,
            val horizontal: Boolean = false
        ) : Command()
        data class WhatsAppSend(val name: String, val message: String) : Command()
        /** Tap the send button of the current chat/app (confirm first). */
        object SendCurrent : Command()
        object TurnOnControl : Command()
        /** Close an app. [app] empty = the foreground app.
         *  [force] = force-stop via app settings (confirm yes). */
        data class CloseApp(val app: String, val force: Boolean) : Command()
    }

    // Taps that must never happen without a spoken yes.
    private val DANGEROUS = listOf(
        "send", "delete", "remove", "pay", "buy", "purchase",
        "install", "uninstall", "confirm payment", "place order",
        "checkout", "transfer", "withdraw", "format", "erase",
        "post", "publish", "share now",
        "factory reset", "allow", "grant", "subscribe"
    )

    fun isDangerousTap(target: String): Boolean {
        val t = target.lowercase(Locale.US).trim()
        return DANGEROUS.any { t == it || t.startsWith("$it ") || t.contains(" $it") }
    }

    /** Mask secret-looking runs before any text leaves the
     *  phone (agent screen texts, edit prompts). */
    fun maskSecrets(text: String): String {
        var out = text
        out = out.replace(
            Regex("""\b\d[\d -]{7,}\d\b"""), "[hidden number]")
        out = out.replace(
            Regex("""AIza[0-9A-Za-z_-]{10,}"""), "[hidden key]")
        out = out.replace(
            Regex("""\b(sk|ghp|gsk)_[0-9A-Za-z]{10,}"""),
            "[hidden key]")
        out = out.replace(
            Regex("""\b[0-9a-f]{32,}\b""",
                RegexOption.IGNORE_CASE), "[hidden code]")
        return out
    }

    /** Parse a normalized (lowercase, dictionary-cleaned) phrase. */
    fun parse(raw: String): Command? {
        val t = raw.lowercase(Locale.US).trim()
            .replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return null

        // Turn the permission on.
        if (t in setOf(
                "turn on phone control", "enable phone control",
                "phone control on", "turn on accessibility",
                "open accessibility settings"
            )
        ) return Command.TurnOnControl

        // WhatsApp send: "send whatsapp to <name> saying <msg>",
        // "send a whatsapp message to <name> saying <msg>",
        // "message <name> on whatsapp saying <msg>".
        Regex(
            """^send (?:a )?(?:whatsapp )?(?:message )?(?:on whatsapp )?to (.+?) (?:saying|that says|message) (.+)$"""
        ).find(t)?.let { m ->
            if ("whatsapp" in t) {
                return Command.WhatsAppSend(
                    m.groupValues[1].trim(), m.groupValues[2].trim()
                )
            }
        }
        Regex("""^(?:message|text) (.+?) on whatsapp (?:saying )?(.+)$""")
            .find(t)?.let { m ->
                return Command.WhatsAppSend(
                    m.groupValues[1].trim(), m.groupValues[2].trim()
                )
            }
        Regex("""^whatsapp (.+?) saying (.+)$""").find(t)?.let { m ->
            return Command.WhatsAppSend(
                m.groupValues[1].trim(), m.groupValues[2].trim()
            )
        }

        // Open app, then scroll: "open instagram and scroll
        // down", "open instagram then swipe up" (video bug:
        // this fell to the brain, which claimed done while
        // the home screen was still showing).
        Regex(
            """^(?:please )?(?:can you )?(?:open|launch|start) (.+?) (?:and|then) (?:scroll|swipe) (down|up|left|right)(?: .*)?$"""
        ).find(t)?.let { m ->
            val app = AppCommands.normalizeAppName(
                m.groupValues[1]
                    .removeSuffix(" from the screen")
                    .removeSuffix(" from screen"))
            if (app.isNotBlank()) {
                return when (m.groupValues[2]) {
                    "down" -> Command.OpenThenScroll(app, true)
                    "up" -> Command.OpenThenScroll(app, false)
                    "right" -> Command.OpenThenScroll(app, true, true)
                    else -> Command.OpenThenScroll(app, false, true)
                }
            }
        }
        // Open app, then tap: "open whatsapp and tap chats".
        Regex("""^(?:open|launch|start) (.+?) (?:and|then) (?:tap|click|press) (.+)$""")
            .find(t)?.let { m ->
                val app = AppCommands.normalizeAppName(m.groupValues[1])
                if (app.isNotBlank()) {
                    return Command.OpenThenTap(app, m.groupValues[2].trim())
                }
            }

        // Read screen (local only, never sent anywhere).
        if (t in setOf(
                "read screen", "read the screen", "what is on screen",
                "whats on screen", "what's on screen",
                "read this screen", "read my screen"
            ) || t.startsWith("read the screen")
        ) return Command.ReadScreen

        // Close app: "close instagram", "force close
        // tiktok", "close this app". Excluded phrases are
        // other features, not apps.
        Regex(
            """^(force )?(?:close|exit|quit|kill|stop) (?:the )?(.+?)(?: app)?$"""
        ).find(t)?.let { m ->
            val app = m.groupValues[2].trim()
            val excluded = setOf(
                "talking", "learning", "dictation", "dictating",
                "ringing", "notifications", "it now",
                "focus", "game mode", "music", "song"
            )
            if (app !in excluded && app.isNotBlank()) {
                val name = if (app in setOf("this", "it", "this app")) ""
                    else AppCommands.normalizeAppName(app)
                return Command.CloseApp(name, m.groupValues[1].isNotBlank())
            }
        }

        // Navigation.
        if (t in setOf("back", "go back", "press back")) return Command.Back
        if (t in setOf(
                "home", "go home", "press home", "home screen",
                "navigate home", "take me home", "open home",
                "go to home", "go to home screen",
                "go to the home screen", "show home screen"
            )
        ) {
            return Command.Home
        }
        if (t in setOf(
                "recents", "recent apps", "show recents",
                "open recents", "recent"
            )
        ) return Command.Recents
        if (t in setOf(
                "scroll down", "swipe down", "scroll",
                "scroll for me", "can you scroll",
                "can you scroll for me", "scroll please",
                "keep scrolling", "scroll more", "next",
                "next reel", "next video"
            )
        ) {
            return Command.Scroll(down = true)
        }
        if (t in setOf(
                "scroll up", "swipe up", "previous",
                "previous reel", "go back up"
            )
        ) {
            return Command.Scroll(down = false)
        }
        Regex(
            """^(?:can you )?(?:scroll|swipe) (down|up|left|right)(?: for me| please)?$""")
            .find(t)?.let { m ->
                return when (m.groupValues[1]) {
                    "down" -> Command.Scroll(down = true)
                    "up" -> Command.Scroll(down = false)
                    "right" -> Command.Scroll(
                        down = true, horizontal = true)
                    else -> Command.Scroll(
                        down = false, horizontal = true)
                }
            }

        // Send the already-typed message (confirm before tapping).
        if (t in setOf("send it", "send this", "send the message", "send message")) {
            return Command.SendCurrent
        }

        // Type/write into the current field.
        Regex("""^(?:type|write) (.+)$""").find(t)?.let { m ->
            val text = m.groupValues[1].trim()
            if (text.isNotBlank()) return Command.Type(text)
        }

        // Select by position: "select the first result",
        // "choose second option", "tap the third button".
        Regex(
            """^(?:select|choose|pick|tap|click|press) """ +
                """(?:the )?(first|second|third|fourth|fifth|""" +
                """1st|2nd|3rd|4th|5th)(?: .*)?$"""
        ).find(t)?.let { m ->
            val index = when (m.groupValues[1]) {
                "first", "1st" -> 1
                "second", "2nd" -> 2
                "third", "3rd" -> 3
                "fourth", "4th" -> 4
                else -> 5
            }
            return Command.SelectIndex(index)
        }

        // Tap/click/press/select/choose <text on screen>.
        Regex(
            """^(?:tap|click|press|touch|select|choose|pick) """ +
                """(?:on )?(?:the )?(.+)$"""
        )
            .find(t)?.let { m ->
                val target = m.groupValues[1].trim()
                    .removeSuffix(" button").trim()
                if (target.isNotBlank()) return Command.Tap(target)
            }

        return null
    }
}
