package com.jinxxs.phonecat

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.util.Calendar

/** Bro start-session screen + settings: session consent and
 *  controls first, then key, name/favourites, permissions,
 *  hearing, memory, voice and overlay start/stop. */
class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var voices: List<Voice> = emptyList()
    private var voiceSpinner: Spinner? = null
    private var voiceTouched = false
    private var wakeStatus: TextView? = null
    private var wakeModelStatus: TextView? = null
    private var wakeDownloadButton: Button? = null
    private var controlStatus: TextView? = null
    private var memoryStatus: TextView? = null
    private var sessionStatus: TextView? = null
    private var sessionConsentBox: CheckBox? = null
    private var updateStatus: TextView? = null
    private var updateButton: Button? = null
    private var pendingUpdateApk: java.io.File? = null
    private var awaitingInstallPermission = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var edgeTts: EdgeTts
    private var homeView: View? = null
    private var settingsScroll: ScrollView? = null
    private var homeBar: BroListeningBarView? = null
    private var onItCard: View? = null
    private var onItDetail: TextView? = null
    private var onItButton: TextView? = null
    private var homeStatus: TextView? = null
    private var homeMainButton: TextView? = null
    private var homeStopButton: TextView? = null
    // One-Allow start flow: Start -> Allow dialog (consent)
    // -> overlay Allow -> mic Allow -> session starts.
    // pendingStart survives the trip to system settings.
    private var pendingStart = false
    private var pendingResume = false
    private var pendingHomeCommand: String? = null
    private var consentDialogShowing = false
    private var awaitingOverlayReturn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        edgeTts = EdgeTts(this, Handler(Looper.getMainLooper()))

        // Settings live on their own clean light screen,
        // behind the gear on the home screen.
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(16f), dp(20f), dp(28f))
            setBackgroundColor(Color.rgb(244, 248, 254))
        }
        root.addView(button("←  Back to Bro") {
            showSettings(false)
        })
        root.addView(label("Settings", 26f, Color.WHITE))
        root.addView(label(
            "Bro — your voice assistant", 15f, Color.GRAY))
        val versionText = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (_: Exception) {
            "?"
        }
        root.addView(label(
            "Version $versionText. Installing a newer version " +
                "over this one keeps your key, name, memory " +
                "and settings.",
            13f, Color.rgb(255, 214, 140)
        ))
        // ---- In-app update (one tap, never silent) ----
        root.addView(label("Update Bro", 16f, Color.WHITE))
        root.addView(label(
            "One tap checks GitHub for a newer Bro, downloads " +
                "the APK and opens Android's installer. Android " +
                "always asks you to confirm — Bro never installs " +
                "silently, and may first ask you to allow Bro to " +
                "install unknown apps. Installing over this " +
                "version keeps your key, name, memory and " +
                "settings. Never uninstall first: uninstalling " +
                "deletes them. If Bro says the download is " +
                "not published yet, no GitHub Release exists " +
                "for that build — install it manually from " +
                "GitHub Actions → Artifacts, over this Bro.",
            13f, Color.rgb(190, 215, 255)))
        val updateStatusView = label(
            "Installed version $versionText. Tap Update to check.",
            13f, Color.rgb(255, 214, 140))
        updateStatus = updateStatusView
        root.addView(updateStatusView)
        val updateBtn = button("Update") { runUpdate() }
        updateButton = updateBtn
        root.addView(updateBtn)
        root.addView(button("Bro keeps stopping (battery)") {
            // Claude BroUi settings: plain battery help.
            try {
                startActivity(Intent(
                    Settings
                        .ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                toast("Find Bro and choose Don't optimize, " +
                    "so Samsung does not stop him.")
            } catch (_: Exception) {
                toast("Open Settings → Apps → Bro → " +
                    "Battery → Unrestricted.")
            }
        })
        root.addView(label(
            "Floating orb: tap to pause, double-tap to " +
                "stop, hold for settings, drag to move. " +
                "Bro listens only after you tap Start.",
            13f, Color.rgb(190, 215, 255)))
        val crashText = CrashLog.lastCrash(this)
        root.addView(label(
            if (crashText != null)
                "Last crash/error: $crashText"
            else "Last crash/error: none logged.",
            13f, Color.rgb(255, 160, 160)
        ))
        root.addView(label(
            "Hi, I am Bro. Start a session and I will listen " +
                "and ask: What would you like to do? Then say " +
                "\"go home\", \"open WhatsApp\", \"scroll " +
                "down\", \"select the first result\", " +
                "\"camera\", \"messages\", \"calculator\" " +
                "or \"browser\". You can cut in while Bro " +
                "speaks — \"Bro, open WhatsApp\" stops his " +
                "voice and opens it; \"continue\" resumes a " +
                "cut answer. \"Stop talking\" interrupts " +
                "only; \"stop\" ends the session. Pause " +
                "suspends it.",
            15f, Color.rgb(190, 215, 255)
        ))

        // ---- Start session screen (Skydive-style) ----
        root.addView(label("Start session", 22f, Color.WHITE))
        val sessionStatusView = label(
            "", 15f, Color.rgb(190, 215, 255))
        sessionStatus = sessionStatusView
        root.addView(sessionStatusView)
        root.addView(label(
            "Privacy, clearly:\n" +
                "● Mic ON only while a session is active. " +
                "Paused = mic paused. Stopped/off = mic off.\n" +
                "● Screen ON only while a session is active " +
                "and phone control is enabled. Bro reads or " +
                "acts on the screen only for your commands " +
                "or an agent task you asked for.\n" +
                "● Read screen stays on this phone. Agent " +
                "tasks may send masked screen labels (never " +
                "passwords) to Gemini with your key. Questions " +
                "you ask are sent to Gemini with your key.\n" +
                "● Password fields are never read or typed " +
                "into. Send/delete/pay/post/install always " +
                "ask your yes first.\n" +
                "● Screen off or low battery auto-pauses. " +
                "Say \"stop\" or tap Stop to end the session.",
            13f, Color.rgb(190, 215, 255)))
        val consentBox = CheckBox(this).apply {
            text = "Session consent allowed (mic + screen " +
                "while a session is active). Untick to revoke."
            setTextColor(Color.rgb(13, 35, 80))
            isChecked = Prefs.sessionConsent(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setSessionConsent(this@MainActivity, checked)
                refreshSessionStatus()
            }
        }
        sessionConsentBox = consentBox
        root.addView(consentBox)
        root.addView(button("Start session") {
            ensureAllowThenStart(resume = false)
        })
        root.addView(button("Pause session") {
            if (!OverlayService.isRunning) {
                toast("No session is running.")
            } else {
                startForegroundService(
                    Intent(this, OverlayService::class.java)
                        .setAction(
                            OverlayService.ACTION_PAUSE_SESSION))
                toast("Session paused — mic and screen paused.")
                mainHandler.postDelayed(
                    { refreshSessionStatus() }, 400)
            }
        })
        root.addView(button("Resume session") {
            ensureAllowThenStart(resume = true)
        })
        root.addView(button("Stop session") {
            if (!OverlayService.isRunning) {
                toast("Session already off — mic off, screen off.")
            } else {
                startForegroundService(
                    Intent(this, OverlayService::class.java)
                        .setAction(
                            OverlayService.ACTION_STOP_SESSION))
                toast("Session ended — mic off, screen off.")
                mainHandler.postDelayed(
                    { refreshSessionStatus() }, 400)
            }
        })
        refreshSessionStatus()

        root.addView(label("1) Your free Gemini key (stays on this phone only)", 16f, Color.WHITE))
        val keyInput = EditText(this).apply {
            hint = "Paste key from aistudio.google.com/apikey"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(Prefs.geminiKey(this@MainActivity))
            setTextColor(Color.rgb(13, 35, 80))
            setHintTextColor(Color.GRAY)
        }
        root.addView(keyInput)
        root.addView(button("Save key") {
            Prefs.setGeminiKey(this, keyInput.text.toString())
            toast("Key saved on this phone only.")
        })
        root.addView(button("Get free key (opens Google AI Studio)") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
        })

        root.addView(label("2) Permissions", 16f, Color.WHITE))
        root.addView(button("Allow Bro overlay (draw over apps)") {
            if (Settings.canDrawOverlays(this)) toast("Already allowed.")
            else startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        })
        root.addView(button("Allow microphone (voice)") {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                toast("Microphone already allowed.")
            else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 10)
        })
        if (Build.VERSION.SDK_INT >= 33) {
            root.addView(button("Allow notifications (keeps Bro alive)") {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 11)
            })
        }

        root.addView(label("About you — name and favourite apps", 16f, Color.WHITE))
        root.addView(label(
            "Bro asks these once at first run. Change them " +
                "here anytime. Favourite apps: one per line " +
                "or comma-separated, exactly as they show " +
                "on your home screen.",
            13f, Color.rgb(190, 215, 255)))
        val userNameInput = EditText(this).apply {
            hint = "Your name (Bro uses it when talking to you)"
            setText(Prefs.userName(this@MainActivity))
            setTextColor(Color.rgb(13, 35, 80))
            setHintTextColor(Color.GRAY)
        }
        root.addView(userNameInput)
        val favouriteInput = EditText(this).apply {
            hint = "Favourite apps, e.g. WhatsApp, YouTube, Gmail"
            setText(Prefs.favouriteApps(this@MainActivity)
                .joinToString(", "))
            setTextColor(Color.rgb(13, 35, 80))
            setHintTextColor(Color.GRAY)
        }
        root.addView(favouriteInput)
        val installedAppsView = label("", 13f, Color.GRAY)
        root.addView(installedAppsView)
        root.addView(button("Show my installed apps") {
            val apps = CoreCommands.launcherApps(this)
            installedAppsView.text = if (apps.isEmpty()) {
                "No launcher apps found."
            } else {
                "Installed apps (${apps.size}): " +
                    apps.take(60).joinToString(", ") +
                    if (apps.size > 60) " …" else ""
            }
        })
        root.addView(button("Save name and favourite apps") {
            Prefs.setUserName(
                this, userNameInput.text.toString())
            val favourites = CoreCommands.matchFavourites(
                favouriteInput.text.toString(),
                CoreCommands.launcherApps(this))
            Prefs.setFavouriteApps(this, favourites)
            favouriteInput.setText(favourites.joinToString(", "))
            toast("Saved. Bro will use your name and " +
                "favourite apps.")
        })
        root.addView(button("Replay introduction") {
            Prefs.setIntroDone(this, false)
            if (!Settings.canDrawOverlays(this)) {
                toast("Introduction will play next time Bro " +
                    "starts. Allow floating first (step 2).")
            } else {
                startForegroundService(
                    Intent(this, OverlayService::class.java)
                        .setAction(OverlayService.ACTION_INTRO))
                toast("Bro will introduce himself and ask " +
                    "your name and favourite apps.")
                moveTaskToBack(true)
            }
        })

        root.addView(label("Phone control — tap, type, scroll for you", 16f, Color.WHITE))
        root.addView(label(
            "Turn this on once and Bro can work inside apps by " +
            "voice: \"tap Chats\", \"type hello\", \"scroll down\", " +
            "\"back\", \"read screen\", \"send WhatsApp to a friend " +
            "saying hello\". Screen actions run only inside " +
            "an active session. He always asks your yes before " +
            "sending, deleting, paying or posting, and never " +
            "reads or types passwords. \"Read screen\" stays " +
            "on this phone and is never sent anywhere.",
            13f, Color.rgb(190, 215, 255)
        ))
        val controlStatusView = label("", 13f, Color.rgb(190, 215, 255))
        controlStatus = controlStatusView
        root.addView(controlStatusView)
        root.addView(button("Turn on phone control") {
            if (XsAccessibilityService.isEnabled(this)) {
                toast("Phone control already on. Say: tap, type, scroll, read screen.")
            } else {
                toast("Find \"Bro phone control\", tap it, switch on, tap Allow.")
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: Exception) {
                    toast("Open Settings, search accessibility, find Bro phone control.")
                }
            }
        })
        root.addView(label(
            "Steps: tap the button → find \"Bro phone control\" in " +
            "the list (under Installed apps/services) → tap it → " +
            "switch on → Allow. Then come back here; the status " +
            "above should say ON.",
            13f, Color.GRAY
        ))

        root.addView(label("How Bro listens", 16f, Color.WHITE))
        root.addView(label(
            "Session first: Bro does not listen while the " +
                "session is off or paused, whatever is picked " +
                "below. Inside an active session he listens " +
                "continuously for plain commands — no wake " +
                "word needed — and asks \"What would you " +
                "like to do?\" Pause suspends mic + screen; " +
                "Stop ends the session. The options below are " +
                "kept for hearing behaviour/diagnostics and " +
                "never start a session by themselves.",
            13f, Color.rgb(190, 215, 255)))
        val modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val modeOptions = listOf(
            Prefs.ListenMode.BIXBY_WAKE to
                "Wake word \"Bro\" (default) — offline " +
                "keyword spotting, screen on or off (toggle " +
                "below). Say \"Bro\", hear the chime, say the " +
                "command. Pauses: tap him, say \"sleep\", while " +
                "he speaks, battery 10% or less screen-on / 20% " +
                "or less screen-off unplugged. Less battery " +
                "than Always hear.",
            Prefs.ListenMode.ALWAYS_HEAR to
                "Always hear — just talk, no wake word. " +
                "He listens the whole time your screen is on (rings " +
                "pulse, 5-second watchdog restarts him if a listen " +
                "ever dies; no idle stop). Only stops: screen off, " +
                "tap him to pause (tap again to resume), say " +
                "\"sleep\" for 5 minutes, while he is speaking, or " +
                "battery 10% or less unplugged. Mic beep muted. " +
                "Most battery + he may answer TV/people.",
            Prefs.ListenMode.WAKE_X to
                "Wake word \"Bro\" (recognizer) — Bro listens " +
                "while the screen is on, but only phrases " +
                "starting with Bro count. Same stops as " +
                "above, beep muted.",
            Prefs.ListenMode.TAP_ONLY to
                "Tap only (zero idle battery, mic opens only on tap)"
        )
        val currentMode = Prefs.listenMode(this)
        for ((mode, text) in modeOptions) {
            modeGroup.addView(RadioButton(this).apply {
                this.text = text
                setTextColor(Color.rgb(90, 110, 140))
                isChecked = mode == currentMode
                setOnClickListener {
                    Prefs.setListenMode(this@MainActivity, mode)
                    sendBroadcast(
                        Intent(OverlayService.ACTION_WAKE_CHANGED).setPackage(packageName)
                    )
                    toast(
                        when (mode) {
                            Prefs.ListenMode.BIXBY_WAKE ->
                                if (BroWake.isInstalled(this@MainActivity))
                                    "Wake word on. Say \"Bro\"."
                                else "Wake word on — Bro works NOW, " +
                                    "no download needed."
                            Prefs.ListenMode.ALWAYS_HEAR ->
                                "Always hear on — just talk to him."
                            Prefs.ListenMode.WAKE_X ->
                                "Wake word on. Say \"Bro, open WhatsApp\"."
                            else -> "Tap-only. Tap him to talk."
                        }
                    )
                    refreshWakeStatus()
                }
            })
        }
        root.addView(modeGroup)
        val wakeStatusView = label("", 13f, Color.rgb(190, 215, 255))
        wakeStatus = wakeStatusView
        root.addView(wakeStatusView)
        root.addView(button("Test hearing (active session)") {
            if (!Settings.canDrawOverlays(this)) {
                toast("Allow floating first (step 2), then test.")
            } else if (OverlayService.sessionState !=
                BroSessionState.ACTIVE
            ) {
                toast("Start a session first — mic stays off " +
                    "outside a session.")
            } else {
                startForegroundService(
                    Intent(this, OverlayService::class.java)
                        .setAction(OverlayService.ACTION_TEST_HEARING)
                )
                toast("Say: open WhatsApp")
                moveTaskToBack(true)
            }
        })

        val wakeModelView = label("", 13f, Color.rgb(190, 215, 255))
        wakeModelStatus = wakeModelView
        root.addView(wakeModelView)
        val downloadBtn = button(
            "Download Bro wake model (~41 MB, Wi-Fi)") {
            downloadWakeModel()
        }
        wakeDownloadButton = downloadBtn
        root.addView(downloadBtn)
        root.addView(button("Delete wake model (free the space)") {
            BroWake.deleteModel(this)
            sendBroadcast(
                Intent(OverlayService.ACTION_WAKE_CHANGED)
                    .setPackage(packageName))
            toast("Wake model deleted. Bro still works " +
                "screen-on, no download needed.")
            refreshWakeStatus()
        })
        root.addView(CheckBox(this).apply {
            text = "Hear \"Bro\" with screen off (" +
                "more battery, pauses at 20% unplugged)"
            setTextColor(Color.rgb(90, 110, 140))
            isChecked = Prefs.wakeScreenOff(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                Prefs.setWakeScreenOff(this@MainActivity, on)
                sendBroadcast(
                    Intent(OverlayService.ACTION_WAKE_CHANGED)
                        .setPackage(packageName))
                toast(if (on) "Screen-off Bro wake on."
                    else "Screen-off wake off — screen on only.")
                refreshWakeStatus()
            }
        })
        root.addView(label("Wake sensitivity", 14f, Color.WHITE))
        val sensGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
        }
        listOf(
            0 to "Low — fewer false wakes (TV/people), " +
                "say Bro clear and close",
            1 to "Normal (default)",
            2 to "High — catches quiet/far Bro, " +
                "more false wakes"
        ).forEach { (level, text) ->
            sensGroup.addView(RadioButton(this).apply {
                this.text = text
                setTextColor(Color.rgb(90, 110, 140))
                isChecked = Prefs.wakeSensitivity(this@MainActivity) == level
                setOnClickListener {
                    Prefs.setWakeSensitivity(this@MainActivity, level)
                    sendBroadcast(
                        Intent(OverlayService.ACTION_WAKE_CHANGED)
                            .setPackage(packageName))
                    toast("Wake sensitivity saved.")
                }
            })
        }
        root.addView(sensGroup)

        root.addView(label("Learning — Bro remembers you", 16f, Color.WHITE))
        root.addView(label(
            "After each chat he saves durable facts, preferences, " +
            "routines and corrections on this phone only, and uses " +
            "them in answers. He also learns command aliases when " +
            "you correct him (\"no, open X\") and your favourite " +
            "apps from use. Secrets are NEVER stored — " +
            "passwords, keys, cards and codes are refused. " +
            "Say \"what do you remember\" or \"forget that\" anytime.",
            13f, Color.rgb(190, 215, 255)
        ))
        root.addView(CheckBox(this).apply {
            text = "Learning on — remember facts about me"
            setTextColor(Color.rgb(90, 110, 140))
            isChecked = Prefs.learningOn(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setLearningOn(this@MainActivity, checked)
                toast(
                    if (checked) "Learning on. He remembers what matters."
                    else "Learning off. Nothing new will be saved."
                )
            }
        })
        val memoryStatusView = label("", 13f, Color.rgb(190, 215, 255))
        memoryStatus = memoryStatusView
        root.addView(memoryStatusView)
        root.addView(button("View learned memory") {
            val entries = LearnedMemory.entries(this)
            memoryStatusView.text = if (entries.isEmpty()) {
                "Nothing learned yet. Talk to him — he learns as you go."
            } else {
                entries.takeLast(30).joinToString("\n") {
                    "• (${it.type}) ${it.text}"
                } + if (entries.size > 30)
                    "\n…plus ${entries.size - 30} older." else ""
            }
        })
        root.addView(button("Clear learned memory") {
            android.app.AlertDialog.Builder(this)
                .setTitle("Clear learned memory?")
                .setMessage(
                    "Deletes everything Bro learned about you " +
                        "(facts, preferences, routines, aliases) " +
                        "and your remember-notes."
                )
                .setPositiveButton("Clear") { _, _ ->
                    LearnedMemory.clearAll(this)
                    Prefs.clearNotes(this)
                    refreshMemoryStatus()
                    toast("Memory cleared. Fresh start.")
                }
                .setNegativeButton("Keep", null)
                .show()
        })
        root.addView(label(
            "Bro abilities, no key needed: \"Bro, open " +
            "WhatsApp\", \"close Instagram\", \"email my boss " +
            "that I am sick tomorrow\" (draft only, never " +
            "sent), \"move my meeting to Friday 11am\", " +
            "\"search YouTube for …\", \"start dictation\", " +
            "\"edit this text\", \"what time is it\", " +
            "\"weather\", \"battery\", \"timer 5 minutes\", " +
            "\"remind me in 10 minutes to …\", \"set an alarm " +
            "for 7 am\", \"what is 12 times 8\". Inside a " +
            "session: \"go home\", \"scroll down\", " +
            "\"select the first result\", \"camera\", " +
            "\"messages\", \"calculator\", \"browser\", " +
            "\"pause session\", \"stop\" ends the session.",
            13f, Color.GRAY
        ))
        if (Build.VERSION.SDK_INT >= 31) {
            root.addView(button("Allow exact timers/reminders") {
                if (Reminders.exactAlarmsAllowed(this)) {
                    toast("Exact timers/reminders already allowed.")
                } else {
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (_: Exception) {
                        toast("Open Settings → Apps → Bro → Alarms and reminders.")
                    }
                }
            })
        }

        root.addView(label("Free talk — talk like a human", 16f, Color.WHITE))
        root.addView(label(
            "Free talk is short and alive: same Bro persona " +
            "every turn, 1-2 sentences, a follow-up question " +
            "about half the time, light humour and opinions — " +
            "not robotic " +
            "lists. Commands (open, tap, timer…) always stay short " +
            "confirmations. Say \"let's talk\" or \"free talk\" " +
            "for chat focus (he keeps the topic alive); say " +
            "\"command mode\" to go back. Clear commands still " +
            "work inside free talk. If an answer takes a while he " +
            "says a short \"hmm…\" first, then speaks sentence " +
            "by sentence.",
            13f, Color.rgb(190, 215, 255)
        ))
        val replyGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val replyOptions = listOf(
            Prefs.ReplyStyle.HUMAN to
                "Human (default) — conversation; free talk " +
                "stays 1-2 sentences, warm and natural.",
            Prefs.ReplyStyle.SHORT to
                "Short — quick 1-3 sentence answers, verdict first."
        )
        val currentReply = Prefs.replyStyle(this)
        for ((style, text) in replyOptions) {
            replyGroup.addView(RadioButton(this).apply {
                this.text = text
                setTextColor(Color.rgb(90, 110, 140))
                isChecked = style == currentReply
                setOnClickListener {
                    Prefs.setReplyStyle(this@MainActivity, style)
                    toast(
                        if (style == Prefs.ReplyStyle.HUMAN)
                            "Human replies on — just talk to him."
                        else "Short replies on."
                    )
                }
            })
        }
        root.addView(replyGroup)

        root.addView(label(
            "Hearing — your accent + language", 16f, Color.WHITE))
        root.addView(label(
            "Bro learns YOUR accent: every correction " +
            "(\"did you mean…? yes\", \"no, open X\", " +
            "\"no I said X\") and every fuzzy command that " +
            "works is saved on this phone as heard → meant, " +
            "stronger each repeat. Say \"train my accent\" " +
            "and repeat 10 commands after him; \"accent " +
            "progress\" reports phrases learned + training " +
            "score. Secrets are never stored. Caption always " +
            "shows Heard → understood.",
            13f, Color.rgb(190, 215, 255)
        ))
        val accentStatusView = label("", 13f, Color.rgb(190, 215, 255))
        fun refreshAccentStatus() {
            val (count, sessions, best, last) =
                Comprehension.accentStats(this@MainActivity)
            accentStatusView.text =
                "Accent memory: $count learned phrases · " +
                "training sessions $sessions · best $best% · " +
                "last $last% · listening: " +
                Prefs.listenLanguage(this@MainActivity).label
        }
        refreshAccentStatus()
        root.addView(accentStatusView)
        root.addView(button("View accent memory") {
            val entries = Comprehension.accentEntries(this)
            accentStatusView.text = if (entries.isEmpty()) {
                "No accent phrases yet. Say: train my accent."
            } else {
                entries.take(30).joinToString("\n") {
                    "• \"${it.first}\" → \"${it.second}\" (x${it.third})"
                } + if (entries.size > 30)
                    "\n…plus ${entries.size - 30} more." else ""
            }
        })
        root.addView(button("Clear accent memory") {
            android.app.AlertDialog.Builder(this)
                .setTitle("Clear accent memory?")
                .setMessage(
                    "Deletes every heard → meant phrase Bro " +
                        "learned from your accent. Training " +
                        "scores stay. He will re-learn as you talk."
                )
                .setPositiveButton("Clear") { _, _ ->
                    Comprehension.clearAccentMemory(this)
                    refreshAccentStatus()
                    toast("Accent memory cleared.")
                }
                .setNegativeButton("Keep", null)
                .show()
        })
        root.addView(label(
            "Listening language — or say \"listen in " +
            "arabic / french / english\". Auto starts English " +
            "(US); the wake word stays pinned to English so " +
            "\"Bro\" is never missed. Silence never rotates it.",
            13f, Color.GRAY
        ))
        val langGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
        }
        val currentLang = Prefs.listenLanguage(this)
        for (lang in Prefs.ListenLanguage.values()) {
            langGroup.addView(RadioButton(this).apply {
                text = lang.label
                setTextColor(Color.rgb(90, 110, 140))
                isChecked = lang == currentLang
                setOnClickListener {
                    Prefs.setListenLanguage(this@MainActivity, lang)
                    refreshAccentStatus()
                    toast("Listening: ${lang.label} (next listen).")
                }
            })
        }
        root.addView(langGroup)
        root.addView(label(
            "Do anything — agent mode", 16f, Color.WHITE))
        root.addView(label(
            "Unknown commands are planned by Gemini into " +
            "steps (open app, tap, type, scroll, search…) " +
            "and executed one by one, each captioned. " +
            "Dangerous steps — send, delete, pay, post, " +
            "uninstall, allow — always ask your spoken yes. " +
            "\"Stop\" cancels anytime. Needs phone control " +
            "on + your Gemini key. Say \"what can you do\" " +
            "for the command list.",
            13f, Color.rgb(190, 215, 255)
        ))
        root.addView(CheckBox(this).apply {
            text = "Agent mode — plan and do unknown commands"
            setTextColor(Color.rgb(90, 110, 140))
            isChecked = Prefs.agentOn(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setAgentOn(this@MainActivity, checked)
                toast(if (checked) "Agent mode on."
                    else "Agent mode off.")
            }
        })

        root.addView(label(
            "Smart brain — reasoning budget", 16f, Color.WHITE))
        root.addView(label(
            "Hard questions (why/how, plans, compare, code, " +
            "maths, money) are detected automatically and get " +
            "deeper thinking. Balanced (default): " +
            "MEDIUM thinking, hard questions deeper + a critic " +
            "self-check pass before he speaks. Max smart: HIGH " +
            "thinking + critic on every hard question — " +
            "smartest, slowest, most free quota. Fast: LOW " +
            "thinking, quick answers, hard questions still " +
            "think deeper but no critic. Current-fact questions " +
            "(news, scores, weather, prices) open a live web " +
            "search first instead " +
            "of inventing a number. Caption shows his " +
            "confidence. Say \"good answer\" / \"bad answer\" / " +
            "\"wrong\" after an answer and he saves the lesson. " +
            "Voice: \"fast mode\" / \"balanced mode\" / " +
            "\"max smart mode\". All free — same Gemini key.",
            13f, Color.rgb(190, 215, 255)
        ))
        val budgetGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
        }
        val currentBudget = Prefs.reasoningBudget(this)
        for ((budget, text) in listOf(
            Prefs.ReasoningBudget.FAST to
                "Fast — quick answers, LOW thinking, " +
                "no self-check.",
            Prefs.ReasoningBudget.BALANCED to
                "Balanced (default) — MEDIUM thinking, " +
                "hard questions deeper + self-check.",
            Prefs.ReasoningBudget.MAX_SMART to
                "Max smart — HIGH thinking + self-check " +
                "on every hard question."
        )) {
            budgetGroup.addView(RadioButton(this).apply {
                this.text = text
                setTextColor(Color.rgb(90, 110, 140))
                isChecked = budget == currentBudget
                setOnClickListener {
                    Prefs.setReasoningBudget(
                        this@MainActivity, budget)
                    toast(when (budget) {
                        Prefs.ReasoningBudget.FAST ->
                            "Fast mode on."
                        Prefs.ReasoningBudget.BALANCED ->
                            "Balanced mode on."
                        Prefs.ReasoningBudget.MAX_SMART ->
                            "Max smart on — deepest thinking."
                    })
                }
            })
        }
        root.addView(budgetGroup)
        val smartStatusView = label("", 13f,
            Color.rgb(190, 215, 255))
        fun refreshSmartStatus() {
            smartStatusView.text =
                "Self-checks today: " +
                SmartBrain.selfChecksToday(this@MainActivity) +
                " / " +
                Prefs.smartSelfCheckDailyCap(this@MainActivity) +
                " · feedback lessons: " +
                SmartBrain.lessonCount(this@MainActivity)
        }
        refreshSmartStatus()
        root.addView(CheckBox(this).apply {
            text = "Self-check hard answers (critic pass, " +
                "one extra free-Gemini call each)"
            setTextColor(Color.rgb(90, 110, 140))
            isChecked = Prefs.smartSelfCheckOn(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setSmartSelfCheckOn(
                    this@MainActivity, checked)
                refreshSmartStatus()
                toast(if (checked) {
                    "Self-check on for hard questions."
                } else {
                    "Self-check off — draft answers spoken."
                })
            }
        })
        root.addView(label(
            "Quota guard — max self-checks per day:",
            13f, Color.GRAY))
        val capGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
        }
        val currentCap = Prefs.smartSelfCheckDailyCap(this)
        for (cap in listOf(5, 20, 50)) {
            capGroup.addView(RadioButton(this).apply {
                text = "$cap/day"
                setTextColor(Color.rgb(90, 110, 140))
                isChecked = cap == currentCap
                setOnClickListener {
                    Prefs.setSmartSelfCheckDailyCap(
                        this@MainActivity, cap)
                    refreshSmartStatus()
                    toast("Self-check cap: $cap per day.")
                }
            })
        }
        root.addView(capGroup)
        root.addView(smartStatusView)
        root.addView(button("Clear feedback lessons") {
            android.app.AlertDialog.Builder(this)
                .setTitle("Clear feedback lessons?")
                .setMessage(
                    "Deletes every good/bad-answer lesson Bro " +
                        "learned. Learned memory stays.")
                .setPositiveButton("Clear") { _, _ ->
                    SmartBrain.clearLessons(this)
                    refreshSmartStatus()
                    toast("Feedback lessons cleared.")
                }
                .setNegativeButton("Keep", null)
                .show()
        })

        root.addView(label("3) Bro voice", 16f, Color.WHITE))
        root.addView(label(
            "Bro voice is Edge Andrew only (free, no key, " +
            "no quota). Gemini cloud voice is removed. " +
            "Phone voice below is emergency only if Edge fails.",
            13f, Color.rgb(190, 215, 255)))
        root.addView(button("Test Edge Andrew voice") {
            toast("Asking Edge Andrew for Bro voice…")
            edgeTts.speak(
                voiceName = Prefs.edgeVoiceName(this),
                text = Prefs.userName(this).let { name ->
                    if (name.isBlank()) VoiceHelper.SAMPLE
                    else "Hi $name, I am Bro. How can I help?"
                },
                onStart = {},
                onDone = {},
                onFallback = { _, why ->
                    toast("Edge Andrew failed — $why. " +
                        "Phone voice is emergency only.")
                }
            )
        })

        root.addView(label("Phone voice (emergency only)", 15f, Color.WHITE))
        root.addView(label(
            "Network / high-quality voices sound much better than compact ones. " +
            "Pick one, tap Test, keep the one you like.",
            13f, Color.rgb(190, 215, 255)
        ))
        val spinner = Spinner(this)
        voiceSpinner = spinner
        spinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, listOf("Loading voices…")
        )
        spinner.setOnTouchListener { _, _ -> voiceTouched = true; false }
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?, view: View?, position: Int, id: Long
            ) {
                // Only save real user picks, not the automatic first selection.
                if (!voiceTouched) return
                val voice = voices.getOrNull(position) ?: return
                if (VoiceHelper.isNotInstalled(voice)) {
                    toast("That voice is not downloaded yet — see the tip below.")
                } else {
                    Prefs.setVoiceName(this@MainActivity, voice.name)
                    toast("Voice saved. Tap Test to hear him.")
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        root.addView(spinner)
        root.addView(button("Test phone voice") {
            val engine = tts
            val voice = voices.getOrNull(spinner.selectedItemPosition)
            when {
                !ttsReady || engine == null -> toast("Voice engine still loading — try again.")
                voice == null -> toast("No English voice found on this phone yet.")
                VoiceHelper.isNotInstalled(voice) ->
                    toast("That voice is not downloaded yet — see the tip below.")
                else -> {
                    VoiceHelper.apply(engine, voice.name)
                    VoiceHelper.speak(engine, VoiceHelper.SAMPLE)
                }
            }
        })
        root.addView(label(
            "Best voice tip: install/update Google Speech Services, then in phone " +
            "Settings → Text-to-speech output, choose Google and download the " +
            "English (US) voice data. Then come back here and pick it.",
            13f, Color.GRAY
        ))
        root.addView(button("Open text-to-speech settings") {
            try {
                startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        })

        root.addView(label("Bro — wake name, hearing, health", 16f, Color.WHITE))
        root.addView(label(
            "Wake word is \"Bro\": say \"Bro, open " +
            "WhatsApp\" — anything after Bro is the command. " +
            "Bare \"Bro\" gets \"Yes?\" then he listens. " +
            "\"Hey Bro\" and \"OK Bro\" work too.",
            13f, Color.rgb(190, 215, 255)))
        val nameInput = EditText(this).apply {
            hint = "Assistant name"
            setText(Prefs.assistantName(this@MainActivity))
            setTextColor(Color.rgb(13, 35, 80))
            setHintTextColor(Color.GRAY)
        }
        root.addView(nameInput)
        root.addView(button("Save assistant name") {
            Prefs.setAssistantName(this, nameInput.text.toString())
            toast("Name saved: ${Prefs.assistantName(this)}. " +
                "Say it, then the command.")
        })
        root.addView(CheckBox(this).apply {
            text = "Offline recognizer (only after downloading " +
                "offline English below)"
            setTextColor(Color.rgb(13, 35, 80))
            isChecked = Prefs.offlineRecognizer(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                Prefs.setOfflineRecognizer(this@MainActivity, on)
                toast(if (on) "Offline recognizer on. If he stops " +
                    "hearing, turn this off — the pack is missing."
                    else "Online recognizer (default, safest).")
            }
        })
        root.addView(label(
            "Offline hearing needs Google's offline English pack: " +
            "voice-input settings -> Offline speech recognition " +
            "-> English -> Download. Only then tick the box above.",
            13f, Color.rgb(190, 215, 255)))
        root.addView(button("Open voice-input settings (offline English)") {
            try {
                startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                } catch (_: Exception) {
                    toast("Open phone Settings -> General management " +
                        "-> Voice input.")
                }
            }
        })
        root.addView(CheckBox(this).apply {
            text = "Noise gate (ignore near-silent room/TV noise)"
            setTextColor(Color.rgb(13, 35, 80))
            isChecked = Prefs.noiseGate(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                Prefs.setNoiseGate(this@MainActivity, on)
            }
        })
        val healthView = label("", 13f, Color.rgb(190, 215, 255))
        fun refreshHealth() {
            val lastCheck = Prefs.lastUpdateCheckAt(this)
            healthView.text = "Health: voice Edge Andrew only" +
                " -> phone emergency" +
                "; last crash/error: " +
                (CrashLog.lastCrash(this) ?: "none") +
                "; update check: " +
                (if (lastCheck > 0)
                    java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm", java.util.Locale.US)
                        .format(java.util.Date(lastCheck))
                 else "never") + "."
        }
        refreshHealth()
        root.addView(healthView)
        root.addView(button("Share health log") {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, CrashLog.shareText(this@MainActivity))
            }
            try {
                startActivity(Intent.createChooser(send, "Share Bro health log"))
            } catch (_: Exception) {
                toast("No app to share with.")
            }
        })
        root.addView(button("About Bro") {
            toast("Bro core: apps, email drafts, calendar, " +
                "YouTube, dictation, edit, timers, questions. " +
                "Version " + versionText + ".")
        })

        root.addView(label("4) Bro overlay on / off", 16f, Color.WHITE))
        root.addView(button("Start Bro (floating orb)") {
            ensureAllowThenStart(resume = false)
        })
        root.addView(button("Stop Bro overlay completely") {
            stopService(Intent(this, OverlayService::class.java))
            toast("Bro overlay stopped. Session off.")
            mainHandler.postDelayed({ refreshSessionStatus() }, 400)
        })

        root.addView(label(
            "Notes Bro remembers: say \"remember ...\".\n" +
            "Bro never asks for passwords, cards or codes, and never touches password fields.",
            13f, Color.GRAY
        ))

        val settings = ScrollView(this).apply {
            addView(root)
            visibility = View.GONE
            setBackgroundColor(Color.rgb(244, 248, 254))
        }
        settingsScroll = settings
        val home = buildHome()
        homeView = home
        setContentView(FrameLayout(this).apply {
            addView(home, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT))
            addView(settings, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT))
        })
        tts = TextToSpeech(this, this)
        // Claude Updater: automatic check at most daily,
        // silent unless a newer Bro exists. Never downloads
        // or installs by itself — the user taps Update.
        if (BroUpdater.autoCheckDue(this)) {
            Thread {
                val r = BroUpdater.check(this)
                if (r is BroUpdater.CheckResult.Newer) {
                    mainHandler.post {
                        updateStatus?.text =
                            "New Bro ${r.info.versionName} " +
                                "is ready. Tap Update — " +
                                "your key and settings stay."
                        toast("New Bro ${r.info.versionName} " +
                            "ready — Settings → Update Bro.")
                    }
                }
            }.start()
        }
        if (intent?.getBooleanExtra(
                OverlayService.EXTRA_AUTO_START, false) == true
        ) {
            mainHandler.post { ensureAllowThenStart(false) }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra(
                OverlayService.EXTRA_AUTO_START, false) == true
        ) {
            ensureAllowThenStart(false)
        }
    }

    /** One Allow flow. Tapping Start session is the ask;
     *  one clear Allow dialog gives consent, then Android's
     *  own Allow screens (overlay, microphone) run in order
     *  and the session starts by itself on return. No buried
     *  checkbox, no "step 2 below" dead ends. */
    private fun ensureAllowThenStart(resume: Boolean) {
        if (!Prefs.sessionConsent(this)) {
            if (consentDialogShowing) return
            consentDialogShowing = true
            AlertDialog.Builder(this)
                .setTitle("Allow Bro session?")
                .setMessage(
                    "While a session is on, Bro listens with " +
                    "the microphone and, if phone control is " +
                    "on, reads/acts on the screen only for " +
                    "your commands.\n\nMic and screen turn " +
                    "off when you pause or stop. Passwords " +
                    "are never read. Send/delete/pay/post " +
                    "always ask your yes first.")
                .setPositiveButton("Allow") { _, _ ->
                    consentDialogShowing = false
                    Prefs.setSessionConsent(this, true)
                    sessionConsentBox?.isChecked = true
                    refreshSessionStatus()
                    ensureAllowThenStart(resume)
                }
                .setNegativeButton("Not now") { _, _ ->
                    consentDialogShowing = false
                    pendingStart = false
                    pendingHomeCommand = null
                    toast("Session stays off — mic off, " +
                        "screen off.")
                }
                .setOnCancelListener {
                    consentDialogShowing = false
                    pendingStart = false
                    pendingHomeCommand = null
                }
                .show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            pendingStart = true
            pendingResume = resume
            awaitingOverlayReturn = true
            toast("Allow Bro to float over other apps, " +
                "then come back — Bro starts by himself.")
            try {
                startActivity(Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                toast("Open Settings > Apps > Bro > " +
                    "Display over other apps > Allow.")
            }
            return
        }
        if (checkSelfPermission(
                Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingStart = true
            pendingResume = resume
            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO), 10)
            return
        }
        pendingStart = false
        startForegroundService(
            Intent(this, OverlayService::class.java)
                .setAction(
                    if (resume)
                        OverlayService.ACTION_RESUME_SESSION
                    else OverlayService.ACTION_START_SESSION))
        toast("Session on — Listening. " +
            "What would you like to do?")
        val command = pendingHomeCommand
        pendingHomeCommand = null
        if (command != null) {
            mainHandler.postDelayed({
                startForegroundService(
                    Intent(this, OverlayService::class.java)
                        .setAction(
                            OverlayService.ACTION_COMMAND)
                        .putExtra(
                            OverlayService.EXTRA_COMMAND_TEXT,
                            command))
            }, 900)
        }
        moveTaskToBack(true)
        mainHandler.postDelayed({ refreshHomeBar() }, 500)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode, permissions, grantResults)
        if (requestCode == 10 && pendingStart) {
            if (grantResults.firstOrNull() ==
                PackageManager.PERMISSION_GRANTED
            ) {
                ensureAllowThenStart(pendingResume)
            } else {
                pendingStart = false
                pendingHomeCommand = null
                toast("Microphone not allowed — session " +
                    "stays off. Tap Start to try again.")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Bro app/settings on screen: floating orb hides
        // (home has its own bar). No doubling, no covering.
        OverlayService.appInForeground = true
        if (OverlayService.isRunning) {
            startForegroundService(
                Intent(this, OverlayService::class.java)
                    .setAction(
                        OverlayService.ACTION_APP_FOREGROUND))
        }
        // Back from the overlay Allow screen: finish the
        // start (mic Allow chains next if still needed).
        if (pendingStart && awaitingOverlayReturn) {
            awaitingOverlayReturn = false
            if (Settings.canDrawOverlays(this)) {
                mainHandler.post {
                    if (pendingStart) {
                        ensureAllowThenStart(pendingResume)
                    }
                }
            } else {
                pendingStart = false
                pendingHomeCommand = null
                toast("Floating not allowed yet — tap " +
                    "Start session when ready.")
            }
        }
        val pending = pendingUpdateApk
        if (awaitingInstallPermission && pending != null &&
            pending.isFile && BroUpdater.canInstall(this)
        ) {
            awaitingInstallPermission = false
            updateStatus?.text =
                "Update downloaded. Confirm in Android's " +
                    "installer — your key and settings stay."
            try {
                startActivity(
                    BroUpdater.installIntent(this, pending))
            } catch (e: Exception) {
                updateStatus?.text = "Installer did not open: " +
                    (e.message ?: "unknown error") +
                    ". Tap Update to try again."
            }
        }
        refreshSessionStatus()
        refreshControlStatus()
        refreshWakeStatus()
        refreshMemoryStatus()
        refreshHomeBar()
    }

    override fun onPause() {
        super.onPause()
        OverlayService.appInForeground = false
        if (OverlayService.isRunning) {
            startForegroundService(
                Intent(this, OverlayService::class.java)
                    .setAction(
                        OverlayService.ACTION_APP_BACKGROUND))
        }
    }

    private fun refreshSessionStatus() {
        val view = sessionStatus ?: return
        val micAllowed = checkSelfPermission(
            Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val overlayAllowed = Settings.canDrawOverlays(this)
        val screenEnabled = XsAccessibilityService.isEnabled(this)
        val consent = Prefs.sessionConsent(this)
        sessionConsentBox?.isChecked = consent
        view.text = when (OverlayService.sessionState) {
            BroSessionState.ACTIVE ->
                "● Session ON — Listening: What would you " +
                    "like to do?\n● Mic ON\n● Screen " +
                    if (screenEnabled) "ON" else
                        "OFF (phone control not enabled)"
            BroSessionState.PAUSED ->
                "● Session PAUSED\n● Mic PAUSED\n" +
                    "● Screen PAUSED\nTap Resume or Stop."
            BroSessionState.OFF ->
                "● Session OFF\n● Mic OFF\n● Screen OFF\n" +
                    "Consent: " +
                    (if (consent) "allowed" else
                        "tap Start, then Allow") +
                    " · Overlay: " +
                    (if (overlayAllowed) "allowed" else "needed") +
                    " · Microphone: " +
                    (if (micAllowed) "allowed" else "needed") +
                    " · Phone control: " +
                    if (screenEnabled) "on" else "off"
        }
    }

    private fun refreshControlStatus() {
        val view = controlStatus ?: return
        view.text = if (XsAccessibilityService.isEnabled(this)) {
            "Phone control: ON. Say \"tap …\", \"type …\", " +
                "\"scroll down\", \"read screen\", or \"send " +
                "WhatsApp to <name> saying <message>\"."
        } else {
            "Phone control: OFF. Bro can open apps, but cannot " +
                "tap or type inside them yet."
        }
    }

    private fun refreshMemoryStatus() {
        val view = memoryStatus ?: return
        val count = LearnedMemory.count(this)
        val aliases = LearnedMemory.aliasCount(this)
        val favourites = LearnedMemory.favouriteApps(this, 1)
        view.text = "Learned so far: $count things" +
            (if (aliases > 0) ", $aliases command aliases" else "") +
            (if (favourites.isNotEmpty())
                ". Most opened app: ${favourites.first().first}." else ".") +
            if (Prefs.learningOn(this)) "" else " Learning is OFF."
    }

    /** One-tap update: check GitHub -> download APK ->
     *  Android installer confirm. Never silent. */
    private fun runUpdate() {
        val btn = updateButton
        btn?.isEnabled = false
        updateStatus?.text = "Checking GitHub for a newer Bro…"
        Thread {
            when (val result = BroUpdater.check(this)) {
                is BroUpdater.CheckResult.Failed ->
                    mainHandler.post {
                        btn?.isEnabled = true
                        updateStatus?.text = result.why
                    }
                is BroUpdater.CheckResult.UpToDate ->
                    mainHandler.post {
                        btn?.isEnabled = true
                        updateStatus?.text =
                            "Bro is up to date (latest " +
                                "${result.latest}). Nothing " +
                                "downloaded."
                    }
                is BroUpdater.CheckResult.Newer -> {
                    val info = result.info
                    mainHandler.post {
                        updateStatus?.text =
                            "New Bro ${info.versionName} found. " +
                                "Downloading… 0%"
                    }
                    try {
                        val apk = BroUpdater.download(
                            this, info) { pct ->
                            mainHandler.post {
                                updateStatus?.text =
                                    "Downloading Bro " +
                                        "${info.versionName}… $pct%"
                            }
                        }
                        mainHandler.post {
                            btn?.isEnabled = true
                            pendingUpdateApk = apk
                            if (!BroUpdater.canInstall(this)) {
                                awaitingInstallPermission = true
                                updateStatus?.text =
                                    "Bro ${info.versionName} " +
                                        "downloaded. Allow Bro " +
                                        "to install unknown apps, " +
                                        "then come back — the " +
                                        "installer opens by itself. " +
                                        "Your key and settings stay."
                                try {
                                    startActivity(
                                        BroUpdater
                                            .unknownSourcesIntent(this))
                                } catch (_: Exception) {
                                    toast("Open Settings → Apps → " +
                                        "Bro → Install unknown " +
                                        "apps → Allow.")
                                }
                            } else {
                                updateStatus?.text =
                                    "Bro ${info.versionName} " +
                                        "downloaded. Confirm in " +
                                        "Android's installer — " +
                                        "your key and settings stay."
                                Thread {
                                    val ok = BroUpdater
                                        .installViaSession(
                                            this, apk)
                                    if (!ok) mainHandler.post {
                                        try {
                                            startActivity(
                                                BroUpdater
                                                    .installIntent(
                                                        this, apk))
                                        } catch (_: Exception) {
                                            updateStatus?.text =
                                                "Installer did " +
                                                    "not open. " +
                                                    "Tap Update " +
                                                    "to try again."
                                        }
                                    }
                                }.start()
                            }
                        }
                    } catch (e: Exception) {
                        mainHandler.post {
                            btn?.isEnabled = true
                            updateStatus?.text =
                                (e.message ?: "Update failed.") +
                                    " Nothing was installed; " +
                                    "this version keeps working."
                        }
                    }
                }
            }
        }.start()
    }

    private fun downloadWakeModel() {
        val btn = wakeDownloadButton
        btn?.isEnabled = false
        wakeModelStatus?.text =
            "Downloading wake model… keep Wi-Fi on."
        Thread {
            try {
                BroWake.download(this) { pct ->
                    mainHandler.post {
                        wakeModelStatus?.text =
                            "Downloading wake model… $pct%"
                    }
                }
                mainHandler.post {
                    btn?.isEnabled = true
                    toast("Wake model installed. Say \"Bro\".")
                    sendBroadcast(
                        Intent(OverlayService.ACTION_WAKE_CHANGED)
                            .setPackage(packageName))
                    refreshWakeStatus()
                }
            } catch (e: Exception) {
                mainHandler.post {
                    btn?.isEnabled = true
                    toast("Wake model download failed: " +
                        (e.message ?: "try again on Wi-Fi"))
                    refreshWakeStatus()
                }
            }
        }.start()
    }

    private fun refreshWakeStatus() {
        val view = wakeStatus ?: return
        fun ago(at: Long): String {
            if (at <= 0) return "never"
            val mins = (System.currentTimeMillis() - at) / 60000
            return when {
                mins < 1 -> "just now"
                mins < 60 -> "$mins min ago"
                else -> "${mins / 60}h ago"
            }
        }
        val installed = BroWake.isInstalled(this)
        val mode = when (Prefs.listenMode(this)) {
            Prefs.ListenMode.BIXBY_WAKE ->
                if (installed)
                    "Wake word Bro (offline" +
                        (if (Prefs.wakeScreenOff(this))
                            ", screen off too" else ", screen on") +
                        ")"
                else "Bro ready NOW (no model download needed: " +
                    "always-hear fallback, screen on, English " +
                    "wake pinned; model only adds screen-off ears)"
            Prefs.ListenMode.ALWAYS_HEAR -> "always hear (just talk)"
            Prefs.ListenMode.WAKE_X -> "wake word Bro (recognizer)"
            else -> "tap only (listening OFF)"
        }
        wakeModelStatus?.text =
            if (installed)
                "Wake model: installed " +
                    "(${BroWake.installedSizeMb(this)} MB on phone, " +
                    "offline, free). Say \"Bro\" — chime, then command."
            else
                "Wake model: not downloaded — NOT needed to use " +
                    "Bro now. Optional download (~41 MB, Wi-Fi) " +
                    "adds offline screen-off ears + lower battery."
        wakeDownloadButton?.text =
            if (installed)
                "Wake model installed — download again"
            else "Optional: download wake model for screen-off ears"
        val err = Prefs.wakeError(this)
        view.text = "Hearing status: $mode. " +
            "Voice: Edge Andrew only. " +
            "Noise gate: ${if (Prefs.noiseGate(this)) "on" else "off"}. " +
            "Last listen session: ${ago(Prefs.wakeSessionAt(this))}. " +
            "Last phrase heard: ${ago(Prefs.wakeHeardAt(this))}. " +
            if (err.isEmpty()) "No wake errors recorded."
            else "Last wake error: $err (${ago(Prefs.wakeErrorAt(this))})."
    }

    override fun onInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            voiceSpinner?.adapter = ArrayAdapter(
                this, android.R.layout.simple_spinner_dropdown_item,
                listOf("Voice engine failed to start")
            )
            return
        }
        ttsReady = true
        voices = VoiceHelper.englishVoices(engine)
        val spinner = voiceSpinner ?: return
        if (voices.isEmpty()) {
            spinner.adapter = ArrayAdapter(
                this, android.R.layout.simple_spinner_dropdown_item,
                listOf("No English voice found — download one (tip below)")
            )
            return
        }
        spinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            voices.map { VoiceHelper.label(it) }
        )
        // Show the saved pick, else the best-scoring voice.
        val saved = Prefs.voiceName(this)
        val index = voices.indexOfFirst { it.name == saved }.takeIf { it >= 0 } ?: 0
        voiceTouched = false
        spinner.setSelection(index)
        VoiceHelper.apply(engine, saved)
    }

    override fun onDestroy() {
        if (::edgeTts.isInitialized) edgeTts.stop()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    // ---------- home screen (approved light design) ----------
    private fun dp(value: Float): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun pillBackground(
        fill: Int, stroke: Int, radiusDp: Float
    ): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        setStroke(dp(1f).coerceAtLeast(1), stroke)
    }

    private fun homeText(
        text: String, size: Float, color: Int,
        bold: Boolean = false, center: Boolean = false
    ): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        if (center) gravity = Gravity.CENTER
    }

    private fun showSettings(show: Boolean) {
        settingsScroll?.visibility =
            if (show) View.VISIBLE else View.GONE
        homeView?.visibility =
            if (show) View.GONE else View.VISIBLE
        if (show) {
            refreshSessionStatus()
            refreshControlStatus()
            refreshWakeStatus()
            refreshMemoryStatus()
        } else {
            refreshHomeBar()
        }
    }

    override fun onBackPressed() {
        if (settingsScroll?.visibility == View.VISIBLE) {
            showSettings(false)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun refreshHomeBar() {
        val bar = homeBar ?: return
        when (OverlayService.sessionState) {
            BroSessionState.ACTIVE -> {
                homeStatus?.text = "Listening"
                homeMainButton?.text = "Pause"
                homeStopButton?.visibility = View.VISIBLE
            }
            BroSessionState.PAUSED -> {
                homeStatus?.text = "Paused"
                homeMainButton?.text = "Resume"
                homeStopButton?.visibility = View.VISIBLE
            }
            BroSessionState.OFF -> {
                homeStatus?.text = "Ready — tap Start to talk"
                homeMainButton?.text = "Start"
                homeStopButton?.visibility = View.GONE
            }
        }
        when (OverlayService.sessionState) {
            BroSessionState.ACTIVE -> {
                bar.status = BroStatus.LISTENING
                bar.detail = "Mic on · Screen " +
                    if (XsAccessibilityService.isEnabled(this))
                        "on" else "off"
                bar.stopVisible = true
                if (bar.transcript == "Tap to start a session" ||
                    bar.transcript == "Paused — tap to resume"
                ) {
                    bar.transcript =
                        "“What would you like to do?”"
                }
            }
            BroSessionState.PAUSED -> {
                bar.status = BroStatus.PAUSED
                bar.detail = "Mic paused · Screen paused"
                bar.stopVisible = true
                bar.transcript = "Paused — tap to resume"
            }
            BroSessionState.OFF -> {
                bar.status = BroStatus.IDLE
                bar.detail = "Mic off · Screen off"
                bar.stopVisible = false
                bar.transcript = "Tap to start a session"
            }
        }
    }

    /** Start/pause/resume from the home bar or a chip.
     *  Returns true when a session is (being) started. */
    private fun homeSessionToggle(): Boolean {
        return when (OverlayService.sessionState) {
            BroSessionState.ACTIVE -> {
                startForegroundService(
                    Intent(this, OverlayService::class.java)
                        .setAction(
                            OverlayService.ACTION_PAUSE_SESSION))
                mainHandler.postDelayed({ refreshHomeBar() }, 400)
                false
            }
            BroSessionState.PAUSED -> {
                ensureAllowThenStart(resume = true)
                true
            }
            BroSessionState.OFF -> {
                ensureAllowThenStart(resume = false)
                true
            }
        }
    }

    private fun homeCommand(
        command: String, cardDetail: String,
        cardButton: String
    ) {
        onItCard?.visibility = View.VISIBLE
        onItDetail?.text = cardDetail
        onItButton?.text = cardButton
        homeBar?.transcript = "“Bro, $command”"
        if (OverlayService.sessionState ==
            BroSessionState.OFF &&
            (!Prefs.sessionConsent(this) ||
                !Settings.canDrawOverlays(this) ||
                checkSelfPermission(
                    Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED)
        ) {
            pendingHomeCommand = command
            homeSessionToggle()
            return
        }
        startForegroundService(
            Intent(this, OverlayService::class.java)
                .setAction(OverlayService.ACTION_COMMAND)
                .putExtra(
                    OverlayService.EXTRA_COMMAND_TEXT, command))
        mainHandler.postDelayed({ refreshHomeBar() }, 900)
    }

    private fun buildHome(): View {
        val navy = Color.rgb(13, 35, 80)
        val slate = Color.rgb(90, 110, 140)
        val frame = FrameLayout(this)
        frame.addView(
            BroHomeBackgroundView(this),
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT))

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(18f), dp(22f), dp(12f))
        }
        frame.addView(
            column,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT))

        // Header: logo, Bro / AI Assistant, gear.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            BroLogoView(this),
            LinearLayout.LayoutParams(dp(58f), dp(58f)))
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), 0, 0, 0)
        }
        titles.addView(homeText("Bro", 30f, navy, bold = true))
        titles.addView(homeText("AI Assistant", 16f, slate))
        header.addView(
            titles,
            LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val gear = TextView(this).apply {
            text = "⚙"
            textSize = 27f
            setTextColor(navy)
            gravity = Gravity.CENTER
            background = pillBackground(
                Color.argb(215, 255, 255, 255),
                Color.argb(90, 150, 180, 220), 30f)
            contentDescription = "Bro settings"
            setOnClickListener { showSettings(true) }
        }
        header.addView(
            gear, LinearLayout.LayoutParams(dp(58f), dp(58f)))
        column.addView(header)

        // Greeting + question.
        val hour = Calendar.getInstance()
            .get(Calendar.HOUR_OF_DAY)
        val greeting = when (hour) {
            in 5..11 -> "Good morning"
            in 12..17 -> "Good afternoon"
            else -> "Good evening"
        }
        column.addView(View(this), LinearLayout.LayoutParams(
            1, dp(34f)))
        column.addView(homeText(
            greeting, 19f, slate, center = true))
        column.addView(homeText(
            "What can I do for you?", 30f, navy,
            bold = true, center = true).apply {
            setPadding(0, dp(8f), 0, dp(20f))
        })

        // Suggestion chips, two per row.
        fun chip(
            icon: String, labelText: String,
            command: String, detail: String,
            cardButton: String
        ): TextView = TextView(this).apply {
            text = "$icon  $labelText"
            textSize = 15f
            setTextColor(navy)
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(13f), dp(8f), dp(13f))
            background = pillBackground(
                Color.argb(205, 255, 255, 255),
                Color.argb(90, 150, 180, 220), 28f)
            setOnClickListener {
                homeCommand(command, detail, cardButton)
            }
        }
        fun chipRow(
            left: TextView, right: TextView
        ): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            row.addView(left, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = dp(6f) })
            row.addView(right, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(6f) })
            row.setPadding(0, dp(5f), 0, dp(5f))
            return row
        }
        column.addView(chipRow(
            chip("▦", "Summarize my day",
                "summarize my day",
                "Summarizing your day…", "Open summary"),
            chip("♫", "Play lo-fi beats",
                "open YouTube and search lo-fi",
                "Opening YouTube and searching " +
                    "for “lo-fi”…",
                "Open YouTube")
        ))
        column.addView(chipRow(
            chip("⌖", "Find nearby coffee",
                "find nearby coffee",
                "Finding coffee near you…", "Open Maps"),
            chip("🎙", "Set a reminder",
                "set a reminder",
                "Tell Bro what to remind you about…",
                "Set reminder")
        ))

        // "On it" card, right-aligned like the design.
        column.addView(View(this), LinearLayout.LayoutParams(
            1, dp(16f)))
        column.addView(homeText(
            "Just now", 13f, slate, center = true))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(16f), dp(20f), dp(14f))
            background = pillBackground(
                Color.argb(232, 255, 255, 255),
                Color.argb(70, 150, 180, 220), 26f)
            elevation = dp(6f).toFloat()
        }
        onItCard = card
        val cardHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cardHeader.addView(homeText(
            "✓", 24f, Color.rgb(30, 120, 230), bold = true))
        cardHeader.addView(homeText(
            "  On it", 24f, navy, bold = true))
        cardHeader.addView(homeText(
            "  ···", 18f, Color.rgb(90, 160, 240)))
        card.addView(cardHeader)
        val detail = homeText(
            "Tap a suggestion, or say “Bro, open " +
                "WhatsApp”.",
            16f, slate).apply {
            setPadding(0, dp(6f), 0, dp(14f))
        }
        onItDetail = detail
        card.addView(detail)
        val action = TextView(this).apply {
            text = "Start session"
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, dp(14f), 0, dp(14f))
            background = pillBackground(
                Color.rgb(25, 110, 235),
                Color.rgb(25, 110, 235), 28f)
            setOnClickListener {
                if (OverlayService.sessionState ==
                    BroSessionState.ACTIVE
                ) {
                    moveTaskToBack(true)
                } else {
                    homeSessionToggle()
                }
            }
        }
        onItButton = action
        card.addView(action)
        val cardFooter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(10f), 0, 0)
        }
        cardFooter.addView(homeText(
            "Dismiss", 15f, slate).apply {
            setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
            setOnClickListener {
                onItCard?.visibility = View.GONE
            }
        })
        cardFooter.addView(homeText(
            "Details", 15f, Color.rgb(30, 110, 220)).apply {
            setPadding(dp(12f), dp(4f), 0, dp(4f))
            setOnClickListener { showSettings(true) }
        })
        card.addView(cardFooter)
        val cardRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        cardRow.addView(View(this), LinearLayout.LayoutParams(
            0, 1, 0.22f))
        cardRow.addView(card, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.78f))
        column.addView(cardRow)

        // Bottom listening bar — inside the app only.
        // Outside the app, only the circular orb floats.
        column.addView(View(this), LinearLayout.LayoutParams(
            0, 0, 1f))
        val bar = BroListeningBarView(this)
        homeBar = bar
        bar.setOnTouchListener { _, event ->
            if (event.action ==
                android.view.MotionEvent.ACTION_UP
            ) {
                if (bar.isStopTap(event.x, event.y)) {
                    startForegroundService(
                        Intent(this, OverlayService::class.java)
                            .setAction(OverlayService
                                .ACTION_STOP_SESSION))
                    mainHandler.postDelayed(
                        { refreshHomeBar() }, 400)
                } else {
                    homeSessionToggle()
                }
            }
            true
        }
        column.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(118f)))
        // Claude BroUi easy home: one plain status line
        // (live region) + big Start/Pause and Stop buttons,
        // so nobody must guess the bar is tappable.
        val statusLine = homeText(
            "Ready — tap Start to talk", 17f, navy,
            bold = true, center = true).apply {
            accessibilityLiveRegion =
                View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(10f), 0, dp(8f))
        }
        homeStatus = statusLine
        column.addView(statusLine)
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun bigButton(
            text: String, fill: Int, tap: () -> Unit
        ): TextView = TextView(this).apply {
            this.text = text
            textSize = 20f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minHeight = dp(64f)
            background = pillBackground(fill, fill, 24f)
            setOnClickListener { tap() }
        }
        val mainBtn = bigButton(
            "Start", Color.rgb(25, 110, 235)) {
            homeSessionToggle()
            mainHandler.postDelayed({ refreshHomeBar() }, 500)
        }
        homeMainButton = mainBtn
        controls.addView(mainBtn, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            .apply { rightMargin = dp(6f) })
        val stopBtn = bigButton(
            "Stop", Color.rgb(179, 54, 74)) {
            startForegroundService(
                Intent(this, OverlayService::class.java)
                    .setAction(
                        OverlayService.ACTION_STOP_SESSION))
            mainHandler.postDelayed({ refreshHomeBar() }, 500)
        }
        stopBtn.visibility = View.GONE
        homeStopButton = stopBtn
        controls.addView(stopBtn, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            .apply { leftMargin = dp(6f) })
        column.addView(controls)
        refreshHomeBar()
        return frame
    }

    private fun label(text: String, size: Float, color: Int): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            // Settings are light now: remap the old dark-theme
            // colours to readable navy/slate.
            setTextColor(when (color) {
                Color.WHITE -> Color.rgb(13, 35, 80)
                Color.rgb(190, 215, 255) ->
                    Color.rgb(90, 110, 140)
                Color.rgb(255, 214, 140) ->
                    Color.rgb(150, 100, 10)
                Color.rgb(255, 160, 160) ->
                    Color.rgb(180, 40, 40)
                else -> color
            })
            if (size >= 16f) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(14f), 0, dp(6f))
        }

    private fun button(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setAllCaps(false)
            textSize = 17f
            minHeight = dp(64f)
            setTextColor(Color.rgb(13, 35, 80))
            background = pillBackground(
                Color.WHITE,
                Color.argb(90, 150, 180, 220), 24f)
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            params.topMargin = dp(6f)
            params.bottomMargin = dp(6f)
            layoutParams = params
            setOnClickListener { onClick() }
        }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
