package com.jinxxs.phonecat

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.Locale

/**
 * Notification awareness (Isaac 2026-12-18: tell me new WhatsApp
 * messages / Instagram reels and ask what I want to do).
 *
 * This is the Android NotificationListenerService Isaac turns on
 * once in Settings. It watches ONLY WhatsApp, Instagram, and
 * (toggle, off by default) Messenger / Telegram. For each new
 * message it hands sender + text to OverlayService, which speaks
 * "New WhatsApp from X: … What do you want to do? Reply, open,
 * or ignore?" and listens for the answer.
 *
 * Privacy rules, enforced here:
 *  - Notification text stays on the phone. Nothing here sends
 *    it anywhere; OverlayService speaks/captions it locally and
 *    never puts it in a Gemini prompt.
 *  - OTP / verification / password codes are masked before the
 *    text ever leaves this file, so xs can never speak a code.
 *  - Group summaries, ongoing notifications, backup/checking
 *    chatter and duplicates are dropped, not announced.
 */
class XsNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val sbn = sbn ?: return
        val n = sbn.notification ?: return
        val pkg = sbn.packageName ?: return

        // A ringing/ongoing call: mark busy so announcements stay
        // quiet until it ends (OverlayService also checks audio).
        // Jarvis call helper: also hand the caller name over so
        // xs can announce "Call from X — answer or reject?".
        // Missed-call notifications announce after the fact.
        val callTitle = n.extras
            ?.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString()?.trim().orEmpty()
        val callText = n.extras
            ?.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()?.trim().orEmpty()
        val missed = "missed call" in
            "$callTitle $callText".lowercase(Locale.US)
        if (missed && Prefs.jarvisCall(this)) {
            NotificationHub.postCall(
                NotificationHub.CallEvent(
                    caller = callTitle.ifBlank { "unknown number" },
                    missed = true,
                    at = System.currentTimeMillis()
                )
            )
            return
        }
        if (n.category == Notification.CATEGORY_CALL ||
            n.fullScreenIntent != null
        ) {
            NotificationHub.callUntilMs =
                System.currentTimeMillis() + 2 * 60 * 1000L
            if (Prefs.jarvisCall(this) && callTitle.isNotBlank()) {
                NotificationHub.postCall(
                    NotificationHub.CallEvent(
                        caller = callTitle,
                        missed = false,
                        at = System.currentTimeMillis()
                    )
                )
            }
            return
        }
        if (pkg == packageName) return // never announce ourselves
        val app = appFor(pkg) ?: return // only watched apps
        if (!appEnabled(app)) return
        if (Prefs.notifSnoozeUntil(this) > System.currentTimeMillis()) return
        // Summaries ("5 messages from 2 chats") and ongoing
        // notifications are not a new message from a person.
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (sbn.isOngoing) return

        val extras = n.extras ?: return
        var sender = extras.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString()?.trim().orEmpty()
        var text = extractText(n, extras)

        // MessagingStyle messages live in extras as bundles
        // (android.messages) — no androidx needed.
        try {
            @Suppress("DEPRECATION")
            val msgs = extras.getParcelableArray("android.messages")
            val last = msgs?.lastOrNull() as? android.os.Bundle
            if (last != null) {
                last.getCharSequence("text")?.toString()?.trim()
                    ?.takeIf { it.isNotEmpty() }?.let { text = it }
                val person = if (Build.VERSION.SDK_INT >= 28) {
                    @Suppress("DEPRECATION")
                    (last.getParcelable("sender_person") as? android.app.Person)?.name?.toString()
                } else null
                val who = person ?: last.getCharSequence("sender")?.toString()
                who?.trim()?.takeIf { it.isNotEmpty() }?.let { sender = it }
            }
        } catch (_: Exception) { /* fall back to extras */ }

        text = text.replace(Regex("\\s+"), " ").trim()
        sender = sender.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty() && sender.isEmpty()) return
        if (isChatter(sender, text)) return
        if (sender.isEmpty()) sender = app.label

        // Dedupe: same notification re-posted/updated with the
        // same words announces once. A NEW text on the same
        // notification key (next message in the chat) announces.
        val hash = "$pkg|$sender|$text".hashCode()
        val now = System.currentTimeMillis()
        synchronized(seen) {
            seen.entries.removeAll { now - it.value > DEDUPE_MS }
            if (seen.containsKey(hash)) return
            seen[hash] = now
        }

        val lower = text.lowercase(Locale.US)
        val isReel = app == App.INSTAGRAM && REEL_WORDS.any { it in lower }
        NotificationHub.post(
            NotificationHub.Event(
                appLabel = app.label,
                packageName = pkg,
                sender = sender,
                // Codes are masked here, before any speech/caption.
                text = maskCodes(text).take(300),
                isReel = isReel,
                key = sbn.key ?: "",
                postedAt = now,
                replyAction = findReplyAction(n),
                contentIntent = n.contentIntent
            )
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val n = sbn?.notification ?: return
        if (n.category == Notification.CATEGORY_CALL) {
            NotificationHub.callUntilMs = 0L
        }
    }

    // ---------- helpers ----------

    enum class App(val label: String, val packages: Set<String>) {
        WHATSAPP("WhatsApp", setOf("com.whatsapp", "com.whatsapp.w4b")),
        INSTAGRAM("Instagram", setOf("com.instagram.android")),
        MESSENGER("Messenger", setOf("com.facebook.orca")),
        TELEGRAM(
            "Telegram",
            setOf("org.telegram.messenger", "org.telegram.messenger.web")
        )
    }

    private fun appFor(pkg: String): App? =
        App.values().firstOrNull { pkg in it.packages }

    private fun appEnabled(app: App): Boolean = when (app) {
        App.WHATSAPP -> Prefs.notifWhatsApp(this)
        App.INSTAGRAM -> Prefs.notifInstagram(this)
        App.MESSENGER -> Prefs.notifMessenger(this)
        App.TELEGRAM -> Prefs.notifTelegram(this)
    }

    private fun extractText(n: Notification, extras: Bundle): String {
        val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?.toString()?.trim().orEmpty()
        if (big.isNotEmpty()) return big
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) return text
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        val last = lines?.lastOrNull()?.toString()?.trim().orEmpty()
        if (last.isNotEmpty()) return last
        return extras.getCharSequence(Notification.EXTRA_SUB_TEXT)
            ?.toString()?.trim().orEmpty()
    }

    /** App chatter that is not a person messaging Isaac. */
    private fun isChatter(sender: String, text: String): Boolean {
        val both = "$sender $text".lowercase(Locale.US)
        if (CHATTER.any { it in both }) return true
        // "5 messages from 2 chats" style summaries.
        if (Regex("""^\d+ (new )?messages? from \d+ chats?$""")
                .matches(text.lowercase(Locale.US).trim())
        ) return true
        if (Regex("""^\d+ new messages?$""")
                .matches(text.lowercase(Locale.US).trim())
        ) return true
        return false
    }

    /** The notification's inline-reply action, if it has one. */
    private fun findReplyAction(n: Notification): Notification.Action? {
        val actions = n.actions ?: return null
        return actions.firstOrNull { action ->
            !action.remoteInputs.isNullOrEmpty()
        }
    }

    companion object {
        @Volatile var instance: XsNotificationListener? = null
        private const val DEDUPE_MS = 2 * 60 * 1000L
        private val seen = LinkedHashMap<Int, Long>()
        private val REEL_WORDS = listOf(
            "reel", "shared a post", "sent you a post", "shared a video",
            "sent you a video", "sent you a photo", "shared a photo",
            "mentioned you in their story", "sent you a story"
        )
        private val CHATTER = listOf(
            "checking for new messages", "backup in progress",
            "backing up", "you may have new messages",
            "messages are end-to-end encrypted",
            "tap to learn more about end-to-end"
        )
        private val CODE_WORDS = listOf(
            "code", "otp", "verification", "verify", "password",
            "passcode", "pin is", "one-time", "one time", "2fa",
            "security code", "login code", "confirmation code"
        )

        /**
         * Mask OTP/password codes so xs never speaks or captions
         * one: digit runs near code words, and any long digit run.
         */
        fun maskCodes(text: String): String {
            var out = text
            val lower = text.lowercase(Locale.US)
            if (CODE_WORDS.any { it in lower }) {
                out = out.replace(Regex("""\b\d[\d -]{2,}\d\b"""), "•••")
                out = out.replace(Regex("""\b\d{3,8}\b"""), "•••")
            }
            // Long digit runs (card/account-like) always masked.
            out = out.replace(Regex("""\b\d[\d -]{7,}\d\b"""), "•••")
            return out
        }

        /** True when Isaac has switched xs on in notification access. */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabled = Settings.Secure.getString(
                context.contentResolver, "enabled_notification_listeners"
            ) ?: return false
            val mine = ComponentName(
                context, XsNotificationListener::class.java
            ).flattenToString()
            val mineShort = ComponentName(
                context, XsNotificationListener::class.java
            ).flattenToShortString()
            return enabled.split(':').any {
                it.equals(mine, ignoreCase = true) ||
                    it.equals(mineShort, ignoreCase = true)
            }
        }
    }
}

