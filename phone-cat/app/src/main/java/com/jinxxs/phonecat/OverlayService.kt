package com.jinxxs.phonecat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

/**
 * Floating blue cat, voice only — no buttons, no panel.
 *  - Tap the cat        -> he listens (Siri glow + waveform). Tap again -> stop.
 *  - Drag               -> move him.
 *  - Long-press         -> open settings (key / voice / permissions live there).
 *  - Wake word "xs"     -> per settings: tap only / low-battery always
 *                          listen (offline, screen-on, battery-gated) /
 *                          always listen.
 * A small caption under the cat shows what he heard/said, then fades away.
 */
class OverlayService : Service(), TextToSpeech.OnInitListener {

    private lateinit var wm: WindowManager
    private lateinit var catView: SiriCatView
    private lateinit var catParams: WindowManager.LayoutParams
    private var caption: TextView? = null
    private var captionParams: WindowManager.LayoutParams? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var cloudTts: GeminiTts
    private lateinit var edgeTts: EdgeTts
    private lateinit var googleTts: GoogleTts
    private lateinit var kokoroTts: KokoroTts
    private var recognizer: SpeechRecognizer? = null
    private var listeningForCommand = false
    private var destroyed = false
    private val handler = Handler(Looper.getMainLooper())

    // Wake-loop state. The mic must NOT reopen constantly: one recognizer,
    // one pending restart, backoff between listens, paused while busy.
    private var recognizerBusy = false      // a listen session is active
    private var suppressNextError = false   // error caused by our own cancel()
    private var speaking = false            // TTS is talking
    private var thinking = false            // waiting on Gemini
    private var screenOn = true
    private var wakeBackoffMs = WAKE_MIN_MS // grows on errors (mode-dependent cap)
    private var wakePausedUntil = 0L
    private var partialWakeHandled = false // one early trigger per wake session        // e.g. after opening another app
    private var lastBatteryGateOk = true    // act only on gate transitions
    // Anti-spam: one speech at a time, identical text deduped 30s,
    // greeting once per service start AND max once per 6h (persisted).
    private var greetedThisStart = false
    private var speechGen = 0
    private var lastSayText = ""
    private var lastSayAt = 0L
    private var cloudErrorShown = false
    private var edgeErrorShown = false
    private var googleErrorShown = false
    private var kokoroErrorShown = false
    // Recognizer-beep mute: streams WE muted (were unmuted before) and
    // must restore to their exact prior state. Streams Isaac already
    // had muted are never touched, so they stay muted.
    private var beepMuteActive = false
    private var beepMutedStreams: Set<Int> = emptySet()
    private var beepMuteGen = 0
    private val wakeRunnable = Runnable { startWakeListen() }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    handler.removeCallbacks(wakeRunnable)
                    cancelWakeSession()
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    scheduleWake(wakeMinMs())
                }
                ACTION_WAKE_CHANGED -> {
                    if (listenMode() != Prefs.ListenMode.TAP_ONLY) {
                        wakeBackoffMs = wakeMinMs()
                        scheduleWake(wakeMinMs())
                    } else {
                        handler.removeCallbacks(wakeRunnable)
                        cancelWakeSession()
                    }
                }
                Intent.ACTION_BATTERY_CHANGED,
                Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED -> {
                    // Low-battery mode pauses at <=25% unplugged and
                    // resumes by itself when charging / back above 25%.
                    if (listenMode() == Prefs.ListenMode.LOW_BATTERY) {
                        val ok = batteryGateOk()
                        if (ok != lastBatteryGateOk) {
                            lastBatteryGateOk = ok
                            if (ok) {
                                scheduleWake(wakeMinMs())
                            } else {
                                handler.removeCallbacks(wakeRunnable)
                                cancelWakeSession()
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_WAKE_CHANGED = "com.jinxxs.phonecat.WAKE_CHANGED"
        private const val WAKE_MIN_MS = 2500L        // always-listen
        private const val WAKE_MAX_MS = 15000L
        private const val LOW_WAKE_MIN_MS = 2500L    // responsive (Isaac: tap-only feel = too sparse)
        private const val LOW_WAKE_MAX_MS = 15000L
        private const val LOW_BATTERY_MIN_PCT = 25   // pause at/below, unplugged
        private const val APP_OPEN_PAUSE_MS = 45000L
        private const val GREETING_GAP_MS = 6 * 60 * 60 * 1000L
        private const val SAY_DEDUPE_MS = 30000L
        private const val BEEP_MUTE_MS = 1000L // recognizer beep window
    }

    private val sleepRunnable = Runnable {
        if (!listeningForCommand) {
            catView.setPose(R.drawable.pose_sleep)
            catView.state = CatState.SLEEP
        }
    }
    private val hideCaptionRunnable = Runnable { hideCaption() }
    private val idleRunnable = Runnable {
        if (!listeningForCommand) {
            catView.setPose(R.drawable.pose_idle)
            catView.state = CatState.IDLE
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(1, buildNotification())
        cloudTts = GeminiTts(handler)
        edgeTts = EdgeTts(this, handler)
        googleTts = GoogleTts(this, handler)
        kokoroTts = KokoroTts(this, handler)
        tts = TextToSpeech(this, this)
        showCat()
        greet()
        screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(ACTION_WAKE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        scheduleWake(wakeMinMs()) // low-battery always-listen is the default
        armSleep()
        if (Prefs.consumeListenDefaultNotice(this)) {
            handler.postDelayed({
                if (!destroyed) showCaption(
                    "Always listening for \"xs\" in low-battery mode, with " +
                    "the mic beep muted. Tap me anytime; change listening " +
                    "in settings.",
                    9000
                )
            }, 3500)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        try { wm.removeView(catView) } catch (_: Exception) {}
        caption?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        muteBeepBriefly() // cover the recognizer end beep; restore is posted
        try { recognizer?.cancel() } catch (_: Exception) {}
        recognizer?.destroy()
        recognizer = null
        recognizerBusy = false
        if (::cloudTts.isInitialized) cloudTts.stop()
        if (::edgeTts.isInitialized) edgeTts.stop()
        if (::googleTts.isInitialized) googleTts.stop()
        if (::kokoroTts.isInitialized) kokoroTts.stop()
        tts?.stop(); tts?.shutdown()
        super.onDestroy()
    }

    // ---------- notification (keeps foreground service alive) ----------
    private fun buildNotification(): Notification {
        val channelId = "xs_cat"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "xs phone cat", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, channelId)
            .setContentTitle("xs is with you")
            .setContentText("Tap the blue cat and talk. Long-press him for settings.")
            .setSmallIcon(R.drawable.pose_idle)
            .setContentIntent(open)
            .build()
    }

    // ---------- floating cat (the only UI) ----------
    private fun showCat() {
        catView = SiriCatView(this).apply { setPose(R.drawable.pose_wave) }
        catParams = WindowManager.LayoutParams(
            360, 360,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40; y = 300
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false; var longPressed = false
        val longPressRunnable = Runnable {
            longPressed = true
            openSettings()
        }
        catView.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = catParams.x; startY = catParams.y
                    moved = false; longPressed = false
                    handler.postDelayed(longPressRunnable, 650)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt(); val dy = (e.rawY - downY).toInt()
                    if (abs(dx) + abs(dy) > 18) {
                        moved = true
                        handler.removeCallbacks(longPressRunnable)
                    }
                    catParams.x = startX + dx; catParams.y = startY + dy
                    wm.updateViewLayout(catView, catParams)
                    moveCaption()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    if (!moved && !longPressed && e.action == MotionEvent.ACTION_UP) onTap()
                    armSleep()
                    true
                }
                else -> false
            }
        }
        wm.addView(catView, catParams)
    }

    /** Tap = talk / stop talking. That's the whole interface. */
    private fun onTap() {
        if (listeningForCommand) {
            stopListening()
            catView.state = CatState.IDLE
            catView.setPose(R.drawable.pose_idle)
            hideCaption()
        } else {
            stopSpeaking()
            startCommandListen()
        }
    }

    private fun openSettings() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun setPose(resId: Int) {
        if (::catView.isInitialized) catView.setPose(resId)
    }

    private fun armSleep() {
        handler.removeCallbacks(sleepRunnable)
        handler.postDelayed(sleepRunnable, 5 * 60 * 1000L)
    }

    private fun backToIdle(delayMs: Long) {
        handler.removeCallbacks(idleRunnable)
        handler.postDelayed(idleRunnable, delayMs)
    }

    // ---------- small caption under the cat (auto-hides) ----------
    private fun showCaption(text: String, hideAfterMs: Long = 6000) {
        val view = caption ?: TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(28, 14, 28, 14)
            background = GradientDrawable().apply {
                cornerRadius = 40f
                setColor(Color.argb(205, 8, 18, 48))
                setStroke(2, Color.argb(160, 80, 200, 255))
            }
            maxWidth = 720
        }.also {
            caption = it
            captionParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.START }
            wm.addView(it, captionParams)
        }
        view.text = text
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(220).start()
        moveCaption()
        handler.removeCallbacks(hideCaptionRunnable)
        if (hideAfterMs > 0) handler.postDelayed(hideCaptionRunnable, hideAfterMs)
    }

    private fun moveCaption() {
        val view = caption ?: return
        val params = captionParams ?: return
        view.post {
            params.x = (catParams.x + catParams.width / 2 - view.width / 2).coerceAtLeast(0)
            params.y = catParams.y + catParams.height - 30
            try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
        }
    }

    private fun hideCaption() {
        val view = caption ?: return
        view.animate().alpha(0f).setDuration(300).withEndAction {
            try { wm.removeView(view) } catch (_: Exception) {}
            if (caption === view) { caption = null; captionParams = null }
        }.start()
    }

    // ---------- greeting + actions ----------
    private fun greet() {
        // Once per service start AND max once per 6h across restarts:
        // Samsung killing/restarting the service must not re-greet (spam).
        if (greetedThisStart) return
        greetedThisStart = true
        val now = System.currentTimeMillis()
        if (now - Prefs.lastGreetingAt(this) < GREETING_GAP_MS) return
        Prefs.setLastGreetingAt(this, now)
        val msg = "Welcome back, Isaac. How is your day? Want to watch anime, or play ARC Raiders?"
        handler.postDelayed({
            if (destroyed) return@postDelayed
            setPose(R.drawable.pose_wave)
            say(msg)
            backToIdle(7000)
        }, 800)
    }

    /** After opening another app, don't reopen the mic over it. */
    private fun markAppOpened() {
        wakePausedUntil = SystemClock.elapsedRealtime() + APP_OPEN_PAUSE_MS
        handler.removeCallbacks(wakeRunnable)
        scheduleWake(APP_OPEN_PAUSE_MS)
    }

    private fun openAnime() {
        markAppOpened()
        say("Opening animenana for you, Isaac.")
        startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=animenana"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun openArcRaiders() {
        markAppOpened()
        say("ARC Raiders is a PC game, Isaac, it lives on your computer, not the phone. " +
            "Opening its Steam page so you can check news and updates.")
        startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://store.steampowered.com/app/1808500/ARC_Raiders/"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    // ---------- voice commands / chat ----------
    private fun handleUserText(raw: String) {
        armSleep()
        val text = raw.trim()
        val lower = text.lowercase(Locale.US)
        showCaption("“$text”", 3500)

        if (lower.startsWith("remember:") || lower.startsWith("remember ")) {
            val note = text.substringAfter("remember").trimStart(':', ' ')
            if (note.isNotEmpty()) {
                Prefs.addNote(this, note)
                setPose(R.drawable.pose_happy)
                say("Saved. I will remember: $note")
                backToIdle(6000)
                return
            }
        }
        if (lower == "my notes" || lower == "notes") {
            val n = Prefs.notes(this)
            setPose(R.drawable.pose_happy)
            say(if (n.isBlank()) "No notes yet. Say: remember, then the thing." else n)
            backToIdle(8000)
            return
        }
        if ("anime" in lower && ("watch" in lower || "open" in lower)) { openAnime(); return }
        if ("arc raiders" in lower) { openArcRaiders(); return }

        val openMatch = Regex("^(open|launch|start|run)\\s+(.+)$").find(lower)
        if (openMatch != null) {
            val appName = openMatch.groupValues[2]
            val opened = AppCommands.openApp(this, appName)
            if (opened != null) {
                markAppOpened()
                setPose(R.drawable.pose_happy)
                say("Opening $opened.")
            } else {
                setPose(R.drawable.pose_angry)
                say("I could not find ${AppCommands.normalizeAppName(appName)} installed, Isaac. " +
                    "Say the app name exactly as it shows on your home screen.")
            }
            backToIdle(5000)
            return
        }
        val callMatch = Regex("^call\\s+(.+)$").find(lower)
        if (callMatch != null) {
            markAppOpened()
            setPose(R.drawable.pose_happy)
            say(AppCommands.openDialer(this, text.substring(5).trim()))
            backToIdle(5000)
            return
        }
        val searchMatch = Regex("^(search|google)\\s+(.+)$").find(lower)
        if (searchMatch != null) {
            markAppOpened()
            setPose(R.drawable.pose_happy)
            say(AppCommands.webSearch(this, text.substring(searchMatch.groupValues[1].length).trim()))
            backToIdle(5000)
            return
        }
        if (lower == "sleep" || lower == "go to sleep") {
            setPose(R.drawable.pose_sleep)
            catView.state = CatState.SLEEP
            say("Okay. Wake me with a tap.")
            return
        }

        setPose(R.drawable.pose_think)
        catView.state = CatState.THINKING
        thinking = true
        handler.removeCallbacks(wakeRunnable)
        val key = Prefs.geminiKey(this)
        val notes = Prefs.notes(this)
        Thread {
            val answer = GeminiClient.ask(key, text, notes)
            handler.post {
                thinking = false
                if (destroyed) return@post
                setPose(R.drawable.pose_happy)
                say(answer)
                backToIdle(9000)
            }
        }.start()
    }

    /** Stop whichever voice is talking (cloud or phone). */
    private fun stopSpeaking() {
        speechGen++ // stale TTS/cloud callbacks must not re-queue or unmute wake
        if (::cloudTts.isInitialized) cloudTts.stop()
        if (::edgeTts.isInitialized) edgeTts.stop()
        if (::googleTts.isInitialized) googleTts.stop()
        if (::kokoroTts.isInitialized) kokoroTts.stop()
        tts?.stop()
        speaking = false
    }

    private fun say(text: String) {
        // Dedupe: identical text within 30s is spam (wake loop hearing
        // himself, service restart, double callbacks) — say it once.
        val now = SystemClock.elapsedRealtime()
        if (text == lastSayText && now - lastSayAt < SAY_DEDUPE_MS) return
        lastSayText = text
        lastSayAt = now
        // Single speech queue: new speech cancels previous (cloud + phone).
        stopSpeaking()
        val gen = ++speechGen
        showCaption(text, 7000)
        speaking = true
        handler.removeCallbacks(wakeRunnable) // never listen over his own voice
        val key = Prefs.geminiKey(this)
        when (Prefs.voiceMode(this)) {
            Prefs.VoiceMode.CLOUD -> {
                if (key.isNotBlank()) {
                    // Deep Gemini cloud voice (Charon default). On failure
                    // (quota 429, offline, ...) falls through to the free
                    // Edge voice, then the phone voice — exact reason
                    // shown once. Uses Isaac's free Gemini quota.
                    cloudTts.speak(
                        apiKey = key,
                        voiceName = Prefs.cloudVoiceName(this),
                        text = text,
                        onStart = { onVoiceStarted(gen) },
                        onDone = { onVoiceDone(gen) },
                        onFallback = { rest, why ->
                            if (gen != speechGen) return@speak
                            if (!cloudErrorShown) {
                                cloudErrorShown = true
                                showCaption(
                                    "Cloud voice failed — $why. Using free Edge voice.",
                                    8000
                                )
                            }
                            speakWithEdge(rest, gen)
                        }
                    )
                } else {
                    if (!cloudErrorShown) {
                        cloudErrorShown = true
                        showCaption(
                            "Cloud voice needs your Gemini key in settings. " +
                                "Using free Edge voice.",
                            8000
                        )
                    }
                    speakWithEdge(text, gen)
                }
            }
            Prefs.VoiceMode.KOKORO -> speakWithKokoro(text, gen)
            Prefs.VoiceMode.EDGE -> speakWithEdge(text, gen)
            Prefs.VoiceMode.PHONE -> speakWithPhone(text, gen)
        }
    }

    private fun onVoiceStarted(gen: Int) {
        if (gen == speechGen && !listeningForCommand) {
            catView.state = CatState.SPEAKING
        }
    }

    private fun onVoiceDone(gen: Int) {
        if (gen != speechGen) return // replaced; not ours
        speaking = false
        if (!listeningForCommand && catView.state == CatState.SPEAKING) {
            catView.state = CatState.IDLE
        }
        scheduleWake(wakeMinMs())
    }

    /** Kokoro offline Fenrir (Isaac's pick). Falls back to Edge
     *  Andrew -> Google -> phone; exact reason shown once. */
    private fun speakWithKokoro(text: String, gen: Int) {
        speaking = true
        handler.removeCallbacks(wakeRunnable)
        kokoroTts.speak(
            text = text,
            onStart = { onVoiceStarted(gen) },
            onDone = { onVoiceDone(gen) },
            onFallback = { rest, why ->
                if (gen != speechGen) return@speak
                if (!kokoroErrorShown) {
                    kokoroErrorShown = true
                    showCaption(
                        "Kokoro voice — $why. Using Edge Andrew voice.",
                        8000
                    )
                }
                if (rest.isNotBlank()) speakWithEdge(rest, gen)
                else onVoiceDone(gen)
            }
        )
    }

    /** Free Edge neural voice (Andrew warm male default, no key or
     *  quota, needs internet). Falls back to the free Google voice,
     *  then the phone voice; exact reason shown once. */
    private fun speakWithEdge(text: String, gen: Int) {
        speaking = true
        handler.removeCallbacks(wakeRunnable)
        edgeTts.speak(
            voiceName = Prefs.edgeVoiceName(this),
            text = text,
            onStart = { onVoiceStarted(gen) },
            onDone = { onVoiceDone(gen) },
            onFallback = { rest, why ->
                if (gen != speechGen) return@speak
                if (!edgeErrorShown) {
                    edgeErrorShown = true
                    showCaption(
                        "Edge voice failed — $why. Using free Google voice.",
                        8000
                    )
                }
                speakWithGoogle(rest, gen)
            }
        )
    }

    /** Last free online fallback (Google Translate TTS, unofficial,
     *  fixed English voice) before the robotic phone voice. */
    private fun speakWithGoogle(text: String, gen: Int) {
        speaking = true
        handler.removeCallbacks(wakeRunnable)
        googleTts.speak(
            text = text,
            onStart = { onVoiceStarted(gen) },
            onDone = { onVoiceDone(gen) },
            onFallback = { rest, why ->
                if (gen != speechGen) return@speak
                if (!googleErrorShown) {
                    googleErrorShown = true
                    showCaption(
                        "Google voice failed — $why. Using phone voice.",
                        8000
                    )
                }
                speakWithPhone(rest, gen)
            }
        )
    }

    private fun speakWithPhone(text: String, gen: Int = speechGen) {
        val engine = tts
        if (ttsReady && engine != null) {
            speaking = true
            handler.removeCallbacks(wakeRunnable)
            VoiceHelper.apply(engine, Prefs.voiceName(this))
            catView.state = CatState.SPEAKING
            VoiceHelper.speak(engine, text, "xs-$gen")
        } else {
            speaking = false
            if (!listeningForCommand && catView.state == CatState.SPEAKING) {
                catView.state = CatState.IDLE
            }
            scheduleWake(wakeMinMs())
        }
    }

    // ---------- TTS ----------
    override fun onInit(status: Int) {
        val engine = tts
        if (status == TextToSpeech.SUCCESS && engine != null) {
            VoiceHelper.apply(engine, Prefs.voiceName(this))
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    handler.post { if (!listeningForCommand) catView.state = CatState.SPEAKING }
                }
                override fun onDone(utteranceId: String?) {
                    // Only the CURRENT speech generation may settle state /
                    // reopen the wake loop. Stale sentence callbacks from a
                    // replaced utterance must not re-queue listening over
                    // his own voice (that fed the repeat/spam loop).
                    val gen = utteranceId?.removePrefix("xs-")
                        ?.substringBefore("-")?.toIntOrNull()
                    if (gen == speechGen && engine.isSpeaking.not()) {
                        handler.post {
                            speaking = false
                            if (!listeningForCommand && catView.state == CatState.SPEAKING) {
                                catView.state = CatState.IDLE
                            }
                            scheduleWake(wakeMinMs())
                        }
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    val gen = utteranceId?.removePrefix("xs-")
                        ?.substringBefore("-")?.toIntOrNull()
                    if (gen != speechGen) return
                    handler.post {
                        speaking = false
                        if (!listeningForCommand) catView.state = CatState.IDLE
                        scheduleWake(wakeMinMs())
                    }
                }
            })
            ttsReady = true
        }
    }

    // ---------- voice in / wake word ----------

    /**
     * Silence the recognizer's start/end beep (the random voice/beep
     * Isaac heard each time the mic reopened) while always-listen
     * stays ON. Strongest safe suppression: mute STREAM_SYSTEM and
     * STREAM_NOTIFICATION (the streams recognizer beeps use) for 1s
     * around each mic start/end, then restore their exact prior
     * mute states. STREAM_RING is deliberately never touched, so
     * calls still ring. A stream Isaac already had muted stays
     * muted; only streams we actually muted are unmuted again.
     * Overlapping starts/ends extend the window (generation guard)
     * instead of restoring early. Best-effort: an OEM recognizer
     * beeping on some other stream cannot be silenced this way,
     * and Android's green mic dot always shows.
     */
    private fun muteBeepBriefly() {
        try {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            if (!beepMuteActive) {
                val mutedByUs = mutableSetOf<Int>()
                for (stream in intArrayOf(
                    AudioManager.STREAM_SYSTEM,
                    AudioManager.STREAM_NOTIFICATION
                )) {
                    try {
                        if (!am.isStreamMute(stream)) {
                            am.adjustStreamVolume(
                                stream, AudioManager.ADJUST_MUTE, 0
                            )
                            // Only claim streams that really muted, so
                            // restore never unmutes something we did
                            // not mute (policy/DND can refuse).
                            if (am.isStreamMute(stream)) mutedByUs.add(stream)
                        }
                    } catch (_: Exception) {
                        // One stream refused; still mute the other.
                    }
                }
                beepMutedStreams = mutedByUs
                beepMuteActive = true
            }
            val gen = ++beepMuteGen
            handler.postDelayed({
                if (gen == beepMuteGen) restoreBeepStreams()
            }, BEEP_MUTE_MS)
        } catch (_: Exception) {
            // No permission / OEM quirk: recognizer still works, beep stays.
        }
    }

    private fun restoreBeepStreams() {
        if (!beepMuteActive) return
        beepMuteActive = false
        beepMuteGen++
        val streams = beepMutedStreams
        beepMutedStreams = emptySet()
        try {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            for (stream in streams) {
                try {
                    am.adjustStreamVolume(
                        stream, AudioManager.ADJUST_UNMUTE, 0
                    )
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    /** Every mic open goes through here so the beep is muted first. */
    private fun startListeningQuietly(r: SpeechRecognizer, intent: Intent) {
        muteBeepBriefly()
        r.startListening(intent)
    }

    /** Single recognizer instance, reused for tap-to-talk and wake word. */
    private fun ensureRecognizer(): SpeechRecognizer? {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return null
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer?.setRecognitionListener(listener)
        }
        return recognizer
    }

    /**
     * Command listen (tap / after wake): partial results on, online OK
     * for accuracy. Low-battery WAKE listen: offline recognizer preferred
     * (no network wake-ups), partial results ON so "xs" triggers early. Note: EXTRA_PREFER_OFFLINE is a
     * preference; if no offline English model is downloaded Android may
     * still go online or fail, and the backoff covers failures.
     */
    private fun listenIntent(wake: Boolean = false): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            val lowWake = wake && lowBatteryMode()
            // Partial ON even for wake: catch "xs" early instead of
            // waiting for the recognizer to finish the whole phrase.
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3) // top-3 alternatives
            // Longer silence tolerance so he is not cut off mid-thought.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (wake) 2000L else 3000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (wake) 1500L else 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                if (wake) 4000L else 6000L)
            if (lowWake) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }

    private fun listenMode(): Prefs.ListenMode = Prefs.listenMode(this)
    private fun lowBatteryMode(): Boolean =
        listenMode() == Prefs.ListenMode.LOW_BATTERY
    private fun wakeMinMs(): Long =
        if (lowBatteryMode()) LOW_WAKE_MIN_MS else WAKE_MIN_MS
    private fun wakeMaxMs(): Long =
        if (lowBatteryMode()) LOW_WAKE_MAX_MS else WAKE_MAX_MS

    /**
     * Low-battery gate: listen only while charging, or battery above 25%.
     * Other modes are not gated. Reads the sticky battery intent, so it
     * costs nothing when checked.
     */
    private fun batteryGateOk(): Boolean {
        if (!lowBatteryMode()) return true
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return true
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        if (plugged != 0 ||
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        ) return true
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return true
        return level * 100 / scale > LOW_BATTERY_MIN_PCT
    }

    /**
     * The ONLY way the wake loop restarts. Guards: opt-in pref, screen on,
     * not already listening, not speaking/thinking, not just-opened-an-app.
     * Minimum gap between mic opens (2.5s both modes), so no
     * beep/indicator spam. Low-battery also requires the battery gate.
     */
    private fun scheduleWake(delayMs: Long = wakeBackoffMs) {
        handler.removeCallbacks(wakeRunnable)
        if (listenMode() == Prefs.ListenMode.TAP_ONLY) {
            cancelWakeSession() // tap-only: wake loop must never run
            return
        }
        if (destroyed ||
            listeningForCommand || speaking || thinking || !screenOn ||
            recognizerBusy || !batteryGateOk()
        ) return
        val pauseLeft = wakePausedUntil - SystemClock.elapsedRealtime()
        val wait = maxOf(delayMs, pauseLeft, wakeMinMs())
        handler.postDelayed(wakeRunnable, wait)
    }

    /** Error / no-match: wait current backoff, then double it
     *  (cap 15s both modes — responsive, Isaac asked). */
    private fun scheduleWakeAfterFailure() {
        wakeBackoffMs = maxOf(wakeBackoffMs, wakeMinMs())
        scheduleWake(wakeBackoffMs)
        wakeBackoffMs = (wakeBackoffMs * 2).coerceAtMost(wakeMaxMs())
    }

    private fun cancelWakeSession() {
        if (!listeningForCommand && recognizerBusy) {
            suppressNextError = true
            muteBeepBriefly() // silence the end-of-listen beep too
            try { recognizer?.cancel() } catch (_: Exception) {}
            recognizerBusy = false
        }
    }

    /** Tap the cat: listen for one command, Siri glow + waveform. */
    private fun startCommandListen() {
        handler.removeCallbacks(wakeRunnable)
        stopSpeaking()
        listeningForCommand = true
        setPose(R.drawable.pose_idle)
        catView.state = CatState.LISTENING
        catView.micLevel = 0f
        showCaption("Listening…", 0)
        if (recognizerBusy) {
            // Wake session still holding the mic: cancel it, start fresh.
            suppressNextError = true
            muteBeepBriefly() // silence the end-of-listen beep too
            try { recognizer?.cancel() } catch (_: Exception) {}
            recognizerBusy = false
            handler.postDelayed({ beginCommandListen() }, 350)
        } else {
            beginCommandListen()
        }
    }

    private fun beginCommandListen() {
        if (destroyed || !listeningForCommand) return
        try {
            val r = ensureRecognizer()
            if (r == null) {
                listeningForCommand = false
                say("Voice recognition is not available on this phone.")
                return
            }
            recognizerBusy = true
            startListeningQuietly(r, listenIntent())
        } catch (_: Exception) {
            recognizerBusy = false
            listeningForCommand = false
            catView.state = CatState.IDLE
            say("Mic is busy. Tap me and try again.")
        }
    }

    private fun stopListening() {
        listeningForCommand = false
        catView.micLevel = 0f
        if (recognizerBusy) {
            suppressNextError = true
            muteBeepBriefly() // silence the end-of-listen beep too
            try { recognizer?.cancel() } catch (_: Exception) {}
            recognizerBusy = false
        }
        scheduleWake(wakeMinMs())
    }

    /** Wake-listen for "xs" (low-battery always-listen by default,
     *  backoff between tries; low-battery adds offline-preferred +
     *  battery gate + longer duty cycle). Beep muted at start/end. */
    private fun startWakeListen() {
        if (destroyed || listenMode() == Prefs.ListenMode.TAP_ONLY ||
            listeningForCommand || speaking || thinking || !screenOn ||
            recognizerBusy || !batteryGateOk()
        ) return
        if (SystemClock.elapsedRealtime() < wakePausedUntil) {
            scheduleWake(wakeMinMs()) // re-checks after the app-open pause
            return
        }
        try {
            val r = ensureRecognizer() ?: run { scheduleWakeAfterFailure(); return }
            recognizerBusy = true
            partialWakeHandled = false
            startListeningQuietly(r, listenIntent(wake = true))
        } catch (_: Exception) {
            recognizerBusy = false
            scheduleWakeAfterFailure()
        }
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            muteBeepBriefly() // silence the end-of-listen beep too
            catView.micLevel = 0f
            recognizerBusy = false
            val heard = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            onHeard(heard)
        }
        override fun onError(error: Int) {
            muteBeepBriefly() // silence the end-of-listen beep too
            catView.micLevel = 0f
            recognizerBusy = false
            if (suppressNextError) { // our own cancel(), not a real failure
                suppressNextError = false
                return
            }
            if (listeningForCommand) {
                listeningForCommand = false
                catView.state = CatState.IDLE
                setPose(R.drawable.pose_idle)
                showCaption("I did not catch that. Tap me and try again.", 4000)
            }
            // No-match / timeout / busy etc: back off instead of reopening
            // the mic every second (that was the beep/indicator spam).
            scheduleWakeAfterFailure()
        }
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            // Low-battery wake: stay visually quiet until "xs" is heard.
            if (!listeningForCommand && lowBatteryMode()) return
            // rmsdB is roughly -2..10; normalise to 0..1 for the glow/bars.
            catView.micLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {
            muteBeepBriefly() // end beep usually lands right after speech
            catView.micLevel = 0f
        }
        override fun onPartialResults(partialResults: Bundle?) {
            val partials = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            if (listeningForCommand) {
                partials.firstOrNull()?.let { showCaption("“$it”", 0) }
                return
            }
            // Wake: trigger as soon as a partial clearly starts with a
            // wake variant (exact "xs" alone, or wake + command words).
            if (partialWakeHandled || speaking || thinking) return
            val hit = partials.firstOrNull { p ->
                val (isWake, cmd) = splitWake(p)
                isWake && (cmd.isEmpty() || cmd.split(" ").size >= 2)
            } ?: return
            partialWakeHandled = true
            suppressNextError = true
            muteBeepBriefly()
            try { recognizer?.cancel() } catch (_: Exception) {}
            recognizerBusy = false
            onHeard(listOf(hit))
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    /** Wake variants recognizers actually produce for "xs", longest first. */
    private fun splitWake(text: String): Pair<Boolean, String> {
        val clean = text.trim().trim('.', ',', '!', '?')
        val lower = clean.lowercase(Locale.US)
        val variants = listOf(
            "yes xs", "hey xs", "ok xs", "okay xs", "x s", "ex es",
            "excess", "exes", "iks", "xs", "ex"
        )
        for (v in variants) {
            if (lower == v) return true to ""
            if (lower.startsWith("$v ")) return true to clean.substring(v.length).trim()
        }
        return false to clean
    }

    /** Pick the alternative that best looks like a wake/command. */
    private fun bestAlternative(alts: List<String>): String {
        if (alts.size <= 1) return alts.firstOrNull().orEmpty()
        val keywords = listOf("open", "call", "search", "google", "remember",
            "anime", "arc", "raiders", "sleep", "notes", "watch", "play",
            "whatsapp", "youtube", "instagram", "tiktok", "telegram")
        return alts.maxByOrNull { alt ->
            val lower = alt.lowercase(Locale.US)
            var score = 0
            if (splitWake(alt).first) score += 10
            score += keywords.count { it in lower } * 4
            score += minOf(alt.split(" ").size, 8) // fuller phrase beats fragment
            score
        }.orEmpty()
    }

    private fun onHeard(alternatives: List<String>) {
        val heard = bestAlternative(alternatives)
        // Wake loop must never react to his own voice.
        if ((speaking || thinking) && !listeningForCommand) {
            scheduleWake(wakeMinMs()); return
        }
        if (heard.isNotEmpty() && heard.equals(lastSayText, ignoreCase = true)) {
            scheduleWake(wakeMinMs()); return
        }
        if (heard.isEmpty()) {
            if (listeningForCommand) {
                listeningForCommand = false
                catView.state = CatState.IDLE
                setPose(R.drawable.pose_idle)
                showCaption("I did not catch that. Tap me and try again.", 4000)
            }
            scheduleWakeAfterFailure()
            return
        }
        val (startsWithWake, stripped) = splitWake(heard)
        fun stripWake(): String = stripped

        if (listeningForCommand) {
            listeningForCommand = false
            wakeBackoffMs = wakeMinMs()
            val command = if (startsWithWake) stripWake() else heard
            if (command.isEmpty()) {
                setPose(R.drawable.pose_happy)
                say("Yes, Isaac?")
                handler.postDelayed({ startCommandListen() }, 1400)
            } else {
                handleUserText(command)
                scheduleWake(wakeMinMs()) // no-op while speaking/thinking/paused
            }
        } else {
            // Wake-word mode: only react to "xs …"
            if (startsWithWake) {
                wakeBackoffMs = wakeMinMs()
                val command = stripWake()
                if (command.isEmpty()) {
                    setPose(R.drawable.pose_happy)
                    say("Yes, Isaac?")
                    handler.postDelayed({ startCommandListen() }, 1400)
                    return
                }
                handleUserText(command)
                scheduleWake(wakeMinMs())
            } else {
                scheduleWake(wakeMinMs())
            }
        }
    }
}
