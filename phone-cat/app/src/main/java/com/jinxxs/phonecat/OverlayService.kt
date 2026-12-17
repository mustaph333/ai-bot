package com.jinxxs.phonecat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

/**
 * Floating blue cat overlay.
 * Drag to move, tap to open/close chat. Poses: idle/wave/happy/think/sleep/angry.
 * Voice out: Android TTS, English, lower pitch. Voice in: SpeechRecognizer.
 * Wake word "xs": mic button always; always-listen only if Isaac turned it on
 * (it costs battery, the settings screen says so).
 */
class OverlayService : Service(), TextToSpeech.OnInitListener {

    private lateinit var wm: WindowManager
    private lateinit var catView: ImageView
    private lateinit var catParams: WindowManager.LayoutParams
    private var panel: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var replyText: TextView? = null
    private var input: EditText? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var listeningForCommand = false
    private var destroyed = false
    private val handler = Handler(Looper.getMainLooper())

    private val sleepRunnable = Runnable { setPose(R.drawable.pose_sleep) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(1, buildNotification())
        tts = TextToSpeech(this, this)
        showCat()
        greet()
        if (Prefs.wakeAlways(this)) handler.postDelayed({ startWakeListen() }, 4000)
        armSleep()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        try { wm.removeView(catView) } catch (_: Exception) {}
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        recognizer?.destroy()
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
            .setContentText("Tap the blue cat to chat. Open the app to stop him.")
            .setSmallIcon(R.drawable.pose_idle)
            .setContentIntent(open)
            .build()
    }