/**
 * Hand-off between the notification listener and the floating
 * cat (same process). If the cat is not running, events queue
 * briefly and are announced when he starts; stale ones expire.
 * Reply actions / content intents live only here, on the phone.
 */
object NotificationHub {

    data class Event(
        val appLabel: String,
        val packageName: String,
        val sender: String,
        val text: String, // already code-masked by the listener
        val isReel: Boolean,
        val key: String,
        val postedAt: Long,
        val replyAction: Notification.Action?,
        val contentIntent: PendingIntent?
    ) {
        val hasReply: Boolean get() = replyAction != null
    }

    @Volatile var listener: ((Event) -> Unit)? = null
    @Volatile var callUntilMs: Long = 0L

    /** Jarvis call helper hand-off: ringing / missed caller. */
    data class CallEvent(
        val caller: String, val missed: Boolean, val at: Long
    )

    @Volatile var callListener: ((CallEvent) -> Unit)? = null
    @Volatile private var queuedCall: CallEvent? = null

    fun postCall(event: CallEvent) {
        val target = callListener
        if (target != null) target(event) else queuedCall = event
    }

    fun drainCall(): CallEvent? {
        val event = queuedCall
        queuedCall = null
        return event?.takeIf {
            System.currentTimeMillis() - it.at <= 10 * 60 * 1000L
        }
    }
    private val queue = mutableListOf<Event>()

