package com.jinxxs.phonecat

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Timers + reminders, Siri-style, stored on the phone.
 *
 * Each item is persisted (survives service restarts) and scheduled
 * with AlarmManager. When it fires, [ReminderReceiver] posts a
 * high-importance notification AND asks Bro to say it
 * out loud (best effort: if Android blocks starting the service
 * from the background, the notification still lands).
 *
 * Exact alarms: on Android 12+ exact timing needs the user
 * to allow "Alarms and reminders" for Bro in settings.
 * Without it we schedule inexact-but-while-idle, which can land a
 * few minutes late in deep sleep — said honestly in the README.
 */
object Reminders {

    data class Item(val id: Int, val at: Long, val text: String, val kind: String)

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("xs_reminders", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Item> {
        val raw = prefs(ctx).getString("items", "[]") ?: "[]"
        val out = mutableListOf<Item>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    Item(
                        o.optInt("id"), o.optLong("at"),
                        o.optString("x"), o.optString("k", "reminder")
                    )
                )
            }
        } catch (_: Exception) {
            // Corrupt store: start clean.
        }
        return out.sortedBy { it.at }
    }

    private fun save(ctx: Context, items: List<Item>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(JSONObject().apply {
                put("id", item.id); put("at", item.at)
                put("x", item.text); put("k", item.kind)
            })
        }
        prefs(ctx).edit().putString("items", arr.toString()).apply()
    }

    /** Add + schedule. kind = "timer" or "reminder". */
    fun add(ctx: Context, at: Long, text: String, kind: String): Item {
        val items = all(ctx).toMutableList()
        val id = (items.maxOfOrNull { it.id } ?: 1000) + 1
        val item = Item(id, at, text, kind)
        items.add(item)
        save(ctx, items)
        schedule(ctx, item)
        return item
    }

    fun remove(ctx: Context, id: Int) {
        save(ctx, all(ctx).filter { it.id != id })
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try { am.cancel(pendingIntent(ctx, id)) } catch (_: Exception) {}
    }

    /** Cancel everything of a kind (or all). Returns how many. */
    fun cancelKind(ctx: Context, kind: String?): Int {
        val items = all(ctx)
        val doomed = if (kind == null) items else items.filter { it.kind == kind }
        doomed.forEach { remove(ctx, it.id) }
        return doomed.size
    }

    /** Re-arm every future item (service start / after reboot-ish). */
    fun scheduleAll(ctx: Context) {
        val now = System.currentTimeMillis()
        val items = all(ctx)
        // Drop long-past items silently; they already fired or were missed.
        save(ctx, items.filter { it.at > now - 60_000L })
        all(ctx).forEach { schedule(ctx, it) }
    }

    private fun pendingIntent(ctx: Context, id: Int): PendingIntent {
        val intent = Intent(ctx, ReminderReceiver::class.java).apply {
            action = "com.jinxxs.phonecat.REMINDER_FIRE"
            putExtra("reminder_id", id)
        }
        return PendingIntent.getBroadcast(
            ctx, id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun schedule(ctx: Context, item: Item) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(ctx, item.id)
        try {
            val exactAllowed = Build.VERSION.SDK_INT < 31 ||
                am.canScheduleExactAlarms()
            if (exactAllowed) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.at, pi)
            } else {
                // Inexact fallback: still wakes from doze, may be minutes late.
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.at, pi)
            }
        } catch (_: Exception) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.at, pi)
            } catch (_: Exception) {
                // Notification is lost; item stays listed for the user.
            }
        }
    }

    /** True when exact alarms are allowed (or not needed pre-Android 12). */
    fun exactAlarmsAllowed(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return try { am.canScheduleExactAlarms() } catch (_: Exception) { false }
    }

    fun describe(ctx: Context): String {
        val items = all(ctx).filter { it.at > System.currentTimeMillis() }
        if (items.isEmpty()) return "No timers or reminders set."
        val fmt = SimpleDateFormat("h:mm a", Locale.US)
        val lines = items.take(5).joinToString(". ") { item ->
            val what = if (item.kind == "timer") "Timer" else "Reminder: ${item.text}"
            "$what at ${fmt.format(Date(item.at))}"
        }
        return "You have ${items.size}. $lines."
    }

    /** Today's remaining reminders. */
    fun todayTexts(ctx: Context): List<String> {
        val now = System.currentTimeMillis()
        val endOfDay = now + 18 * 60 * 60 * 1000L
        return all(ctx)
            .filter { it.kind == "reminder" && it.at in now..endOfDay }
            .map { it.text }
    }
}

/** Fires timers/reminders: notification + Bro voice. */
class ReminderReceiver : BroadcastReceiver() {
    private fun nameSuffix(context: Context): String {
        val name = Prefs.userName(context)
        return if (name.isBlank()) "" else ", $name"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("reminder_id", -1)
        val item = Reminders.all(context).firstOrNull { it.id == id } ?: return
        Reminders.remove(context, id)

        val spoken = if (item.kind == "timer") {
            "Timer done" + nameSuffix(context) + "."
        } else {
            "Reminder" + nameSuffix(context) + ": ${item.text}."
        }

        // Notification (always lands, even if voice is blocked).
        try {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    "bro_reminders", "Bro timers and reminders",
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
            val open = PendingIntent.getActivity(
                context, id, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )
            val notification = Notification.Builder(context, "bro_reminders")
                .setContentTitle(
                    if (item.kind == "timer") "Bro timer done" else "Bro reminder"
                )
                .setContentText(spoken)
                .setSmallIcon(R.drawable.bro_orb)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(5000 + id, notification)
        } catch (_: Exception) {
            // Notification blocked: voice attempt below still runs.
        }

        // Voice: ask Bro to say it. If the service is
        // already running this just delivers onStartCommand; if not,
        // Android may refuse a background foreground-service start —
        // caught, notification above is the guarantee.
        try {
            val speak = Intent(context, OverlayService::class.java).apply {
                action = OverlayService.ACTION_SPEAK
                putExtra(OverlayService.EXTRA_SPEAK_TEXT, spoken)
            }
            context.startForegroundService(speak)
        } catch (_: Exception) {
            // Background start refused; notification already posted.
        }
    }
}