    // ---------- floating cat ----------
    private fun showCat() {
        catView = ImageView(this).apply {
            setImageResource(R.drawable.pose_wave)
            adjustViewBounds = true
        }
        catParams = WindowManager.LayoutParams(
            240, 240,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40; y = 300
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        catView.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = catParams.x; startY = catParams.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt(); val dy = (e.rawY - downY).toInt()
                    if (abs(dx) + abs(dy) > 18) moved = true
                    catParams.x = startX + dx; catParams.y = startY + dy
                    wm.updateViewLayout(catView, catParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel()
                    armSleep()
                    true
                }
                else -> false
            }
        }
        wm.addView(catView, catParams)
    }

    private fun setPose(resId: Int) {
        if (::catView.isInitialized) catView.setImageResource(resId)
    }

    private fun armSleep() {
        handler.removeCallbacks(sleepRunnable)
        handler.postDelayed(sleepRunnable, 5 * 60 * 1000L) // sleep pose after 5 min idle
    }

    // ---------- chat panel ----------
    private fun togglePanel() {
        if (panel == null) openPanel() else closePanel()
    }

    private fun openPanel() {
        setPose(R.drawable.pose_happy)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 28, 36, 28)
            setBackgroundColor(Color.argb(235, 10, 16, 40))
        }
        replyText = TextView(this).apply {
            text = "Yes, Isaac?"
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        layout.addView(replyText)

        input = EditText(this).apply {
            hint = "Talk to xs…  (open WhatsApp / call … / search …)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        layout.addView(input)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(smallButton("Send") {
            val text = input?.text?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) { input?.setText(""); handleUserText(text) }
        })
        row1.addView(smallButton("🎤 xs") { startCommandListen() })
        row1.addView(smallButton("Close") { closePanel() })
        layout.addView(row1)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(smallButton("Watch anime") { openAnime() })
        row2.addView(smallButton("ARC Raiders") { openArcRaiders() })
        row2.addView(smallButton("My notes") {
            val n = Prefs.notes(this)
            say(if (n.isBlank()) "No notes yet. Say: remember, then the thing." else n)
        })
        layout.addView(row2)

        panelParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM
            y = 60
        }
        panel = layout
        wm.addView(layout, panelParams)
    }

    private fun closePanel() {
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null; replyText = null; input = null
        setPose(R.drawable.pose_idle)
    }

    private fun smallButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }

    // ---------- greeting + actions ----------
    private fun greet() {
        val msg = "Welcome back, Isaac. How is your day? Want to watch anime, or play ARC Raiders?"
        handler.postDelayed({
            setPose(R.drawable.pose_wave)
            if (panel == null) openPanel()
            say(msg)
            handler.postDelayed({ setPose(R.drawable.pose_idle) }, 6000)
        }, 800)
    }

    private fun openAnime() {
        say("Opening animenana for you, Isaac.")
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=animenana")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private fun openArcRaiders() {
        say("ARC Raiders is a PC game, Isaac — it lives on your computer, not the phone. " +
            "Opening its Steam page so you can check news and updates.")
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://store.steampowered.com/app/1808500/ARC_Raiders/")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    // ---------- chat ----------
    private fun handleUserText(raw: String) {
        armSleep()
        val text = raw.trim()
        val lower = text.lowercase(Locale.US)

        if (lower.startsWith("remember:") || lower.startsWith("remember ")) {
            val note = text.substringAfter("remember").trimStart(':', ' ')
            if (note.isNotEmpty()) {
                Prefs.addNote(this, note)
                setPose(R.drawable.pose_happy)
                say("Saved. I will remember: $note")
                return
            }
        }
        if ("anime" in lower && ("watch" in lower || "open" in lower)) { openAnime(); return }
        if ("arc raiders" in lower) { openArcRaiders(); return }

        // Voice/text commands: open <app> / call <name> / search <query>.
        // These work voice-only: wake word "xs" or the mic button, no typing.
        val openMatch = Regex("^(open|launch|start|run)\\s+(.+)$").find(lower)
        if (openMatch != null) {
            val appName = openMatch.groupValues[2]
            val opened = AppCommands.openApp(this, appName)
            if (opened != null) {
                setPose(R.drawable.pose_happy)
                say("Opening $opened.")
                closePanel() // get out of the app's way
            } else {
                setPose(R.drawable.pose_angry)
                say("I could not find ${AppCommands.normalizeAppName(appName)} installed, Isaac. " +
                    "Say the app name exactly as it shows on your home screen.")
                handler.postDelayed({ setPose(R.drawable.pose_idle) }, 4000)
            }
            return
        }
        val callMatch = Regex("^call\\s+(.+)$").find(lower)
        if (callMatch != null) {
            setPose(R.drawable.pose_happy)
            say(AppCommands.openDialer(this, text.substring(5).trim()))
            closePanel()
            return
        }
        val searchMatch = Regex("^(search|google)\\s+(.+)$").find(lower)
        if (searchMatch != null) {
            setPose(R.drawable.pose_happy)
            say(AppCommands.webSearch(this, text.substring(searchMatch.groupValues[1].length).trim()))
            closePanel()
            return
        }
        if (lower == "sleep" || lower == "go to sleep") {
            setPose(R.drawable.pose_sleep); say("Okay. Wake me with a tap."); return
        }

        setPose(R.drawable.pose_think)
        replyText?.text = "…"
        val key = Prefs.geminiKey(this)
        val notes = Prefs.notes(this)
        Thread {
            val answer = GeminiClient.ask(key, text, notes)
            handler.post {
                if (destroyed) return@post
                setPose(R.drawable.pose_happy)
                say(answer)
                handler.postDelayed({ setPose(R.drawable.pose_idle) }, 8000)
            }
        }.start()
    }

    private fun say(text: String) {
        replyText?.text = text
        val engine = tts
        if (ttsReady && engine != null) {
            // Re-apply each time so a voice picked in settings is used
            // immediately, then speak cleaned, sentence by sentence.
            VoiceHelper.apply(engine, Prefs.voiceName(this))
            VoiceHelper.speak(engine, text)
        }
    }

    // ---------- TTS ----------
    override fun onInit(status: Int) {
        val engine = tts
        if (status == TextToSpeech.SUCCESS && engine != null) {
            // Best English voice on the phone (or Isaac's saved pick),
            // deep and calm: pitch 0.85, rate 0.95.
            VoiceHelper.apply(engine, Prefs.voiceName(this))
            ttsReady = true
        }
    }

    // ---------- voice in / wake word ----------
    private fun ensureRecognizer(): SpeechRecognizer? {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return null
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer?.setRecognitionListener(listener)
        }
        return recognizer
    }

    private fun listenIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }

    /** Mic button: listen for one command. */
    private fun startCommandListen() {
        listeningForCommand = true
        setPose(R.drawable.pose_think)
        replyText?.text = "Listening… say it, Isaac."
        try {
            ensureRecognizer()?.startListening(listenIntent())
                ?: say("Voice recognition is not available on this phone.")
        } catch (_: Exception) {
            say("Mic is busy. Try again.")
        }
    }

    /** Always-listen loop for the wake word "xs" (opt-in, costs battery). */
    private fun startWakeListen() {
        if (destroyed || !Prefs.wakeAlways(this) || listeningForCommand) return
        try {
            ensureRecognizer()?.startListening(listenIntent())
        } catch (_: Exception) {
            handler.postDelayed({ startWakeListen() }, 3000)
        }
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val heard = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            onHeard(heard)
        }
        override fun onError(error: Int) {
            if (listeningForCommand) {
                listeningForCommand = false
                setPose(R.drawable.pose_idle)
                replyText?.text = "I did not catch that. Tap 🎤 and try again."
            }
            if (Prefs.wakeAlways(this@OverlayService) && !destroyed) {
                handler.postDelayed({ startWakeListen() }, 1500)
            }
        }
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun onHeard(heard: String) {
        if (heard.isEmpty()) { listener.onError(0); return }
        val lower = heard.lowercase(Locale.US)
        val wakeWords = listOf("xs", "ex es", "excess", "ex s")
        val startsWithWake = wakeWords.any { lower == it || lower.startsWith("$it ") }

        if (listeningForCommand) {
            listeningForCommand = false
            val command = if (startsWithWake) {
                wakeWords.firstOrNull { lower.startsWith(it) }
                    ?.let { heard.substring(it.length).trim() } ?: heard
            } else heard
            if (command.isEmpty()) {
                setPose(R.drawable.pose_happy)
                say("Yes, Isaac?")
                startCommandListen()
            } else {
                if (panel == null) openPanel()
                handleUserText(command)
            }
        } else {
            // Wake-word mode: only react to "xs …"
            if (startsWithWake) {
                val command = wakeWords.firstOrNull { lower.startsWith(it) }
                    ?.let { heard.substring(it.length).trim() } ?: ""
                if (panel == null) openPanel()
                if (command.isEmpty()) {
                    setPose(R.drawable.pose_happy)
                    say("Yes, Isaac?")
                    startCommandListen()
                    return
                } else {
                    handleUserText(command)
                }
            }
            if (Prefs.wakeAlways(this) && !destroyed) {
                handler.postDelayed({ startWakeListen() }, 1200)
            }
        }
    }
}
