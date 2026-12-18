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
import android.provider.AlarmClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

/**
 * Floating blue cat, voice only — no buttons, no panel.
 *  - Tap the cat        -> stop/resume ambient listening (tap-only: talk/stop).
 *  - Drag               -> move him.
 *  - Long-press         -> open settings (key / voice / permissions live there).
 *  - Always hear        -> default since 2026-12-18: continuous
 *                          listening for as long as the screen is on,
 *                          every clear phrase is a command (no wake
 *                          word; "x" variants also work). Or wake-word
 *                          "x" only, or tap only. A 5s watchdog revives
 *                          the recognizer if a session ever dies.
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
    private var suppressErrorUntil = 0L     // only suppress errors right after our cancel
    private var wakeSessionStartedAt = 0L   // watchdog: stuck recognizer session
    private var speakingSince = 0L          // watchdog: stuck speaking flag
    private var thinkingSince = 0L          // watchdog: stuck thinking flag
    private var speaking = false            // TTS is talking
    private var thinking = false            // waiting on Gemini
    private var screenOn = true
    private var wakeBackoffMs = WAKE_RESTART_MS // legacy reset value; errors restart in 800ms
    private var wakePausedUntil = 0L // only the spoken "sleep" command sets this
    private var manualListeningPaused = false // tap-stop; tap again resumes
    private var currentPoseRes = R.drawable.pose_wave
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
    // Screen-on watchdog: every 5 seconds, if ambient listening
    // should be running but no recognizer session is active (and he
    // is not speaking/thinking), restart it immediately. This is the
    // guarantee behind "listen as long as my screen is on" — no
    // idle timeout, missed callback, or error can leave him deaf.
    private val listeningWatchdogRunnable = object : Runnable {
        override fun run() {
            if (destroyed) return
            watchdogTick()
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }
    // Settings "Test hearing": next recognizer result is reported
    // as Heard: "…" (and still executed, e.g. open WhatsApp).
    private var testHearingPending = false
    // Siri-like brain state: recent exchanges for follow-ups
    // ("and tomorrow?", "what about him?"), last local topic, and
    // the last command phrase (for correction/alias learning).
    private val history = mutableListOf<Pair<String, String>>()
    private var lastTopic = ""
    private var lastCommandText = ""
    // Comprehension: pending "did you mean …?" clarification and
    // the last heard phrase (caption always shows Heard: "…").
    private var pendingClarifyHeard = ""
    private var pendingClarifyCandidate = ""
    private var pendingClarifyAt = 0L
    private var lastHeardText = ""
    private var lastHeardAt = 0L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // One of the only stops: screen off.
                    screenOn = false
                    handler.removeCallbacks(wakeRunnable)
                    cancelWakeSession()
                    catView.micLevel = 0f
                    refreshListeningVisual()
                }
                Intent.ACTION_SCREEN_ON -> {
                    // Resume instantly, not after a delay: as long as
                    // the screen is on, he is listening.
                    screenOn = true
                    wakeBackoffMs = WAKE_RESTART_MS
                    resumeListeningNow(showCaption = true)
                }
                Intent.ACTION_USER_PRESENT -> {
                    // First unlock of the morning: weather + reminders.
                    screenOn = true
                    wakeBackoffMs = WAKE_RESTART_MS
                    if (!maybeMorningGreeting()) {
                        resumeListeningNow(showCaption = true)
                    } else {
                        refreshListeningVisual()
                    }
                }
                ACTION_WAKE_CHANGED -> {
                    if (Prefs.enrollPauseUntil(this@OverlayService) >
                        System.currentTimeMillis()
                    ) {
                        // Settings is recording his voice: free the mic.
                        handler.removeCallbacks(wakeRunnable)
                        cancelWakeSession()
                        scheduleWake(15000L)
                    } else if (listenMode() != Prefs.ListenMode.TAP_ONLY) {
                        // A settings pick is an explicit resume.
                        manualListeningPaused = false
                        wakeBackoffMs = WAKE_RESTART_MS
                        resumeListeningNow(showCaption = true)
                    } else {
                        manualListeningPaused = false
                        handler.removeCallbacks(wakeRunnable)
                        cancelWakeSession()
                        refreshListeningVisual()
                    }
                }
                Intent.ACTION_BATTERY_CHANGED,
                Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED -> {
                    maybeLowBatteryWarning()
                    // While the screen is on there is effectively no
                    // battery gate: only <=10% unplugged pauses him,
                    // and charging / back above 10% resumes instantly.
                    if (listenMode() != Prefs.ListenMode.TAP_ONLY) {
                        val ok = batteryGateOk()
                        if (ok != lastBatteryGateOk) {
                            lastBatteryGateOk = ok
                            if (ok) {
                                resumeListeningNow(showCaption = true)
                            } else {
                                handler.removeCallbacks(wakeRunnable)
                                cancelWakeSession()
                                refreshListeningVisual()
                                if (screenOn && !manualListeningPaused) {
                                    showCaption(
                                        "Listening paused — battery 10% or less. " +
                                            "Plug in, or tap me to talk.",
                                        6000
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_WAKE_CHANGED = "com.jinxxs.phonecat.WAKE_CHANGED"
        const val ACTION_TEST_WAKE = "com.jinxxs.phonecat.TEST_WAKE"
        const val ACTION_TEST_HEARING = "com.jinxxs.phonecat.TEST_HEARING"
        // Timer/reminder fired: say this text out loud.
        const val ACTION_SPEAK = "com.jinxxs.phonecat.SPEAK"
        const val EXTRA_SPEAK_TEXT = "speak_text"
        // Restart the mic 800ms after a session ends/errors. The old
        // 2.5s minimum + backoff doubling on every silent cycle (up to
        // 15s) meant "xs" usually landed in a dead gap.
        private const val WAKE_RESTART_MS = 800L // every error/no-match restarts here
        private const val WAKE_RECHECK_MS = 800L // guard re-check, never a dead loop
        private const val WATCHDOG_MS = 5000L    // screen-on listening watchdog
        private const val LOW_BATTERY_MIN_PCT = 10 // only <=10% unplugged pauses
        private const val SLEEP_PAUSE_MS = 5 * 60 * 1000L // spoken "sleep" only
        private const val GREETING_GAP_MS = 6 * 60 * 60 * 1000L
        private const val SAY_DEDUPE_MS = 30000L
        private const val BEEP_MUTE_MS = 1000L // recognizer beep window
        // "stop" interrupts speech, Siri-style.
        private val STOP_PHRASES = setOf(
            "stop", "stop talking", "be quiet", "quiet", "shut up",
            "stop it", "enough", "cancel that"
        )
    }

    private val hideCaptionRunnable = Runnable { hideCaption() }
    // "Idle" no longer means asleep/not listening. When ambient
    // listening should run, idle is the listening pulse; the sleep
    // pose is only for the spoken "sleep" pause / tap-stop.
    private val idleRunnable = Runnable { refreshListeningVisual() }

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
        Reminders.scheduleAll(this) // timers/reminders survive restarts
        screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
        lastBatteryGateOk = batteryGateOk()
        greet()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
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
        // Start now if the screen is on, then let the 5s watchdog
        // guarantee the loop can never idle-stop while it stays on.
        handler.postDelayed(listeningWatchdogRunnable, WATCHDOG_MS)
        resumeListeningNow()
        if (listenMode() != Prefs.ListenMode.TAP_ONLY) {
            // Visible proof listening is armed after (re)start/update.
            handler.postDelayed({
                if (!destroyed && !listeningForCommand && !speaking &&
                    shouldAmbientListen()
                ) {
                    refreshListeningVisual()
                    showCaption(
                        if (alwaysHear()) "Listening… always hearing you"
                        else "Listening for \"x\"…", 4000)
                    backToIdle(4200)
                }
            }, 1200)
        }
        if (Prefs.consumeListenDefaultNotice(this)) {
            handler.postDelayed({
                if (!destroyed) showCaption(
                    "Now I always hear you — just talk, no wake word. " +
                    "Say \"x\" anytime too. Beep muted; change listening " +
                    "in settings (long-press me).",
                    9000
                )
            }, 3500)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TEST_WAKE, ACTION_TEST_HEARING ->
                handler.post { testHearing() }
            ACTION_SPEAK -> {
                // Timer/reminder fired: say it, wake pose, no greeting.
                val text = intent.getStringExtra(EXTRA_SPEAK_TEXT).orEmpty()
                if (text.isNotBlank()) handler.post {
                    if (destroyed) return@post
                    greetedThisStart = true // never greet over a reminder
                    setPose(R.drawable.pose_happy)
                    catView.state = CatState.SPEAKING
                    say(text)
                    backToIdle(8000)
                }
            }
        }
        return START_STICKY
    }

    /**
     * Settings "Test hearing": one explicit command-listen session,
     * in every listen mode. Caption gives Isaac the exact words to
     * say; the result caption reports Heard: "…" and the command
     * still runs (WhatsApp should open). No voiceprint capture is
     * started, so SpeechRecognizer owns the microphone alone.
     */
    private fun testHearing() {
        if (destroyed) return
        greetedThisStart = true // do not greet over the test
        stopSpeaking()
        thinking = false
        manualListeningPaused = false
        wakeBackoffMs = WAKE_RESTART_MS
        wakePausedUntil = 0L
        cancelWakeSession()
        testHearingPending = true
        catView.state = CatState.LISTENING
        setPose(R.drawable.pose_idle)
        showCaption("Say: open WhatsApp", 0)
        handler.postDelayed({
            if (!destroyed && testHearingPending) startCommandListen()
        }, 400)
    }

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
        catView = SiriCatView(this).apply { this.setPose(R.drawable.pose_wave) }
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
                    true
                }
                else -> false
            }
        }
        wm.addView(catView, catParams)
    }

    /**
     * Tap behaviour:
     *  - ambient listening (always-hear / wake-x): tap = STOP
     *    listening (caption says so), tap again = resume instantly.
     *  - spoken "sleep" pause: tap wakes him sooner.
     *  - while he is speaking: tap interrupts and listens.
     *  - tap-only: tap = talk, tap again = stop.
     */
    private fun onTap() {
        val now = SystemClock.elapsedRealtime()
        if (manualListeningPaused) {
            manualListeningPaused = false
            wakePausedUntil = 0L
            stopSpeaking()
            if (listenMode() == Prefs.ListenMode.TAP_ONLY) {
                startCommandListen()
            } else {
                resumeListeningNow(showCaption = true)
            }
            return
        }
        if (wakePausedUntil > now) {
            // "Sleep" pause: tap wakes him sooner, straight to listening.
            wakePausedUntil = 0L
            stopSpeaking()
            startCommandListen()
            return
        }
        if (speaking) {
            stopSpeaking()
            startCommandListen()
            return
        }
        if (listeningForCommand) {
            if (listenMode() == Prefs.ListenMode.TAP_ONLY) {
                stopListening(resumeAmbient = false)
                refreshListeningVisual()
                hideCaption()
            } else {
                // Tap-stop: stay stopped until Isaac taps again.
                manualListeningPaused = true
                stopListening(resumeAmbient = false)
                handler.removeCallbacks(wakeRunnable)
                catView.micLevel = 0f
                setPose(R.drawable.pose_idle)
                catView.state = CatState.IDLE
                showCaption("Paused — tap me to listen again.", 4000)
            }
            return
        }
        if (listenMode() != Prefs.ListenMode.TAP_ONLY &&
            (recognizerBusy || shouldAmbientListen())
        ) {
            // He is already listening because the screen is on;
            // this tap is the explicit stop.
            manualListeningPaused = true
            handler.removeCallbacks(wakeRunnable)
            cancelWakeSession()
            catView.micLevel = 0f
            setPose(R.drawable.pose_idle)
            catView.state = CatState.IDLE
            showCaption("Paused — tap me to listen again.", 4000)
            return
        }
        stopSpeaking()
        startCommandListen()
    }

    private fun openSettings() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun setPose(resId: Int) {
        currentPoseRes = resId
        if (::catView.isInitialized) catView.setPose(resId)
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
        // Morning first start: the richer greeting replaces this one.
        if (maybeMorningGreeting()) return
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

    /**
     * Proactive, light: first unlock (or first start) of the
     * morning, once per day — greeting + Tangier weather + today's
     * reminders + anime drop + usual app, only what is real.
     * Returns true if the morning greeting was used.
     */
    private fun maybeMorningGreeting(): Boolean {
        if (destroyed || speaking || thinking) return false
        val hour = LocalAbilities.hourNow()
        if (hour !in 5..12) return false
        val today = LocalAbilities.todayKey()
        if (Prefs.lastMorningGreetingDay(this) == today) return false
        Prefs.setLastMorningGreetingDay(this, today)
        Prefs.setLastGreetingAt(this, System.currentTimeMillis())
        Thread {
            val weather = LocalAbilities.weather(tomorrow = false)
            handler.post {
                if (destroyed) return@post
                val parts = mutableListOf("Good morning, my bro Isaac.")
                if (weather != null) parts.add(weather)
                val reminders = Reminders.todayTexts(this)
                if (reminders.isNotEmpty()) {
                    parts.add(
                        "Today you asked me to remind you: " +
                            reminders.take(3).joinToString(", ") + "."
                    )
                }
                when (Calendar.getInstance().get(Calendar.DAY_OF_WEEK)) {
                    Calendar.SATURDAY ->
                        parts.add("Black Clover drops today at 16:30.")
                    Calendar.FRIDAY ->
                        parts.add("Tokyo Revengers drops today at 19:30.")
                }
                LearnedMemory.usualAppNow(this)?.let { app ->
                    parts.add("You usually open $app around now — say the word.")
                }
                setPose(R.drawable.pose_wave)
                say(parts.joinToString(" "))
                backToIdle(10000)
            }
        }.start()
        return true
    }

    /**
     * Proactive, light: voice warning once per battery bucket
     * (20 / 15 / 10 percent) per day, unplugged only. Never nags.
     */
    private fun maybeLowBatteryWarning() {
        if (destroyed || speaking || thinking || listeningForCommand) return
        if (!screenOn) return
        val pct = LocalAbilities.batteryPercent(this) ?: return
        if (pct > 20 || LocalAbilities.isCharging(this)) return
        val bucket = when {
            pct <= 10 -> 10
            pct <= 15 -> 15
            else -> 20
        }
        val key = "${LocalAbilities.todayKey()}:$bucket"
        if (Prefs.lastLowBatteryWarn(this) == key) return
        Prefs.setLastLowBatteryWarn(this, key)
        setPose(R.drawable.pose_angry)
        say(
            "Battery is $pct percent, Isaac. Plug me in soon — " +
                "listening only pauses at 10 percent or less."
        )
        backToIdle(8000)
    }

    /**
     * Opening another app does NOT pause listening. Isaac's rule:
     * while the screen is on he keeps listening; only screen-off,
     * tap-stop, spoken "sleep", and his own speaking stop the mic.
     * The "Opening …" speech blocks the loop while it plays, and
     * onVoiceDone + the watchdog restart it right after.
     */
    private fun markAppOpened() {
        if (!speaking && !thinking) scheduleWake(WAKE_RESTART_MS)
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
    /**
     * Siri-like routing, commands first, brain last:
     * stop -> APP-OPEN (must win over local/brain, even in
     * always-hear; questions like "how do i open X" are excluded
     * by AppCommands.parseOpenCommand) -> corrections/aliases ->
     * memory -> time/date/battery -> weather -> timers/reminders/
     * alarm -> calc/convert -> Gemini bro brain with learned
     * memory + follow-up history.
     * Every real exchange feeds learning (local rules + Gemini
     * extraction) when learning is on; secrets are never stored.
     */
    private fun handleUserText(raw: String, heardOriginal: String = raw) {
        // Comprehension: mishearing dictionary first, so he acts
        // on what Isaac meant, not recognizer noise.
        var text = Comprehension.normalize(this, raw)
        var lower = text
        lastHeardText = heardOriginal.trim()
        lastHeardAt = SystemClock.elapsedRealtime()
        // Caption always shows Heard: "…" (and what he understood
        // when the dictionary changed it) before acting.
        showCaption(
            if (Comprehension.clean(heardOriginal) == text) {
                "Heard: “${heardOriginal.trim()}”"
            } else {
                "Heard: “${heardOriginal.trim()}” → understood: “$text”"
            }, 5000)

        // "stop" interrupts speech (also caught mid-speech in onHeard).
        if (lower in STOP_PHRASES) {
            stopSpeaking()
            setPose(R.drawable.pose_idle)
            showCaption("Stopped. Listening…", 2500)
            refreshListeningVisual()
            scheduleWake(WAKE_RESTART_MS)
            return
        }

        // ---- app-open commands WIN over everything below ----
        // "open WhatsApp" / "x open whats app" / "open the whatsapp
        // app" must open the app, never reach local abilities or
        // the Gemini brain (bug 2026-12-18: brain answered with a
        // Python webbrowser explanation). Questions ("how do i
        // open whatsapp") and extra context ("open whatsapp in
        // python") parse to null and fall through to the brain.
        AppCommands.parseOpenCommand(lower)?.let { appName ->
            // "no, open X" correction: learn the previous phrase
            // meant this, then open it.
            if (Regex("^(no|nope|not that|wrong)\\b").containsMatchIn(lower) &&
                Prefs.learningOn(this) && lastCommandText.isNotBlank()
            ) {
                LearnedMemory.learnAlias(this, lastCommandText, "open $appName")
                Comprehension.learnCorrection(
                    this, lastCommandText, "open $appName")
            }
            lastCommandText = text
            when (appName) {
                "anime", "animenana" -> {
                    recordHistory(text, "Opening animenana.")
                    openAnime()
                }
                "arc raiders" -> {
                    recordHistory(text, "ARC Raiders is a PC game; opening Steam page.")
                    openArcRaiders()
                }
                else -> {
                    val opened = AppCommands.openApp(this, appName)
                    if (opened != null) {
                        markAppOpened()
                        if (Prefs.learningOn(this)) {
                            LearnedMemory.recordAppUse(this, opened)
                        }
                        setPose(R.drawable.pose_happy)
                        say("Opening $opened.")
                        // Keep the heard phrase visible with the
                        // result (say() caption would replace it).
                        showCaption("Heard: “$lastHeardText” → Opening $opened.", 6000)
                        recordHistory(text, "Opening $opened.")
                    } else {
                        setPose(R.drawable.pose_angry)
                        say(
                            "I could not find " +
                                "${AppCommands.normalizeAppName(appName)} installed, Isaac. " +
                                "Say the app name exactly as it shows on your home screen."
                        )
                        showCaption(
                            "Heard: “$lastHeardText” → app not found.", 6000
                        )
                    }
                    backToIdle(5000)
                }
            }
            return
        }

        // Teach an alias: "when I say <phrase>, open <app>" /
        // "when I say <phrase> it means <command>".
        Regex("""^when i say (.+?)(?:,| it means| means) (.+)$""")
            .find(lower)?.let { m ->
                val phrase = m.groupValues[1].trim()
                val command = m.groupValues[2].trim()
                if (Prefs.learningOn(this) &&
                    LearnedMemory.learnAlias(this, phrase, command)
                ) {
                    setPose(R.drawable.pose_happy)
                    say("Learned. When you say \"$phrase\", I will: $command.")
                } else {
                    say("Learning is off, Isaac. Turn it on in settings first.")
                }
                backToIdle(6000)
                return
            }

        // Correction: "no, open X" / "no I meant open X" — learn that
        // the previous phrase meant this, then do it.
        val correction = Regex(
            """^(?:no|nope|not that|wrong)[, ]+(?:i meant |i mean )?(open|launch|start|run)\s+(.+)$"""
        ).find(lower)
        if (correction != null) {
            val command = "open ${correction.groupValues[2].trim()}"
            if (Prefs.learningOn(this) && lastCommandText.isNotBlank()) {
                LearnedMemory.learnAlias(this, lastCommandText, command)
                Comprehension.learnCorrection(this, lastCommandText, command)
            }
            text = command
            lower = command
            // fall through to the open-app handling below
        } else {
            // Learned alias rewrites the command before anything else.
            LearnedMemory.aliasFor(this, lower)?.let { aliased ->
                text = aliased
                lower = aliased.lowercase(Locale.US)
            }
        }
        lastCommandText = text

        // ---- memory commands ----
        if (lower.startsWith("remember:") || lower.startsWith("remember ")) {
            val note = text.substring("remember".length)
                .trimStart(':', ' ').trim()
            if (note.isNotEmpty() && note.lowercase(Locale.US) != "that") {
                if (LearnedMemory.looksSecret(note)) {
                    setPose(R.drawable.pose_angry)
                    say("That looks like a secret, Isaac. I never store " +
                        "passwords, keys or card numbers. Keep it off the cat.")
                    backToIdle(7000)
                    return
                }
                Prefs.addNote(this, note)
                if (Prefs.learningOn(this)) {
                    LearnedMemory.add(this, "fact", note)
                }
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
        if (lower.contains("what do you remember") ||
            lower.contains("what have you learned") ||
            lower == "your memory"
        ) {
            setPose(R.drawable.pose_happy)
            say(LearnedMemory.summary(this))
            backToIdle(10000)
            return
        }
        if (lower == "forget that" || lower == "forget the last one") {
            val removed = LearnedMemory.forgetLast(this)
            setPose(R.drawable.pose_happy)
            say(
                if (removed == null) "Nothing learned yet to forget, Isaac."
                else "Forgotten: ${removed.text}."
            )
            backToIdle(6000)
            return
        }
        if (lower == "forget everything" || lower == "clear your memory") {
            LearnedMemory.clearAll(this)
            Prefs.clearNotes(this)
            setPose(R.drawable.pose_happy)
            say("Memory cleared, Isaac. Fresh start — teach me again.")
            backToIdle(6000)
            return
        }
        if (lower == "stop learning" || lower == "do not learn") {
            Prefs.setLearningOn(this, false)
            say("Learning off. I will not save anything new about you.")
            backToIdle(6000)
            return
        }
        if (lower == "start learning" || lower == "learn again") {
            Prefs.setLearningOn(this, true)
            say("Learning on. I will remember what matters, never secrets.")
            backToIdle(6000)
            return
        }

        // ---- local abilities, no key needed ----
        if (lower == "time" ||
            Regex("""\b(what time|the time|time is it|current time)\b""")
                .containsMatchIn(lower)
        ) {
            answerLocal(LocalAbilities.timeNow(), "time")
            return
        }
        if (lower == "date" ||
            Regex("""\b(what day|what date|today's date|the date)\b""")
                .containsMatchIn(lower)
        ) {
            answerLocal(LocalAbilities.dateToday(), "date")
            return
        }
        if (lower.contains("battery")) {
            answerLocal(LocalAbilities.battery(this), "battery")
            return
        }
        // Weather, incl. follow-up "and tomorrow?" after weather.
        val weatherAsk = lower.contains("weather") ||
            lower.contains("temperature outside") ||
            (lastTopic == "weather" &&
                (lower.contains("tomorrow") || lower.startsWith("and ")))
        if (weatherAsk) {
            val tomorrow = lower.contains("tomorrow")
            setPose(R.drawable.pose_think)
            catView.state = CatState.THINKING
            Thread {
                val answer = LocalAbilities.weather(tomorrow)
                    ?: "I cannot reach the weather service, Isaac. " +
                        "Check internet and ask again."
                handler.post {
                    if (destroyed) return@post
                    answerLocal(answer, "weather")
                }
            }.start()
            return
        }
        // Timers: "timer 5 minutes", "set a timer for 10 minutes".
        if (lower.contains("timer")) {
            val seconds = LocalAbilities.parseDurationSeconds(lower)
            if (seconds != null) {
                Reminders.add(
                    this, System.currentTimeMillis() + seconds * 1000,
                    "Timer", "timer"
                )
                answerLocal(
                    "Timer set for ${LocalAbilities.describeDuration(seconds)}, Isaac.",
                    "timer"
                )
            } else {
                answerLocal("Timer for how long, Isaac? Say: timer 5 minutes.", "timer")
            }
            return
        }
        // Reminders: "remind me in 10 minutes to call home",
        // "remind me to buy bread in 1 hour".
        if (lower.startsWith("remind me")) {
            val seconds = LocalAbilities.parseDurationSeconds(lower)
            var what = LocalAbilities.digitsFromWords(lower)
                .removePrefix("remind me").trim()
            what = what.replace(
                Regex("""\bin\s+[\d ]+(seconds?|minutes?|mins?|hours?|hrs?)\b"""), ""
            ).trim()
            what = what.removePrefix("to ").trim()
                .ifBlank { "your reminder" }
            if (seconds != null) {
                Reminders.add(
                    this, System.currentTimeMillis() + seconds * 1000,
                    what, "reminder"
                )
                answerLocal(
                    "I will remind you in " +
                        "${LocalAbilities.describeDuration(seconds)}: $what.",
                    "reminder"
                )
            } else {
                answerLocal(
                    "Remind you when, Isaac? Say: remind me in 10 minutes to, " +
                        "then the thing.",
                    "reminder"
                )
            }
            return
        }
        if (lower.contains("my reminders") || lower.contains("my timers") ||
            lower == "reminders" || lower == "timers"
        ) {
            answerLocal(Reminders.describe(this), "reminder")
            return
        }
        if (lower.startsWith("cancel") &&
            (lower.contains("timer") || lower.contains("reminder"))
        ) {
            val kind = when {
                lower.contains("timer") && !lower.contains("reminder") -> "timer"
                lower.contains("reminder") && !lower.contains("timer") -> "reminder"
                else -> null
            }
            val count = Reminders.cancelKind(this, kind)
            answerLocal(
                if (count == 0) "Nothing to cancel, Isaac."
                else "Cancelled $count, Isaac.",
                "reminder"
            )
            return
        }
        // Alarm via the system clock app: "set an alarm for 7 am",
        // "wake me at 7:30".
        if (lower.contains("alarm") || lower.startsWith("wake me")) {
            val time = LocalAbilities.parseClockTime(lower)
            if (time == null) {
                answerLocal("Alarm for what time, Isaac? Say: set an alarm for 7 am.", "alarm")
                return
            }
            val (hour, minute) = time
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, "xs alarm")
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                markAppOpened()
                startActivity(intent)
                answerLocal(
                    "Clock app open with alarm ${"%d:%02d".format(hour, minute)}. " +
                        "Tap save there, Isaac — the clock owns alarms.",
                    "alarm"
                )
            } catch (_: Exception) {
                answerLocal("No clock app found for alarms, Isaac.", "alarm")
            }
            return
        }
        // Calculations + unit conversion.
        LocalAbilities.convert(text)?.let {
            answerLocal(it, "convert")
            return
        }
        LocalAbilities.calculate(text)?.let {
            answerLocal(it, "calc")
            return
        }
        // Learned favourites.
        if (lower.contains("favourite app") || lower.contains("favorite app") ||
            lower.contains("most used app")
        ) {
            val favourites = LearnedMemory.favouriteApps(this)
            answerLocal(
                if (favourites.isEmpty()) {
                    "Not enough yet, Isaac. Ask me to open apps and I learn."
                } else {
                    "Your most opened through me: " +
                        favourites.joinToString(", ") {
                            "${it.first} (${it.second})"
                        } + "."
                },
                "favourites"
            )
            return
        }

        if ("anime" in lower && ("watch" in lower || "open" in lower)) {
            recordHistory(text, "Opening animenana.")
            openAnime()
            return
        }
        if ("arc raiders" in lower) {
            recordHistory(text, "ARC Raiders is a PC game; opening Steam page.")
            openArcRaiders()
            return
        }

        // App-open is handled at the top of this function, before
        // local abilities and the brain — see parseOpenCommand.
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
            // One of the only stops: spoken sleep, 5 minutes.
            // Tap wakes sooner; watchdog respects the pause.
            setPose(R.drawable.pose_sleep)
            catView.state = CatState.SLEEP
            wakePausedUntil = SystemClock.elapsedRealtime() + SLEEP_PAUSE_MS
            handler.removeCallbacks(wakeRunnable)
            cancelWakeSession()
            say("Okay, sleeping 5 minutes. Tap me to wake me sooner.")
            return
        }

        // ---- comprehension gate: greeting local, commands never
        // answered with chat, only true questions/chat reach brain
        when (Comprehension.classify(lower, lastTopic)) {
            Comprehension.Intent.GREETING -> {
                setPose(R.drawable.pose_happy)
                say("Hey, my bro Isaac. What do you need?")
                recordHistory(text, "Hey, my bro Isaac. What do you need?")
                backToIdle(6000)
                return
            }
            Comprehension.Intent.COMMAND_UNKNOWN -> {
                setPose(R.drawable.pose_think)
                say("I heard \"$text\", Isaac, but I do not know that " +
                    "command yet. Say it another way — like open, " +
                    "call, search, timer or weather.")
                showCaption(
                    "Heard: “$lastHeardText” → unknown command, " +
                        "asked instead of guessing.", 7000)
                backToIdle(8000)
                scheduleWake(WAKE_RESTART_MS)
                return
            }
            else -> Unit
        }

        // ---- Gemini bro brain, with memory + follow-up history ----
        setPose(R.drawable.pose_think)
        catView.state = CatState.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        handler.removeCallbacks(wakeRunnable)
        val key = Prefs.geminiKey(this)
        val notes = Prefs.notes(this)
        val memoryBlock =
            if (Prefs.learningOn(this)) LearnedMemory.promptBlock(this, text) else ""
        val historySnapshot = history.toList()
        Thread {
            val answer = GeminiClient.ask(key, text, notes, memoryBlock, historySnapshot)
            handler.post {
                thinking = false
                if (destroyed) return@post
                setPose(R.drawable.pose_happy)
                say(answer)
                recordHistory(text, answer)
                backToIdle(9000)
            }
            // Learning pass after the exchange (background, silent).
            learnAfterExchange(key, text, answer)
        }.start()
    }

    /** Local answer: speak, remember topic + history, learn locally. */
    private fun answerLocal(answer: String, topic: String) {
        lastTopic = topic
        setPose(R.drawable.pose_happy)
        catView.state = CatState.SPEAKING
        say(answer)
        recordHistory(lastCommandText, answer)
        if (Prefs.learningOn(this)) {
            LearnedMemory.extractLocal(this, lastCommandText)
        }
        backToIdle(8000)
    }

    private fun recordHistory(user: String, xs: String) {
        if (user.isBlank() || xs.isBlank()) return
        history.add(user to xs.take(300))
        while (history.size > 8) history.removeAt(0)
    }

    /**
     * After a brain exchange: local rules first, then a Gemini
     * extraction pass (durable facts/preferences/routines/
     * corrections). Silent — caption only if something new was
     * learned, so Isaac sees learning happen without spam.
     * Secrets are refused at every layer.
     */
    private fun learnAfterExchange(key: String, userText: String, answer: String) {
        if (!Prefs.learningOn(this)) return
        if (LearnedMemory.looksSecret(userText)) return
        val learned = mutableListOf<String>()
        learned.addAll(LearnedMemory.extractLocal(this, userText))
        if (key.isNotBlank()) {
            for ((type, fact) in GeminiClient.extractFacts(key, userText, answer)) {
                if (LearnedMemory.add(this, type, fact)) learned.add(fact)
            }
        }
        if (learned.isNotEmpty()) {
            handler.post {
                if (!destroyed && !speaking) {
                    showCaption("Learned: ${learned.first()}", 5000)
                }
            }
        }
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
        // Caption always Heard: "…" then the action/answer.
        val heardRecent = lastHeardText.isNotBlank() &&
            SystemClock.elapsedRealtime() - lastHeardAt < 20000L &&
            !text.startsWith("Heard:")
        showCaption(
            if (heardRecent) "Heard: “$lastHeardText”\n$text" else text,
            8000)
        speaking = true
        speakingSince = SystemClock.elapsedRealtime()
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
        // Speaking was the only pause: straight back to listening.
        refreshListeningVisual()
        scheduleWake(WAKE_RESTART_MS)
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
            refreshListeningVisual()
            scheduleWake(WAKE_RESTART_MS)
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
                            refreshListeningVisual()
                            scheduleWake(WAKE_RESTART_MS)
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
                        refreshListeningVisual()
                        scheduleWake(WAKE_RESTART_MS)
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
     * Command and wake listen: partial results on, ONLINE recognizer
     * allowed. EXTRA_PREFER_OFFLINE was the wake killer: with no
     * offline English model downloaded, wake sessions errored out
     * instantly and never heard anything, while tap-to-talk (online)
     * worked — exactly Isaac's "only hears me if I tap him".
     */
    private fun listenIntent(wake: Boolean = false): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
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
        }

    private fun listenMode(): Prefs.ListenMode = Prefs.listenMode(this)
    private fun alwaysHear(): Boolean =
        listenMode() == Prefs.ListenMode.ALWAYS_HEAR
    private fun lowBatteryMode(): Boolean =
        listenMode() != Prefs.ListenMode.TAP_ONLY

    /**
     * Should ambient listening be running right now? Isaac's rule
     * (2026-12-18): listen as long as the screen is on. The only
     * stops are screen-off, tap-stop, spoken "sleep" (5 min), his
     * own speaking (checked by callers/watchdog), tap-only mode,
     * voice enrollment holding the mic, and battery <=10% unplugged.
     * No idle timeout exists anywhere in this loop.
     */
    private fun shouldAmbientListen(): Boolean {
        if (destroyed || manualListeningPaused) return false
        if (listenMode() == Prefs.ListenMode.TAP_ONLY) return false
        if (!screenOn) return false
        if (wakePausedUntil > SystemClock.elapsedRealtime()) return false
        if (Prefs.enrollPauseUntil(this) > System.currentTimeMillis()) return false
        return batteryGateOk()
    }

    /**
     * Rings always tell the truth: LISTENING pulse whenever ambient
     * listening should run (even between recognizer sessions, in
     * the 800ms restart gap), SPEAKING/THINKING while busy, SLEEP
     * only for the spoken-sleep pause, IDLE for tap-stop/screen-off/
     * tap-only/battery pause.
     */
    private fun refreshListeningVisual() {
        if (!::catView.isInitialized || destroyed) return
        catView.state = when {
            speaking -> CatState.SPEAKING
            thinking -> CatState.THINKING
            listeningForCommand -> CatState.LISTENING
            wakePausedUntil > SystemClock.elapsedRealtime() &&
                !manualListeningPaused -> CatState.SLEEP
            shouldAmbientListen() -> CatState.LISTENING
            else -> CatState.IDLE
        }
        if (catView.state == CatState.LISTENING &&
            currentPoseRes == R.drawable.pose_sleep
        ) {
            setPose(R.drawable.pose_idle)
        }
    }

    /** Resume ambient listening NOW (screen-on, settings, charge). */
    private fun resumeListeningNow(showCaption: Boolean = false) {
        if (destroyed) return
        handler.removeCallbacks(wakeRunnable)
        refreshListeningVisual()
        if (!shouldAmbientListen() || speaking || thinking ||
            listeningForCommand || recognizerBusy
        ) return
        if (showCaption) {
            showCaption(
                if (alwaysHear()) "Listening… always hearing you"
                else "Listening for \"x\"…",
                3000
            )
        }
        startWakeListen()
    }

    /**
     * 5-second watchdog. Refreshes the real screen state (in case a
     * broadcast was missed), clears stuck speaking/thinking/session
     * flags, and if ambient listening should run but no recognizer
     * session is active, restarts it immediately. While the screen
     * stays on, he can never idle-stop.
     */
    private fun watchdogTick() {
        if (destroyed) return
        try {
            screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
        } catch (_: Exception) {}
        clearStuckFlags()
        if (shouldAmbientListen() && !speaking && !thinking &&
            !listeningForCommand && !recognizerBusy
        ) {
            handler.removeCallbacks(wakeRunnable)
            startWakeListen()
        }
        refreshListeningVisual()
    }

    /**
     * Battery gate: while the screen is on he listens down to 10%.
     * Only <=10% unplugged pauses ambient listening (charging or
     * back above 10% resumes instantly via the battery receiver +
     * watchdog). Tap-to-talk is never gated. Reads the sticky
     * battery intent, so checking costs nothing.
     */
    private fun batteryGateOk(): Boolean {
        if (listenMode() == Prefs.ListenMode.TAP_ONLY) return true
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
     * The ONLY way the ambient loop restarts. NEVER a dead end:
     * guards re-check via the watchdog, and every error/no-match
     * lands back here with an 800ms restart. Tap-stop, tap-only,
     * screen-off and spoken sleep are respected by
     * shouldAmbientListen() inside startWakeListen().
     */
    private fun scheduleWake(delayMs: Long = WAKE_RESTART_MS) {
        handler.removeCallbacks(wakeRunnable)
        if (destroyed || manualListeningPaused) return
        if (listenMode() == Prefs.ListenMode.TAP_ONLY) {
            cancelWakeSession() // tap-only: ambient loop must never run
            refreshListeningVisual()
            return
        }
        val pauseLeft = wakePausedUntil - SystemClock.elapsedRealtime()
        val wait = maxOf(delayMs, pauseLeft).coerceAtLeast(0L)
        handler.postDelayed(wakeRunnable, wait)
        refreshListeningVisual()
    }

    /** Any recognizer error: restart in 800ms, no backoff growth.
     *  (Backoff was deafness: "xs" landed in the growing gap.) */
    private fun scheduleWakeAfterFailure() {
        wakeBackoffMs = WAKE_RESTART_MS
        scheduleWake(WAKE_RESTART_MS)
    }

    private fun markSuppressError() {
        suppressNextError = true
        suppressErrorUntil = SystemClock.elapsedRealtime() + 1500L
    }

    private fun cancelWakeSession() {
        if (!listeningForCommand && recognizerBusy) {
            markSuppressError()
            muteBeepBriefly() // silence the end-of-listen beep too
            try { recognizer?.cancel() } catch (_: Exception) {}
            recognizerBusy = false
            }
    }

    /** Watchdogs: a stuck flag must never silence wake forever. */
    private fun clearStuckFlags() {
        val now = SystemClock.elapsedRealtime()
        if (speaking && speakingSince > 0 && now - speakingSince > 60000L) {
            speaking = false // TTS callback was missed
        }
        if (thinking && thinkingSince > 0 && now - thinkingSince > 90000L) {
            thinking = false // Gemini call hung past its own timeouts
        }
        if (recognizerBusy && !listeningForCommand &&
            wakeSessionStartedAt > 0 && now - wakeSessionStartedAt > 25000L
        ) {
            // Recognizer session died without any callback: recycle it.
            markSuppressError()
            try { recognizer?.cancel() } catch (_: Exception) {}
            try { recognizer?.destroy() } catch (_: Exception) {}
            recognizer = null
            recognizerBusy = false
        }
    }

    /** Explicit command listen (tap-only, bare "x", clarification). */
    private fun startCommandListen() {
        manualListeningPaused = false
        handler.removeCallbacks(wakeRunnable)
        stopSpeaking()
        listeningForCommand = true
        setPose(R.drawable.pose_idle)
        catView.state = CatState.LISTENING
        catView.micLevel = 0f
        showCaption(
            if (testHearingPending) "Say: open WhatsApp" else "Listening…", 0)
        if (recognizerBusy) {
            // Wake session still holding the mic: cancel it, start fresh.
            markSuppressError()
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
            refreshListeningVisual()
            say("Mic is busy. Tap me and try again.")
            scheduleWake(WAKE_RESTART_MS)
        }
    }

    private fun stopListening(resumeAmbient: Boolean = true) {
        testHearingPending = false
        listeningForCommand = false
        catView.micLevel = 0f
        if (recognizerBusy) {
            markSuppressError()
            muteBeepBriefly() // silence the end-of-listen beep too
            try { recognizer?.cancel() } catch (_: Exception) {}
            recognizerBusy = false
        }
        if (resumeAmbient) scheduleWake(WAKE_RESTART_MS)
    }

    /**
     * Ambient listen session (always-hear / wake-x). Screen on =
     * listening: this is called on start, screen-on, after every
     * phrase/error (800ms), after speaking, and by the 5s watchdog
     * if a session ever dies. Beep muted at start/end; the rings
     * show LISTENING the whole time, including restart gaps.
     */
    private fun startWakeListen() {
        if (destroyed) return
        clearStuckFlags()
        if (!shouldAmbientListen()) {
            // Screen-off / tap-stop / sleep / tap-only / battery
            // <=10% / enrollment: a real stop. Watchdog + receivers
            // resume the moment the stop clears.
            refreshListeningVisual()
            return
        }
        if (listeningForCommand || speaking || thinking || recognizerBusy) {
            // Busy is a pause, not a stop: re-check in 800ms, and
            // the watchdog backs that up every 5s.
            scheduleWake(WAKE_RECHECK_MS)
            refreshListeningVisual()
            return
        }
        try {
            val r = ensureRecognizer() ?: run {
                Prefs.setWakeError(this, "no speech recognizer on phone",
                    System.currentTimeMillis())
                scheduleWakeAfterFailure(); return
            }
            recognizerBusy = true
            wakeSessionStartedAt = SystemClock.elapsedRealtime()
            partialWakeHandled = false
            if (System.currentTimeMillis() - Prefs.wakeSessionAt(this) > 30000L) {
                Prefs.setWakeSessionAt(this, System.currentTimeMillis())
            }
            refreshListeningVisual() // rings = listening pulse
            // SpeechRecognizer owns the mic alone. Never start a
            // parallel AudioRecord here: on the S9 that conflict
            // broke hearing/answering.
            startListeningQuietly(r, listenIntent(wake = true))
        } catch (e: Exception) {
            recognizerBusy = false
            Prefs.setWakeError(this, "mic start failed: ${e.message}",
                System.currentTimeMillis())
            scheduleWakeAfterFailure()
        }
    }

    private fun wakeErrorName(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "audio error"
        SpeechRecognizer.ERROR_CLIENT -> "recognizer client error"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "mic permission missing"
        SpeechRecognizer.ERROR_NETWORK -> "network error (online recognizer)"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network timeout"
        SpeechRecognizer.ERROR_NO_MATCH -> "no match"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "recognizer busy"
        SpeechRecognizer.ERROR_SERVER -> "recognizer server error"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "speech timeout"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "language not supported"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language unavailable (offline model?)"
        else -> "recognizer error $error"
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            muteBeepBriefly() // silence the end-of-listen beep too
            catView.micLevel = 0f
            recognizerBusy = false
            val heard = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val scores = results
                ?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                ?.toList().orEmpty()
            onHeard(heard, scores)
        }
        override fun onError(error: Int) {
            muteBeepBriefly() // silence the end-of-listen beep too
            catView.micLevel = 0f
            recognizerBusy = false
                val suppressed = suppressNextError &&
                SystemClock.elapsedRealtime() <= suppressErrorUntil
            suppressNextError = false
            if (suppressed) {
                // Our own cancel(). Still keep the loop alive: the old
                // code returned here, and one stale suppress flag ate
                // a real error and killed wake until the next tap.
                if (!listeningForCommand) scheduleWake(WAKE_RESTART_MS)
                return
            }
            if (listeningForCommand) {
                val wasTest = testHearingPending
                testHearingPending = false
                listeningForCommand = false
                setPose(R.drawable.pose_idle)
                showCaption(
                    if (wasTest) "Test hearing: heard nothing. " +
                        "Tap Test hearing and say: open WhatsApp"
                    else "I did not catch that — still listening, say it again.",
                    6000)
                refreshListeningVisual()
                scheduleWake(WAKE_RESTART_MS)
                return
            }
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    // Normal silent cycle, not a failure: restart fast,
                    // reset backoff. (Doubling backoff here was what
                    // stretched gaps to 15s of deafness.)
                    wakeBackoffMs = WAKE_RESTART_MS
                    scheduleWake(WAKE_RESTART_MS)
                }
                else -> {
                    Prefs.setWakeError(
                        this@OverlayService, wakeErrorName(error),
                        System.currentTimeMillis()
                    )
                    if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                        error == SpeechRecognizer.ERROR_CLIENT ||
                        error == SpeechRecognizer.ERROR_AUDIO
                    ) {
                        // Wedged recognizer: recycle before next session.
                        try { recognizer?.destroy() } catch (_: Exception) {}
                        recognizer = null
                    }
                    scheduleWakeAfterFailure()
                }
            }
        }
        override fun onReadyForSpeech(params: Bundle?) {
            if (!listeningForCommand) {
                Prefs.setWakeSessionAt(this@OverlayService, System.currentTimeMillis())
            }
        }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            // Wake-x mode: stay visually quiet until "x" is heard.
            // Always-hear shows the waveform so Isaac sees he hears.
            if (!listeningForCommand && !alwaysHear()) return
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
            if (alwaysHear()) {
                // "stop" cuts him off mid-speech, even on a partial.
                val stopHit = partials.firstOrNull {
                    it.lowercase(Locale.US).trim('.', '!', '?') in STOP_PHRASES
                }
                if (stopHit != null && speaking && !isOwnEcho(stopHit)) {
                    markSuppressError()
                    muteBeepBriefly()
                    try { recognizer?.cancel() } catch (_: Exception) {}
                    recognizerBusy = false
                    stopSpeaking()
                    setPose(R.drawable.pose_idle)
                    showCaption("Stopped. Listening…", 2500)
                    refreshListeningVisual()
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
                // Live caption of what he is hearing; act on the
                // final result so commands are not cut off early.
                if (!speaking && !thinking) {
                    partials.firstOrNull()?.let { showCaption("“$it”", 2500) }
                }
                return
            }
            // Wake-x: trigger as soon as a partial clearly starts
            // with a wake variant ("x" alone, or wake + command).
            if (partialWakeHandled || speaking || thinking) return
            val hit = partials.firstOrNull { p ->
                val (isWake, cmd) = splitWake(p)
                isWake && (cmd.isEmpty() || cmd.split(" ").size >= 2)
            } ?: return
            partialWakeHandled = true
            markSuppressError()
            muteBeepBriefly()
            try { recognizer?.cancel() } catch (_: Exception) {}
            recognizerBusy = false
            onHeard(listOf(hit))
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    /** Wake variants for "x" (Isaac's order 2026-12-18: "xs" was
     *  not caught, just "x"), xs variants kept. Longest first. */
    private fun splitWake(text: String): Pair<Boolean, String> {
        val clean = text.trim().replace(Regex("[.,!?]"), "")
            .replace(Regex("\\s+"), " ")
        val lower = clean.lowercase(Locale.US)
        val variants = listOf(
            "hey xs", "ok xs", "okay xs", "yes xs",
            "hey x", "ok x", "okay x", "yes x",
            "x s", "ex es", "excess", "exes", "axis", "eggs",
            "iks", "xs", "ex", "x"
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
            "whatsapp", "whats app", "whatsap", "youtube", "instagram",
            "tiktok", "telegram",
            "weather", "timer", "remind", "alarm", "battery", "time",
            "stop", "forget", "calculate")
        return alts.maxByOrNull { alt ->
            val lower = alt.lowercase(Locale.US)
            var score = 0
            // A clean app-open command beats a longer garbled
            // alternative that would fall through to the brain.
            if (AppCommands.parseOpenCommand(alt) != null) score += 30
            if (splitWake(alt).first) score += 10
            score += keywords.count { it in lower } * 4
            score += minOf(alt.split(" ").size, 8) // fuller phrase beats fragment
            score
        }.orEmpty()
    }

    /** True if heard text is (mostly) xs's own last spoken line. */
    private fun isOwnEcho(heard: String): Boolean {
        if (lastSayText.isBlank()) return false
        if (SystemClock.elapsedRealtime() - lastSayAt > 30000L) return false
        fun words(t: String) = t.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9 ]"), " ").split(" ")
            .filter { it.length > 2 }.toSet()
        val h = words(heard); val mine = words(lastSayText)
        if (h.isEmpty() || mine.isEmpty()) return false
        return h.count { it in mine }.toFloat() / h.size >= 0.7f
    }

    /**
     * Comprehension gate for every heard phrase: alternatives +
     * confidence scores go through Comprehension.judge (intent
     * router + mishearing dictionary). Clear -> act. Alternatives
     * disagree -> "I heard X — did you mean Y?" (yes/no next).
     * Garbled -> "say again", never a random chat answer.
     */
    private fun onHeard(
        alternatives: List<String>,
        scores: List<Float> = emptyList()
    ) {
        val heard = bestAlternative(alternatives)
        if (testHearingPending) {
            testHearingPending = false
            if (heard.isNotBlank()) {
                lastHeardText = heard
                lastHeardAt = SystemClock.elapsedRealtime()
                showCaption("Heard: “$heard”", 6000)
            }
        }
        val heardLower = heard.lowercase(Locale.US).trim('.', '!', '?')
        // "stop" interrupts him mid-speech, Siri-style.
        if (heardLower in STOP_PHRASES && !isOwnEcho(heard)) {
            stopSpeaking()
            thinking = false
            listeningForCommand = false
            pendingClarifyCandidate = ""
            setPose(R.drawable.pose_idle)
            showCaption("Heard: “$heard” → Stopped. Listening…", 3000)
            refreshListeningVisual()
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        if ((speaking || thinking) && !listeningForCommand &&
            pendingClarifyCandidate.isEmpty()
        ) {
            scheduleWake(WAKE_RESTART_MS); return
        }
        if (heard.isNotEmpty() && !listeningForCommand && isOwnEcho(heard)) {
            scheduleWake(WAKE_RESTART_MS); return
        }
        if (heard.isEmpty()) {
            if (listeningForCommand) {
                listeningForCommand = false
                setPose(R.drawable.pose_idle)
                showCaption("I did not catch that — still listening.", 4000)
                refreshListeningVisual()
            }
            scheduleWake(WAKE_RESTART_MS)
            return
        }

        // Pending clarification: yes = do the candidate (and learn
        // the mishearing), no = ask him to say it again.
        if (pendingClarifyCandidate.isNotEmpty() &&
            SystemClock.elapsedRealtime() - pendingClarifyAt < 30000L
        ) {
            val answer = Comprehension.clean(heard)
            val candidate = pendingClarifyCandidate
            val wasHeard = pendingClarifyHeard
            when (answer) {
                "yes", "yeah", "yep", "ok", "okay", "correct", "right" -> {
                    pendingClarifyCandidate = ""
                    listeningForCommand = false
                    if (Prefs.learningOn(this)) {
                        Comprehension.learnCorrection(this, wasHeard, candidate)
                    }
                    handleUserText(candidate, wasHeard)
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
                "no", "nope", "wrong", "not that" -> {
                    pendingClarifyCandidate = ""
                    listeningForCommand = false
                    setPose(R.drawable.pose_think)
                    lastHeardText = heard
                    lastHeardAt = SystemClock.elapsedRealtime()
                    say("Okay, say it again, Isaac — slow and clear.")
                    handler.postDelayed({ startCommandListen() }, 1600)
                    return
                }
                else -> pendingClarifyCandidate = "" // new phrase wins
            }
        }

        // Strip wake prefix from every alternative, keep scores aligned.
        val strippedAlts = mutableListOf<String>()
        val strippedScores = mutableListOf<Float>()
        var anyWake = false
        alternatives.forEachIndexed { i, alt ->
            val (isWake, cmd) = splitWake(alt)
            if (isWake) anyWake = true
            strippedAlts.add(if (isWake) cmd else alt.trim())
            scores.getOrNull(i)?.let { strippedScores.add(it) }
        }
        val commandAlts = strippedAlts.filter { it.isNotBlank() }

        // Bare "x"/"xs" -> "Yes, Isaac?" then listen for the command.
        if (commandAlts.isEmpty() && anyWake) {
            listeningForCommand = false
            Prefs.setWakeHeardAt(this, System.currentTimeMillis())
            wakeBackoffMs = WAKE_RESTART_MS
            setPose(R.drawable.pose_happy)
            lastHeardText = heard
            lastHeardAt = SystemClock.elapsedRealtime()
            say("Yes, Isaac?")
            handler.postDelayed({ startCommandListen() }, 1400)
            return
        }
        if (commandAlts.isEmpty()) {
            scheduleWake(WAKE_RESTART_MS); return
        }

        val wasTap = listeningForCommand
        if (!wasTap) {
            if (!alwaysHear() && !anyWake) {
                // Wake-x mode: only react to "x …" / "xs …"
                scheduleWake(WAKE_RESTART_MS); return
            }
            // Always-hear: single stray word = noise, show only.
            val topWords = commandAlts[0].split(" ").filter { it.isNotBlank() }
            val oneWordCommands = setOf(
                "sleep", "notes", "anime", "weather", "battery",
                "time", "date", "reminders", "timers", "hi", "hello"
            )
            if (alwaysHear() && !anyWake && topWords.size < 2 &&
                Comprehension.clean(commandAlts[0]) !in oneWordCommands
            ) {
                showCaption("Heard: “$heard”", 2000)
                scheduleWake(WAKE_RESTART_MS)
                return
            }
        }
        listeningForCommand = false
        Prefs.setWakeHeardAt(this, System.currentTimeMillis())
        wakeBackoffMs = WAKE_RESTART_MS

        when (val verdict = Comprehension.judge(
            this, commandAlts, strippedScores, lastTopic
        )) {
            is Comprehension.Verdict.Act -> {
                handleUserText(verdict.text, heard)
                scheduleWake(WAKE_RESTART_MS)
            }
            is Comprehension.Verdict.Clarify -> {
                pendingClarifyHeard = verdict.heard
                pendingClarifyCandidate = verdict.candidate
                pendingClarifyAt = SystemClock.elapsedRealtime()
                setPose(R.drawable.pose_think)
                lastHeardText = verdict.heard
                lastHeardAt = SystemClock.elapsedRealtime()
                say("I heard \"${verdict.heard}\" — did you mean " +
                    "\"${verdict.candidate}\"? Say yes or no.")
                showCaption(
                    "Heard: “${verdict.heard}” — did you mean " +
                        "“${verdict.candidate}”? Yes / no.", 10000)
                handler.postDelayed({
                    if (pendingClarifyCandidate.isNotEmpty() && !destroyed) {
                        startCommandListen()
                    }
                }, 2200)
            }
            is Comprehension.Verdict.SayAgain -> {
                setPose(R.drawable.pose_think)
                lastHeardText = verdict.heard.ifBlank { heard }
                lastHeardAt = SystemClock.elapsedRealtime()
                // Speak only when Isaac clearly addressed him (tap,
                // wake word, or a multi-word phrase) — always-hear
                // background noise gets a caption, not a voice.
                val addressed = wasTap || anyWake ||
                    verdict.heard.split(" ").size >= 2
                if (addressed) {
                    say("I heard \"${verdict.heard}\", Isaac, but I did " +
                        "not understand. Say it again, slow and clear.")
                    handler.postDelayed({ startCommandListen() }, 2200)
                } else {
                    showCaption("Heard: “${verdict.heard}” — not clear.", 3000)
                    scheduleWake(WAKE_RESTART_MS)
                }
            }
        }
    }
}
