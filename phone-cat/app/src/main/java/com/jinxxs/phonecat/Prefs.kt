package com.jinxxs.phonecat

import android.content.Context
import android.content.SharedPreferences

/** Local storage only. The Gemini key lives here, entered by Isaac in the app.
 *  It is never hardcoded, never logged, never sent anywhere except Google's API. */
object Prefs {
    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("xs_phone_cat", Context.MODE_PRIVATE)

    fun geminiKey(ctx: Context): String = prefs(ctx).getString("gemini_key", "") ?: ""
    fun setGeminiKey(ctx: Context, key: String) =
        prefs(ctx).edit().putString("gemini_key", key.trim()).apply()

    /** Isaac's chosen TTS voice name; empty = auto-pick the best English voice. */
    fun voiceName(ctx: Context): String = prefs(ctx).getString("voice_name", "") ?: ""
    fun setVoiceName(ctx: Context, name: String) =
        prefs(ctx).edit().putString("voice_name", name).apply()

    fun wakeAlways(ctx: Context): Boolean = prefs(ctx).getBoolean("wake_always", false)
    fun setWakeAlways(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("wake_always", on).apply()

    fun notes(ctx: Context): String = prefs(ctx).getString("notes", "") ?: ""
    fun addNote(ctx: Context, note: String) {
        val old = notes(ctx)
        val next = if (old.isEmpty()) note else "$old\n$note"
        prefs(ctx).edit().putString("notes", next).apply()
    }
}