    fun post(event: Event) {
        val target = listener
        if (target != null) {
            target(event)
        } else {
            synchronized(queue) {
                queue.removeAll {
                    System.currentTimeMillis() - it.postedAt >
                        2 * 60 * 60 * 1000L
                }
                queue.add(event)
                while (queue.size > 10) queue.removeAt(0)
            }
        }
    }

    /** Events that arrived while the cat was off (fresh only). */
    fun drain(): List<Event> = synchronized(queue) {
        val fresh = queue.filter {
            System.currentTimeMillis() - it.postedAt <=
                2 * 60 * 60 * 1000L
        }
        queue.clear()
        fresh
    }

    /**
     * Send an inline reply through the notification's own
     * RemoteInput action (WhatsApp/Instagram/Messenger/Telegram
     * all provide one). Returns false when the notification has
     * no reply action, so the caller can fall back to the
     * accessibility flow — always after Isaac's spoken yes.
     */
    fun sendReply(event: Event, message: String): Boolean {
        val action = event.replyAction ?: return false
        val inputs = action.remoteInputs
        if (inputs.isNullOrEmpty()) return false
        return try {
            val intent = Intent()
            val bundle = Bundle()
            for (input in inputs) {
                bundle.putCharSequence(input.resultKey, message)
            }
            RemoteInput.addResultsToIntent(inputs, intent, bundle)
            action.actionIntent.send(null, 0, intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Open the exact chat/post the notification points at. */
    fun open(event: Event): Boolean {
        val intent = event.contentIntent ?: return false
        return try {
            intent.send()
            true
        } catch (_: Exception) {
            false
        }
    }
}
