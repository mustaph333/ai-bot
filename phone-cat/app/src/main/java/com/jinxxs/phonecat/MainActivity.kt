package com.jinxxs.phonecat

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

/** Settings screen: key, permissions, voice picker, start/stop the floating cat. */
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
    private var notifStatus: TextView? = null
    private var eyesStatus: TextView? = null
    private var jarvisStatus: TextView? = null
    private var jarvis2Status: TextView? = null
    private var sentryStatus: TextView? = null
    private var sentryArmBox: CheckBox? = null
    private var usageStatus: TextView? = null
    private var offlineStatus: TextView? = null
    private var companionStatus: TextView? = null
    private var voiceStatus: TextView? = null
    private var memoryStatus: TextView? = null
    private var onlyVoiceBox: CheckBox? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cloudTts = GeminiTts(Handler(Looper.getMainLooper()))
    private lateinit var edgeTts: EdgeTts

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        edgeTts = EdgeTts(this, Handler(Looper.getMainLooper()))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            setBackgroundColor(Color.rgb(10, 14, 34))
        }

        val cat = ImageView(this).apply {
            setImageResource(R.drawable.pose_idle)
            adjustViewBounds = true
        }
        root.addView(cat, LinearLayout.LayoutParams(360, 360).apply { gravity = Gravity.CENTER_HORIZONTAL })

        root.addView(label("xs — your blue cat", 26f, Color.WHITE))
        val versionText = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (_: Exception) {
            "?"
        }
        root.addView(label(
            "Version $versionText — if bro sends a newer date, install it over this one; key and settings stay.",
            13f, Color.rgb(255, 214, 140)
        ))
        val crashText = CrashLog.lastCrash(this)
        root.addView(label(
            if (crashText != null)
                "Last crash/error: $crashText — screenshot this line for bro."
            else "Last crash/error: none logged. Screenshot this " +
                "top part (version + this line) for bro.",
            13f, Color.rgb(255, 160, 160)
        ))
        root.addView(label(
            "Floating cat on your phone, voice only, no buttons.\n" +
            "Tap him and talk, tap again to stop, drag to move, long-press for settings.",
            15f, Color.rgb(190, 215, 255)
        ))

        root.addView(label("1) Your free Gemini key (stays on this phone only)", 16f, Color.WHITE))
        val keyInput = EditText(this).apply {
            hint = "Paste key from aistudio.google.com/apikey"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(Prefs.geminiKey(this@MainActivity))
            setTextColor(Color.WHITE)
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
        root.addView(button("Allow floating cat (draw over apps)") {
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
            root.addView(button("Allow notifications (keeps cat alive)") {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 11)
            })
        }

        root.addView(label("Phone control — tap, type, scroll for you", 16f, Color.WHITE))
        root.addView(label(
            "Turn this on once and xs can work inside apps by " +
            "voice: \"tap Chats\", \"type hello\", \"scroll down\", " +
            "\"back\", \"read screen\", \"send WhatsApp to a friend " +
            "saying hello\". He always asks your yes before " +
            "sending, deleting, paying or installing, and never " +
            "reads or types passwords. \"Read screen\" stays on " +
            "this phone; only \"explain this screen\" (Eyes, " +
            "below) sends masked text to Gemini.",
            13f, Color.rgb(190, 215, 255)
        ))
        val controlStatusView = label("", 13f, Color.rgb(190, 215, 255))
        controlStatus = controlStatusView
        root.addView(controlStatusView)
        root.addView(button("Turn on phone control") {
            if (XsAccessibilityService.isEnabled(this)) {
                toast("Phone control already on. Say: tap, type, scroll, read screen.")
            } else {
                toast("Find \"xs phone control\", tap it, switch on, tap Allow.")
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: Exception) {
                    toast("Open Settings, search accessibility, find xs phone control.")
                }
            }
        })
        root.addView(label(
            "Steps: tap the button → find \"xs phone control\" in " +
            "the list (under Installed apps/services) → tap it → " +
            "switch on → Allow. Then come back here; the status " +
            "above should say ON.",
            13f, Color.GRAY
        ))

        root.addView(label(
            "Messages — he tells you and asks what to do",
            16f, Color.WHITE))
        root.addView(label(
            "Turn on notification access once and xs announces " +
            "new messages: \"New WhatsApp from … What do you " +
            "want to do? Reply, open, or ignore?\" Say \"reply\" " +
            "then your words (he asks your yes before sending), " +
            "\"open\", \"ignore\", or \"snooze\" for 30 quiet " +
            "minutes. Instagram reels too: \"New Instagram reel " +
            "from … Open it, or ignore?\" Message text stays on " +
            "this phone — never sent to Gemini, never learned. " +
            "OTP/password codes are masked, never spoken. He " +
            "stays quiet while speaking, on a call, or screen off.",
            13f, Color.rgb(190, 215, 255)
        ))
        val notifStatusView = label("", 13f, Color.rgb(190, 215, 255))
        notifStatus = notifStatusView
        root.addView(notifStatusView)
        root.addView(button("Turn on message alerts") {
            if (XsNotificationListener.isEnabled(this)) {
                toast("Message alerts already on. He will announce " +
                    "new WhatsApp/Instagram messages.")
            } else {
                toast("Find \"xs messages\", switch it on, tap Allow.")
                try {
                    startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Exception) {
                    toast("Open Settings, search notification access, " +
                        "find xs messages.")
                }
            }
        })
        root.addView(label(
            "Steps: tap the button → find \"xs messages\" → " +
            "switch on → Allow. Then come back here; the status " +
            "above should say ON. Pick which apps he announces:",
            13f, Color.GRAY
        ))
        fun notifCheck(
            text: String, checked: Boolean, save: (Boolean) -> Unit
        ) {
            root.addView(CheckBox(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked = checked
                setOnCheckedChangeListener { _, on -> save(on) }
            })
        }
        notifCheck("WhatsApp messages", Prefs.notifWhatsApp(this)) {
            Prefs.setNotifWhatsApp(this, it)
        }
        notifCheck("Instagram messages and reels",
            Prefs.notifInstagram(this)) {
            Prefs.setNotifInstagram(this, it)
        }
        notifCheck("Messenger messages", Prefs.notifMessenger(this)) {
            Prefs.setNotifMessenger(this, it)
        }
        notifCheck("Telegram messages", Prefs.notifTelegram(this)) {
            Prefs.setNotifTelegram(this, it)
        }
        notifCheck(
            "Say it out loud (off = caption only)",
            Prefs.notifVoiceOn(this)
        ) { Prefs.setNotifVoiceOn(this, it) }


        root.addView(label(
            "Eyes — camera + screen vision",
            16f, Color.WHITE))
        root.addView(label(
            "Say \"what is this\", \"look at this\", \"read this\" " +
            "or \"translate this\" and the camera opens — you " +
            "take the photo, xs looks with Gemini (your key) " +
            "and answers out loud. The photo is deleted right " +
            "after; it never goes to your gallery and is never " +
            "learned. Say \"explain this screen\" and he " +
            "explains the current screen from masked screen " +
            "text" +
            (if (Build.VERSION.SDK_INT >= 30)
                " plus a screenshot kept in memory only"
            else
                " (this Android version has no accessibility " +
                "screenshot, so text only)") +
            ". Password fields are never read, and if one is " +
            "on screen he takes no screenshot. Codes and long " +
            "numbers are hidden before anything is sent.",
            13f, Color.rgb(190, 215, 255)
        ))
        val eyesStatusView = label("", 13f, Color.rgb(190, 215, 255))
        eyesStatus = eyesStatusView
        root.addView(eyesStatusView)
        fun eyesCheck(
            text: String, checked: Boolean, save: (Boolean) -> Unit
        ) {
            root.addView(CheckBox(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked = checked
                setOnCheckedChangeListener { _, on ->
                    save(on)
                    refreshEyesStatus()
        refreshJarvisStatus()
                }
            })
        }
        eyesCheck("Camera eyes — what is this / read / translate",
            Prefs.eyesCameraOn(this)) {
            Prefs.setEyesCameraOn(this, it)
        }
        eyesCheck("Screen eyes — explain this screen",
            Prefs.eyesScreenOn(this)) {
            Prefs.setEyesScreenOn(this, it)
        }
        eyesCheck("Screenshot with screen eyes (Android 11+)",
            Prefs.eyesScreenshotOn(this)) {
            Prefs.setEyesScreenshotOn(this, it)
        }
        root.addView(button("Test eyes — take a photo") {
            when {
                !Prefs.eyesCameraOn(this) ->
                    toast("Camera eyes are off — tick them above first.")
                Prefs.geminiKey(this).isBlank() ->
                    toast("Save your Gemini key first (step 1), " +
                        "then test eyes.")
                else -> startActivity(
                    Intent(this, CaptureActivity::class.java)
                        .putExtra(
                            CaptureActivity.EXTRA_MODE,
                            Eyes.Mode.DESCRIBE.name)
                )
            }
        })


        root.addView(label(
            "Jarvis — briefing, translate, money, calls, PC",
            16f, Color.WHITE))
        root.addView(label(
            "Say \"briefing\", \"good night\", \"game mode on\", " +
            "\"translate hello to french\", \"translate mode " +
            "german\", \"german drill\", \"should I buy shoes " +
            "for 300 dirham\", \"my subscriptions\", \"price " +
            "check headphones\", \"answer\" / \"reject\" when " +
            "the phone rings, \"call back\", \"remind me when " +
            "I get home to ...\", \"video hook for ...\", " +
            "\"pc open chrome\", \"news\", \"madrid score\" or " +
            "\"anime news\". Each part has its own switch.",
            13f, Color.rgb(190, 215, 255)
        ))
        val jarvisStatusView = label("", 13f, Color.rgb(190, 215, 255))
        jarvisStatus = jarvisStatusView
        root.addView(jarvisStatusView)
        fun jarvisCheck(
            text: String, checked: Boolean, save: (Boolean) -> Unit
        ) {
            root.addView(CheckBox(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked = checked
                setOnCheckedChangeListener { _, on ->
                    save(on)
                    refreshJarvisStatus()
                }
            })
        }
        jarvisCheck("Morning briefing (first unlock + \"briefing\")",
            Prefs.jarvisBriefing(this)) {
            Prefs.setJarvisBriefing(this, it)
        }
        jarvisCheck("Routines — good night / game mode / wake up",
            Prefs.jarvisRoutines(this)) {
            Prefs.setJarvisRoutines(this, it)
        }
        jarvisCheck("Live translation + translate mode",
            Prefs.jarvisTranslate(this)) {
            Prefs.setJarvisTranslate(this, it)
        }
        jarvisCheck("German tutor — daily phrase + drill",
            Prefs.jarvisGerman(this)) {
            Prefs.setJarvisGerman(this, it)
        }
        jarvisCheck("Money guard — buy advice, subscriptions",
            Prefs.jarvisMoney(this)) {
            Prefs.setJarvisMoney(this, it)
        }
        jarvisCheck("Call helper — announce, answer, reject",
            Prefs.jarvisCall(this)) {
            Prefs.setJarvisCall(this, it)
        }
        jarvisCheck("Location reminders — home / leave home",
            Prefs.jarvisLocation(this)) {
            Prefs.setJarvisLocation(this, it)
        }
        jarvisCheck("Video helper — JINX XS hooks and titles",
            Prefs.jarvisVideo(this)) {
            Prefs.setJarvisVideo(this, it)
        }
        jarvisCheck("PC link — send commands to desktop xs",
            Prefs.jarvisPc(this)) {
            Prefs.setJarvisPc(this, it)
        }
        jarvisCheck("News, Real Madrid, anime news",
            Prefs.jarvisNews(this)) {
            Prefs.setJarvisNews(this, it)
        }
        root.addView(button(
            "Allow location (coarse, home reminders)") {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION),
                41)
        })
        root.addView(button(
            "Allow answering calls by voice") {
            requestPermissions(
                arrayOf(Manifest.permission.ANSWER_PHONE_CALLS), 42)
        })
        root.addView(label(
            "Your PC address on home Wi-Fi (for \"pc ...\" " +
            "commands). Example 192.168.1.10 — find it on the " +
            "PC with ipconfig. Desktop xs must run its " +
            "listener on port 8765; until then commands queue " +
            "on the phone, nothing is faked.",
            13f, Color.rgb(190, 215, 255)
        ))
        val pcIpInput = EditText(this).apply {
            hint = "192.168.1.10"
            setText(Prefs.pcIp(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(140, 160, 200))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        root.addView(pcIpInput)
        root.addView(button("Save PC address") {
            Prefs.setPcIp(this, pcIpInput.text.toString())
            toast(
                if (Prefs.pcIp(this).isBlank()) {
                    "PC address cleared — commands will queue."
                } else {
                    "PC address saved: ${Prefs.pcIp(this)}"
                }
            )
            refreshJarvisStatus()
        })


        root.addView(label(
            "Jarvis wave 2 — prayer, focus, diary, system",
            16f, Color.WHITE))
        root.addView(label(
            "Say \"prayer times\", \"next prayer\", \"focus\", " +
            "\"screen time\", \"I spent 50 dirham on food\", " +
            "\"add milk to shopping list\", \"cook chicken " +
            "tagine\" then \"next step\", \"workout legs\", " +
            "\"mood check\", \"quiz me\", \"interview practice\", " +
            "\"journal today was good\", \"journal summary\", " +
            "\"Ahmed birthday is 12 march\", \"flashlight on\", " +
            "\"brightness up\", \"next song\", \"find my phone\", " +
            "\"what should I wear\" or \"suggestion\". " +
            "Everything is stored on this phone only. " +
            "Screen time needs usage access, brightness " +
            "needs system-settings access — buttons below. " +
            "SOS only opens the dialer after your spoken yes; " +
            "he never auto-calls.",
            13f, Color.rgb(190, 215, 255)
        ))
        val jarvis2StatusView = label("", 13f, Color.rgb(190, 215, 255))
        jarvis2Status = jarvis2StatusView
        root.addView(jarvis2StatusView)
        fun jarvis2Check(
            text: String, checked: Boolean, save: (Boolean) -> Unit
        ) {
            root.addView(CheckBox(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked = checked
                setOnCheckedChangeListener { _, on ->
                    save(on)
                    refreshJarvis2Status()
                }
            })
        }
        jarvis2Check("Prayer times Tangier (Aladhan, cached daily)",
            Prefs.jarvis2Prayer(this)) {
            Prefs.setJarvis2Prayer(this, it)
        }
        jarvis2Check("Announce at prayer time (screen on)",
            Prefs.jarvis2PrayerReminder(this)) {
            Prefs.setJarvis2PrayerReminder(this, it)
        }
        jarvis2Check("Focus Pomodoro + anti-scroll + screen time",
            Prefs.jarvis2Focus(this)) {
            Prefs.setJarvis2Focus(this, it)
        }
        jarvis2Check("Money diary — spent log + weekly total",
            Prefs.jarvis2MoneyDiary(this)) {
            Prefs.setJarvis2MoneyDiary(this, it)
        }
        jarvis2Check("Shopping list",
            Prefs.jarvis2Shopping(this)) {
            Prefs.setJarvis2Shopping(this, it)
        }
        jarvis2Check("Cooking helper — step by step",
            Prefs.jarvis2Cooking(this)) {
            Prefs.setJarvis2Cooking(this, it)
        }
        jarvis2Check(
            "Health reminders — water 2h, posture 1h (daytime)",
            Prefs.jarvis2Health(this)) {
            Prefs.setJarvis2Health(this, it)
        }
        jarvis2Check("Workout coach",
            Prefs.jarvis2Workout(this)) {
            Prefs.setJarvis2Workout(this, it)
        }
        jarvis2Check("Mood check + log",
            Prefs.jarvis2Mood(this)) {
            Prefs.setJarvis2Mood(this, it)
        }
        jarvis2Check("Code tutor quiz + interview practice",
            Prefs.jarvis2Tutor(this)) {
            Prefs.setJarvis2Tutor(this, it)
        }
        jarvis2Check("Journal + weekly summary",
            Prefs.jarvis2Journal(this)) {
            Prefs.setJarvis2Journal(this, it)
        }
        jarvis2Check("People memory — birthdays + gift ideas",
            Prefs.jarvis2People(this)) {
            Prefs.setJarvis2People(this, it)
        }
        jarvis2Check(
            "System — flashlight, brightness, music, volume",
            Prefs.jarvis2System(this)) {
            Prefs.setJarvis2System(this, it)
        }
        jarvis2Check(
            "Proactive suggestion — one morning, one evening",
            Prefs.jarvis2Proactive(this)) {
            Prefs.setJarvis2Proactive(this, it)
        }
        root.addView(button(
            "Allow usage access (screen time + anti-scroll)") {
            try {
                startActivity(
                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (_: Exception) {
                toast("Open Settings > Apps > Special access > " +
                    "Usage access, switch on xs phone cat.")
            }
        })
        root.addView(button(
            "Allow brightness control (modify system settings)") {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                toast("Open Settings > Apps > Special access > " +
                    "Modify system settings, switch on xs.")
            }
        })
        root.addView(label(
            "SOS number (trusted person). Saying \"sos\" asks " +
            "your yes, then opens the dialer with this number " +
            "ready — you tap call. Morocco emergency: " +
            "19 police, 15 ambulance.",
            13f, Color.rgb(190, 215, 255)
        ))
        val sosInput = EditText(this).apply {
            hint = "06xxxxxxxx"
            setText(Prefs.sosNumber(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(140, 160, 200))
            inputType = InputType.TYPE_CLASS_PHONE
        }
        root.addView(sosInput)
        root.addView(button("Save SOS number") {
            Prefs.setSosNumber(this, sosInput.text.toString())
            toast(
                if (Prefs.sosNumber(this).isBlank()) {
                    "SOS number cleared."
                } else {
                    "SOS number saved."
                }
            )
            refreshJarvis2Status()
        })

        root.addView(label(
            "Sentry mode + multi-task", 16f, Color.WHITE))
        root.addView(label(
            "Say \"sentry mode on\", lock the phone and put " +
            "it down. If someone picks it up and moves with " +
            "it while locked, xs alarms (switch below), " +
            "takes a front photo saved on this phone, logs " +
            "coarse location and notifies you. Disarm: " +
            "\"sentry off\", tap the cat, this switch, or " +
            "unlock the phone. 10-second grace after arming, " +
            "one alert per 5 minutes. Photo needs the camera " +
            "permission below; without it he still alarms " +
            "and logs, just no photo. Everything stays on " +
            "this phone unless you fill in your own Telegram " +
            "bot below. Multi-task: say several commands in " +
            "one breath — \"remind me to call Jack at 4, add " +
            "milk to shopping list, flashlight on and what " +
            "is 20 percent of 140\" — he runs them in order, " +
            "dangerous steps still ask your yes, \"stop\" " +
            "cancels the rest.",
            13f, Color.rgb(190, 215, 255)
        ))
        val sentryStatusView = label(
            "", 13f, Color.rgb(190, 215, 255))
        sentryStatus = sentryStatusView
        root.addView(sentryStatusView)
        root.addView(CheckBox(this).apply {
            text = "Sentry armed (motion guard while locked)"
            setTextColor(Color.rgb(190, 215, 255))
            isChecked = Prefs.sentryArmed(this@MainActivity)
            sentryArmBox = this
            setOnCheckedChangeListener { _, on ->
                Prefs.setSentryArmed(this@MainActivity, on)
                sendBroadcast(
                    Intent(OverlayService.ACTION_SENTRY_CHANGED)
                        .setPackage(packageName))
                toast(
                    if (on) {
                        "Sentry armed — lock the phone. " +
                            "Cat must be running to guard."
                    } else "Sentry off."
                )
                refreshSentryStatus()
            }
        })
        root.addView(CheckBox(this).apply {
            text = "Loud alarm on sentry trigger (30 seconds)"
            setTextColor(Color.rgb(190, 215, 255))
            isChecked = Prefs.sentryAlarm(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                Prefs.setSentryAlarm(this@MainActivity, on)
                refreshSentryStatus()
            }
        })
        root.addView(CheckBox(this).apply {
            text = "Front photo on sentry trigger (saved locally)"
            setTextColor(Color.rgb(190, 215, 255))
            isChecked = Prefs.sentryPhoto(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                Prefs.setSentryPhoto(this@MainActivity, on)
                refreshSentryStatus()
            }
        })
        root.addView(button(
            "Allow camera (sentry front photo)") {
            if (checkSelfPermission(Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                toast("Camera already allowed.")
            } else {
                requestPermissions(
                    arrayOf(Manifest.permission.CAMERA), 12)
            }
        })
        root.addView(button("Share last sentry photo") {
            val photo = Sentry.lastPhoto(this)
            if (photo == null) {
                toast("No sentry photo saved yet.")
            } else {
                try {
                    val uri = Uri.parse(
                        "content://${EyesFileProvider.AUTHORITY}" +
                            "/sentry/${photo.name}")
                    startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).apply {
                                type = "image/jpeg"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            },
                            "Share sentry photo"))
                } catch (_: Exception) {
                    toast("Could not open share sheet.")
                }
            }
        })
        root.addView(label(
            "Optional Telegram alert: your OWN bot token + " +
            "chat id, typed here only, stored on this phone, " +
            "never sent anywhere except Telegram when sentry " +
            "fires. Leave empty and alerts stay local. " +
            "Never paste a token in chat.",
            13f, Color.rgb(190, 215, 255)
        ))
        val tgTokenInput = EditText(this).apply {
            hint = "Telegram bot token (optional)"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(Prefs.telegramBotToken(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(140, 160, 200))
        }
        root.addView(tgTokenInput)
        val tgChatInput = EditText(this).apply {
            hint = "Telegram chat id (optional)"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(Prefs.telegramChatId(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(140, 160, 200))
        }
        root.addView(tgChatInput)
        root.addView(button("Save Telegram alert settings") {
            Prefs.setTelegramBotToken(
                this, tgTokenInput.text.toString())
            Prefs.setTelegramChatId(
                this, tgChatInput.text.toString())
            toast(
                if (Prefs.telegramBotToken(this).isBlank() ||
                    Prefs.telegramChatId(this).isBlank()
                ) {
                    "Telegram alert off — sentry stays local."
                } else {
                    "Telegram alert saved on this phone."
                }
            )
            refreshSentryStatus()
        })
        root.addView(CheckBox(this).apply {
            text = "Multi-task — several commands in one breath"
            setTextColor(Color.rgb(190, 215, 255))
            isChecked = Prefs.multiTaskOn(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                Prefs.setMultiTaskOn(this@MainActivity, on)
                refreshSentryStatus()
            }
        })

                root.addView(label(
            "Usage patterns — your usual apps", 16f,
            Color.WHITE))
        root.addView(label(
            "xs watches which app is in front (name only, " +
            "on this phone) and learns your routines: " +
            "opens by hour and weekday, how long you stay, " +
            "and what you open after what. Say \"my usual " +
            "apps\", \"what do i normally open now\" or " +
            "\"open my usual app\". At the usual time he " +
            "suggests the app and opens it only after your " +
            "yes — unless you switch auto-open on below. " +
            "Banking, wallet, password and authenticator " +
            "apps are never watched, suggested or opened. " +
            "Nothing leaves the phone. Watching needs " +
            "phone control (accessibility) on; allowing " +
            "usage access also lets him learn the last " +
            "7 days at once.",
            13f, Color.rgb(190, 215, 255)
        ))
        val usageStatusView = label(
            "", 13f, Color.rgb(190, 215, 255))
        usageStatus = usageStatusView
        root.addView(usageStatusView)
        fun usageCheck(
            text: String, checked: Boolean,
            save: (Boolean) -> Unit
        ) {
            root.addView(CheckBox(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked = checked
                setOnCheckedChangeListener { _, on ->
                    save(on)
                    refreshUsageStatus()
                }
            })
        }
        usageCheck(
            "Watch my apps to learn routines (local only)",
            Prefs.usageWatchOn(this)) {
            Prefs.setUsageWatchOn(this, it)
        }
        usageCheck(
            "Suggest my usual app at the usual time " +
                "(opens only after my yes)",
            Prefs.usageSuggestOn(this)) {
            Prefs.setUsageSuggestOn(this, it)
        }
        usageCheck(
            "Speak the suggestion (off = caption only)",
            Prefs.usageSuggestSpeak(this)) {
            Prefs.setUsageSuggestSpeak(this, it)
        }
        usageCheck(
            "Auto-open my usual app at the usual time " +
                "(no yes needed — off by default)",
            Prefs.usageAutoOpen(this)) {
            Prefs.setUsageAutoOpen(this, it)
            if (it) toast(
                "Auto-open ON: xs will open your usual " +
                    "app at its usual time.")
        }
        root.addView(button(
            "Allow usage access (learn last 7 days + " +
                "screen time)") {
            try {
                startActivity(
                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (_: Exception) {
                toast("Open Settings > Apps > Special " +
                    "access > Usage access, switch on " +
                    "xs phone cat.")
            }
        })
        root.addView(button(
            "Turn on phone control (watching + tap/type)") {
            try {
                startActivity(Intent(
                    Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                toast("Open Settings > Accessibility > " +
                    "Installed apps > xs phone control.")
            }
        })
        root.addView(button("Clear usage memory") {
            android.app.AlertDialog.Builder(this)
                .setTitle("Clear usage memory?")
                .setMessage(
                    "xs forgets your app habits, routines " +
                        "and sequences. This cannot be undone.")
                .setPositiveButton("Clear") { _, _ ->
                    UsagePatterns.clear(this)
                    toast("Usage memory cleared.")
                    refreshUsageStatus()
                }
                .setNegativeButton("Keep", null)
                .show()
        })


        root.addView(label(
            "Companion — unlock talk, scroll guard, plan",
            16f, Color.WHITE))
        root.addView(label(
            "When you unlock the phone, xs first tells " +
            "you new WhatsApp messages / Instagram reels " +
            "waiting (counts + senders, want to check?), " +
            "then greets you, " +
            "adds one useful thing (reminder, usual app, " +
            "battery, scroll total, German), asks what " +
            "you want to do and listens. Cooldown below " +
            "stops him talking on every unlock; nights " +
            "stay quiet. Scroll guard checks in kindly at " +
            "15 / 30 / 45 minutes straight on Instagram, " +
            "TikTok or YouTube (10 / 20 / 30 in focus) " +
            "and offers break, German, video idea or " +
            "snooze. Daily plan: 3 goals in the morning, " +
            "evening check, night recap with tomorrow's " +
            "first step. Learn-before-scroll gives a " +
            "German or Django bite when a scroll app " +
            "opens; money guard warns on shopping apps " +
            "with your weekly spend. Reel coach saves " +
            "ideas and writes hooks/captions; shop " +
            "helper compares prices; family reminds " +
            "birthdays and calls; health counts steps " +
            "and sleep; security warns on scam links " +
            "and checks permissions. All local, " +
            "nothing leaves the phone.",
            13f, Color.rgb(190, 215, 255)
        ))
        val companionStatusView = label(
            "", 13f, Color.rgb(190, 215, 255))
        companionStatus = companionStatusView
        root.addView(companionStatusView)
        fun companionCheck(
            text: String, checked: Boolean,
            save: (Boolean) -> Unit
        ) {
            root.addView(CheckBox(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked = checked
                setOnCheckedChangeListener { _, on ->
                    save(on)
                    refreshCompanionStatus()
                }
            })
        }
        companionCheck(
            "Talk when I unlock the phone",
            Prefs.unlockCompanionOn(this)) {
            Prefs.setUnlockCompanionOn(this, it)
        }
        companionCheck(
            "On unlock, tell new WhatsApp/Instagram " +
                "first (want to check?)",
            Prefs.unlockNotifCheckOn(this)) {
            Prefs.setUnlockNotifCheckOn(this, it)
        }
        val freqGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
        }
        val freqOptions = listOf(
            0 to "Greet every unlock",
            30 to "Greet at most every 30 minutes (default)",
            120 to "Greet at most every 2 hours",
            -1 to "Morning briefing only, no unlock talk"
        )
        for ((minutes, text) in freqOptions) {
            freqGroup.addView(RadioButton(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked =
                    Prefs.unlockGreetFreqMin(this@MainActivity) ==
                        minutes
                setOnClickListener {
                    Prefs.setUnlockGreetFreqMin(
                        this@MainActivity, minutes)
                    refreshCompanionStatus()
                }
            })
        }
        root.addView(freqGroup)
        companionCheck(
            "Proactive suggestion in the greeting " +
                "(reminder / usual app / battery / German)",
            Prefs.companionSuggestions(this)) {
            Prefs.setCompanionSuggestions(this, it)
        }
        companionCheck(
            "Scroll guard — 15/30/45 min kind check-ins",
            Prefs.scrollGuardOn(this)) {
            Prefs.setScrollGuardOn(this, it)
        }
        companionCheck(
            "Speak scroll nudges (off = caption only)",
            Prefs.scrollGuardVoice(this)) {
            Prefs.setScrollGuardVoice(this, it)
        }
        companionCheck(
            "Evening scroll report on heavy days",
            Prefs.scrollDailyReport(this)) {
            Prefs.setScrollDailyReport(this, it)
        }
        companionCheck(
            "Daily plan — 3 goals, evening check",
            Prefs.companionDailyPlan(this)) {
            Prefs.setCompanionDailyPlan(this, it)
        }
        companionCheck(
            "Mood tone — greetings match my mood",
            Prefs.companionMoodTone(this)) {
            Prefs.setCompanionMoodTone(this, it)
        }
        companionCheck(
            "Learn-before-scroll — German/Django bite",
            Prefs.companionLearnBeforeScroll(this)) {
            Prefs.setCompanionLearnBeforeScroll(this, it)
        }
        companionCheck(
            "Money guard — shopping app spend warning",
            Prefs.companionMoneyGuard(this)) {
            Prefs.setCompanionMoneyGuard(this, it)
        }
        companionCheck(
            "Prayer heads-up 10 minutes before",
            Prefs.companionPrayerNudge(this)) {
            Prefs.setCompanionPrayerNudge(this, it)
        }
        companionCheck(
            "Water + posture nudges (daytime)",
            Prefs.companionBodyNudges(this)) {
            Prefs.setCompanionBodyNudges(this, it)
        }
        companionCheck(
            "Night recap + tomorrow first step",
            Prefs.companionNightRecap(this)) {
            Prefs.setCompanionNightRecap(this, it)
        }
        companionCheck(
            "Reel coach — save ideas, hooks, captions",
            Prefs.companionReelCoach(this)) {
            Prefs.setCompanionReelCoach(this, it)
        }
        companionCheck(
            "Shop helper — price compare, should I buy",
            Prefs.companionShopHelper(this)) {
            Prefs.setCompanionShopHelper(this, it)
        }
        companionCheck(
            "Family — birthday + call reminders",
            Prefs.companionFamily(this)) {
            Prefs.setCompanionFamily(this, it)
        }
        companionCheck(
            "Health — steps, sleep log, workout coach",
            Prefs.companionHealth(this)) {
            Prefs.setCompanionHealth(this, it)
        }
        companionCheck(
            "Security — scam link + permission alerts",
            Prefs.companionSecurity(this)) {
            Prefs.setCompanionSecurity(this, it)
        }
        companionCheck(
            "Alive — moods, energy, jokes, yesterday " +
                "memory, praise, gentle when tired",
            Prefs.aliveOn(this)) {
            Prefs.setAliveOn(this, it)
        }
        companionCheck(
            "Quiet genius — proactive only at golden " +
                "moments (value score, max 3/day)",
            Prefs.quietGeniusOn(this)) {
            Prefs.setQuietGeniusOn(this, it)
        }
        companionCheck(
            "Money maker — daily shop lead + ready pitch",
            Prefs.aliveMoneyMaker(this)) {
            Prefs.setAliveMoneyMaker(this, it)
        }
        companionCheck(
            "Scroll swap — German/video/code streak",
            Prefs.aliveScrollSwap(this)) {
            Prefs.setAliveScrollSwap(this, it)
        }
        root.addView(label(
            "Automation — he does the steps, you say yes",
            16f, Color.WHITE))
        root.addView(label(
            "Max automation: voice routines (create / " +
            "run / list), research inside YouTube and " +
            "Instagram (open, search, tap, scroll, read " +
            "screen, summarise, save the idea), reply " +
            "drafts on new messages (he writes it, your " +
            "yes sends it — the code-masked message goes " +
            "to your own Gemini key for the draft), post " +
            "reminders, and a daily task queue he runs " +
            "in order. He does every step himself and " +
            "stops for your spoken yes only on send / " +
            "post / pay / delete. Research needs phone " +
            "control on; screen text is secret-masked " +
            "before any summary.",
            13f, Color.rgb(190, 215, 255)
        ))
        companionCheck(
            "Automation on (master switch)",
            Prefs.automationOn(this)) {
            Prefs.setAutomationOn(this, it)
        }
        companionCheck(
            "Routines — create and run by voice",
            Prefs.automationRoutines(this)) {
            Prefs.setAutomationRoutines(this, it)
        }
        companionCheck(
            "Auto-reply drafts — suggest reply, yes sends",
            Prefs.automationAutoReply(this)) {
            Prefs.setAutomationAutoReply(this, it)
        }
        companionCheck(
            "Research YouTube/Instagram + summarise + " +
                "save idea",
            Prefs.automationResearch(this)) {
            Prefs.setAutomationResearch(this, it)
        }
        companionCheck(
            "Post reminders — schedule posts by voice",
            Prefs.automationPostReminders(this)) {
            Prefs.setAutomationPostReminders(this, it)
        }
        companionCheck(
            "Daily task queue — add tasks, run in order",
            Prefs.automationTaskQueue(this)) {
            Prefs.setAutomationTaskQueue(this, it)
        }
        root.addView(label(
            "Voice: \"create routine called morning do " +
            "weather then briefing\", \"run routine " +
            "morning\", \"my routines\", \"research on " +
            "youtube black holes\", \"research on " +
            "instagram anime edits\", \"draft a reply\", " +
            "\"schedule post reel tomorrow at 6 pm\", " +
            "\"my posts\", \"add to queue open " +
            "whatsapp\", \"my queue\", \"run my " +
            "queue\", \"automation status\".",
            13f, Color.rgb(190, 215, 255)
        ))
        root.addView(button(
            "Allow activity permission (step counting)") {
            if (Build.VERSION.SDK_INT >= 29) {
                requestPermissions(
                    arrayOf(Manifest.permission
                        .ACTIVITY_RECOGNITION), 77)
            } else {
                toast("Steps work without permission " +
                    "on this Android version.")
            }
        })
        root.addView(label(
            "Voice: \"day plan\", \"alive status\", " +
            "\"quiet genius on\", \"scroll swap\", " +
            "\"log german 10 minutes\", \"money lead\", " +
            "\"money pitch\", \"remember promise …\", " +
            "\"my promises\", \"price of … is …\", " +
            "\"people memory\", \"yesterday recap\", " +
            "\"scroll report\", \"my goals are …\", " +
            "\"daily plan\", \"evening check\", \"night " +
            "recap\", \"save reel idea …\", \"reel coach\", " +
            "\"compare prices for …\", \"family today\", " +
            "\"health status\", \"i slept 7 hours\", " +
            "\"scam check …\", \"security status\", " +
            "\"snooze scroll\".",
            13f, Color.rgb(190, 215, 255)
        ))

        root.addView(label(
            "Offline-first — internet only for research",
            16f, Color.WHITE))
        root.addView(label(
            "Local commands never need internet: time, " +
            "battery, flashlight, apps, timers, notes, " +
            "shopping, money diary, calculator, spell, " +
            "dictionary, jokes, facts, German, cached " +
            "prayer + weather, music, phone control, " +
            "sentry, multi-task, usual apps, memory. " +
            "Internet is only for research + learning: " +
            "hard questions, fresh news/prices, unknown " +
            "translations, eyes. Offline, those queue and " +
            "he answers them automatically when internet " +
            "returns; recent answers are cached on-phone " +
            "and reused. Say \"offline status\", " +
            "\"research queue\", \"offline mode on/off\", " +
            "\"tell me a joke\". Note: hearing your voice " +
            "uses Google's recognizer — download offline " +
            "English in phone speech settings for full " +
            "offline hearing; voice is Gemini cloud, " +
            "Edge Andrew fallback.",
            13f, Color.rgb(190, 215, 255)
        ))
        val offlineStatusView = label(
            "", 13f, Color.rgb(190, 215, 255))
        offlineStatus = offlineStatusView
        root.addView(offlineStatusView)
        fun offlineCheck(
            text: String, checked: Boolean,
            save: (Boolean) -> Unit
        ) {
            root.addView(CheckBox(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked = checked
                setOnCheckedChangeListener { _, on ->
                    save(on)
                    refreshOfflineStatus()
        refreshCompanionStatus()
                }
            })
        }
        offlineCheck(
            "Offline mode (force local only, queue research)",
            Prefs.offlineMode(this)) {
            Prefs.setOfflineMode(this, it)
        }
        offlineCheck(
            "Queue research questions offline, answer " +
                "when internet returns",
            Prefs.queueResearch(this)) {
            Prefs.setQueueResearch(this, it)
        }
        offlineCheck(
            "Reuse cached answers offline",
            Prefs.answerCacheOn(this)) {
            Prefs.setAnswerCacheOn(this, it)
        }
        root.addView(button("Clear research queue") {
            val n = Offline.clearQueue(this)
            toast("Cleared $n queued question(s).")
            refreshOfflineStatus()
        })
        root.addView(button("Clear cached answers") {
            Offline.clearCache(this)
            toast("Cached answers cleared.")
            refreshOfflineStatus()
        })

        root.addView(label("How he listens", 16f, Color.WHITE))
        root.addView(label(
            "Bixby-like Nova wake is the new default: a small " +
            "offline ear hears only \"Nova\" (screen on or off), " +
            "then he listens for your command — like Bixby, but " +
            "normal apps cannot use Samsung's wake chip, so this " +
            "uses more battery than Bixby and the mic dot shows. " +
            "Download the wake model once below (41 MB, Wi-Fi); " +
            "until then he listens for \"Nova\" the old way, " +
            "screen on only. Audio for wake detection never " +
            "leaves this phone and is never saved.",
            13f, Color.rgb(190, 215, 255)))
        val modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val modeOptions = listOf(
            Prefs.ListenMode.BIXBY_WAKE to
                "Bixby-like \"Nova\" wake (default) — offline " +
                "keyword spotting, screen on or off (toggle " +
                "below). Say \"Nova\", hear the chime, say the " +
                "command. Pauses: tap him, say \"sleep\", while " +
                "he speaks, battery 10% or less screen-on / 20% " +
                "or less screen-off unplugged. Less battery " +
                "than Always hear, more than Bixby's chip.",
            Prefs.ListenMode.ALWAYS_HEAR to
                "Always hear — just talk, no wake word. " +
                "He listens the whole time your screen is on (rings " +
                "pulse, 5-second watchdog restarts him if a listen " +
                "ever dies; no idle stop). Only stops: screen off, " +
                "tap him to pause (tap again to resume), say " +
                "\"sleep\" for 5 minutes, while he is speaking, or " +
                "battery 10% or less unplugged. Mic beep muted. " +
                "Most battery + he may answer TV/people — the " +
                "paused \"Only my voice\" gate cannot filter TV yet.",
            Prefs.ListenMode.WAKE_X to
                "Wake word \"x\" — he still listens whenever the " +
                "screen is on, but only phrases starting with x " +
                "(or xs) count. Same stops as above, beep muted.",
            Prefs.ListenMode.TAP_ONLY to
                "Tap only (zero idle battery, mic opens only on tap)"
        )
        val currentMode = Prefs.listenMode(this)
        for ((mode, text) in modeOptions) {
            modeGroup.addView(RadioButton(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked = mode == currentMode
                setOnClickListener {
                    Prefs.setListenMode(this@MainActivity, mode)
                    sendBroadcast(
                        Intent(OverlayService.ACTION_WAKE_CHANGED).setPackage(packageName)
                    )
                    toast(
                        when (mode) {
                            Prefs.ListenMode.BIXBY_WAKE ->
                                if (NovaWake.isInstalled(this@MainActivity))
                                    "Bixby wake on. Say \"Nova\"."
                                else "Bixby wake on — download the " +
                                    "wake model below for offline ears."
                            Prefs.ListenMode.ALWAYS_HEAR ->
                                "Always hear on — just talk to him."
                            Prefs.ListenMode.WAKE_X ->
                                "Wake word x on. Say \"x, open WhatsApp\"."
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
        root.addView(button("Test hearing") {
            if (!Settings.canDrawOverlays(this)) {
                toast("Allow floating first (step 2), then test.")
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
            "Download Nova wake model (~41 MB, Wi-Fi)") {
            downloadWakeModel()
        }
        wakeDownloadButton = downloadBtn
        root.addView(downloadBtn)
        root.addView(button("Delete wake model (free the space)") {
            NovaWake.deleteModel(this)
            sendBroadcast(
                Intent(OverlayService.ACTION_WAKE_CHANGED)
                    .setPackage(packageName))
            toast("Wake model deleted. Bixby wake falls back " +
                "to screen-on listening for \"Nova\".")
            refreshWakeStatus()
        })
        root.addView(CheckBox(this).apply {
            text = "Hear \"Nova\" with screen off (like Bixby; " +
                "more battery, pauses at 20% unplugged)"
            setTextColor(Color.rgb(190, 215, 255))
            isChecked = Prefs.wakeScreenOff(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                Prefs.setWakeScreenOff(this@MainActivity, on)
                sendBroadcast(
                    Intent(OverlayService.ACTION_WAKE_CHANGED)
                        .setPackage(packageName))
                toast(if (on) "Screen-off Nova wake on."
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
                "say Nova clear and close",
            1 to "Normal (default)",
            2 to "High — catches quiet/far Nova, " +
                "more false wakes"
        ).forEach { (level, text) ->
            sensGroup.addView(RadioButton(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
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

        root.addView(label("Teach xs my voice (experimental)", 16f, Color.WHITE))
        val voiceStatusView = label("", 13f, Color.rgb(190, 215, 255))
        voiceStatus = voiceStatusView
        root.addView(voiceStatusView)
        root.addView(button("Teach xs my voice (3 short samples)") {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                toast("Allow microphone first (step 2).")
            } else {
                enrollVoice()
            }
        })
        val onlyBox = CheckBox(this).apply {
            text = "Only my voice — PAUSED on this phone. " +
                "Checking your voice beside speech recognition " +
                "fights for the S9 microphone and broke hearing, " +
                "so xs answers any clear voice for now. Teaching " +
                "above still saves your voiceprint for later."
            setTextColor(Color.rgb(190, 215, 255))
            isChecked = false
            isEnabled = false
        }
        onlyVoiceBox = onlyBox
        root.addView(onlyBox)
        root.addView(button("Forget my voice") {
            Prefs.clearVoicePrint(this)
            onlyBox.isChecked = false
            refreshVoiceStatus()
            toast("Voiceprint deleted from this phone.")
        })
        root.addView(label(
            "Honest notes: Bixby wake keeps the mic open but " +
            "the offline decoder only runs when there is sound " +
            "(energy gate), so silence is cheap; speech/TV wakes " +
            "the decoder and can false-trigger — sensitivity " +
            "Low helps. It is NOT Samsung's wake chip (normal " +
            "apps cannot use it), so battery cost is real, " +
            "especially screen-off all night unplugged (it " +
            "pauses at 20%). Always-hear is the hungriest: " +
            "recognizer loop while screen on, beep muted, " +
            "green mic dot shows — Android privacy indicator, " +
            "cannot be hidden. " +
            "Voice recognition is a simple pitch/timbre " +
            "voiceprint stored only on this phone — NOT security. " +
            "The live gate is paused because parallel mic capture " +
            "conflicts with speech recognition on the S9; no " +
            "voice-check caption or capture runs while he listens. " +
            "Whatever listening mode you pick here sticks.",
            13f, Color.GRAY
        ))

        root.addView(label("Learning — he remembers you (Siri-like)", 16f, Color.WHITE))
        root.addView(label(
            "After each chat he saves durable facts, preferences, " +
            "routines and corrections on this phone only, and uses " +
            "them in answers. He also learns command aliases when " +
            "you correct him (\"no, open X\") and your favourite " +
            "apps/times from use. Secrets are NEVER stored — " +
            "passwords, keys, cards and codes are refused. " +
            "Say \"what do you remember\" or \"forget that\" anytime.",
            13f, Color.rgb(190, 215, 255)
        ))
        root.addView(CheckBox(this).apply {
            text = "Learning on — remember facts about me"
            setTextColor(Color.rgb(190, 215, 255))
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
                    "Deletes everything xs learned about you " +
                        "(facts, preferences, routines, aliases) " +
                        "and your remember-notes. Voiceprint stays."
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
            "Nova abilities, no key needed: \"what time is it\", " +
            "\"weather\" / \"weather tomorrow\" (Tangier), \"battery\", " +
            "\"timer 5 minutes\", \"remind me in 10 minutes to …\", " +
            "\"my reminders\", \"cancel timer\", \"set an alarm for " +
            "7 am\" (clock app), \"what is 12 times 8\", " +
            "\"10 kilometers in miles\", \"stop\" cuts him off. " +
            "Morning first unlock: weather + reminders, once a day. " +
            "Low battery: he warns you once.",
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
                        toast("Open Settings → Apps → xs → Alarms and reminders.")
                    }
                }
            })
        }

        root.addView(label("Free talk — talk like a human", 16f, Color.WHITE))
        root.addView(label(
            "Chat and questions get natural conversation: a few " +
            "sentences, light humour, opinions, follow-up " +
            "questions, stories and advice like bro — not robotic " +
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
                "Human (default) — free-talk conversation, " +
                "2-5 sentences, warm and natural.",
            Prefs.ReplyStyle.SHORT to
                "Short — quick 1-3 sentence answers, verdict first."
        )
        val currentReply = Prefs.replyStyle(this)
        for ((style, text) in replyOptions) {
            replyGroup.addView(RadioButton(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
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
            "xs learns YOUR accent: every correction " +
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
                    "Deletes every heard → meant phrase xs " +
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
            "(US) and rotates English (UK) → Arabic (Morocco) " +
            "→ French only when he clearly heard speech but " +
            "matched nothing; silence never rotates it.",
            13f, Color.GRAY
        ))
        val langGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
        }
        val currentLang = Prefs.listenLanguage(this)
        for (lang in Prefs.ListenLanguage.values()) {
            langGroup.addView(RadioButton(this).apply {
                text = lang.label
                setTextColor(Color.rgb(190, 215, 255))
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
            "Dangerous steps — send, delete, pay, install, " +
            "uninstall, allow — always ask your spoken yes. " +
            "\"Stop\" cancels anytime. Needs phone control " +
            "on + your Gemini key. Say \"what can you do\" " +
            "for the command list.",
            13f, Color.rgb(190, 215, 255)
        ))
        root.addView(CheckBox(this).apply {
            text = "Agent mode — plan and do unknown commands"
            setTextColor(Color.rgb(190, 215, 255))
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
            "deeper Hydrogen thinking. Balanced (default): " +
            "MEDIUM thinking, hard questions deeper + a critic " +
            "self-check pass before he speaks. Max smart: HIGH " +
            "thinking + critic on every hard question — " +
            "smartest, slowest, most free quota. Fast: LOW " +
            "thinking, quick answers, hard questions still " +
            "think deeper but no critic. Current-fact questions " +
            "(news, scores, weather) are grounded in live data " +
            "first; price/latest asks open a web search instead " +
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
                setTextColor(Color.rgb(190, 215, 255))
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
            setTextColor(Color.rgb(190, 215, 255))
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
                setTextColor(Color.rgb(190, 215, 255))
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
                    "Deletes every good/bad-answer lesson xs " +
                        "learned. Learned memory stays.")
                .setPositiveButton("Clear") { _, _ ->
                    SmartBrain.clearLessons(this)
                    refreshSmartStatus()
                    toast("Feedback lessons cleared.")
                }
                .setNegativeButton("Keep", null)
                .show()
        })

        root.addView(label("3) His voice", 16f, Color.WHITE))
        root.addView(label(
            "Voice chain, simple: Gemini cloud first " +
            "(the perfect voice, uses your free quota), " +
            "Edge Andrew fallback (free, no quota), " +
            "phone voice last emergency only. No " +
            "downloads, no mode picker.",
            13f, Color.rgb(190, 215, 255)))
        root.addView(label("Gemini cloud voice (first)", 15f, Color.WHITE))
        val cloudLabels = listOf(
            "Charon — deep male (default)",
            "Puck — lighter, playful"
        )
        val cloudSpinner = Spinner(this)
        cloudSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, cloudLabels
        )
        cloudSpinner.setSelection(
            GeminiTts.VOICES.indexOf(Prefs.cloudVoiceName(this)).coerceAtLeast(0)
        )
        cloudSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?, view: View?, position: Int, id: Long
            ) {
                GeminiTts.VOICES.getOrNull(position)?.let {
                    Prefs.setCloudVoiceName(this@MainActivity, it)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        root.addView(cloudSpinner)
        root.addView(button("Test Gemini voice") {
            val key = Prefs.geminiKey(this)
            if (key.isBlank()) {
                toast("Save your Gemini key first (step 1).")
            } else {
                toast("Asking Gemini for his voice…")
                cloudTts.speak(
                    apiKey = key,
                    voiceName = Prefs.cloudVoiceName(this),
                    text = VoiceHelper.SAMPLE,
                    onStart = {},
                    onDone = {},
                    onFallback = { _, why ->
                        toast("Gemini voice failed — $why. " +
                            "Edge Andrew is the fallback.")
                    }
                )
            }
        })

        root.addView(label("Edge Andrew fallback (free, no key)", 15f, Color.WHITE))
        // Must stay in the same order as EdgeTts.VOICES.
        val edgeLabels = listOf(
            "Andrew — warm male (default)",
            "Christopher — deep male",
            "Eric — warm male",
            "Roger — lively, strong male",
            "Guy — strong male"
        )
        val edgeSpinner = Spinner(this)
        edgeSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, edgeLabels
        )
        edgeSpinner.setSelection(
            EdgeTts.VOICES.indexOf(Prefs.edgeVoiceName(this)).coerceAtLeast(0)
        )
        edgeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?, view: View?, position: Int, id: Long
            ) {
                EdgeTts.VOICES.getOrNull(position)?.let {
                    Prefs.setEdgeVoiceName(this@MainActivity, it)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        root.addView(edgeSpinner)
        root.addView(button("Test Edge voice") {
            toast("Asking Edge for his voice…")
            edgeTts.speak(
                voiceName = Prefs.edgeVoiceName(this),
                text = VoiceHelper.SAMPLE,
                onStart = {},
                onDone = {},
                onFallback = { _, why ->
                    toast("Edge voice failed — $why. " +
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

        root.addView(label("Nova — wake name, hearing, health", 16f, Color.WHITE))
        root.addView(label(
            "His phone name is Nova now: say \"Nova, open WhatsApp\" — " +
            "anything after Nova is the command. Bare \"Nova\" " +
            "gets \"Yes, Isaac?\" then he listens. Siri / x / xs " +
            "still work as aliases. He is Nova, xs your blue cat. " +
            "PC cat is Nova too.",
            13f, Color.rgb(190, 215, 255)))
        val nameInput = EditText(this).apply {
            hint = "Assistant name"
            setText(Prefs.assistantName(this@MainActivity))
            setTextColor(Color.WHITE)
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
            setTextColor(Color.WHITE)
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
            setTextColor(Color.WHITE)
            isChecked = Prefs.noiseGate(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                Prefs.setNoiseGate(this@MainActivity, on)
            }
        })
        val healthView = label("", 13f, Color.rgb(190, 215, 255))
        fun refreshHealth() {
            val lastCheck = Prefs.lastUpdateCheckAt(this)
            healthView.text = "Health: voice Gemini " +
                "cloud -> Edge Andrew -> phone emergency" +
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
                startActivity(Intent.createChooser(send, "Share xs health log"))
            } catch (_: Exception) {
                toast("No app to share with.")
            }
        })
        root.addView(button("Check for update (GitHub builds)") {
            Prefs.setLastUpdateCheckAt(this, System.currentTimeMillis())
            refreshHealth()
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(
                    "https://github.com/mustaph333/ai-bot/actions")))
                toast("Newest green build = latest xs. Install " +
                    "over old; key and settings stay.")
            } catch (_: Exception) {
                toast("Open github.com/mustaph333/ai-bot/actions")
            }
        })

        root.addView(label("4) Cat on / off", 16f, Color.WHITE))
        root.addView(button("Start floating cat") {
            if (!Settings.canDrawOverlays(this)) {
                toast("Allow floating first (step 2).")
            } else {
                startForegroundService(Intent(this, OverlayService::class.java))
                toast("xs is out. Tap him and talk.")
                moveTaskToBack(true)
            }
        })
        root.addView(button("Stop floating cat") {
            stopService(Intent(this, OverlayService::class.java))
            toast("xs is sleeping. Start him again anytime.")
        })

        root.addView(label(
            "Notes he remembers: say \"remember ...\" to him.\n" +
            "He never asks for passwords, keys in chat, cards or seed words.",
            13f, Color.GRAY
        ))

        setContentView(ScrollView(this).apply { addView(root) })
        tts = TextToSpeech(this, this)
    }

    override fun onResume() {
        super.onResume()
        refreshControlStatus()
        refreshNotifStatus()
        refreshEyesStatus()
        refreshWakeStatus()
        refreshVoiceStatus()
        refreshMemoryStatus()
        refreshJarvisStatus()
        refreshJarvis2Status()
        refreshSentryStatus()
        refreshUsageStatus()
        refreshOfflineStatus()
    }

    private fun refreshSentryStatus() {
        val view = sentryStatus ?: return
        sentryArmBox?.isChecked = Prefs.sentryArmed(this)
        val cameraOk = checkSelfPermission(
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val last = Prefs.sentryLastAlertAt(this)
        val lastText = if (last > 0) {
            val mins = (System.currentTimeMillis() - last) / 60000
            if (mins < 1) "just now" else "$mins min ago"
        } else "never"
        view.text = "Sentry: " +
            (if (Prefs.sentryArmed(this)) "ARMED" else "off") +
            ", alarm " +
            (if (Prefs.sentryAlarm(this)) "on" else "off") +
            ", photo " +
            (if (!Prefs.sentryPhoto(this)) "off"
             else if (cameraOk) "ready"
             else "needs camera permission") +
            ", Telegram " +
            (if (Prefs.telegramBotToken(this).isNotBlank() &&
                Prefs.telegramChatId(this).isNotBlank()
            ) "set up" else "local only") +
            ", last alert $lastText" +
            ", multi-task " +
            (if (Prefs.multiTaskOn(this)) "on" else "off") + "."
    }

    private fun refreshUsageStatus() {
        val view = usageStatus ?: return
        view.text = UsagePatterns.statusLine(this)
    }

    private fun refreshCompanionStatus() {
        val view = companionStatus ?: return
        view.text = XsCompanion.statusLine(this) + "\n" +
            XsCompanion.planLine(this) + "\n" +
            Alive.settingsLine(this) + "\n" +
            Automation.statusLine(this)
    }

    private fun refreshOfflineStatus() {
        val view = offlineStatus ?: return
        view.text = Offline.statusLine(this) +
            "\nWorks offline: " +
            Offline.OFFLINE_COMMANDS.joinToString(", ") + "."
    }

    private fun refreshJarvis2Status() {
        val view = jarvis2Status ?: return
        val (spent, _) = Jarvis2.moneyWeek(this)
        view.text = "Wave 2: prayer " +
            (if (Prefs.jarvis2Prayer(this)) "on" else "off") +
            ", usage access " +
            (if (Jarvis2.hasUsageAccess(this)) "granted"
             else "needed for screen time") +
            ", brightness " +
            (if (Jarvis2.canWriteSettings(this)) "allowed"
             else "permission needed") +
            ", health reminders " +
            (if (Prefs.jarvis2Health(this)) "on" else "off") +
            ", shopping ${Jarvis2.shopping(this).size} items" +
            ", spent this week " +
            "${LocalAbilities.formatNumber(spent)} dirham" +
            ", SOS " +
            (if (Prefs.sosNumber(this).isBlank()) "no number"
             else "saved") + "."
    }

    private fun refreshControlStatus() {
        val view = controlStatus ?: return
        view.text = if (XsAccessibilityService.isEnabled(this)) {
            "Phone control: ON. Say \"tap …\", \"type …\", " +
                "\"scroll down\", \"read screen\", or \"send " +
                "WhatsApp to <name> saying <message>\"."
        } else {
            "Phone control: OFF. He can open apps, but cannot " +
                "tap or type inside them yet."
        }
    }

    private fun refreshNotifStatus() {
        val view = notifStatus ?: return
        val snoozeLeft = Prefs.notifSnoozeUntil(this) -
            System.currentTimeMillis()
        view.text = when {
            !XsNotificationListener.isEnabled(this) ->
                "Message alerts: OFF. He cannot see WhatsApp/" +
                    "Instagram notifications yet."
            snoozeLeft > 0 ->
                "Message alerts: ON, snoozed " +
                    "${(snoozeLeft / 60000).coerceAtLeast(1)} more min."
            else ->
                "Message alerts: ON. New messages get announced " +
                    "with reply / open / ignore."
        }
    }

    private fun refreshEyesStatus() {
        val view = eyesStatus ?: return
        val camera = Prefs.eyesCameraOn(this)
        val screen = Prefs.eyesScreenOn(this)
        view.text = when {
            !camera && !screen ->
                "Eyes: OFF. He cannot look at photos or screens."
            Prefs.geminiKey(this).isBlank() ->
                "Eyes: need your Gemini key (step 1) to look."
            else ->
                "Eyes: ON" +
                    (if (camera) " camera" else "") +
                    (if (screen) " + screen" else "") +
                    ". Say \"what is this\" or " +
                    "\"explain this screen\"." +
                    (if (screen &&
                        !XsAccessibilityService.isEnabled(this)
                    ) " Screen eyes also need phone control ON."
                    else "")
        }
    }

    private fun refreshJarvisStatus() {
        val view = jarvisStatus ?: return
        val locOk = checkSelfPermission(
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val callOk = checkSelfPermission(
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED
        val subs = Jarvis.subscriptions(this).size
        val queued = Jarvis.pcQueue(this).size
        view.text = "Jarvis: briefing " +
            (if (Prefs.jarvisBriefing(this)) "on" else "off") +
            ", money guard " +
            (if (Prefs.jarvisMoney(this)) "on" else "off") +
            " ($subs subscriptions tracked), calls " +
            (if (callOk) "can answer" else "permission needed") +
            ", location " +
            (if (locOk) {
                if (Prefs.hasHome(this)) "home saved"
                else "allowed, say \"set home here\" at home"
            } else "permission needed") +
            ", PC " +
            (if (Prefs.pcIp(this).isBlank()) {
                "no address yet"
            } else Prefs.pcIp(this)) +
            (if (queued > 0) ", $queued queued" else "") + "."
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

    private fun refreshVoiceStatus() {
        val view = voiceStatus ?: return
        view.text = if (Prefs.hasVoicePrint(this))
            "Your voice is taught and saved. \"Only my voice\" " +
                "is paused (S9 mic conflict), so it does not " +
                "filter voices yet."
        else
            "Not taught yet. Tap the button and say the sentence " +
                "3 times, normal voice, phone in hand."
        onlyVoiceBox?.isChecked = false
        onlyVoiceBox?.isEnabled = false
    }

    /** 3-sample enrollment. Overlay listening is paused meanwhile
     *  so the recognizer and recorder do not fight over the mic. */
    private fun enrollVoice() {
        val phrases = listOf(
            "Sample 1 of 3: say \"Hey x, open WhatsApp for me\"",
            "Sample 2 of 3: say \"What is the weather today, x?\"",
            "Sample 3 of 3: say \"Remember to buy bread tomorrow\""
        )
        Prefs.setEnrollPauseUntil(this, System.currentTimeMillis() + 60000L)
        sendBroadcast(Intent(OverlayService.ACTION_WAKE_CHANGED).setPackage(packageName))
        voiceStatus?.text = "Get ready…"
        Thread {
            val samples = mutableListOf<VoicePrint.Features>()
            for (prompt in phrases) {
                mainHandler.post {
                    voiceStatus?.text = "$prompt\nRecording in 1 second…"
                    toast(prompt)
                }
                Thread.sleep(1200)
                mainHandler.post { voiceStatus?.text = "$prompt\nRecording NOW — speak." }
                VoicePrint.recordSample(3.5f)?.let { samples.add(it) }
                Thread.sleep(600)
            }
            val avg = VoicePrint.average(samples)
            mainHandler.post {
                Prefs.setEnrollPauseUntil(this@MainActivity, 0L)
                sendBroadcast(
                    Intent(OverlayService.ACTION_WAKE_CHANGED).setPackage(packageName))
                if (avg != null && samples.size >= 2) {
                    Prefs.setVoicePrint(this@MainActivity, avg.serialize())
                    toast("Voice taught (${samples.size} samples) and saved. " +
                        "Live voice gate stays paused on this phone.")
                } else {
                    toast("Could not hear you clearly — try again, " +
                        "closer to the phone, quiet room.")
                }
                refreshVoiceStatus()
            }
        }.start()
    }

    /** One-time 41 MB offline wake model download (Wi-Fi).
     *  Verified by size + SHA-256 in NovaWake; progress here. */
    private fun downloadWakeModel() {
        val btn = wakeDownloadButton
        btn?.isEnabled = false
        wakeModelStatus?.text =
            "Downloading wake model… keep Wi-Fi on."
        Thread {
            try {
                NovaWake.download(this) { pct ->
                    mainHandler.post {
                        wakeModelStatus?.text =
                            "Downloading wake model… $pct%"
                    }
                }
                mainHandler.post {
                    btn?.isEnabled = true
                    toast("Wake model installed. Say \"Nova\".")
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
        val mode = when (Prefs.listenMode(this)) {
            Prefs.ListenMode.BIXBY_WAKE ->
                if (NovaWake.isInstalled(this))
                    "Bixby-like Nova wake (offline" +
                        (if (Prefs.wakeScreenOff(this))
                            ", screen off too" else ", screen on") +
                        ")"
                else "Bixby-like Nova wake (model missing — " +
                    "fallback, screen on)"
            Prefs.ListenMode.ALWAYS_HEAR -> "always hear (just talk)"
            Prefs.ListenMode.WAKE_X -> "wake word x"
            else -> "tap only (listening OFF)"
        }
        wakeModelStatus?.text =
            if (NovaWake.isInstalled(this))
                "Wake model: installed " +
                    "(${NovaWake.installedSizeMb(this)} MB on phone, " +
                    "offline, free). Say \"Nova\" — chime, then command."
            else
                "Wake model: NOT downloaded yet. Tap Download " +
                    "(~41 MB, Wi-Fi once). Until then Bixby wake " +
                    "uses the old recognizer loop, screen on only."
        wakeDownloadButton?.text =
            if (NovaWake.isInstalled(this))
                "Wake model installed — download again"
            else "Download Nova wake model (~41 MB, Wi-Fi)"
        val err = Prefs.wakeError(this)
        view.text = "Hearing status: $mode. " +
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
        // Show Isaac's saved pick, else the best-scoring voice (first in list).
        val saved = Prefs.voiceName(this)
        val index = voices.indexOfFirst { it.name == saved }.takeIf { it >= 0 } ?: 0
        voiceTouched = false
        spinner.setSelection(index)
        VoiceHelper.apply(engine, saved)
    }

    override fun onDestroy() {
        cloudTts.stop()
        if (::edgeTts.isInitialized) edgeTts.stop()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    private fun label(text: String, size: Float, color: Int): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            setPadding(0, 24, 0, 8)
        }

    private fun button(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setOnClickListener { onClick() }
        }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
