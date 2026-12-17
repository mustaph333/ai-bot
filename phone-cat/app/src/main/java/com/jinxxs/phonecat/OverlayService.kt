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
    private var wakePausedUntil = 0L        // e.g. after opening another app
    private var lastBatteryGateOk = true    // act only on gate transitions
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
        private const val WAKE_MIN_MS = 3000L        // always-listen
        private const val WAKE_MAX_MS = 30000L
        private const val LOW_WAKE_MIN_MS = 5000L    // low-battery duty cycle
        private const val LOW_WAKE_MAX_MS = 60000L
        private const val LOW_BATTERY_MIN_PCT = 25   // pause at/below, unplugged
        private const val APP_OPEN_PAUSE_MS = 45000L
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
        scheduleWake(4000)
        armSleep()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        try { wm.removeView(catView) } catch (_: Exception) {}
        caption?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        try { recognizer?.cancel() } catch (_: Exception) {}
        recognizer?.destroy()
        recognizer = null
        recognizerBusy = false
        if (::cloudTts.isInitialized) cloudTts.stop()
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
        val msg = "Welcome back, Isaac. How is your day? Want to watch anime, or play ARC Raiders?"
        handler.postDelayed({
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
        if (::cloudTts.isInitialized) cloudTts.stop()
        tts?.stop()
        speaking = false
    }

    private fun say(text: String) {
        showCaption(text, 7000)
        speaking = true
        handler.removeCallbacks(wakeRunnable) // never listen over his own voice
        val key = Prefs.geminiKey(this)
        if (Prefs.voiceMode(this) == Prefs.VoiceMode.CLOUD && key.isNotBlank()) {
            // Deep Gemini cloud voice (Charon default). Falls back to the
            // phone voice for anything it could not speak: no internet,
            // quota hit, API error. Uses Isaac's free Gemini quota.
            cloudTts.speak(
                apiKey = key,
                voiceName = Prefs.cloudVoiceName(this),
                text = text,
                onStart = {
                    if (!listeningForCommand) catView.state = CatState.SPEAKING
                },
                onDone = {
                    speaking = false
                    if (!listeningForCommand && catView.state == CatState.SPEAKING) {
                        catView.state = CatState.IDLE
                    }
                    scheduleWake(wakeMinMs())
                },
                onFallback = { rest -> speakWithPhone(rest) }
            )
        } else {
            speakWithPhone(text)
        }
    }

    private fun speakWithPhone(text: String) {
        val engine = tts
        if (ttsReady && engine != null) {
            speaking = true
            handler.removeCallbacks(wakeRunnable)
            VoiceHelper.apply(engine, Prefs.voiceName(this))
            catView.state = CatState.SPEAKING
            VoiceHelper.speak(engine, text)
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
                    // Last sentence done -> glow settles back to idle.
                    if (utteranceId?.startsWith("xs-") == true &&
                        engine.isSpeaking.not()
                    ) {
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
     * (no network wake-ups), partial results off (less CPU) — he only
     * needs the final "xs …" result. Note: EXTRA_PREFER_OFFLINE is a
     * preference; if no offline English model is downloaded Android may
     * still go online or fail, and the backoff covers failures.
     */
    private fun listenIntent(wake: Boolean = false): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            val lowWake = wake && lowBatteryMode()
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, !lowWake)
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
     * Minimum gap between mic opens (3s always / 5s low-battery), so no
     * beep/indicator spam. Low-battery also requires the battery gate.
     */
    private fun scheduleWake(delayMs: Long = wakeBackoffMs) {
        handler.removeCallbacks(wakeRunnable)
        if (destroyed || listenMode() == Prefs.ListenMode.TAP_ONLY ||
            listeningForCommand || speaking || thinking || !screenOn ||
            recognizerBusy || !batteryGateOk()
        ) return
        val pauseLeft = wakePausedUntil - SystemClock.elapsedRealtime()
        val wait = maxOf(delayMs, pauseLeft, wakeMinMs())
        handler.postDelayed(wakeRunnable, wait)
    }

    /** Error / no-match: wait current backoff, then double it
     *  (cap 30s always / 60s low-battery — the duty cycle). */
    private fun scheduleWakeAfterFailure() {
        wakeBackoffMs = maxOf(wakeBackoffMs, wakeMinMs())
        scheduleWake(wakeBackoffMs)
        wakeBackoffMs = (wakeBackoffMs * 2).coerceAtMost(wakeMaxMs())
    }

    private fun cancelWakeSession() {
        if (!listeningForCommand && recognizerBusy) {
            suppressNextError = true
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
            r.startListening(listenIntent())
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
            try { recognizer?.cancel() } catch (_: Exception) {}
            recognizerBusy = false
        }
        scheduleWake(wakeMinMs())
    }

    /** Wake-listen for "xs" (opt-in mode, backoff between tries;
     *  low-battery adds offline + battery gate + longer duty cycle). */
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
            r.startListening(listenIntent(wake = true))
        } catch (_: Exception) {
            recognizerBusy = false
            scheduleWakeAfterFailure()
        }
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            catView.micLevel = 0f
            recognizerBusy = false
            val heard = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            onHeard(heard)
        }
        override fun onError(error: Int) {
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
        override fun onEndOfSpeech() { catView.micLevel = 0f }
        override fun onPartialResults(partialResults: Bundle?) {
            if (!listeningForCommand) return
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (partial.isNotEmpty()) showCaption("“$partial”", 0)
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun onHeard(heard: String) {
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
        val lower = heard.lowercase(Locale.US)
        val wakeWords = listOf("xs", "ex es", "excess", "ex s")
        val startsWithWake = wakeWords.any { lower == it || lower.startsWith("$it ") }
        fun stripWake(): String =
            wakeWords.firstOrNull { lower.startsWith(it) }
                ?.let { heard.substring(it.length).trim() } ?: heard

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
