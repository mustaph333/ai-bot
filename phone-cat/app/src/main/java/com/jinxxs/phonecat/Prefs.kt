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

    /** Where his voice comes from: Gemini cloud (deep, natural) or phone TTS. */
    enum class VoiceMode { CLOUD, PHONE }

    /** Default CLOUD — the deep voice Isaac picked; falls back to phone
     *  voice automatically with no key / offline / quota errors. */
    fun voiceMode(ctx: Context): VoiceMode {
        val saved = prefs(ctx).getString("voice_mode", null) ?: return VoiceMode.CLOUD
        return try { VoiceMode.valueOf(saved) } catch (_: Exception) { VoiceMode.CLOUD }
    }

    fun setVoiceMode(ctx: Context, mode: VoiceMode) =
        prefs(ctx).edit().putString("voice_mode", mode.name).apply()

    /** Gemini prebuilt voice: Charon (deep, default), Fenrir or Puck. */
    fun cloudVoiceName(ctx: Context): String {
        val saved = prefs(ctx).getString("cloud_voice_name", GeminiTts.DEFAULT_VOICE)
        return if (saved in GeminiTts.VOICES) saved!! else GeminiTts.DEFAULT_VOICE
    }

    fun setCloudVoiceName(ctx: Context, name: String) =
        prefs(ctx).edit().putString(
            "cloud_voice_name",
            if (name in GeminiTts.VOICES) name else GeminiTts.DEFAULT_VOICE
        ).apply()

    /** How xs listens for the wake word "xs". */
    enum class ListenMode { TAP_ONLY, LOW_BATTERY, ALWAYS }

    /**
     * Listen mode. Default TAP_ONLY (zero idle battery).
     * Migration: older builds had a boolean always-listen toggle
     * ("wake_always", then "wake_always_v2" after the mic-loop fix forced
     * it off once). An explicitly enabled old toggle becomes ALWAYS;
     * anything else becomes TAP_ONLY. Isaac picks LOW_BATTERY himself
     * in settings.
     */
    fun listenMode(ctx: Context): ListenMode {
        val p = prefs(ctx)
        p.getString("listen_mode", null)?.let { saved ->
            return try { ListenMode.valueOf(saved) } catch (_: Exception) { ListenMode.TAP_ONLY }
        }
        val migrated = if (p.getBoolean("wake_always_v2", false)) ListenMode.ALWAYS
                       else ListenMode.TAP_ONLY
        p.edit()
            .putString("listen_mode", migrated.name)
            .putBoolean("wake_migrated_v2", true)
            .remove("wake_always")
            .remove("wake_always_v2")
            .apply()
        return migrated
    }

    fun setListenMode(ctx: Context, mode: ListenMode) =
        prefs(ctx).edit()
            .putString("listen_mode", mode.name)
            .putBoolean("wake_migrated_v2", true)
            .remove("wake_always")
            .remove("wake_always_v2")
            .apply()

    fun notes(ctx: Context): String = prefs(ctx).getString("notes", "") ?: ""
    fun addNote(ctx: Context, note: String) {
        val old = notes(ctx)
        val next = if (old.isEmpty()) note else "$old\n$note"
        prefs(ctx).edit().putString("notes", next).apply()
    }
}
