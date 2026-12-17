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
        // Strip ALL whitespace: a pasted key with a line-break/space inside
        // fails auth (401) even though it looks right in the box.
        prefs(ctx).edit().putString("gemini_key", key.filterNot { it.isWhitespace() }).apply()

    /** Last spoken greeting (epoch ms); greeting is max once per 6 hours. */
    fun lastGreetingAt(ctx: Context): Long = prefs(ctx).getLong("last_greeting_at", 0L)
    fun setLastGreetingAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("last_greeting_at", at).apply()

    /** Isaac's chosen TTS voice name; empty = auto-pick the best English voice. */
    fun voiceName(ctx: Context): String = prefs(ctx).getString("voice_name", "") ?: ""
    fun setVoiceName(ctx: Context, name: String) =
        prefs(ctx).edit().putString("voice_name", name).apply()

    /** Where his voice comes from: Gemini cloud (deep, natural, but the
     *  free quota runs out), Edge neural (free, no key/quota), phone TTS.
     *  Fallback chain: CLOUD -> Edge -> phone; EDGE -> phone. */
    enum class VoiceMode { KOKORO, CLOUD, EDGE, PHONE }

    /** Default EDGE for fresh installs — free deep voice, no key/quota.
     *  Existing saved choices stick; CLOUD still falls back through
     *  Edge before the phone voice, so a 429 quota day no longer means
     *  the robotic voice. */
    fun voiceMode(ctx: Context): VoiceMode {
        // One-time: Isaac picked Kokoro Fenrir offline (#2) 2026-12-17.
        // Until he downloads the model in settings, the chain falls
        // through to Edge Andrew, so nothing breaks before download.
        if (!prefs(ctx).getBoolean("fenrir_voice_v1", false)) {
            prefs(ctx).edit().putBoolean("fenrir_voice_v1", true)
                .putBoolean("andrew_voice_v1", true)
                .putString("voice_mode", VoiceMode.KOKORO.name)
                .putString("edge_voice_name", "en-US-AndrewNeural").apply()
            return VoiceMode.KOKORO
        }
        // One-time: Isaac picked Andrew (Edge) as his voice 2026-12-17.
        if (!prefs(ctx).getBoolean("andrew_voice_v1", false)) {
            prefs(ctx).edit().putBoolean("andrew_voice_v1", true)
                .putString("voice_mode", VoiceMode.EDGE.name)
                .putString("edge_voice_name", "en-US-AndrewNeural").apply()
            return VoiceMode.EDGE
        }
        val saved = prefs(ctx).getString("voice_mode", null) ?: return VoiceMode.EDGE
        return try { VoiceMode.valueOf(saved) } catch (_: Exception) { VoiceMode.EDGE }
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

    /** Edge neural voice: Andrew (warm, default), Christopher, Eric, Roger, Guy. */
    fun edgeVoiceName(ctx: Context): String {
        val saved = prefs(ctx).getString("edge_voice_name", EdgeTts.DEFAULT_VOICE)
        return if (saved in EdgeTts.VOICES) saved!! else EdgeTts.DEFAULT_VOICE
    }

    fun setEdgeVoiceName(ctx: Context, name: String) =
        prefs(ctx).edit().putString(
            "edge_voice_name",
            if (name in EdgeTts.VOICES) name else EdgeTts.DEFAULT_VOICE
        ).apply()

    /** How xs listens for the wake word "xs". */
    enum class ListenMode { TAP_ONLY, LOW_BATTERY, ALWAYS }

    /**
     * Listen mode. Default LOW_BATTERY always-listen: Isaac wants xs
     * always open for "xs", but without the recognizer beep (the
     * overlay mutes the beep streams around each mic open/close).
     *
     * One-time default change: the first read after this update sets
     * LOW_BATTERY (offline-preferred, screen-on only, battery gate,
     * slow 8-90s reopen backoff), replacing the previous forced
     * tap-only reset. After that, an explicit choice in settings
     * (setListenMode) sticks and is never overridden by this default.
     */
    fun listenMode(ctx: Context): ListenMode {
        val p = prefs(ctx)
        if (!p.getBoolean("listen_default_v4", false) &&
            !p.getBoolean("listen_explicit_v4", false)
        ) {
            p.edit()
                .putString("listen_mode", ListenMode.LOW_BATTERY.name)
                .putBoolean("listen_default_v4", true)
                .putBoolean("listen_reset_v3", true)
                .putBoolean("listen_default_notice_v4", true)
                .remove("listen_reset_notice")
                .remove("wake_always")
                .remove("wake_always_v2")
                .apply()
            return ListenMode.LOW_BATTERY
        }
        val saved = p.getString("listen_mode", null) ?: return ListenMode.LOW_BATTERY
        return try { ListenMode.valueOf(saved) } catch (_: Exception) { ListenMode.LOW_BATTERY }
    }

    /** True once, after the update switched the default to low-battery
     *  always-listen, so the cat can explain it in a caption. */
    fun consumeListenDefaultNotice(ctx: Context): Boolean {
        val p = prefs(ctx)
        val show = p.getBoolean("listen_default_notice_v4", false)
        if (show) p.edit().putBoolean("listen_default_notice_v4", false).apply()
        return show
    }

    /** Explicit user choice in settings — sticks across updates and
     *  is never overridden by the low-battery default above. */
    fun setListenMode(ctx: Context, mode: ListenMode) =
        prefs(ctx).edit()
            .putString("listen_mode", mode.name)
            .putBoolean("listen_default_v4", true)
            .putBoolean("listen_explicit_v4", true)
            .putBoolean("listen_reset_v3", true)
            .putBoolean("listen_default_notice_v4", false)
            .remove("listen_reset_notice")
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
