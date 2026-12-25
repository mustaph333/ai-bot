package com.jinxxs.phonecat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.Manifest
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.NetworkCapabilities
import android.content.pm.ServiceInfo
import android.os.Build
import android.net.ConnectivityManager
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
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import java.util.Locale
import kotlin.math.abs

/**
 * Bro overlay outside the app: ONLY a small circular
 * animated orb — no bar, no text, no buttons (the long
 * bottom bar covered the screen and could not be moved).
 * Status shows as orb colour/animation. Drag = move
 * (snaps to the nearest edge, position saved),
 * tap = pause/resume, double-tap = stop session,
 * long-press = settings. No character.
 *
 * Skydive-style session model:
 *  - Session OFF: microphone off, screen session off. Bro does
 *    not listen or read/act on the screen.
 *  - Start session (after explicit consent on the start
 *    screen): continuous listening, "What would you like to
 *    do?", voice navigation/actions.
 *  - Pause: microphone and screen actions pause until Resume.
 *  - Stop / spoken "stop": session ends, indicators off.
 *  - Tap orb = start/pause/resume, drag = move,
 *    long-press = settings.
 */
class OverlayService : Service(), TextToSpeech.OnInitListener {

    private lateinit var wm: WindowManager
    private lateinit var orbView: BroFloatingOrbView
    private lateinit var orbParams: WindowManager.LayoutParams
    // One overlay window only: the circular orb. Heard/
    // understood text is accessibility-only (never drawn
    // outside the app); the home screen keeps its bar.
    private var captionHideRunnable: Runnable? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var edgeTts: EdgeTts
    private var recognizer: SpeechRecognizer? = null
    // Offline wake ear (BroWake.kt). Created in onCreate;
    // pauses whenever Bro speaks / a command listen
    // owns the mic, resumes after. If it ever fails, the
    // recognizer wake loop covers for 10 minutes (screen on).
    private var broWake: BroWakeEngine? = null
    private var broWakeFailedUntil = 0L
    private var bixbyModelNoticeShown = false
    private var wakeLock: PowerManager.WakeLock? = null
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
    private var partialWakeHandled = false // one early trigger per wake session        // e.g. after opening another app
    private var lastBatteryGateOk = true    // act only on gate transitions
    // Anti-spam: one speech at a time, identical text deduped 30s,
    // greeting once per service start AND max once per 6h (persisted).
    private var greetedThisStart = false
    private var speechGen = 0
    private var lastSayText = ""
    private var lastSayAt = 0L
    // Barge-in talk: while Bro speaks in an active session the
    // recognizer keeps listening for the user to cut in. Echo
    // guard + 400ms guard + RMS gate decide if it is really
    // the user; stop ends the session, stop talking only
    // interrupts speech. Interrupted answer is kept so
    // "continue" resumes from the cut sentence.
    private var bargeInListening = false
    private var bargeInSpeechGen = 0
    private var bargeInHandledGen = 0
    private var bargeInMaxRms = -10f
    private var speechAudioStartedAt = 0L
    private var currentSpeechText = ""
    private var currentSpeechSentences = listOf<String>()
    private var currentSpeechSentenceIndex = 0
    private var currentSpeechQuestion = ""
    private var interruptedAnswer = ""
    private var interruptedQuestion = ""
    private var interruptedAt = 0L
    private var brainGen = 0
    private var freeTalkTurn = 0
    private var edgeErrorShown = false
    // Recognizer-beep mute: streams WE muted (were unmuted before) and
    // must restore to their exact prior state. Streams the user already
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
    // After "no" / unclear: Bro asked "what did you mean?" —
    // the user's next phrase is the correction: learn
    // heard -> correction, then do the correction.
    private var pendingCorrectionHeard = ""
    private var pendingCorrectionAt = 0L
    // Phone control safety: send/delete/pay/install taps wait
    // for the user's spoken yes. "stop"/"no" cancels; 30s expiry.
    private var pendingConfirmLabel = ""
    private var pendingConfirmAction: (() -> Unit)? = null
    private var pendingConfirmAt = 0L
    // Multi-step phone-control flows (WhatsApp send, open-then-
    // tap): bumping the token cancels every queued step.
    private var controlFlowGen = 0
    private var lastHeardText = ""
    private var lastHeardAt = 0L
    private var lastUnderstoodText = ""
    private var prevHeardText = ""
    // Recognizer language auto-rotation (AUTO): index into
    // en-US -> en-GB -> ar-MA -> fr-FR, advanced only when a
    // session heard real speech (RMS) but matched nothing.
    private var autoLangIndex = 0
    private var lastWakeMissCaptionAt = 0L
    private var sessionMaxRms = -10f
    // Accent training: targets queued, the user repeats each,
    // recognizer output vs target is learned as a mapping.
    private var accentTrainTargets = listOf<String>()
    private var accentTrainIndex = 0
    private var accentTrainCorrect = 0
    // Free-talk human mode: "let's talk" / "free talk" enters
    // chat focus (conversation first, topic kept, human replies);
    // "command mode" leaves it. Clear commands (open/tap/timer…)
    // still work inside chat focus — routing order is unchanged.
    private var chatFocus = false
    private var fillerIndex = 0
    // Smart layer: last brain exchange (for "good/bad
    // answer" feedback) + a pending clarifying question.
    private var lastBrainQuestion = ""
    private var lastBrainAnswer = ""
    private var lastBrainAt = 0L
    private var pendingSmartClarify = ""
    private var pendingSmartClarifyAt = 0L
    // First-run introduction: "" = not running, "name" =
    // waiting for the user's name, "apps" = waiting for
    // favourite apps. Answers are consumed before routing.
    private var introStage = ""
    private var introAt = 0L
    // Dictation mode: phrases collect here until "stop
    // dictation", then the text is typed (never into a
    // password field) or copied to the clipboard.
    private var dictating = false
    private val dictationBuffer = StringBuilder()

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // Privacy: screen off auto-pauses an active
                    // session. Microphone and screen actions stay
                    // off until the user taps Resume.
                    screenOn = false
                    if (::orbView.isInitialized) orbView.micLevel = 0f
                    if (sessionState == BroSessionState.ACTIVE) {
                        pauseSession(
                            reason = "screen off", speak = false)
                    } else {
                        handler.removeCallbacks(wakeRunnable)
                        cancelWakeSession()
                        refreshListeningVisual()
                        updateSessionUi()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    wakeBackoffMs = WAKE_RESTART_MS
                    // Never auto-resume a paused session.
                    updateSessionUi()
                    refreshListeningVisual()
                    if (sessionState == BroSessionState.PAUSED) {
                        showCaption(
                            "Session paused — Mic paused · " +
                                "Screen paused. Tap the orb to resume.",
                            6000)
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    screenOn = true
                    wakeBackoffMs = WAKE_RESTART_MS
                    updateSessionUi()
                    refreshListeningVisual()
                    if (sessionState == BroSessionState.PAUSED) {
                        showCaption(
                            "Session paused — Mic paused · " +
                                "Screen paused. Tap the orb to resume.",
                            6000)
                    }
                }
                ACTION_WAKE_CHANGED -> {
                    // Hearing settings only apply inside an
                    // active session; they never start one.
                    wakeBackoffMs = WAKE_RESTART_MS
                    broWakeFailedUntil = 0L
                    bixbyModelNoticeShown = false
                    cancelWakeSession()
                    if (sessionState == BroSessionState.ACTIVE) {
                        manualListeningPaused = false
                        resumeListeningNow(showCaption = true)
                    } else {
                        handler.removeCallbacks(wakeRunnable)
                        updateSessionUi()
                        refreshListeningVisual()
                    }
                }
                Intent.ACTION_BATTERY_CHANGED,
                Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED -> {
                    maybeLowBatteryWarning()
                    if (sessionState == BroSessionState.ACTIVE) {
                        val ok = batteryGateOk()
                        if (ok != lastBatteryGateOk) {
                            lastBatteryGateOk = ok
                            if (!ok) {
                                pauseSession(
                                    reason = "battery low",
                                    speak = false)
                                showCaption(
                                    "Session paused — battery low. " +
                                        "Mic paused · Screen paused. " +
                                        "Plug in, then tap the orb.",
                                    7000)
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
        const val ACTION_COMMAND = "com.jinxxs.phonecat.COMMAND"
        const val EXTRA_COMMAND_TEXT = "command_text"
        const val ACTION_INTRO = "com.jinxxs.phonecat.INTRO"
        const val ACTION_START_SESSION =
            "com.jinxxs.phonecat.START_SESSION"
        const val ACTION_PAUSE_SESSION =
            "com.jinxxs.phonecat.PAUSE_SESSION"
        const val ACTION_RESUME_SESSION =
            "com.jinxxs.phonecat.RESUME_SESSION"
        const val ACTION_STOP_SESSION =
            "com.jinxxs.phonecat.STOP_SESSION"
        const val ACTION_APP_FOREGROUND =
            "com.jinxxs.phonecat.APP_FOREGROUND"
        const val ACTION_APP_BACKGROUND =
            "com.jinxxs.phonecat.APP_BACKGROUND"
        const val EXTRA_AUTO_START = "auto_start"
        /** True while Bro's own app/settings is on screen:
         *  the floating orb hides there (the home screen has
         *  its own bar) and only floats over other apps. */
        @Volatile var appInForeground = false
        const val EXTRA_SPEAK_TEXT = "speak_text"
        /** True while the Bro overlay service is alive. */
        @Volatile var isRunning = false
        /** Current session state. Never persisted: a service
         *  restart always comes back with the session OFF. */
        @Volatile var sessionState: BroSessionState =
            BroSessionState.OFF
        @Volatile var sessionStartedAt = 0L
        // Restart the mic 800ms after a session ends/errors. The old
        // 2.5s minimum + backoff doubling on every silent cycle (up to
        // 15s) meant "xs" usually landed in a dead gap.
        private const val WAKE_RESTART_MS = 350L // every error/no-match restarts here
        private const val WAKE_RECHECK_MS = 800L // guard re-check, never a dead loop
        private const val WATCHDOG_MS = 5000L    // screen-on listening watchdog
        private const val LOW_BATTERY_MIN_PCT = 10 // screen on: <=10% unplugged pauses
        private const val LOW_BATTERY_SCREEN_OFF_PCT = 20 // Bixby ear, screen off
        private const val SLEEP_PAUSE_MS = 5 * 60 * 1000L // spoken "sleep" only
        private const val GREETING_GAP_MS = 6 * 60 * 60 * 1000L
        private const val SAY_DEDUPE_MS = 30000L
        private const val BEEP_MUTE_MS = 1000L // recognizer beep window
        // "stop" interrupts speech, Siri-style.
        private val STOP_PHRASES = setOf(
            "stop", "stop talking", "be quiet", "quiet", "shut up",
            "stop it", "enough", "cancel that"
        )
        // Free-talk human mode switches. Normalized text: clean()
        // strips apostrophes, so "let's talk" arrives "let s talk".
        private val FREE_TALK_PHRASES = setOf(
            "let s talk", "lets talk", "let us talk", "free talk",
            "talk mode", "chat mode", "just talk", "talk to me",
            "free talk mode", "human mode"
        )
        private val COMMAND_MODE_PHRASES = setOf(
            "command mode", "commands mode", "back to commands",
            "normal mode", "stop free talk", "end free talk"
        )
        private const val FILLER_DELAY_MS = 800L // filler at 800ms: silence feels dead
        // Barge-in gates: ignore the first 400ms of Bro's own
        // audio (echo onset), require real voice level, and
        // require a command starter or at least two words.
        private const val BARGE_GUARD_MS = 400L
        private const val BARGE_RMS_COMMAND = 2.0f
        private const val BARGE_RMS_GENERAL_PARTIAL = 3.0f
        private const val BARGE_RMS_FINAL = 1.5f
        private val BARGE_COMMAND_STARTERS = setOf(
            "open", "close", "go", "scroll", "swipe", "select",
            "choose", "pick", "tap", "click", "press", "type",
            "write", "search", "email", "mail", "message", "call",
            "move", "add", "schedule", "dictate", "edit", "rewrite",
            "remind", "timer", "alarm", "camera", "messages",
            "calculator", "browser", "home", "back", "recents",
            "pause", "continue", "wait", "no", "yes", "what",
            "why", "how", "when", "where", "who", "which", "tell",
            "show", "play", "stop", "cancel", "bro", "hey"
        )
        private val CONTINUE_PHRASES = setOf(
            "continue", "continue please", "go on", "keep going",
            "finish that", "finish it", "what were you saying",
            "resume answer", "continue answer"
        )
    }

    private val hideCaptionRunnable = Runnable { hideCaption() }
    // Idle visual follows the real listening state.
    private val idleRunnable = Runnable { refreshListeningVisual() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        isRunning = true
        sessionState = BroSessionState.OFF
        sessionStartedAt = 0L
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        applyForegroundType()
        broWake = BroWakeEngine(
            this,
            onWake = { handler.post { onBroWakeHeard() } },
            onError = { why -> handler.post { onBroWakeError(why) } },
            onLevel = { level ->
                handler.post {
                    if (!destroyed && screenOn && !speaking &&
                        !listeningForCommand
                    ) {
                        orbView.micLevel = level * 0.7f
                    }
                }
            }
        )
        edgeTts = EdgeTts(this, handler)
        tts = TextToSpeech(this, this)
        showOrb()
        showSessionControls()
        Reminders.scheduleAll(this) // timers/reminders survive restarts
        screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
        lastBatteryGateOk = batteryGateOk()
        migrateStoredName()
        updateSessionUi()
        showCaption(
            "Session off — Mic off · Screen off. " +
                "Tap Start session when you are ready.",
            8000)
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
        // Watchdog only maintains an ACTIVE session. It never
        // starts listening while the session is off/paused.
        handler.postDelayed(listeningWatchdogRunnable, WATCHDOG_MS)
        refreshListeningVisual()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_SESSION -> handler.post {
                if (!destroyed) startSession()
            }
            ACTION_PAUSE_SESSION -> handler.post {
                if (!destroyed) pauseSession(speak = false)
            }
            ACTION_RESUME_SESSION -> handler.post {
                if (!destroyed) resumeSession()
            }
            ACTION_STOP_SESSION -> handler.post {
                if (!destroyed) endSession(speak = true)
            }
            ACTION_APP_FOREGROUND -> handler.post {
                appInForeground = true
                updateOverlayVisibility()
            }
            ACTION_APP_BACKGROUND -> handler.post {
                appInForeground = false
                updateOverlayVisibility()
            }
            ACTION_TEST_WAKE, ACTION_TEST_HEARING ->
                handler.post { testHearing() }
            ACTION_INTRO -> handler.post {
                if (destroyed) return@post
                if (!Prefs.sessionConsent(this)) {
                    showCaption(
                        "Start session first — review mic/screen " +
                            "consent on the start screen.",
                        8000)
                    openSettings(autoStart = true)
                } else {
                    if (sessionState != BroSessionState.ACTIVE) {
                        startSession(runIntro = true)
                    } else {
                        startIntro()
                    }
                }
            }
            ACTION_COMMAND -> {
                // Home-screen suggestion chip: start the
                // session if needed, then run the command
                // exactly as if it had been spoken.
                val command =
                    intent.getStringExtra(EXTRA_COMMAND_TEXT)
                        .orEmpty()
                if (command.isNotBlank()) handler.post {
                    if (destroyed) return@post
                    if (sessionState != BroSessionState.ACTIVE) {
                        startSession()
                    }
                    if (sessionState == BroSessionState.ACTIVE) {
                        handler.postDelayed({
                            if (!destroyed &&
                                sessionState ==
                                    BroSessionState.ACTIVE
                            ) {
                                handleUserText(command)
                            }
                        }, 700)
                    }
                }
            }
            ACTION_SPEAK -> {
                // Timer/reminder fired: say it, wake pose, no greeting.
                val text = intent.getStringExtra(EXTRA_SPEAK_TEXT).orEmpty()
                if (text.isNotBlank()) handler.post {
                    if (destroyed) return@post
                    greetedThisStart = true // never greet over a reminder
                    orbView.status = BroStatus.SPEAKING
                    say(text)
                    backToIdle(8000)
                }
            }
        }
        return START_STICKY
    }

    /**
     * Settings "Test hearing": one explicit command-listen session,
     * in every listen mode. Caption gives the user the exact words to
     * say; the result caption reports Heard: "…" and the command
     * still runs (WhatsApp should open). SpeechRecognizer owns
     * the microphone alone during the test.
     */
    private fun testHearing() {
        if (destroyed) return
        if (sessionState != BroSessionState.ACTIVE) {
            showCaption(
                "Session off — Mic off · Screen off. " +
                    "Start a session to test hearing.",
                8000)
            openSettings()
            return
        }
        greetedThisStart = true // do not greet over the test
        stopSpeaking()
        thinking = false
        manualListeningPaused = false
        wakeBackoffMs = WAKE_RESTART_MS
        wakePausedUntil = 0L
        cancelWakeSession()
        testHearingPending = true
        orbView.status = BroStatus.LISTENING
        showCaption("Say: open WhatsApp", 0)
        handler.postDelayed({
            if (!destroyed && testHearingPending) startCommandListen()
        }, 400)
    }

    override fun onDestroy() {
        destroyed = true
        isRunning = false
        sessionState = BroSessionState.OFF
        sessionStartedAt = 0L
        broWake?.shutdown()
        releaseWakeLock()
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        try { wm.removeView(orbView) } catch (_: Exception) {}
        muteBeepBriefly() // cover the recognizer end beep; restore is posted
        try { recognizer?.cancel() } catch (_: Exception) {}
        recognizer?.destroy()
        recognizer = null
        recognizerBusy = false
        if (::edgeTts.isInitialized) edgeTts.stop()
        tts?.stop(); tts?.shutdown()
        super.onDestroy()
    }

    /**
     * Foreground-service type follows the session privacy
     * state: microphone type only while a session is ACTIVE
     * and mic permission is granted; special-use only while
     * off/paused (Android 14+). Never crash over OEM quirks.
     */
    private fun applyForegroundType() {
        val notif = buildNotification()
        val micGranted = checkSelfPermission(
            Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        try {
            when {
                sessionState == BroSessionState.ACTIVE &&
                    micGranted && Build.VERSION.SDK_INT >= 34 ->
                    startForeground(
                        1, notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                sessionState == BroSessionState.ACTIVE &&
                    micGranted && Build.VERSION.SDK_INT >= 29 ->
                    startForeground(
                        1, notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                Build.VERSION.SDK_INT >= 34 ->
                    startForeground(
                        1, notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                else -> startForeground(1, notif)
            }
            return
        } catch (_: Exception) {
            // Fall through to plain foreground.
        }
        try { startForeground(1, notif) } catch (_: Exception) {}
    }

    // ---------- session state, privacy indicators, controls ----------

    /** Screen session is only on inside an active session AND
     *  when Android phone control is enabled. The accessibility
     *  service may stay enabled in Android settings, but Bro
     *  does not read or act on the screen outside a session. */
    private fun screenSessionOn(): Boolean =
        sessionState == BroSessionState.ACTIVE &&
            XsAccessibilityService.isEnabled(this)

    private fun privacyDetail(): String = when (sessionState) {
        BroSessionState.ACTIVE ->
            "Mic on · Screen " +
                if (screenSessionOn()) "on" else "off"
        BroSessionState.PAUSED -> "Mic paused · Screen paused"
        BroSessionState.OFF -> "Mic off · Screen off"
    }

    private fun sessionPrompt() {
        showCaption(
            "\u201cWhat would you like to do?\u201d", 0)
    }

    private fun scheduleSessionListenFallback() {
        handler.postDelayed({
            if (!destroyed &&
                sessionState == BroSessionState.ACTIVE &&
                !speaking && !thinking && !listeningForCommand &&
                !recognizerBusy
            ) {
                resumeListeningNow()
            }
        }, 1800)
    }

    private fun clearSessionWork() {
        commandFlow?.cancel()
        commandFlow = null
        controlFlowGen++
        brainGen++
        pendingConfirmAction = null
        pendingConfirmLabel = ""
        pendingClarifyCandidate = ""
        pendingCorrectionHeard = ""
        pendingSmartClarify = ""
        introStage = ""
        dictating = false
        dictationBuffer.clear()
        accentTrainTargets = emptyList()
        chatFocus = false
        thinking = false
        testHearingPending = false
    }

    /** Start a session. Consent and microphone permission are
     *  required; without them Bro opens the start screen and
     *  the microphone/screen session stays off. */
    private fun startSession(runIntro: Boolean = false) {
        if (destroyed) return
        if (!Prefs.sessionConsent(this)) {
            sessionState = BroSessionState.OFF
            updateSessionUi()
            showCaption(
                "Session off — Mic off · Screen off. " +
                    "Review consent on the start screen first.",
                8000)
            openSettings(autoStart = true)
            return
        }
        val micGranted = checkSelfPermission(
            Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            sessionState = BroSessionState.OFF
            updateSessionUi()
            showCaption(
                "Microphone permission is off — session not " +
                    "started. Allow microphone on the start screen.",
                8000)
            openSettings(autoStart = true)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            sessionState = BroSessionState.OFF
            updateSessionUi()
            openSettings(autoStart = true)
            return
        }
        sessionState = BroSessionState.ACTIVE
        sessionStartedAt = System.currentTimeMillis()
        manualListeningPaused = false
        wakePausedUntil = 0L
        wakeBackoffMs = WAKE_RESTART_MS
        lastBatteryGateOk = batteryGateOk()
        greetedThisStart = true
        lastHeardText = ""
        lastUnderstoodText = ""
        applyForegroundType()
        updateSessionUi()
        refreshListeningVisual()
        if (runIntro || !Prefs.introDone(this)) {
            startIntro()
        } else {
            say("Listening.")
            sessionPrompt()
            scheduleSessionListenFallback()
        }
    }

    /** Pause mic + screen actions. Resume is explicit (tap,
     *  notification or start screen) because the mic is off. */
    private fun pauseSession(
        reason: String = "",
        speak: Boolean = true
    ) {
        if (sessionState != BroSessionState.ACTIVE) {
            updateSessionUi()
            return
        }
        sessionState = BroSessionState.PAUSED
        clearSessionWork()
        handler.removeCallbacks(wakeRunnable)
        stopListening(resumeAmbient = false)
        cancelWakeSession()
        if (::orbView.isInitialized) orbView.micLevel = 0f
        applyForegroundType()
        updateSessionUi()
        refreshListeningVisual()
        val suffix = if (reason.isBlank()) "" else " ($reason)"
        showCaption(
            "Session paused$suffix — Mic paused · " +
                "Screen paused. Tap orb to resume, double-tap to stop.",
            0)
        if (speak) {
            say("Paused.")
        } else {
            stopSpeaking()
        }
    }

    private fun resumeSession() {
        if (destroyed) return
        if (sessionState == BroSessionState.OFF) {
            startSession()
            return
        }
        if (sessionState == BroSessionState.ACTIVE) {
            sessionPrompt()
            resumeListeningNow()
            return
        }
        sessionState = BroSessionState.ACTIVE
        manualListeningPaused = false
        wakePausedUntil = 0L
        wakeBackoffMs = WAKE_RESTART_MS
        lastHeardText = ""
        lastUnderstoodText = ""
        applyForegroundType()
        updateSessionUi()
        refreshListeningVisual()
        say("Listening.")
        sessionPrompt()
        scheduleSessionListenFallback()
    }

    /** Stop ends the session: mic off, screen session off,
     *  pending actions cancelled. The idle orb/bar remains so
     *  the user can start again; Stop Bro overlay in settings
     *  removes it completely. */
    private fun endSession(speak: Boolean = true) {
        val wasActive = sessionState != BroSessionState.OFF
        sessionState = BroSessionState.OFF
        sessionStartedAt = 0L
        clearSessionWork()
        interruptedAnswer = ""
        interruptedQuestion = ""
        interruptedAt = 0L
        manualListeningPaused = false
        wakePausedUntil = 0L
        handler.removeCallbacks(wakeRunnable)
        stopListening(resumeAmbient = false)
        cancelWakeSession()
        if (::orbView.isInitialized) {
            orbView.micLevel = 0f
            orbView.speechLevel = 0f
        }
        applyForegroundType()
        updateSessionUi()
        refreshListeningVisual()
        showCaption(
            "Session ended — Mic off · Screen off. " +
                "Open Bro and tap Start session.",
            9000)
        if (speak && wasActive) {
            say("Session ended.")
        } else if (!speak) {
            stopSpeaking()
        }
    }

    private fun updateSessionUi() {
        if (::orbView.isInitialized) {
            orbView.detail = privacyDetail()
        }
        updateOverlayVisibility()
        updateNotification()
    }

    private fun updateNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(1, buildNotification())
        } catch (_: Exception) {
            // Notification refresh must never break the session.
        }
    }

    private fun sessionPendingIntent(
        action: String,
        requestCode: Int
    ): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, OverlayService::class.java)
                .setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )

    // ---------- notification (session state + controls) ----------
    private fun buildNotification(): Notification {
        val channelId = "bro_overlay"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                channelId, "Bro session",
                NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )
        val title = when (sessionState) {
            BroSessionState.ACTIVE -> "Bro — session on"
            BroSessionState.PAUSED -> "Bro — session paused"
            BroSessionState.OFF -> "Bro — session off"
        }
        val text = when (sessionState) {
            BroSessionState.ACTIVE ->
                "Listening — What would you like to do? " +
                    privacyDetail() + "."
            BroSessionState.PAUSED ->
                privacyDetail() + ". Tap orb to resume."
            BroSessionState.OFF ->
                privacyDetail() + ". Tap Start session."
        }
        val builder = Notification.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.bro_orb)
            .setContentIntent(open)
            .setOngoing(true)
        when (sessionState) {
            BroSessionState.ACTIVE -> {
                builder.addAction(
                    Notification.Action.Builder(
                        null, "Pause",
                        sessionPendingIntent(ACTION_PAUSE_SESSION, 11)
                    ).build())
                builder.addAction(
                    Notification.Action.Builder(
                        null, "Stop session",
                        sessionPendingIntent(ACTION_STOP_SESSION, 12)
                    ).build())
            }
            BroSessionState.PAUSED -> {
                builder.addAction(
                    Notification.Action.Builder(
                        null, "Resume",
                        sessionPendingIntent(ACTION_RESUME_SESSION, 13)
                    ).build())
                builder.addAction(
                    Notification.Action.Builder(
                        null, "Stop session",
                        sessionPendingIntent(ACTION_STOP_SESSION, 12)
                    ).build())
            }
            BroSessionState.OFF -> {
                builder.addAction(
                    Notification.Action.Builder(
                        null, "Start session",
                        sessionPendingIntent(ACTION_START_SESSION, 10)
                    ).build())
            }
        }
        return builder.build()
    }

    /** Session controls live on the orb itself
     *  (tap = pause/resume, double-tap = stop,
     *  long-press = settings). No second window. */
    private fun showSessionControls() {
        updateSessionUi()
    }

    // ---------- overlay circular orb (only UI outside app) ----------
    /** Small round orb (76dp touch window, orb drawn inside),
     *  draggable anywhere, snaps to the nearest screen edge
     *  and remembers its place. Tap = pause/resume,
     *  double-tap = stop session, long-press = settings.
     *  No bar, text or buttons outside the app. */
    private fun showOrb() {
        orbView = BroFloatingOrbView(this).apply {
            visibility = View.GONE
        }
        val d = resources.displayMetrics.density
        val metrics = resources.displayMetrics
        val size = (64 * d).toInt()
        val margin = (8 * d).toInt()
        val maxX = (metrics.widthPixels - size).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - size).coerceAtLeast(0)
        val savedX = Prefs.orbX(this)
        val savedY = Prefs.orbY(this)
        orbParams = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // FLAG_HARDWARE_ACCELERATED: overlay windows from
            // a Service are software-rendered without it —
            // the orb's gradients rasterised on CPU every
            // frame (jank on the S9). With it the small
            // transparent orb draws on GPU.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams
                    .FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (savedX >= 0) savedX.coerceIn(0, maxX)
                else (maxX - margin).coerceAtLeast(0)
            // Never parked over the top bar / create button:
            // a saved top position (video) resets to lower
            // right; dragging also stops below the top strip.
            y = if (savedY >= metrics.heightPixels * 0.14f) {
                savedY.coerceIn(0, maxY)
            } else {
                (metrics.heightPixels * 0.72f).toInt()
                    .coerceIn(0, maxY)
            }
        }
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        var lastTapAt = 0L
        val slop = 10f * d
        val longPressRunnable = Runnable {
            longPressed = true
            openSettings()
        }
        val singleTapRunnable = Runnable { onTap() }
        orbView.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = e.rawX
                    downRawY = e.rawY
                    startX = orbParams.x
                    startY = orbParams.y
                    dragging = false
                    longPressed = false
                    handler.postDelayed(longPressRunnable, 550)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX
                    val dy = e.rawY - downRawY
                    if (!dragging &&
                        (abs(dx) > slop || abs(dy) > slop)
                    ) {
                        dragging = true
                        handler.removeCallbacks(longPressRunnable)
                        handler.removeCallbacks(singleTapRunnable)
                    }
                    if (dragging) {
                        orbParams.x = (startX + dx.toInt())
                            .coerceIn(0, maxX)
                        orbParams.y = (startY + dy.toInt())
                            .coerceIn(
                                (72 * d).toInt()
                                    .coerceAtMost(maxY), maxY)
                        try {
                            wm.updateViewLayout(orbView, orbParams)
                        } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPressRunnable)
                    when {
                        longPressed -> { /* settings already open */ }
                        dragging -> snapOrbToEdge(maxX, margin)
                        else -> {
                            val now = SystemClock.uptimeMillis()
                            if (now - lastTapAt < 350) {
                                // Double-tap: stop the session.
                                lastTapAt = 0L
                                handler.removeCallbacks(
                                    singleTapRunnable)
                                endSession(speak = true)
                            } else {
                                lastTapAt = now
                                handler.postDelayed(
                                    singleTapRunnable, 320)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    if (dragging) snapOrbToEdge(maxX, margin)
                    true
                }
                else -> false
            }
        }
        wm.addView(orbView, orbParams)
        updateSessionUi()
        updateOverlayVisibility()
    }

    /** After a drag, glide the orb to the nearest left/right
     *  edge so it sits out of the way, and save the place. */
    private fun snapOrbToEdge(maxX: Int, margin: Int) {
        if (!::orbView.isInitialized) return
        val targetX = if (orbParams.x + orbParams.width / 2 <
            (maxX + orbParams.width) / 2
        ) margin else (maxX - margin).coerceAtLeast(0)
        val fromX = orbParams.x
        if (fromX == targetX) {
            Prefs.setOrbPos(this, orbParams.x, orbParams.y)
            return
        }
        val startAt = SystemClock.uptimeMillis()
        val step = object : Runnable {
            override fun run() {
                if (destroyed) return
                val t = ((SystemClock.uptimeMillis() - startAt) /
                    180f).coerceIn(0f, 1f)
                orbParams.x =
                    (fromX + (targetX - fromX) * t).toInt()
                try {
                    wm.updateViewLayout(orbView, orbParams)
                } catch (_: Exception) {}
                if (t < 1f) {
                    handler.postDelayed(this, 16)
                } else {
                    Prefs.setOrbPos(
                        this@OverlayService,
                        orbParams.x, orbParams.y)
                }
            }
        }
        handler.post(step)
    }

    /**
     * Tap behaviour follows the session:
     *  - session off: start session (consent screen if needed)
     *  - session active: pause mic + screen actions
     *  - session paused: resume listening
     * Double-tap ends the session; long-press opens settings.
     */
    private fun onTap() {
        when (sessionState) {
            BroSessionState.OFF -> startSession()
            BroSessionState.ACTIVE -> pauseSession(speak = false)
            BroSessionState.PAUSED -> resumeSession()
        }
    }

    private fun openSettings(autoStart: Boolean = false) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_AUTO_START, autoStart)
        )
    }

    /** Floating orb rules: only while a session is on
     *  (active/paused), only over OTHER apps, only with
     *  the screen on — never idle, never doubled over
     *  Bro's own home/settings, never animating screen-off
     *  (screen off also pauses the session). */
    private fun updateOverlayVisibility() {
        if (!::orbView.isInitialized) return
        orbView.visibility =
            if (sessionState != BroSessionState.OFF &&
                !appInForeground && screenOn
            ) View.VISIBLE else View.GONE
    }

    private fun backToIdle(delayMs: Long) {
        handler.removeCallbacks(idleRunnable)
        handler.postDelayed(idleRunnable, delayMs)
    }

    // ---------- heard/understood text (not drawn outside) ----------
    /** Outside the app only the orb shows; this text feeds
     *  the orb's accessibility description and nothing else.
     *  The home screen bar still shows it inside the app. */
    private fun showCaption(text: String, hideAfterMs: Long = 6000) {
        if (!::orbView.isInitialized) return
        orbView.transcript = text.replace("\n", " ")
        captionHideRunnable?.let {
            handler.removeCallbacks(it)
        }
        captionHideRunnable = null
        if (hideAfterMs > 0) {
            val runnable = Runnable { hideCaption() }
            captionHideRunnable = runnable
            handler.postDelayed(runnable, hideAfterMs)
        }
    }

    private fun hideCaption() {
        if (!::orbView.isInitialized) return
        orbView.transcript = when (sessionState) {
            BroSessionState.ACTIVE ->
                "\u201cWhat would you like to do?\u201d"
            BroSessionState.PAUSED ->
                "Paused — tap to resume"
            BroSessionState.OFF ->
                "Tap to start a session"
        }
    }

    // ---------- greeting + first-run introduction ----------
    /** Existing installs: if learned memory already holds a
     *  name ("<name>'s name is X" / "Call him X"), keep it —
     *  the introduction then never asks again. Key and all
     *  memory are preserved across the core-only update. */
    private fun migrateStoredName() {
        if (Prefs.userName(this).isNotBlank()) return
        for (entry in LearnedMemory.entries(this)) {
            val text = entry.text.trim()
            val name = Regex(
                "(?i)^.+?'s name is (.+)$").find(text)
                ?.groupValues?.get(1)?.trim()
                ?: Regex("(?i)^call (?:him|her|them) (.+)$")
                    .find(text)?.groupValues?.get(1)?.trim()
            if (!name.isNullOrBlank() && name.length <= 40) {
                Prefs.setUserName(this, name)
                return
            }
        }
    }

    /** No name suffix on ordinary replies: video showed the
     *  name in nearly every line (overtalk). The preferred
     *  name (Rais) is used only where it belongs: greeting,
     *  bare-wake "Yes, Rais?", intro and reminders. */
    private fun nameSuffix(): String = ""
    private fun greetingName(): String {
        val name = Prefs.userName(this)
        return if (name.isBlank()) "" else ", $name"
    }

    /** Instant acknowledgement for actions that take a beat. */
    private fun onIt() {
        // Instant ack is visual only: spoken "On it" queued
        // Edge TTS network work ahead of the real result.
        showCaption("On it…", 4000)
        orbView.status = BroStatus.THINKING
    }

    private fun greet() {
        if (greetedThisStart) return
        greetedThisStart = true
        if (!Prefs.introDone(this)) {
            handler.postDelayed({
                if (!destroyed) startIntro()
            }, 900)
            return
        }
        val now = System.currentTimeMillis()
        if (now - Prefs.lastGreetingAt(this) < GREETING_GAP_MS) return
        Prefs.setLastGreetingAt(this, now)
        val favourites = Prefs.favouriteApps(this)
        val msg = "Welcome back${greetingName()}. " +
            if (favourites.isNotEmpty()) {
                "Say open ${favourites.first()}, or tell me " +
                    "what you need."
            } else {
                "What do you need?"
            }
        handler.postDelayed({
            if (destroyed) return@postDelayed
            say(msg)
            backToIdle(7000)
        }, 800)
    }

    /** First run: introduce Bro, learn the user's name and
     *  favourite apps (matched against installed launcher
     *  apps), then hand over to normal commands. Skippable. */
    private fun startIntro() {
        introStage = "name"
        introAt = SystemClock.elapsedRealtime()
        val known = Prefs.userName(this)
        val intro = if (known.isNotBlank()) {
            "Hi $known, I am Bro, your voice assistant. " +
                "I can open and close apps, draft emails " +
                "without sending them, add or move calendar " +
                "events, search YouTube, take dictation, edit " +
                "text, set timers and reminders, and answer " +
                "questions. Which apps do you use most? Name " +
                "a few, or say skip."
        } else {
            "Hi, I am Bro, your voice assistant. I can open " +
                "and close apps, draft emails without sending " +
                "them, add or move calendar events, search " +
                "YouTube, take dictation, edit text, set " +
                "timers and reminders, and answer questions. " +
                "First, what is your name? Or say skip."
        }
        if (known.isNotBlank()) introStage = "apps"
        say(intro)
        showCaption(
            "Bro — " + if (known.isNotBlank()) {
                "which apps do you use most?"
            } else {
                "what is your name? (or say skip)"
            }, 12000)
        handler.postDelayed({
            if (!destroyed && introStage.isNotEmpty()) {
                startCommandListen()
            }
        }, 6000)
    }

    /** Consume an introduction answer. True when handled. */
    private fun handleIntroAnswer(heard: String): Boolean {
        if (introStage.isEmpty()) return false
        if (SystemClock.elapsedRealtime() - introAt > 180_000) {
            introStage = ""
            return false
        }
        val clean = Comprehension.clean(heard)
        if (introStage == "name") {
            if (clean in setOf("skip", "later", "not now", "no")) {
                introStage = "apps"
                introAt = SystemClock.elapsedRealtime()
                say("No problem. Which apps do you use most? " +
                    "Name a few, or say skip.")
                showCaption(
                    "Bro — which apps do you use most?", 10000)
                handler.postDelayed({
                    if (!destroyed && introStage == "apps") {
                        startCommandListen()
                    }
                }, 3500)
                return true
            }
            val name = CoreCommands.parseUserName(heard)
                ?.let { Prefs.normalizeUserName(it) }
            if (name == null) {
                say("Sorry, I did not catch your name. " +
                    "Say it again, or say skip.")
                handler.postDelayed({
                    if (!destroyed && introStage == "name") {
                        startCommandListen()
                    }
                }, 3000)
                return true
            }
            Prefs.setUserName(this, name)
            if (Prefs.learningOn(this)) {
                LearnedMemory.add(
                    this, "fact", "The user's name is $name")
            }
            introStage = "apps"
            introAt = SystemClock.elapsedRealtime()
            say("Nice to meet you, $name. Which apps do you " +
                "use most? Name a few, or say skip.")
            showCaption(
                "Bro — which apps do you use most?", 10000)
            handler.postDelayed({
                if (!destroyed && introStage == "apps") {
                    startCommandListen()
                }
            }, 4000)
            return true
        }
        // introStage == "apps"
        introStage = ""
        Prefs.setIntroDone(this, true)
        Prefs.setLastGreetingAt(this, System.currentTimeMillis())
        if (clean in setOf("skip", "later", "not now", "no", "none")) {
            say("All set${nameSuffix()}. Try: Bro, open " +
                "YouTube. Or just tell me what you need.")
            backToIdle(8000)
            return true
        }
        val installed = CoreCommands.launcherApps(this)
        val favourites = CoreCommands.matchFavourites(
            heard, installed)
        if (favourites.isNotEmpty()) {
            Prefs.setFavouriteApps(this, favourites)
            if (Prefs.learningOn(this)) {
                favourites.forEach {
                    LearnedMemory.recordAppUse(this, it)
                }
            }
            say("Saved${nameSuffix()}: " +
                favourites.joinToString(", ") +
                ". Say open " + favourites.first() +
                " whenever you like, or tell me what you need.")
            showCaption(
                "Favourite apps: " +
                    favourites.joinToString(", "), 9000)
        } else {
            say("All set${nameSuffix()}. Tell me what you need.")
        }
        backToIdle(9000)
        return true
    }

    /** Low-battery voice warning, once per bucket per day. */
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
        say(
            "Battery is $pct percent${nameSuffix()}. Plug me " +
                "in soon — listening only pauses at 10 percent " +
                "or less."
        )
        backToIdle(8000)
    }

    /**
     * Opening another app does NOT pause listening. the user's rule:
     * while the screen is on he keeps listening; only screen-off,
     * tap-stop, spoken "sleep", and his own speaking stop the mic.
     * The "Opening …" speech blocks the loop while it plays, and
     * onVoiceDone + the watchdog restart it right after.
     */
    private fun markAppOpened() {
        if (!speaking && !thinking) scheduleWake(WAKE_RESTART_MS)
    }

    /**
     * Command ID for verified open/scroll flows. Every new
     * user command increments it (handleUserText), so stale
     * polls, timers and gesture callbacks from a previous
     * command can neither speak nor swipe. Saying the same
     * command twice quickly cancels the first run — one
     * final line, no stale swipe.
     */
    private var commandGen = 0

    // Claude CommandFlow for open/scroll (2026-12-25).
    // Recreated per command so it never holds a stale
    // accessibility service; cancelled by any new command
    // or session end.
    private var commandFlow: CommandFlow? = null

    /** Orb pass-through (Claude snippet, adapted names):
     *  while a swipe runs the orb window must not eat the
     *  gesture. Restored on flow finish/cancel. */
    private fun setOrbPassThrough(on: Boolean) {
        if (!::orbView.isInitialized ||
            !::orbParams.isInitialized || !::wm.isInitialized
        ) return
        val lp = orbParams
        lp.flags = if (on) {
            lp.flags or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            lp.flags and
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        try {
            wm.updateViewLayout(orbView, lp)
        } catch (_: Exception) {}
    }

    /** Local-only flow log for on-phone diagnosis. Counts,
     *  hashes and verdicts only — never screen labels,
     *  never personal data, never sent anywhere. */
    private fun flowLog(gen: Int, event: String) {
        Log.d(
            "BroFlow",
            "cmd=$gen t=${SystemClock.elapsedRealtime()} $event"
        )
    }

    /**
     * Open an app and VERIFY it reached the foreground with
     * real content before saying so (video bug: "done,
     * Instagram open" while home was showing; a splash
     * screen is not ready either). Retries the launch once
     * if the package never reaches the front, else says
     * plainly what happened. [then] runs only after
     * verification, and only while this command is still
     * the current one (commandGen).
     */
    private fun openAppVerified(
        appName: String,
        then: ((String) -> Unit)? = null
    ) {
        val gen = commandGen
        val resolved = AppCommands.packageForApp(this, appName)
        // Single resolve + launch (was resolve, then openApp
        // resolved again). Special intents keep openApp path.
        val opened = if (resolved != null &&
            AppCommands.normalizeAppName(appName) !in setOf(
                "camera", "settings", "browser", "internet",
                "messages", "message")
        ) AppCommands.launchResolved(this, resolved.first, resolved.second)
          ?: AppCommands.openApp(this, appName)
        else AppCommands.openApp(this, appName)
        if (opened == null) {
            if (!suggestClosestApp(appName)) {
                say("I could not find " +
                    AppCommands.normalizeAppName(appName) +
                    " installed.")
                showCaption(
                    "\u201c$lastHeardText\u201d \u2192 " +
                        "app not found", 6000)
                backToIdle(5000)
            }
            return
        }
        markAppOpened()
        if (Prefs.learningOn(this)) {
            LearnedMemory.recordAppUse(this, opened)
        }
        captionAction("Opening $opened\u2026")
        val pkg = resolved?.first
        val control = XsAccessibilityService.instance
        flowLog(gen, "open start pkg=$pkg routeMs=${SystemClock.elapsedRealtime()-lastHeardAt}")
        if (pkg == null || control == null) {
            // Cannot verify (no phone control): say opening,
            // never "done".
            say("Opening $opened.")
            recordHistory(lastCommandText, "Opening $opened.")
            if (then != null) {
                handler.postDelayed({
                    if (!destroyed && gen == commandGen) {
                        then(opened)
                    }
                }, 1800)
            } else backToIdle(5000)
            return
        }
        var attempts = 0
        var retried = false
        var loggedSplash = false
        lateinit var poll: Runnable
        poll = Runnable {
            if (destroyed || gen != commandGen) {
                flowLog(gen, "open poll stale, dropped")
                return@Runnable
            }
            val svc = XsAccessibilityService.instance
            val fg = svc?.foregroundPackage()
            val ready = fg == pkg && svc?.isAppReady(pkg) == true
            if (ready) {
                flowLog(
                    gen,
                    "open verified attempts=$attempts")
                if (then == null) say("Opening $opened.")
                showCaption(
                    "\u201c$lastHeardText\u201d \u2192 " +
                        "$opened open \u2713", 6000)
                recordHistory(
                    lastCommandText, "$opened opened (verified).")
                if (then != null) {
                    handler.postDelayed({
                        if (!destroyed && gen == commandGen) {
                            then(opened)
                        }
                    }, 200)
                } else backToIdle(5000)
                return@Runnable
            }
            if (fg == pkg && !loggedSplash) {
                // Foreground but splash/sparse: keep waiting,
                // do not relaunch, do not swipe yet.
                loggedSplash = true
                flowLog(gen, "open foreground, not ready yet")
            }
            attempts++
            if (attempts == 14 && !retried && fg != pkg) {
                retried = true
                flowLog(gen, "open relaunch once")
                AppCommands.openApp(this, appName)
            }
            // ~12s cap: cold opens on the S9 can be slow,
            // but a command must not hang forever.
            if (attempts >= 80) {
                if (fg == pkg) {
                    flowLog(gen, "open timeout, still loading")
                    say("$opened is open, but still loading.")
                    captionAction("$opened still loading")
                    recordHistory(
                        lastCommandText,
                        "$opened open, not ready.")
                } else {
                    flowLog(gen, "open timeout, never front")
                    say("$opened did not open. Say it again.")
                    captionAction("$opened did not open \u2717")
                    recordHistory(
                        lastCommandText,
                        "$opened failed to open.")
                }
                backToIdle(6000)
                return@Runnable
            }
            handler.postDelayed(poll, 150)
        }
        handler.postDelayed(poll, 120)
    }

    /**
     * Real swipe + three-state verdict before saying
     * "scrolled" (video bug: claimed scroll, same post).
     * MOVED earns the done line. NOT_MOVED gets exactly one
     * stronger re-swipe, then "The screen didn't move."
     * UNKNOWN (sparse tree / mixed evidence) is never
     * re-swiped — that could skip a Reel — and says
     * "I swiped, but can't confirm."
     * Orb hides during the swipe so it cannot eat the
     * gesture. The active window/package is re-checked
     * immediately before every swipe, so pressing Home
     * during loading means no swipe on the home screen.
     */
    private fun scrollVerified(
        down: Boolean, horizontal: Boolean,
        doneLabel: String, announce: Boolean = true,
        expectedPkg: String? = null
    ) {
        val control = XsAccessibilityService.instance
        if (control == null) {
            say("Phone control is off. I cannot scroll.")
            backToIdle(5000)
            return
        }
        val gen = commandGen
        val startPkg = expectedPkg
            ?: control.foregroundPackage()
        flowLog(gen, "scroll start pkg=$startPkg")
        fun finish(line: String, moved: Boolean) {
            updateOverlayVisibility()
            captionAction(line)
            if (moved) {
                if (announce) say(line)
            } else {
                say(line)
            }
            recordHistory(lastCommandText, line)
            flowLog(gen, "scroll finish moved=$moved")
            backToIdle(5000)
        }
        fun attempt(strong: Boolean, isRetry: Boolean, stage: Int = 0) {
            if (destroyed || gen != commandGen) {
                flowLog(gen, "scroll attempt stale, dropped")
                updateOverlayVisibility()
                return
            }
            val svc = XsAccessibilityService.instance
            if (svc == null) {
                finish("Phone control is off. I cannot scroll.",
                    false)
                return
            }
            // Re-check the live window right before swiping:
            // wrong package (Home pressed, app closed) means
            // no swipe at all.
            val rootOk = if (expectedPkg != null) {
                svc.activeAppRoot(expectedPkg) != null
            } else {
                startPkg == null ||
                    svc.foregroundPackage() == startPkg
            }
            if (!rootOk) {
                flowLog(gen, "scroll aborted, wrong window")
                finish(
                    "That app is not in front. " +
                        "I did not scroll.", false)
                return
            }
            val before = svc.screenFingerprint()
            flowLog(
                gen,
                "scroll swipe strong=$strong retry=$isRetry " +
                    "before labels=${before.labelled} " +
                    "hash=${before.hash}")
            if (::orbView.isInitialized) {
                orbView.visibility = View.GONE
            }
            if (stage == 1 && !horizontal) {
                // .13: deterministic node-scroll fallback
                // (Instagram feed) before stronger gesture.
                val nodeOk = svc.scrollNode(down)
                flowLog(gen, "scroll node ok=$nodeOk")
                handler.postDelayed({
                    if (destroyed || gen != commandGen) {
                        updateOverlayVisibility(); return@postDelayed
                    }
                    val after = XsAccessibilityService.instance
                        ?.screenFingerprint()
                    val verdict = if (after == null)
                        XsAccessibilityService.ScrollVerdict.UNKNOWN
                    else XsAccessibilityService.instance
                        ?.scrollVerdict(before, after)
                        ?: XsAccessibilityService.ScrollVerdict.UNKNOWN
                    flowLog(gen, "scroll node verdict=$verdict")
                    if (verdict == XsAccessibilityService
                            .ScrollVerdict.MOVED) {
                        finish(doneLabel, true)
                    } else attempt(true, true, 2)
                }, 700)
                return
            }
            svc.scrollAsync(down, horizontal, strong) { ok ->
                handler.postDelayed({
                    if (destroyed || gen != commandGen) {
                        flowLog(
                            gen,
                            "scroll callback stale, dropped")
                        updateOverlayVisibility()
                        return@postDelayed
                    }
                    if (!ok) {
                        // Gesture rejected/cancelled by Android.
                        flowLog(gen, "scroll gesture rejected")
                        if (!isRetry) attempt(true, true)
                        else finish("I couldn't swipe.", false)
                        return@postDelayed
                    }
                    val after = XsAccessibilityService.instance
                        ?.screenFingerprint()
                    if (after == null) {
                        finish(
                            "I swiped, but can't confirm.",
                            false)
                        return@postDelayed
                    }
                    val verdict = XsAccessibilityService
                        .instance?.scrollVerdict(before, after)
                        ?: XsAccessibilityService
                            .ScrollVerdict.UNKNOWN
                    flowLog(
                        gen,
                        "scroll verdict=$verdict " +
                            "after labels=${after.labelled} " +
                            "hash=${after.hash}")
                    when (verdict) {
                        XsAccessibilityService
                            .ScrollVerdict.MOVED ->
                            finish(doneLabel, true)
                        XsAccessibilityService
                            .ScrollVerdict.NOT_MOVED ->
                            if (!isRetry) {
                                attempt(false, true, 1)
                            } else {
                                finish(
                                    "The screen didn't move.",
                                    false)
                            }
                        XsAccessibilityService
                            .ScrollVerdict.UNKNOWN ->
                            if (!isRetry && !horizontal) {
                                attempt(false, true, 1)
                            } else finish(
                                "I swiped, but can't confirm.",
                                false)
                    }
                }, 900)
            }
        }
        attempt(false, false)
    }

    /**
     * App did not open: suggest the closest installed app
     * ("open instgram" -> "did you mean Instagram? Say yes
     * or no") via the pending-clarify flow, so "yes" opens
     * it and learns the mishearing. False = nothing close.
     */
    private fun suggestClosestApp(appName: String): Boolean {
        val suggestion = AppCommands.closestInstalledApp(
            this, appName,
            LearnedMemory.favouriteApps(this).map { it.first }
        ) ?: return false
        pendingClarifyHeard = lastHeardText
        pendingClarifyCandidate =
            "open " + suggestion.lowercase(Locale.US)
        pendingClarifyAt = SystemClock.elapsedRealtime()
        say("I heard \"$lastHeardText\" — did you mean " +
            "open $suggestion? Say yes or no.")
        showCaption(
            "\u201c$lastHeardText\u201d \u2192 did you mean " +
                "$suggestion? Yes / no", 10000)
        handler.postDelayed({
            if (pendingClarifyCandidate.isNotEmpty() && !destroyed) {
                startCommandListen()
            }
        }, 2400)
        return true
    }

    private fun handleUserText(raw: String, heardOriginal: String = raw) {
        // New command cancels any verified open/scroll flow
        // still running from the previous command: its polls,
        // timers and gesture callbacks become stale and can
        // neither speak nor swipe (command ID guard).
        commandGen++
        commandFlow?.cancel()
        commandFlow = null
        // Comprehension: mishearing dictionary first, so he acts
        // on what the user meant, not recognizer noise.
        var text = Comprehension.normalize(this, raw)
        var lower = text
        if (lastHeardText.isNotBlank() &&
            lastHeardText != heardOriginal.trim()
        ) prevHeardText = lastHeardText
        lastHeardText = heardOriginal.trim()
        lastHeardAt = SystemClock.elapsedRealtime()
        lastUnderstoodText = text
        // Passive accent learning: a fuzzy/dictionary fix that
        // landed on a real command reinforces heard -> meant,
        // stronger every repeat. Secrets never stored.
        if (Prefs.learningOn(this) &&
            Comprehension.clean(heardOriginal) != text &&
            Comprehension.classify(text, lastTopic) !in setOf(
                Comprehension.Intent.CHAT,
                Comprehension.Intent.QUESTION,
                Comprehension.Intent.COMMAND_UNKNOWN
            )
        ) {
            Comprehension.learnCorrection(this, heardOriginal, text)
        }
        // Caption always shows Heard: "…" (and what he understood
        // when the dictionary changed it) before acting.
        showCaption(
            if (Comprehension.clean(heardOriginal) == text) {
                "Heard: “${heardOriginal.trim()}”"
            } else {
                "Heard: “${heardOriginal.trim()}” → understood: “$text”"
            }, 5000)
        // Repeat back the understood command briefly whenever
        // hearing had to be corrected, so a misunderstanding
        // is caught before/without a wrong claim. Clear
        // commands echo in their short result instead.
        val reflexFast = AppCommands.parseOpenCommand(text) != null ||
            PhoneControl.parse(text) != null
        if (!reflexFast &&
            Comprehension.clean(heardOriginal) != text &&
            Comprehension.classify(text, lastTopic) !in setOf(
                Comprehension.Intent.CHAT,
                Comprehension.Intent.QUESTION,
                Comprehension.Intent.GREETING)
        ) {
            say("Understood: $text.")
        }

        // Preferred name by voice, any time: "call me Rais" /
        // "my name is Rais" (recognizer may hear Rice — Prefs
        // normalizes it to Rais, rah-EES when spoken).
        if (lower.startsWith("call me ") ||
            lower.startsWith("my name is ")) {
            val parsed = CoreCommands.parseUserName(text)
                ?.let { Prefs.normalizeUserName(it) }
            if (!parsed.isNullOrBlank()) {
                Prefs.setUserName(this, parsed)
                if (Prefs.learningOn(this)) {
                    LearnedMemory.add(this, "preference",
                        "Call them $parsed")
                }
                say("Okay, $parsed. I will call you $parsed.")
                showCaption("Preferred name: $parsed", 5000)
                sessionPrompt()
                return
            }
        }

        // Session controls by voice. Exact "stop" ends the
        // session (mic + screen off). "Stop talking/quiet" only
        // interrupts speech and keeps the session listening.
        if (lower in setOf(
                "stop", "stop session", "end session",
                "stop the session", "end the session"
            )
        ) {
            endSession(speak = true)
            return
        }
        if (lower in setOf(
                "pause", "pause session", "pause the session",
                "sleep", "go to sleep"
            )
        ) {
            pauseSession(speak = true)
            return
        }
        if (lower in setOf(
                "resume", "resume session", "start session",
                "continue session"
            )
        ) {
            if (sessionState == BroSessionState.ACTIVE) {
                say("Listening.")
                sessionPrompt()
                scheduleWake(WAKE_RESTART_MS)
            } else {
                resumeSession()
            }
            return
        }
        if (lower in STOP_PHRASES) {
            controlFlowGen++
            pendingConfirmAction = null
            pendingConfirmLabel = ""
            introStage = ""
            dictating = false
            dictationBuffer.clear()
            stopSpeaking()
            if (sessionState == BroSessionState.ACTIVE) {
                sessionPrompt()
                scheduleWake(WAKE_RESTART_MS)
            } else {
                showCaption(
                    "Stopped. " + privacyDetail() + ".", 3000)
                refreshListeningVisual()
            }
            return
        }

        if (lower in CONTINUE_PHRASES) {
            val fresh = interruptedAnswer.isNotBlank() &&
                System.currentTimeMillis() - interruptedAt < 10 * 60 * 1000L
            if (!fresh) {
                interruptedAnswer = ""
                interruptedQuestion = ""
                say("Nothing to continue. What would you like to do?")
                sessionPrompt()
                scheduleSessionListenFallback()
                return
            }
            val resume = interruptedAnswer
            interruptedAnswer = ""
            interruptedQuestion = ""
            interruptedAt = 0L
            recordHistory(text, "Continuing: $resume")
            showCaption("Heard: “$text” — continuing.", 6000)
            // Force: the resumed text may equal the cut speech
            // inside the 30s dedupe window.
            say(resume, force = true)
            return
        }

        // Skydive-style bare navigation: "camera", "messages",
        // "calculator", "browser", "show messages", plus
        // browser search. Home/scroll/select are PhoneControl.
        val bareApp = when (lower) {
            "camera", "open camera", "show camera" -> "camera"
            "messages", "message", "open messages",
            "show messages" -> "messages"
            "calculator", "open calculator",
            "show calculator" -> "calculator"
            "browser", "open browser", "show browser",
            "internet", "open internet" -> "browser"
            // Bare app name in a session opens it; "signal" is
            // the recognizer's Instagram (real Signal wins in
            // AppCommands when installed).
            "instagram", "insta", "insta gram" -> "instagram"
            "signal" -> "signal"
            else -> null
        }
        if (bareApp != null &&
            sessionState == BroSessionState.ACTIVE
        ) {
            lastCommandText = text
            openAppVerified(bareApp)
            return
        }
        Regex(
            "^(?:open browser and search|search browser for|" +
                "browser search) (.+)$"
        ).find(lower)?.let { m ->
            lastCommandText = text
            markAppOpened()
            say(AppCommands.webSearch(
                this, m.groupValues[1].trim()))
            backToIdle(5000)
            return
        }

        // General correction: "no I said X" / "I meant X" for
        // ANY command (not only open-app) — learn that the
        // previous heard phrase meant X, then do X.
        Regex("""^(?:no[, ]+)?i (?:said|meant|mean) (.+)$""")
            .find(lower)?.let { m ->
                val corrected = m.groupValues[1].trim()
                val wasHeard = prevHeardText.ifBlank { lastCommandText }
                if (corrected.isNotBlank() &&
                    Prefs.learningOn(this) && wasHeard.isNotBlank()
                ) {
                    Comprehension.learnCorrection(
                        this, wasHeard, corrected)
                    showCaption(
                        "Learned: “$wasHeard” = “$corrected”", 5000)
                }
                handleUserText(corrected, heardOriginal)
                return
            }

        // ---- recognizer language + accent learning ----
        val langMatch = Regex(
            "^listen in (arabic|french|english|auto)$"
        ).find(lower)
        if (langMatch != null) {
            val lang = when (langMatch.groupValues[1]) {
                "arabic" -> Prefs.ListenLanguage.ARABIC
                "french" -> Prefs.ListenLanguage.FRENCH
                "auto" -> Prefs.ListenLanguage.AUTO
                else -> Prefs.ListenLanguage.EN_US
            }
            Prefs.setListenLanguage(this, lang)
            autoLangIndex = 0
            say("Okay${nameSuffix()}. Listening in ${lang.label} now.")
            showCaption(
                "Heard: “$lastHeardText” → understood: “$text”\n" +
                    "Listening language: ${lang.label}", 7000)
            backToIdle(7000)
            return
        }
        if (lower in setOf(
                "train my accent", "accent training",
                "train accent", "learn my accent"
            )
        ) {
            startAccentTraining()
            return
        }
        if (lower in setOf(
                "accent progress", "my accent progress",
                "how is my accent"
            )
        ) {
            val (count, sessions, best, last) =
                Comprehension.accentStats(this)
            val msg = if (count == 0 && sessions == 0) {
                "No accent training yet${nameSuffix()}. Say train my " +
                    "accent and repeat 10 commands after me."
            } else {
                "Accent memory: $count learned phrases. " +
                    "Training sessions: $sessions. " +
                    "Best score $best percent, last score " +
                    "$last percent. I keep learning every " +
                    "correction you give me."
            }
            say(msg)
            captionAction("Accent: $count phrases, best $best%.")
            backToIdle(9000)
            return
        }
        // "no i said X": learn previous heard -> X, then do X.
        val saidMatch = Regex(
            "^(?:no )?(?:i said|i meant) (.+)$"
        ).find(lower)
        if (saidMatch != null && prevHeardText.isNotBlank()) {
            val meant = Comprehension.normalize(
                this, saidMatch.groupValues[1])
            if (Prefs.learningOn(this)) {
                Comprehension.learnCorrection(
                    this, prevHeardText, meant)
            }
            say("Got it${nameSuffix()}. I learned that.")
            handleUserText(meant, heardOriginal)
            return
        }

        // ---- free-talk mode switch ----
        if (lower in FREE_TALK_PHRASES) {
            chatFocus = true
            freeTalkTurn = 0
            lastTopic = "chat"
            say("Alright${nameSuffix()}, let's talk. " +
                "How is your day going, really?")
            showCaption(
                "Free talk on — just chat. Say \"command mode\" " +
                    "to go back.", 7000)
            recordHistory(text, "Alright, let's talk. How is your day?")
            backToIdle(8000)
            return
        }
        if (lower in COMMAND_MODE_PHRASES) {
            chatFocus = false
            say("Command mode${nameSuffix()}. Tell me what to do.")
            showCaption("Command mode — open, tap, timer, weather…", 6000)
            recordHistory(text, "Command mode.")
            backToIdle(6000)
            return
        }

        // ---- smart layer: feedback + reasoning budget ----
        // "good answer" / "bad answer because too long" /
        // "wrong" judges the LAST brain answer and saves a
        // style/topic lesson. Only when a brain answer is
        // fresh, so ordinary chat is never eaten.
        SmartBrain.parseFeedback(lower)?.let { feedback ->
            val fresh = lastBrainAnswer.isNotBlank() &&
                SystemClock.elapsedRealtime() - lastBrainAt < 600_000
            if (fresh) {
                lastCommandText = text
                if (!Prefs.learningOn(this)) {
                    say("Learning is off${nameSuffix()}, so I cannot " +
                        "save that lesson. Turn learning on " +
                        "in settings and I will remember it.")
                } else if (SmartBrain.recordFeedback(
                        this, feedback,
                        lastBrainQuestion, lastBrainAnswer)) {
                    say(if (feedback.positive) {
                        "Saved${nameSuffix()}. I will answer " +
                            "like that again."
                    } else {
                        "Got it${nameSuffix()} — lesson saved. I will " +
                            "double-check and fix that style."
                    })
                    captionAction(
                        "Feedback lesson saved (" +
                            SmartBrain.lessonCount(this) +
                            " lessons).")
                } else {
                    say("I cannot save that${nameSuffix()} — it looks " +
                        "like a secret, and secrets never " +
                        "enter my memory.")
                }
                backToIdle(7000)
                return
            }
            // No fresh answer: fall through as normal chat,
            // unless it was clearly about an answer.
            if ("answer" in lower ||
                lower in setOf("wrong", "incorrect")) {
                say("No fresh answer to judge${nameSuffix()}. Ask me " +
                    "something first, then say good answer " +
                    "or bad answer.")
                backToIdle(7000)
                return
            }
        }
        // Reasoning budget by voice.
        val budgetPhrase = when (lower) {
            "fast mode", "fast answers", "be fast" ->
                Prefs.ReasoningBudget.FAST
            "balanced mode", "balanced answers" ->
                Prefs.ReasoningBudget.BALANCED
            "max smart mode", "maximum smart", "smartest mode",
            "be smartest" -> Prefs.ReasoningBudget.MAX_SMART
            else -> null
        }
        if (budgetPhrase != null) {
            Prefs.setReasoningBudget(this, budgetPhrase)
            lastCommandText = text
            say(when (budgetPhrase) {
                Prefs.ReasoningBudget.FAST ->
                    "Fast mode${nameSuffix()}. Quick answers, " +
                        "hard questions still think deeper."
                Prefs.ReasoningBudget.BALANCED ->
                    "Balanced mode${nameSuffix()}. Hard questions " +
                        "get deep thinking and a self-check."
                Prefs.ReasoningBudget.MAX_SMART ->
                    "Max smart${nameSuffix()}. Deepest " +
                        "thinking plus self-check on hard " +
                        "questions — slower, more quota."
            })
            captionAction("Reasoning: ${budgetPhrase.name}")
            backToIdle(7000)
            return
        }
        // Answer to xs's clarifying question: combine with
        // the original ambiguous phrase and answer properly.
        // A clear new command always wins over the pending
        // clarification.
        if (pendingSmartClarify.isNotBlank() &&
            SystemClock.elapsedRealtime() -
                pendingSmartClarifyAt < 90_000 &&
            CoreCommands.parse(lower) == null &&
            AppCommands.parseOpenCommand(lower) == null &&
            PhoneControl.parse(lower) == null
        ) {
            val original = pendingSmartClarify
            pendingSmartClarify = ""
            lastCommandText = text
            askBrain("$original — detail: $text")
            return
        }
        pendingSmartClarify = ""

        // ---- natural core commands ----
        // Email draft (never sent), calendar add/move,
        // YouTube search, dictation, text edit. Before direct
        // commands and phone control so natural phrasing
        // ("let my boss know...", "move my movie to Friday")
        // acts instead of becoming chat.
        CoreCommands.parse(lower)?.let { command ->
            lastCommandText = text
            handleCore(command)
            return
        }

        // ---- direct do-anything commands ----
        Agent.parseDirect(lower)?.let { direct ->
            lastCommandText = text
            handleDirect(direct)
            return
        }

        // ---- phone control (accessibility) ----
        // Tap/type/scroll/back/home/recents/read screen, open-app-
        // then-tap, WhatsApp send with confirmation. Before plain
        // app-open so "open whatsapp and tap chats" works, and
        // before the brain so commands never become chat.
        PhoneControl.parse(lower)?.let { command ->
            lastCommandText = text
            handlePhoneControl(command)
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
            openAppVerified(appName)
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
                    say("Learned. When you say \"$phrase\", I will: $command.")
                } else {
                    say("Learning is off${nameSuffix()}. Turn it on in settings first.")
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
                    say("That looks like a secret${nameSuffix()}. I never store " +
                        "passwords, keys or card numbers. Keep it out of Bro.")
                    backToIdle(7000)
                    return
                }
                Prefs.addNote(this, note)
                if (Prefs.learningOn(this)) {
                    LearnedMemory.add(this, "fact", note)
                }
                say("Saved. I will remember: $note")
                backToIdle(6000)
                return
            }
        }
        if (lower == "my notes" || lower == "notes") {
            val n = Prefs.notes(this)
            say(if (n.isBlank()) "No notes yet. Say: remember, then the thing." else n)
            backToIdle(8000)
            return
        }
        if (lower.contains("weekly memory") ||
            lower.contains("memory this week") ||
            lower.contains("what did you learn this week")
        ) {
            say(LearnedMemory.weeklySummary(this))
            backToIdle(10000)
            return
        }
        if (lower.contains("what do you remember") ||
            lower.contains("what have you learned") ||
            lower == "your memory"
        ) {
            say(LearnedMemory.summary(this))
            backToIdle(10000)
            return
        }
        if (lower == "forget that" || lower == "forget the last one") {
            val removed = LearnedMemory.forgetLast(this)
            say(
                if (removed == null) "Nothing learned yet to forget${nameSuffix()}."
                else "Forgotten: ${removed.text}."
            )
            backToIdle(6000)
            return
        }
        if (lower == "forget everything" || lower == "clear your memory") {
            LearnedMemory.clearAll(this)
            Prefs.clearNotes(this)
            say("Memory cleared${nameSuffix()}. Fresh start — teach me again.")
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
        // Weather: no hardcoded place — open a live search
        // for the user's own area instead of guessing.
        if (lower.contains("weather") ||
            lower.contains("temperature outside")
        ) {
            markAppOpened()
            say("Opening the weather search${nameSuffix()}.")
            AppCommands.webSearch(this, "weather today")
            recordHistory(text, "Opened weather search.")
            lastTopic = "weather"
            backToIdle(6000)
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
                    "Timer set for ${LocalAbilities.describeDuration(seconds)}${nameSuffix()}.",
                    "timer"
                )
            } else {
                answerLocal("Timer for how long${nameSuffix()}? Say: timer 5 minutes.", "timer")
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
                    "Remind you when${nameSuffix()}? Say: remind me in 10 minutes to, " +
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
                if (count == 0) "Nothing to cancel${nameSuffix()}."
                else "Cancelled $count${nameSuffix()}.",
                "reminder"
            )
            return
        }
        // Alarm via the system clock app: "set an alarm for 7 am",
        // "wake me at 7:30".
        if (lower.contains("alarm") || lower.startsWith("wake me")) {
            val time = LocalAbilities.parseClockTime(lower)
            if (time == null) {
                answerLocal("Alarm for what time${nameSuffix()}? Say: set an alarm for 7 am.", "alarm")
                return
            }
            val (hour, minute) = time
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Bro alarm")
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                markAppOpened()
                startActivity(intent)
                answerLocal(
                    "Clock app open with alarm ${"%d:%02d".format(hour, minute)}. " +
                        "Tap save there${nameSuffix()} — the clock owns alarms.",
                    "alarm"
                )
            } catch (_: Exception) {
                answerLocal("No clock app found for alarms${nameSuffix()}.", "alarm")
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
        // Favourite apps (first run / settings / learned).
        if (lower.contains("favourite app") ||
            lower.contains("favorite app") ||
            lower.contains("most used app") ||
            lower.contains("my favourite apps") ||
            lower.contains("my favorite apps")
        ) {
            val saved = Prefs.favouriteApps(this)
            val learned = LearnedMemory.favouriteApps(this, 3)
                .map { it.first }
            val all = (saved + learned).distinct()
            answerLocal(
                if (all.isEmpty()) {
                    "No favourite apps saved yet${nameSuffix()}. " +
                        "Open apps with me and I will learn, or " +
                        "add them in settings."
                } else {
                    "Your favourite apps: " +
                        all.joinToString(", ") + "."
                },
                "favourites"
            )
            return
        }

        // App-open is handled at the top of this function, before
        // local abilities and the brain — see parseOpenCommand.
        val callMatch = Regex("^call\\s+(.+)$").find(lower)
        if (callMatch != null) {
            markAppOpened()
            say(AppCommands.openDialer(this, text.substring(5).trim()))
            backToIdle(5000)
            return
        }
        val searchMatch = Regex("^(search|google)\\s+(.+)$").find(lower)
        if (searchMatch != null) {
            markAppOpened()
            say(AppCommands.webSearch(this, text.substring(searchMatch.groupValues[1].length).trim()))
            backToIdle(5000)
            return
        }
        if (lower == "sleep" || lower == "go to sleep") {
            // One of the only stops: spoken sleep, 5 minutes.
            // Tap wakes sooner; watchdog respects the pause.
            orbView.status = BroStatus.PAUSED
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
                if (chatFocus) {
                    askBrain(text)
                    return
                }
                say("Hi${nameSuffix()}. What do you need?")
                recordHistory(text, "Hi. What do you need?")
                backToIdle(6000)
                return
            }
            Comprehension.Intent.COMMAND_UNKNOWN -> {
                if (chatFocus) {
                    // Chat focus: a phrase that is not a clear
                    // command is conversation. Clear commands were
                    // already routed above, so nothing dangerous
                    // reaches the brain as chat.
                    askBrain(text)
                    return
                }
                // Never act on a misunderstood command: no
                // agent guessing. Repeat what was heard, ask
                // what he meant, learn the correction.
                pendingCorrectionHeard = text
                pendingCorrectionAt =
                    SystemClock.elapsedRealtime()
                say("I heard \"$text\", but I do not understand. " +
                    "What did you mean?")
                showCaption(
                    "Not understood: “$text” — say it again " +
                        "clearly, I learn it.", 10000)
                handler.postDelayed({
                    if (!destroyed) startCommandListen()
                }, 2400)
                return
            }
            else -> Unit
        }

        // ---- Gemini bro brain, with memory + follow-up history ----
        askBrain(text)
    }


    // ---------- natural core commands ----------
    /** Execute a CoreCommands command with an instant
     *  acknowledgement and a short confirmation. Email is a
     *  draft only (never sent); calendar add/move open the
     *  editor/calendar for the user to confirm; dictation and
     *  edits never touch password fields or secrets. */
    private fun handleCore(command: CoreCommands.Command) {
        when (command) {
            is CoreCommands.Command.EmailDraft -> {
                onIt()
                val signOff = Prefs.userName(this)
                val body = if (signOff.isBlank()) command.body
                    else command.body + signOff
                val intent = Intent(Intent.ACTION_SENDTO).apply {
                    data = Uri.parse("mailto:")
                    if ("@" in command.to) {
                        putExtra(Intent.EXTRA_EMAIL,
                            arrayOf(command.to))
                    }
                    putExtra(Intent.EXTRA_SUBJECT, command.subject)
                    putExtra(Intent.EXTRA_TEXT, body)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                markAppOpened()
                try {
                    startActivity(intent)
                    val who = if (command.to.isBlank()) ""
                        else " for ${command.to}"
                    handler.postDelayed({
                        if (!destroyed) say(
                            "Draft ready$who${nameSuffix()} — " +
                                "not sent. Check it and send " +
                                "it yourself when ready.")
                    }, 900)
                    showCaption(
                        "Email draft$who: ${command.subject} " +
                            "(not sent)", 9000)
                    recordHistory(lastCommandText,
                        "Email draft opened: ${command.subject}")
                } catch (_: Exception) {
                    say("No email app found${nameSuffix()}. " +
                        "The draft is in the caption.")
                    showCaption(
                        "Email draft: ${command.subject}\n$body",
                        15000)
                }
                backToIdle(9000)
            }
            is CoreCommands.Command.CalendarAdd -> {
                onIt()
                val intent = Intent(Intent.ACTION_INSERT).apply {
                    data = Uri.parse(
                        "content://com.android.calendar/events")
                    putExtra("title", command.title)
                    command.beginMs?.let { begin ->
                        putExtra("beginTime", begin)
                        putExtra("endTime", begin + 60 * 60 * 1000L)
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                markAppOpened()
                try {
                    startActivity(intent)
                    handler.postDelayed({
                        if (!destroyed) say(
                            "Calendar editor open${nameSuffix()}: " +
                                "${command.title}. Tap save to add it.")
                    }, 900)
                    showCaption(
                        "Calendar: ${command.title} — tap save.",
                        9000)
                    recordHistory(lastCommandText,
                        "Calendar editor: ${command.title}")
                } catch (_: Exception) {
                    say("I could not open the calendar" +
                        "${nameSuffix()}.")
                    captionAction("Calendar editor failed.")
                }
                backToIdle(9000)
            }
            is CoreCommands.Command.CalendarMove -> {
                onIt()
                // Never silently edit an existing event: open
                // the calendar (at the target time when known)
                // and let the user move it and confirm.
                val opened = try {
                    val uri = if (command.beginMs != null) {
                        Uri.parse(
                            "content://com.android.calendar/time/" +
                                command.beginMs)
                    } else {
                        Uri.parse(
                            "content://com.android.calendar/time")
                    }
                    startActivity(Intent(Intent.ACTION_VIEW, uri)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                } catch (_: Exception) {
                    AppCommands.openApp(this, "calendar") != null
                }
                markAppOpened()
                if (opened) {
                    handler.postDelayed({
                        if (!destroyed) say(
                            "Calendar open${nameSuffix()}. Move " +
                                "\"${command.title}\" to " +
                                "${command.whenText} and tap " +
                                "save — I never move events " +
                                "without you seeing it.")
                    }, 900)
                    showCaption(
                        "Move \"${command.title}\" to " +
                            "${command.whenText} in Calendar.",
                        10000)
                    recordHistory(lastCommandText,
                        "Calendar open to move ${command.title}")
                } else {
                    say("I could not open the calendar" +
                        "${nameSuffix()}.")
                    captionAction("Calendar open failed.")
                }
                backToIdle(10000)
            }
            is CoreCommands.Command.YouTube -> {
                onIt()
                val query = Uri.encode(command.query)
                val intent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(
                        "https://www.youtube.com/results" +
                            "?search_query=$query")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                markAppOpened()
                try {
                    startActivity(intent)
                    handler.postDelayed({
                        if (!destroyed) say(
                            "YouTube open${nameSuffix()}: " +
                                "${command.query}.")
                    }, 800)
                    showCaption(
                        "YouTube search: ${command.query}", 7000)
                    recordHistory(lastCommandText,
                        "YouTube search: ${command.query}")
                    if (Prefs.learningOn(this)) {
                        LearnedMemory.recordAppUse(
                            this, "YouTube")
                    }
                } catch (_: Exception) {
                    say("I could not open YouTube" +
                        "${nameSuffix()}.")
                    captionAction("YouTube open failed.")
                }
                backToIdle(8000)
            }
            CoreCommands.Command.DictateStart -> {
                dictating = true
                dictationBuffer.clear()
                say("Dictation on${nameSuffix()}. Speak, then " +
                    "say stop dictation.")
                showCaption(
                    "Dictating… say \"stop dictation\" to finish.",
                    10000)
                backToIdle(10000)
            }
            CoreCommands.Command.DictateStop ->
                finishDictation()
            is CoreCommands.Command.DictateText ->
                deliverDictatedText(command.text)
            is CoreCommands.Command.EditClipboard -> {
                val clip = clipboardText()
                if (clip.isBlank()) {
                    say("Your clipboard is empty${nameSuffix()}. " +
                        "Copy some text first, then ask me to " +
                        "edit it.")
                    captionAction("Edit: clipboard empty.")
                    backToIdle(8000)
                } else {
                    editTextWithBrain(clip, command.instruction)
                }
            }
            is CoreCommands.Command.EditText ->
                editTextWithBrain(command.text, command.instruction)
        }
    }

    private fun clipboardText(): String {
        val cm = getSystemService(CLIPBOARD_SERVICE)
            as ClipboardManager
        return cm.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.text?.toString().orEmpty()
    }

    private fun setClipboard(text: String) {
        val cm = getSystemService(CLIPBOARD_SERVICE)
            as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Bro", text))
    }

    /** One dictated phrase while dictation mode is on. */
    private fun handleDictationPhrase(heard: String) {
        val clean = Comprehension.clean(heard)
        if (clean in setOf(
                "stop dictation", "finish dictation",
                "end dictation", "stop dictating",
                "dictation done")
        ) {
            finishDictation()
            return
        }
        val sentence = heard.trim()
            .replaceFirstChar { it.uppercaseChar() }
        if (dictationBuffer.isNotEmpty()) {
            dictationBuffer.append(" ")
        }
        dictationBuffer.append(sentence)
        if (!sentence.endsWith(".") &&
            !sentence.endsWith("!") &&
            !sentence.endsWith("?")
        ) dictationBuffer.append(".")
        showCaption(
            "Dictating: ${dictationBuffer.toString().take(300)}",
            10000)
        // Keep dictation going phrase after phrase in every
        // listen mode (tap-only included) until "stop dictation".
        handler.postDelayed({
            if (!destroyed && dictating) startCommandListen()
        }, 400)
    }

    private fun finishDictation() {
        val text = dictationBuffer.toString().trim()
        dictating = false
        dictationBuffer.clear()
        if (text.isBlank()) {
            say("Dictation stopped${nameSuffix()} — nothing " +
                "was dictated.")
            backToIdle(6000)
            return
        }
        deliverDictatedText(text)
    }

    /** Type dictated text into the focused field when phone
     *  control is on and it is safe; otherwise clipboard.
     *  Password fields and secrets are always refused. */
    private fun deliverDictatedText(raw: String) {
        val text = raw.trim()
            .replaceFirstChar { it.uppercaseChar() }
        if (LearnedMemory.looksSecret(text)) {
            say("That looks like a secret${nameSuffix()}. " +
                "I never type or store secrets.")
            captionAction("Dictation refused: secret text.")
            backToIdle(7000)
            return
        }
        val control = XsAccessibilityService.instance
        if (control != null &&
            XsAccessibilityService.isEnabled(this)
        ) {
            if (control.focusedIsPassword() ||
                control.hasPasswordField()
            ) {
                say("That is a password field${nameSuffix()}. " +
                    "I never type into password fields — " +
                    "the text is on your clipboard instead.")
                setClipboard(text)
                showCaption("Dictated (clipboard): $text", 10000)
                backToIdle(9000)
                return
            }
            when (control.typeText(text)) {
                "ok" -> {
                    say("Typed${nameSuffix()}.")
                    showCaption("Dictated: $text", 8000)
                    recordHistory(lastCommandText, "Dictated text.")
                    backToIdle(7000)
                    return
                }
                "password" -> {
                    say("That is a password field" +
                        "${nameSuffix()}. I never type " +
                        "passwords.")
                    captionAction("Dictation refused: password.")
                    backToIdle(7000)
                    return
                }
            }
        }
        setClipboard(text)
        say("Copied to your clipboard${nameSuffix()} — " +
            "paste it where you need it.")
        showCaption("Dictated (clipboard): $text", 10000)
        recordHistory(lastCommandText, "Dictated to clipboard.")
        backToIdle(9000)
    }

    /** Rewrite text with Gemini; result goes to the clipboard
     *  and caption only — never sent or posted. */
    private fun editTextWithBrain(text: String, instruction: String) {
        if (LearnedMemory.looksSecret(text)) {
            say("That looks like a secret${nameSuffix()}. " +
                "I will not edit or send secrets anywhere.")
            captionAction("Edit refused: secret text.")
            backToIdle(7000)
            return
        }
        val control = XsAccessibilityService.instance
        if (control != null && control.hasPasswordField()) {
            say("A password field is on screen${nameSuffix()}. " +
                "I will not read or edit text here.")
            captionAction("Edit refused: password field.")
            backToIdle(7000)
            return
        }
        val key = Prefs.geminiKey(this)
        if (key.isBlank()) {
            say("I need your free Gemini key to edit text" +
                "${nameSuffix()}. Add it in Bro settings.")
            captionAction("Edit needs a Gemini key.")
            backToIdle(8000)
            return
        }
        if (!isOnline()) {
            say("You are offline${nameSuffix()} — editing " +
                "needs internet. Local commands still work.")
            captionAction("Edit: offline.")
            backToIdle(8000)
            return
        }
        onIt()
        orbView.status = BroStatus.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        val prompt = "You are Bro, a voice assistant. " +
            instruction + "\nReply with ONLY the edited text, " +
            "no explanation, no quotes.\n\nText:\n" +
            PhoneControl.maskSecrets(text)
        Thread {
            val result = GeminiClient.checkedPrompt(
                key, prompt, Prefs.reasoningBudget(this),
                selfCheckAllowed = false)
            handler.post {
                thinking = false
                if (destroyed) return@post
                val edited = result.trim()
                if (edited.isBlank() ||
                    edited.startsWith("I need your free Gemini") ||
                    edited.startsWith("Gemini error")
                ) {
                    say(edited.ifBlank {
                        "Editing failed${nameSuffix()}. Try again."
                    })
                    captionAction("Edit failed.")
                } else {
                    setClipboard(edited)
                    say("Edited${nameSuffix()} — copied to " +
                        "your clipboard, not sent anywhere.")
                    showCaption("Edited: ${edited.take(400)}",
                        14000)
                    recordHistory(lastCommandText, "Edited text.")
                }
                backToIdle(10000)
                scheduleWake(WAKE_RESTART_MS)
            }
        }.start()
    }

    /** Simple connectivity check (no cache/queue bloat). */
    private fun isOnline(): Boolean {
        return try {
            val cm = getSystemService(CONNECTIVITY_SERVICE)
                as ConnectivityManager
            val caps = cm.getNetworkCapabilities(
                cm.activeNetwork) ?: return false
            caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Chat/question to the Gemini brain. Reply style from
     * settings (Human default = free-talk conversation, Short =
     * quick answers); chat focus keeps the topic alive with a
     * longer history window. Streaming feel: every TTS engine
     * already speaks sentence by sentence (next sentence fetched
     * while one plays), and if Gemini takes over ~2.2s in human
     * style he says a short filler ("Hmm…") so the silence does
     * not feel dead — the real answer replaces it via say().
     */

    // ---------- Gemini brain ----------
    private fun askBrain(text: String) {
        if (!isOnline()) {
            say("You are offline${nameSuffix()} — questions " +
                "need internet. Local commands like apps, " +
                "timers and dictation still work.")
            showCaption(
                "Offline — local commands still work.", 8000)
            backToIdle(8000)
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        val budget = Prefs.reasoningBudget(this)
        val assessment = SmartBrain.assess(text, history.toList())
        // Ambiguous: one clarifying question, never a guess.
        assessment.clarify?.let { question ->
            pendingSmartClarify = text
            pendingSmartClarifyAt = SystemClock.elapsedRealtime()
            say(question)
            showCaption(
                "Heard: \u201c$lastHeardText\u201d\n" +
                    "Confidence: low \u2014 need one detail.\n" +
                    question, 10000)
            recordHistory(text, question)
            backToIdle(10000)
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        // Current price / latest-fact asks with no local tool:
        // open the web search BEFORE the brain, so no invented
        // price or date is ever spoken. Money *advice* ("should
        // I buy X for 300") still goes to the hard brain below.
        if (assessment.grounding ==
                SmartBrain.Grounding.PRICE ||
            assessment.grounding ==
                SmartBrain.Grounding.CURRENT
        ) {
            val query = text
            markAppOpened()
            say("That needs live facts${nameSuffix()} \u2014 " +
                "opening the search instead of guessing.")
            showCaption(
                "Heard: \u201c$lastHeardText\u201d \u2192 " +
                    "grounding search: $query\n" +
                    "Confidence: low until checked live.",
                9000)
            AppCommands.webSearch(this, query)
            recordHistory(text, "Opened live search: $query")
            lastTopic = "search"
            backToIdle(8000)
            return
        }
        orbView.status = BroStatus.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        val brainRequestGen = ++brainGen
        val freeTalkFollowUp = if (chatFocus) {
            val followUp = freeTalkTurn % 2 == 0
            freeTalkTurn++
            followUp
        } else {
            false
        }
        handler.removeCallbacks(wakeRunnable)
        val key = Prefs.geminiKey(this)
        // Parallel grounding: live-data fetch runs while memory/
        // history/feedback prep happens here, not after it.
        val groundingLatch = java.util.concurrent.CountDownLatch(1)
        var groundingResult = ""
        Thread {
            groundingResult = try {
                fetchGrounding(assessment, text)
            } catch (e: Exception) {
                CrashLog.logError(this@OverlayService,
                    "grounding: ${e.message}")
                ""
            }
            groundingLatch.countDown()
        }.start()
        val notes = SmartBrain.relevantNotes(Prefs.notes(this), text)
        val userName = Prefs.userName(this)
        val favourites = Prefs.favouriteApps(this)
        val memoryBlock =
            (if (Prefs.learningOn(this)) {
                LearnedMemory.promptBlock(this, text)
            } else "") +
                (if (favourites.isNotEmpty()) {
                    "\nFavourite apps: " +
                        favourites.joinToString(", ")
                } else "")
        val feedbackBlock =
            if (Prefs.learningOn(this)) {
                SmartBrain.feedbackBlock(this, text)
            } else ""
        val historySnapshot = SmartBrain.relevantHistory(
            history.toList(), text,
            max = when {
                chatFocus -> 12
                budget == Prefs.ReasoningBudget.FAST &&
                    !assessment.hard -> 4
                assessment.hard -> 10
                else -> 8
            })
        val focus = chatFocus
        val human = Prefs.replyStyle(this) ==
            Prefs.ReplyStyle.HUMAN &&
            !(budget == Prefs.ReasoningBudget.FAST &&
                !assessment.hard && !focus)
        // Quota guard: claim the critic pass up front, hard
        // questions only, never in Fast mode.
        val selfCheck = assessment.hard &&
            budget != Prefs.ReasoningBudget.FAST &&
            key.isNotBlank() && SmartBrain.claimSelfCheck(this)
        if (assessment.hard) {
            showCaption(
                "Heard: \u201c$lastHeardText\u201d\n" +
                    "Hard question (" +
                    assessment.reasons.joinToString(", ") +
                    ") \u2014 thinking deeper" +
                    (if (selfCheck) " + self-check." else "."),
                9000)
        }
        if (key.isNotBlank()) {
            val fillers = listOf("Hmm\u2026", "Let me think\u2026",
                "One sec\u2026")
            val filler = fillers[fillerIndex++ % fillers.size]
            handler.postDelayed({
                if (!destroyed && thinking && !speaking &&
                    brainRequestGen == brainGen) say(filler)
            }, FILLER_DELAY_MS)
        }
        Thread {
            // Grounding was fetched in parallel with prep above.
            groundingLatch.await(20, java.util.concurrent.TimeUnit.SECONDS)
            val groundingBlock = groundingResult
            val result = GeminiClient.ask(
                key, text, notes, memoryBlock, historySnapshot,
                human = human, chatFocus = focus,
                budget = budget, assessment = assessment,
                groundingBlock = groundingBlock,
                feedbackBlock = feedbackBlock,
                selfCheckAllowed = selfCheck,
                userName = userName,
                freeTalkFollowUp = freeTalkFollowUp
            )
            handler.post {
                if (destroyed) return@post
                if (brainRequestGen != brainGen) {
                    // User barged in / changed topic while this
                    // answer was thinking. Do not speak it over
                    // the new command; keep it for "continue".
                    if (sessionState == BroSessionState.ACTIVE &&
                        result.text.isNotBlank()) {
                        interruptedAnswer = result.text
                        interruptedQuestion = text
                        interruptedAt = System.currentTimeMillis()
                        recordHistory(
                            text,
                            "[Interrupted before speaking] " +
                                result.text)
                    }
                    return@post
                }
                thinking = false
                say(result.text)
                // Confidence caption after say() so it is the
                // visible one; answer stays in the heard line.
                showCaption(
                    "Heard: \u201c$lastHeardText\u201d\n" +
                        result.text.take(280) + "\n" +
                        result.confidenceLine +
                        (if (result.hard) {
                            " Reasoning: ${budget.name}" +
                                (if (result.selfChecked)
                                    ", self-checked." else ".")
                        } else ""),
                    12000)
                lastBrainQuestion = text
                lastBrainAnswer = result.text
                lastBrainAt = SystemClock.elapsedRealtime()
                recordHistory(text, result.text)
                lastTopic = "chat"
                backToIdle(9000)
            }
            // Learning pass after the exchange (background, silent).
            learnAfterExchange(key, text, result.text)
        }.start()
    }

    /**
     * Live grounding for the brain prompt. Returns a block
     * starting "LIVE DATA" on success, an honest unverified
     * note when the tool fails, or "" when no grounding is
     * needed. Background thread only (network).
     */
    private fun fetchGrounding(
        assessment: SmartBrain.Assessment, text: String
    ): String {
        val today = LocalAbilities.dateToday() + " " +
            LocalAbilities.timeNow()
        return when (assessment.grounding) {
            SmartBrain.Grounding.NONE ->
                "Today: $today (use for any date maths; " +
                    "do not invent other current facts)."
            // PRICE / CURRENT / NEWS / SCORE / WEATHER are
            // search-routed before the brain; this is only a
            // safety net so nothing current is invented.
            else ->
                "UNVERIFIED: no live fact fetched for this. " +
                    "Today: $today. Say it needs a live check " +
                    "instead of inventing a price, date, " +
                    "score or forecast."
        }
    }

    // ---------- phone control (accessibility) ----------
    /**
     * Execute a phone-control command. Every action is
     * captioned. Dangerous taps (send/delete/pay/buy/
     * install/post) and every message send wait for the
     * user's spoken yes; password fields are refused;
     * "stop" cancels flows and confirmations. Screen text
     * stays on the phone — read-screen is answered locally
     * here, never sent to Gemini.
     */
    private fun handlePhoneControl(command: PhoneControl.Command) {
        if (sessionState != BroSessionState.ACTIVE) {
            say(
                "Session is " +
                    if (sessionState == BroSessionState.PAUSED) {
                        "paused"
                    } else "off" +
                    "${nameSuffix()}. Start or resume the session " +
                    "before I use the screen.")
            showCaption(
                "Screen action blocked — " + privacyDetail() + ".",
                7000)
            backToIdle(7000)
            return
        }
        if (command is PhoneControl.Command.TurnOnControl) {
            openAccessibilitySettings()
            return
        }
        val control = XsAccessibilityService.instance
        if (control == null || !XsAccessibilityService.isEnabled(this)) {
            say("Phone control is off${nameSuffix()}. Long-press me, tap " +
                "Turn on phone control, then switch on Bro phone " +
                "control in the list. Then I can tap and type for you.")
            showCaption(
                "Phone control off → settings → Turn on phone " +
                    "control → Bro phone control → on.", 9000)
            backToIdle(9000)
            return
        }
        when (command) {
            is PhoneControl.Command.Tap -> {
                if (PhoneControl.isDangerousTap(command.target)) {
                    askConfirm("tap \"${command.target}\"") {
                        doTap(command.target)
                    }
                } else {
                    doTap(command.target)
                }
            }
            is PhoneControl.Command.SelectIndex -> {
                val tapped = control.clickOrdinal(command.index)
                if (tapped != null) {
                    captionAction("Selected \"$tapped\".")
                    say("Selected $tapped.")
                    recordHistory(
                        lastCommandText, "Selected $tapped.")
                } else {
                    captionAction(
                        "No item ${command.index} to select.")
                    say(
                        "I could not find item ${command.index} " +
                            "to select${nameSuffix()}.")
                }
                backToIdle(5000)
            }
            is PhoneControl.Command.Type -> doType(command.text)
            is PhoneControl.Command.Scroll -> {
                val label = when {
                    command.horizontal && command.down ->
                        "Scrolled right."
                    command.horizontal -> "Scrolled left."
                    command.down -> "Scrolled down."
                    else -> "Scrolled up."
                }
                scrollVerified(
                    command.down, command.horizontal, label)
            }
            PhoneControl.Command.Back -> {
                val ok = control.pressBack()
                captionAction(if (ok) "Back." else "Back failed.")
                backToIdle(4000)
            }
            PhoneControl.Command.Home -> {
                val ok = control.pressHome()
                captionAction(if (ok) "Home." else "Home failed.")
                backToIdle(4000)
            }
            PhoneControl.Command.Recents -> {
                val ok = control.pressRecents()
                captionAction(if (ok) "Recent apps." else "Recents failed.")
                backToIdle(4000)
            }
            PhoneControl.Command.ReadScreen -> {
                // Local only: screen text never goes to Gemini.
                val texts = control.readScreenTexts()
                if (texts.isEmpty()) {
                    say("I cannot read text on this screen${nameSuffix()}.")
                    captionAction("Read screen: no text found.")
                } else {
                    val spoken = texts.take(12).joinToString(". ")
                    say("On screen: $spoken")
                    showCaption(
                        "Screen: " + texts.take(8).joinToString(" · "),
                        10000)
                    recordHistory(lastCommandText, "Read screen locally.")
                }
                backToIdle(10000)
            }
            is PhoneControl.Command.OpenThenTap -> {
                openAppVerified(command.app) { opened ->
                    if (PhoneControl.isDangerousTap(
                            command.target)
                    ) {
                        askConfirm(
                            "tap \"${command.target}\" in $opened"
                        ) { doTap(command.target) }
                    } else {
                        doTap(command.target)
                    }
                }
            }
            is PhoneControl.Command.OpenThenScroll -> {
                openAppVerified(command.app) { opened ->
                    val label = when {
                        command.horizontal && command.down ->
                            "Scrolled right."
                        command.horizontal -> "Scrolled left."
                        command.down -> "Scrolled down."
                        else -> "Scrolled up."
                    }
                    captionAction("$opened open, scrolling\u2026")
                    scrollVerified(
                        command.down, command.horizontal,
                        "$opened open. $label",
                        expectedPkg = AppCommands
                            .packageForApp(this, command.app)
                            ?.first)
                }
            }
            is PhoneControl.Command.WhatsAppSend ->
                whatsAppSendFlow(command.name, command.message)
            PhoneControl.Command.SendCurrent -> {
                askConfirm("send this message") {
                    val tapped = XsAccessibilityService.instance
                        ?.clickDescription("send") == true ||
                        XsAccessibilityService.instance
                            ?.clickText("send") != null
                    captionAction(
                        if (tapped) "Sent." else "No send button found.")
                    say(if (tapped) "Sent${nameSuffix()}."
                        else "I could not find the send button${nameSuffix()}.")
                    backToIdle(6000)
                }
            }
            is PhoneControl.Command.CloseApp ->
                handleCloseApp(command, control)
            PhoneControl.Command.TurnOnControl -> Unit // handled above
        }
    }

    /**
     * "close instagram" / "force close tiktok" / "close this
     * app". Foreground app: back, then home if still in front —
     * and he says honestly it may still run in background,
     * never claims force-closed. Not in front, or "force":
     * spoken-yes confirm, then app settings Force stop + OK.
     * If the taps fail he opens recents and guides the swipe.
     */
    private fun handleCloseApp(
        command: PhoneControl.Command.CloseApp,
        control: XsAccessibilityService
    ) {
        val foreground = control.foregroundPackage()
        val resolved = if (command.app.isBlank()) {
            foreground?.let { it to "this app" }
        } else AppCommands.packageForApp(this, command.app)
        if (resolved == null) {
            say("I could not find ${command.app} installed${nameSuffix()}.")
            captionAction("Close ${command.app}: not found.")
            backToIdle(6000)
            return
        }
        val (pkg, display) = resolved
        if (pkg == packageName || pkg == "com.android.settings") {
            say("I will not close $display${nameSuffix()} — that one " +
                "keeps me or the phone working.")
            captionAction("Refused: close $display.")
            backToIdle(6000)
            return
        }
        if (!command.force && foreground == pkg) {
            val gen = ++controlFlowGen
            control.pressBack()
            captionAction("Closing $display…")
            handler.postDelayed({
                if (destroyed || gen != controlFlowGen) return@postDelayed
                if (XsAccessibilityService.instance
                        ?.foregroundPackage() == pkg
                ) {
                    XsAccessibilityService.instance?.pressHome()
                }
                say("Closed $display.")
                captionAction(
                    "Closed $display (home; may run in background).")
                recordHistory(lastCommandText, "Closed $display.")
                backToIdle(7000)
            }, 700)
            return
        }
        // Not in front, or force asked: settings force-stop,
        // only after his spoken yes.
        askConfirm("force stop $display in app settings") {
            forceStopFlow(pkg, display)
        }
    }

    private fun forceStopFlow(pkg: String, display: String) {
        val gen = ++controlFlowGen
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$pkg")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            say("I could not open app settings for $display${nameSuffix()}.")
            backToIdle(6000)
            return
        }
        captionAction("Opening $display settings — force stop…")
        say("Opening $display settings.")
        handler.postDelayed({
            if (destroyed || gen != controlFlowGen) return@postDelayed
            val control = XsAccessibilityService.instance
            val tapped = control?.clickText("force stop") != null ||
                control?.clickDescription("force stop") == true
            if (!tapped) {
                // Honest fallback: recents + swipe guidance.
                control?.pressRecents()
                say("I could not find Force stop${nameSuffix()}. " +
                    "Recent apps are open — swipe $display " +
                    "away to close it.")
                captionAction(
                    "Force stop not found → recents, swipe $display.")
                backToIdle(9000)
                return@postDelayed
            }
            handler.postDelayed({
                if (destroyed || gen != controlFlowGen) {
                    return@postDelayed
                }
                val c = XsAccessibilityService.instance
                val ok = c?.clickText("ok") != null ||
                    c?.clickText("force stop") != null
                if (ok) {
                    say("Force stopped $display${nameSuffix()}. " +
                        "It is fully closed now.")
                    captionAction("Force stopped $display.")
                } else {
                    say("I tapped Force stop for $display, " +
                        "Tap OK on screen to finish.")
                    captionAction("Force stop tapped — tap OK.")
                }
                recordHistory(
                    lastCommandText, "Force stopped $display.")
                backToIdle(8000)
            }, 900)
        }, 1800)
    }

    // ---------- accent training ----------
    private fun startAccentTraining() {
        accentTrainTargets = listOf(
            "open youtube", "close instagram",
            "timer 5 minutes", "email my boss",
            "move my meeting", "search youtube",
            "start dictation", "read screen",
            "what time is it", "open whatsapp"
        )
        accentTrainIndex = 0
        accentTrainCorrect = 0
        say("Accent training${nameSuffix()}. Repeat after me, " +
            "10 commands. First: ${accentTrainTargets[0]}")
        showCaption(
            "Accent training 1/10 — say: " +
                accentTrainTargets[0], 10000)
        handler.postDelayed({
            if (!destroyed && accentTrainTargets.isNotEmpty()) {
                startCommandListen()
            }
        }, 3200)
    }

    /** One training repeat: learn heard -> target, score, next. */
    private fun handleAccentTrainRepeat(heard: String) {
        val target = accentTrainTargets[accentTrainIndex]
        val understood = Comprehension.normalize(this, heard)
        val exact = understood == target
        if (exact) accentTrainCorrect++
        if (Prefs.learningOn(this) &&
            Comprehension.clean(heard) != target
        ) {
            // The core accent lesson: this sound = that command.
            Comprehension.learnCorrection(this, heard, target)
        }
        accentTrainIndex++
        if (accentTrainIndex >= accentTrainTargets.size) {
            val pct = accentTrainCorrect * 100 /
                accentTrainTargets.size
            Comprehension.recordTraining(this, pct)
            accentTrainTargets = emptyList()
            val (count, _, best, _) =
                Comprehension.accentStats(this)
            say("Training done${nameSuffix()}. Score $pct percent. " +
                "I learned your accent for $count phrases. " +
                "Best score so far $best percent. " +
                "Say train my accent anytime to improve.")
            showCaption(
                "Accent training done: $pct% · $count phrases " +
                    "learned · best $best%", 12000)
            backToIdle(12000)
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        val next = accentTrainTargets[accentTrainIndex]
        say(
            (if (exact) "Perfect. " else
                "I heard $heard — learned it. ") +
                "Next: $next"
        )
        showCaption(
            "Accent training ${accentTrainIndex + 1}/" +
                "${accentTrainTargets.size} — say: $next " +
                "(heard: “$heard”)", 10000)
        handler.postDelayed({
            if (!destroyed && accentTrainTargets.isNotEmpty()) {
                startCommandListen()
            }
        }, 3000)
    }

    // ---------- do-anything: direct commands + agent ----------
    private fun handleDirect(direct: Agent.Direct) {
        val control = XsAccessibilityService.instance
        fun needControl(): Boolean {
            if (sessionState != BroSessionState.ACTIVE) {
                say("Session is not active${nameSuffix()}. " +
                    "Start or resume it before I use the screen.")
                showCaption(
                    "Screen action blocked — " +
                        privacyDetail() + ".",
                    7000)
                backToIdle(7000)
                return true
            }
            if (control != null &&
                XsAccessibilityService.isEnabled(this)) return false
            say("Phone control is off${nameSuffix()}. Long-press me, " +
                "tap Turn on phone control, switch on Bro " +
                "phone control. Then I can do that.")
            backToIdle(8000)
            return true
        }
        when (direct) {
            Agent.Direct.WhatCanYouDo -> {
                say("Hi${nameSuffix()}, I am Bro. In this " +
                    "session I can go home, open and close " +
                    "apps, scroll, select items, open camera, " +
                    "messages, calculator or browser, draft " +
                    "emails without " +
                    "sending them, add or move calendar " +
                    "events, search YouTube, take dictation, " +
                    "edit copied text, set timers, reminders " +
                    "and alarms, tap, type, scroll and read " +
                    "the screen, and answer questions. I ask " +
                    "your yes before sending, deleting, " +
                    "paying or posting, and I never touch " +
                    "password fields.")
                showCaption(
                    "Bro session: home · apps · scroll · " +
                        "select · camera/messages/calculator/" +
                        "browser · email draft · calendar · " +
                        "YouTube · dictation/edit · timers · " +
                        "tap/type/read screen · questions.\n" +
                        privacyDetail() +
                        " · Say stop to end session.",
                    12000)
                backToIdle(12000)
            }
            Agent.Direct.LockScreen -> {
                if (needControl()) return
                captionAction("Locking screen.")
                say("Locking${nameSuffix()}.")
                handler.postDelayed({ control?.lockScreen() }, 900)
            }
            Agent.Direct.Screenshot -> {
                if (needControl()) return
                val ok = control?.systemScreenshot() == true
                captionAction(
                    if (ok) "Screenshot taken."
                    else "Screenshot failed (needs Android 9+).")
                say(if (ok) "Screenshot taken${nameSuffix()}."
                    else "I could not take a screenshot${nameSuffix()}.")
                backToIdle(5000)
            }
            is Agent.Direct.Volume -> {
                val am = getSystemService(AUDIO_SERVICE)
                    as AudioManager
                when (direct.action) {
                    "up" -> am.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_RAISE,
                        AudioManager.FLAG_SHOW_UI)
                    "down" -> am.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_LOWER,
                        AudioManager.FLAG_SHOW_UI)
                    "mute" -> am.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_MUTE,
                        AudioManager.FLAG_SHOW_UI)
                    else -> am.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_UNMUTE,
                        AudioManager.FLAG_SHOW_UI)
                }
                captionAction("Volume ${direct.action}.")
                if (direct.action != "mute") {
                    say("Volume ${direct.action}${nameSuffix()}.")
                }
                backToIdle(4000)
            }
            is Agent.Direct.Toggle -> handleToggle(direct)
            is Agent.Direct.Clipboard -> {
                if (direct.action == "share") {
                    val cm = getSystemService(CLIPBOARD_SERVICE)
                        as android.content.ClipboardManager
                    val clip = cm.primaryClip
                        ?.getItemAt(0)?.text?.toString().orEmpty()
                    try {
                        startActivity(Intent.createChooser(
                            Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT,
                                    clip.ifBlank { lastCommandText })
                                addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK)
                            }, "Share via").addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK))
                        captionAction("Share sheet open.")
                        say("Share sheet open${nameSuffix()}. Pick where.")
                    } catch (_: Exception) {
                        say("I could not open sharing${nameSuffix()}.")
                    }
                    backToIdle(6000)
                    return
                }
                if (needControl()) return
                val ok = control?.clipboardAction(
                    direct.action) == true
                val label = direct.action.replace("_", " ")
                captionAction(
                    if (ok) "$label done."
                    else "$label failed — tap a text box first.")
                say(if (ok) "Done${nameSuffix()}."
                    else "Tap a text box first${nameSuffix()}, " +
                        "then say $label.")
                backToIdle(5000)
            }
            is Agent.Direct.Directions -> {
                val uri = Uri.parse(
                    "geo:0,0?q=" + Uri.encode(direct.place))
                try {
                    startActivity(Intent(
                        Intent.ACTION_VIEW, uri).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK))
                    captionAction(
                        "Directions to ${direct.place}.")
                    say("Directions to ${direct.place}${nameSuffix()}.")
                } catch (_: Exception) {
                    AppCommands.webSearch(
                        this, "directions to ${direct.place}")
                    say("Opening directions search${nameSuffix()}.")
                }
                backToIdle(6000)
            }
            is Agent.Direct.Currency -> {
                Thread {
                    val rate = fetchRate(direct.from, direct.to)
                    handler.post {
                        if (destroyed) return@post
                        if (rate == null) {
                            say("I cannot reach the exchange " +
                                "rate${nameSuffix()}. Check internet.")
                        } else {
                            val total = direct.amount * rate
                            say("${direct.amount} ${direct.from} " +
                                "is about " +
                                String.format("%.2f", total) +
                                " ${direct.to}${nameSuffix()}.")
                            captionAction(
                                "${direct.amount} ${direct.from} " +
                                    "≈ ${String.format("%.2f", total)}" +
                                    " ${direct.to}")
                        }
                        backToIdle(8000)
                    }
                }.start()
            }
            is Agent.Direct.Define -> {
                if (direct.spell) {
                    val letters = direct.word.uppercase()
                        .filter { it.isLetter() }.toList()
                        .joinToString("-")
                    say("${direct.word}: $letters")
                    captionAction("Spell: $letters")
                    backToIdle(7000)
                } else {
                    askBrain("Define the word " +
                        "\"${direct.word}\" simply, with one " +
                        "example sentence.")
                }
            }
            is Agent.Direct.CalendarEvent -> {
                try {
                    startActivity(Intent(Intent.ACTION_INSERT)
                        .setData(Uri.parse(
                            "content://com.android.calendar/events"))
                        .putExtra("title", direct.title)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    captionAction("Calendar event ready to save.")
                    say("Calendar open with \"${direct.title}\", " +
                        "Set the time and tap save.")
                } catch (_: Exception) {
                    say("I could not open the calendar${nameSuffix()}.")
                }
                backToIdle(7000)
            }
            is Agent.Direct.EmailDraft -> {
                val uri = Uri.parse(
                    "mailto:" + Uri.encode(direct.to))
                try {
                    startActivity(Intent(
                        Intent.ACTION_SENDTO, uri).apply {
                        if (direct.subject.isNotBlank()) {
                            putExtra(Intent.EXTRA_SUBJECT,
                                direct.subject)
                        }
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    captionAction("Email draft open.")
                    say("Email draft open${nameSuffix()}. " +
                        "Write it and tap send yourself.")
                } catch (_: Exception) {
                    AppCommands.openApp(this, "gmail")
                    say("Opening Gmail${nameSuffix()}.")
                }
                backToIdle(7000)
            }
            is Agent.Direct.RecordNote -> {
                Prefs.addNote(this, direct.text)
                captionAction("Note saved.")
                say("Note saved${nameSuffix()}.")
                backToIdle(5000)
            }
            is Agent.Direct.PlaySong -> {
                val opened = try {
                    startActivity(Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://www.youtube.com/" +
                            "results?search_query=" +
                            Uri.encode(direct.query + " song"))
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                } catch (_: Exception) { false }
                captionAction("Playing search: ${direct.query}")
                say(if (opened)
                    "Opening ${direct.query} on YouTube${nameSuffix()}. " +
                        "Tap the song to play."
                    else "I could not open YouTube${nameSuffix()}.")
                backToIdle(7000)
            }
            Agent.Direct.Wallpaper -> {
                try {
                    startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SET_WALLPAPER),
                        "Set wallpaper").addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK))
                    say("Pick a wallpaper${nameSuffix()}. " +
                        "Tap the picture, then Set.")
                } catch (_: Exception) {
                    say("Long-press the home screen${nameSuffix()}, " +
                        "then Wallpapers.")
                }
                captionAction("Wallpaper picker.")
                backToIdle(7000)
            }
            is Agent.Direct.Uninstall -> {
                val resolved = AppCommands.packageForApp(
                    this, direct.app)
                if (resolved == null) {
                    say("I could not find ${direct.app} " +
                        "installed${nameSuffix()}.")
                    backToIdle(6000)
                    return
                }
                val (pkg, display) = resolved
                if (pkg == packageName) {
                    say("I will not uninstall myself${nameSuffix()}.")
                    backToIdle(5000)
                    return
                }
                askConfirm("uninstall $display") {
                    try {
                        startActivity(Intent(
                            Intent.ACTION_DELETE,
                            Uri.parse("package:$pkg")).addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK))
                        captionAction(
                            "Uninstall $display — tap OK.")
                        say("Tap OK to uninstall $display, " +
                            "Android asks you last.")
                    } catch (_: Exception) {
                        say("I could not open uninstall " +
                            "for $display${nameSuffix()}.")
                    }
                    backToIdle(8000)
                }
            }
            Agent.Direct.ClearNotifications -> {
                if (needControl()) return
                val gen = ++controlFlowGen
                control?.openNotifications()
                captionAction("Clearing notifications…")
                handler.postDelayed({
                    if (destroyed || gen != controlFlowGen) {
                        return@postDelayed
                    }
                    val c = XsAccessibilityService.instance
                    val ok = c?.clickText("clear all") != null ||
                        c?.clickText("clear") != null ||
                        c?.clickDescription("clear all") == true
                    say(if (ok) "Notifications cleared${nameSuffix()}."
                        else "Shade open${nameSuffix()} — tap Clear all.")
                    captionAction(
                        if (ok) "Notifications cleared."
                        else "Tap Clear all in the shade.")
                    backToIdle(7000)
                }, 1200)
            }
            Agent.Direct.SplitScreen -> {
                if (needControl()) return
                val ok = control?.toggleSplitScreen() == true
                if (ok) {
                    say("Split screen${nameSuffix()}. Pick the " +
                        "second app.")
                    captionAction("Split screen on.")
                } else {
                    control?.pressRecents()
                    say("Recent apps open${nameSuffix()}. Long-press " +
                        "an app card and tap Split screen.")
                    captionAction(
                        "Recents — long-press app → Split screen.")
                }
                backToIdle(8000)
            }
        }
    }

    private fun handleToggle(direct: Agent.Direct.Toggle) {
        val (action, label) = when (direct.what) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS to "Wi-Fi"
            "bluetooth" ->
                Settings.ACTION_BLUETOOTH_SETTINGS to "Bluetooth"
            "airplane mode" ->
                Settings.ACTION_AIRPLANE_MODE_SETTINGS to
                    "Airplane mode"
            "do not disturb" ->
                Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS to
                    "Do not disturb"
            else -> Settings.ACTION_DISPLAY_SETTINGS to "Auto rotate"
        }
        val openSettings = {
            try {
                startActivity(Intent(action).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK))
                captionAction("$label settings open.")
                say("$label settings open${nameSuffix()}." +
                    if (direct.on != null) {
                        " Tap the switch to turn it " +
                            if (direct.on) "on." else "off."
                    } else " Tap the switch.")
            } catch (_: Exception) {
                say("I could not open $label settings${nameSuffix()}.")
            }
            backToIdle(8000)
        }
        // Changing a radio/DND is consequential: confirm first
        // when he named on/off; plain open needs no confirm.
        if (direct.on != null) {
            askConfirm(
                "open $label settings to turn it " +
                    if (direct.on) "on" else "off"
            ) { openSettings() }
        } else {
            openSettings()
        }
    }

    /** Free no-key exchange rate (open.er-api.com). */
    private fun fetchRate(from: String, to: String): Double? {
        if (from == to) return 1.0
        return try {
            val url = java.net.URL(
                "https://open.er-api.com/v6/latest/$from")
            val conn = url.openConnection()
                as java.net.HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            val text = conn.inputStream.bufferedReader()
                .use { it.readText() }
            conn.disconnect()
            org.json.JSONObject(text)
                .optJSONObject("rates")?.optDouble(to)
                ?.takeIf { !it.isNaN() && it > 0 }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Generic agent: unknown command -> Gemini plan -> execute
     * step by step. Captions each step, confirms dangerous
     * taps, "stop" cancels (controlFlowGen), max steps capped
     * in Agent.parsePlan, honest fail per step.
     */
    private fun runAgentFallback(goal: String) {
        if (sessionState != BroSessionState.ACTIVE) {
            say("Session is not active${nameSuffix()}. Start " +
                "or resume it before I use the screen.")
            showCaption(
                "Agent blocked — " + privacyDetail() + ".", 7000)
            backToIdle(7000)
            return
        }
        if (!isOnline()) {
            say("You are offline${nameSuffix()} \u2014 planning " +
                "needs internet. Local commands still work.")
            showCaption("Offline \u2014 agent planner needs internet.", 8000)
            backToIdle(8000)
            return
        }
        val key = Prefs.geminiKey(this)
        if (key.isBlank()) {
            say("I heard \"$goal\"${nameSuffix()}, but I need your " +
                "free Gemini key to plan that. Paste it in " +
                "Bro settings, or say it as open, tap, timer, " +
                "weather.")
            backToIdle(9000)
            return
        }
        orbView.status = BroStatus.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        showCaption(
            "Heard: “$lastHeardText” → planning: “$goal”…", 8000)
        val screen = XsAccessibilityService.instance
            ?.readScreenTexts(30).orEmpty()
            .map { PhoneControl.maskSecrets(it) }
        Thread {
            val steps = GeminiClient.planSteps(key, goal, screen)
            handler.post {
                thinking = false
                if (destroyed ||
                    sessionState != BroSessionState.ACTIVE
                ) return@post
                if (steps.isEmpty()) {
                    say("I heard \"$goal\"${nameSuffix()}, but I could " +
                        "not plan that. Say it another way — " +
                        "like open, tap, search or timer.")
                    backToIdle(9000)
                    scheduleWake(WAKE_RESTART_MS)
                    return@post
                }
                val gen = ++controlFlowGen
                captionAction(
                    "Plan: " + steps.joinToString(" → ") {
                        it.tool + if (it.arg.isNotBlank())
                            " ${it.arg}" else ""
                    })
                executeAgentStep(steps, 0, gen, goal)
            }
        }.start()
    }

    private fun executeAgentStep(
        steps: List<Agent.Step>, index: Int, gen: Int, goal: String,
        replanned: Boolean = false,
        completed: List<String> = emptyList()
    ) {
        if (destroyed || gen != controlFlowGen ||
            sessionState != BroSessionState.ACTIVE
        ) return
        if (index >= steps.size) {
            say("Done${nameSuffix()}.")
            captionAction("Done: $goal")
            recordHistory(goal, "Agent completed plan.")
            backToIdle(7000)
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        val step = steps[index]
        val label = "Step ${index + 1}/${steps.size}: " +
            step.tool.replace("_", " ") +
            if (step.arg.isNotBlank()) " ${step.arg}" else ""
        showCaption("Heard: “$lastHeardText” → $label", 9000)
        if (Agent.stepIsDangerous(step)) {
            askConfirm("tap \"${step.arg}\"") {
                if (gen == controlFlowGen) {
                    doAgentStep(step, steps, index, gen, goal,
                        replanned, completed)
                }
            }
            return
        }
        doAgentStep(step, steps, index, gen, goal,
            replanned, completed)
    }

    /** Screen fingerprint for step verification (masked). */
    private fun screenFingerprint(): String {
        val control = XsAccessibilityService.instance
            ?: return ""
        val pkg = control.foregroundPackage().orEmpty()
        // Counters/times excluded + digits masked, so a
        // ticking timer cannot fake a screen change.
        val texts = control.readScreenTexts(30)
            .filterNot {
                XsAccessibilityService.isCounterOrTime(it)
            }
            .map {
                XsAccessibilityService.normalizeLabel(
                    PhoneControl.maskSecrets(it))
            }
        return pkg + "|" + texts.joinToString("|")
    }

    private fun doAgentStep(
        step: Agent.Step, steps: List<Agent.Step>,
        index: Int, gen: Int, goal: String,
        replanned: Boolean = false,
        completed: List<String> = emptyList()
    ) {
        val control = XsAccessibilityService.instance
        val before = screenFingerprint()
        var ok = true
        var waitMs = 1400L
        when (step.tool) {
            "open_app" -> {
                ok = AppCommands.openApp(this, step.arg) != null
                waitMs = 2200L
            }
            "close_app" -> {
                if (control == null) {
                    ok = false
                } else {
                    handleCloseApp(
                        PhoneControl.Command.CloseApp(
                            step.arg, force = false), control)
                    // Close flow speaks for itself; end plan.
                    return
                }
            }
            "tap" -> {
                ok = control?.clickText(step.arg) != null ||
                    control?.clickDescription(step.arg) == true
            }
            "type" -> {
                ok = control?.typeText(step.arg) == "ok"
            }
            "scroll_down" -> ok = control?.scroll(true) == true
            "scroll_up" -> ok = control?.scroll(false) == true
            "back" -> ok = control?.pressBack() == true
            "home" -> ok = control?.pressHome() == true
            "recents" -> ok = control?.pressRecents() == true
            "search" -> {
                AppCommands.webSearch(this, step.arg)
                waitMs = 2000L
            }
            "wait" -> waitMs = 2000L
            "read_screen" -> {
                val texts = control?.readScreenTexts().orEmpty()
                if (texts.isNotEmpty()) {
                    say("On screen: " +
                        texts.take(10).joinToString(". "))
                    waitMs = 4000L
                } else ok = false
            }
            "say" -> {
                say(step.arg)
                waitMs = 3000L
            }
            else -> ok = false
        }
        val stepLabel = step.tool.replace("_", " ") +
            if (step.arg.isNotBlank()) " ${step.arg}" else ""
        if (!ok) {
            agentStepFailed(step, steps, index, gen, goal,
                replanned, completed,
                "the action itself failed")
            return
        }
        // Verify: did the screen actually change the way the
        // step intended? say/wait/read_screen need no proof.
        handler.postDelayed({
            if (destroyed || gen != controlFlowGen) {
                return@postDelayed
            }
            val after = screenFingerprint()
            val changed = after.isNotBlank() && after != before
            val verified = when (step.tool) {
                "say", "wait", "read_screen" -> true
                "type" -> changed ||
                    after.contains(step.arg.take(24),
                        ignoreCase = true)
                "tap" -> changed ||
                    !after.contains(step.arg, ignoreCase = true)
                else -> changed
            }
            if (!verified) {
                agentStepFailed(step, steps, index, gen, goal,
                    replanned, completed,
                    "screen did not change after the step")
                return@postDelayed
            }
            showCaption(
                "Step ${index + 1}/${steps.size} verified: " +
                    stepLabel, 5000)
            executeAgentStep(steps, index + 1, gen, goal,
                replanned, completed + stepLabel)
        }, waitMs)
    }

    /**
     * A step failed or verified as no-change: replan ONCE
     * from the current screen (completed steps are not
     * repeated, dangerous taps still need his yes). A second
     * failure stops honestly where it stands.
     */
    private fun agentStepFailed(
        step: Agent.Step, steps: List<Agent.Step>,
        index: Int, gen: Int, goal: String,
        replanned: Boolean, completed: List<String>,
        why: String
    ) {
        val stepLabel = step.tool.replace("_", " ") +
            if (step.arg.isNotBlank()) " ${step.arg}" else ""
        if (replanned || Agent.stepIsDangerous(step)) {
            say("I got stuck at step ${index + 1}, the user: " +
                "$stepLabel. I stopped there — nothing " +
                "else was done.")
            captionAction(
                "Agent stopped at step ${index + 1}: " +
                    "$stepLabel failed ($why).")
            backToIdle(9000)
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        val key = Prefs.geminiKey(this)
        if (key.isBlank()) {
            say("I got stuck at step ${index + 1}, the user: " +
                "$stepLabel.")
            backToIdle(9000)
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        orbView.status = BroStatus.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        showCaption(
            "Step ${index + 1} did not verify ($why) — " +
                "replanning once…", 9000)
        val screen = XsAccessibilityService.instance
            ?.readScreenTexts(30).orEmpty()
            .map { PhoneControl.maskSecrets(it) }
        Thread {
            val newSteps = GeminiClient.planSteps(
                key, goal, screen,
                failedStep = stepLabel,
                completedSteps = completed,
                verifyNote = "Verification: $why.")
            handler.post {
                thinking = false
                if (destroyed || gen != controlFlowGen) {
                    return@post
                }
                val usable = newSteps.filter {
                    it.tool != "say" || newSteps.size == 1
                }
                if (usable.isEmpty() ||
                    (usable.size == 1 &&
                        usable[0].tool == "say")
                ) {
                    say(usable.firstOrNull()?.arg
                        ?: ("I got stuck at step " +
                            "${index + 1}, the user: $stepLabel. " +
                            "I stopped there."))
                    captionAction(
                        "Agent stopped: $stepLabel ($why), " +
                            "replan found no safe way.")
                    backToIdle(9000)
                    scheduleWake(WAKE_RESTART_MS)
                    return@post
                }
                captionAction(
                    "Replan: " + usable.joinToString(" → ") {
                        it.tool + if (it.arg.isNotBlank())
                            " ${it.arg}" else ""
                    })
                executeAgentStep(usable, 0, gen, goal,
                    replanned = true, completed = completed)
            }
        }.start()
    }

    private fun captionAction(text: String) {
        showCaption("Heard: “$lastHeardText” → $text", 7000)
    }

    private fun doTap(target: String) {
        if (sessionState != BroSessionState.ACTIVE) {
            showCaption(
                "Tap blocked — " + privacyDetail() + ".", 6000)
            return
        }
        val control = XsAccessibilityService.instance
        val tapped = control?.clickText(target)
            ?: control?.takeIf { it.clickDescription(target) }?.let { target }
        if (tapped != null) {
            captionAction("Tapped \"$tapped\".")
            say("Tapped $tapped.")
            recordHistory(lastCommandText, "Tapped $tapped.")
        } else {
            captionAction("No \"$target\" on screen.")
            say("I do not see \"$target\" on this screen${nameSuffix()}. " +
                "Say read screen and I will tell you what is here.")
        }
        backToIdle(6000)
    }

    private fun doType(textToType: String) {
        val control = XsAccessibilityService.instance
        if (control == null) {
            say("Phone control is off${nameSuffix()}.")
            return
        }
        if (LearnedMemory.looksSecret(textToType)) {
            say("That looks like a secret${nameSuffix()}. I never type " +
                "passwords, PINs or codes. Type that yourself.")
            captionAction("Refused: secret text.")
            backToIdle(7000)
            return
        }
        when (control.typeText(textToType)) {
            "ok" -> {
                captionAction("Typed \"$textToType\".")
                say("Typed it${nameSuffix()}. Say send it when you are ready — " +
                    "I will ask before sending.")
            }
            "password" -> {
                captionAction("Refused: password field.")
                say("That is a password field${nameSuffix()}. I never type " +
                    "passwords. You type that one yourself.")
            }
            else -> {
                captionAction("No text field found.")
                say("No text box here${nameSuffix()}. Tap the box first, " +
                    "or say tap, then the box name.")
            }
        }
        backToIdle(7000)
    }

    /** Ask the user's spoken yes before a dangerous/send action. */
    private fun askConfirm(label: String, action: () -> Unit) {
        pendingConfirmLabel = label
        pendingConfirmAction = action
        pendingConfirmAt = SystemClock.elapsedRealtime()
        say("Ready to $label${nameSuffix()}. Say yes to do it, " +
            "or no to cancel. I never do this without your yes.")
        showCaption("Confirm: $label? Say yes / no.", 12000)
        // Ambient listening also catches the yes; this explicit
        // listen covers tap-only mode. Delayed so the spoken
        // question is not cut off by startCommandListen.
        handler.postDelayed({
            if (pendingConfirmAction != null && !destroyed) {
                startCommandListen()
            }
        }, 5000)
    }

    /**
     * "send whatsapp to <name> saying <msg>": open WhatsApp, find
     * the chat (directly, else via search), type the message,
     * then ASK before tapping send. Any failed step stops the
     * flow with an honest caption — never a blind send.
     */
    private fun whatsAppSendFlow(name: String, message: String) {
        val gen = ++controlFlowGen
        val opened = AppCommands.openApp(this, "whatsapp")
        if (opened == null) {
            say("WhatsApp is not installed${nameSuffix()}.")
            captionAction("WhatsApp not found.")
            backToIdle(6000)
            return
        }
        markAppOpened()
        captionAction("Opening WhatsApp, finding $name…")
        say("Opening WhatsApp, finding $name.")
        handler.postDelayed({
            if (destroyed || gen != controlFlowGen) return@postDelayed
            val control = XsAccessibilityService.instance
            if (control == null) {
                say("Phone control turned off${nameSuffix()}. Stopped.")
                return@postDelayed
            }
            // Chat already visible in the list?
            if (control.clickText(name) != null) {
                captionAction("Opened chat with $name.")
                typeWhatsAppMessage(gen, name, message)
                return@postDelayed
            }
            // Else search for the name.
            val searched = control.clickDescription("search") ||
                control.clickText("search") != null
            if (!searched) {
                say("I could not find $name or the search button " +
                    "in WhatsApp${nameSuffix()}. Open the chat yourself, " +
                    "then say type, and your message.")
                captionAction("WhatsApp: $name not found, stopped.")
                backToIdle(8000)
                return@postDelayed
            }
            captionAction("Searching WhatsApp for $name…")
            handler.postDelayed({
                if (destroyed || gen != controlFlowGen) return@postDelayed
                val c = XsAccessibilityService.instance ?: return@postDelayed
                if (c.typeText(name) != "ok") {
                    say("I could not type in WhatsApp search${nameSuffix()}. Stopped.")
                    captionAction("WhatsApp search typing failed.")
                    backToIdle(8000)
                    return@postDelayed
                }
                handler.postDelayed({
                    if (destroyed || gen != controlFlowGen) return@postDelayed
                    val c2 = XsAccessibilityService.instance
                        ?: return@postDelayed
                    if (c2.clickText(name) == null) {
                        say("No chat named $name found${nameSuffix()}. " +
                            "Nothing sent.")
                        captionAction("WhatsApp: no chat \"$name\".")
                        backToIdle(8000)
                        return@postDelayed
                    }
                    captionAction("Opened chat with $name.")
                    typeWhatsAppMessage(gen, name, message)
                }, 1400)
            }, 900)
        }, 2000)
    }

    private fun typeWhatsAppMessage(gen: Int, name: String, message: String) {
        handler.postDelayed({
            if (destroyed || gen != controlFlowGen) return@postDelayed
            val control = XsAccessibilityService.instance
            if (control == null || control.typeText(message) != "ok") {
                say("I opened $name but could not type the message, " +
                    "Nothing sent.")
                captionAction("WhatsApp: typing failed, nothing sent.")
                backToIdle(8000)
                return@postDelayed
            }
            captionAction("Typed to $name: \"$message\" — waiting your yes.")
            // The send tap ALWAYS needs the user's spoken yes.
            askConfirm("send to $name on WhatsApp: \"$message\"") {
                val c = XsAccessibilityService.instance
                val tapped = c?.clickDescription("send") == true ||
                    c?.clickText("send") != null
                captionAction(
                    if (tapped) "Sent to $name on WhatsApp."
                    else "Send button not found — not sent.")
                say(
                    if (tapped) "Sent to $name${nameSuffix()}."
                    else "I could not find the send button${nameSuffix()}. " +
                        "The message is typed, tap send yourself.")
                recordHistory(
                    lastCommandText,
                    if (tapped) "Sent WhatsApp to $name."
                    else "WhatsApp to $name typed, not sent.")
                backToIdle(7000)
            }
        }, 1200)
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(
                Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            say("Accessibility settings open${nameSuffix()}. Find Bro phone " +
                "control in the list, tap it, switch it on, tap allow.")
            showCaption(
                "Steps: Bro phone control → tap → on → allow.", 10000)
        } catch (_: Exception) {
            say("I could not open accessibility settings${nameSuffix()}. " +
                "Open Settings, search accessibility, find Bro phone control.")
            showCaption("Settings → search accessibility → Bro phone control.", 10000)
        }
        backToIdle(9000)
    }

    private fun answerLocal(answer: String, topic: String) {
        lastTopic = topic
        orbView.status = BroStatus.SPEAKING
        say(answer)
        recordHistory(lastCommandText, answer)
        if (Prefs.learningOn(this)) {
            LearnedMemory.extractLocal(this, lastCommandText)
        }
        backToIdle(8000)
    }

    private fun recordHistory(user: String, xs: String) {
        if (user.isBlank() || xs.isBlank()) return
        history.add(user to xs.take(600))
        while (history.size > 12) history.removeAt(0)
    }

    /**
     * After a brain exchange: local rules first, then a Gemini
     * extraction pass (durable facts/preferences/routines/
     * corrections). Silent — caption only if something new was
     * learned, so the user sees learning happen without spam.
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


    // ---------- barge-in talk ----------
    /** Unfinished part of the current speech, from the
     *  sentence that was playing when the user cut in. */
    private fun remainingSpeechText(): String {
        if (currentSpeechSentences.isEmpty()) {
            return currentSpeechText
        }
        val index = currentSpeechSentenceIndex
            .coerceIn(0, currentSpeechSentences.lastIndex)
        return currentSpeechSentences.drop(index)
            .joinToString(" ").ifBlank { currentSpeechText }
    }

    private fun cancelBargeInListen() {
        if (!bargeInListening) return
        bargeInListening = false
        if (recognizerBusy && !listeningForCommand) {
            markSuppressError()
            muteBeepBriefly()
            try { recognizer?.cancel() } catch (_: Exception) {}
            recognizerBusy = false
        }
    }

    private fun scheduleBargeIn(gen: Int, delayMs: Long = BARGE_GUARD_MS) {
        handler.postDelayed({ startBargeInListen(gen) }, delayMs)
    }

    /** Keep the recognizer running while Bro speaks, active
     *  session only. This is the barge-in ear: partials are
     *  gated by echo/400ms/RMS before they can cut speech. */
    private fun startBargeInListen(gen: Int) {
        if (destroyed || gen != speechGen || !speaking) return
        if (sessionState != BroSessionState.ACTIVE || !screenOn) return
        if (manualListeningPaused) return
        if (accentTrainTargets.isNotEmpty()) return
        if (bargeInListening && bargeInSpeechGen == gen) return
        if (recognizerBusy) {
            // Adopt the running ambient/command session as the
            // barge-in ear instead of fighting for the mic.
            bargeInListening = true
            bargeInSpeechGen = gen
            bargeInMaxRms = -10f
            return
        }
        try {
            val r = ensureRecognizer() ?: return
            bargeInListening = true
            bargeInSpeechGen = gen
            bargeInMaxRms = -10f
            recognizerBusy = true
            wakeSessionStartedAt = SystemClock.elapsedRealtime()
            partialWakeHandled = false
            startListeningQuietly(r, listenIntent(barge = true))
        } catch (_: Exception) {
            bargeInListening = false
            recognizerBusy = false
        }
    }

    /** True if [cleanHeard] is Bro hearing himself. Contiguous
     *  fragments of the current speech and high-overlap phrases
     *  are echo; a wake-prefixed command is the user. */
    private fun isBargeEcho(
        cleanHeard: String, wakePrefixed: Boolean
    ): Boolean {
        if (cleanHeard.isBlank()) return true
        val speechClean = Comprehension.clean(currentSpeechText)
        if (speechClean.isBlank()) return isOwnEcho(cleanHeard)
        val heardWords = cleanHeard.split(" ")
            .filter { it.isNotBlank() }
        if (heardWords.size == 1) {
            return heardWords[0] in speechClean.split(" ")
        }
        if (!wakePrefixed && speechClean.contains(cleanHeard)) {
            return true
        }
        val speechWords = speechClean.split(" ").toSet()
        val content = heardWords.filter { it.length > 2 }
        if (content.size >= 3) {
            val overlap = content.count { it in speechWords }
                .toFloat() / content.size
            if (overlap >= 0.75f && !wakePrefixed) return true
        }
        return false
    }

    /** Gate for cutting in. Returns the heard phrase when it
     *  is clear user speech, null for echo/noise/fragments.
     *  Partials: stop/pause/continue, command starters and
     *  awaiting-answer words cut early; general speech needs
     *  a fuller phrase or the final result (>=2 words). */
    private fun bargeCandidate(
        raw: String, partial: Boolean
    ): String? {
        if (!speaking) return null
        if (sessionState != BroSessionState.ACTIVE) return null
        val now = SystemClock.elapsedRealtime()
        if (speechAudioStartedAt > 0L &&
            now - speechAudioStartedAt < BARGE_GUARD_MS) {
            return null // first 400ms: his own voice onset
        }
        val clean = Comprehension.clean(raw)
        if (clean.isBlank()) return null
        val (wake, rest) = splitWake(raw)
        val command = Comprehension.clean(
            if (wake && rest.isNotBlank()) rest else raw)
        val words = command.split(" ").filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        if (isBargeEcho(clean, wake) ||
            isBargeEcho(command, wake)) {
            return null
        }
        val awaitingAnswer =
            pendingConfirmAction != null ||
                pendingClarifyCandidate.isNotEmpty() ||
                pendingCorrectionHeard.isNotEmpty() ||
                pendingSmartClarify.isNotEmpty() ||
                introStage.isNotEmpty() || dictating
        val exactControl = clean in setOf(
            "stop", "stop session", "end session",
            "stop the session", "end the session",
            "pause", "pause session", "pause the session",
            "stop talking", "be quiet", "quiet", "shut up",
            "stop it", "enough", "cancel that"
        ) || command in CONTINUE_PHRASES
        val first = words.first()
        val commandStarter = first in BARGE_COMMAND_STARTERS
        val bareNav = words.size == 1 && first in setOf(
            "camera", "messages", "calculator", "browser",
            "home", "back", "recents", "pause", "continue"
        )
        val rmsGate = when {
            exactControl || bareNav || awaitingAnswer ->
                BARGE_RMS_FINAL
            commandStarter -> BARGE_RMS_COMMAND
            partial -> BARGE_RMS_GENERAL_PARTIAL
            else -> BARGE_RMS_FINAL
        }
        if (bargeInMaxRms < rmsGate) return null
        if (partial && awaitingAnswer) {
            // Yes/no/skip and a name can cut in early. Dictation,
            // corrections, favourite-apps lists and clarify
            // answers wait for the final phrase so the rest of
            // the user's words are not cancelled with the mic.
            val earlyAnswer = clean in setOf(
                "yes", "yeah", "yep", "ok", "okay", "no",
                "nope", "skip", "later", "not now"
            ) || introStage == "name"
            if (!earlyAnswer && !exactControl) return null
        }
        if (partial && !exactControl && !awaitingAnswer &&
            words.last() in setOf(
                "the", "a", "an", "to", "of", "for", "with",
                "about", "and", "or", "my", "your", "is",
                "are", "was", "were"
            )) {
            return null // phrase still arriving
        }
        return when {
            exactControl -> raw.trim()
            awaitingAnswer -> raw.trim()
            bareNav -> raw.trim()
            commandStarter && words.size >= 2 -> raw.trim()
            wake && words.size >= 2 -> raw.trim()
            partial && words.size >= 5 -> raw.trim()
            !partial && words.size >= 2 -> raw.trim()
            else -> null
        }
    }

    /** Keep unfinished answer + interruption in history so
     *  "no, the other one" and "continue" have context. */
    private fun captureInterrupted(heard: String) {
        val unfinished = remainingSpeechText()
        val clean = Comprehension.clean(heard)
        // Pause keeps the cut answer for continue after
        // Resume; only ending the session clears it.
        val sessionControl = clean in setOf(
            "stop", "stop session", "end session",
            "stop the session", "end the session"
        )
        if (unfinished.isNotBlank() && !sessionControl &&
            speaking) {
            interruptedAnswer = unfinished
            interruptedQuestion = currentSpeechQuestion
            interruptedAt = System.currentTimeMillis()
            recordHistory(
                heard, "[Interrupted] $unfinished")
        }
        // A clear new command supersedes a pending yes/no.
        if (pendingConfirmAction != null &&
            clean !in setOf("yes", "no", "yeah", "yep", "nope")
        ) {
            pendingConfirmAction = null
            pendingConfirmLabel = ""
        }
        brainGen++ // stale brain answer must not speak over this
        thinking = false
        controlFlowGen++
    }

    /** User cut in: stop speech instantly, route the new
     *  command/question through the normal path. */
    private fun handleBargeIn(heard: String) {
        val gen = speechGen
        if (bargeInHandledGen == gen) return
        bargeInHandledGen = gen
        captureInterrupted(heard)
        cancelBargeInListen()
        listeningForCommand = false
        stopSpeaking()
        showCaption(
            "Interrupted — Heard: “$heard”", 6000)
        onHeard(listOf(heard), vettedBarge = true)
    }

    /** Stop whichever voice is talking (Edge or phone). */
    private fun stopSpeaking() {
        speechGen++ // stale TTS/cloud callbacks must not re-queue or unmute wake
        cancelBargeInListen()
        if (::edgeTts.isInitialized) edgeTts.stop()
        tts?.stop()
        speaking = false
        speechAudioStartedAt = 0L
        if (::orbView.isInitialized) orbView.speechLevel = 0f
    }

    private fun say(text: String, force: Boolean = false) {
        // Dedupe: identical text within 30s is spam (wake loop hearing
        // himself, service restart, double callbacks) — say it once.
        // Force is for "continue" resuming a cut answer.
        val now = SystemClock.elapsedRealtime()
        if (!force && text == lastSayText &&
            now - lastSayAt < SAY_DEDUPE_MS) return
        lastSayText = text
        lastSayAt = now
        // Single speech queue: new speech cancels previous.
        stopSpeaking()
        val gen = ++speechGen
        // Caption always Heard: "…" then the action/answer.
        val heardRecent = lastHeardText.isNotBlank() &&
            SystemClock.elapsedRealtime() - lastHeardAt < 20000L &&
            !text.startsWith("Heard:")
        val understoodDiffers = lastUnderstoodText.isNotBlank() &&
            Comprehension.clean(lastHeardText) != lastUnderstoodText
        showCaption(
            if (heardRecent && understoodDiffers) {
                "Heard: “$lastHeardText” → understood: " +
                    "“$lastUnderstoodText”\n$text"
            } else if (heardRecent) {
                "Heard: “$lastHeardText”\n$text"
            } else text,
            8000)
        speaking = true
        speakingSince = SystemClock.elapsedRealtime()
        speechAudioStartedAt = 0L
        bargeInMaxRms = -10f
        currentSpeechText = text
        currentSpeechSentences =
            VoiceHelper.sentences(VoiceHelper.cleanForSpeech(text))
        currentSpeechSentenceIndex = 0
        currentSpeechQuestion =
            lastCommandText.ifBlank { lastHeardText }
        // Waveform sync estimate: vowel density ~ syllable energy.
        val vowels = text.count { it.lowercaseChar() in "aeiou" }
        orbView.speechLevel =
            (0.35f + vowels.toFloat() / maxOf(1, text.length))
                .coerceIn(0.3f, 1f)
        handler.removeCallbacks(wakeRunnable)
        broWake?.stop() // Bixby ear must not hear Bro himself
        // Voice (2026-12-21): Edge Andrew ONLY. Gemini cloud
        // voice removed; phone TTS emergency only if Edge fails.
        speakWithEdge(text, gen)
        // Barge-in ear: in an active session the recognizer
        // keeps listening while Bro speaks so the user can
        // cut in. Echo/400ms/RMS gates stop self-interruption.
        if (sessionState == BroSessionState.ACTIVE && screenOn) {
            scheduleBargeIn(gen)
        }
    }

    private fun onVoiceStarted(gen: Int) {
        if (gen == speechGen) {
            if (speechAudioStartedAt == 0L) {
                speechAudioStartedAt =
                    SystemClock.elapsedRealtime()
            }
            if (!listeningForCommand) {
                orbView.status = BroStatus.SPEAKING
            }
            // Audio is really playing now: make sure the
            // barge-in ear is up for this speech.
            if (sessionState == BroSessionState.ACTIVE &&
                screenOn && !bargeInListening) {
                scheduleBargeIn(gen, 0L)
            }
        }
    }

    private fun onVoiceDone(gen: Int) {
        if (gen != speechGen) return // replaced; not ours
        speaking = false
        speechAudioStartedAt = 0L
        // Barge-in recognizer may be mid-phrase from the user
        // speaking at the end: hand it over as the ambient
        // session instead of cancelling their words.
        if (bargeInListening && recognizerBusy &&
            !listeningForCommand) {
            bargeInListening = false
        } else {
            cancelBargeInListen()
        }
        // Introduction / confirmation / clarification answers:
        // open an explicit listen so tap-only users can reply.
        if ((introStage.isNotEmpty() ||
                pendingConfirmAction != null ||
                pendingClarifyCandidate.isNotEmpty() ||
                pendingCorrectionHeard.isNotEmpty()) &&
            !destroyed
        ) {
            handler.postDelayed({
                if (!destroyed && !speaking && !thinking &&
                    !listeningForCommand
                ) {
                    startCommandListen()
                }
            }, 400)
            return
        }
        refreshListeningVisual()
        if (sessionState == BroSessionState.ACTIVE) {
            sessionPrompt()
            scheduleWake(WAKE_RESTART_MS)
        } else {
            updateSessionUi()
        }
    }

    /** Edge Andrew, his only voice (free, no key/quota, needs
     *  internet). Phone TTS only if Edge fails; exact reason
     *  shown once. */
    private fun speakWithEdge(text: String, gen: Int) {
        speaking = true
        handler.removeCallbacks(wakeRunnable)
        edgeTts.speak(
            voiceName = Prefs.edgeVoiceName(this),
            text = text,
            onStart = { onVoiceStarted(gen) },
            onDone = { onVoiceDone(gen) },
            onSentence = { index, _ ->
                if (gen == speechGen) {
                    currentSpeechSentenceIndex = index
                    if (speechAudioStartedAt == 0L) {
                        speechAudioStartedAt =
                            SystemClock.elapsedRealtime()
                    }
                }
            },
            onFallback = { rest, why ->
                if (gen != speechGen) return@speak
                if (!edgeErrorShown) {
                    edgeErrorShown = true
                    showCaption(
                        "Edge voice failed — $why. Using phone emergency voice.",
                        8000
                    )
                }
                if (rest.isNotBlank()) {
                    currentSpeechText = rest
                    currentSpeechSentences = VoiceHelper.sentences(
                        VoiceHelper.cleanForSpeech(rest))
                    currentSpeechSentenceIndex = 0
                    speechAudioStartedAt = 0L
                    speakWithPhone(rest, gen)
                } else onVoiceDone(gen)
            }
        )
    }

    private fun speakWithPhone(text: String, gen: Int = speechGen) {
        val engine = tts
        if (ttsReady && engine != null) {
            speaking = true
            handler.removeCallbacks(wakeRunnable)
            VoiceHelper.apply(engine, Prefs.voiceName(this))
            orbView.status = BroStatus.SPEAKING
            VoiceHelper.speak(engine, text, "bro-$gen")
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
                    val parts = utteranceId?.split("-")
                    val gen = parts?.getOrNull(1)?.toIntOrNull()
                    val index = parts?.getOrNull(2)?.toIntOrNull()
                    handler.post {
                        if (gen == speechGen) {
                            if (speechAudioStartedAt == 0L) {
                                speechAudioStartedAt =
                                    SystemClock.elapsedRealtime()
                            }
                            if (index != null) {
                                currentSpeechSentenceIndex = index
                            }
                            if (sessionState ==
                                BroSessionState.ACTIVE &&
                                screenOn && !bargeInListening
                            ) {
                                scheduleBargeIn(gen, 0L)
                            }
                        }
                        if (!listeningForCommand) {
                            orbView.status = BroStatus.SPEAKING
                        }
                    }
                }
                override fun onDone(utteranceId: String?) {
                    // Only the CURRENT speech generation may settle state /
                    // reopen the wake loop. Stale sentence callbacks from a
                    // replaced utterance must not re-queue listening over
                    // his own voice (that fed the repeat/spam loop).
                    val gen = utteranceId?.removePrefix("bro-")
                        ?.substringBefore("-")?.toIntOrNull()
                    if (gen == speechGen && engine.isSpeaking.not()) {
                        handler.post { onVoiceDone(gen) }
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    val gen = utteranceId?.removePrefix("bro-")
                        ?.substringBefore("-")?.toIntOrNull()
                    if (gen != speechGen) return
                    handler.post { onVoiceDone(gen) }
                }
            })
            ttsReady = true
        }
    }

    // ---------- voice in / wake word ----------

    /**
     * Silence the recognizer's start/end beep (the random voice/beep
     * the user heard each time the mic reopened) while always-listen
     * stays ON. Strongest safe suppression: mute STREAM_SYSTEM and
     * STREAM_NOTIFICATION (the streams recognizer beeps use) for 1s
     * around each mic start/end, then restore their exact prior
     * mute states. STREAM_RING is deliberately never touched, so
     * calls still ring. A stream the user already had muted stays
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

    /** Claude Speech.kt: prefer Google's recogniser
     *  component explicitly — the default on Samsung can
     *  resolve to a weaker engine. Falls back to default. */
    private fun googleRecognizerComponent(): ComponentName? =
        try {
            packageManager.queryIntentServices(
                Intent(
                    android.speech.RecognitionService
                        .SERVICE_INTERFACE), 0)
                .map {
                    ComponentName(
                        it.serviceInfo.packageName,
                        it.serviceInfo.name)
                }
                .firstOrNull {
                    it.packageName ==
                        "com.google.android.googlequicksearchbox"
                }
        } catch (_: Exception) {
            null
        }

    /** Single recognizer instance, reused for tap-to-talk and wake word. */
    private fun ensureRecognizer(): SpeechRecognizer? {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return null
        if (recognizer == null) {
            recognizer = googleRecognizerComponent()?.let {
                SpeechRecognizer.createSpeechRecognizer(this, it)
            } ?: SpeechRecognizer.createSpeechRecognizer(this)
            recognizer?.setRecognitionListener(listener)
        }
        return recognizer
    }

    /**
     * Command and wake listen: partial results on, ONLINE recognizer
     * allowed. EXTRA_PREFER_OFFLINE was the wake killer: with no
     * offline English model downloaded, wake sessions errored out
     * instantly and never heard anything, while tap-to-talk (online)
     * worked — exactly the user's "only hears me if I tap him".
     */
    private val autoLangTags =
        listOf("en-US", "en-GB", "ar-MA", "fr-FR")

    private fun currentListenTag(): String {
        val lang = Prefs.listenLanguage(this)
        return if (lang == Prefs.ListenLanguage.AUTO) {
            autoLangTags[autoLangIndex % autoLangTags.size]
        } else lang.tag
    }

    /** AUTO only: speech was heard but nothing matched, so try
     *  the next language next session. Silent cycles (low RMS)
     *  never rotate — always-hear must stay stable. */
    private fun rotateListenLanguageIfAuto(reason: String) {
        if (Prefs.listenLanguage(this) != Prefs.ListenLanguage.AUTO) return
        // Command-listen only. Ambient wake NEVER rotates:
        // rotating en-US -> en-GB -> ar-MA -> fr-FR after every
        // loud no-match is why "Bro" kept missing (2026-12-21
        // screenshot: "Trying listening in en-US (no match)").
        autoLangIndex = (autoLangIndex + 1) % autoLangTags.size
        val tag = autoLangTags[autoLangIndex]
        val name = when (tag) {
            "en-GB" -> "English (UK)"
            "ar-MA" -> "Arabic"
            "fr-FR" -> "French"
            else -> "English (US)"
        }
        showCaption(
            "Command not matched — trying $name ($tag) next. " +
                "Say \"listen in english\" to pin English.", 4000)
    }

    private fun listenIntent(
        wake: Boolean = false, barge: Boolean = false
    ): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            // the user's accent: language from settings / voice
            // ("listen in arabic"), AUTO rotates on failure.
            // Ambient wake is pinned to en-US: "Bro" is an
            // English wake name, and AUTO rotation away from
            // English made him deaf to it. The command listen
            // after wake still honours the language setting.
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE,
                if (wake) "en-US" else currentListenTag())
            if (!wake &&
                Prefs.listenLanguage(this@OverlayService) ==
                Prefs.ListenLanguage.AUTO
            ) {
                putExtra(
                    "android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES",
                    autoLangTags.filter { it != currentListenTag() }
                        .toTypedArray()
                )
            }
            sessionMaxRms = -10f
            // Partial ON even for wake: catch the wake word early instead of
            // waiting for the recognizer to finish the whole phrase.
            // Offline recognizer only when the user turned it on
            // AFTER downloading offline English (settings
            // guidance). Default off: prefer-offline with no
            // pack was the wake killer.
            if (Prefs.offlineRecognizer(this@OverlayService)) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // Top-8 alternatives + confidence: judge() re-ranks
            // them with app/command vocabulary, so a clear
            // "open instagram" alternative beats a garbled top.
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 10)
            // Vocabulary bias where the recognizer supports it
            // (Android 13+; ignored harmlessly below that, the
            // re-rank in judge() covers older phones).
            putExtra(
                "android.speech.extra.BIASING_STRINGS",
                arrayListOf(
                    "Bro", "open Instagram", "open WhatsApp",
                    "open YouTube", "open TikTok", "scroll down",
                    "scroll up", "close Instagram", "go home",
                    "read screen", "open camera", "open messages",
                    "timer", "remind me", "weather", "battery",
                    "yes", "no", "open Instagram and scroll down")
            )
            // Do not cut speech early: long silence tolerance,
            // especially for commands with a pause mid-phrase
            // ("open instagram … and scroll down").
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (wake || barge) 1600L else 3200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (wake || barge) 1200L else 2600L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                if (wake || barge) 5000L else 9000L)
        }

    private fun listenMode(): Prefs.ListenMode = Prefs.listenMode(this)
    private fun alwaysHear(): Boolean =
        listenMode() == Prefs.ListenMode.ALWAYS_HEAR
    private fun bixbyWakeMode(): Boolean =
        listenMode() == Prefs.ListenMode.BIXBY_WAKE

    /** Offline wake ear usable right now (model present and
     *  not in its post-failure fallback window). */
    private fun bixbyEarUsable(): Boolean =
        // Inside an active session Bro listens continuously
        // for plain commands; the wake-only ear never gates
        // session navigation.
        sessionState != BroSessionState.ACTIVE &&
            bixbyWakeMode() && BroWake.isInstalled(this) &&
            SystemClock.elapsedRealtime() >= broWakeFailedUntil

    /** Bixby mode but offline ear not usable (model not
     *  downloaded yet, or ear failed): Bro must work NOW,
     *  no download first. Fallback = always-hear while the
     *  screen is on, so "Bro", "Bro, open WhatsApp" and
     *  plain commands all work immediately. Downloading the
     *  model only adds offline + screen-off ears and lower
     *  battery. (Wake-only fallback missed "Bro" whenever
     *  the recognizer heard Noah/Nora/no va.) */
    private fun bixbyFallback(): Boolean =
        bixbyWakeMode() && !bixbyEarUsable()
    private fun effectiveAlwaysHear(): Boolean =
        sessionState == BroSessionState.ACTIVE ||
            alwaysHear() || bixbyFallback()

    private fun lowBatteryMode(): Boolean =
        listenMode() != Prefs.ListenMode.TAP_ONLY

    /**
     * Should ambient listening be running right now? Always-hear
     * / wake-x: as long as the screen is on (the user's rule
     * 2026-12-18). Bixby wake: screen on OR off (his toggle),
     * but only with the offline model — the recognizer fallback
     * never loops with the screen off. Other stops: tap-stop,
     * spoken "sleep", his own speaking (callers/watchdog),
     * tap-only, voice enrollment, low battery unplugged
     * (<=10% screen on, <=20% screen off).
     */
    private fun shouldAmbientListen(): Boolean {
        // Session is the privacy gate: no ambient microphone
        // while off/paused, whatever the hearing setting says.
        // Inside an active session Bro listens continuously
        // for plain commands (no wake word needed).
        if (destroyed || manualListeningPaused) return false
        if (sessionState != BroSessionState.ACTIVE) return false
        if (!screenOn) return false
        if (wakePausedUntil > SystemClock.elapsedRealtime()) {
            return false
        }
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
        if (!::orbView.isInitialized || destroyed) return
        orbView.status = when {
            speaking -> BroStatus.SPEAKING
            thinking -> BroStatus.THINKING
            sessionState == BroSessionState.PAUSED ->
                BroStatus.PAUSED
            sessionState == BroSessionState.OFF -> BroStatus.IDLE
            listeningForCommand -> BroStatus.LISTENING
            wakePausedUntil > SystemClock.elapsedRealtime() &&
                !manualListeningPaused -> BroStatus.PAUSED
            shouldAmbientListen() -> BroStatus.LISTENING
            else -> BroStatus.IDLE
        }
        orbView.detail = privacyDetail()
    }

    /** Resume ambient listening NOW (screen-on, settings, charge). */
    private fun resumeListeningNow(showCaption: Boolean = false) {
        if (destroyed) return
        handler.removeCallbacks(wakeRunnable)
        refreshListeningVisual()
        if (!shouldAmbientListen() || speaking || thinking ||
            listeningForCommand || recognizerBusy
        ) return
        if (showCaption && screenOn &&
            sessionState == BroSessionState.ACTIVE
        ) {
            sessionPrompt()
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
        maybeLowBatteryWarning()
        if (sessionState == BroSessionState.ACTIVE &&
            screenOn && !batteryGateOk()
        ) {
            pauseSession(reason = "battery low", speak = false)
            showCaption(
                "Session paused — battery low. Mic paused · " +
                    "Screen paused. Plug in, then tap the orb.",
                7000)
            return
        }
        if (shouldAmbientListen() && !speaking && !thinking &&
            !listeningForCommand && !recognizerBusy &&
            broWake?.isRunning != true
        ) {
            handler.removeCallbacks(wakeRunnable)
            startWakeListen()
        }
        if (!shouldAmbientListen() || speaking || thinking ||
            listeningForCommand
        ) {
            broWake?.stop()
        }
        if (speaking && sessionState == BroSessionState.ACTIVE &&
            screenOn && !recognizerBusy && !bargeInListening &&
            accentTrainTargets.isEmpty()
        ) {
            scheduleBargeIn(speechGen, 0L)
        }
        syncWakeLock()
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
        if (sessionState != BroSessionState.ACTIVE) return true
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
        // Screen-off Bixby ear pauses earlier (20%) so it can
        // never drain the phone overnight unplugged.
        val floor = LOW_BATTERY_MIN_PCT
        return level * 100 / scale > floor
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
        if (sessionState != BroSessionState.ACTIVE) {
            // Session off/paused: microphone stays off.
            cancelWakeSession()
            updateSessionUi()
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

    private fun cancelRecognizerSession() {
        bargeInListening = false
        if (!listeningForCommand && recognizerBusy) {
            markSuppressError()
            muteBeepBriefly() // silence the end-of-listen beep too
            try { recognizer?.cancel() } catch (_: Exception) {}
            recognizerBusy = false
        }
    }

    /** Stop whichever ambient ear is running (recognizer loop
     *  and/or the Bixby offline wake ear). */
    private fun cancelWakeSession() {
        cancelRecognizerSession()
        broWake?.stop()
        syncWakeLock()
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
            bargeInListening = false
        }
    }

    /** Explicit command listen (tap-only, bare wake word, clarification). */
    private fun startCommandListen() {
        if (sessionState != BroSessionState.ACTIVE) {
            showCaption(
                if (sessionState == BroSessionState.PAUSED) {
                    "Session paused — Mic paused · Screen " +
                        "paused. Tap the orb to resume."
                } else {
                    "Session off — Mic off · Screen off. " +
                        "Tap Start session."
                },
                6000)
            updateSessionUi()
            refreshListeningVisual()
            return
        }
        manualListeningPaused = false
        handler.removeCallbacks(wakeRunnable)
        broWake?.stop() // command recognizer owns the mic alone
        syncWakeLock()
        stopSpeaking()
        listeningForCommand = true
        orbView.status = BroStatus.LISTENING
        orbView.micLevel = 0f
        showCaption(
            when {
                testHearingPending -> "Say: open WhatsApp"
                introStage.isNotEmpty() ->
                    "Listening — your answer, or say skip."
                pendingConfirmAction != null ->
                    "Listening — say yes or no."
                dictating ->
                    "Dictating — say stop dictation to finish."
                else ->
                    "Listening — What would you like to do?\n" +
                        privacyDetail() +
                        " · Say stop to end session."
            }, 0)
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
        bargeInListening = false
        listeningForCommand = false
        orbView.micLevel = 0f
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
        if (bixbyEarUsable()) {
            // Bixby ear: offline keyword spotter owns the mic
            // until "Bro", then the command recognizer opens.
            cancelRecognizerSession()
            if (broWake?.isRunning != true) {
                if (System.currentTimeMillis() -
                    Prefs.wakeSessionAt(this) > 30000L
                ) {
                    Prefs.setWakeSessionAt(
                        this, System.currentTimeMillis())
                }
                broWake?.start()
            }
            syncWakeLock()
            refreshListeningVisual()
            return
        }
        if (bixbyWakeMode() && screenOn &&
            !BroWake.isInstalled(this) && !bixbyModelNoticeShown
        ) {
            bixbyModelNoticeShown = true
            showCaption(
                "Bro ready NOW, screen on — say \"Bro, open " +
                    "WhatsApp\". No download needed; the wake " +
                    "model in settings only adds screen-off ears.",
                9000)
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

    /** Offline ear heard "Bro": chime, then command listen —
     *  the Bixby move. Mic is already free (engine released it
     *  before this callback). */
    private fun onBroWakeHeard() {
        if (destroyed || manualListeningPaused ||
            sessionState != BroSessionState.ACTIVE
        ) return
        if (speaking || thinking || listeningForCommand) {
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        Prefs.setWakeHeardAt(this, System.currentTimeMillis())
        lastHeardText = Prefs.assistantName(this)
        lastHeardAt = SystemClock.elapsedRealtime()
        try {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 55)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 140)
            handler.postDelayed({ tone.release() }, 400)
        } catch (_: Exception) {}
        showCaption(
            "${Prefs.assistantName(this)} — yes${nameSuffix()}? " +
                "Say the command.", 4000)
        handler.postDelayed({
            if (!destroyed && !speaking && !thinking) {
                startCommandListen()
            }
        }, 300)
    }

    /** Offline ear failed: fall back to the recognizer wake
     *  loop for 10 minutes (screen on), say why once. */
    private fun onBroWakeError(why: String) {
        if (destroyed) return
        Prefs.setWakeError(this, why, System.currentTimeMillis())
        broWakeFailedUntil =
            SystemClock.elapsedRealtime() + 10 * 60 * 1000L
        syncWakeLock()
        if (screenOn && !manualListeningPaused &&
            sessionState == BroSessionState.ACTIVE
        ) {
            showCaption(
                "Wake ear paused ($why). Session still " +
                    "listening — What would you like to do?",
                7000)
        }
        scheduleWake(WAKE_RESTART_MS)
        refreshListeningVisual()
    }

    /**
     * Partial wake lock ONLY while the Bixby ear runs with the
     * screen off, so the CPU does not suspend under it.
     * Released the moment the screen turns on or the ear stops.
     */
    private fun syncWakeLock() {
        val need = !destroyed && !screenOn &&
            broWake?.isRunning == true && shouldAmbientListen()
        try {
            if (need) {
                if (wakeLock == null) {
                    wakeLock = (getSystemService(POWER_SERVICE)
                        as PowerManager).newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "bro:wake").apply {
                        setReferenceCounted(false)
                    }
                }
                if (wakeLock?.isHeld != true) wakeLock?.acquire()
            } else {
                releaseWakeLock()
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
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
            orbView.micLevel = 0f
            recognizerBusy = false
            val wasBarge = bargeInListening
            bargeInListening = false
            val heard = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val scores = results
                ?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                ?.toList().orEmpty()
            onHeard(heard, scores, bargeIn = wasBarge)
        }
        override fun onError(error: Int) {
            muteBeepBriefly() // silence the end-of-listen beep too
            orbView.micLevel = 0f
            recognizerBusy = false
            val wasBarge = bargeInListening
            bargeInListening = false
                val suppressed = suppressNextError &&
                SystemClock.elapsedRealtime() <= suppressErrorUntil
            suppressNextError = false
            if (suppressed) {
                // Our own cancel(). Still keep the loop alive: the old
                // code returned here, and one stale suppress flag ate
                // a real error and killed wake until the next tap.
                if (speaking && sessionState ==
                    BroSessionState.ACTIVE && screenOn) {
                    scheduleBargeIn(speechGen, 300L)
                } else if (!listeningForCommand) {
                    scheduleWake(WAKE_RESTART_MS)
                }
                return
            }
            if (wasBarge && speaking &&
                sessionState == BroSessionState.ACTIVE && screenOn) {
                // Barge-in ear cycled/errored mid-speech: reopen
                // it, never caption over Bro's own answer.
                listeningForCommand = false
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                    error == SpeechRecognizer.ERROR_CLIENT ||
                    error == SpeechRecognizer.ERROR_AUDIO) {
                    try { recognizer?.destroy() } catch (_: Exception) {}
                    recognizer = null
                }
                scheduleBargeIn(speechGen, 800L)
                return
            }
            if (listeningForCommand) {
                // Heard speech but no match in this language:
                // AUTO tries the next language next time.
                if (sessionMaxRms > 3f) {
                    rotateListenLanguageIfAuto("no match")
                }
                val wasTest = testHearingPending
                testHearingPending = false
                listeningForCommand = false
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
                    // Ambient wake: NEVER rotate language here.
                    // Loud speech + no match used to rotate away
                    // from English, so each "Bro" made the next
                    // one harder to hear. Stay en-US, say so.
                    if (sessionMaxRms > 3f && screenOn &&
                        SystemClock.elapsedRealtime() -
                        lastWakeMissCaptionAt > 15000L
                    ) {
                        lastWakeMissCaptionAt =
                            SystemClock.elapsedRealtime()
                        showCaption(
                            "Heard sound, not \"Bro\" yet — " +
                                "listening in English. Say: " +
                                "Bro, open WhatsApp", 4000)
                    }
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
                    if (error ==
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                        error ==
                        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                    ) {
                        rotateListenLanguageIfAuto("language missing")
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
            if (rmsdB > sessionMaxRms) sessionMaxRms = rmsdB
            if ((bargeInListening || speaking) &&
                rmsdB > bargeInMaxRms) {
                bargeInMaxRms = rmsdB
            }
            // Wake-x mode: stay visually quiet until "x" is heard.
            // Always-hear shows the waveform so the user sees he hears.
            if (!listeningForCommand && !effectiveAlwaysHear()) return
            // rmsdB is roughly -2..10; normalise to 0..1 for the glow/bars.
            orbView.micLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {
            muteBeepBriefly() // end beep usually lands right after speech
            orbView.micLevel = 0f
        }
        override fun onPartialResults(partialResults: Bundle?) {
            val partials = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            if (bargeInListening && speaking) {
                // True barge-in: clear user speech cuts Edge
                // Andrew instantly and becomes the new command.
                val hit = partials.firstNotNullOfOrNull { p ->
                    bargeCandidate(p, partial = true)
                }
                if (hit != null) handleBargeIn(hit)
                return
            }
            if (listeningForCommand) {
                partials.firstOrNull()?.let { showCaption("“$it”", 0) }
                return
            }
            if (effectiveAlwaysHear()) {
                // "stop" cuts him off mid-speech, even on a partial.
                val stopHit = partials.firstOrNull {
                    it.lowercase(Locale.US).trim('.', '!', '?') in STOP_PHRASES
                }
                if (stopHit != null && speaking &&
                    bargeCandidate(stopHit, partial = true) != null) {
                    handleBargeIn(stopHit)
                    return
                }
                // Live caption of what he is hearing; act on the
                // final result so commands are not cut off early.
                if (!speaking && !thinking) {
                    partials.firstOrNull()?.let { showCaption("“$it”", 2500) }
                }
                return
            }
            // Wake-x / Bixby fallback: trigger as soon as a
            // partial clearly starts with a wake variant
            // ("Bro"/"x" alone, or wake + command).
            if (partialWakeHandled || speaking || thinking) return
            val oneWord = setOf("weather", "battery", "time",
                "date", "sleep", "notes")
            val hit = partials.firstOrNull { p ->
                val (isWake, cmd) = splitWake(p)
                isWake && (cmd.isEmpty() ||
                    cmd.split(" ").size >= 2 ||
                    Comprehension.clean(cmd) in oneWord)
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

    /** Wake word "Bro" (primary). "Nova" stays as a hidden
     *  alias; Siri/x/xs remain legacy aliases. "hey/ok Bro"
     *  plus anything is a command. Bare "Bro" wakes. Plain
     *  "Bro" followed by words only wakes when the next word
     *  starts a command, because "bro" is a common word in
     *  conversation ("bro I am late" must not wake him).
     *  Mishearings ("brow", "broh", "noah" for Nova) count
     *  ONLY bare or before a command starter. */
    private fun splitWake(text: String): Pair<Boolean, String> {
        val clean = text.trim().replace(Regex("[.,!?]"), "")
            .replace(Regex("\\s+"), " ")
        val lower = clean.lowercase(Locale.US)
        val name = Prefs.assistantName(this).lowercase(Locale.US)
        val commandStarters = setOf(
            "open", "close", "what", "weather", "timer",
            "remind", "tap", "type", "scroll", "send", "call",
            "search", "play", "turn", "tell", "set", "wake",
            "sleep", "battery", "time", "read", "write",
            "google", "email", "move", "add", "schedule",
            "dictate", "edit", "rewrite", "youtube", "stop",
            "volume", "lock", "screenshot", "remember",
            "forget", "notes", "alarm", "listen", "train")
        fun firstWord(rest: String): String =
            rest.lowercase(Locale.US).split(" ")
                .firstOrNull().orEmpty()
        // hey/ok/okay/yes + name/alias: anything after is a
        // command (or bare wake when nothing follows).
        val prefixed = listOf(
            "hey $name", "ok $name", "okay $name", "yes $name",
            "hey bro", "ok bro", "okay bro", "yes bro",
            "hey nova", "ok nova", "okay nova", "yes nova",
            "hey siri", "ok siri", "okay siri", "yes siri",
            "hey xs", "ok xs", "okay xs", "yes xs",
            "hey x", "ok x", "okay x", "yes x"
        ).distinct()
        for (v in prefixed) {
            if (lower == v) return true to ""
            if (lower.startsWith("$v "))
                return true to clean.substring(v.length).trim()
        }
        // Bare wake names.
        if (lower in setOf(name, "bro", "nova", "siri", "xs",
                "x", "x s", "ex es")) {
            return true to ""
        }
        // Name/alias + command starter.
        for (v in listOf(name, "bro", "nova", "siri", "xs",
                "x").distinct()) {
            if (lower.startsWith("$v ")) {
                val rest = clean.substring(v.length).trim()
                if (firstWord(rest) in commandStarters) {
                    return true to rest
                }
            }
        }
        // Contextual mishearings: bare, or before a command
        // starter. "brow" is a common word, so it never
        // wakes on its own in conversation.
        for (v in listOf(
            "brow", "broh", "bruh", "hey brow", "ok brow",
            "noah", "nora", "no va", "know va", "novah",
            "series", "sorry", "seeri", "siry",
            "excess", "exes", "axis", "eggs", "iks", "ex"
        )) {
            if (lower == v) return true to ""
            if (lower.startsWith("$v ")) {
                val rest = clean.substring(v.length).trim()
                if (firstWord(rest) in commandStarters) {
                    return true to rest
                }
            }
        }
        return false to clean
    }

    /** Pick the alternative that best looks like a wake/command. */
    private fun bestAlternative(alts: List<String>): String {
        if (alts.size <= 1) return alts.firstOrNull().orEmpty()
        val keywords = listOf("bro", "open", "close", "call",
            "search", "google", "remember", "sleep", "notes",
            "watch", "play", "whatsapp", "whats app", "whatsap",
            "youtube", "instagram", "tiktok", "telegram",
            "weather", "timer", "remind", "alarm", "battery",
            "time", "stop", "forget", "calculate", "tap",
            "click", "type", "write", "scroll", "send",
            "saying", "back", "home", "recents", "screen",
            "email", "calendar", "move", "schedule", "dictate",
            "dictation", "edit", "rewrite", "listen", "accent",
            "camera", "messages", "calculator", "browser",
            "select", "choose", "pause", "session")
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
        scores: List<Float> = emptyList(),
        bargeIn: Boolean = false,
        vettedBarge: Boolean = false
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
        // Exact "stop" ends the session, even mid-speech:
        // microphone off, screen session off, actions cancelled.
        if (heardLower in setOf(
                "stop", "stop session", "end session",
                "stop the session", "end the session"
            ) && !isOwnEcho(heard)
        ) {
            listeningForCommand = false
            endSession(speak = true)
            return
        }
        if (heardLower in setOf(
                "pause", "pause session", "pause the session"
            ) && !isOwnEcho(heard) &&
            sessionState == BroSessionState.ACTIVE
        ) {
            if (speaking) {
                // Keep cut answer for continue after Resume.
                val unfinished = remainingSpeechText()
                if (unfinished.isNotBlank()) {
                    interruptedAnswer = unfinished
                    interruptedQuestion = currentSpeechQuestion
                    interruptedAt = System.currentTimeMillis()
                    recordHistory(
                        heard, "[Interrupted] $unfinished")
                }
            }
            listeningForCommand = false
            pauseSession(speak = false)
            return
        }
        // "Stop talking/quiet" interrupts speech only; the
        // session stays active and listening resumes.
        if (heardLower in STOP_PHRASES && !isOwnEcho(heard)) {
            if (speaking && !vettedBarge) {
                captureInterrupted(heard)
            } else {
                controlFlowGen++
                brainGen++
            }
            pendingConfirmAction = null
            pendingConfirmLabel = ""
            introStage = ""
            dictating = false
            dictationBuffer.clear()
            stopSpeaking()
            thinking = false
            listeningForCommand = false
            pendingClarifyCandidate = ""
            pendingCorrectionHeard = ""
            if (sessionState == BroSessionState.ACTIVE) {
                sessionPrompt()
                scheduleWake(WAKE_RESTART_MS)
            } else {
                showCaption(
                    "Heard: “$heard” → Stopped. " +
                        privacyDetail() + ".",
                    3000)
                refreshListeningVisual()
            }
            return
        }
        if (bargeIn && speaking && !vettedBarge) {
            // Final result from the barge-in ear.
            val candidate = bargeCandidate(heard, partial = false)
            if (candidate == null) {
                // Echo/noise/fragment: keep Bro talking and
                // reopen the barge-in ear for the rest.
                scheduleBargeIn(speechGen, 300L)
                return
            }
            captureInterrupted(candidate)
            listeningForCommand = false
            stopSpeaking()
            showCaption(
                "Interrupted — Heard: “$candidate”", 6000)
            // Fall through and route the new phrase normally.
        } else if ((speaking || thinking) && !listeningForCommand &&
            pendingClarifyCandidate.isEmpty() &&
            pendingConfirmAction == null &&
            introStage.isEmpty() && !dictating && !vettedBarge
        ) {
            // Clear speech while Gemini is thinking (filler
            // already done) also cuts in: cancel the stale
            // answer, keep it for continue when it lands.
            val cleanHeard = Comprehension.clean(heard)
            val words = cleanHeard.split(" ")
                .filter { it.isNotBlank() }
            val clearWhileThinking = thinking && !speaking &&
                sessionState == BroSessionState.ACTIVE &&
                sessionMaxRms >= BARGE_RMS_FINAL &&
                !isOwnEcho(heard) &&
                (words.size >= 2 ||
                    words.firstOrNull() in BARGE_COMMAND_STARTERS)
            if (!clearWhileThinking) {
                if (speaking) {
                    scheduleBargeIn(speechGen, 300L)
                } else {
                    scheduleWake(WAKE_RESTART_MS)
                }
                return
            }
            brainGen++
            thinking = false
            controlFlowGen++
            recordHistory(
                heard, "[Interrupted while thinking]")
            showCaption(
                "Interrupted — Heard: “$heard”", 6000)
        }
        // Own-echo guard, with one exemption: short answers to a
        // question Bro just asked ("yes", "reply", "ignore"…) are
        // words from his own spoken question, so the echo check
        // would swallow the user's real answer after speech ends.
        // Barge-in phrases already passed the echo gate.
        val awaitingAnswer = pendingConfirmAction != null ||
            pendingClarifyCandidate.isNotEmpty() ||
            pendingCorrectionHeard.isNotEmpty() ||
            introStage.isNotEmpty() || dictating
        if (heard.isNotEmpty() && !listeningForCommand &&
            !vettedBarge && !bargeIn &&
            isOwnEcho(heard) && !(awaitingAnswer && !speaking)
        ) {
            scheduleWake(WAKE_RESTART_MS); return
        }
        if (heard.isEmpty()) {
            if (listeningForCommand) {
                listeningForCommand = false
                showCaption("I did not catch that — still listening.", 4000)
                refreshListeningVisual()
            }
            scheduleWake(WAKE_RESTART_MS)
            return
        }

        // Noise gate: near-silent ambient stray (TV/room) with
        // no wake name and no pending question = ignore quietly.
        if (Prefs.noiseGate(this) && !listeningForCommand &&
            !vettedBarge && !bargeIn &&
            sessionMaxRms < 0f && !splitWake(heard).first &&
            pendingConfirmAction == null &&
            pendingClarifyCandidate.isEmpty() &&
            pendingCorrectionHeard.isEmpty() &&
            introStage.isEmpty() && !dictating &&
            heard.split(" ").size < 3
        ) {
            if (bixbyFallback()) showCaption(
                "Heard: \"$heard\" — too quiet/noise. " +
                    "Say: Bro, open WhatsApp", 3000)
            scheduleWake(WAKE_RESTART_MS); return
        }

        // Pending phone-control confirmation: yes = do the
        // dangerous/send action, no = cancel it. Nothing sends,
        // deletes, pays or installs without this yes.
        if (pendingConfirmAction != null &&
            SystemClock.elapsedRealtime() - pendingConfirmAt < 30000L
        ) {
            val answer = Comprehension.clean(heard)
            val action = pendingConfirmAction
            val label = pendingConfirmLabel
            when (answer) {
                "yes", "yeah", "yep", "ok", "okay", "send it",
                "do it", "confirm", "correct", "right" -> {
                    pendingConfirmAction = null
                    pendingConfirmLabel = ""
                    listeningForCommand = false
                    lastHeardText = heard
                    lastHeardAt = SystemClock.elapsedRealtime()
                    showCaption("Heard: “$heard” → yes: $label.", 6000)
                    action?.invoke()
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
                "no", "nope", "wrong", "cancel", "not that",
                "do not", "dont", "don't" -> {
                    pendingConfirmAction = null
                    pendingConfirmLabel = ""
                    controlFlowGen++
                    listeningForCommand = false
                    lastHeardText = heard
                    lastHeardAt = SystemClock.elapsedRealtime()
                    say("Cancelled${nameSuffix()}. Nothing done.")
                    showCaption("Heard: “$heard” → cancelled: $label.", 6000)
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
                else -> {
                    // A different phrase does NOT confirm. Keep
                    // waiting for yes/no until expiry; do not run
                    // the new phrase over a pending send.
                    showCaption(
                        "Waiting: $label — say yes or no.", 6000)
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
            }
        } else if (pendingConfirmAction != null) {
            // Expired: never execute a stale confirmation.
            pendingConfirmAction = null
            pendingConfirmLabel = ""
        }

        // Pending clarification: yes = do the candidate (and
        // learn the mishearing). No = "what did you mean?" and
        // his next phrase is learned as the correction. A new
        // phrase instead of yes/no is treated as the correction
        // itself (he repeated it properly) — learn + do it,
        // never silently drop the clarification.
        if (pendingClarifyCandidate.isNotEmpty() &&
            SystemClock.elapsedRealtime() - pendingClarifyAt < 45000L
        ) {
            val answer = Comprehension.clean(heard)
            val candidate = pendingClarifyCandidate
            val wasHeard = pendingClarifyHeard
            when (answer) {
                "yes", "yeah", "yep", "ok", "okay", "correct",
                "right", "yes correct", "that one", "exactly",
                "yes that one" -> {
                    pendingClarifyCandidate = ""
                    listeningForCommand = false
                    if (Prefs.learningOn(this)) {
                        Comprehension.learnCorrection(this, wasHeard, candidate)
                    }
                    showCaption(
                        "Learned: “$wasHeard” = “$candidate”", 5000)
                    handleUserText(candidate, wasHeard)
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
                "no", "nope", "wrong", "not that", "not that one",
                "no wrong" -> {
                    pendingClarifyCandidate = ""
                    pendingCorrectionHeard = wasHeard
                    pendingCorrectionAt =
                        SystemClock.elapsedRealtime()
                    listeningForCommand = false
                    lastHeardText = heard
                    lastHeardAt = SystemClock.elapsedRealtime()
                    say("Okay${nameSuffix()}, what did you mean? " +
                        "Say the correct phrase.")
                    showCaption(
                        "What did you mean? Say it correct — " +
                            "I will learn it.", 10000)
                    handler.postDelayed({ startCommandListen() }, 2000)
                    return
                }
                else -> {
                    // Correction phrase: strip "no i said / i
                    // meant" lead-ins, learn heard -> this, do it.
                    pendingClarifyCandidate = ""
                    val corrected = answer
                        .removePrefix("no i said ")
                        .removePrefix("no i meant ")
                        .removePrefix("i meant ")
                        .removePrefix("i mean ")
                        .removePrefix("no ")
                        .trim()
                    if (corrected.isNotBlank() &&
                        Prefs.learningOn(this)
                    ) {
                        Comprehension.learnCorrection(
                            this, wasHeard, corrected)
                        showCaption(
                            "Learned: “$wasHeard” = “$corrected”",
                            5000)
                    }
                    listeningForCommand = false
                    handleUserText(corrected, heard)
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
            }
        } else if (pendingClarifyCandidate.isNotEmpty()) {
            pendingClarifyCandidate = "" // expired, never act stale
        }

        // Pending correction ("what did you mean?"): this phrase
        // IS the correction — learn heard -> correction, do it.
        if (pendingCorrectionHeard.isNotEmpty() &&
            SystemClock.elapsedRealtime() - pendingCorrectionAt < 45000L
        ) {
            val wasHeard = pendingCorrectionHeard
            pendingCorrectionHeard = ""
            val corrected = Comprehension.clean(heard)
                .removePrefix("i meant ")
                .removePrefix("i mean ")
                .trim()
            listeningForCommand = false
            if (corrected.isNotBlank() && Prefs.learningOn(this)) {
                Comprehension.learnCorrection(this, wasHeard, corrected)
                showCaption(
                    "Learned: “$wasHeard” = “$corrected”", 5000)
            }
            handleUserText(corrected, heard)
            scheduleWake(WAKE_RESTART_MS)
            return
        } else if (pendingCorrectionHeard.isNotEmpty()) {
            pendingCorrectionHeard = ""
        }

        // First-run introduction answer (name / favourite
        // apps): consume before wake-strip/stray filters so a
        // bare name or app list still counts.
        if (introStage.isNotEmpty()) {
            val answer = splitWake(heard).second.ifBlank { heard }
            if (handleIntroAnswer(answer)) {
                listeningForCommand = false
                scheduleWake(WAKE_RESTART_MS)
                return
            }
        }

        // Dictation mode: collect phrases until stop
        // dictation (plain "stop" was handled above and
        // cancels dictation without typing).
        if (dictating) {
            listeningForCommand = false
            handleDictationPhrase(
                splitWake(heard).second.ifBlank { heard })
            return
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
        // Keep alternatives and confidence scores aligned:
        // dropping a blank alt must drop its score too, or
        // judge() reads another phrase's confidence.
        val paired = strippedAlts.mapIndexed { i, alt ->
            alt to strippedScores.getOrNull(i)
        }.filter { it.first.isNotBlank() }
        val commandAlts = paired.map { it.first }
        val commandScores = paired.mapNotNull { it.second }

        // Bare wake name ("Bro", alias Siri/x/xs) -> "Yes${nameSuffix()}?"
        // then listen for the command.
        if (commandAlts.isEmpty() && anyWake) {
            listeningForCommand = false
            Prefs.setWakeHeardAt(this, System.currentTimeMillis())
            wakeBackoffMs = WAKE_RESTART_MS
            lastHeardText = heard
            lastHeardAt = SystemClock.elapsedRealtime()
            say("Yes${greetingName()}?")
            showCaption(
                "${Prefs.assistantName(this)} — Yes${greetingName()}? " +
                    "Say the command.", 4000)
            handler.postDelayed({ startCommandListen() }, 1400)
            return
        }
        if (commandAlts.isEmpty()) {
            scheduleWake(WAKE_RESTART_MS); return
        }

        // Accent training repeat: learn it raw, never route it
        // as a command (saying "open whatsapp" in training must
        // not open WhatsApp). Stop/cancel ends training.
        if (accentTrainTargets.isNotEmpty()) {
            listeningForCommand = false
            if (Comprehension.clean(heard) in setOf(
                    "stop", "cancel", "stop training", "enough"
                )
            ) {
                accentTrainTargets = emptyList()
                say("Accent training stopped${nameSuffix()}. " +
                    "What I learned stays saved.")
                scheduleWake(WAKE_RESTART_MS)
                return
            }
            handleAccentTrainRepeat(commandAlts[0])
            return
        }

        val wasTap = listeningForCommand
        if (!wasTap) {
            if (!effectiveAlwaysHear() && !anyWake) {
                // Wake modes: only react to "Bro …" / "x …"
                scheduleWake(WAKE_RESTART_MS); return
            }
            // Always-hear: single stray word = noise, show only.
            val topWords = commandAlts[0].split(" ").filter { it.isNotBlank() }
            val oneWordCommands = setOf(
                "sleep", "notes", "weather", "battery",
                "time", "date", "reminders", "timers", "hi", "hello",
                "camera", "messages", "calculator", "browser",
                "home", "back", "recents", "scroll", "pause",
                "continue",
                // Feedback on the last brain answer.
                "wrong", "incorrect"
            )
            val answeringClarify = pendingSmartClarify.isNotBlank() &&
                SystemClock.elapsedRealtime() -
                    pendingSmartClarifyAt < 90_000
            if (effectiveAlwaysHear() && !anyWake && topWords.size < 2 &&
                !answeringClarify &&
                Comprehension.clean(commandAlts[0]) !in oneWordCommands
            ) {
                // Never silently ignore: a near-miss command word
                // ("wether") falls through to judge() and gets a
                // captioned "did you mean weather?"; anything
                // else is captioned as not understood.
                if (Comprehension.candidateFor(
                        this, commandAlts[0]) == null
                ) {
                    showCaption(
                        "Heard: “$heard” — not clear. " +
                            "Say: Bro, then the command.", 3000)
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
            }
        }
        listeningForCommand = false
        Prefs.setWakeHeardAt(this, System.currentTimeMillis())
        wakeBackoffMs = WAKE_RESTART_MS

        // Claude CommandParser + CommandFlow: the narrow
        // open/scroll grammar runs the verified flow
        // directly (ready-wait, orb pass-through, shifted-
        // label verdict). Ask = rival app / low similarity
        // -> existing did-you-mean. Other -> judge below,
        // unchanged. No accessibility service -> fall
        // through to the existing verified path.
        val flowSvc = XsAccessibilityService.instance
        if (flowSvc != null) {
            val parsed = CommandParser.parse(
                commandAlts,
                if (commandScores.size == commandAlts.size) {
                    commandScores.toFloatArray()
                } else null,
                AppCommands.launcherLabelPackages(this))
            when (parsed) {
                is BroHeard.Run -> {
                    commandGen++
                    lastHeardText = heard
                    lastHeardAt =
                        SystemClock.elapsedRealtime()
                    lastCommandText = commandAlts[0]
                    showCaption("Heard: “$heard”", 5000)
                    if (parsed.app != null) {
                        markAppOpened()
                        captionAction(
                            "Opening ${parsed.label}…")
                    }
                    val flow = CommandFlow(
                        flowSvc,
                        passThrough = { on ->
                            setOrbPassThrough(on)
                        },
                        say = { line -> say(line) },
                        onDone = { line ->
                            captionAction(line)
                            recordHistory(lastCommandText, line)
                            updateOverlayVisibility()
                            backToIdle(5000)
                        })
                    commandFlow = flow
                    flow.run(parsed)
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
                is BroHeard.Ask -> {
                    pendingClarifyHeard = heard
                    pendingClarifyCandidate =
                        "open " + parsed.label +
                            when (parsed.cmd.scrollUp) {
                                true -> " and scroll up"
                                false -> " and scroll down"
                                null -> ""
                            }
                    pendingClarifyAt =
                        SystemClock.elapsedRealtime()
                    lastHeardText = heard
                    lastHeardAt =
                        SystemClock.elapsedRealtime()
                    val niceLabel = parsed.label
                        .replaceFirstChar { it.uppercase() }
                    say(
                        "I heard \"$heard\" — did you mean " +
                            "open $niceLabel? Say yes or no.")
                    showCaption(
                        "Heard: “$heard” → did you mean " +
                            "$niceLabel? Yes / no", 10000)
                    handler.postDelayed({
                        if (pendingClarifyCandidate
                                .isNotEmpty() && !destroyed
                        ) {
                            startCommandListen()
                        }
                    }, 2200)
                    return
                }
                BroHeard.Other -> Unit // judge below
            }
        }

        when (val verdict = Comprehension.judge(
            this, commandAlts,
            if (commandScores.size == commandAlts.size) {
                commandScores
            } else emptyList(),
            lastTopic
        )) {
            is Comprehension.Verdict.Act -> {
                handleUserText(verdict.text, heard)
                scheduleWake(WAKE_RESTART_MS)
            }
            is Comprehension.Verdict.Clarify -> {
                pendingClarifyHeard = verdict.heard
                pendingClarifyCandidate = verdict.candidate
                pendingClarifyAt = SystemClock.elapsedRealtime()
                lastHeardText = verdict.heard
                lastHeardAt = SystemClock.elapsedRealtime()
                showCaption(
                    "Heard: “${verdict.heard}” — did you mean " +
                        "“${verdict.candidate}”? Yes / no.", 10000)
                // Speak the question only when the user addressed
                // him (tap/wake/multi-word); a stray near-miss
                // word gets the caption + a pending yes/no, so
                // TV noise never makes Bro talk — but it is
                // never silently ignored either.
                val addressedClarify = wasTap || anyWake ||
                    verdict.heard.split(" ").size >= 2
                if (addressedClarify) {
                    say("I heard \"${verdict.heard}\" — did you " +
                        "mean \"${verdict.candidate}\"? " +
                        "Say yes or no.")
                    handler.postDelayed({
                        if (pendingClarifyCandidate.isNotEmpty() &&
                            !destroyed) {
                            startCommandListen()
                        }
                    }, 2200)
                } else {
                    scheduleWake(WAKE_RESTART_MS)
                }
            }
            is Comprehension.Verdict.SayAgain -> {
                lastHeardText = verdict.heard.ifBlank { heard }
                lastHeardAt = SystemClock.elapsedRealtime()
                // Speak only when the user clearly addressed him (tap,
                // wake word, or a multi-word phrase) — always-hear
                // background noise gets a caption, not a voice.
                val addressed = wasTap || anyWake ||
                    verdict.heard.split(" ").size >= 2
                if (addressed) {
                    pendingCorrectionHeard =
                        verdict.heard.ifBlank { heard }
                    pendingCorrectionAt =
                        SystemClock.elapsedRealtime()
                    say("I heard \"${verdict.heard}\", but I do " +
                        "not understand. What did you mean?")
                    showCaption(
                        "Not understood — what did you mean? " +
                            "Say it correct, I learn it.", 10000)
                    handler.postDelayed({ startCommandListen() }, 2600)
                } else {
                    showCaption("Heard: “${verdict.heard}” — not clear.", 3000)
                    scheduleWake(WAKE_RESTART_MS)
                }
            }
        }
    }
}
