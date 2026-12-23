package com.jinxxs.phonecat

import android.content.Context
import android.content.SharedPreferences

/** Local storage only. The Gemini key lives here, entered by the user in the app.
 *  It is never hardcoded, never logged, never sent anywhere except Google's API. */
object Prefs {
    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("xs_phone_cat", Context.MODE_PRIVATE)

    fun geminiKey(ctx: Context): String = prefs(ctx).getString("gemini_key", "") ?: ""
    fun setGeminiKey(ctx: Context, key: String) =
        // Strip ALL whitespace: a pasted key with a line-break/space inside
        // fails auth (401) even though it looks right in the box.
        prefs(ctx).edit().putString("gemini_key", key.filterNot { it.isWhitespace() }).apply()

    /** Assistant wake/display name: "Bro" is primary.
     *  "Nova" remains a hidden wake alias. One-time
     *  migration: a saved legacy name (Nova/Siri/x/xs or
     *  none) becomes "Bro"; a later explicit rename in
     *  settings sticks. Stored key/memory are untouched. */
    fun assistantName(ctx: Context): String {
        val p = prefs(ctx)
        if (!p.getBoolean("bro_name_v1", false)) {
            val saved = p.getString("assistant_name", null)
            val legacy = saved.isNullOrBlank() ||
                saved.equals("Nova", ignoreCase = true) ||
                saved.equals("Siri", ignoreCase = true) ||
                saved.equals("x", ignoreCase = true) ||
                saved.equals("xs", ignoreCase = true)
            val migrated = if (legacy) "Bro" else saved!!
            p.edit().putString("assistant_name", migrated)
                .putBoolean("bro_name_v1", true).apply()
            return migrated
        }
        return p.getString("assistant_name", "Bro")
            ?.ifBlank { "Bro" } ?: "Bro"
    }
    fun setAssistantName(ctx: Context, name: String) =
        prefs(ctx).edit().putString(
            "assistant_name", name.trim().ifBlank { "Bro" })
            .putBoolean("bro_name_v1", true).apply()

    /** The user's own name, learned at first run or in
     *  settings. Empty until known; Bro never assumes one.
     *  Existing installs keep their stored key/memory; if a
     *  name is already in learned memory, OverlayService
     *  migrates it here on first start. */
    // Correction 2026-12-23: he told Bro "call me Rais" —
    // the name was right, Edge just pronounced it "Rice".
    // Preferred/display name is Rais (pronounced rah-EES;
    // VoiceHelper respells it for speech only). Recognizer
    // mishearings of it, and the earlier Isaac mapping from
    // .10, migrate to Rais on upgrade. Fresh installs still
    // ask their name — no personal default for other users.
    fun normalizeUserName(raw: String): String {
        val n = raw.trim().trim('.', '!', '?').take(40)
        return if (n.lowercase() in setOf(
                "rice", "rais", "raïs", "ra'is", "ra’is",
                "raees", "rayis", "reiss", "ryce", "raice",
                "isaac", "mustapha rais", "mustapha rice",
                "mustapha isaac")
        ) "Rais" else n
    }
    fun userName(ctx: Context): String =
        normalizeUserName(prefs(ctx).getString("user_name", "") ?: "")
    fun setUserName(ctx: Context, name: String) =
        prefs(ctx).edit().putString(
            "user_name", normalizeUserName(name)).apply()

    /** First-run introduction completed (name + favourite
     *  apps asked once; skipping also completes it). */
    fun introDone(ctx: Context): Boolean =
        prefs(ctx).getBoolean("intro_done_v1", false)
    fun setIntroDone(ctx: Context, done: Boolean) =
        prefs(ctx).edit().putBoolean("intro_done_v1", done).apply()

    /** Explicit consent for a Bro session: microphone listening
     *  plus screen reading/actions through phone control while
     *  the session is active. Starting a session is still a
     *  separate tap every time; consent alone never starts the
     *  microphone or screen session. */
    fun sessionConsent(ctx: Context): Boolean =
        prefs(ctx).getBoolean("session_consent_v1", false)
    fun setSessionConsent(ctx: Context, consent: Boolean) =
        prefs(ctx).edit()
            .putBoolean("session_consent_v1", consent).apply()

    /** Favourite apps named at first run / in settings,
     *  stored one per line in the order given. */
    fun favouriteApps(ctx: Context): List<String> =
        (prefs(ctx).getString("favourite_apps", "") ?: "")
            .lines().map { it.trim() }.filter { it.isNotBlank() }
    fun setFavouriteApps(ctx: Context, apps: List<String>) =
        prefs(ctx).edit().putString(
            "favourite_apps",
            apps.map { it.trim() }.filter { it.isNotBlank() }
                .distinct().take(8).joinToString("\n")
        ).apply()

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

    /** Floating orb position (px, top-left). -1 = default
     *  (right side, above the bottom). Dragging the orb
     *  outside the app saves where the user left it. */
    fun orbX(ctx: Context): Int =
        prefs(ctx).getInt("orb_x", -1)
    fun orbY(ctx: Context): Int =
        prefs(ctx).getInt("orb_y", -1)
    fun setOrbPos(ctx: Context, x: Int, y: Int) =
        prefs(ctx).edit().putInt("orb_x", x)
            .putInt("orb_y", y).apply()

