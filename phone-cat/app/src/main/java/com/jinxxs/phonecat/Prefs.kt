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

    /** Assistant wake/display name. Isaac renamed the PHONE cat
     *  "Nova" (2026-12-20): say "Nova, open WhatsApp" and anything
     *  after the name is the command. He is still xs the blue cat.
     *  Siri/x/xs remain wake aliases; PC cat is Nova too. One-time migration: an old saved "Siri"
     *  (or no saved name) becomes "Nova"; a later explicit rename
     *  in settings sticks. */
    fun assistantName(ctx: Context): String {
        val p = prefs(ctx)
        if (!p.getBoolean("nova_name_v1", false)) {
            val saved = p.getString("assistant_name", null)
            val migrated =
                if (saved.isNullOrBlank() ||
                    saved.equals("Siri", ignoreCase = true)) "Nova"
                else saved
            p.edit().putString("assistant_name", migrated)
                .putBoolean("nova_name_v1", true).apply()
            return migrated
        }
        return p.getString("assistant_name", "Nova")
            ?.ifBlank { "Nova" } ?: "Nova"
    }
    fun setAssistantName(ctx: Context, name: String) =
        prefs(ctx).edit().putString(
            "assistant_name", name.trim().ifBlank { "Nova" })
            .putBoolean("nova_name_v1", true).apply()

    /** Prefer the offline recognizer. OFF by default: with no
     *  offline English pack downloaded this was the wake killer
     *  (sessions error instantly). Turn on only after downloading
     *  offline English in phone voice-input settings. */
    fun offlineRecognizer(ctx: Context): Boolean =
        prefs(ctx).getBoolean("offline_recognizer", false)
    fun setOfflineRecognizer(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("offline_recognizer", on).apply()

    /** Noise gate: ignore near-silent stray partials/results in
     *  ambient listening so TV/room noise does not trigger him. */
    fun noiseGate(ctx: Context): Boolean =
        prefs(ctx).getBoolean("noise_gate", true)
    fun setNoiseGate(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("noise_gate", on).apply()

    fun lastUpdateCheckAt(ctx: Context): Long =
        prefs(ctx).getLong("last_update_check_at", 0L)
    fun setLastUpdateCheckAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("last_update_check_at", at).apply()

    /** Last spoken greeting (epoch ms); greeting is max once per 6 hours. */
    fun lastGreetingAt(ctx: Context): Long = prefs(ctx).getLong("last_greeting_at", 0L)
    fun setLastGreetingAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("last_greeting_at", at).apply()

    /** Isaac's chosen TTS voice name; empty = auto-pick the best English voice. */
    fun voiceName(ctx: Context): String = prefs(ctx).getString("voice_name", "") ?: ""
    fun setVoiceName(ctx: Context, name: String) =
        prefs(ctx).edit().putString("voice_name", name).apply()

    /** Voice chain (2026-12-20, simplified): Gemini cloud
     *  first (perfect voice), Edge Andrew fallback, phone
     *  TTS last emergency only. Kokoro/Google removed.
     *  Kept as an enum for old saved values; anything saved
     *  (incl. old KOKORO) migrates to CLOUD once. */
    enum class VoiceMode { CLOUD, EDGE, PHONE }

    fun voiceMode(ctx: Context): VoiceMode {
        if (!prefs(ctx).getBoolean("cloud_first_v1", false)) {
            prefs(ctx).edit().putBoolean("cloud_first_v1", true)
                .putString("voice_mode", VoiceMode.CLOUD.name)
                .putString("edge_voice_name",
                    "en-US-AndrewNeural").apply()
            return VoiceMode.CLOUD
        }
        val saved = prefs(ctx).getString("voice_mode", null)
            ?: return VoiceMode.CLOUD
        return try { VoiceMode.valueOf(saved) }
            catch (_: Exception) { VoiceMode.CLOUD }
    }

    fun setVoiceMode(ctx: Context, mode: VoiceMode) =
        prefs(ctx).edit().putString("voice_mode", mode.name).apply()

    /** Gemini prebuilt voice: Charon (deep, default) or Puck. */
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

    /** How xs listens. BIXBY_WAKE (default since 2026-12-20,
     *  Isaac: "i want him to hear like bixby"): a small offline
     *  keyword spotter (Vosk grammar, energy-gated) hears only
     *  "Nova", then the normal recognizer opens for the command.
     *  ALWAYS_HEAR: continuous recognizer, every clear phrase is
     *  a command. WAKE_X: recognizer loop, only x/xs phrases
     *  count. TAP_ONLY: mic only on tap.
     *  LOW_BATTERY/ALWAYS are legacy values, mapped to WAKE_X. */
    enum class ListenMode {
        BIXBY_WAKE, ALWAYS_HEAR, WAKE_X, TAP_ONLY, LOW_BATTERY, ALWAYS
    }

    /**
     * v7 migration (2026-12-20): Isaac asked for Bixby-like
     * hearing, so first read after this update forces BIXBY_WAKE
     * once, overriding older choices. Only an explicit settings
     * pick after this update (listen_explicit_v7) sticks and is
     * never overridden again. Until the offline wake model is
     * downloaded in settings, BIXBY_WAKE falls back to the
     * recognizer wake loop (screen on), so he never goes deaf.
     */
    fun listenMode(ctx: Context): ListenMode {
        val p = prefs(ctx)
        if (!p.getBoolean("listen_default_v7", false) &&
            !p.getBoolean("listen_explicit_v7", false)
        ) {
            p.edit()
                .putString("listen_mode", ListenMode.BIXBY_WAKE.name)
                .putBoolean("listen_default_v7", true)
                .putBoolean("listen_default_notice_v7", true)
                .putBoolean("listen_default_v6", true)
                .putBoolean("listen_default_v5", true)
                .putBoolean("listen_default_notice_v6", false)
                .remove("listen_default_notice_v5")
                .apply()
            return ListenMode.BIXBY_WAKE
        }
        val saved = p.getString("listen_mode", null)
            ?: return ListenMode.BIXBY_WAKE
        val mode = try { ListenMode.valueOf(saved) } catch (_: Exception) {
            ListenMode.BIXBY_WAKE
        }
        return when (mode) {
            ListenMode.LOW_BATTERY, ListenMode.ALWAYS -> ListenMode.WAKE_X
            else -> mode
        }
    }

    /** True once, after v7 switched the default to Bixby wake. */
    fun consumeListenDefaultNotice(ctx: Context): Boolean {
        val p = prefs(ctx)
        val show = p.getBoolean("listen_default_notice_v7", false)
        if (show) p.edit().putBoolean("listen_default_notice_v7", false).apply()
        return show
    }

    /** Explicit user choice in settings — sticks across updates. */
    fun setListenMode(ctx: Context, mode: ListenMode) =
        prefs(ctx).edit()
            .putString("listen_mode", mode.name)
            .putBoolean("listen_default_v7", true)
            .putBoolean("listen_explicit_v7", true)
            .putBoolean("listen_default_v6", true)
            .putBoolean("listen_explicit_v6", true)
            .putBoolean("listen_default_v5", true)
            .putBoolean("listen_explicit_v5", true)
            .putBoolean("listen_default_notice_v7", false)
            .putBoolean("listen_default_notice_v6", false)
            .remove("listen_default_notice_v5")
            .apply()

    /** Bixby wake with the screen off (default ON, like Bixby).
     *  Costs more battery than screen-on only; the wake engine
     *  still pauses at <=20% unplugged with the screen off. */
    fun wakeScreenOff(ctx: Context): Boolean =
        prefs(ctx).getBoolean("wake_screen_off", true)
    fun setWakeScreenOff(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("wake_screen_off", on).apply()

    /** Bixby wake sensitivity: 0 low (fewer false wakes),
     *  1 normal (default), 2 high (catches quiet/far "Nova"). */
    fun wakeSensitivity(ctx: Context): Int =
        prefs(ctx).getInt("wake_sensitivity", 1).coerceIn(0, 2)
    fun setWakeSensitivity(ctx: Context, level: Int) =
        prefs(ctx).edit()
            .putInt("wake_sensitivity", level.coerceIn(0, 2)).apply()

    // ---- voiceprint (experimental speaker check, local only) ----
    fun voicePrint(ctx: Context): String = prefs(ctx).getString("voice_print", "") ?: ""
    fun setVoicePrint(ctx: Context, serialized: String) =
        prefs(ctx).edit().putString("voice_print", serialized).apply()
    fun clearVoicePrint(ctx: Context) =
        prefs(ctx).edit().remove("voice_print")
            .putBoolean("only_my_voice", false).apply()
    fun hasVoicePrint(ctx: Context): Boolean = voicePrint(ctx).isNotBlank()

    /**
     * "Only my voice" gate is PAUSED. On Isaac's Galaxy S9 a second
     * AudioRecord beside SpeechRecognizer fights for the microphone
     * and can stop him hearing/answering. Enrollment data is kept,
     * but no live speaker gate runs and no parallel capture starts.
     */
    fun onlyMyVoice(ctx: Context): Boolean = false
    fun setOnlyMyVoice(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("only_my_voice", false).apply()

    /** While settings enrolls his voice, the overlay must not listen. */
    fun setEnrollPauseUntil(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("enroll_pause_until", at).apply()
    fun enrollPauseUntil(ctx: Context): Long =
        prefs(ctx).getLong("enroll_pause_until", 0L)

    // ---- wake diagnostics for the settings status line ----
    fun setWakeError(ctx: Context, what: String, at: Long) =
        prefs(ctx).edit().putString("wake_last_error", what)
            .putLong("wake_last_error_at", at).apply()
    fun wakeError(ctx: Context): String = prefs(ctx).getString("wake_last_error", "") ?: ""
    fun wakeErrorAt(ctx: Context): Long = prefs(ctx).getLong("wake_last_error_at", 0L)
    fun setWakeHeardAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("wake_last_heard_at", at).apply()
    fun wakeHeardAt(ctx: Context): Long = prefs(ctx).getLong("wake_last_heard_at", 0L)
    fun setWakeSessionAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("wake_last_session_at", at).apply()
    fun wakeSessionAt(ctx: Context): Long = prefs(ctx).getLong("wake_last_session_at", 0L)

    // ---- reply style (free-talk human mode; default HUMAN) ----
    /** How chat/question replies sound. HUMAN (default): natural
     *  conversation, 2-5 sentences, light humour/emotion, a
     *  follow-up question sometimes. SHORT: quick 1-3 sentence
     *  answers. Commands always get short confirmations either
     *  way — this only changes brain chat. Settings toggle. */
    enum class ReplyStyle { HUMAN, SHORT }

    fun replyStyle(ctx: Context): ReplyStyle {
        val saved = prefs(ctx).getString("reply_style", null)
            ?: return ReplyStyle.HUMAN
        return try { ReplyStyle.valueOf(saved) }
        catch (_: Exception) { ReplyStyle.HUMAN }
    }

    fun setReplyStyle(ctx: Context, style: ReplyStyle) =
        prefs(ctx).edit().putString("reply_style", style.name).apply()

    // ---- learning (Siri-like memory; default ON, Isaac can stop it) ----
    fun learningOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("learning_on", true)
    fun setLearningOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("learning_on", on).apply()

    /** Morning greeting: once per day (yyyy-MM-dd of last one). */
    fun lastMorningGreetingDay(ctx: Context): String =
        prefs(ctx).getString("morning_greeting_day", "") ?: ""
    fun setLastMorningGreetingDay(ctx: Context, day: String) =
        prefs(ctx).edit().putString("morning_greeting_day", day).apply()

    /** Low-battery voice warning: "yyyy-MM-dd:bucket" last warned. */
    fun lastLowBatteryWarn(ctx: Context): String =
        prefs(ctx).getString("low_battery_warn", "") ?: ""
    fun setLastLowBatteryWarn(ctx: Context, value: String) =
        prefs(ctx).edit().putString("low_battery_warn", value).apply()

    // ---- notification awareness (WhatsApp/Instagram/…) ----
    // Isaac turns on notification access once in Android
    // settings; these toggles pick which apps xs announces.
    // WhatsApp + Instagram on by default (what he asked for),
    // Messenger + Telegram off until he ticks them. Voice
    // announcements can be switched to caption-only. Snooze is
    // set by voice ("snooze") for 30 minutes.
    fun notifVoiceOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("notif_voice_on", true)
    fun setNotifVoiceOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("notif_voice_on", on).apply()
    fun notifWhatsApp(ctx: Context): Boolean =
        prefs(ctx).getBoolean("notif_whatsapp", true)
    fun setNotifWhatsApp(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("notif_whatsapp", on).apply()
    fun notifInstagram(ctx: Context): Boolean =
        prefs(ctx).getBoolean("notif_instagram", true)
    fun setNotifInstagram(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("notif_instagram", on).apply()
    fun notifMessenger(ctx: Context): Boolean =
        prefs(ctx).getBoolean("notif_messenger", false)
    fun setNotifMessenger(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("notif_messenger", on).apply()
    fun notifTelegram(ctx: Context): Boolean =
        prefs(ctx).getBoolean("notif_telegram", false)
    fun setNotifTelegram(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("notif_telegram", on).apply()
    fun notifSnoozeUntil(ctx: Context): Long =
        prefs(ctx).getLong("notif_snooze_until", 0L)
    fun setNotifSnoozeUntil(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("notif_snooze_until", at).apply()

    // ---- eyes (camera + screen vision; on by default, ----
    // command-only: camera opens only when Isaac asks, the
    // photo is deleted after looking, screen text is masked
    // before Gemini sees it, screenshots are memory-only and
    // Android 11+; a password field on screen blocks them).
    fun eyesCameraOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("eyes_camera_on", true)
    fun setEyesCameraOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("eyes_camera_on", on).apply()
    fun eyesScreenOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("eyes_screen_on", true)
    fun setEyesScreenOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("eyes_screen_on", on).apply()
    fun eyesScreenshotOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("eyes_screenshot_on", true)
    fun setEyesScreenshotOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("eyes_screenshot_on", on).apply()

    // ---- Jarvis pack (briefing/routines, translate/German,
    // money guard, call helper, location, video, PC link,
    // news/football). Each feature has its own toggle, all on
    // by default; location + call also need Android permissions
    // Isaac grants in settings. PC IP is typed by Isaac only.
    fun jarvisBriefing(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis_briefing", true)
    fun setJarvisBriefing(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_briefing", on).apply()
    fun jarvisRoutines(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis_routines", true)
    fun setJarvisRoutines(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_routines", on).apply()
    fun jarvisTranslate(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis_translate", true)
    fun setJarvisTranslate(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_translate", on).apply()
    fun jarvisGerman(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis_german", true)
    fun setJarvisGerman(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_german", on).apply()
    fun jarvisMoney(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis_money", true)
    fun setJarvisMoney(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_money", on).apply()
    fun jarvisCall(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis_call", true)
    fun setJarvisCall(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_call", on).apply()
    fun jarvisLocation(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis_location", true)
    fun setJarvisLocation(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_location", on).apply()
    fun jarvisVideo(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis_video", true)
    fun setJarvisVideo(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_video", on).apply()
    fun jarvisPc(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis_pc", true)
    fun setJarvisPc(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_pc", on).apply()
    fun jarvisNews(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis_news", true)
    fun setJarvisNews(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_news", on).apply()
    fun pcIp(ctx: Context): String =
        prefs(ctx).getString("pc_ip", "") ?: ""
    fun setPcIp(ctx: Context, ip: String) =
        prefs(ctx).edit().putString("pc_ip", ip.trim()).apply()
    fun pcPort(ctx: Context): Int =
        prefs(ctx).getInt("pc_port", 8765)
    fun setPcPort(ctx: Context, port: Int) =
        prefs(ctx).edit().putInt("pc_port", port).apply()
    /** Home for location reminders; stored as floats, coarse. */
    fun homeLat(ctx: Context): Float =
        prefs(ctx).getFloat("home_lat", 0f)
    fun homeLon(ctx: Context): Float =
        prefs(ctx).getFloat("home_lon", 0f)
    fun hasHome(ctx: Context): Boolean =
        prefs(ctx).contains("home_lat")
    fun setHome(ctx: Context, lat: Double, lon: Double) =
        prefs(ctx).edit()
            .putFloat("home_lat", lat.toFloat())
            .putFloat("home_lon", lon.toFloat()).apply()
    fun gameModeQuiet(ctx: Context): Boolean =
        prefs(ctx).getBoolean("game_mode_quiet", false)
    fun setGameModeQuiet(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("game_mode_quiet", on).apply()

    // ---- Jarvis wave 2 (prayer, focus, money diary, shopping,
    // cooking, health, workout, mood, tutor, journal, people,
    // system, proactive). Own toggle each; health reminders
    // default OFF (they speak on a timer), the rest on.
    // Prayer reminder announces at prayer time when screen on.
    fun jarvis2Prayer(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_prayer", true)
    fun setJarvis2Prayer(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_prayer", on).apply()
    fun jarvis2PrayerReminder(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_prayer_reminder", true)
    fun setJarvis2PrayerReminder(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("jarvis2_prayer_reminder", on).apply()
    fun jarvis2Focus(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_focus", true)
    fun setJarvis2Focus(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_focus", on).apply()
    fun jarvis2MoneyDiary(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_money_diary", true)
    fun setJarvis2MoneyDiary(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("jarvis2_money_diary", on).apply()
    fun jarvis2Shopping(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_shopping", true)
    fun setJarvis2Shopping(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_shopping", on).apply()
    fun jarvis2Cooking(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_cooking", true)
    fun setJarvis2Cooking(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_cooking", on).apply()
    fun jarvis2Health(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_health", false)
    fun setJarvis2Health(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_health", on).apply()
    fun jarvis2Workout(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_workout", true)
    fun setJarvis2Workout(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_workout", on).apply()
    fun jarvis2Mood(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_mood", true)
    fun setJarvis2Mood(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_mood", on).apply()
    fun jarvis2Tutor(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_tutor", true)
    fun setJarvis2Tutor(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_tutor", on).apply()
    fun jarvis2Journal(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_journal", true)
    fun setJarvis2Journal(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_journal", on).apply()
    fun jarvis2People(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_people", true)
    fun setJarvis2People(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_people", on).apply()
    fun jarvis2System(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_system", true)
    fun setJarvis2System(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis2_system", on).apply()
    fun jarvis2Proactive(ctx: Context): Boolean =
        prefs(ctx).getBoolean("jarvis2_proactive", true)
    fun setJarvis2Proactive(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("jarvis2_proactive", on).apply()
    /** SOS contact number, typed by Isaac in settings only.
     *  SOS opens the dialer prefilled after his spoken yes;
     *  xs never auto-calls. */
    fun sosNumber(ctx: Context): String =
        prefs(ctx).getString("sos_number", "") ?: ""
    fun setSosNumber(ctx: Context, number: String) =
        prefs(ctx).edit()
            .putString("sos_number", number.trim()).apply()

    // ---- hearing language + brain speed (accent fix 2026-12-18) ----
    /** Which language the recognizer listens in. AUTO (default):
     *  starts English (US) and rotates English (UK) -> Arabic
     *  (Morocco) -> French only when a session clearly heard
     *  speech but matched nothing, or the language is missing —
     *  silent cycles never rotate, so always-hear stays stable.
     *  Voice: "listen in arabic/french/english". */
    enum class ListenLanguage(val tag: String, val label: String) {
        AUTO("en-US", "Auto (English, then UK/Arabic/French on failure)"),
        EN_US("en-US", "English (US)"),
        EN_UK("en-GB", "English (UK)"),
        ARABIC("ar-MA", "Arabic (Morocco)"),
        FRENCH("fr-FR", "French")
    }

    fun listenLanguage(ctx: Context): ListenLanguage {
        val saved = prefs(ctx).getString("listen_language", null)
            ?: return ListenLanguage.AUTO
        return try { ListenLanguage.valueOf(saved) }
        catch (_: Exception) { ListenLanguage.AUTO }
    }

    fun setListenLanguage(ctx: Context, lang: ListenLanguage) =
        prefs(ctx).edit().putString("listen_language", lang.name).apply()

    /** Reasoning budget (smart layer 2026-12-19). FAST:
     *  shortest prompt, Hydrogen LOW thinking, no critic pass
     *  — quickest, cheapest. BALANCED (default): full bro
     *  brain, MEDIUM thinking, hard questions get deeper
     *  thinking + a critic self-check pass. MAX_SMART: HIGH
     *  thinking and the critic on every hard question —
     *  smartest, slowest, most free-quota. Voice: "fast mode"
     *  / "balanced mode" / "max smart mode". */
    enum class ReasoningBudget { FAST, BALANCED, MAX_SMART }

    fun reasoningBudget(ctx: Context): ReasoningBudget {
        val saved = prefs(ctx).getString("reasoning_budget", null)
        if (saved != null) {
            return try { ReasoningBudget.valueOf(saved) }
            catch (_: Exception) { ReasoningBudget.BALANCED }
        }
        // Migrate the old Answer-speed choice once: an explicit
        // old FAST stays FAST; old SMART becomes BALANCED (the
        // critic is new quota spend, never silently MAX).
        return when (prefs(ctx).getString("brain_speed", null)) {
            "FAST" -> ReasoningBudget.FAST
            else -> ReasoningBudget.BALANCED
        }
    }

    fun setReasoningBudget(ctx: Context, budget: ReasoningBudget) =
        prefs(ctx).edit()
            .putString("reasoning_budget", budget.name).apply()

    /** Critic self-check on hard questions (default on). The
     *  daily cap is the quota guard: each check is one extra
     *  free-Gemini call, only ever on hard questions. */
    fun smartSelfCheckOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("smart_self_check_on", true)
    fun setSmartSelfCheckOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("smart_self_check_on", on).apply()
    fun smartSelfCheckDailyCap(ctx: Context): Int =
        prefs(ctx).getInt("smart_self_check_cap", 20)
    fun setSmartSelfCheckDailyCap(ctx: Context, cap: Int) =
        prefs(ctx).edit()
            .putInt("smart_self_check_cap", cap).apply()

    /** Generic agent fallback: unknown commands are planned
     *  by Gemini into tool steps and executed via phone
     *  control, dangerous steps confirmed. Default on. */
    fun agentOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("agent_on", true)
    fun setAgentOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("agent_on", on).apply()

    // ---- sentry mode + multi-task (2026-12-19) ----
    /** Sentry armed state persists across service restarts. */
    fun sentryArmed(ctx: Context): Boolean =
        prefs(ctx).getBoolean("sentry_armed", false)
    fun setSentryArmed(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("sentry_armed", on).apply()
    /** Loud alarm on sentry trigger (default on). */
    fun sentryAlarm(ctx: Context): Boolean =
        prefs(ctx).getBoolean("sentry_alarm", true)
    fun setSentryAlarm(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("sentry_alarm", on).apply()
    /** Front photo on sentry trigger (default on; still needs
     *  the CAMERA permission Isaac grants in settings). */
    fun sentryPhoto(ctx: Context): Boolean =
        prefs(ctx).getBoolean("sentry_photo", true)
    fun setSentryPhoto(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("sentry_photo", on).apply()
    fun sentryLastAlertAt(ctx: Context): Long =
        prefs(ctx).getLong("sentry_last_alert_at", 0L)
    fun setSentryLastAlertAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("sentry_last_alert_at", at).apply()
    /** Isaac's OWN Telegram bot token + chat id, typed by him
     *  in settings only. Empty default = sentry alerts stay
     *  on the phone. Never hardcoded, never logged. */
    fun telegramBotToken(ctx: Context): String =
        prefs(ctx).getString("telegram_bot_token", "") ?: ""
    fun setTelegramBotToken(ctx: Context, token: String) =
        prefs(ctx).edit().putString(
            "telegram_bot_token",
            token.filterNot { it.isWhitespace() }).apply()
    fun telegramChatId(ctx: Context): String =
        prefs(ctx).getString("telegram_chat_id", "") ?: ""
    fun setTelegramChatId(ctx: Context, id: String) =
        prefs(ctx).edit()
            .putString("telegram_chat_id", id.trim()).apply()
    /** Multi-task: several commands in one breath run in
     *  order. Default on; every segment must be a command. */
    fun multiTaskOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("multi_task_on", true)
    fun setMultiTaskOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("multi_task_on", on).apply()

    // ---- usage patterns (2026-12-19) ----
    /** Watch foreground apps to learn routines. Default on
     *  (Isaac asked for it); banking/password apps excluded,
     *  everything local. Also respects the learning switch. */
    fun usageWatchOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("usage_watch_on", true)
    fun setUsageWatchOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("usage_watch_on", on).apply()
    /** Proactive "you usually open X now" suggestion.
     *  Default on, suggestion only — opening needs his yes. */
    fun usageSuggestOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("usage_suggest_on", true)
    fun setUsageSuggestOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("usage_suggest_on", on).apply()
    /** Speak the suggestion (true) or caption only (false). */
    fun usageSuggestSpeak(ctx: Context): Boolean =
        prefs(ctx).getBoolean("usage_suggest_speak", true)
    fun setUsageSuggestSpeak(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("usage_suggest_speak", on).apply()
    /** Auto-open the predicted usual app at its usual time.
     *  Default OFF — only Isaac's explicit switch turns it on;
     *  banking/password apps are never auto-opened. */
    fun usageAutoOpen(ctx: Context): Boolean =
        prefs(ctx).getBoolean("usage_auto_open", false)
    fun setUsageAutoOpen(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("usage_auto_open", on).apply()

    // ---- offline-first (2026-12-19) ----
    /** Forced offline: local commands only, research queued
     *  even if internet exists. Default OFF — auto-detect
     *  no-network already queues. */
    fun offlineMode(ctx: Context): Boolean =
        prefs(ctx).getBoolean("offline_mode", false)
    fun setOfflineMode(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("offline_mode", on).apply()
    /** Queue research questions while offline and answer
     *  them automatically when internet returns. */
    fun queueResearch(ctx: Context): Boolean =
        prefs(ctx).getBoolean("queue_research", true)
    fun setQueueResearch(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("queue_research", on).apply()
    /** Reuse cached brain answers offline. */
    fun answerCacheOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("answer_cache_on", true)
    fun setAnswerCacheOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("answer_cache_on", on).apply()

    // ---- unlock companion + scroll guard (2026-12-20) ----
    /** Talk on unlock: varied greeting + one real suggestion
     *  + "what do you want to do?", then listen. Default ON
     *  (Isaac asked for it), cooldown below stops annoyance. */
    fun unlockCompanionOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("unlock_companion_on", true)
    fun setUnlockCompanionOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("unlock_companion_on", on).apply()
    /** On unlock, summarise queued WhatsApp/Instagram first
     *  ("want to check?") before the normal greeting. */
    fun unlockNotifCheckOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("unlock_notif_check_on", true)
    fun setUnlockNotifCheckOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("unlock_notif_check_on", on).apply()
    /** Greeting cooldown minutes: 0 = every unlock, 30 / 120,
     *  -1 = morning briefing only. Default 30. */
    fun unlockGreetFreqMin(ctx: Context): Int =
        prefs(ctx).getInt("unlock_greet_freq_min", 30)
    fun setUnlockGreetFreqMin(ctx: Context, minutes: Int) =
        prefs(ctx).edit()
            .putInt("unlock_greet_freq_min", minutes).apply()
    /** Proactive suggestion inside the unlock greeting
     *  (reminder / usual app / battery / scroll / German). */
    fun companionSuggestions(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_suggestions", true)
    fun setCompanionSuggestions(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_suggestions", on).apply()
    /** Scroll guard: kind nudges at 15/30/45 min continuous
     *  Instagram/TikTok/YouTube (10/20/30 in focus). */
    fun scrollGuardOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("scroll_guard_on", true)
    fun setScrollGuardOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("scroll_guard_on", on).apply()
    /** Speak scroll nudges (true) or caption only (false). */
    fun scrollGuardVoice(ctx: Context): Boolean =
        prefs(ctx).getBoolean("scroll_guard_voice", true)
    fun setScrollGuardVoice(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("scroll_guard_voice", on).apply()
    /** Evening scroll report once (21:00-22:30, heavy days). */
    fun scrollDailyReport(ctx: Context): Boolean =
        prefs(ctx).getBoolean("scroll_daily_report", true)
    fun setScrollDailyReport(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("scroll_daily_report", on).apply()

    /** Daily plan: 3 goals, morning ask + evening check. */
    fun companionDailyPlan(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_daily_plan", true)
    fun setCompanionDailyPlan(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_daily_plan", on).apply()
    /** Mood tone: last logged mood colours greetings. */
    fun companionMoodTone(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_mood_tone", true)
    fun setCompanionMoodTone(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_mood_tone", on).apply()
    /** German/Django bite when a scroll app opens. */
    fun companionLearnBeforeScroll(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_learn_scroll", true)
    fun setCompanionLearnBeforeScroll(
        ctx: Context, on: Boolean
    ) = prefs(ctx).edit()
        .putBoolean("companion_learn_scroll", on).apply()
    /** Weekly-spend warning when a shopping app opens. */
    fun companionMoneyGuard(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_money_guard", true)
    fun setCompanionMoneyGuard(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_money_guard", on).apply()
    /** Prayer heads-up 10 min before (cached times). */
    fun companionPrayerNudge(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_prayer_nudge", true)
    fun setCompanionPrayerNudge(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_prayer_nudge", on).apply()
    /** Water every 2h + posture every 1h, daytime screen-on. */
    fun companionBodyNudges(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_body_nudges", true)
    fun setCompanionBodyNudges(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_body_nudges", on).apply()
    /** Night recap + tomorrow first step, once 21:00-23:00. */
    fun companionNightRecap(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_night_recap", true)
    fun setCompanionNightRecap(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_night_recap", on).apply()

    /** Reel coach: save ideas, hook/caption by voice. */
    fun companionReelCoach(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_reel_coach", true)
    fun setCompanionReelCoach(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_reel_coach", on).apply()
    /** Shop helper: price compare + should-I-buy verdicts. */
    fun companionShopHelper(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_shop_helper", true)
    fun setCompanionShopHelper(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_shop_helper", on).apply()
    /** Family: birthday + call reminders, gift ideas. */
    fun companionFamily(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_family", true)
    fun setCompanionFamily(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_family", on).apply()
    /** Health: steps, sleep log, workout coach nudges. */
    fun companionHealth(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_health", true)
    fun setCompanionHealth(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_health", on).apply()
    /** Security: scam link warnings + permission alerts. */
    fun companionSecurity(ctx: Context): Boolean =
        prefs(ctx).getBoolean("companion_security", true)
    fun setCompanionSecurity(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("companion_security", on).apply()

    // ---- alive + quiet genius (2026-12-20) ----
    /** Alive personality: moods/energy, jokes, yesterday
     *  memory, praise, tired-gentle mode. Default ON. */
    fun aliveOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("alive_on", true)
    fun setAliveOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("alive_on", on).apply()
    /** Quiet genius: proactive only at golden moments
     *  (value score >= 70, max 3/day, 90-min cooldown). */
    fun quietGeniusOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("quiet_genius_on", true)
    fun setQuietGeniusOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("quiet_genius_on", on).apply()
    /** Daily money lead + ready pitch (local, never sends). */
    fun aliveMoneyMaker(ctx: Context): Boolean =
        prefs(ctx).getBoolean("alive_money_maker", true)
    fun setAliveMoneyMaker(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("alive_money_maker", on).apply()
    /** Scroll swap streak (German/video/code minutes). */
    fun aliveScrollSwap(ctx: Context): Boolean =
        prefs(ctx).getBoolean("alive_scroll_swap", true)
    fun setAliveScrollSwap(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("alive_scroll_swap", on).apply()

    // ---- max automation (2026-12-20) ----
    /** Master switch: routines, drafts, research, post
     *  reminders, daily queue. Send/post/pay/delete always
     *  stop for Isaac's spoken yes, switch or not. */
    fun automationOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("automation_on", true)
    fun setAutomationOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("automation_on", on).apply()
    /** Voice routines: create / run / list / delete. */
    fun automationRoutines(ctx: Context): Boolean =
        prefs(ctx).getBoolean("automation_routines", true)
    fun setAutomationRoutines(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("automation_routines", on).apply()
    /** Suggest a reply draft on new messages; yes sends. */
    fun automationAutoReply(ctx: Context): Boolean =
        prefs(ctx).getBoolean("automation_auto_reply", true)
    fun setAutomationAutoReply(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("automation_auto_reply", on).apply()
    /** Research on YouTube/Instagram: open, search, tap,
     *  scroll, read screen, summarise, save idea. */
    fun automationResearch(ctx: Context): Boolean =
        prefs(ctx).getBoolean("automation_research", true)
    fun setAutomationResearch(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("automation_research", on).apply()
    /** Schedule post reminders by voice. */
    fun automationPostReminders(ctx: Context): Boolean =
        prefs(ctx).getBoolean("automation_post_reminders", true)
    fun setAutomationPostReminders(
        ctx: Context, on: Boolean
    ) = prefs(ctx).edit()
        .putBoolean("automation_post_reminders", on).apply()
    /** Daily task queue: add tasks, run them in order. */
    fun automationTaskQueue(ctx: Context): Boolean =
        prefs(ctx).getBoolean("automation_task_queue", true)
    fun setAutomationTaskQueue(ctx: Context, on: Boolean) =
        prefs(ctx).edit()
            .putBoolean("automation_task_queue", on).apply()

    fun notes(ctx: Context): String = prefs(ctx).getString("notes", "") ?: ""
    fun addNote(ctx: Context, note: String) {
        val old = notes(ctx)
        val next = if (old.isEmpty()) note else "$old\n$note"
        prefs(ctx).edit().putString("notes", next).apply()
    }
    fun clearNotes(ctx: Context) =
        prefs(ctx).edit().remove("notes").apply()
}
