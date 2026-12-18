package com.jinxxs.phonecat

import java.util.Locale

/**
 * Phone-control command parser + safety rules (Isaac approved
 * full phone control 2026-12-18). Pure parsing, no Android UI:
 * OverlayService executes through XsAccessibilityService and
 * captions every action.
 *
 * Safety: send/delete/pay/buy/install/confirm-style taps always
 * need Isaac's spoken yes first; password entry is refused.
 */
object PhoneControl {

    sealed class Command {
        data class Tap(val target: String) : Command()
        data class Type(val text: String) : Command()
        data class Scroll(val down: Boolean) : Command()
        object Back : Command()
        object Home : Command()
        object Recents : Command()
        object ReadScreen : Command()
        data class OpenThenTap(val app: String, val target: String) : Command()
        data class WhatsAppSend(val name: String, val message: String) : Command()
        /** Tap the send button of the current chat/app (confirm first). */
        object SendCurrent : Command()
        object TurnOnControl : Command()
        /** Close an app. [app] empty = the foreground app.
         *  [force] = force-stop via app settings (confirm yes). */
        data class CloseApp(val app: String, val force: Boolean) : Command()
    }

    // Taps that must never happen without Isaac's spoken yes.
    private val DANGEROUS = listOf(
        "send", "delete", "remove", "pay", "buy", "purchase",
        "install", "uninstall", "confirm payment", "place order",
        "checkout", "transfer", "withdraw", "format", "erase",
        "factory reset", "allow", "grant", "subscribe"
    )

    fun isDangerousTap(target: String): Boolean {
        val t = target.lowercase(Locale.US).trim()
        return DANGEROUS.any { t == it || t.startsWith("$it ") || t.contains(" $it") }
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

        // Open app, then tap: "open whatsapp and tap chats".
        Regex("""^(?:open|launch|start) (.+?) (?:and|then) (?:tap|click|press) (.+)$""")
            .find(t)?.let { m ->
                val app = AppCommands.normalizeAppName(m.groupValues[1])
                if (app.isNotBlank()) {
                    return Command.OpenThenTap(app, m.groupValues[2].trim())
                }
            }

        // Read screen (local only). "read this" / "what do you
        // see" are camera eyes and "what is on my screen" is
        // screen vision — both live in Eyes.parse, checked first.
        if (t in setOf(
                "read screen", "read the screen", "what is on screen",
                "whats on screen", "what's on screen",
                "read this screen", "read my screen"
            ) || t.startsWith("read the screen")
        ) return Command.ReadScreen

        // Close app: "close instagram", "force close tiktok",
        // "close this app". Mishearings clothes/claus are fixed
        // in Comprehension.normalize before this runs. Excluded:
        // stop talking/learning/translating/interview/cooking/
        // ringing/notifications are other features, not apps.
        Regex(
            """^(force )?(?:close|exit|quit|kill|stop) (?:the )?(.+?)(?: app)?$"""
        ).find(t)?.let { m ->
            val app = m.groupValues[2].trim()
            val excluded = setOf(
                "talking", "learning", "translating", "interview",
                "cooking", "ringing", "notifications", "it now",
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
        if (t in setOf("home", "go home", "press home", "home screen")) {
            return Command.Home
        }
        if (t in setOf(
                "recents", "recent apps", "show recents",
                "open recents", "recent"
            )
        ) return Command.Recents
        if (t in setOf("scroll down", "swipe down", "scroll")) {
            return Command.Scroll(down = true)
        }
        if (t in setOf("scroll up", "swipe up")) {
            return Command.Scroll(down = false)
        }
        Regex("""^scroll (down|up)(?: .*)?$""").find(t)?.let { m ->
            return Command.Scroll(down = m.groupValues[1] == "down")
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

        // Tap/click/press <text on screen>.
        Regex("""^(?:tap|click|press|touch) (?:on )?(?:the )?(.+)$""")
            .find(t)?.let { m ->
                val target = m.groupValues[1].trim()
                    .removeSuffix(" button").trim()
                if (target.isNotBlank()) return Command.Tap(target)
            }

        return null
    }
}