    fun lastUpdateCheckAt(ctx: Context): Long =
        prefs(ctx).getLong("last_update_check_at", 0L)
    fun setLastUpdateCheckAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("last_update_check_at", at).apply()

    /** Last spoken greeting (epoch ms); greeting is max once per 6 hours. */
    fun lastGreetingAt(ctx: Context): Long = prefs(ctx).getLong("last_greeting_at", 0L)
    fun setLastGreetingAt(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("last_greeting_at", at).apply()

    /** Chosen phone-TTS voice name; empty = auto-pick the best English voice. */
    fun voiceName(ctx: Context): String = prefs(ctx).getString("voice_name", "") ?: ""
    fun setVoiceName(ctx: Context, name: String) =
        prefs(ctx).edit().putString("voice_name", name).apply()

    /** Voice: Edge Andrew ONLY.
     *  Gemini cloud voice removed (crash/quota path gone);
     *  phone TTS is emergency only if Edge fails. No voice
     *  picker: any old saved Edge voice is ignored. */
    fun edgeVoiceName(ctx: Context): String {
        if (!prefs(ctx).getBoolean("edge_andrew_only_v1", false)) {
            prefs(ctx).edit()
                .putBoolean("edge_andrew_only_v1", true)
                .putString("edge_voice_name", EdgeTts.DEFAULT_VOICE)
                .remove("voice_mode")
                .remove("cloud_voice_name")
                .apply()
        }
        return EdgeTts.DEFAULT_VOICE // en-US-AndrewNeural
    }

    /** How Bro listens. BIXBY_WAKE (default): a small
     *  offline keyword spotter (Vosk grammar, energy-gated)
     *  hears only "Bro", then the normal recognizer opens
     *  for the command. ALWAYS_HEAR: continuous recognizer.
     *  WAKE_X: recognizer loop, only "Bro ..." phrases
     *  count. TAP_ONLY: mic only on tap. Enum names are
     *  kept for migration. */
    enum class ListenMode {
        BIXBY_WAKE, ALWAYS_HEAR, WAKE_X, TAP_ONLY, LOW_BATTERY, ALWAYS
    }

    /**
     * Legacy migration: first read forces BIXBY_WAKE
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

    /** True once, after the default switched to wake-word mode. */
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

    /** Wake word with the screen off (default ON).
     *  Costs more battery than screen-on only; the wake engine
     *  still pauses at <=20% unplugged with the screen off. */
    fun wakeScreenOff(ctx: Context): Boolean =
        prefs(ctx).getBoolean("wake_screen_off", true)
    fun setWakeScreenOff(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("wake_screen_off", on).apply()

    /** Wake sensitivity: 0 low (fewer false wakes),
     *  1 normal (default), 2 high (catches quiet/far "Bro"). */
    fun wakeSensitivity(ctx: Context): Int =
        prefs(ctx).getInt("wake_sensitivity", 1).coerceIn(0, 2)
    fun setWakeSensitivity(ctx: Context, level: Int) =
        prefs(ctx).edit()
            .putInt("wake_sensitivity", level.coerceIn(0, 2)).apply()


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

    // ---- learning (memory; default ON, user can stop it) ----
    fun learningOn(ctx: Context): Boolean =
        prefs(ctx).getBoolean("learning_on", true)
    fun setLearningOn(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("learning_on", on).apply()

    /** Low-battery warning bucket last shown (yyyy-MM-dd:bucket). */
    fun lastLowBatteryWarn(ctx: Context): String =
        prefs(ctx).getString("low_battery_warn", "") ?: ""
    fun setLastLowBatteryWarn(ctx: Context, value: String) =
        prefs(ctx).edit().putString("low_battery_warn", value).apply()

    // ---- hearing language + brain speed (accent fix 2026-12-18) ----
    /** Which language the recognizer listens in. AUTO (default):
     *  starts English (US) and rotates English (UK) -> Arabic
     *  -> French only when a session clearly heard
     *  speech but matched nothing, or the language is missing —
     *  silent cycles never rotate, so always-hear stays stable.
     *  Voice: "listen in arabic/french/english". */
    enum class ListenLanguage(val tag: String, val label: String) {
        AUTO("en-US", "Auto (English, then UK/Arabic/French on failure)"),
        EN_US("en-US", "English (US)"),
        EN_UK("en-GB", "English (UK)"),
        ARABIC("ar", "Arabic"),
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
     *  — quickest, cheapest. BALANCED (default): full Bro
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

    fun notes(ctx: Context): String = prefs(ctx).getString("notes", "") ?: ""
    fun addNote(ctx: Context, note: String) {
        val old = notes(ctx)
        val next = if (old.isEmpty()) note else "$old\n$note"
        prefs(ctx).edit().putString("notes", next).apply()
    }
    fun clearNotes(ctx: Context) =
        prefs(ctx).edit().remove("notes").apply()
}
