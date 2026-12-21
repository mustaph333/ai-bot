package com.jinxxs.phonecat

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.Manifest
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.telecom.TelecomManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.net.ConnectivityManager
import android.net.Network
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
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Floating blue cat, voice only — no buttons, no panel.
 *  - Tap the cat        -> stop/resume ambient listening (tap-only: talk/stop).
 *  - Drag               -> move him.
 *  - Long-press         -> open settings (key / voice / permissions live there).
 *  - Bixby wake         -> default since 2026-12-20: offline
 *                          keyword spotter hears only "Nova"
 *                          (screen on or off), then the recognizer
 *                          opens for the command. Always-hear,
 *                          wake-word "x", and tap-only remain in
 *                          settings. A 5s watchdog revives
 *                          whichever ear should be running.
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
    private lateinit var edgeTts: EdgeTts
    private var recognizer: SpeechRecognizer? = null
    // Bixby-like offline wake ear (NovaWake.kt). Created in
    // onCreate; pauses whenever Nova speaks / a command listen
    // owns the mic, resumes after. If it ever fails, the
    // recognizer wake loop covers for 10 minutes (screen on).
    private var novaWake: NovaWakeEngine? = null
    private var novaWakeFailedUntil = 0L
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
    // Offline-first: network callback flushes queued research.
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var flushingQueue = false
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
    private var edgeErrorShown = false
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
    // After "no" / unclear: Nova asked "what did you mean?" —
    // Isaac's next phrase is the correction: learn
    // heard -> correction, then do the correction.
    private var pendingCorrectionHeard = ""
    private var pendingCorrectionAt = 0L
    // Phone control safety: send/delete/pay/install taps wait
    // for Isaac's spoken yes. "stop"/"no" cancels; 30s expiry.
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
    // Accent training: targets queued, Isaac repeats each,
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
    // Notification awareness: the message xs just announced and
    // is waiting on ("Reply, open, or ignore?" + scamWarn), plus a small
    // queue held while speaking / on a call / screen off.
    // Notification text is local only — never sent to Gemini,
    // never learned into memory; codes arrive already masked.
    private var pendingNotif: NotificationHub.Event? = null
    private var pendingNotifAt = 0L
    private var awaitingReplyText = false
    // Max automation: suggested reply draft waiting yes/no.
    private var pendingDraft = ""
    private val notifQueue = mutableListOf<NotificationHub.Event>()
    // Unlock message check: the WhatsApp/Instagram group xs
    // just summarised on unlock ("3 new messages in WhatsApp
    // from … Want to check?"), waiting yes/no. Presented
    // hashes are remembered so the same message is never
    // asked twice, even across unlocks (no duplicates).
    private var pendingUnlockCheck =
        emptyList<NotificationHub.Event>()
    private var pendingUnlockCheckAt = 0L
    private val unlockCheckPresented = mutableSetOf<Int>()
    private var lastNotifAnnouncedHash = 0
    private var lastNotifAnnouncedAt = 0L
    // Jarvis pack state: translate conversation mode, German
    // drill waiting for his repeat, ringing/missed caller,
    // good-night alarm question, location transition tracking.
    private var translateModeLang: String? = null
    private var pendingGerman: Pair<String, String>? = null
    private var pendingGermanAt = 0L
    private var pendingCaller = ""
    private var pendingCallerAt = 0L
    private var lastMissedCaller = ""
    private var awaitingGoodNightAlarm = false
    private var lastLocCheckAt = 0L
    private var wasHome: Boolean? = null
    // Jarvis wave 2 state: cooking step flow, quiz waiting for
    // an answer, interview mode, find-my-phone ring, watchdog
    // throttles (prayer/health/proactive/scroll checks).
    private var cookingDish = ""
    private var cookingStep = 0
    private var pendingQuiz: Jarvis2.QuizItem? = null
    private var pendingQuizAt = 0L
    private var interviewMode = false
    private var findRing: Ringtone? = null
    private var findRingPrevVolume = -1
    private var lastJarvis2CheckAt = 0L
    private var lastUsageCheckAt = 0L
    // Sentry mode: motion guard while screen off/locked.
    // Armed state persists in Prefs; detector runs only
    // while armed. Grace + cooldown stop self-trigger spam.
    private var sentryDetector: Sentry.MotionDetector? = null
    private var sentryArmedAt = 0L
    private var sentryRing: Ringtone? = null
    private var sentryAlertPending = false
    private val sentryAlertRunnable = Runnable {
        sentryAlertPending = false
        doSentryAlert()
    }
    private var sentryRingPrevVolume = -1
    // Multi-task queue: tasks run one by one, waiting for
    // speech/thinking/confirmation between each. Bumping
    // the generation (or "stop") cancels the rest.
    private var multiQueue = ArrayDeque<String>()
    private var multiTotal = 0
    private var multiIndex = 0
    private var multiGen = 0
    // Unlock companion + scroll guard: after the greeting /
    // nudge question xs listens for the answer. A yes runs the
    // offered action; break/german/video/snooze answer a scroll
    // nudge; any other phrase clears the offer and routes
    // normally (his real command always wins). 90s expiry.
    private var pendingCompanionOffer = XsCompanion.Offer.NONE
    private var pendingCompanionScroll = false
    // "", "goals", "evening", "scroll", "offer"
    private var pendingCompanionKind = ""
    private var stepListener: SensorEventListener? = null
    private var pendingCompanionAt = 0L
    private var companionListenAfterSpeech = false
    private var lastCompanionCheckAt = 0L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // Screen off stops always-hear/wake-x. Bixby
                    // wake keeps hearing "Nova" screen-off (his
                    // toggle, battery gate still applies).
                    screenOn = false
                    UsagePatterns.onScreenOff(this@OverlayService)
                    // Sentry grace restarts at lock: 10s to
                    // put the phone down after locking it.
                    if (Prefs.sentryArmed(this@OverlayService)) {
                        sentryArmedAt =
                            SystemClock.elapsedRealtime()
                        syncSentry()
                    }
                    handler.removeCallbacks(wakeRunnable)
                    cancelWakeSession()
                    catView.micLevel = 0f
                    if (bixbyWakeMode() && Prefs.wakeScreenOff(
                            this@OverlayService) &&
                        NovaWake.isInstalled(this@OverlayService)
                    ) {
                        // Bixby ear takes over for the dark screen.
                        resumeListeningNow()
                    }
                    refreshListeningVisual()
                }
                Intent.ACTION_SCREEN_ON -> {
                    // Resume instantly, not after a delay: as long as
                    // the screen is on, he is listening.
                    screenOn = true
                    wakeBackoffMs = WAKE_RESTART_MS
                    resumeListeningNow(showCaption = true)
                    handler.postDelayed({ tryAnnounceQueuedNotif() }, 1500)
                }
                Intent.ACTION_USER_PRESENT -> {
                    // Owner unlocked: sentry stands down.
                    if (Prefs.sentryArmed(this@OverlayService)) {
                        disarmSentry(announce = false)
                        handler.postDelayed({
                            if (!destroyed) showCaption(
                                "Sentry off — welcome back, Isaac.",
                                5000)
                        }, 6000)
                    }
                    // First unlock of the morning: weather +
                    // reminders + "what do you want to do?".
                    // Later unlocks: unlock companion greeting
                    // (cooldown in settings), then listen.
                    screenOn = true
                    wakeBackoffMs = WAKE_RESTART_MS
                    // New WhatsApp/Instagram waiting beats the
                    // normal greeting: counts + senders first,
                    // "want to check?", yes opens the exact
                    // chat/reel. Morning/unlock greeting then
                    // follows if he says no to everything.
                    if (maybeUnlockNotifCheck()) {
                        refreshListeningVisual()
                    } else if (maybeMorningGreeting()) {
                        refreshListeningVisual()
                    } else if (!maybeUnlockGreeting()) {
                        resumeListeningNow(showCaption = true)
                    } else {
                        refreshListeningVisual()
                    }
                }
                ACTION_EYES_RESULT -> {
                    // Camera eyes answer from CaptureActivity:
                    // speak it, remember the exchange, listen on.
                    thinking = false
                    val text = intent.getStringExtra(EXTRA_EYES_TEXT)
                        .orEmpty()
                    val speak = intent.getBooleanExtra(
                        EXTRA_EYES_SPEAK, true)
                    if (text.isNotBlank()) {
                        lastTopic = "eyes"
                        if (speak) {
                            setPose(R.drawable.pose_happy)
                            say(text)
                            recordHistory(lastCommandText, text)
                        } else {
                            showCaption(text, 5000)
                            scheduleWake(WAKE_RESTART_MS)
                        }
                        backToIdle(9000)
                    }
                }
                ACTION_SENTRY_CHANGED -> syncSentry()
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
                        novaWakeFailedUntil = 0L
                        bixbyModelNoticeShown = false
                        if (!bixbyWakeMode()) {
                            // Leaving Bixby mode frees the model RAM.
                            novaWake?.shutdown()
                        }
                        cancelWakeSession()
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
                                        "Listening paused — battery low. " +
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
        const val ACTION_SENTRY_CHANGED =
            "com.jinxxs.phonecat.SENTRY_CHANGED"
        const val ACTION_TEST_WAKE = "com.jinxxs.phonecat.TEST_WAKE"
        const val ACTION_TEST_HEARING = "com.jinxxs.phonecat.TEST_HEARING"
        // Timer/reminder fired: say this text out loud.
        const val ACTION_SPEAK = "com.jinxxs.phonecat.SPEAK"
        const val EXTRA_SPEAK_TEXT = "speak_text"
        // Camera eyes result from CaptureActivity.
        const val ACTION_EYES_RESULT = "com.jinxxs.phonecat.EYES_RESULT"
        const val EXTRA_EYES_TEXT = "eyes_text"
        const val EXTRA_EYES_SPEAK = "eyes_speak"
        /** True while the floating cat service is alive, so
         *  CaptureActivity knows whether to broadcast the eyes
         *  answer or start the cat with the speak action. */
        @Volatile var isRunning = false
        // Restart the mic 800ms after a session ends/errors. The old
        // 2.5s minimum + backoff doubling on every silent cycle (up to
        // 15s) meant "xs" usually landed in a dead gap.
        private const val WAKE_RESTART_MS = 800L // every error/no-match restarts here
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
        // Notification answer window + queue freshness.
        private const val NOTIF_ANSWER_MS = 90000L
        // Held while locked/screen-off until unlock, so this
        // is hours, not minutes: a message from an hour ago is
        // still "new" to Isaac if he never saw it.
        private const val NOTIF_QUEUE_MS = 2 * 60 * 60 * 1000L
        private const val NOTIF_SNOOZE_MS = 30 * 60 * 1000L
    }

    private val hideCaptionRunnable = Runnable { hideCaption() }
    // "Idle" no longer means asleep/not listening. When ambient
    // listening should run, idle is the listening pulse; the sleep
    // pose is only for the spoken "sleep" pause / tap-stop.
    private val idleRunnable = Runnable { refreshListeningVisual() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        isRunning = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForegroundWithMic()
        novaWake = NovaWakeEngine(
            this,
            onWake = { handler.post { onNovaWakeHeard() } },
            onError = { why -> handler.post { onNovaWakeError(why) } },
            onLevel = { level ->
                handler.post {
                    if (!destroyed && screenOn && !speaking &&
                        !listeningForCommand
                    ) {
                        catView.micLevel = level * 0.7f
                    }
                }
            }
        )
        edgeTts = EdgeTts(this, handler)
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
            addAction(ACTION_SENTRY_CHANGED)
            addAction(ACTION_EYES_RESULT)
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
        // Notification awareness: listener hands new WhatsApp/
        // Instagram (toggle: Messenger/Telegram) messages here.
        NotificationHub.listener = { event ->
            handler.post { onNotificationEvent(event) }
        }
        // Jarvis call helper: ringing / missed caller announce.
        NotificationHub.callListener = { event ->
            handler.post { onCallEvent(event) }
        }
        handler.postDelayed({
            if (!destroyed) NotificationHub.drainCall()
                ?.let { onCallEvent(it) }
        }, 4000)
        handler.postDelayed({
            if (!destroyed) NotificationHub.drain()
                .forEach { onNotificationEvent(it) }
        }, 4000)
        LocalAbilities.init(this)
        registerNetworkCallback()
        syncSentry() // re-arm motion guard if it was on
        registerStepCounter()
        resumeListeningNow()
        if (listenMode() != Prefs.ListenMode.TAP_ONLY) {
            // Visible proof listening is armed after (re)start/update.
            handler.postDelayed({
                if (!destroyed && !listeningForCommand && !speaking &&
                    shouldAmbientListen()
                ) {
                    refreshListeningVisual()
                    showCaption(
                        when {
                            alwaysHear() ->
                                "Listening… always hearing you"
                            bixbyWakeMode() &&
                                NovaWake.isInstalled(this) ->
                                "Listening for \"" +
                                    Prefs.assistantName(this) +
                                    "\" — offline, like Bixby"
                            bixbyWakeMode() ->
                                "Nova ready NOW — say \"Nova, open " +
                                    "WhatsApp\". No download needed " +
                                    "(model only adds screen-off ears)"
                            else -> "Listening for \"x\"…"
                        }, 4000)
                    backToIdle(4200)
                }
            }, 1200)
        }
        if (Prefs.consumeListenDefaultNotice(this)) {
            handler.postDelayed({
                showCaption(
                    "Nova ready NOW — say \"Nova, open WhatsApp\". " +
                    "No download needed. The wake model in " +
                    "settings only adds offline screen-off ears.",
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
        isRunning = false
        NotificationHub.listener = null
        NotificationHub.callListener = null
        novaWake?.shutdown()
        releaseWakeLock()
        stopFindRing() // never leave the find-my-phone ring on
        sentryDetector?.stop()
        stopSentryAlarm()
        multiGen++
        multiQueue.clear()
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        try {
            networkCallback?.let {
                (getSystemService(CONNECTIVITY_SERVICE)
                    as ConnectivityManager)
                    .unregisterNetworkCallback(it)
            }
        } catch (_: Exception) {}
        try { wm.removeView(catView) } catch (_: Exception) {}
        caption?.let { try { wm.removeView(it) } catch (_: Exception) {} }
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
     * Foreground service with the microphone type, so the
     * Bixby wake ear may keep the mic with the screen off
     * (Android 10+ while-in-use rule; type declared in the
     * manifest). If mic permission is not granted yet, fall
     * back to specialUse — granting it and restarting the cat
     * upgrades the type. Never crash the cat over this.
     */
    private fun startForegroundWithMic() {
        val notif = buildNotification()
        val micGranted = checkSelfPermission(
            Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (micGranted && Build.VERSION.SDK_INT >= 29) {
            try {
                val type =
                    if (Build.VERSION.SDK_INT >= 34)
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    else
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                startForeground(1, notif, type)
                return
            } catch (_: Exception) {
                // Older/OEM quirk: plain foreground still works
                // screen-on; Bixby ear reports honestly if the
                // mic comes back silent/busy.
            }
        }
        startForeground(1, notif)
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
            .setContentText(
                if (bixbyWakeMode())
                    "Listening for Nova. Tap the blue cat to pause."
                else "Tap the blue cat and talk. Long-press him for settings.")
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
                    catView.lookTargetX =
                        ((e.x / catView.width) - 0.5f) * 2f
                    catView.lookTargetY =
                        ((e.y / catView.height) - 0.5f) * 2f
                    downX = e.rawX; downY = e.rawY
                    startX = catParams.x; startY = catParams.y
                    moved = false; longPressed = false
                    handler.postDelayed(longPressRunnable, 650)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    catView.lookTargetX =
                        ((e.x / catView.width) - 0.5f) * 2f
                    catView.lookTargetY =
                        ((e.y / catView.height) - 0.5f) * 2f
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
        // Tap the cat while sentry is armed (screen on) =
        // stand down. Voice "sentry off" and unlocking work too.
        if (Prefs.sentryArmed(this) && screenOn) {
            disarmSentry(announce = true)
            return
        }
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
            (recognizerBusy || novaWake?.isRunning == true ||
                shouldAmbientListen())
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
        val msg = "Welcome back, Isaac. How is your day? Instagram, WhatsApp, or what do you want to do?"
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
            val headline = if (Prefs.jarvisBriefing(this) &&
                Prefs.jarvisNews(this)
            ) Jarvis.newsHeadlines().firstOrNull() else null
            handler.post {
                if (destroyed) return@post
                val parts = mutableListOf("Good morning, my bro Isaac.")
                val yesterday = Alive.yesterdayGreeting(this)
                if (yesterday.isNotBlank()) parts.add(yesterday)
                val flavour = Alive.greetingFlavour(this)
                if (flavour.isNotBlank()) parts.add(flavour)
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
                (UsagePatterns.predict(this)?.label
                    ?: LearnedMemory.usualAppNow(this))
                    ?.let { app ->
                        parts.add("You usually open $app " +
                            "around now — say open my " +
                            "usual app.")
                    }
                if (Prefs.jarvisBriefing(this)) {
                    LocalAbilities.batteryPercent(this)?.let { pct ->
                        parts.add("Battery $pct percent.")
                    }
                    if (Prefs.jarvisGerman(this)) {
                        val (de, en) = Jarvis.germanToday()
                        parts.add("German phrase: $de It means: $en")
                    }
                    headline?.let { parts.add("Top headline: $it") }
                }
                if (Prefs.companionDailyPlan(this) &&
                    XsCompanion.todayGoals(this).isEmpty()
                ) {
                    parts.add("What are your 3 goals today? " +
                        "Name them and I keep the plan.")
                    pendingCompanionKind = "goals"
                } else {
                    if (Prefs.companionDailyPlan(this)) {
                        parts.add(XsCompanion.planLine(this))
                    }
                    parts.add(
                        "What do you want to do first, Isaac?")
                }
                if (Prefs.companionFamily(this)) {
                    XsCompanion.familyUpcoming(this)
                        .firstOrNull()?.let {
                            parts.add("Family: $it.")
                        }
                }
                setPose(R.drawable.pose_wave)
                companionListenAfterSpeech = true
                pendingCompanionAt =
                    SystemClock.elapsedRealtime()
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

        // "stop" interrupts speech (also caught mid-speech in onHeard).
        // It also cancels any pending phone-control confirmation
        // and any multi-step flow (WhatsApp send, open-then-tap).
        if (lower in STOP_PHRASES) {
            controlFlowGen++
            cancelMultiTask()
            pendingConfirmAction = null
            pendingConfirmLabel = ""
            clearPendingNotif()
            pendingUnlockCheck = emptyList()
            stopSpeaking()
            setPose(R.drawable.pose_idle)
            showCaption("Stopped. Listening…", 2500)
            refreshListeningVisual()
            scheduleWake(WAKE_RESTART_MS)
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

        // ---- companion answer (greeting/scroll/evening) ----
        if (pendingCompanionKind.isNotBlank() &&
            SystemClock.elapsedRealtime() - pendingCompanionAt <
            90_000 && companionAnswer(lower, text)
        ) {
            return
        }
        if (pendingCompanionKind.isNotBlank() &&
            SystemClock.elapsedRealtime() - pendingCompanionAt >=
            90_000
        ) {
            pendingCompanionKind = ""
            pendingCompanionScroll = false
            pendingCompanionOffer = XsCompanion.Offer.NONE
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
            say("Okay, Isaac. Listening in ${lang.label} now.")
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
                "No accent training yet, Isaac. Say train my " +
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
            say("Got it, Isaac. I learned that.")
            handleUserText(meant, heardOriginal)
            return
        }

        // ---- free-talk mode switch ----
        if (lower in FREE_TALK_PHRASES) {
            chatFocus = true
            lastTopic = "chat"
            setPose(R.drawable.pose_happy)
            say("Alright, my bro Isaac, let's talk. " +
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
            setPose(R.drawable.pose_happy)
            say("Command mode, Isaac. Tell me what to do.")
            showCaption("Command mode — open, tap, timer, weather…", 6000)
            recordHistory(text, "Command mode.")
            backToIdle(6000)
            return
        }

        // ---- Jarvis context answers ----
        // German drill: his next phrase is the repeat attempt,
        // unless it is clearly another command.
        if (pendingGerman != null &&
            SystemClock.elapsedRealtime() - pendingGermanAt < 90_000 &&
            Jarvis.parse(lower) == null && Eyes.parse(lower) == null &&
            AppCommands.parseOpenCommand(lower) == null
        ) {
            val (de, en) = pendingGerman!!
            pendingGerman = null
            val score = Jarvis.germanScore(de, lower)
            setPose(R.drawable.pose_happy)
            say(
                when {
                    score >= 0.7 -> "Very good, Isaac! That was " +
                        "close. $de — $en"
                    score >= 0.4 -> "Good try. Listen again: $de " +
                        "It means: $en Say german drill to retry."
                    else -> "Not quite — the recognizer hears " +
                        "English, so it is hard. The phrase: $de " +
                        "It means: $en"
                }
            )
            showCaption("German: $de\n$en", 9000)
            backToIdle(9000)
            return
        }
        // Good-night alarm answer: "7 am" / "no".
        if (awaitingGoodNightAlarm) {
            awaitingGoodNightAlarm = false
            if (lower !in setOf("no", "no alarm", "skip")) {
                LocalAbilities.parseClockTime(lower)?.let { (h, m) ->
                    openAlarmClock(h, m)
                    finishGoodNight(
                        "Alarm set for " +
                            "%d:%02d".format(h, m) + " in the clock app.")
                    return
                }
            }
            finishGoodNight("No alarm. Sleep well, my bro Isaac.")
            return
        }
        // Translate conversation mode: everything he says is
        // translated, except exit phrases and clear commands.
        translateModeLang?.let { lang ->
            if (lower in setOf(
                    "stop translating", "command mode",
                    "stop translate mode"
                )
            ) {
                translateModeLang = null
                say("Translate mode off, Isaac.")
                backToIdle(5000)
                return
            }
            if (Jarvis.parse(lower) == null &&
                AppCommands.parseOpenCommand(lower) == null &&
                !lower.startsWith("open ")
            ) {
                askJarvisBrain(
                    Jarvis.translatePrompt(text, lang), "translate")
                return
            }
        }

        // ---- Jarvis wave 2 context answers ----
        // Quiz: his next phrase is the answer attempt, unless
        // it is clearly another command.
        if (pendingQuiz != null &&
            SystemClock.elapsedRealtime() - pendingQuizAt < 120_000 &&
            Jarvis2.parse(lower) == null &&
            Jarvis.parse(lower) == null &&
            AppCommands.parseOpenCommand(lower) == null
        ) {
            val item = pendingQuiz!!
            pendingQuiz = null
            val right = Jarvis2.quizScore(item, lower)
            setPose(R.drawable.pose_happy)
            say(
                (if (right) {
                    "Correct, my bro Isaac! "
                } else {
                    "Good try. "
                }) + item.answer +
                    " Say quiz me for another."
            )
            showCaption(item.question + "\n" + item.answer, 10000)
            recordHistory(text, item.answer)
            backToIdle(10000)
            return
        }
        // Interview mode: answers go to the interviewer brain
        // until "stop interview"; clear commands still win.
        if (interviewMode &&
            Jarvis2.parse(lower) !is Jarvis2.Command.InterviewStop &&
            Jarvis.parse(lower) == null &&
            AppCommands.parseOpenCommand(lower) == null &&
            Eyes.parse(lower) == null
        ) {
            askJarvisBrain(
                Jarvis2.interviewPrompt(text, first = false),
                "interview")
            return
        }

        // ---- sentry mode ----
        Sentry.parse(lower)?.let { command ->
            lastCommandText = text
            handleSentry(command)
            return
        }

        // ---- max automation: routines / research / drafts /
        // post reminders / daily queue. Before multi-task so
        // routine steps and queue tasks are never chopped. ----
        Automation.parse(lower)?.let { command ->
            lastCommandText = text
            handleAutomation(command)
            return
        }

        // ---- multi-task: several commands in one breath ----
        // Split on commas / "then" / "and"; every segment
        // must be a real command or nothing splits (chat and
        // free text are never chopped). Tasks run in order,
        // captioned, dangerous steps ask their yes, "stop"
        // cancels the rest. Guarded so a segment re-entering
        // handleUserText never re-splits itself.
        if (Prefs.multiTaskOn(this) && multiQueue.isEmpty()) {
            val tasks = MultiTask.splitRaw(this, heardOriginal)
            if (tasks.size >= 2) {
                lastCommandText = text
                startMultiTask(tasks)
                return
            }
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
                    say("Learning is off, Isaac, so I cannot " +
                        "save that lesson. Turn learning on " +
                        "in settings and I will remember it.")
                } else if (SmartBrain.recordFeedback(
                        this, feedback,
                        lastBrainQuestion, lastBrainAnswer)) {
                    setPose(R.drawable.pose_happy)
                    say(if (feedback.positive) {
                        "Saved, my bro Isaac. I will answer " +
                            "like that again."
                    } else {
                        "Got it, Isaac — lesson saved. I will " +
                            "double-check and fix that style."
                    })
                    captionAction(
                        "Feedback lesson saved (" +
                            SmartBrain.lessonCount(this) +
                            " lessons).")
                } else {
                    say("I cannot save that, Isaac — it looks " +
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
                say("No fresh answer to judge, Isaac. Ask me " +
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
            setPose(R.drawable.pose_happy)
            say(when (budgetPhrase) {
                Prefs.ReasoningBudget.FAST ->
                    "Fast mode, Isaac. Quick answers, " +
                        "hard questions still think deeper."
                Prefs.ReasoningBudget.BALANCED ->
                    "Balanced mode, Isaac. Hard questions " +
                        "get deep thinking and a self-check."
                Prefs.ReasoningBudget.MAX_SMART ->
                    "Max smart, my bro Isaac. Deepest " +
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
            Jarvis2.parse(lower) == null &&
            Jarvis.parse(lower) == null &&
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

        // ---- usage patterns: usual apps / open predicted ----
        UsagePatterns.parse(lower)?.let { command ->
            lastCommandText = text
            handleUsagePatterns(command)
            return
        }

        // ---- offline-first local pack ----
        // Joke/fact/define(dictionary)/spell/coin/dice/
        // offline status/queue: answered on-phone, no
        // internet, no quota. Unknown define falls through
        // to online research (or the queue when offline).
        Offline.parse(lower)?.let { command ->
            lastCommandText = text
            handleOffline(command)
            return
        }

        // ---- alive + quiet genius commands ----
        Alive.parse(lower)?.let { command ->
            lastCommandText = text
            Alive.noteInteraction(this)
            handleAlive(command)
            return
        }

        // ---- companion: unlock/scroll/plan/reel/shop/
        // family/health/security voice commands ----
        XsCompanion.parse(lower)?.let { command ->
            lastCommandText = text
            handleCompanion(command)
            return
        }

        // ---- Jarvis wave 2 commands ----
        Jarvis2.parse(lower)?.let { command ->
            lastCommandText = text
            if (handleJarvis2(command, text)) return
        }

        // ---- Jarvis pack commands ----
        Jarvis.parse(lower)?.let { command ->
            lastCommandText = text
            if (handleJarvis(command, text)) return
        }

        // ---- eyes: camera + screen vision ----
        // "what is this / look at this / read this / translate
        // this" open the camera; "explain this screen" looks
        // at the screen. Before phone control and the brain,
        // so they are never answered as chat.
        Eyes.parse(lower)?.let { command ->
            lastCommandText = text
            handleEyes(command)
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
        if (lower.contains("weekly memory") ||
            lower.contains("memory this week") ||
            lower.contains("what did you learn this week")
        ) {
            setPose(R.drawable.pose_happy)
            say(LearnedMemory.weeklySummary(this))
            backToIdle(10000)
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
            answerLocal(
                UsagePatterns.usualAppsLine(this),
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
        if (searchMatch != null &&
            Offline.offlineReason(this) != null) {
            offlineGate(text)
            return
        }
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
            Comprehension.Intent.NOTIFICATION -> {
                // Answer with no message waiting (or it expired).
                if (!handleNotificationAnswer(text)) {
                    setPose(R.drawable.pose_think)
                    say("No new message waiting, Isaac. When one " +
                        "comes I will tell you and ask: reply, " +
                        "open, or ignore.")
                    backToIdle(7000)
                }
                return
            }
            Comprehension.Intent.GREETING -> {
                if (chatFocus) {
                    // In free talk a greeting is conversation, not
                    // a canned line — let the brain answer humanly.
                    askBrain(text)
                    return
                }
                setPose(R.drawable.pose_happy)
                say("Hey, my bro Isaac. What do you need?")
                recordHistory(text, "Hey, my bro Isaac. What do you need?")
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
                if (!Prefs.agentOn(this)) {
                    say("I heard \"$text\", Isaac, but I do " +
                        "not know that command. Agent mode is " +
                        "off in settings.")
                    backToIdle(8000)
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
                // Generic agent fallback: Gemini plans steps
                // with his tools and xs executes them, instead
                // of "unknown command". Dangerous steps still
                // need Isaac's spoken yes; stop cancels.
                runAgentFallback(text)
                return
            }
            else -> Unit
        }

        // ---- Gemini bro brain, with memory + follow-up history ----
        askBrain(text)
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

    // ---------- offline-first ----------
    private fun handleOffline(command: Offline.Command) {
        when (command) {
            Offline.Command.Joke -> answerLocal(Offline.joke(), "joke")
            Offline.Command.Fact -> answerLocal(Offline.fact(), "fact")
            is Offline.Command.Define ->
                answerLocal(Offline.define(command.word), "define")
            is Offline.Command.Spell ->
                answerLocal(Offline.spell(command.word), "spell")
            Offline.Command.Coin -> answerLocal(Offline.coin(), "coin")
            Offline.Command.Dice -> answerLocal(Offline.dice(), "dice")
            is Offline.Command.RandomNumber ->
                answerLocal(Offline.randomNumber(command.max), "random")
            Offline.Command.Status -> {
                val line = Offline.statusLine(this)
                say(line)
                showCaption("Offline-first\n$line", 10000)
                backToIdle(9000)
            }
            Offline.Command.QueueList -> {
                val items = Offline.queue(this)
                val msg = if (items.isEmpty()) {
                    "Research queue is empty, Isaac. Nothing " +
                        "waiting for internet."
                } else {
                    "${items.size} question(s) queued for when " +
                        "internet returns: " +
                        items.joinToString("; ") { it.q }
                }
                say(msg.take(500))
                showCaption(msg, 12000)
                backToIdle(10000)
            }
            Offline.Command.QueueClear -> {
                val n = Offline.clearQueue(this)
                say("Cleared $n queued question(s), Isaac.")
                backToIdle(6000)
            }
            is Offline.Command.SetOffline -> {
                Prefs.setOfflineMode(this, command.on)
                if (command.on) {
                    say("Offline mode on, Isaac. Local commands " +
                        "only — research questions will queue " +
                        "until you say online mode.")
                    showCaption(Offline.statusLine(this), 9000)
                    backToIdle(8000)
                } else {
                    say("Online mode, Isaac. Internet only for " +
                        "research and learning.")
                    backToIdle(6000)
                    handler.postDelayed({ flushResearchQueue() }, 2500)
                }
            }
            Offline.Command.CommandsList -> {
                val list = Offline.OFFLINE_COMMANDS
                    .joinToString(", ")
                say("Offline I can do: $list. Research, hard " +
                    "questions and fresh news need internet — " +
                    "offline they queue automatically.")
                showCaption("Works offline:\n" +
                    Offline.OFFLINE_COMMANDS.joinToString("\n"),
                    14000)
                backToIdle(12000)
            }
        }
    }

    /**
     * Offline gate for online work. Returns true when handled
     * offline: cached answer reused, or question queued with
     * spoken confirmation. Caption always says offline + why.
     */
    private fun offlineGate(question: String): Boolean {
        val reason = Offline.offlineReason(this) ?: return false
        if (Prefs.answerCacheOn(this)) {
            Offline.cachedAnswer(this, question)?.let { cached ->
                setPose(R.drawable.pose_happy)
                say(cached.a)
                showCaption(
                    "Offline ($reason) — cached answer\n" +
                        "Q: ${cached.q}\n${cached.a.take(280)}",
                    12000)
                recordHistory(question, cached.a)
                lastTopic = "chat"
                backToIdle(9000)
                return true
            }
        }
        if (Prefs.queueResearch(this)) {
            val n = Offline.enqueue(this, question)
            if (n > 0) {
                setPose(R.drawable.pose_think)
                say("Offline, Isaac — $reason. I queued that " +
                    "research question. I will answer it when " +
                    "internet returns. Local commands still work.")
                showCaption(
                    "Offline ($reason) — queued ($n waiting)\n" +
                        question, 10000)
                recordHistory(question,
                    "Queued offline: $question")
                backToIdle(9000)
                return true
            }
        }
        setPose(R.drawable.pose_think)
        say("Offline, Isaac — $reason, and queueing is off. " +
            "Local commands still work: time, apps, timers, " +
            "joke, weather cached.")
        showCaption("Offline ($reason)\n$question", 9000)
        backToIdle(8000)
        return true
    }

    private fun registerNetworkCallback() {
        try {
            val cm = getSystemService(CONNECTIVITY_SERVICE)
                as ConnectivityManager
            val cb = object :
                ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    handler.postDelayed({
                        if (!destroyed &&
                            Offline.offlineReason(
                                this@OverlayService) == null) {
                            flushResearchQueue()
                        }
                    }, 3000)
                }
            }
            networkCallback = cb
            cm.registerDefaultNetworkCallback(cb)
        } catch (_: Exception) { /* queue still flushes on ask */ }
    }

    /** Answer queued research one by one when back online. */
    private fun flushResearchQueue() {
        if (destroyed || flushingQueue || thinking || speaking) return
        if (Offline.offlineReason(this) != null) return
        val next = Offline.dequeue(this) ?: return
        flushingQueue = true
        val left = Offline.queue(this).size
        say("Back online, Isaac. Answering your queued " +
            "question" + (if (left > 0)
                " — $left more after this." else "."))
        showCaption("Online — research queue\n${next.q}", 9000)
        handler.postDelayed({
            flushingQueue = false
            if (!destroyed) askBrain(next.q)
        }, 3500)
    }

    /** Free-talk / follow-up phrases must not get a stale cached
     *  answer ("and then?", "why?", "more"). */
    private fun focusCacheBypass(text: String): Boolean {
        if (chatFocus) return true
        val t = Comprehension.clean(text)
        return t.split(" ").size <= 3 &&
            t.split(" ").any {
                it in setOf("why", "more", "then", "and", "how",
                    "really", "continue", "explain")
            }
    }

    private fun askBrain(text: String) {
        // Offline-first: research/learning waits for internet;
        // cached answers answer now. Local commands never
        // reach here.
        if (offlineGate(text)) return
        val budget = Prefs.reasoningBudget(this)
        val assessment = SmartBrain.assess(text, history.toList())
        // Ambiguous: one clarifying question, never a guess.
        assessment.clarify?.let { question ->
            pendingSmartClarify = text
            pendingSmartClarifyAt = SystemClock.elapsedRealtime()
            setPose(R.drawable.pose_think)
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
            val query = if (assessment.grounding ==
                SmartBrain.Grounding.PRICE
            ) "$text prix maroc avito jumia" else text
            markAppOpened()
            setPose(R.drawable.pose_happy)
            say("That needs live facts, Isaac \u2014 opening " +
                "the search instead of guessing a price " +
                "or date.")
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
        // Speed: common easy question answered before -> instant
        // cached answer, no Gemini wait/quota. Hard/grounded/
        // free-talk follow-ups always go to the brain fresh.
        if (!assessment.hard && !focusCacheBypass(text) &&
            assessment.grounding == SmartBrain.Grounding.NONE &&
            Prefs.answerCacheOn(this)
        ) {
            Offline.cachedAnswer(this, text)?.let { cached ->
                setPose(R.drawable.pose_happy)
                say(cached.a)
                showCaption(
                    "Heard: \u201c$lastHeardText\u201d\n" +
                        cached.a.take(280) +
                        "\nCached answer — instant, no quota.",
                    10000)
                lastBrainQuestion = text
                lastBrainAnswer = cached.a
                lastBrainAt = SystemClock.elapsedRealtime()
                recordHistory(text, cached.a)
                lastTopic = "chat"
                backToIdle(9000)
                scheduleWake(WAKE_RESTART_MS)
                return
            }
        }
        setPose(R.drawable.pose_think)
        catView.state = CatState.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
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
        val memoryBlock =
            (if (Prefs.learningOn(this)) {
                LearnedMemory.promptBlock(this, text)
            } else "") + "\n" + Alive.promptBlock(this)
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
                if (!destroyed && thinking && !speaking) say(filler)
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
                selfCheckAllowed = selfCheck
            )
            handler.post {
                thinking = false
                if (destroyed) return@post
                setPose(R.drawable.pose_happy)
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
                if (Prefs.answerCacheOn(this@OverlayService)) {
                    Offline.cacheAnswer(
                        this@OverlayService, text, result.text)
                }
                lastBrainQuestion = text
                lastBrainAnswer = result.text
                lastBrainAt = SystemClock.elapsedRealtime()
                recordHistory(text, result.text)
                lastTopic = "chat"
                backToIdle(9000)
                // More queued research? Answer the next one.
                if (Offline.queue(this@OverlayService)
                        .isNotEmpty()) {
                    handler.postDelayed(
                        { flushResearchQueue() }, 12000)
                }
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
            LocalAbilities.timeNow() + " Tangier, Morocco."
        return when (assessment.grounding) {
            SmartBrain.Grounding.NONE ->
                "Today: $today (use for any date maths; " +
                    "do not invent other current facts)."
            SmartBrain.Grounding.WEATHER -> {
                val tomorrow = "tomorrow" in text.lowercase(
                    Locale.US)
                LocalAbilities.weather(tomorrow)?.let {
                    "LIVE DATA (Open-Meteo, Tangier): $it " +
                        "Today: $today"
                } ?: "UNVERIFIED: weather service " +
                    "unreachable. Today: $today"
            }
            SmartBrain.Grounding.NEWS -> {
                val heads = Jarvis.newsHeadlines()
                if (heads.isNotEmpty()) {
                    "LIVE DATA (BBC world headlines): " +
                        heads.joinToString(" | ") +
                        ". Today: $today"
                } else {
                    "UNVERIFIED: news feed unreachable. " +
                        "Today: $today"
                }
            }
            SmartBrain.Grounding.ANIME_NEWS -> {
                val heads = Jarvis.animeHeadlines()
                if (heads.isNotEmpty()) {
                    "LIVE DATA (Anime News Network): " +
                        heads.joinToString(" | ") +
                        ". Today: $today"
                } else {
                    "UNVERIFIED: anime news feed " +
                        "unreachable. Today: $today"
                }
            }
            SmartBrain.Grounding.SCORE -> {
                Jarvis.madridLine()?.let {
                    "LIVE DATA (TheSportsDB): $it Today: $today"
                } ?: "UNVERIFIED: score feed unreachable; " +
                    "do not invent a score. Today: $today"
            }
            // PRICE / CURRENT are search-routed before the
            // brain; this is only a safety net.
            SmartBrain.Grounding.PRICE,
            SmartBrain.Grounding.CURRENT ->
                "UNVERIFIED: no live price/fact fetched. " +
                    "Today: $today"
        }
    }

    // ---------- phone control (accessibility) ----------
    /**
     * Execute a phone-control command. Every action is captioned.
     * Dangerous taps (send/delete/pay/buy/install…) and every
     * message send wait for Isaac's spoken yes; password fields
     * are refused; "stop" cancels flows and confirmations.
     * Screen text stays on the phone — read-screen is answered
     * locally here, never sent to Gemini.
     */

    // ---------- eyes (camera + screen vision) ----------
    /**
     * Jarvis eyes, command-only. Camera: CaptureActivity opens
     * the system camera, Isaac takes the photo, Gemini vision
     * answers, the temp photo is deleted. Screen: masked
     * accessibility text (+ in-memory screenshot on Android
     * 11+, never with a password field on screen; the S9 on
     * Android 10 is text-only) explained by Gemini. Settings
     * toggles can switch each eye off. Nothing here is learned
     * into memory.
     */
    private fun handleEyes(command: Eyes.Command) {
        Offline.offlineReason(this)?.let { reason ->
            say("Offline, Isaac — $reason. My eyes need " +
                "internet to understand photos and screens. " +
                "Read screen still works locally.")
            showCaption("Offline ($reason) — eyes need " +
                "internet", 8000)
            backToIdle(8000)
            return
        }
        when (command) {
            is Eyes.Command.Camera -> {
                if (!Prefs.eyesCameraOn(this)) {
                    say("Camera eyes are off, Isaac. Long-press me " +
                        "and switch them on in settings if you " +
                        "want me to look.")
                    backToIdle(7000)
                    return
                }
                if (Prefs.geminiKey(this).isBlank()) {
                    say("I need your free Gemini key first, Isaac. " +
                        "Open the xs app, paste it in settings, " +
                        "then say: what is this.")
                    backToIdle(7000)
                    return
                }
                cancelWakeSession()
                handler.removeCallbacks(wakeRunnable)
                thinking = true
                thinkingSince = SystemClock.elapsedRealtime()
                setPose(R.drawable.pose_think)
                catView.state = CatState.THINKING
                showCaption(
                    "Opening camera — take the photo, Isaac. " +
                        "It is deleted right after I look.", 8000)
                say("Opening camera, Isaac. Take the photo.")
                try {
                    startActivity(
                        Intent(this, CaptureActivity::class.java)
                            .putExtra(
                                CaptureActivity.EXTRA_MODE,
                                command.mode.name)
                            .putExtra(
                                CaptureActivity.EXTRA_TEXT,
                                command.extra)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (_: Exception) {
                    thinking = false
                    say("I cannot open the camera, Isaac. " +
                        "Try again in a bit.")
                    backToIdle(6000)
                }
            }
            Eyes.Command.Screen -> explainScreen()
        }
    }

    private fun explainScreen() {
        if (!Prefs.eyesScreenOn(this)) {
            say("Screen eyes are off, Isaac. Long-press me and " +
                "switch them on in settings if you want me to " +
                "explain screens. Read screen still works locally.")
            backToIdle(8000)
            return
        }
        val key = Prefs.geminiKey(this)
        if (key.isBlank()) {
            say("I need your free Gemini key first, Isaac. " +
                "Open the xs app, paste it in settings, then " +
                "say: explain this screen.")
            backToIdle(7000)
            return
        }
        val control = XsAccessibilityService.instance
        if (control == null || !XsAccessibilityService.isEnabled(this)) {
            setPose(R.drawable.pose_think)
            say("Phone control is off, Isaac, so I cannot see " +
                "the screen. Long-press me, tap Turn on phone " +
                "control, switch on xs phone control. Then say: " +
                "explain this screen.")
            showCaption(
                "Screen eyes need phone control → settings → " +
                    "Turn on phone control.", 9000)
            backToIdle(9000)
            return
        }
        // Masked on the phone before anything is sent; password
        // fields are never read, and one on screen blocks the
        // screenshot entirely.
        val texts = Eyes.safeScreenTexts(control.readScreenTexts(60))
        val passwordOnScreen = control.hasPasswordField()
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        setPose(R.drawable.pose_think)
        catView.state = CatState.THINKING
        showCaption("Looking at your screen…", 8000)
        val wantScreenshot = Prefs.eyesScreenshotOn(this) &&
            !passwordOnScreen &&
            android.os.Build.VERSION.SDK_INT >= 30
        val finish: (android.graphics.Bitmap?) -> Unit = { bitmap ->
            Thread {
                val image = bitmap?.let {
                    try {
                        Eyes.encodeBitmap(it, 1080)
                    } catch (_: Exception) {
                        null
                    } finally {
                        it.recycle()
                    }
                }
                val answer = if (texts.isEmpty() && image == null) {
                    "I cannot read this screen, Isaac — no text " +
                        "found. Try read screen, or point the " +
                        "camera at it and say: read this."
                } else {
                    GeminiClient.vision(
                        key,
                        Eyes.screenPrompt(texts, image != null),
                        image
                    )
                }
                handler.post {
                    thinking = false
                    if (destroyed) return@post
                    lastTopic = "eyes"
                    setPose(R.drawable.pose_happy)
                    say(answer)
                    recordHistory(lastCommandText, answer)
                    backToIdle(10000)
                }
            }.start()
        }
        if (wantScreenshot) {
            control.takeScreenshotBitmap { bitmap ->
                // Callback is on a background thread; the
                // vision call in finish() is threaded too.
                finish(bitmap)
            }
        } else {
            finish(null)
        }
    }

    private fun handlePhoneControl(command: PhoneControl.Command) {
        if (command is PhoneControl.Command.TurnOnControl) {
            openAccessibilitySettings()
            return
        }
        val control = XsAccessibilityService.instance
        if (control == null || !XsAccessibilityService.isEnabled(this)) {
            setPose(R.drawable.pose_think)
            say("Phone control is off, Isaac. Long-press me, tap " +
                "Turn on phone control, then switch on xs phone " +
                "control in the list. Then I can tap and type for you.")
            showCaption(
                "Phone control off → settings → Turn on phone " +
                    "control → xs phone control → on.", 9000)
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
            is PhoneControl.Command.Type -> doType(command.text)
            is PhoneControl.Command.Scroll -> {
                val ok = control.scroll(command.down)
                val label = if (command.down) "Scrolled down." else "Scrolled up."
                captionAction(if (ok) label else "Scroll failed, Isaac.")
                say(if (ok) label else "I could not scroll, Isaac.")
                backToIdle(5000)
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
                    say("I cannot read text on this screen, Isaac.")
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
                val gen = ++controlFlowGen
                val opened = AppCommands.openApp(this, command.app)
                if (opened == null) {
                    say("I could not find ${command.app} installed, Isaac.")
                    captionAction("Open ${command.app}: not found.")
                    backToIdle(6000)
                    return
                }
                markAppOpened()
                captionAction("Opening $opened, then tapping \"${command.target}\"…")
                say("Opening $opened.")
                handler.postDelayed({
                    if (destroyed || gen != controlFlowGen) return@postDelayed
                    if (PhoneControl.isDangerousTap(command.target)) {
                        askConfirm("tap \"${command.target}\" in $opened") {
                            doTap(command.target)
                        }
                    } else {
                        doTap(command.target)
                    }
                }, 1800)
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
                    say(if (tapped) "Sent, Isaac."
                        else "I could not find the send button, Isaac.")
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
            say("I could not find ${command.app} installed, Isaac.")
            captionAction("Close ${command.app}: not found.")
            backToIdle(6000)
            return
        }
        val (pkg, display) = resolved
        if (pkg == packageName || pkg == "com.android.settings") {
            say("I will not close $display, Isaac — that one " +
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
                setPose(R.drawable.pose_happy)
                say("Closed $display from the screen, Isaac. " +
                    "It may still run in the background — say " +
                    "force close $display to kill it fully.")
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
            say("I could not open app settings for $display, Isaac.")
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
                say("I could not find Force stop, Isaac. " +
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
                setPose(R.drawable.pose_happy)
                if (ok) {
                    say("Force stopped $display, Isaac. " +
                        "It is fully closed now.")
                    captionAction("Force stopped $display.")
                } else {
                    say("I tapped Force stop for $display, " +
                        "Isaac. Tap OK on screen to finish.")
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
            "open whatsapp", "open instagram", "weather",
            "timer 5 minutes", "briefing", "prayer times",
            "flashlight on", "translate hello to french",
            "german drill", "close instagram"
        )
        accentTrainIndex = 0
        accentTrainCorrect = 0
        say("Accent training, Isaac. Repeat after me, " +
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
            say("Training done, Isaac. Score $pct percent. " +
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
            if (control != null &&
                XsAccessibilityService.isEnabled(this)) return false
            say("Phone control is off, Isaac. Long-press me, " +
                "tap Turn on phone control, switch on xs " +
                "phone control. Then I can do that.")
            backToIdle(8000)
            return true
        }
        when (direct) {
            Agent.Direct.WhatCanYouDo -> {
                say("I can do a lot, Isaac. Apps: open, close, " +
                    "force close, tap, type, scroll. Messages: " +
                    "I announce WhatsApp and Instagram and ask " +
                    "reply, open or ignore. Eyes: what is this, " +
                    "read this, explain this screen. Day: " +
                    "briefing, weather, prayer times, timer, " +
                    "reminder, focus, money diary, shopping. " +
                    "Phone: lock screen, screenshot, volume, " +
                    "flashlight, wifi, directions, translate, " +
                    "german drill, news, madrid score. And " +
                    "anything else: just say it — I plan the " +
                    "steps and do them, asking your yes before " +
                    "anything dangerous.")
                showCaption(
                    "Apps · messages · eyes · briefing/weather/" +
                        "prayer · timer/focus/money · lock/volume/" +
                        "flashlight/wifi · translate/German · " +
                        "news/Madrid · or just say anything.",
                    12000)
                backToIdle(12000)
            }
            Agent.Direct.LockScreen -> {
                if (needControl()) return
                captionAction("Locking screen.")
                say("Locking, Isaac.")
                handler.postDelayed({ control?.lockScreen() }, 900)
            }
            Agent.Direct.Screenshot -> {
                if (needControl()) return
                val ok = control?.systemScreenshot() == true
                captionAction(
                    if (ok) "Screenshot taken."
                    else "Screenshot failed (needs Android 9+).")
                say(if (ok) "Screenshot taken, Isaac."
                    else "I could not take a screenshot, Isaac.")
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
                    say("Volume ${direct.action}, Isaac.")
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
                        say("Share sheet open, Isaac. Pick where.")
                    } catch (_: Exception) {
                        say("I could not open sharing, Isaac.")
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
                say(if (ok) "Done, Isaac."
                    else "Tap a text box first, Isaac, " +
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
                    say("Directions to ${direct.place}, Isaac.")
                } catch (_: Exception) {
                    AppCommands.webSearch(
                        this, "directions to ${direct.place}")
                    say("Opening directions search, Isaac.")
                }
                backToIdle(6000)
            }
            is Agent.Direct.Currency -> {
                setPose(R.drawable.pose_think)
                Thread {
                    val rate = fetchRate(direct.from, direct.to)
                    handler.post {
                        if (destroyed) return@post
                        if (rate == null) {
                            say("I cannot reach the exchange " +
                                "rate, Isaac. Check internet.")
                        } else {
                            val total = direct.amount * rate
                            say("${direct.amount} ${direct.from} " +
                                "is about " +
                                String.format("%.2f", total) +
                                " ${direct.to}, Isaac.")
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
                        "Isaac. Set the time and tap save.")
                } catch (_: Exception) {
                    say("I could not open the calendar, Isaac.")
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
                    say("Email draft open, Isaac. " +
                        "Write it and tap send yourself.")
                } catch (_: Exception) {
                    AppCommands.openApp(this, "gmail")
                    say("Opening Gmail, Isaac.")
                }
                backToIdle(7000)
            }
            is Agent.Direct.RecordNote -> {
                Prefs.addNote(this, direct.text)
                captionAction("Note saved.")
                say("Note saved, Isaac.")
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
                    "Opening ${direct.query} on YouTube, Isaac. " +
                        "Tap the song to play."
                    else "I could not open YouTube, Isaac.")
                backToIdle(7000)
            }
            Agent.Direct.Wallpaper -> {
                try {
                    startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SET_WALLPAPER),
                        "Set wallpaper").addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK))
                    say("Pick a wallpaper, Isaac. " +
                        "Tap the picture, then Set.")
                } catch (_: Exception) {
                    say("Long-press the home screen, Isaac, " +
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
                        "installed, Isaac.")
                    backToIdle(6000)
                    return
                }
                val (pkg, display) = resolved
                if (pkg == packageName) {
                    say("I will not uninstall myself, Isaac.")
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
                            "Isaac. Android asks you last.")
                    } catch (_: Exception) {
                        say("I could not open uninstall " +
                            "for $display, Isaac.")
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
                    say(if (ok) "Notifications cleared, Isaac."
                        else "Shade open, Isaac — tap Clear all.")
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
                    say("Split screen, Isaac. Pick the " +
                        "second app.")
                    captionAction("Split screen on.")
                } else {
                    control?.pressRecents()
                    say("Recent apps open, Isaac. Long-press " +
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
                say("$label settings open, Isaac." +
                    if (direct.on != null) {
                        " Tap the switch to turn it " +
                            if (direct.on) "on." else "off."
                    } else " Tap the switch.")
            } catch (_: Exception) {
                say("I could not open $label settings, Isaac.")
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
        Offline.offlineReason(this)?.let { reason ->
            say("Offline, Isaac — $reason. Planning new " +
                "actions needs internet, but direct commands " +
                "work: open, tap, type, scroll, close.")
            showCaption("Offline ($reason) — agent planner " +
                "needs internet\n$goal", 9000)
            backToIdle(8000)
            return
        }
        val key = Prefs.geminiKey(this)
        if (key.isBlank()) {
            say("I heard \"$goal\", Isaac, but I need your " +
                "free Gemini key to plan that. Paste it in " +
                "xs settings, or say it as open, tap, timer, " +
                "weather.")
            backToIdle(9000)
            return
        }
        setPose(R.drawable.pose_think)
        catView.state = CatState.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        showCaption(
            "Heard: “$lastHeardText” → planning: “$goal”…", 8000)
        val screen = XsAccessibilityService.instance
            ?.readScreenTexts(30).orEmpty()
            .map { Eyes.maskSecrets(it) }
        Thread {
            val steps = GeminiClient.planSteps(key, goal, screen)
            handler.post {
                thinking = false
                if (destroyed) return@post
                if (steps.isEmpty()) {
                    say("I heard \"$goal\", Isaac, but I could " +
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
        if (destroyed || gen != controlFlowGen) return
        if (index >= steps.size) {
            setPose(R.drawable.pose_happy)
            catView.celebrate()
            say("Done, Isaac. " + Alive.praise(this, ""))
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
        val texts = control.readScreenTexts(30)
            .map { Eyes.maskSecrets(it) }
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
            setPose(R.drawable.pose_angry)
            say("I got stuck at step ${index + 1}, Isaac: " +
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
            setPose(R.drawable.pose_angry)
            say("I got stuck at step ${index + 1}, Isaac: " +
                "$stepLabel.")
            backToIdle(9000)
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        setPose(R.drawable.pose_think)
        catView.state = CatState.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        showCaption(
            "Step ${index + 1} did not verify ($why) — " +
                "replanning once…", 9000)
        val screen = XsAccessibilityService.instance
            ?.readScreenTexts(30).orEmpty()
            .map { Eyes.maskSecrets(it) }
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
                    setPose(R.drawable.pose_angry)
                    say(usable.firstOrNull()?.arg
                        ?: ("I got stuck at step " +
                            "${index + 1}, Isaac: $stepLabel. " +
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

    // ---------- sentry mode ----------
    private fun handleSentry(command: Sentry.Command) {
        when (command) {
            is Sentry.Command.Arm -> armSentry()
            is Sentry.Command.Disarm -> {
                if (Prefs.sentryArmed(this)) {
                    disarmSentry(announce = true)
                } else {
                    say("Sentry is already off, Isaac.")
                    captionAction("Sentry: off.")
                    backToIdle(5000)
                }
            }
            is Sentry.Command.Status -> {
                val armed = Prefs.sentryArmed(this)
                val last = Prefs.sentryLastAlertAt(this)
                val lastText = if (last > 0) {
                    " Last alert " + SimpleDateFormat(
                        "HH:mm", Locale.US).format(Date(last)) + "."
                } else " No alerts yet."
                val photoText = when {
                    !Prefs.sentryPhoto(this) -> " Photo off."
                    Sentry.hasCameraPermission(this) ->
                        " Front photo ready."
                    else -> " Photo needs camera permission " +
                        "in settings."
                }
                val telegramText =
                    if (Prefs.telegramBotToken(this).isNotBlank() &&
                        Prefs.telegramChatId(this).isNotBlank()
                    ) " Telegram alert set up."
                    else " Alerts stay on this phone " +
                        "(no Telegram set up)."
                say(
                    "Sentry is " + (if (armed) "on" else "off") +
                        ", Isaac." + lastText + photoText +
                        telegramText)
                captionAction(
                    "Sentry: " + if (armed) "ON" else "off")
                backToIdle(8000)
            }
        }
    }

    private fun armSentry() {
        Prefs.setSentryArmed(this, true)
        sentryArmedAt = SystemClock.elapsedRealtime()
        syncSentry()
        setPose(R.drawable.pose_think)
        val warn = if (Prefs.sentryPhoto(this) &&
            !Sentry.hasCameraPermission(this)
        ) {
            " Photo is on but camera permission is missing — " +
                "allow it in xs settings, or I alarm without " +
                "a photo."
        } else ""
        say(
            "Sentry on, Isaac. Lock the phone and put it down. " +
                "If someone picks it up and moves, I " +
                (if (Prefs.sentryAlarm(this)) "alarm, " else "") +
                "take a front photo and alert you. " +
                "Unlock, tap me, or say sentry off to stand " +
                "down." + warn)
        showCaption(
            "Sentry ON — motion guard while locked. " +
                "10s grace to put it down.", 9000)
        recordHistory(lastCommandText, "Sentry armed.")
        backToIdle(9000)
    }

    private fun disarmSentry(announce: Boolean) {
        handler.removeCallbacks(sentryAlertRunnable)
        sentryAlertPending = false
        Prefs.setSentryArmed(this, false)
        sentryDetector?.stop()
        stopSentryAlarm()
        if (announce) {
            setPose(R.drawable.pose_happy)
            say("Sentry off, Isaac. Standing down.")
            showCaption("Sentry OFF.", 5000)
            recordHistory(lastCommandText, "Sentry disarmed.")
            backToIdle(6000)
        }
    }

    /** Start/stop the motion detector to match Prefs. Called
     *  on service start, arm/disarm, and settings changes. */
    private fun syncSentry() {
        if (Prefs.sentryArmed(this)) {
            if (sentryArmedAt == 0L) {
                // Re-armed after a restart: short grace so
                // picking the phone up to check does not fire.
                sentryArmedAt = SystemClock.elapsedRealtime()
            }
            if (sentryDetector == null) {
                sentryDetector = Sentry.MotionDetector(this) {
                    handler.post { onSentryMotion() }
                }
            }
            sentryDetector?.start()
        } else {
            sentryDetector?.stop()
            stopSentryAlarm()
        }
    }

    private fun phoneLocked(): Boolean = try {
        val km = getSystemService(KEYGUARD_SERVICE)
            as? KeyguardManager
        km?.isKeyguardLocked == true
    } catch (_: Exception) { false }

    /**
     * Sustained motion while armed. Only fires screen-off or
     * locked, after the arm grace, max once per cooldown.
     * Alarm (optional) + notification + front photo saved
     * locally + coarse location; Telegram only if Isaac set
     * his own bot token/chat id in settings.
     */
    private fun onSentryMotion() {
        if (destroyed || !Prefs.sentryArmed(this)) return
        if (sentryAlertPending) return
        val interactiveNow = try {
            (getSystemService(POWER_SERVICE) as PowerManager)
                .isInteractive
        } catch (_: Exception) { screenOn }
        if (interactiveNow && !phoneLocked()) return
        if (SystemClock.elapsedRealtime() - sentryArmedAt <
            10_000
        ) return
        // 8s entry delay: Isaac picking his own phone up to
        // unlock stands sentry down before any alarm/photo.
        // A grab-and-go still gets the full alert.
        sentryAlertPending = true
        handler.postDelayed(sentryAlertRunnable, 8000)
    }

    private fun doSentryAlert() {
        if (destroyed || !Prefs.sentryArmed(this)) return
        val interactive = try {
            (getSystemService(POWER_SERVICE) as PowerManager)
                .isInteractive
        } catch (_: Exception) { screenOn }
        if (interactive && !phoneLocked()) return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - sentryArmedAt < 10_000) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - Prefs.sentryLastAlertAt(this) < 5 * 60_000) {
            return // cooldown: one alert per 5 minutes
        }
        Prefs.setSentryLastAlertAt(this, nowMs)
        val timeText = SimpleDateFormat(
            "HH:mm", Locale.US).format(Date(nowMs))
        val loc = lastKnownLocation()
        val locText = if (loc != null) {
            "Approx location: " +
                "%.4f, %.4f".format(loc.latitude, loc.longitude) +
                " https://maps.google.com/?q=" +
                "${loc.latitude},${loc.longitude}"
        } else {
            "Location unknown (no coarse location available)."
        }
        // Local alert log — stays on the phone.
        try {
            File(Sentry.sentryDir(this), "alerts.log")
                .appendText(
                    "$timeText motion alert. $locText\n")
        } catch (_: Exception) {}

        if (Prefs.sentryAlarm(this)) {
            startSentryAlarm()
        } else {
            say("Sentry alert, Isaac. Someone moved your phone.")
        }
        showSentryNotification(timeText)
        showCaption(
            "Sentry alert $timeText — motion while locked.",
            10000)

        val caption = "Sentry alert, Isaac — your phone " +
            "moved while locked at $timeText. $locText"
        val wantPhoto = Prefs.sentryPhoto(this) &&
            Sentry.hasCameraPermission(this)
        if (wantPhoto) {
            val photoFile = File(
                Sentry.sentryDir(this), "sentry-$nowMs.jpg")
            Sentry.captureFrontPhoto(this, photoFile) { photo ->
                handler.post {
                    if (destroyed) return@post
                    if (photo != null) {
                        showCaption(
                            "Sentry photo saved on phone " +
                                "(${photo.name}).", 9000)
                    } else {
                        showCaption(
                            "Sentry: photo failed, alert " +
                                "still logged on phone.", 9000)
                    }
                    sendSentryTelegram(photo, caption)
                }
            }
        } else {
            if (Prefs.sentryPhoto(this) &&
                !Sentry.hasCameraPermission(this)
            ) {
                showCaption(
                    "Sentry alert logged. No photo — camera " +
                        "permission missing in settings.", 9000)
            }
            sendSentryTelegram(null, caption)
        }
    }

    private fun sendSentryTelegram(photo: File?, caption: String) {
        val token = Prefs.telegramBotToken(this)
        val chatId = Prefs.telegramChatId(this)
        if (token.isBlank() || chatId.isBlank()) return
        Thread {
            val (ok, reason) = Sentry.sendTelegram(
                token, chatId, photo, caption)
            handler.post {
                if (!destroyed) showCaption(
                    "Sentry: $reason" +
                        if (ok) "." else " Alert stays local.",
                    9000)
            }
        }.start()
    }

    private fun showSentryNotification(timeText: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    "xs_sentry", "xs sentry alerts",
                    NotificationManager.IMPORTANCE_HIGH)
            )
            val open = PendingIntent.getActivity(
                this, 7, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )
            val notif = Notification.Builder(this, "xs_sentry")
                .setContentTitle("Sentry alert — phone moved")
                .setContentText(
                    "Motion while locked at $timeText. " +
                        "Photo/alert saved in xs settings.")
                .setSmallIcon(R.drawable.pose_angry)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(77, notif)
        } catch (_: Exception) {}
    }

    private fun startSentryAlarm() {
        stopSentryAlarm()
        try {
            val am = getSystemService(AUDIO_SERVICE)
                as AudioManager
            sentryRingPrevVolume = am.getStreamVolume(
                AudioManager.STREAM_ALARM)
            am.setStreamVolume(
                AudioManager.STREAM_ALARM,
                am.getStreamMaxVolume(AudioManager.STREAM_ALARM),
                0)
            val uri = RingtoneManager.getDefaultUri(
                RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(
                    RingtoneManager.TYPE_RINGTONE)
            sentryRing = RingtoneManager.getRingtone(this, uri)
            sentryRing?.audioAttributes =
                android.media.AudioAttributes.Builder()
                    .setUsage(
                        android.media.AudioAttributes
                            .USAGE_ALARM)
                    .build()
            sentryRing?.play()
            val vibrator = getSystemService(VIBRATOR_SERVICE)
                as? Vibrator
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(
                        longArrayOf(0, 500, 200, 500), 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(longArrayOf(0, 500, 200, 500), 0)
            }
            // Auto-stop: loud, but never forever.
            handler.postDelayed({ stopSentryAlarm() }, 30_000)
        } catch (_: Exception) {
            sentryRing = null
        }
    }

    private fun stopSentryAlarm() {
        try { sentryRing?.stop() } catch (_: Exception) {}
        sentryRing = null
        try {
            (getSystemService(VIBRATOR_SERVICE) as? Vibrator)
                ?.cancel()
        } catch (_: Exception) {}
        if (sentryRingPrevVolume >= 0) {
            try {
                (getSystemService(AUDIO_SERVICE) as AudioManager)
                    .setStreamVolume(
                        AudioManager.STREAM_ALARM,
                        sentryRingPrevVolume, 0)
            } catch (_: Exception) {}
            sentryRingPrevVolume = -1
        }
    }

    // ---------- max automation ----------
    /**
     * Routines, research, reply drafts, post reminders and
     * the daily queue. xs does every step; send/post/pay/
     * delete steps stop for Isaac's spoken yes first.
     */
    private fun handleAutomation(command: Automation.Command) {
        if (!Prefs.automationOn(this) &&
            command !is Automation.Command.Status
        ) {
            say("Automation is off, Isaac. Turn it on in " +
                "settings, Companion, Automation.")
            backToIdle(7000)
            return
        }
        when (command) {
            is Automation.Command.CreateRoutine -> {
                if (!Prefs.automationRoutines(this)) {
                    say("Routines are off in settings, Isaac.")
                    backToIdle(6000); return
                }
                if (Automation.saveRoutine(
                        this, command.name, command.steps)) {
                    setPose(R.drawable.pose_happy)
                    say("Routine ${command.name} saved, Isaac — " +
                        "${command.steps.size} steps. Say run " +
                        "routine ${command.name}.")
                    captionAction(
                        "Routine ${command.name}: " +
                            command.steps.joinToString(" • "))
                } else {
                    say("I could not save that routine, Isaac.")
                }
                backToIdle(8000)
            }
            is Automation.Command.RunRoutine -> {
                val steps = Automation.routineSteps(
                    this, command.name)
                if (steps.isEmpty()) {
                    val names = Automation.routineNames(this)
                    say(if (names.isEmpty()) {
                        "No routines yet, Isaac. Say create " +
                            "routine called morning do weather " +
                            "then briefing."
                    } else {
                        "No routine ${command.name}, Isaac. " +
                            "Yours: ${names.joinToString(", ")}."
                    })
                    backToIdle(8000); return
                }
                runAutomationSteps(
                    "routine ${command.name}", steps)
            }
            Automation.Command.ListRoutines -> {
                val names = Automation.routineNames(this)
                say(if (names.isEmpty()) {
                    "No routines yet, Isaac. Say create " +
                        "routine called morning do weather " +
                        "then briefing."
                } else {
                    "Your routines, Isaac: " +
                        names.joinToString(", ") +
                        ". Say run routine, then the name."
                })
                captionAction(
                    "Routines: " +
                        names.ifEmpty { listOf("none") }
                            .joinToString(", "))
                backToIdle(8000)
            }
            is Automation.Command.DeleteRoutine ->
                askConfirm("delete routine ${command.name}") {
                    val done = Automation.deleteRoutine(
                        this, command.name)
                    say(if (done) {
                        "Routine ${command.name} deleted, Isaac."
                    } else {
                        "No routine ${command.name}, Isaac."
                    })
                    backToIdle(6000)
                }
            is Automation.Command.Research -> {
                if (!Prefs.automationResearch(this)) {
                    say("Research automation is off in " +
                        "settings, Isaac.")
                    backToIdle(6000); return
                }
                val app = command.app.ifBlank { "youtube" }
                researchFlow(app, command.query)
            }
            Automation.Command.DraftReply -> {
                val event = pendingNotifFresh()
                if (event == null) {
                    say("No new message waiting, Isaac. " +
                        "When one arrives I will draft a " +
                        "reply and ask before sending.")
                    backToIdle(7000)
                } else {
                    draftReplyFor(event)
                }
            }
            is Automation.Command.SchedulePost -> {
                if (!Prefs.automationPostReminders(this)) {
                    say("Post reminders are off in settings, " +
                        "Isaac.")
                    backToIdle(6000); return
                }
                val at = Automation.postTimeMillis(
                    command.whenText)
                    ?: (System.currentTimeMillis() +
                        3 * 60 * 60 * 1000L)
                Reminders.add(
                    this, at,
                    "Post ${command.what} — ready when " +
                        "you say yes, Isaac.",
                    "post")
                val fmt = java.text.SimpleDateFormat(
                    "EEE h:mm a", java.util.Locale.US)
                setPose(R.drawable.pose_happy)
                say("Post reminder set, Isaac: " +
                    "${command.what}, ${fmt.format(
                        java.util.Date(at))}. I will remind " +
                    "you; posting still needs your yes.")
                captionAction(
                    "Post ${command.what} → " +
                        fmt.format(java.util.Date(at)))
                backToIdle(8000)
            }
            Automation.Command.ListPosts -> {
                val posts = Reminders.all(this)
                    .filter { it.kind == "post" }
                say(if (posts.isEmpty()) {
                    "No post reminders, Isaac. Say schedule " +
                        "post reel tomorrow at 6 pm."
                } else {
                    "Post reminders, Isaac: " +
                        posts.joinToString("; ") { it.text }
                })
                backToIdle(9000)
            }
            is Automation.Command.QueueAdd -> {
                if (!Prefs.automationTaskQueue(this)) {
                    say("Task queue is off in settings, Isaac.")
                    backToIdle(6000); return
                }
                val size = Automation.queueAdd(
                    this, command.task)
                if (size < 0) {
                    say("That looks like a secret, Isaac — " +
                        "never queued.")
                } else {
                    setPose(R.drawable.pose_happy)
                    say("Queued, Isaac — $size task(s) today. " +
                        "Say run my queue when ready.")
                    captionAction("Queue + ${command.task}")
                }
                backToIdle(7000)
            }
            Automation.Command.QueueList -> {
                val q = Automation.queue(this)
                say(if (q.isEmpty()) {
                    "Queue empty, Isaac. Say add to queue, " +
                        "then the task."
                } else {
                    "Your queue, Isaac: " +
                        q.mapIndexed { i, t -> "${i + 1}. $t" }
                            .joinToString(" ")
                })
                captionAction(
                    "Queue: " + q.ifEmpty { listOf("empty") }
                        .joinToString(" • "))
                backToIdle(9000)
            }
            Automation.Command.QueueRun -> {
                val q = Automation.queue(this)
                if (q.isEmpty()) {
                    say("Queue empty, Isaac — nothing to run.")
                    backToIdle(6000); return
                }
                Automation.queueClear(this)
                runAutomationSteps("your queue", q)
            }
            Automation.Command.QueueClear ->
                askConfirm("clear your task queue") {
                    Automation.queueClear(this)
                    say("Queue cleared, Isaac.")
                    backToIdle(5000)
                }
            Automation.Command.Status -> {
                say(Automation.statusLine(this) +
                    " I do every step; send, post, pay and " +
                    "delete always ask your yes first.")
                captionAction(Automation.statusLine(this))
                backToIdle(9000)
            }
        }
    }

    /** Run steps via the multi-task engine; dangerous
     *  send/post/pay/delete steps get ONE spoken yes up
     *  front, and each such step still confirms in its
     *  own flow where one exists. */
    private fun runAutomationSteps(
        label: String, steps: List<String>
    ) {
        val dangerous = Automation.dangerousSteps(steps)
        if (dangerous.isEmpty()) {
            say("Running $label, Isaac — " +
                "${steps.size} steps.")
            startMultiTask(steps)
            return
        }
        askConfirm(
            "run $label including: " +
                dangerous.joinToString("; ")
        ) {
            startMultiTask(steps)
        }
    }

    /**
     * Research on YouTube/Instagram: open app, tap search,
     * type query, tap first matching result, scroll twice
     * reading screen text, summarise with Gemini (masked
     * text only), save the idea to reel ideas + notes.
     * Any failed step stops honestly with what was read.
     */
    private fun researchFlow(app: String, query: String) {
        val control = XsAccessibilityService.instance
        if (control == null ||
            !XsAccessibilityService.isEnabled(this)
        ) {
            say("Phone control is off, Isaac, so I cannot " +
                "research inside $app. Turn on xs phone " +
                "control in settings first.")
            backToIdle(8000); return
        }
        val gen = ++controlFlowGen
        val opened = AppCommands.openApp(this, app)
        if (opened == null) {
            say("I could not find $app installed, Isaac.")
            backToIdle(6000); return
        }
        markAppOpened()
        setPose(R.drawable.pose_think)
        captionAction("Researching $query on $opened…")
        say("Researching $query on $opened, Isaac.")
        handler.postDelayed({
            if (destroyed || gen != controlFlowGen) {
                return@postDelayed
            }
            val c = XsAccessibilityService.instance
                ?: return@postDelayed
            val searched = c.clickDescription("search") ||
                c.clickText("search") != null
            if (!searched) {
                say("I opened $opened but cannot see its " +
                    "search button, Isaac. Tap search, " +
                    "then say research again.")
                backToIdle(8000); return@postDelayed
            }
            handler.postDelayed({
                if (destroyed || gen != controlFlowGen) {
                    return@postDelayed
                }
                val c2 = XsAccessibilityService.instance
                    ?: return@postDelayed
                if (c2.typeText(query) != "ok") {
                    say("Search is open but I could not " +
                        "type, Isaac. Type $query and I " +
                        "will read the results.")
                    backToIdle(8000); return@postDelayed
                }
                handler.postDelayed({
                    if (destroyed || gen != controlFlowGen) {
                        return@postDelayed
                    }
                    val c3 = XsAccessibilityService.instance
                        ?: return@postDelayed
                    // Submit: tap first suggestion matching
                    // the query, else the search action text.
                    c3.clickText(query)
                        ?: c3.clickDescription("search")
                    collectResearch(app, query, gen, 0,
                        mutableListOf())
                }, 1600)
            }, 1400)
        }, 2400)
    }

    private fun collectResearch(
        app: String, query: String, gen: Int,
        round: Int, found: MutableList<String>
    ) {
        handler.postDelayed({
            if (destroyed || gen != controlFlowGen) {
                return@postDelayed
            }
            val c = XsAccessibilityService.instance
                ?: return@postDelayed
            if (c.hasPasswordField()) {
                say("Password screen, Isaac — research " +
                    "stopped, I read nothing.")
                backToIdle(7000); return@postDelayed
            }
            c.readScreenTexts(40)
                .map { Eyes.maskSecrets(it.trim()) }
                .filter { it.length >= 3 }
                .forEach {
                    if (it !in found) found.add(it)
                }
            captionAction(
                "Research $query: read ${found.size} " +
                    "lines (scroll ${round + 1}/3)…")
            if (round < 2) {
                c.scroll(true)
                collectResearch(app, query, gen,
                    round + 1, found)
                return@postDelayed
            }
            summariseResearch(app, query, found)
        }, 2200)
    }

    private fun summariseResearch(
        app: String, query: String, found: List<String>
    ) {
        if (found.isEmpty()) {
            say("I searched $app for $query but could " +
                "not read results, Isaac. The app may " +
                "hide its text.")
            backToIdle(8000); return
        }
        val key = Prefs.geminiKey(this)
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        Thread {
            val answer = GeminiClient.vision(
                key,
                Automation.researchPrompt(app, query, found),
                null)
            handler.post {
                thinking = false
                if (destroyed) return@post
                setPose(R.drawable.pose_happy)
                say(answer)
                showCaption(
                    "Research $query on $app:\n$answer",
                    14000)
                recordHistory(
                    "research $query on $app", answer)
                // Save the idea: reel bank + notes.
                XsCompanion.reelSave(
                    this, "$query ($app): " +
                        answer.take(160))
                Prefs.addNote(
                    this, "Research $query on $app: " +
                        answer.take(300))
                backToIdle(14000)
                scheduleWake(WAKE_RESTART_MS)
            }
        }.start()
    }

    /**
     * Auto-reply draft: Gemini writes one short reply in
     * Isaac's voice from the (code-masked) message; xs
     * speaks it and ONLY sends on his yes. Scam-looking
     * messages never get a draft.
     */
    private fun draftReplyFor(event: NotificationHub.Event) {
        if (XsCompanion.scamCheck(event.text)
                .startsWith("Warning")
        ) {
            say("That message looks like a scam, Isaac — " +
                "no draft, do not reply or tap links.")
            backToIdle(8000); return
        }
        val key = Prefs.geminiKey(this)
        if (key.isBlank()) {
            say("I need your Gemini key to draft replies, " +
                "Isaac. Say reply and dictate it instead.")
            backToIdle(8000); return
        }
        setPose(R.drawable.pose_think)
        captionAction(
            "Drafting reply to ${event.sender}…")
        Thread {
            val draft = GeminiClient.vision(
                key,
                Automation.draftPrompt(
                    event.appLabel, event.sender,
                    event.text.take(400)),
                null).trim().trim('"')
            handler.post {
                if (destroyed ||
                    pendingNotifFresh() !== event
                ) return@post
                if (draft.isBlank() ||
                    LearnedMemory.looksSecret(draft) ||
                    draft.startsWith("Gemini") ||
                    draft.startsWith("I need your")
                ) {
                    say("Draft failed, Isaac. Reply, open, " +
                        "or ignore?")
                    backToIdle(9000); return@post
                }
                pendingDraft = draft
                pendingNotifAt =
                    SystemClock.elapsedRealtime()
                setPose(R.drawable.pose_wave)
                say("Draft reply to ${event.sender}: " +
                    "\"$draft\" Say yes to send, no to " +
                    "ignore, or reply with your own words.")
                showCaption(
                    "Draft → ${event.sender}: $draft\n" +
                        "Yes send / no ignore / reply …",
                    14000)
                if (listenMode() ==
                    Prefs.ListenMode.TAP_ONLY
                ) {
                    handler.postDelayed({
                        if (pendingDraft.isNotBlank() &&
                            !destroyed
                        ) startCommandListen()
                    }, 7000)
                }
                backToIdle(14000)
            }
        }.start()
    }

    /** Isaac said yes to the draft: that yes IS the send
     *  confirmation. Inline reply first; fallback flows
     *  ask again before their own send tap. */
    private fun sendDraftNow(
        event: NotificationHub.Event, message: String
    ) {
        clearPendingNotif()
        if (NotificationHub.sendReply(event, message)) {
            setPose(R.drawable.pose_happy)
            catView.celebrate()
            captionAction(
                "Replied to ${event.sender} on " +
                    "${event.appLabel}.")
            say("Sent to ${event.sender}, Isaac.")
            backToIdle(6000)
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        when (event.appLabel) {
            "WhatsApp" ->
                whatsAppSendFlow(event.sender, message)
            else -> confirmNotificationReply(event, message)
        }
    }

    // ---------- multi-task queue ----------
    private fun startMultiTask(tasks: List<String>) {
        val gen = ++multiGen
        multiQueue = ArrayDeque(tasks)
        multiTotal = tasks.size
        multiIndex = 0
        setPose(R.drawable.pose_happy)
        say("Okay, Isaac — ${tasks.size} tasks, one by one.")
        showCaption(
            "Multi-task (${tasks.size}): " +
                tasks.joinToString("  •  "), 9000)
        recordHistory(
            lastCommandText,
            "Multi-task: " + tasks.joinToString("; "))
        handler.postDelayed({ executeNextMulti(gen) }, 1600)
    }

    private fun cancelMultiTask() {
        if (multiQueue.isNotEmpty()) {
            showCaption(
                "Multi-task cancelled — " +
                    "${multiQueue.size} task(s) dropped.", 5000)
        }
        multiGen++
        multiQueue.clear()
        multiTotal = 0
        multiIndex = 0
    }

    private fun executeNextMulti(gen: Int) {
        if (destroyed || gen != multiGen) return
        val task = multiQueue.removeFirstOrNull()
        if (task == null) {
            if (multiTotal > 0) {
                catView.celebrate()
                say("Done, Isaac — all $multiTotal tasks. " +
                    Alive.praise(this, ""))
                showCaption(
                    "Multi-task done: $multiTotal/$multiTotal.",
                    7000)
            }
            multiTotal = 0
            multiIndex = 0
            backToIdle(7000)
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        multiIndex++
        showCaption(
            "Task $multiIndex/$multiTotal: $task", 6000)
        handler.postDelayed({
            if (destroyed || gen != multiGen) return@postDelayed
            handleUserText(task, task)
            waitMulti(gen, SystemClock.elapsedRealtime())
        }, 900)
    }

    /**
     * Wait for the current task to settle before the next:
     * speech finished, brain answered, and any dangerous-step
     * confirmation answered (yes runs it, no skips it, the
     * rest still continue). 45s cap so a stuck task cannot
     * block the queue forever. "stop" cancels via multiGen.
     */
    private fun waitMulti(gen: Int, startedAt: Long) {
        handler.postDelayed({
            if (destroyed || gen != multiGen) return@postDelayed
            val busy = speaking || thinking ||
                pendingConfirmAction != null
            val waited = SystemClock.elapsedRealtime() - startedAt
            if (busy && waited < 45_000) {
                waitMulti(gen, startedAt)
            } else {
                executeNextMulti(gen)
            }
        }, 700)
    }

    private fun captionAction(text: String) {
        showCaption("Heard: “$lastHeardText” → $text", 7000)
    }

    private fun doTap(target: String) {
        val control = XsAccessibilityService.instance
        val tapped = control?.clickText(target)
            ?: control?.takeIf { it.clickDescription(target) }?.let { target }
        if (tapped != null) {
            setPose(R.drawable.pose_happy)
            captionAction("Tapped \"$tapped\".")
            say("Tapped $tapped.")
            recordHistory(lastCommandText, "Tapped $tapped.")
        } else {
            setPose(R.drawable.pose_angry)
            captionAction("No \"$target\" on screen.")
            say("I do not see \"$target\" on this screen, Isaac. " +
                "Say read screen and I will tell you what is here.")
        }
        backToIdle(6000)
    }

    private fun doType(textToType: String) {
        val control = XsAccessibilityService.instance
        if (control == null) {
            say("Phone control is off, Isaac.")
            return
        }
        if (LearnedMemory.looksSecret(textToType)) {
            setPose(R.drawable.pose_angry)
            say("That looks like a secret, Isaac. I never type " +
                "passwords, PINs or codes. Type that yourself.")
            captionAction("Refused: secret text.")
            backToIdle(7000)
            return
        }
        when (control.typeText(textToType)) {
            "ok" -> {
                setPose(R.drawable.pose_happy)
                captionAction("Typed \"$textToType\".")
                say("Typed it, Isaac. Say send it when you are ready — " +
                    "I will ask before sending.")
            }
            "password" -> {
                setPose(R.drawable.pose_angry)
                captionAction("Refused: password field.")
                say("That is a password field, Isaac. I never type " +
                    "passwords. You type that one yourself.")
            }
            else -> {
                setPose(R.drawable.pose_think)
                captionAction("No text field found.")
                say("No text box here, Isaac. Tap the box first, " +
                    "or say tap, then the box name.")
            }
        }
        backToIdle(7000)
    }

    /** Ask Isaac's spoken yes before a dangerous/send action. */
    private fun askConfirm(label: String, action: () -> Unit) {
        pendingConfirmLabel = label
        pendingConfirmAction = action
        pendingConfirmAt = SystemClock.elapsedRealtime()
        setPose(R.drawable.pose_think)
        say("Ready to $label, Isaac. Say yes to do it, " +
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
            say("WhatsApp is not installed, Isaac.")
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
                say("Phone control turned off, Isaac. Stopped.")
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
                    "in WhatsApp, Isaac. Open the chat yourself, " +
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
                    say("I could not type in WhatsApp search, Isaac. Stopped.")
                    captionAction("WhatsApp search typing failed.")
                    backToIdle(8000)
                    return@postDelayed
                }
                handler.postDelayed({
                    if (destroyed || gen != controlFlowGen) return@postDelayed
                    val c2 = XsAccessibilityService.instance
                        ?: return@postDelayed
                    if (c2.clickText(name) == null) {
                        say("No chat named $name found, Isaac. " +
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
                    "Isaac. Nothing sent.")
                captionAction("WhatsApp: typing failed, nothing sent.")
                backToIdle(8000)
                return@postDelayed
            }
            captionAction("Typed to $name: \"$message\" — waiting your yes.")
            // The send tap ALWAYS needs Isaac's spoken yes.
            askConfirm("send to $name on WhatsApp: \"$message\"") {
                val c = XsAccessibilityService.instance
                val tapped = c?.clickDescription("send") == true ||
                    c?.clickText("send") != null
                captionAction(
                    if (tapped) "Sent to $name on WhatsApp."
                    else "Send button not found — not sent.")
                say(
                    if (tapped) "Sent to $name, Isaac."
                    else "I could not find the send button, Isaac. " +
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
            say("Accessibility settings open, Isaac. Find xs phone " +
                "control in the list, tap it, switch it on, tap allow.")
            showCaption(
                "Steps: xs phone control → tap → on → allow.", 10000)
        } catch (_: Exception) {
            say("I could not open accessibility settings, Isaac. " +
                "Open Settings, search accessibility, find xs phone control.")
            showCaption("Settings → search accessibility → xs phone control.", 10000)
        }
        backToIdle(9000)
    }

    // ---------- notification awareness ----------
    /**
     * New WhatsApp/Instagram (toggle: Messenger/Telegram)
     * message. Announce now, or queue while speaking, thinking,
     * on a call, screen off, or tap-paused — never talk over a
     * call, never read messages aloud to a dark pocket.
     * Text arrives code-masked and stays on the phone.
     */
    private fun onNotificationEvent(event: NotificationHub.Event) {
        if (destroyed) return
        if (Prefs.notifSnoozeUntil(this) > System.currentTimeMillis()) return
        val hash = notifHash(event)
        val now = SystemClock.elapsedRealtime()
        if (hash == lastNotifAnnouncedHash &&
            now - lastNotifAnnouncedAt < 2 * 60 * 1000L
        ) return // dedupe (listener dedupes too)
        if (notifQueue.any {
                it.packageName == event.packageName &&
                    it.sender == event.sender && it.text == event.text
            }
        ) return
        notifQueue.add(event)
        while (notifQueue.size > 10) notifQueue.removeAt(0)
        tryAnnounceQueuedNotif()
    }

    private fun inCallNow(): Boolean {
        if (NotificationHub.callUntilMs > System.currentTimeMillis()) return true
        return try {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            am.mode == AudioManager.MODE_IN_CALL ||
                am.mode == AudioManager.MODE_RINGTONE
        } catch (_: Exception) { false }
    }

    /** Announce the oldest held notification if the moment is
     *  right. Returns true when one was announced. */
    private fun tryAnnounceQueuedNotif(): Boolean {
        if (destroyed || notifQueue.isEmpty()) return false
        val nowMs = System.currentTimeMillis()
        notifQueue.removeAll { nowMs - it.postedAt > NOTIF_QUEUE_MS }
        if (notifQueue.isEmpty()) return false
        if (Prefs.gameModeQuiet(this)) return false
        if (speaking || thinking || !screenOn || isLocked() ||
            pendingUnlockCheck.isNotEmpty() || inCallNow() ||
            manualListeningPaused || pendingConfirmAction != null ||
            pendingClarifyCandidate.isNotEmpty()
        ) return false
        val event = notifQueue.removeAt(0)
        announceNotification(event)
        return true
    }

    private fun announceNotification(event: NotificationHub.Event) {
        pendingNotif = event
        pendingNotifAt = SystemClock.elapsedRealtime()
        awaitingReplyText = false
        lastTopic = "notification"
        lastNotifAnnouncedHash = notifHash(event)
        lastNotifAnnouncedAt = SystemClock.elapsedRealtime()
        setPose(R.drawable.pose_wave)
        // Security: scam signs in the message get a warning
        // before he taps anything. Local heuristic only.
        val scamWarn = if (Prefs.companionSecurity(this) &&
            XsCompanion.scamCheck(event.text)
                .startsWith("Warning")
        ) {
            " Warning, Isaac — this looks like a scam. " +
                "Do not tap links or send codes."
        } else ""
        val spokenText = event.text.take(180)
        val question = when {
            event.isReel ->
                "New ${event.appLabel} reel from ${event.sender}. " +
                    "What do you want to do, Isaac? Open it, or ignore?"
            event.hasReply ->
                "New ${event.appLabel} from ${event.sender}: " +
                    "$spokenText. What do you want to do, Isaac? " +
                    "Reply, open, or ignore?"
            else ->
                "New ${event.appLabel} from ${event.sender}: " +
                    "$spokenText. What do you want to do, Isaac? " +
                    "Open, or ignore?" + scamWarn
        }
        val caption = "📩 ${event.appLabel} · ${event.sender}: " +
            "${event.text}\nReply / open / ignore?"
        // Max automation: draft the reply for him; his yes
        // is the only send button. Message text (already
        // code-masked) goes to his own Gemini key for the
        // draft — disclosed in settings, switchable off.
        if (Prefs.automationOn(this) &&
            Prefs.automationAutoReply(this) &&
            event.hasReply && !event.isReel &&
            Prefs.notifVoiceOn(this) &&
            Prefs.geminiKey(this).isNotBlank() &&
            !XsCompanion.scamCheck(event.text)
                .startsWith("Warning")
        ) {
            say("New ${event.appLabel} from ${event.sender}: " +
                "$spokenText. Drafting your reply, Isaac.")
            showCaption(caption, 14000)
            draftReplyFor(event)
            backToIdle(14000)
            return
        }
        if (Prefs.notifVoiceOn(this)) {
            say(question)
            showCaption(caption, 12000)
        } else {
            // Caption-only mode: no voice, still answerable.
            showCaption(caption, 12000)
            refreshListeningVisual()
            scheduleWake(WAKE_RESTART_MS)
        }
        // Tap-only mode: open one explicit listen for the answer
        // after the question finishes speaking.
        if (listenMode() == Prefs.ListenMode.TAP_ONLY) {
            handler.postDelayed({
                if (pendingNotif != null && !destroyed) startCommandListen()
            }, 6000)
        }
        backToIdle(12000)
    }


    private fun notifHash(event: NotificationHub.Event): Int =
        "${event.packageName}|${event.sender}|${event.text}"
            .hashCode()

    private fun isLocked(): Boolean = try {
        (getSystemService(KEYGUARD_SERVICE)
            as? KeyguardManager)?.isKeyguardLocked == true
    } catch (_: Exception) { false }

    /**
     * Unlock message check (Isaac 2026-12-20): on unlock, if
     * WhatsApp messages / Instagram reels queued while the
     * phone was locked, greet with counts + senders first —
     * "You have new messages in WhatsApp from … Want to
     * check?" — and listen. Yes opens the exact chat/reel,
     * no ignores that app and asks the other one, then the
     * normal greeting follows. WhatsApp is asked before
     * Instagram. Each message is presented once only
     * (presented hashes), message text is never spoken in
     * the summary (senders only; text arrived code-masked),
     * nights stay quiet, and the greeting cooldown does not
     * hide genuinely new messages — dedupe is the cooldown.
     * Returns true when the check spoke.
     */
    private fun maybeUnlockNotifCheck(): Boolean {
        if (destroyed || speaking || thinking ||
            manualListeningPaused || isLocked() ||
            Prefs.gameModeQuiet(this) || inCallNow() ||
            pendingConfirmAction != null ||
            pendingUnlockCheck.isNotEmpty() ||
            !Prefs.unlockCompanionOn(this) ||
            !Prefs.unlockNotifCheckOn(this) ||
            Prefs.notifSnoozeUntil(this) >
                System.currentTimeMillis()
        ) return false
        val hour = LocalAbilities.hourNow()
        if (hour >= 23 || hour < 7) return false // nights quiet
        val nowMs = System.currentTimeMillis()
        notifQueue.removeAll {
            nowMs - it.postedAt > NOTIF_QUEUE_MS ||
                notifHash(it) in unlockCheckPresented
        }
        val group = listOf("WhatsApp", "Instagram")
            .firstNotNullOfOrNull { app ->
                notifQueue.filter { it.appLabel == app }
                    .takeIf { it.isNotEmpty() }
            } ?: return false
        notifQueue.removeAll(group.toSet())
        if (unlockCheckPresented.size > 200) {
            unlockCheckPresented.clear()
        }
        group.forEach {
            unlockCheckPresented.add(notifHash(it))
        }
        pendingUnlockCheck = group
        pendingUnlockCheckAt = SystemClock.elapsedRealtime()
        XsCompanion.markUnlockGreeted(this)
        lastTopic = "notification"
        val app = group.first().appLabel
        val senders = group.map { it.sender }.distinct()
        val from = when {
            senders.size == 1 -> senders[0]
            senders.size == 2 ->
                "${senders[0]} and ${senders[1]}"
            else -> senders.take(3).joinToString(", ") +
                if (senders.size > 3) " and others" else ""
        }
        val reels = group.count { it.isReel }
        val msgs = group.size - reels
        val what = when {
            app == "Instagram" && msgs == 0 ->
                if (reels == 1) "a new reel in Instagram"
                else "$reels new reels in Instagram"
            app == "Instagram" && reels > 0 ->
                "$msgs new ${if (msgs == 1) "message" else "messages"}" +
                    " and $reels new " +
                    "${if (reels == 1) "reel" else "reels"} " +
                    "in Instagram"
            group.size == 1 -> "a new message in $app"
            else -> "${group.size} new messages in $app"
        }
        val otherWaiting = notifQueue.any {
            it.appLabel == "WhatsApp" ||
                it.appLabel == "Instagram"
        }
        val scamWarn = if (Prefs.companionSecurity(this) &&
            group.any {
                XsCompanion.scamCheck(it.text)
                    .startsWith("Warning")
            }
        ) {
            " Warning, Isaac — one looks like a scam. " +
                "Do not tap links or send codes."
        } else ""
        val line = "Welcome back, Isaac. You have $what " +
            "from $from. Want to check?" +
            (if (otherWaiting) {
                " The other app has something new too."
            } else "") + scamWarn
        val caption = "📩 $app · ${group.size} new · $from\n" +
            "Want to check? Yes / no"
        setPose(R.drawable.pose_wave)
        if (Prefs.notifVoiceOn(this)) {
            companionListenAfterSpeech = true
            say(line)
            showCaption(caption, 12000)
        } else {
            showCaption(caption, 12000)
            refreshListeningVisual()
            scheduleWake(WAKE_RESTART_MS)
            if (listenMode() == Prefs.ListenMode.TAP_ONLY) {
                handler.postDelayed({
                    if (pendingUnlockCheck.isNotEmpty() &&
                        !destroyed
                    ) startCommandListen()
                }, 1500)
            }
        }
        backToIdle(12000)
        return true
    }

    private fun pendingUnlockCheckFresh(): Boolean {
        if (pendingUnlockCheck.isEmpty()) return false
        if (SystemClock.elapsedRealtime() -
            pendingUnlockCheckAt > NOTIF_ANSWER_MS
        ) {
            // No answer: presented once, never re-asked.
            pendingUnlockCheck = emptyList()
            return false
        }
        return true
    }

    /** After no-to-everything: morning briefing if due,
     *  else the normal short phone greeting + listen. */
    private fun finishUnlockCheck() {
        if (maybeMorningGreeting()) {
            refreshListeningVisual()
            return
        }
        val line = "Okay, Isaac. Instagram, WhatsApp, " +
            "or what do you want to do?"
        pendingCompanionOffer = XsCompanion.Offer.NONE
        pendingCompanionScroll = false
        pendingCompanionKind = "greeting"
        pendingCompanionAt = SystemClock.elapsedRealtime()
        setPose(R.drawable.pose_wave)
        if (Prefs.notifVoiceOn(this)) {
            companionListenAfterSpeech = true
            say(line)
        } else {
            scheduleWake(WAKE_RESTART_MS)
            if (listenMode() == Prefs.ListenMode.TAP_ONLY) {
                handler.postDelayed({
                    if (!destroyed) startCommandListen()
                }, 1200)
            }
        }
        showCaption(line, 10000)
        backToIdle(10000)
    }

    /**
     * Isaac's answer to the unlock "want to check?". Yes
     * opens the exact latest chat/reel (content intent,
     * app-open fallback); no ignores that app and asks the
     * other one, then the normal greeting; naming the other
     * app switches to it; "reply …" reuses the normal
     * notification reply flow (spoken-yes confirm). Any
     * other phrase clears the check and routes normally —
     * his real command always wins.
     */
    private fun handleUnlockCheckAnswer(
        rawHeard: String
    ): Boolean {
        if (!pendingUnlockCheckFresh()) return false
        val group = pendingUnlockCheck
        val latest = group.maxByOrNull { it.postedAt }
            ?: return false
        val app = latest.appLabel
        val (_, stripped) = splitWake(rawHeard)
        val text = Comprehension.normalize(this, stripped)
        if (text.isBlank()) return false
        lastHeardText = rawHeard.trim()
        lastHeardAt = SystemClock.elapsedRealtime()
        fun clear() { pendingUnlockCheck = emptyList() }
        when {
            text in setOf(
                "yes", "yeah", "yep", "ok", "okay", "check",
                "yes check", "open", "open it", "show me",
                "read it", "please", "open chat",
                "open ${app.lowercase(Locale.US)}"
            ) -> {
                clear()
                markAppOpened()
                val opened = NotificationHub.open(latest) ||
                    AppCommands.openApp(this, app) != null
                setPose(R.drawable.pose_happy)
                say(
                    if (opened) "Opening $app, Isaac."
                    else "I could not open $app, Isaac.")
                showCaption(
                    "Heard: “$rawHeard” → opening $app " +
                        "(${latest.sender}).", 6000)
                scheduleWake(WAKE_RESTART_MS)
                return true
            }
            text in setOf(
                "no", "nope", "ignore", "ignore it",
                "ignore that", "later", "not now",
                "leave it", "dismiss", "nothing"
            ) -> {
                clear()
                showCaption(
                    "Heard: “$rawHeard” → ignored $app.", 4000)
                // Other app waiting? Ask it now; else the
                // normal Instagram/WhatsApp greeting.
                if (!maybeUnlockNotifCheck()) {
                    finishUnlockCheck()
                }
                return true
            }
            text in setOf(
                "snooze", "snooze it",
                "snooze notifications", "quiet"
            ) -> {
                clear()
                notifQueue.clear()
                Prefs.setNotifSnoozeUntil(
                    this,
                    System.currentTimeMillis() +
                        NOTIF_SNOOZE_MS)
                setPose(R.drawable.pose_sleep)
                say("Notifications snoozed for " +
                    "30 minutes, Isaac.")
                scheduleWake(WAKE_RESTART_MS)
                return true
            }
            // Naming the other app = check that one instead.
            (text in setOf("instagram", "insta") &&
                app == "WhatsApp") ||
                (text in setOf("whatsapp", "whats app") &&
                    app == "Instagram") -> {
                clear()
                if (!maybeUnlockNotifCheck()) {
                    finishUnlockCheck()
                }
                return true
            }
            text == "reply" || text == "reply to it" ||
                text.startsWith("reply ") ||
                text.startsWith("say ") ||
                text.startsWith("tell him ") ||
                text.startsWith("tell her ") -> {
                clear()
                pendingNotif = latest
                pendingNotifAt =
                    SystemClock.elapsedRealtime()
                awaitingReplyText = false
                return handleNotificationAnswer(rawHeard)
            }
            else -> {
                clear()
                return false // real command routes normally
            }
        }
    }

    private fun clearPendingNotif() {
        pendingNotif = null
        awaitingReplyText = false
        pendingDraft = ""
        if (lastTopic == "notification") lastTopic = ""
    }

    private fun pendingNotifFresh(): NotificationHub.Event? {
        val event = pendingNotif ?: return null
        if (SystemClock.elapsedRealtime() - pendingNotifAt > NOTIF_ANSWER_MS) {
            clearPendingNotif()
            return null
        }
        return event
    }

    /**
     * Isaac's answer to "Reply, open, or ignore?". Returns true
     * when the phrase was consumed as a notification answer.
     * Reply text always goes through the spoken-yes confirm
     * before anything sends.
     */
    private fun handleNotificationAnswer(rawHeard: String): Boolean {
        val event = pendingNotifFresh() ?: return false
        val (_, stripped) = splitWake(rawHeard)
        val text = Comprehension.normalize(this, stripped)
        if (text.isBlank()) return false
        lastHeardText = rawHeard.trim()
        lastHeardAt = SystemClock.elapsedRealtime()

        // He already said "reply"; this phrase IS the message.
        if (awaitingReplyText) {
            awaitingReplyText = false
            val message = stripped.trim()
            if (message.isBlank()) return true
            confirmNotificationReply(event, message)
            return true
        }

        // Draft waiting: yes sends it (that yes is the
        // confirmation), no drops it, anything else falls
        // through to the normal answers below.
        if (pendingDraft.isNotBlank()) {
            when (text) {
                "yes", "send", "send it", "send that", "ok",
                "okay", "yes send", "do it" -> {
                    val draft = pendingDraft
                    sendDraftNow(event, draft)
                    return true
                }
                "no", "ignore", "ignore it", "later",
                "dismiss", "not now" -> {
                    clearPendingNotif()
                    say("Draft dropped, Isaac. Nothing sent.")
                    scheduleWake(WAKE_RESTART_MS)
                    return true
                }
                else -> pendingDraft = ""
            }
        }
        when {
            text in setOf(
                "ignore", "ignore it", "ignore that", "later",
                "dismiss", "not now", "leave it", "no"
            ) -> {
                clearPendingNotif()
                setPose(R.drawable.pose_idle)
                say("Ignored, Isaac.")
                showCaption(
                    "Heard: “$rawHeard” → ignored ${event.appLabel} " +
                        "from ${event.sender}.", 5000)
                scheduleWake(WAKE_RESTART_MS)
                return true
            }
            text in setOf(
                "snooze", "snooze it", "snooze notifications",
                "mute notifications", "quiet"
            ) -> {
                clearPendingNotif()
                notifQueue.clear()
                Prefs.setNotifSnoozeUntil(
                    this, System.currentTimeMillis() + NOTIF_SNOOZE_MS)
                setPose(R.drawable.pose_sleep)
                say("Notifications snoozed for 30 minutes, Isaac.")
                showCaption(
                    "Heard: “$rawHeard” → notifications snoozed 30 min.",
                    6000)
                scheduleWake(WAKE_RESTART_MS)
                return true
            }
            text in setOf(
                "open", "open it", "open chat", "open the chat",
                "show me", "read it", "yes", "yes open", "open app"
            ) || text == "open ${event.appLabel.lowercase(Locale.US)}" -> {
                clearPendingNotif()
                markAppOpened()
                val opened = NotificationHub.open(event) ||
                    AppCommands.openApp(this, event.appLabel) != null
                setPose(R.drawable.pose_happy)
                say(
                    if (opened) "Opening ${event.appLabel}, Isaac."
                    else "I could not open ${event.appLabel}, Isaac.")
                showCaption(
                    "Heard: “$rawHeard” → opening ${event.appLabel} " +
                        "(${event.sender}).", 6000)
                scheduleWake(WAKE_RESTART_MS)
                return true
            }
            text == "reply" || text == "reply to it" ||
                text == "answer" || text == "answer it" -> {
                awaitingReplyText = true
                pendingNotifAt = SystemClock.elapsedRealtime()
                setPose(R.drawable.pose_idle)
                say("What should I say to ${event.sender}, Isaac?")
                showCaption(
                    "Reply to ${event.sender}: say your message.", 10000)
                handler.postDelayed({
                    if (awaitingReplyText && !destroyed) startCommandListen()
                }, 2600)
                return true
            }
        }
        // "reply <words>" / "say <words>" / "tell him <words>".
        val replyMatch = Regex(
            """^(?:reply(?: with)?|say|tell (?:him|her|them))\s+(.+)$"""
        ).find(text)
        if (replyMatch != null) {
            val message = replyMatch.groupValues[1].trim()
            if (message.isNotBlank()) {
                confirmNotificationReply(event, message)
                return true
            }
        }
        // Not an answer: let normal routing have the phrase.
        // The pending notification stays until its window ends.
        return false
    }

    /** Confirm, then send: inline RemoteInput reply first,
     *  accessibility flow as fallback. Never sends blind. */
    private fun confirmNotificationReply(
        event: NotificationHub.Event, message: String
    ) {
        if (LearnedMemory.looksSecret(message)) {
            clearPendingNotif()
            setPose(R.drawable.pose_angry)
            say("That looks like a secret, Isaac. I never send " +
                "passwords or codes. Type that yourself.")
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        pendingNotifAt = SystemClock.elapsedRealtime()
        askConfirm(
            "reply to ${event.sender} on ${event.appLabel}: \"$message\""
        ) {
            clearPendingNotif()
            if (NotificationHub.sendReply(event, message)) {
                setPose(R.drawable.pose_happy)
                captionAction(
                    "Replied to ${event.sender} on ${event.appLabel}.")
                say("Replied to ${event.sender}, Isaac.")
                backToIdle(6000)
                scheduleWake(WAKE_RESTART_MS)
                return@askConfirm
            }
            // No inline reply on this notification: fall back to
            // opening the app and typing (phone control), which
            // asks again before its own send tap.
            when (event.appLabel) {
                "WhatsApp" -> whatsAppSendFlow(event.sender, message)
                else -> {
                    val opened = NotificationHub.open(event) ||
                        AppCommands.openApp(this, event.appLabel) != null
                    if (!opened) {
                        say("I could not open ${event.appLabel} to " +
                            "reply, Isaac. Nothing sent.")
                        backToIdle(7000)
                        return@askConfirm
                    }
                    markAppOpened()
                    captionAction(
                        "Opening ${event.appLabel} to reply to " +
                            "${event.sender}…")
                    say("Opening ${event.appLabel}.")
                    val gen = ++controlFlowGen
                    handler.postDelayed({
                        if (destroyed || gen != controlFlowGen) {
                            return@postDelayed
                        }
                        val control = XsAccessibilityService.instance
                        if (control == null ||
                            control.typeText(message) != "ok"
                        ) {
                            say("I opened ${event.appLabel} but could " +
                                "not type the reply, Isaac. " +
                                "Nothing sent.")
                            captionAction("Reply typing failed.")
                            backToIdle(8000)
                            return@postDelayed
                        }
                        captionAction(
                            "Typed reply to ${event.sender} — " +
                                "waiting your yes.")
                        askConfirm("send this reply") {
                            val c = XsAccessibilityService.instance
                            val tapped =
                                c?.clickDescription("send") == true ||
                                    c?.clickText("send") != null
                            captionAction(
                                if (tapped) "Reply sent."
                                else "Send button not found — not sent.")
                            say(
                                if (tapped) "Reply sent, Isaac."
                                else "I could not find the send button, " +
                                    "Isaac. The reply is typed, tap " +
                                    "send yourself.")
                            backToIdle(7000)
                        }
                    }, 2000)
                }
            }
        }
    }


    // ---------- Jarvis pack ----------
    /** Raw-prompt brain call (translate/money/video): strict
     *  prompt, spoken answer, optional note save. */
    private fun askJarvisBrain(
        prompt: String, topic: String, saveNotePrefix: String = ""
    ) {
        // Translate/cooking/tutor etc. are online learning:
        // offline they queue like research (short form).
        if (Offline.offlineReason(this) != null) {
            val short = lastCommandText.ifBlank { topic }
            if (offlineGate(short)) return
        }
        setPose(R.drawable.pose_think)
        catView.state = CatState.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        handler.removeCallbacks(wakeRunnable)
        val key = Prefs.geminiKey(this)
        val budget = Prefs.reasoningBudget(this)
        // Money/video/tutor/interview/journal/people prompts
        // are hard questions in disguise: same critic pass,
        // same quota guard. Translate/cooking stay single-call.
        val selfCheck = topic in setOf(
            "money", "video", "tutor", "interview",
            "journal", "people") &&
            budget != Prefs.ReasoningBudget.FAST &&
            key.isNotBlank() && SmartBrain.claimSelfCheck(this)
        Thread {
            val answer = if (topic == "translate" ||
                topic == "cooking"
            ) {
                GeminiClient.vision(key, prompt, null)
            } else {
                GeminiClient.checkedPrompt(
                    key, prompt, budget, selfCheck)
            }
            handler.post {
                thinking = false
                if (destroyed) return@post
                lastTopic = topic
                setPose(R.drawable.pose_happy)
                say(answer)
                showCaption(answer.take(400), 12000)
                recordHistory(lastCommandText, answer)
                if (saveNotePrefix.isNotBlank()) {
                    Prefs.addNote(
                        this, saveNotePrefix + answer.take(300))
                }
                backToIdle(10000)
            }
        }.start()
    }

    private fun jarvisOff(what: String): Boolean {
        setPose(R.drawable.pose_think)
        say("$what is off in settings, Isaac. Long-press me " +
            "and tick it under Jarvis.")
        backToIdle(7000)
        return true
    }

    /** Returns true when the command was handled here. */
    private fun handleJarvis(
        command: Jarvis.Command, text: String
    ): Boolean {
        when (command) {
            is Jarvis.Command.Briefing -> {
                if (!Prefs.jarvisBriefing(this)) {
                    return jarvisOff("Briefing")
                }
                speakBriefing()
            }
            is Jarvis.Command.WakeRoutine -> {
                if (!Prefs.jarvisRoutines(this)) {
                    return jarvisOff("Routines")
                }
                speakBriefing()
            }
            is Jarvis.Command.GoodNight -> {
                if (!Prefs.jarvisRoutines(this)) {
                    return jarvisOff("Routines")
                }
                val time = if (command.alarmText.isNotBlank()) {
                    LocalAbilities.parseClockTime(command.alarmText)
                } else null
                if (time != null) {
                    openAlarmClock(time.first, time.second)
                    finishGoodNight(
                        "Alarm " + "%d:%02d".format(
                            time.first, time.second) +
                            " in the clock app, tap save.")
                } else {
                    awaitingGoodNightAlarm = true
                    setPose(R.drawable.pose_sleep)
                    val tomorrow = Reminders.todayTexts(this)
                    say(
                        "Good night, my bro Isaac." +
                            if (tomorrow.isNotEmpty()) {
                                " Tomorrow: " +
                                    tomorrow.take(3)
                                        .joinToString(", ") + "."
                            } else ""
                    )
                    handler.postDelayed({
                        if (!destroyed && awaitingGoodNightAlarm) {
                            say("Alarm for what time? Say 7 am, " +
                                "or no.")
                            showCaption(
                                "Good night — alarm time? " +
                                    "Say 7 am or no.", 10000)
                        }
                    }, 3500)
                    backToIdle(12000)
                }
            }
            is Jarvis.Command.GameMode -> {
                if (!Prefs.jarvisRoutines(this)) {
                    return jarvisOff("Routines")
                }
                Prefs.setGameModeQuiet(this, command.on)
                setPose(R.drawable.pose_happy)
                say(
                    if (command.on) {
                        "Game mode on. I stay quiet — no message " +
                            "announcements until you say game mode off."
                    } else {
                        "Game mode off. Announcements are back."
                    }
                )
                if (!command.on) tryAnnounceQueuedNotif()
                backToIdle(7000)
            }
            is Jarvis.Command.Translate -> {
                if (!Prefs.jarvisTranslate(this)) {
                    return jarvisOff("Translation")
                }
                askJarvisBrain(
                    Jarvis.translatePrompt(
                        command.text, command.lang), "translate")
            }
            is Jarvis.Command.TranslateMode -> {
                if (!Prefs.jarvisTranslate(this)) {
                    return jarvisOff("Translation")
                }
                translateModeLang = command.lang
                setPose(R.drawable.pose_happy)
                say(
                    if (command.lang == null) {
                        "Translate mode off."
                    } else {
                        "Translate mode on. Say anything and I " +
                            "say it in ${command.lang}. Say stop " +
                            "translating to finish."
                    }
                )
                backToIdle(7000)
            }
            is Jarvis.Command.GermanPhrase -> {
                if (!Prefs.jarvisGerman(this)) {
                    return jarvisOff("German tutor")
                }
                val (de, en) = Jarvis.germanToday()
                setPose(R.drawable.pose_happy)
                say("German phrase of the day: $de It means: $en")
                showCaption("German: $de\n$en", 10000)
                recordHistory(text, "$de — $en")
                backToIdle(10000)
            }
            is Jarvis.Command.GermanDrill -> {
                if (!Prefs.jarvisGerman(this)) {
                    return jarvisOff("German tutor")
                }
                val phrase = Jarvis.germanToday()
                pendingGerman = phrase
                pendingGermanAt = SystemClock.elapsedRealtime()
                setPose(R.drawable.pose_happy)
                say(
                    "German drill. Repeat after me: ${phrase.first} " +
                        "It means: ${phrase.second} Now you say it."
                )
                showCaption(
                    "Repeat: ${phrase.first}\n${phrase.second}",
                    12000)
                backToIdle(12000)
            }
            is Jarvis.Command.MoneyBuy -> {
                if (!Prefs.jarvisMoney(this)) {
                    return jarvisOff("Money guard")
                }
                askJarvisBrain(
                    Jarvis.moneyPrompt(
                        command.item, command.price,
                        Jarvis.subscriptionsText(this)),
                    "money")
            }
            is Jarvis.Command.SubsList -> {
                if (!Prefs.jarvisMoney(this)) {
                    return jarvisOff("Money guard")
                }
                val subs = Jarvis.subscriptionsText(this)
                answerLocal(
                    if (subs.isBlank()) {
                        "No subscriptions tracked yet, Isaac. " +
                            "Say: add subscription, the name, " +
                            "and the price."
                    } else {
                        "Your subscriptions: $subs. Watch the " +
                            "card before any top-up."
                    }, "money")
            }
            is Jarvis.Command.SubAdd -> {
                if (!Prefs.jarvisMoney(this)) {
                    return jarvisOff("Money guard")
                }
                Jarvis.addSubscription(
                    this, command.name, command.price)
                answerLocal(
                    "Tracked: ${command.name}" +
                        (if (command.price.isNotBlank()) {
                            " ${command.price} dirham"
                        } else "") +
                        ". I will name it before you top up.",
                    "money")
            }
            is Jarvis.Command.SubRemove -> {
                if (!Prefs.jarvisMoney(this)) {
                    return jarvisOff("Money guard")
                }
                val removed = Jarvis.removeSubscription(
                    this, command.name)
                answerLocal(
                    if (removed) {
                        "Removed ${command.name} from tracking."
                    } else {
                        "I do not track ${command.name}, Isaac."
                    }, "money")
            }
            is Jarvis.Command.PriceCheck -> {
                if (!Prefs.jarvisMoney(this)) {
                    return jarvisOff("Money guard")
                }
                markAppOpened()
                setPose(R.drawable.pose_happy)
                say(
                    "Checking ${command.item} prices in Morocco " +
                        "— Avito and Jumia first, Isaac.")
                AppCommands.webSearch(
                    this, "${command.item} prix maroc avito jumia")
                backToIdle(6000)
            }
            is Jarvis.Command.CallAnswer -> answerCall()
            is Jarvis.Command.CallReject -> rejectCall()
            is Jarvis.Command.CallBack -> callBack()
            is Jarvis.Command.LocRemind -> {
                if (!Prefs.jarvisLocation(this)) {
                    return jarvisOff("Location reminders")
                }
                when {
                    !Prefs.hasHome(this) -> answerLocal(
                        "Set home first, Isaac: at home say " +
                            "\"set home here\", and allow location " +
                            "in settings. Until then I cannot " +
                            "watch where you are.", "location")
                    !hasLocationPermission() -> answerLocal(
                        "Location permission is off, Isaac. " +
                            "Allow it in xs settings, then ask " +
                            "again. I only check coarse area, " +
                            "never track you on a map.", "location")
                    else -> {
                        Jarvis.addLocReminder(
                            this, command.whenHome, command.what)
                        answerLocal(
                            "Done. When you " +
                                (if (command.whenHome) {
                                    "get home"
                                } else "leave home") +
                                " I remind you: ${command.what}.",
                            "location")
                    }
                }
            }
            is Jarvis.Command.SetHome -> {
                if (!Prefs.jarvisLocation(this)) {
                    return jarvisOff("Location reminders")
                }
                val loc = lastKnownLocation()
                if (loc == null) {
                    answerLocal(
                        "I cannot see location yet, Isaac. Allow " +
                            "location in xs settings, turn GPS " +
                            "on, then say set home here again.",
                        "location")
                } else {
                    Prefs.setHome(this, loc.latitude, loc.longitude)
                    wasHome = true
                    answerLocal(
                        "Home saved, Isaac. Coarse area only — " +
                            "say: remind me when I get home to, " +
                            "then the thing.", "location")
                }
            }
            is Jarvis.Command.LocList -> {
                val list = Jarvis.locReminders(this)
                answerLocal(
                    if (list.isEmpty()) {
                        "No location reminders, Isaac."
                    } else {
                        "Location reminders: " + list.joinToString(
                            "; ") {
                            (if (it.whenHome) "at home: "
                             else "leaving home: ") + it.what
                        } + "."
                    }, "location")
            }
            is Jarvis.Command.Video -> {
                if (!Prefs.jarvisVideo(this)) {
                    return jarvisOff("Video helper")
                }
                askJarvisBrain(
                    Jarvis.videoPrompt(command.kind, command.topic),
                    "video",
                    saveNotePrefix = "Video ${command.kind}" +
                        (if (command.topic.isNotBlank()) {
                            " (${command.topic})"
                        } else "") + ": ")
            }
            is Jarvis.Command.PcSend -> pcSend(command.command)
            is Jarvis.Command.PcQueue -> {
                val queue = Jarvis.pcQueue(this)
                answerLocal(
                    if (queue.isEmpty()) {
                        "Nothing queued for your PC, Isaac."
                    } else {
                        "${queue.size} queued for your PC: " +
                            queue.joinToString("; ") + ". They " +
                            "send when the PC listener answers."
                    }, "pc")
            }
            is Jarvis.Command.News -> {
                if (!Prefs.jarvisNews(this)) {
                    return jarvisOff("News")
                }
                fetchAndSpeak("news") {
                    val heads = Jarvis.newsHeadlines()
                    if (heads.isEmpty()) {
                        "I cannot reach the news feed, Isaac."
                    } else {
                        "Headlines: " + heads.joinToString(
                            ". Next: ") + "."
                    }
                }
            }
            is Jarvis.Command.AnimeNews -> {
                if (!Prefs.jarvisNews(this)) {
                    return jarvisOff("News")
                }
                fetchAndSpeak("anime") {
                    val heads = Jarvis.animeHeadlines()
                    if (heads.isEmpty()) {
                        "I cannot reach anime news, Isaac."
                    } else {
                        "Anime news: " + heads.joinToString(
                            ". Next: ") + "."
                    }
                }
            }
            is Jarvis.Command.Football -> {
                if (!Prefs.jarvisNews(this)) {
                    return jarvisOff("News and football")
                }
                setPose(R.drawable.pose_think)
                catView.state = CatState.THINKING
                thinking = true
                thinkingSince = SystemClock.elapsedRealtime()
                Thread {
                    val line = Jarvis.madridLine()
                    handler.post {
                        thinking = false
                        if (destroyed) return@post
                        if (line != null) {
                            answerLocal("Real Madrid. $line", "football")
                        } else {
                            markAppOpened()
                            setPose(R.drawable.pose_happy)
                            say("Score feed is down, Isaac — " +
                                "opening the search instead.")
                            AppCommands.webSearch(
                                this, "Real Madrid score")
                            backToIdle(6000)
                        }
                    }
                }.start()
            }
        }
        return true
    }

    private fun fetchAndSpeak(topic: String, fetch: () -> String) {
        setPose(R.drawable.pose_think)
        catView.state = CatState.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        Thread {
            val answer = fetch()
            handler.post {
                thinking = false
                if (!destroyed) answerLocal(answer, topic)
            }
        }.start()
    }

    // ---------- Jarvis wave 2 ----------
    private fun jarvis2Off(what: String): Boolean {
        setPose(R.drawable.pose_think)
        say("$what is off in settings, Isaac. Long-press me " +
            "and tick it under Jarvis wave 2.")
        backToIdle(7000)
        return true
    }

    private fun jarvis2Say(line: String, topic: String, text: String) {
        lastTopic = topic
        setPose(R.drawable.pose_happy)
        say(line)
        showCaption(line.take(400), 10000)
        recordHistory(text, line)
        backToIdle(9000)
    }

    /** Prayer/outfit need network: fetch off-thread, then speak. */
    private fun jarvis2Fetch(
        topic: String, text: String, fetch: () -> String?
    ) {
        setPose(R.drawable.pose_think)
        catView.state = CatState.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        handler.removeCallbacks(wakeRunnable)
        Thread {
            val line = try { fetch() } catch (_: Exception) { null }
            handler.post {
                thinking = false
                if (destroyed) return@post
                jarvis2Say(
                    line ?: "I could not reach the internet " +
                        "for that, Isaac. Check connection " +
                        "and try again.",
                    topic, text)
            }
        }.start()
    }

    /** Returns true when the command was handled here. */
    private fun handleJarvis2(
        command: Jarvis2.Command, text: String
    ): Boolean {
        when (command) {
            is Jarvis2.Command.PrayerTimes -> {
                if (!Prefs.jarvis2Prayer(this)) {
                    return jarvis2Off("Prayer times")
                }
                jarvis2Fetch("prayer", text) {
                    Jarvis2.prayerTimes(this)?.let {
                        Jarvis2.prayerTimesLine(it) + " " +
                            Jarvis2.nextPrayerLine(it)
                    }
                }
            }
            is Jarvis2.Command.NextPrayer -> {
                if (!Prefs.jarvis2Prayer(this)) {
                    return jarvis2Off("Prayer times")
                }
                jarvis2Fetch("prayer", text) {
                    Jarvis2.prayerTimes(this)?.let {
                        Jarvis2.nextPrayerLine(it)
                    }
                }
            }
            is Jarvis2.Command.PrayerWhen -> {
                if (!Prefs.jarvis2Prayer(this)) {
                    return jarvis2Off("Prayer times")
                }
                val name = when (command.name) {
                    "dohr" -> "Dhuhr"
                    "icha" -> "Isha"
                    else -> command.name.replaceFirstChar {
                        it.uppercase(Locale.US)
                    }
                }
                jarvis2Fetch("prayer", text) {
                    Jarvis2.prayerTimes(this)?.get(name)?.let {
                        "$name is at $it today in Tangier."
                    }
                }
            }
            is Jarvis2.Command.FocusStart -> {
                if (!Prefs.jarvis2Focus(this)) {
                    return jarvis2Off("Focus")
                }
                Jarvis2.setFocusEndsAt(
                    this, System.currentTimeMillis() +
                        command.minutes * 60_000L)
                Jarvis2.setFocusAnnounced(this, false)
                jarvis2Say(
                    "Focus started, Isaac — " +
                        "${command.minutes} minutes. I will " +
                        "tell you when it ends. Phone down, " +
                        "you got this.",
                    "focus", text)
            }
            is Jarvis2.Command.FocusStop -> {
                Jarvis2.setFocusEndsAt(this, 0L)
                Jarvis2.setFocusAnnounced(this, true)
                jarvis2Say("Focus stopped, Isaac.", "focus", text)
            }
            is Jarvis2.Command.FocusStatus -> {
                val ends = Jarvis2.focusEndsAt(this)
                val left = (ends - System.currentTimeMillis()) /
                    60000
                jarvis2Say(
                    if (ends > 0 && left >= 0) {
                        "Focus: $left minutes left, Isaac."
                    } else {
                        "No focus session running. Say focus " +
                            "to start 25 minutes."
                    },
                    "focus", text)
            }
            is Jarvis2.Command.ScreenTime -> {
                if (!Prefs.jarvis2Focus(this)) {
                    return jarvis2Off("Focus and screen time")
                }
                val line = Jarvis2.screenTimeLine(this)
                jarvis2Say(
                    line ?: "Screen time needs one permission, " +
                        "Isaac: long-press me, Jarvis wave 2, " +
                        "tap \"Allow usage access\", find xs " +
                        "and switch it on.",
                    "screen-time", text)
            }
            is Jarvis2.Command.Spent -> {
                if (!Prefs.jarvis2MoneyDiary(this)) {
                    return jarvis2Off("Money diary")
                }
                Jarvis2.addExpense(
                    this, command.amount, command.what)
                val (total, _) = Jarvis2.moneyWeek(this)
                jarvis2Say(
                    "Logged: " +
                        "${LocalAbilities.formatNumber(command.amount)} " +
                        "dirham on ${command.what}. This week: " +
                        "${LocalAbilities.formatNumber(total)} dirham.",
                    "money-diary", text)
            }
            is Jarvis2.Command.MoneyWeek -> {
                if (!Prefs.jarvis2MoneyDiary(this)) {
                    return jarvis2Off("Money diary")
                }
                val (total, lines) = Jarvis2.moneyWeek(this)
                jarvis2Say(
                    if (lines.isEmpty()) {
                        "Money diary is empty this week, Isaac. " +
                            "Say: I spent 50 dirham on food."
                    } else {
                        "This week you spent " +
                            "${LocalAbilities.formatNumber(total)} " +
                            "dirham. Recent: " +
                            lines.joinToString(", ") + "."
                    },
                    "money-diary", text)
            }
            is Jarvis2.Command.MoneyUndo -> {
                val undone = Jarvis2.undoExpense(this)
                jarvis2Say(
                    if (undone != null) {
                        "Removed last expense: $undone."
                    } else {
                        "No expense to undo, Isaac."
                    },
                    "money-diary", text)
            }
            is Jarvis2.Command.ShopAdd -> {
                if (!Prefs.jarvis2Shopping(this)) {
                    return jarvis2Off("Shopping list")
                }
                val added = Jarvis2.shopAdd(this, command.item)
                jarvis2Say(
                    if (added) {
                        "Added ${command.item} to your " +
                            "shopping list."
                    } else {
                        "${command.item} is already on the list."
                    },
                    "shopping", text)
            }
            is Jarvis2.Command.ShopRemove -> {
                val removed = Jarvis2.shopRemove(this, command.item)
                jarvis2Say(
                    if (removed) {
                        "Removed ${command.item} from the list."
                    } else {
                        "I did not find ${command.item} on " +
                            "the shopping list."
                    },
                    "shopping", text)
            }
            is Jarvis2.Command.ShopList -> {
                if (!Prefs.jarvis2Shopping(this)) {
                    return jarvis2Off("Shopping list")
                }
                val items = Jarvis2.shopping(this)
                jarvis2Say(
                    if (items.isEmpty()) {
                        "Shopping list is empty. Say: add milk " +
                            "to shopping list."
                    } else {
                        "Shopping list: " +
                            items.joinToString(", ") + "."
                    },
                    "shopping", text)
            }
            is Jarvis2.Command.ShopClear -> {
                askConfirm("clear your shopping list") {
                    Jarvis2.shopClear(this)
                    jarvis2Say(
                        "Shopping list cleared, Isaac.",
                        "shopping", text)
                }
            }
            is Jarvis2.Command.Cook -> {
                if (!Prefs.jarvis2Cooking(this)) {
                    return jarvis2Off("Cooking helper")
                }
                cookingDish = command.dish
                cookingStep = 1
                askJarvisBrain(
                    Jarvis2.cookPrompt(command.dish, 1),
                    "cooking")
            }
            is Jarvis2.Command.CookNext -> {
                if (cookingDish.isBlank()) {
                    jarvis2Say(
                        "No cooking in progress, Isaac. Say: " +
                            "cook chicken tagine.",
                        "cooking", text)
                } else {
                    cookingStep++
                    askJarvisBrain(
                        Jarvis2.cookPrompt(
                            cookingDish, cookingStep),
                        "cooking")
                }
            }
            is Jarvis2.Command.CookStop -> {
                cookingDish = ""
                cookingStep = 0
                jarvis2Say(
                    "Cooking helper stopped. Enjoy, Isaac.",
                    "cooking", text)
            }
            is Jarvis2.Command.HealthToggle -> {
                Prefs.setJarvis2Health(this, command.on)
                if (command.on) {
                    Jarvis2.setLastWaterAt(
                        this, System.currentTimeMillis())
                    Jarvis2.setLastPostureAt(
                        this, System.currentTimeMillis())
                }
                jarvis2Say(
                    if (command.on) {
                        "Health reminders on: water every " +
                            "2 hours, posture every hour, " +
                            "daytime only, screen on."
                    } else {
                        "Health reminders off, Isaac."
                    },
                    "health", text)
            }
            is Jarvis2.Command.WaterNow -> {
                Jarvis2.setLastWaterAt(
                    this, System.currentTimeMillis())
                jarvis2Say(
                    "Good, water logged. Next reminder in " +
                        "about 2 hours if health reminders are on.",
                    "health", text)
            }
            is Jarvis2.Command.Workout -> {
                if (!Prefs.jarvis2Workout(this)) {
                    return jarvis2Off("Workout coach")
                }
                jarvis2Say(
                    Jarvis2.workoutLine(command.kind),
                    "workout", text)
            }
            is Jarvis2.Command.MoodLog -> {
                if (!Prefs.jarvis2Mood(this)) {
                    return jarvis2Off("Mood log")
                }
                Jarvis2.moodAdd(this, command.mood)
                val support = when {
                    listOf("tired", "sad", "bad", "stressed",
                        "angry", "sick").any {
                        it in command.mood
                    } -> " Rest a bit, drink water — " +
                        "tomorrow is a new day, my bro."
                    listOf("happy", "good", "great", "fine",
                        "motivated").any {
                        it in command.mood
                    } -> " Love to hear it, keep going."
                    else -> ""
                }
                jarvis2Say(
                    "Mood logged: ${command.mood}.$support",
                    "mood", text)
            }
            is Jarvis2.Command.MoodCheck -> {
                if (!Prefs.jarvis2Mood(this)) {
                    return jarvis2Off("Mood log")
                }
                jarvis2Say(
                    "How are you feeling, Isaac? Say: " +
                        "I feel happy, tired, stressed — " +
                        "whatever is true.",
                    "mood", text)
            }
            is Jarvis2.Command.MoodWeek -> {
                val moods = Jarvis2.moodWeek(this)
                jarvis2Say(
                    if (moods.isEmpty()) {
                        "No mood logged this week. Say mood " +
                            "check to start."
                    } else {
                        "Your moods this week: " +
                            moods.joinToString(", ") + "."
                    },
                    "mood", text)
            }
            is Jarvis2.Command.Quiz -> {
                if (!Prefs.jarvis2Tutor(this)) {
                    return jarvis2Off("Code tutor")
                }
                val item = Jarvis2.quizItem(command.topic)
                pendingQuiz = item
                pendingQuizAt = SystemClock.elapsedRealtime()
                lastTopic = "quiz"
                setPose(R.drawable.pose_happy)
                say("Quiz time, Isaac. ${item.question}")
                showCaption(item.question, 12000)
                recordHistory(text, item.question)
                backToIdle(12000)
            }
            is Jarvis2.Command.Teach -> {
                if (!Prefs.jarvis2Tutor(this)) {
                    return jarvis2Off("Code tutor")
                }
                askJarvisBrain(
                    Jarvis2.teachPrompt(command.topic), "tutor")
            }
            is Jarvis2.Command.InterviewStart -> {
                if (!Prefs.jarvis2Tutor(this)) {
                    return jarvis2Off("Code tutor")
                }
                interviewMode = true
                askJarvisBrain(
                    Jarvis2.interviewPrompt("", first = true),
                    "interview")
            }
            is Jarvis2.Command.InterviewStop -> {
                interviewMode = false
                jarvis2Say(
                    "Interview practice done, Isaac. You are " +
                        "getting ready for Europe, one answer " +
                        "at a time.",
                    "interview", text)
            }
            is Jarvis2.Command.JournalAdd -> {
                if (!Prefs.jarvis2Journal(this)) {
                    return jarvis2Off("Journal")
                }
                Jarvis2.journalAdd(this, command.text)
                jarvis2Say(
                    "Saved to your journal, Isaac.",
                    "journal", text)
            }
            is Jarvis2.Command.JournalToday -> {
                val entries = Jarvis2.journalToday(this)
                jarvis2Say(
                    if (entries.isEmpty()) {
                        "No journal today yet. Say journal, " +
                            "then one sentence about your day."
                    } else {
                        "Today you wrote: " +
                            entries.joinToString(". ") + "."
                    },
                    "journal", text)
            }
            is Jarvis2.Command.JournalSummary -> {
                if (!Prefs.jarvis2Journal(this)) {
                    return jarvis2Off("Journal")
                }
                val week = Jarvis2.journalWeekText(this)
                if (week.isBlank()) {
                    jarvis2Say(
                        "Journal is empty this week, Isaac. " +
                            "Say journal, then a sentence " +
                            "about your day, a few days in a row.",
                        "journal", text)
                } else {
                    askJarvisBrain(
                        Jarvis2.journalSummaryPrompt(week),
                        "journal")
                }
            }
            is Jarvis2.Command.BirthdaySet -> {
                if (!Prefs.jarvis2People(this)) {
                    return jarvis2Off("People memory")
                }
                Jarvis2.birthdaySet(
                    this, command.name, command.date)
                jarvis2Say(
                    "Saved: ${command.name} birthday on " +
                        "${command.date}.",
                    "people", text)
            }
            is Jarvis2.Command.Birthdays -> {
                val days = Jarvis2.birthdaysText(this)
                jarvis2Say(
                    if (days.isBlank()) {
                        "No birthdays saved. Say: Ahmed " +
                            "birthday is 12 march."
                    } else {
                        "Birthdays: $days."
                    },
                    "people", text)
            }
            is Jarvis2.Command.GiftSet -> {
                if (!Prefs.jarvis2People(this)) {
                    return jarvis2Off("People memory")
                }
                Jarvis2.giftSet(this, command.name, command.idea)
                jarvis2Say(
                    "Gift idea saved for ${command.name}: " +
                        "${command.idea}.",
                    "people", text)
            }
            is Jarvis2.Command.GiftAsk -> {
                if (!Prefs.jarvis2People(this)) {
                    return jarvis2Off("People memory")
                }
                val person = Jarvis2.person(this, command.name)
                val known = person?.let {
                    listOf(
                        it.optString("birthday")
                            .takeIf { b -> b.isNotBlank() }
                            ?.let { b -> "birthday $b" },
                        it.optString("gift")
                            .takeIf { g -> g.isNotBlank() }
                            ?.let { g -> "saved gift idea: $g" }
                    ).filterNotNull().joinToString(", ")
                } ?: ""
                askJarvisBrain(
                    Jarvis2.giftPrompt(command.name, known),
                    "people")
            }
            is Jarvis2.Command.Flashlight -> {
                if (!Prefs.jarvis2System(this)) {
                    return jarvis2Off("System control")
                }
                jarvis2Say(
                    Jarvis2.setFlashlight(this, command.on),
                    "system", text)
            }
            is Jarvis2.Command.Brightness -> {
                if (!Prefs.jarvis2System(this)) {
                    return jarvis2Off("System control")
                }
                jarvis2Say(
                    Jarvis2.setBrightness(this, command.level),
                    "system", text)
            }
            is Jarvis2.Command.Music -> {
                if (!Prefs.jarvis2System(this)) {
                    return jarvis2Off("System control")
                }
                jarvis2Say(
                    Jarvis2.musicKey(this, command.action),
                    "system", text)
            }
            is Jarvis2.Command.Volume -> {
                if (!Prefs.jarvis2System(this)) {
                    return jarvis2Off("System control")
                }
                jarvis2Say(
                    Jarvis2.volumeKey(this, command.up),
                    "system", text)
            }
            is Jarvis2.Command.FindPhone -> {
                startFindRing()
                jarvis2Say(
                    "Ringing loud, Isaac! Say stop ringing " +
                        "or tap me when you find it.",
                    "find-phone", text)
            }
            is Jarvis2.Command.StopRinging -> {
                stopFindRing()
                jarvis2Say(
                    "Ring stopped. Found it, Isaac.",
                    "find-phone", text)
            }
            is Jarvis2.Command.Sos -> {
                val number = Prefs.sosNumber(this)
                if (number.isBlank()) {
                    jarvis2Say(
                        "No SOS number saved, Isaac. " +
                            "Long-press me, Jarvis wave 2, " +
                            "save a trusted number. In real " +
                            "danger call 19 for police or " +
                            "15 for ambulance in Morocco.",
                        "sos", text)
                } else {
                    askConfirm(
                        "open the dialer with your SOS " +
                            "number $number"
                    ) {
                        try {
                            startActivity(
                                Intent(
                                    Intent.ACTION_DIAL,
                                    Uri.parse("tel:$number")
                                ).addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK))
                            jarvis2Say(
                                "Dialer open with $number, " +
                                    "Isaac. Tap call. Stay safe.",
                                "sos", text)
                        } catch (_: Exception) {
                            jarvis2Say(
                                "I could not open the dialer, " +
                                    "Isaac. Call $number " +
                                    "yourself, or 19 for police.",
                                "sos", text)
                        }
                    }
                }
            }
            is Jarvis2.Command.Outfit -> {
                jarvis2Fetch("outfit", text) {
                    Jarvis2.outfitLine()
                }
            }
            is Jarvis2.Command.Suggestion -> {
                if (!Prefs.jarvis2Proactive(this)) {
                    return jarvis2Off("Proactive suggestions")
                }
                jarvis2Say(
                    Jarvis2.suggestionLine(
                        this, LocalAbilities.hourNow() >= 17),
                    "suggestion", text)
            }
        }
        return true
    }

    // ---- find-my-phone ring (loud, alarm stream) ----
    private fun startFindRing() {
        stopFindRing()
        try {
            val am = getSystemService(AUDIO_SERVICE)
                as AudioManager
            findRingPrevVolume = am.getStreamVolume(
                AudioManager.STREAM_ALARM)
            am.setStreamVolume(
                AudioManager.STREAM_ALARM,
                am.getStreamMaxVolume(AudioManager.STREAM_ALARM),
                0)
            val uri = RingtoneManager.getDefaultUri(
                RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(
                    RingtoneManager.TYPE_RINGTONE)
            findRing = RingtoneManager.getRingtone(this, uri)
            findRing?.audioAttributes =
                android.media.AudioAttributes.Builder()
                    .setUsage(
                        android.media.AudioAttributes
                            .USAGE_ALARM)
                    .build()
            findRing?.play()
            val vibrator = getSystemService(VIBRATOR_SERVICE)
                as? Vibrator
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(
                        longArrayOf(0, 400, 200, 400), 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(longArrayOf(0, 400, 200, 400), 0)
            }
            // Auto-stop after 60 seconds so it never rings
            // forever in a pocket.
            handler.postDelayed({ stopFindRing() }, 60_000)
        } catch (_: Exception) {
            findRing = null
        }
    }

    private fun stopFindRing() {
        try { findRing?.stop() } catch (_: Exception) {}
        findRing = null
        try {
            (getSystemService(VIBRATOR_SERVICE) as? Vibrator)
                ?.cancel()
        } catch (_: Exception) {}
        if (findRingPrevVolume >= 0) {
            try {
                (getSystemService(AUDIO_SERVICE) as AudioManager)
                    .setStreamVolume(
                        AudioManager.STREAM_ALARM,
                        findRingPrevVolume, 0)
            } catch (_: Exception) {}
            findRingPrevVolume = -1
        }
    }

    // ---------- usage patterns ----------
    private var lastUsagePatternCheckAt = 0L

    private fun openPredicted(pred: UsagePatterns.Prediction) {
        val opened = pred.pkg?.let { pkg ->
            try {
                val intent = packageManager
                    .getLaunchIntentForPackage(pkg)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    pred.label
                } else null
            } catch (_: Exception) { null }
        } ?: AppCommands.openApp(this, pred.label)
        if (opened != null) {
            markAppOpened()
            setPose(R.drawable.pose_happy)
            say("Opening $opened, your usual app now.")
            showCaption("Opening $opened — ${pred.reason}.", 7000)
            recordHistory(lastCommandText, "Opening $opened.")
        } else {
            setPose(R.drawable.pose_angry)
            say("I could not open ${pred.label}, Isaac — " +
                "maybe it was uninstalled.")
            showCaption("${pred.label} not found.", 6000)
        }
        backToIdle(6000)
    }

    private fun handleUsagePatterns(
        command: UsagePatterns.Command
    ) {
        when (command) {
            UsagePatterns.Command.USUAL_APPS -> {
                setPose(R.drawable.pose_happy)
                val line = UsagePatterns.usualAppsLine(this)
                say(line)
                showCaption(line.take(300), 10000)
                recordHistory(lastCommandText, line)
                backToIdle(10000)
            }
            UsagePatterns.Command.USUAL_NOW -> {
                val pred = UsagePatterns.predict(this)
                if (pred == null) {
                    say("No clear usual app at this hour yet, " +
                        "Isaac. Keep using your phone and I " +
                        "learn — say my usual apps to see " +
                        "what I know so far.")
                    showCaption(
                        "No prediction yet — still learning.",
                        7000)
                } else {
                    setPose(R.drawable.pose_happy)
                    say("Around now you normally open " +
                        "${pred.label} — ${pred.reason}. " +
                        "Say open my usual app and I open it.")
                    showCaption(
                        "Usual now: ${pred.label} " +
                            "(${pred.reason}).", 9000)
                }
                backToIdle(9000)
            }
            UsagePatterns.Command.OPEN_USUAL -> {
                val pred = UsagePatterns.predict(this)
                if (pred == null) {
                    // Fall back to the all-time favourite only
                    // when he explicitly asked to open it.
                    val top = UsagePatterns.usualApps(this, 1)
                        .firstOrNull()
                    if (top == null) {
                        say("I do not know your usual app " +
                            "yet, Isaac. Use your phone " +
                            "normally for a day and ask again.")
                        showCaption(
                            "Still learning your apps.", 7000)
                        backToIdle(7000)
                    } else {
                        openPredicted(UsagePatterns.Prediction(
                            top.label,
                            top.pkg.takeUnless {
                                it.startsWith("legacy:")
                            },
                            0.0, "your most used app"))
                    }
                } else {
                    openPredicted(pred)
                }
            }
            UsagePatterns.Command.CLEAR -> {
                askConfirm("clear your usage memory") {
                    UsagePatterns.clear(this)
                    say("Usage memory cleared, Isaac. " +
                        "I forgot your app habits.")
                    showCaption("Usage memory cleared.", 6000)
                    backToIdle(6000)
                }
            }
            UsagePatterns.Command.WATCH_ON -> {
                Prefs.setUsageWatchOn(this, true)
                say("Watching your apps again, Isaac — " +
                    "names only, on this phone, banking " +
                    "and password apps never watched.")
                backToIdle(7000)
            }
            UsagePatterns.Command.WATCH_OFF -> {
                Prefs.setUsageWatchOn(this, false)
                UsagePatterns.onScreenOff(this)
                say("Stopped watching your apps, Isaac. " +
                    "Say watch my apps to restart.")
                backToIdle(6000)
            }
            UsagePatterns.Command.SUGGEST_ON -> {
                Prefs.setUsageSuggestOn(this, true)
                say("App suggestions on, Isaac. I suggest, " +
                    "you say yes — I never open without it.")
                backToIdle(7000)
            }
            UsagePatterns.Command.SUGGEST_OFF -> {
                Prefs.setUsageSuggestOn(this, false)
                say("App suggestions off, Isaac.")
                backToIdle(5000)
            }
            UsagePatterns.Command.AUTO_OPEN_ON -> {
                Prefs.setUsageAutoOpen(this, true)
                say("Auto-open routine on, Isaac. At the " +
                    "usual time I open your usual app " +
                    "myself. Banking and password apps " +
                    "never. Say auto open routine off " +
                    "to stop.")
                showCaption("Auto-open routine ON.", 8000)
                backToIdle(9000)
            }
            UsagePatterns.Command.AUTO_OPEN_OFF -> {
                Prefs.setUsageAutoOpen(this, false)
                say("Auto-open routine off, Isaac. " +
                    "Suggestions only, your yes opens.")
                backToIdle(6000)
            }
            UsagePatterns.Command.STATUS -> {
                val line = UsagePatterns.statusLine(this)
                say(line)
                showCaption(line.take(300), 10000)
                backToIdle(10000)
            }
        }
    }

    /**
     * Proactive usual-app suggestion, throttled to once a
     * minute: only on the home screen (never interrupting an
     * app he is using), only with a strong prediction, once
     * per app per hour-slot, max 3 a day. Suggestion asks his
     * yes; auto-open happens ONLY if he explicitly switched
     * that on. Banking/password apps are never predicted.
     */
    private fun usagePatternsWatchdog() {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastUsagePatternCheckAt < 60_000) return
        lastUsagePatternCheckAt = nowMs
        try { UsagePatterns.confirmPending(this) }
        catch (_: Exception) { }
        if (!screenOn || speaking || thinking ||
            manualListeningPaused ||
            Prefs.gameModeQuiet(this)) return
        if (!Prefs.usageWatchOn(this) ||
            !Prefs.learningOn(this)) return
        if (!Prefs.usageSuggestOn(this) &&
            !Prefs.usageAutoOpen(this)) return
        if (pendingConfirmAction != null) return
        val fg = UsagePatterns.currentForeground(this)
        if (!UsagePatterns.isHomeOrSelf(this, fg)) return
        val pred = UsagePatterns.predict(this) ?: return
        if (!UsagePatterns.claimSuggestionSlot(
                this, pred.label)) return
        if (Prefs.usageAutoOpen(this)) {
            lastCommandText = "auto-open routine"
            openPredicted(pred)
        } else if (Prefs.usageSuggestSpeak(this)) {
            askConfirm("open ${pred.label}") {
                openPredicted(pred)
            }
            showCaption(
                "You usually open ${pred.label} around " +
                    "now (${pred.reason}). Say yes to open.",
                12000)
        } else {
            setPose(R.drawable.pose_wave)
            showCaption(
                "You usually open ${pred.label} around " +
                    "now. Say: open my usual app.", 12000)
            backToIdle(12000)
        }
    }

    /**
     * Wave-2 watchdog work, throttled: prayer-time announce,
     * focus end, health reminders, anti-scroll nudge,
     * proactive morning/evening suggestion. Only speaks when
     * the screen is on, he is not speaking/thinking, not in
     * game-mode quiet, and not tap-paused. Each fires once
     * per its window (persisted keys), never spams.
     */
    private fun jarvis2Watchdog() {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastJarvis2CheckAt < 30_000) return
        lastJarvis2CheckAt = nowMs
        if (!screenOn || speaking || thinking ||
            manualListeningPaused || Prefs.gameModeQuiet(this)
        ) return
        val hour = LocalAbilities.hourNow()
        val today = LocalAbilities.todayKey()

        // Focus session end.
        val focusEnds = Jarvis2.focusEndsAt(this)
        if (focusEnds > 0 && nowMs >= focusEnds &&
            !Jarvis2.focusAnnounced(this)
        ) {
            Jarvis2.setFocusAnnounced(this, true)
            Jarvis2.setFocusEndsAt(this, 0L)
            setPose(R.drawable.pose_happy)
            catView.celebrate()
            if (Prefs.aliveScrollSwap(this)) {
                Alive.logSwap(this, "code", 25)
            }
            say("Focus done, my bro Isaac! " +
                Alive.praise(this, "") +
                " Take 5 minutes " +
                "break, stretch, drink water. Say focus " +
                "for another round.")
            showCaption("Focus done — 5 minute break.", 8000)
            backToIdle(9000)
            return
        }

        // Prayer-time announce (cached times only, no network
        // in the watchdog; cache fills on prayer/briefing ask).
        if (Prefs.jarvis2Prayer(this) &&
            Prefs.jarvis2PrayerReminder(this)
        ) {
            val times = Jarvis2.cachedPrayerTimes(this)
            if (times != null) {
                val nowMin = hour * 60 +
                    Calendar.getInstance().get(Calendar.MINUTE)
                for ((name, hhmm) in times) {
                    if (name == "Sunrise") continue
                    val parts = hhmm.split(":")
                    val at = (parts.getOrNull(0)
                        ?.toIntOrNull() ?: continue) * 60 +
                        (parts.getOrNull(1)?.toIntOrNull()
                            ?: continue)
                    val key = "$today:$name"
                    if (nowMin in at..at + 2 &&
                        Jarvis2.lastPrayerAnnounced(this) != key
                    ) {
                        Jarvis2.setLastPrayerAnnounced(this, key)
                        setPose(R.drawable.pose_wave)
                        say("Isaac, it is time for $name " +
                            "prayer, $hhmm.")
                        showCaption(
                            "$name prayer — $hhmm", 10000)
                        backToIdle(10000)
                        return
                    }
                }
            }
        }

        // Health reminders: water 2h, posture 1h, daytime.
        if (Prefs.jarvis2Health(this) && hour in 8..22) {
            if (nowMs - Jarvis2.lastWaterAt(this) >
                2 * 3600_000L
            ) {
                Jarvis2.setLastWaterAt(this, nowMs)
                say("Water break, Isaac. Drink a glass, " +
                    "then say I drank water.")
                showCaption("Drink water.", 8000)
                backToIdle(8000)
                return
            }
            if (nowMs - Jarvis2.lastPostureAt(this) >
                3600_000L
            ) {
                Jarvis2.setLastPostureAt(this, nowMs)
                say("Posture check, Isaac — sit straight, " +
                    "roll your shoulders, look far for " +
                    "20 seconds.")
                showCaption("Posture + eye break.", 8000)
                backToIdle(8000)
                return
            }
        }

        // Anti-scroll: social app foreground 30+ minutes
        // (45 during focus: 15), nudge max once per hour.
        if (Prefs.jarvis2Focus(this) &&
            nowMs - lastUsageCheckAt > 120_000
        ) {
            lastUsageCheckAt = nowMs
            val fg = Jarvis2.foregroundApp(this)
            if (fg != null && Jarvis2.isScrollApp(fg.first)) {
                val limit = if (focusEnds > nowMs) 15 else 30
                if (fg.second >= limit &&
                    nowMs - Jarvis2.lastScrollNudgeAt(this) >
                    3600_000L
                ) {
                    Jarvis2.setLastScrollNudgeAt(this, nowMs)
                    say("Isaac, ${fg.second} minutes scrolling. " +
                        "Your future self says: one small " +
                        "step — German drill, quiz me, or " +
                        "focus session?")
                    showCaption(
                        "Scrolling ${fg.second} min — " +
                            "small step time.", 9000)
                    backToIdle(9000)
                    return
                }
            }
        }

        // Proactive suggestion: once morning, once evening.
        if (Prefs.jarvis2Proactive(this)) {
            val slot = when (hour) {
                in 8..10 -> "morning"
                in 19..21 -> "evening"
                else -> null
            }
            if (slot != null) {
                val key = "$today:$slot"
                if (Jarvis2.lastSuggestionKey(this) != key) {
                    Jarvis2.setLastSuggestionKey(this, key)
                    setPose(R.drawable.pose_wave)
                    say(Jarvis2.suggestionLine(
                        this, slot == "evening"))
                    showCaption("Suggestion for you, Isaac.", 9000)
                    backToIdle(10000)
                }
            }
        }
    }

    // ---------- unlock companion + scroll guard ----------

    private fun pendingCompanionFresh(): Boolean =
        pendingCompanionKind.isNotBlank() &&
            SystemClock.elapsedRealtime() - pendingCompanionAt <
            90_000

    /** Unlock greeting: varied, one suggestion, asks, listens. */
    private fun maybeUnlockGreeting(): Boolean {
        if (destroyed || speaking || thinking ||
            manualListeningPaused ||
            Prefs.gameModeQuiet(this) ||
            pendingConfirmAction != null ||
            pendingNotifFresh() != null
        ) return false
        if (!XsCompanion.unlockDue(
                this, System.currentTimeMillis())) return false
        val greeting = XsCompanion.greeting(this)
        pendingCompanionOffer = greeting.offer
        pendingCompanionScroll = false
        pendingCompanionKind =
            if (greeting.offer != XsCompanion.Offer.NONE)
                "offer" else "greeting"
        pendingCompanionAt = SystemClock.elapsedRealtime()
        companionListenAfterSpeech = true
        setPose(R.drawable.pose_wave)
        say(greeting.line)
        showCaption(greeting.line, 12000)
        recordHistory("unlock", greeting.line)
        backToIdle(12000)
        return true
    }

    private fun runCompanionOffer(offer: XsCompanion.Offer) {
        when (offer) {
            XsCompanion.Offer.USUAL_APP ->
                UsagePatterns.predict(this)?.let {
                    openPredicted(it)
                } ?: say("No usual app learned yet, Isaac.")
            XsCompanion.Offer.BRIEFING -> speakBriefing()
            XsCompanion.Offer.GERMAN ->
                handleUserText("german drill")
            XsCompanion.Offer.FOCUS ->
                handleUserText("focus 25 minutes")
            XsCompanion.Offer.SCROLL_REPORT ->
                answerLocal(XsCompanion.reportLine(this), "scroll")
            XsCompanion.Offer.DAY_PLAN ->
                answerLocal(Alive.dayPlanLine(this), "day")
            XsCompanion.Offer.NONE -> {}
        }
    }

    /**
     * Answer to a companion question. Returns true when the
     * phrase was consumed; false lets his real command route
     * normally (offer cleared).
     */
    private fun companionAnswer(
        lower: String, text: String
    ): Boolean {
        val kind = pendingCompanionKind
        fun clear() {
            pendingCompanionKind = ""
            pendingCompanionScroll = false
            pendingCompanionOffer = XsCompanion.Offer.NONE
        }
        when (kind) {
            "goals" -> {
                if (lower in setOf("later", "skip", "no",
                        "nothing", "not now")) {
                    clear()
                    say("No plan today then, Isaac. " +
                        "Say my goals are, anytime.")
                    backToIdle(6000)
                    return true
                }
                if (Jarvis2.parse(lower) != null ||
                    Jarvis.parse(lower) != null ||
                    AppCommands.parseOpenCommand(lower) != null
                ) {
                    clear(); return false
                }
                val goals = text
                    .split(Regex("\\s+(?:and|then)\\s+"))
                    .map { it.trim() }
                    .filter { it.isNotBlank() }.take(3)
                if (goals.isEmpty()) { clear(); return false }
                clear()
                XsCompanion.setGoals(this, goals)
                setPose(R.drawable.pose_happy)
                say("Plan saved, my bro Isaac: " +
                    goals.mapIndexed { i, g ->
                        "${i + 1} $g"
                    }.joinToString(", ") +
                    ". I check with you tonight.")
                showCaption(XsCompanion.planLine(this), 10000)
                backToIdle(9000)
                return true
            }
            "evening" -> {
                clear()
                val moodWords = listOf("tired", "happy",
                    "good", "bad", "stressed", "sad", "fine",
                    "great", "sick", "angry", "motivated")
                moodWords.firstOrNull { it in lower }?.let {
                    Jarvis2.moodAdd(this, it)
                }
                val reply = when {
                    "all" in lower ->
                        XsCompanion.markGoalDone(this, 0)
                    "none" in lower || "nothing" in lower ->
                        "No goals finished today, Isaac. " +
                            "Tomorrow we take the first one " +
                            "early, small step."
                    else -> {
                        val nums = Regex("[123]")
                            .findAll(lower)
                            .map { it.value.toInt() }
                            .distinct().toList()
                        if (nums.isEmpty()) {
                            "Okay Isaac. Say goal one done, " +
                                "anytime you finish one."
                        } else {
                            nums.forEach {
                                XsCompanion.markGoalDone(this, it)
                            }
                            XsCompanion.planLine(this)
                        }
                    }
                }
                setPose(R.drawable.pose_happy)
                say(reply + " Rest well tonight.")
                backToIdle(9000)
                return true
            }
            "scroll" -> {
                when {
                    lower in setOf("break", "take a break",
                        "focus", "focus session") -> {
                        clear()
                        XsCompanion.snooze(this, 60)
                        handleUserText("focus 25 minutes")
                        return true
                    }
                    lower.contains("german") -> {
                        clear()
                        XsCompanion.snooze(this, 60)
                        handleUserText("german drill")
                        return true
                    }
                    lower.contains("video") -> {
                        clear()
                        XsCompanion.snooze(this, 60)
                        handleUserText("video idea")
                        return true
                    }
                    lower in setOf("snooze", "later",
                        "keep scrolling", "continue", "no",
                        "leave me", "not now") -> {
                        clear()
                        XsCompanion.snooze(this, 30)
                        say("Okay Isaac, snoozed 30 minutes. " +
                            "I am here when you need me.")
                        backToIdle(6000)
                        return true
                    }
                    else -> { clear(); return false }
                }
            }
            else -> { // offer / greeting
                when (lower) {
                    "yes", "yeah", "yep", "ok", "okay",
                    "do it", "sure" -> {
                        val offer = pendingCompanionOffer
                        clear()
                        if (offer != XsCompanion.Offer.NONE) {
                            runCompanionOffer(offer)
                        } else {
                            say("Tell me what to do, Isaac.")
                            companionListenAfterSpeech = true
                            pendingCompanionKind = "greeting"
                            pendingCompanionAt =
                                SystemClock.elapsedRealtime()
                        }
                        return true
                    }
                    "no", "nope", "nothing", "just checking",
                    "later", "not now", "never mind" -> {
                        clear()
                        say("Okay, my bro Isaac. I am here.")
                        backToIdle(5000)
                        return true
                    }
                    // Bare app name answers the phone
                    // greeting ("Instagram, WhatsApp, or…?").
                    "instagram", "insta" -> {
                        clear()
                        handleUserText("open instagram")
                        return true
                    }
                    "whatsapp", "whats app" -> {
                        clear()
                        handleUserText("open whatsapp")
                        return true
                    }
                    else -> { clear(); return false }
                }
            }
        }
        return false
    }


    /** Alive + quiet genius voice commands. */
    private fun handleAlive(command: Alive.Command) {
        when (command) {
            is Alive.Command.AliveOn -> {
                Prefs.setAliveOn(this, true)
                answerLocal("Alive mode on, Isaac. Moods, " +
                    "jokes, yesterday memory, praise — " +
                    "and gentle when you are tired.",
                    "alive")
            }
            is Alive.Command.AliveOff -> {
                Prefs.setAliveOn(this, false)
                answerLocal("Alive mode off, Isaac. " +
                    "Plain cat again.", "alive")
            }
            is Alive.Command.QuietOn -> {
                Prefs.setQuietGeniusOn(this, true)
                answerLocal("Quiet genius on, Isaac. I " +
                    "watch silently and speak only at " +
                    "golden moments.", "alive")
            }
            is Alive.Command.QuietOff -> {
                Prefs.setQuietGeniusOn(this, false)
                answerLocal("Quiet genius off, Isaac. " +
                    "I speak a little more freely.",
                    "alive")
            }
            is Alive.Command.AliveStatus ->
                answerLocal(Alive.statusLine(this), "alive")
            is Alive.Command.Joke ->
                answerLocal(Alive.joke(this), "joke")
            is Alive.Command.Yesterday ->
                answerLocal(Alive.yesterdayLine(this),
                    "yesterday")
            is Alive.Command.DayPlan ->
                answerLocal(Alive.dayPlanLine(this), "day")
            is Alive.Command.ScrollSwap ->
                answerLocal(Alive.swapLine(this), "swap")
            is Alive.Command.LogSwap -> {
                if (!Prefs.aliveScrollSwap(this)) {
                    answerLocal("Scroll swap is off in " +
                        "settings, Isaac.", "swap")
                } else {
                    catView.celebrate()
                    answerLocal(
                        Alive.logSwap(this, command.kind,
                            command.minutes) + " " +
                            Alive.praise(this, ""), "swap")
                }
            }
            is Alive.Command.MoneyLead -> {
                if (!Prefs.aliveMoneyMaker(this)) {
                    answerLocal("Money maker is off in " +
                        "settings, Isaac.", "money")
                } else {
                    answerLocal(Alive.leadLine(this), "money")
                }
            }
            is Alive.Command.MoneyPitch ->
                answerLocal(Alive.pitchLine(this), "money")
            is Alive.Command.LeadDone -> {
                Alive.markLeadDone(this)
                catView.celebrate()
                answerLocal("Lead done, Isaac. " +
                    Alive.praise(this,
                        "Money moves when you move."),
                    "money")
            }
            is Alive.Command.AddPromise ->
                answerLocal(Alive.addPromise(this,
                    command.text), "promise")
            is Alive.Command.Promises ->
                answerLocal(Alive.promisesLine(this),
                    "promise")
            is Alive.Command.PromiseDone -> {
                catView.celebrate()
                answerLocal(Alive.promiseDone(this),
                    "promise")
            }
            is Alive.Command.AddPrice ->
                answerLocal(Alive.addPrice(this,
                    command.item, command.price), "price")
            is Alive.Command.AskPrice ->
                answerLocal(Alive.askPrice(this,
                    command.item), "price")
            is Alive.Command.Prices ->
                answerLocal(Alive.pricesLine(this), "price")
            is Alive.Command.PersonNote ->
                answerLocal(Alive.personNote(this,
                    command.name, command.note), "people")
            is Alive.Command.PeopleMemory ->
                answerLocal(Alive.peopleLine(this), "people")
        }
    }

    private fun handleCompanion(command: XsCompanion.Command) {
        when (command) {
            is XsCompanion.Command.UnlockOn -> {
                Prefs.setUnlockCompanionOn(this, true)
                answerLocal("Unlock greeting on, Isaac. " +
                    "I talk when you open the phone, " +
                    "with a cooldown so I never nag.",
                    "companion")
            }
            is XsCompanion.Command.UnlockOff -> {
                Prefs.setUnlockCompanionOn(this, false)
                answerLocal("Unlock greeting off, Isaac. " +
                    "Morning briefing still works.",
                    "companion")
            }
            is XsCompanion.Command.ScrollGuardOn -> {
                Prefs.setScrollGuardOn(this, true)
                answerLocal("Scroll guard on, Isaac. " +
                    "Kind check at 15, 30 and 45 minutes.",
                    "scroll")
            }
            is XsCompanion.Command.ScrollGuardOff -> {
                Prefs.setScrollGuardOn(this, false)
                answerLocal("Scroll guard off, Isaac.",
                    "scroll")
            }
            is XsCompanion.Command.ScrollStatus ->
                answerLocal(XsCompanion.statusLine(this), "scroll")
            is XsCompanion.Command.ScrollReport ->
                answerLocal(XsCompanion.reportLine(this), "scroll")
            is XsCompanion.Command.SnoozeScroll -> {
                XsCompanion.snooze(this, 30)
                answerLocal("Scroll nudges snoozed " +
                    "30 minutes, Isaac.", "scroll")
            }
            is XsCompanion.Command.DailyPlan ->
                answerLocal(XsCompanion.planLine(this), "plan")
            is XsCompanion.Command.SetGoals -> {
                XsCompanion.setGoals(this, command.goals)
                answerLocal("Plan saved, my bro Isaac: " +
                    command.goals.mapIndexed { i, g ->
                        "${i + 1} $g"
                    }.joinToString(", ") +
                    ". Evening check tonight.", "plan")
            }
            is XsCompanion.Command.GoalDone -> {
                catView.celebrate()
                answerLocal(
                    XsCompanion.markGoalDone(this, command.which) +
                        " " + Alive.praise(this, ""),
                    "plan")
            }
            is XsCompanion.Command.EveningCheck -> {
                pendingCompanionKind = "evening"
                pendingCompanionAt =
                    SystemClock.elapsedRealtime()
                companionListenAfterSpeech = true
                say(XsCompanion.eveningCheckLine(this))
                backToIdle(12000)
            }
            is XsCompanion.Command.NightRecap -> {
                XsCompanion.markNightRecap(this)
                answerLocal(XsCompanion.nightRecapLine(this),
                    "recap")
            }
            is XsCompanion.Command.LearnBeforeScrollOn -> {
                Prefs.setCompanionLearnBeforeScroll(this, true)
                answerLocal("Learn-before-scroll on, Isaac. " +
                    "A German or Django bite before the feed.",
                    "companion")
            }
            is XsCompanion.Command.LearnBeforeScrollOff -> {
                Prefs.setCompanionLearnBeforeScroll(this, false)
                answerLocal("Learn-before-scroll off, Isaac.",
                    "companion")
            }
            is XsCompanion.Command.MoneyGuardOn -> {
                Prefs.setCompanionMoneyGuard(this, true)
                answerLocal("Money guard on, Isaac. " +
                    "Shopping apps get a weekly-spend check.",
                    "money")
            }
            is XsCompanion.Command.MoneyGuardOff -> {
                Prefs.setCompanionMoneyGuard(this, false)
                answerLocal("Money guard off, Isaac.", "money")
            }
            is XsCompanion.Command.CompanionStatus ->
                answerLocal(XsCompanion.statusLine(this) + " " +
                    XsCompanion.planLine(this), "companion")
            is XsCompanion.Command.ReelSave -> {
                if (!Prefs.companionReelCoach(this)) {
                    answerLocal("Reel coach is off in " +
                        "settings, Isaac.", "reel")
                } else {
                    val n = XsCompanion.reelSave(
                        this, command.idea)
                    answerLocal("Reel idea saved, Isaac. " +
                        "$n ideas in the bank. Say reel " +
                        "coach when you build it.", "reel")
                }
            }
            is XsCompanion.Command.ReelIdeas -> {
                val ideas = XsCompanion.reelIdeas(this)
                answerLocal(
                    if (ideas.isEmpty()) {
                        "No reel ideas saved yet, Isaac. " +
                            "Say save reel idea, then the idea."
                    } else {
                        "Your reel ideas: " +
                            ideas.takeLast(5)
                                .joinToString(". ") + "."
                    }, "reel")
            }
            is XsCompanion.Command.ReelCoach -> {
                if (!Prefs.companionReelCoach(this)) {
                    answerLocal("Reel coach is off in " +
                        "settings, Isaac.", "reel")
                } else {
                    val topic = command.topic.ifBlank {
                        XsCompanion.reelIdeas(this)
                            .lastOrNull() ?: ""
                    }
                    askJarvisBrain(
                        XsCompanion.reelCoachPrompt(
                            command.kind, topic),
                        "reel",
                        saveNotePrefix = "Reel coach: ")
                }
            }
            is XsCompanion.Command.ShopCompare -> {
                if (!Prefs.companionShopHelper(this)) {
                    answerLocal("Shop helper is off in " +
                        "settings, Isaac.", "money")
                } else {
                    askJarvisBrain(
                        XsCompanion.shopComparePrompt(
                            this, command.item),
                        "money")
                    handler.postDelayed({
                        if (!destroyed) AppCommands.webSearch(
                            this,
                            "${command.item} prix maroc " +
                                "avito jumia")
                    }, 6000)
                }
            }
            is XsCompanion.Command.FamilyToday -> {
                if (!Prefs.companionFamily(this)) {
                    answerLocal("Family reminders off in " +
                        "settings, Isaac.", "family")
                } else {
                    val upcoming =
                        XsCompanion.familyUpcoming(this)
                    answerLocal(
                        if (upcoming.isEmpty()) {
                            "No birthdays this week, Isaac. " +
                                Jarvis2.birthdaysText(this)
                                    .ifBlank {
                                        "Save one: say a name, " +
                                            "birthday is, then " +
                                            "the date."
                                    }
                        } else {
                            "Family: " +
                                upcoming.joinToString(". ") +
                                "."
                        }, "family")
                }
            }
            is XsCompanion.Command.HealthStatus ->
                answerLocal(XsCompanion.healthLine(this), "health")
            is XsCompanion.Command.SleepLog -> {
                XsCompanion.sleepLog(this, command.hours)
                answerLocal(
                    "Sleep logged: ${command.hours} hours, " +
                        "Isaac." +
                        if (command.hours < 6)
                            " Too little — early night " +
                                "tonight, my bro."
                        else " Good rest.", "health")
            }
            is XsCompanion.Command.StepsToday -> {
                val steps = XsCompanion.stepsToday(this)
                answerLocal(
                    if (steps > 0L) {
                        "About $steps steps today, Isaac."
                    } else {
                        "No steps counted yet, Isaac. " +
                            "Allow activity permission in " +
                            "settings, companion section, " +
                            "and I count from then."
                    }, "health")
            }
            is XsCompanion.Command.ScamCheck -> {
                if (!Prefs.companionSecurity(this)) {
                    answerLocal("Security guard is off in " +
                        "settings, Isaac.", "security")
                } else {
                    answerLocal(
                        XsCompanion.scamCheck(command.text),
                        "security")
                }
            }
            is XsCompanion.Command.SecurityStatus ->
                answerLocal(XsCompanion.securityLine(this),
                    "security")
        }
    }

    /**
     * Companion watchdog (~30s): scroll stretch nudges,
     * learn-before-scroll + shopping money guard on app open,
     * evening goal check, night recap, prayer heads-up,
     * water/posture. One spoken thing at a time, quiet in
     * game mode / tap-pause / speaking / thinking.
     */
    private fun companionWatchdog() {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastCompanionCheckAt < 30_000) return
        lastCompanionCheckAt = nowMs
        if (!screenOn || speaking || thinking ||
            manualListeningPaused ||
            Prefs.gameModeQuiet(this) ||
            pendingConfirmAction != null ||
            pendingCompanionFresh()
        ) return
        val focusActive =
            Jarvis2.focusEndsAt(this) > nowMs
        Alive.snapshot(this)

        // Foreground transitions: learn bite / money guard.
        when (val event = XsCompanion.foregroundEvent(this)) {
            is XsCompanion.Event.LearnBite -> {
                setPose(R.drawable.pose_wave)
                if (System.currentTimeMillis() / 3600_000 % 2L
                    == 0L
                ) {
                    val (de, en) = Jarvis.germanToday()
                    say("Before ${event.appLabel}, Isaac — " +
                        "one German bite: $de It means: $en " +
                        "Now scroll in peace.")
                    showCaption("German bite: $de\n$en", 10000)
                } else {
                    val item = Jarvis2.quizItem("django")
                    pendingQuiz = item
                    pendingQuizAt =
                        SystemClock.elapsedRealtime()
                    say("Before ${event.appLabel}, Isaac — " +
                        "one Django bite. ${item.question}")
                    showCaption(item.question, 12000)
                    companionListenAfterSpeech = true
                }
                backToIdle(12000)
                return
            }
            is XsCompanion.Event.Money -> {
                setPose(R.drawable.pose_think)
                say(XsCompanion.moneyGuardLine(
                    this, event.appLabel))
                showCaption("Money guard — " +
                    event.appLabel, 10000)
                backToIdle(10000)
                return
            }
            else -> {}
        }

        // Scroll stretch nudges 15/30/45 (focus 10/20/30).
        XsCompanion.tick(this, focusActive)?.let { nudge ->
            val line = XsCompanion.nudgeLine(nudge)
            pendingCompanionKind = "scroll"
            pendingCompanionScroll = true
            pendingCompanionAt = SystemClock.elapsedRealtime()
            companionListenAfterSpeech = true
            setPose(R.drawable.pose_wave)
            if (Prefs.scrollGuardVoice(this)) {
                say(line)
            } else {
                companionListenAfterSpeech = false
            }
            showCaption(line, 14000)
            recordHistory("scroll guard", line)
            backToIdle(14000)
            return
        }

        // Evening goal check, once.
        if (XsCompanion.eveningCheckDue(this)) {
            XsCompanion.markEveningCheck(this)
            pendingCompanionKind = "evening"
            pendingCompanionAt = SystemClock.elapsedRealtime()
            companionListenAfterSpeech = true
            setPose(R.drawable.pose_wave)
            say(XsCompanion.eveningCheckLine(this))
            backToIdle(14000)
            return
        }

        // Night recap + tomorrow step, once.
        if (XsCompanion.nightRecapDue(this)) {
            XsCompanion.markNightRecap(this)
            setPose(R.drawable.pose_sleep)
            say(XsCompanion.nightRecapLine(this))
            backToIdle(14000)
            return
        }

        // Evening scroll report on heavy days (if recap off).
        if (XsCompanion.eveningReportDue(this) &&
            !Prefs.companionNightRecap(this)
        ) {
            XsCompanion.markEveningReport(this)
            say(XsCompanion.reportLine(this))
            backToIdle(12000)
            return
        }

        // Prayer heads-up 10 minutes before (cached times).
        if (Prefs.companionPrayerNudge(this)) {
            val times = Jarvis2.cachedPrayerTimes(this)
            if (times != null) {
                val cal = Calendar.getInstance()
                val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 +
                    cal.get(Calendar.MINUTE)
                for ((name, hhmm) in times) {
                    if (name == "Sunrise") continue
                    val parts = hhmm.split(":")
                    val at = (parts.getOrNull(0)
                        ?.toIntOrNull() ?: continue) * 60 +
                        (parts.getOrNull(1)?.toIntOrNull()
                            ?: continue)
                    val key = LocalAbilities.todayKey() +
                        ":pre:$name"
                    if (at - nowMin in 9..11 &&
                        Jarvis2.lastPrayerAnnounced(this) != key
                    ) {
                        Jarvis2.setLastPrayerAnnounced(this, key)
                        say("Isaac, $name prayer in about " +
                            "10 minutes, at $hhmm.")
                        showCaption("$name in 10 min — $hhmm",
                            9000)
                        backToIdle(9000)
                        return
                    }
                }
            }
        }

        // Quiet genius: golden moments only (scored,
        // capped, cooldown — silence is the default).
        Alive.goldenMoment(this)?.let { golden ->
            setPose(R.drawable.pose_wave)
            say(golden.line)
            showCaption(golden.line, 12000)
            recordHistory("golden moment", golden.line)
            backToIdle(12000)
            return
        }

        // Water 2h / posture 1h, daytime. (Jarvis2 health
        // toggle is the old switch; companion body nudges
        // is the new one — either on enables, timers shared
        // so they never double-speak.)
        if (Prefs.companionBodyNudges(this) &&
            !Prefs.jarvis2Health(this)
        ) {
            val hour = LocalAbilities.hourNow()
            if (hour in 8..22) {
                if (nowMs - Jarvis2.lastWaterAt(this) >
                    2 * 3600_000L &&
                    Jarvis2.lastWaterAt(this) > 0L
                ) {
                    Jarvis2.setLastWaterAt(this, nowMs)
                    say("Water break, Isaac. Drink a glass.")
                    showCaption("Drink water.", 7000)
                    backToIdle(8000)
                    return
                }
                if (Jarvis2.lastWaterAt(this) == 0L) {
                    Jarvis2.setLastWaterAt(this, nowMs)
                }
                if (nowMs - Jarvis2.lastPostureAt(this) >
                    3600_000L &&
                    Jarvis2.lastPostureAt(this) > 0L
                ) {
                    Jarvis2.setLastPostureAt(this, nowMs)
                    say("Posture check, Isaac — sit " +
                        "straight, roll your shoulders, " +
                        "look far for 20 seconds.")
                    showCaption("Posture + eye break.", 7000)
                    backToIdle(8000)
                    return
                }
                if (Jarvis2.lastPostureAt(this) == 0L) {
                    Jarvis2.setLastPostureAt(this, nowMs)
                }
            }
        }
    }

    /** Step counter sensor (needs activity permission). */
    private fun registerStepCounter() {
        if (!Prefs.companionHealth(this)) return
        try {
            val sm = getSystemService(SENSOR_SERVICE)
                as SensorManager
            val sensor = sm.getDefaultSensor(
                Sensor.TYPE_STEP_COUNTER) ?: return
            val listener = object : SensorEventListener {
                override fun onSensorChanged(
                    event: SensorEvent?
                ) {
                    val total = event?.values?.firstOrNull()
                        ?.toLong() ?: return
                    XsCompanion.noteSteps(
                        this@OverlayService, total)
                }
                override fun onAccuracyChanged(
                    sensor: Sensor?, accuracy: Int
                ) {}
            }
            stepListener = listener
            sm.registerListener(
                listener, sensor,
                SensorManager.SENSOR_DELAY_NORMAL)
        } catch (_: Exception) {}
    }

    /** Full briefing: weather, reminders, anime, battery,
     *  German phrase, subscriptions, one headline. */
    private fun speakBriefing() {
        setPose(R.drawable.pose_wave)
        catView.state = CatState.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        Thread {
            val weather = LocalAbilities.weather(tomorrow = false)
            val headline = if (Prefs.jarvisNews(this)) {
                Jarvis.newsHeadlines().firstOrNull()
            } else null
            val prayer = if (Prefs.jarvis2Prayer(this)) {
                Jarvis2.prayerTimes(this)?.let {
                    Jarvis2.nextPrayerLine(it)
                }
            } else null
            handler.post {
                thinking = false
                if (destroyed) return@post
                val parts = mutableListOf(
                    "Briefing, my bro Isaac. " +
                        LocalAbilities.dateToday() + " " +
                        LocalAbilities.timeNow())
                if (weather != null) parts.add(weather)
                val reminders = Reminders.todayTexts(this)
                parts.add(
                    if (reminders.isEmpty()) {
                        "No reminders today."
                    } else {
                        "Reminders: " + reminders.take(3)
                            .joinToString(", ") + "."
                    }
                )
                when (Calendar.getInstance()
                    .get(Calendar.DAY_OF_WEEK)) {
                    Calendar.SATURDAY -> parts.add(
                        "Black Clover drops today at 16:30.")
                    Calendar.FRIDAY -> parts.add(
                        "Tokyo Revengers drops today at 19:30.")
                    Calendar.SUNDAY -> parts.add(
                        "Anime check day — say anime news.")
                }
                LocalAbilities.batteryPercent(this)?.let {
                    parts.add("Battery $it percent.")
                }
                val subs = Jarvis.subscriptionsText(this)
                if (subs.isNotBlank()) {
                    parts.add("Subscriptions tracked: $subs.")
                }
                if (Prefs.jarvisGerman(this)) {
                    val (de, en) = Jarvis.germanToday()
                    parts.add("German: $de It means: $en")
                }
                headline?.let { parts.add("Headline: $it") }
                prayer?.let { parts.add(it) }
                if (Prefs.jarvis2Proactive(this)) {
                    parts.add(Jarvis2.suggestionLine(
                        this,
                        LocalAbilities.hourNow() >= 17))
                }
                lastTopic = "briefing"
                setPose(R.drawable.pose_happy)
                val spoken = parts.joinToString(" ")
                say(spoken)
                showCaption(spoken.take(400), 14000)
                recordHistory(lastCommandText, spoken)
                backToIdle(14000)
            }
        }.start()
    }

    private fun openAlarmClock(hour: Int, minute: Int) {
        try {
            markAppOpened()
            startActivity(
                Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(AlarmClock.EXTRA_MESSAGE, "xs alarm")
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        } catch (_: Exception) { /* clock app missing */ }
    }

    private fun finishGoodNight(extra: String) {
        setPose(R.drawable.pose_sleep)
        catView.state = CatState.SLEEP
        // Sleep listening until morning; tap wakes sooner,
        // screen-off stops him anyway.
        wakePausedUntil = SystemClock.elapsedRealtime() +
            8 * 60 * 60 * 1000L
        handler.removeCallbacks(wakeRunnable)
        cancelWakeSession()
        say("$extra Good night, my bro Isaac.")
        showCaption("Good night — sleeping. Tap me to wake.", 8000)
    }

    // ---- call helper ----
    private fun onCallEvent(event: NotificationHub.CallEvent) {
        if (destroyed || !Prefs.jarvisCall(this)) return
        if (event.missed) {
            lastMissedCaller = event.caller
            pendingCaller = ""
            if (!Prefs.gameModeQuiet(this) && screenOn &&
                !speaking && !thinking
            ) {
                setPose(R.drawable.pose_wave)
                say("Missed call from ${event.caller}, Isaac. " +
                    "Say call back and I open the dialer.")
                showCaption(
                    "Missed call: ${event.caller}\nSay \"call back\"",
                    10000)
                backToIdle(10000)
            }
            return
        }
        pendingCaller = event.caller
        pendingCallerAt = SystemClock.elapsedRealtime()
        setPose(R.drawable.pose_wave)
        // Caption always; voice short so it does not fight the
        // ringtone for long.
        showCaption(
            "Call from ${event.caller}\nSay \"answer\" or \"reject\"",
            15000)
        if (!Prefs.gameModeQuiet(this)) {
            say("Call from ${event.caller}, Isaac. " +
                "Answer, or reject?")
        }
        backToIdle(15000)
    }

    private fun telecom(): TelecomManager? = try {
        getSystemService(TELECOM_SERVICE) as TelecomManager
    } catch (_: Exception) { null }

    private fun hasCallPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) ==
            PackageManager.PERMISSION_GRANTED

    private fun answerCall() {
        if (!Prefs.jarvisCall(this)) { jarvisOff("Call helper"); return }
        val ringing = pendingCaller.isNotBlank() &&
            SystemClock.elapsedRealtime() - pendingCallerAt < 60_000
        if (!ringing && !inCallNow()) {
            answerLocal(
                "No call is ringing right now, Isaac.", "call")
            return
        }
        if (!hasCallPermission()) {
            answerLocal(
                "I need the answer-calls permission first, " +
                    "Isaac — allow it in xs settings, then I " +
                    "can answer by voice.", "call")
            return
        }
        try {
            telecom()?.acceptRingingCall()
            pendingCaller = ""
            showCaption("Answered.", 4000)
        } catch (_: Exception) {
            answerLocal(
                "Android blocked answering, Isaac. Tap answer " +
                    "on the call screen this time.", "call")
        }
    }

    private fun rejectCall() {
        if (!Prefs.jarvisCall(this)) { jarvisOff("Call helper"); return }
        if (!inCallNow() && pendingCaller.isBlank()) {
            answerLocal("No call to reject, Isaac.", "call")
            return
        }
        if (!hasCallPermission()) {
            answerLocal(
                "I need the answer-calls permission to reject " +
                    "by voice, Isaac — allow it in xs settings.",
                "call")
            return
        }
        try {
            @Suppress("DEPRECATION")
            val ended = telecom()?.endCall() ?: false
            pendingCaller = ""
            if (ended) {
                showCaption("Call rejected.", 4000)
                say("Rejected, Isaac.")
            } else {
                answerLocal(
                    "Android would not end it, Isaac. Tap " +
                        "reject on the call screen.", "call")
            }
        } catch (_: Exception) {
            answerLocal(
                "Android blocked rejecting, Isaac. Tap reject " +
                    "on the call screen this time.", "call")
        }
    }

    private fun callBack() {
        if (!Prefs.jarvisCall(this)) { jarvisOff("Call helper"); return }
        val who = lastMissedCaller
        if (who.isBlank()) {
            answerLocal(
                "No missed call saved, Isaac. Say call, then " +
                    "the name or number.", "call")
            return
        }
        askConfirm("open the dialer to call back $who") {
            markAppOpened()
            say(AppCommands.openDialer(this, who))
            backToIdle(5000)
        }
    }

    // ---- location reminders (coarse, transition only) ----
    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

    private fun lastKnownLocation(): Location? {
        if (!hasLocationPermission()) return null
        return try {
            val lm = getSystemService(LOCATION_SERVICE)
                as LocationManager
            listOf(
                LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            ).mapNotNull { provider ->
                try {
                    lm.getLastKnownLocation(provider)
                } catch (_: Exception) { null }
            }.maxByOrNull { it.time }
        } catch (_: Exception) { null }
    }

    /**
     * Watchdog hook (throttled to once a minute): coarse
     * distance to saved home; fire reminders only on the
     * home/leave transition. No tracking, no map, no upload.
     */
    private fun checkLocationReminders() {
        if (!Prefs.jarvisLocation(this) || !Prefs.hasHome(this)) return
        if (Jarvis.locReminders(this).isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastLocCheckAt < 60_000) return
        lastLocCheckAt = now
        val loc = lastKnownLocation() ?: return
        val home = Location("home").apply {
            latitude = Prefs.homeLat(this@OverlayService).toDouble()
            longitude = Prefs.homeLon(this@OverlayService).toDouble()
        }
        val homeNow = loc.distanceTo(home) <= 250f
        val before = wasHome
        wasHome = homeNow
        if (before == null || before == homeNow) return
        val fired = Jarvis.takeLocReminders(this, homeNow)
        if (fired.isEmpty() || speaking || thinking) return
        setPose(R.drawable.pose_wave)
        say(
            (if (homeNow) "Welcome home, Isaac. "
             else "Leaving home, Isaac. ") +
                fired.joinToString(". ") { it.what } + "."
        )
        backToIdle(10000)
    }

    // ---- PC link (honest: queue when unreachable) ----
    private fun pcSend(command: String) {
        if (!Prefs.jarvisPc(this)) { jarvisOff("PC link"); return }
        val ip = Prefs.pcIp(this)
        if (ip.isBlank()) {
            Jarvis.pcEnqueue(this, command)
            answerLocal(
                "Queued for your PC, Isaac. First type your " +
                    "PC address in xs settings, Jarvis section, " +
                    "and run the desktop listener — then I " +
                    "send it for real.", "pc")
            return
        }
        setPose(R.drawable.pose_think)
        catView.state = CatState.THINKING
        thinking = true
        thinkingSince = SystemClock.elapsedRealtime()
        val port = Prefs.pcPort(this)
        Thread {
            // Flush the queue first, then this command.
            val queued = Jarvis.pcQueue(this)
            var sent = 0
            for (old in queued) {
                if (Jarvis.pcSend(ip, port, old)) sent++ else break
            }
            if (sent == queued.size && queued.isNotEmpty()) {
                Jarvis.pcClearQueue(this)
            }
            val ok = Jarvis.pcSend(ip, port, command)
            if (!ok) Jarvis.pcEnqueue(this, command)
            handler.post {
                thinking = false
                if (destroyed) return@post
                answerLocal(
                    if (ok) {
                        "Sent to your PC, Isaac: $command." +
                            if (sent > 0) {
                                " Also sent $sent queued."
                            } else ""
                    } else {
                        "PC did not answer, Isaac — queued: " +
                            "$command. Same Wi-Fi and the " +
                            "desktop listener running, then it " +
                            "goes through."
                    }, "pc")
            }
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
        history.add(user to xs.take(600))
        while (history.size > 12) history.removeAt(0)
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

    /** Stop whichever voice is talking (Edge or phone). */
    private fun stopSpeaking() {
        speechGen++ // stale TTS/cloud callbacks must not re-queue or unmute wake
        if (::edgeTts.isInitialized) edgeTts.stop()
        tts?.stop()
        speaking = false
        if (::catView.isInitialized) catView.speechLevel = 0f
    }

    private fun say(text: String) {
        // Dedupe: identical text within 30s is spam (wake loop hearing
        // himself, service restart, double callbacks) — say it once.
        val now = SystemClock.elapsedRealtime()
        if (text == lastSayText && now - lastSayAt < SAY_DEDUPE_MS) return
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
        // Waveform sync estimate: vowel density ~ syllable energy.
        val vowels = text.count { it.lowercaseChar() in "aeiou" }
        catView.speechLevel =
            (0.35f + vowels.toFloat() / maxOf(1, text.length))
                .coerceIn(0.3f, 1f)
        handler.removeCallbacks(wakeRunnable) // never listen over his own voice
        novaWake?.stop() // Bixby ear must not hear Nova himself
        // Voice (2026-12-21): Edge Andrew ONLY. Gemini cloud
        // voice removed; phone TTS emergency only if Edge fails.
        speakWithEdge(text, gen)
    }

    private fun onVoiceStarted(gen: Int) {
        if (gen == speechGen && !listeningForCommand) {
            catView.state = CatState.SPEAKING
        }
    }

    private fun onVoiceDone(gen: Int) {
        if (gen != speechGen) return // replaced; not ours
        speaking = false
        // Companion asked a question: listen for the answer
        // (covers tap-only mode; ambient hears it anyway).
        if (companionListenAfterSpeech && !destroyed) {
            companionListenAfterSpeech = false
            handler.postDelayed({
                if (!destroyed && !speaking && !thinking) {
                    startCommandListen()
                }
            }, 400)
            return
        }
        // A notification held while he was speaking goes next.
        if (tryAnnounceQueuedNotif()) return
        // Speaking was the only pause: straight back to listening.
        refreshListeningVisual()
        scheduleWake(WAKE_RESTART_MS)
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
            onFallback = { rest, why ->
                if (gen != speechGen) return@speak
                if (!edgeErrorShown) {
                    edgeErrorShown = true
                    showCaption(
                        "Edge voice failed — $why. Using phone emergency voice.",
                        8000
                    )
                }
                if (rest.isNotBlank()) speakWithPhone(rest, gen)
                else onVoiceDone(gen)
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
        // loud no-match is why "Nova" kept missing (2026-12-21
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

    private fun listenIntent(wake: Boolean = false): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            // Isaac's accent: language from settings / voice
            // ("listen in arabic"), AUTO rotates on failure.
            // Ambient wake is pinned to en-US: "Nova" is an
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
            // Partial ON even for wake: catch "xs" early instead of
            // waiting for the recognizer to finish the whole phrase.
            // Offline recognizer only when Isaac turned it on
            // AFTER downloading offline English (settings
            // guidance). Default off: prefer-offline with no
            // pack was the wake killer.
            if (Prefs.offlineRecognizer(this@OverlayService)) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5) // top-5 alternatives: more rivals = better did-you-mean
            // Longer silence tolerance so he is not cut off mid-thought.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (wake) 1200L else 2200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (wake) 900L else 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                if (wake) 4000L else 6000L)
        }

    private fun listenMode(): Prefs.ListenMode = Prefs.listenMode(this)
    private fun alwaysHear(): Boolean =
        listenMode() == Prefs.ListenMode.ALWAYS_HEAR
    private fun bixbyWakeMode(): Boolean =
        listenMode() == Prefs.ListenMode.BIXBY_WAKE

    /** Offline wake ear usable right now (model present and
     *  not in its post-failure fallback window). */
    private fun bixbyEarUsable(): Boolean =
        bixbyWakeMode() && NovaWake.isInstalled(this) &&
            SystemClock.elapsedRealtime() >= novaWakeFailedUntil

    /** Bixby mode but offline ear not usable (model not
     *  downloaded yet, or ear failed): Nova must work NOW,
     *  no download first. Fallback = always-hear while the
     *  screen is on, so "Nova", "Nova, open WhatsApp" and
     *  plain commands all work immediately. Downloading the
     *  model only adds offline + screen-off ears and lower
     *  battery. (Wake-only fallback missed "Nova" whenever
     *  the recognizer heard Noah/Nora/no va.) */
    private fun bixbyFallback(): Boolean =
        bixbyWakeMode() && !bixbyEarUsable()
    private fun effectiveAlwaysHear(): Boolean =
        alwaysHear() || bixbyFallback()

    private fun lowBatteryMode(): Boolean =
        listenMode() != Prefs.ListenMode.TAP_ONLY

    /**
     * Should ambient listening be running right now? Always-hear
     * / wake-x: as long as the screen is on (Isaac's rule
     * 2026-12-18). Bixby wake: screen on OR off (his toggle),
     * but only with the offline model — the recognizer fallback
     * never loops with the screen off. Other stops: tap-stop,
     * spoken "sleep", his own speaking (callers/watchdog),
     * tap-only, voice enrollment, low battery unplugged
     * (<=10% screen on, <=20% screen off).
     */
    private fun shouldAmbientListen(): Boolean {
        if (destroyed || manualListeningPaused) return false
        if (listenMode() == Prefs.ListenMode.TAP_ONLY) return false
        if (!screenOn) {
            val darkOk = bixbyEarUsable() &&
                Prefs.wakeScreenOff(this)
            if (!darkOk) return false
        }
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
        if (showCaption && screenOn) {
            showCaption(
                when {
                    alwaysHear() -> "Listening… always hearing you"
                    bixbyEarUsable() ->
                        "Listening for \"" +
                            Prefs.assistantName(this) +
                            "\" — offline, like Bixby"
                    bixbyWakeMode() ->
                        "Nova ready NOW — say \"Nova, open " +
                            "WhatsApp\" (no download needed)"
                    else ->
                        "Listening for \"" +
                            Prefs.assistantName(this) + "\"…"
                },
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
        // Held notifications announce once speech/call/screen
        // allows; expiry keeps them from going stale.
        tryAnnounceQueuedNotif()
        checkLocationReminders()
        usagePatternsWatchdog()
        jarvis2Watchdog()
        companionWatchdog()
        if (shouldAmbientListen() && !speaking && !thinking &&
            !listeningForCommand && !recognizerBusy &&
            novaWake?.isRunning != true
        ) {
            handler.removeCallbacks(wakeRunnable)
            startWakeListen()
        }
        if (!shouldAmbientListen() || speaking || thinking ||
            listeningForCommand
        ) {
            novaWake?.stop()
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
        // Screen-off Bixby ear pauses earlier (20%) so it can
        // never drain the phone overnight unplugged.
        val floor = if (!screenOn && bixbyWakeMode())
            LOW_BATTERY_SCREEN_OFF_PCT else LOW_BATTERY_MIN_PCT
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

    private fun cancelRecognizerSession() {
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
        novaWake?.stop()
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
        }
    }

    /** Explicit command listen (tap-only, bare "x", clarification). */
    private fun startCommandListen() {
        manualListeningPaused = false
        handler.removeCallbacks(wakeRunnable)
        novaWake?.stop() // command recognizer owns the mic alone
        syncWakeLock()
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
        if (bixbyEarUsable()) {
            // Bixby ear: offline keyword spotter owns the mic
            // until "Nova", then the command recognizer opens.
            cancelRecognizerSession()
            if (novaWake?.isRunning != true) {
                if (System.currentTimeMillis() -
                    Prefs.wakeSessionAt(this) > 30000L
                ) {
                    Prefs.setWakeSessionAt(
                        this, System.currentTimeMillis())
                }
                novaWake?.start()
            }
            syncWakeLock()
            refreshListeningVisual()
            return
        }
        if (bixbyWakeMode() && screenOn &&
            !NovaWake.isInstalled(this) && !bixbyModelNoticeShown
        ) {
            bixbyModelNoticeShown = true
            showCaption(
                "Nova ready NOW, screen on — say \"Nova, open " +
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

    /** Offline ear heard "Nova": chime, then command listen —
     *  the Bixby move. Mic is already free (engine released it
     *  before this callback). */
    private fun onNovaWakeHeard() {
        if (destroyed || manualListeningPaused) return
        if (speaking || thinking || listeningForCommand) {
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        Prefs.setWakeHeardAt(this, System.currentTimeMillis())
        lastHeardText = Prefs.assistantName(this)
        lastHeardAt = SystemClock.elapsedRealtime()
        setPose(R.drawable.pose_happy)
        try {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 55)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 140)
            handler.postDelayed({ tone.release() }, 400)
        } catch (_: Exception) {}
        showCaption(
            "${Prefs.assistantName(this)} — yes, Isaac? " +
                "Say the command.", 4000)
        handler.postDelayed({
            if (!destroyed && !speaking && !thinking) {
                startCommandListen()
            }
        }, 300)
    }

    /** Offline ear failed: fall back to the recognizer wake
     *  loop for 10 minutes (screen on), say why once. */
    private fun onNovaWakeError(why: String) {
        if (destroyed) return
        Prefs.setWakeError(this, why, System.currentTimeMillis())
        novaWakeFailedUntil =
            SystemClock.elapsedRealtime() + 10 * 60 * 1000L
        syncWakeLock()
        if (screenOn && !manualListeningPaused &&
            listenMode() != Prefs.ListenMode.TAP_ONLY
        ) {
            showCaption(
                "Bixby ear paused ($why). Listening for " +
                    "\"Nova\" the old way meanwhile.", 7000)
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
            novaWake?.isRunning == true && shouldAmbientListen()
        try {
            if (need) {
                if (wakeLock == null) {
                    wakeLock = (getSystemService(POWER_SERVICE)
                        as PowerManager).newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "xs:nova-wake").apply {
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
                // Heard speech but no match in this language:
                // AUTO tries the next language next time.
                if (sessionMaxRms > 3f) {
                    rotateListenLanguageIfAuto("no match")
                }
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
                    // Ambient wake: NEVER rotate language here.
                    // Loud speech + no match used to rotate away
                    // from English, so each "Nova" made the next
                    // one harder to hear. Stay en-US, say so.
                    if (sessionMaxRms > 3f && screenOn &&
                        SystemClock.elapsedRealtime() -
                        lastWakeMissCaptionAt > 15000L
                    ) {
                        lastWakeMissCaptionAt =
                            SystemClock.elapsedRealtime()
                        showCaption(
                            "Heard sound, not \"Nova\" yet — " +
                                "listening in English. Say: " +
                                "Nova, open WhatsApp", 4000)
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
            // Wake-x mode: stay visually quiet until "x" is heard.
            // Always-hear shows the waveform so Isaac sees he hears.
            if (!listeningForCommand && !effectiveAlwaysHear()) return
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
            if (effectiveAlwaysHear()) {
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
            // Wake-x / Bixby fallback: trigger as soon as a
            // partial clearly starts with a wake variant
            // ("Nova"/"x" alone, or wake + command).
            if (partialWakeHandled || speaking || thinking) return
            val oneWord = setOf("weather", "battery", "time",
                "date", "sleep", "notes", "anime", "briefing",
                "sentry", "flashlight")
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

    /** Wake name "Nova" on the phone (Isaac picked Nova
     *  2026-12-20; PC cat is Nova too). "Nova /
     *  hey Nova / ok Nova" + anything after = command, stripped
     *  and routed like any other command; bare "Nova" gets
     *  "Yes, Isaac?" then he listens. Siri/x/xs stay as phone
     *  wake aliases. Mishearings "series"/"sorry" count ONLY
     *  contextually: bare, or followed by a command starter —
     *  "sorry I am late" in chat must never wake him. Longest
     *  first. He is Nova, xs the blue cat. */
    private fun splitWake(text: String): Pair<Boolean, String> {
        val clean = text.trim().replace(Regex("[.,!?]"), "")
            .replace(Regex("\\s+"), " ")
        val lower = clean.lowercase(Locale.US)
        val name = Prefs.assistantName(this).lowercase(Locale.US)
        val variants = listOf(
            "hey $name", "ok $name", "okay $name", "yes $name",
            "hey nova", "ok nova", "okay nova", "yes nova",
            "hey siri", "ok siri", "okay siri", "yes siri",
            "hey xs", "ok xs", "okay xs", "yes xs",
            "hey x", "ok x", "okay x", "yes x",
            name, "nova", "siri",
            "x s", "ex es", "excess", "exes", "axis", "eggs",
            "iks", "xs", "ex", "x"
        ).distinct()
        for (v in variants) {
            if (lower == v) return true to ""
            if (lower.startsWith("$v "))
                return true to clean.substring(v.length).trim()
        }
        // Contextual mishearings of "Siri".
        val commandStarters = setOf(
            "open", "close", "what", "weather", "timer", "remind",
            "tap", "type", "scroll", "send", "call", "search",
            "play", "turn", "flashlight", "briefing", "translate",
            "tell", "set", "wake", "sleep", "battery", "time",
            "prayer", "sentry", "read", "write", "google")
        // Contextual mishearings of "Nova" (accent): bare, or
        // hey/ok + mishearing, or mishearing + command starter.
        // "Noah" in chat with a non-command after it never wakes.
        for (v in listOf(
            "noah", "nora", "no va", "know va", "no ba", "novah",
            "hey noah", "ok noah", "hey nora", "ok nora"
        )) {
            if (lower == v) return true to ""
            if (lower.startsWith("$v ")) {
                val rest = clean.substring(v.length).trim()
                val first = rest.lowercase(Locale.US)
                    .split(" ").firstOrNull().orEmpty()
                if (first in commandStarters) return true to rest
            }
        }
        for (v in listOf("series", "sorry", "seeri", "siry")) {
            if (lower == v) return true to ""
            if (lower.startsWith("$v ")) {
                val rest = clean.substring(v.length).trim()
                val first = rest.lowercase(Locale.US)
                    .split(" ").firstOrNull().orEmpty()
                if (first in commandStarters) return true to rest
            }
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
            "stop", "forget", "calculate", "tap", "click", "type",
            "write", "scroll", "send", "saying", "back", "home",
            "recents", "screen", "reply", "ignore", "snooze",
            "close", "briefing", "prayer", "flashlight",
            "translate", "german", "madrid", "listen", "accent")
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
        // "stop" interrupts him mid-speech, Siri-style. It also
        // cancels phone-control confirmations and flows.
        if (heardLower in STOP_PHRASES && !isOwnEcho(heard)) {
            controlFlowGen++
            cancelMultiTask()
            pendingConfirmAction = null
            pendingConfirmLabel = ""
            clearPendingNotif()
            pendingUnlockCheck = emptyList()
            stopSpeaking()
            thinking = false
            listeningForCommand = false
            pendingClarifyCandidate = ""
            pendingCorrectionHeard = ""
            setPose(R.drawable.pose_idle)
            showCaption("Heard: “$heard” → Stopped. Listening…", 3000)
            refreshListeningVisual()
            scheduleWake(WAKE_RESTART_MS)
            return
        }
        if ((speaking || thinking) && !listeningForCommand &&
            pendingClarifyCandidate.isEmpty() &&
            pendingConfirmAction == null &&
            pendingNotifFresh() == null &&
            pendingUnlockCheck.isEmpty() &&
            pendingCompanionKind.isEmpty()
        ) {
            scheduleWake(WAKE_RESTART_MS); return
        }
        // Own-echo guard, with one exemption: short answers to a
        // question xs just asked ("yes", "reply", "ignore"…) are
        // words from his own spoken question, so the echo check
        // would swallow Isaac's real answer after speech ends.
        // The recognizer does not listen while he speaks, so a
        // post-speech answer is Isaac, not echo.
        val awaitingAnswer = pendingConfirmAction != null ||
            pendingClarifyCandidate.isNotEmpty() ||
            pendingCorrectionHeard.isNotEmpty() ||
            pendingNotifFresh() != null ||
            pendingUnlockCheck.isNotEmpty() ||
            pendingCompanionKind.isNotEmpty()
        if (heard.isNotEmpty() && !listeningForCommand &&
            isOwnEcho(heard) && !(awaitingAnswer && !speaking)
        ) {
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

        // Noise gate: near-silent ambient stray (TV/room) with
        // no wake name and no pending question = ignore quietly.
        if (Prefs.noiseGate(this) && !listeningForCommand &&
            sessionMaxRms < 0f && !splitWake(heard).first &&
            pendingConfirmAction == null &&
            pendingClarifyCandidate.isEmpty() &&
            pendingCorrectionHeard.isEmpty() &&
            pendingNotifFresh() == null &&
            pendingUnlockCheck.isEmpty() &&
            pendingCompanionKind.isEmpty() &&
            heard.split(" ").size < 3
        ) {
            if (bixbyFallback()) showCaption(
                "Heard: \"$heard\" — too quiet/noise. " +
                    "Say: Nova, open WhatsApp", 3000)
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
                    say("Cancelled, Isaac. Nothing done.")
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
                    setPose(R.drawable.pose_think)
                    lastHeardText = heard
                    lastHeardAt = SystemClock.elapsedRealtime()
                    say("Okay Isaac, what did you mean? " +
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

        // Unlock message check answer: bare "yes" / "no" to
        // "want to check?" — before wake-strip/stray filters.
        if (pendingUnlockCheckFresh() &&
            handleUnlockCheckAnswer(heard)
        ) {
            listeningForCommand = false
            scheduleWake(WAKE_RESTART_MS)
            return
        }

        // Notification answer: "reply …" / "open" / "ignore" /
        // "snooze" while xs waits on a message he announced.
        // Checked before wake-strip/stray-word filters so a bare
        // "reply" or "ignore" still counts.
        if (pendingNotifFresh() != null &&
            handleNotificationAnswer(heard)
        ) {
            listeningForCommand = false
            scheduleWake(WAKE_RESTART_MS)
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
        val commandAlts = strippedAlts.filter { it.isNotBlank() }

        // Bare wake name ("Nova", alias Siri/x/xs) -> "Yes, Isaac?"
        // then listen for the command.
        if (commandAlts.isEmpty() && anyWake) {
            listeningForCommand = false
            Prefs.setWakeHeardAt(this, System.currentTimeMillis())
            wakeBackoffMs = WAKE_RESTART_MS
            setPose(R.drawable.pose_happy)
            lastHeardText = heard
            lastHeardAt = SystemClock.elapsedRealtime()
            say("Yes, Isaac?")
            showCaption(
                "${Prefs.assistantName(this)} — Yes, Isaac? " +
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
                say("Accent training stopped, Isaac. " +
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
                // Wake modes: only react to "Nova …" / "x …"
                scheduleWake(WAKE_RESTART_MS); return
            }
            // Always-hear: single stray word = noise, show only.
            val topWords = commandAlts[0].split(" ").filter { it.isNotBlank() }
            val oneWordCommands = setOf(
                "sleep", "notes", "anime", "weather", "battery", "sentry",
                "time", "date", "reminders", "timers", "hi", "hello",
                // Feedback on the last brain answer.
                "wrong", "incorrect"
            )
            val answeringCompanion =
                pendingCompanionKind.isNotEmpty() &&
                SystemClock.elapsedRealtime() -
                    pendingCompanionAt < 90_000
            val answeringClarify = pendingSmartClarify.isNotBlank() &&
                SystemClock.elapsedRealtime() -
                    pendingSmartClarifyAt < 90_000
            if (effectiveAlwaysHear() && !anyWake && topWords.size < 2 &&
                !answeringClarify && !answeringCompanion &&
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
                            "Say: Nova, then the command.", 3000)
                    scheduleWake(WAKE_RESTART_MS)
                    return
                }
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
                showCaption(
                    "Heard: “${verdict.heard}” — did you mean " +
                        "“${verdict.candidate}”? Yes / no.", 10000)
                // Speak the question only when Isaac addressed
                // him (tap/wake/multi-word); a stray near-miss
                // word gets the caption + a pending yes/no, so
                // TV noise never makes Nova talk — but it is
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
                setPose(R.drawable.pose_think)
                lastHeardText = verdict.heard.ifBlank { heard }
                lastHeardAt = SystemClock.elapsedRealtime()
                // Speak only when Isaac clearly addressed him (tap,
                // wake word, or a multi-word phrase) — always-hear
                // background noise gets a caption, not a voice.
                val addressed = wasTap || anyWake ||
                    verdict.heard.split(" ").size >= 2
                if (addressed) {
                    pendingCorrectionHeard =
                        verdict.heard.ifBlank { heard }
                    pendingCorrectionAt =
                        SystemClock.elapsedRealtime()
                    say("I heard \"${verdict.heard}\", Isaac, but I " +
                        "did not understand. What did you mean? " +
                        "Say the correct phrase and I will learn it.")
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
