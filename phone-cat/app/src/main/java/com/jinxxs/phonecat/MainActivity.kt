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
    private val cloudTts = GeminiTts(Handler(Looper.getMainLooper()))
    private lateinit var edgeTts: EdgeTts
    private lateinit var googleTts: GoogleTts
    private lateinit var kokoroTts: KokoroTts

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        edgeTts = EdgeTts(this, Handler(Looper.getMainLooper()))
        googleTts = GoogleTts(this, Handler(Looper.getMainLooper()))
        kokoroTts = KokoroTts(this, Handler(Looper.getMainLooper()))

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

        root.addView(label("How he listens for \"xs\"", 16f, Color.WHITE))
        val modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val modeOptions = listOf(
            Prefs.ListenMode.TAP_ONLY to
                "Tap only (zero idle battery, mic opens only on tap)",
            Prefs.ListenMode.LOW_BATTERY to
                "Low-battery always listen for \"xs\" (default — " +
                "screen on only, pauses at 25% battery unless charging, " +
                "mic beep muted, online recognizer)",
            Prefs.ListenMode.ALWAYS to
                "Always listen for \"xs\" (fastest reaction, most battery)"
        )
        val currentMode = Prefs.listenMode(this)
        for ((mode, text) in modeOptions) {
            modeGroup.addView(RadioButton(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked = mode == currentMode
                setOnClickListener {
                    Prefs.setListenMode(this@MainActivity, mode)
                    // Tell the running cat (if any) to apply the new mode.
                    sendBroadcast(
                        Intent(OverlayService.ACTION_WAKE_CHANGED).setPackage(packageName)
                    )
                    toast(
                        when (mode) {
                            Prefs.ListenMode.TAP_ONLY ->
                                "Tap-only. Tap him to talk."
                            Prefs.ListenMode.LOW_BATTERY ->
                                "Low-battery always-listen on, beep muted. Say \"xs\" while the screen is on."
                            Prefs.ListenMode.ALWAYS ->
                                "Always-listen on. Tap-to-talk still works."
                        }
                    )
                }
            })
        }
        root.addView(modeGroup)
        val wakeStatusView = label("", 13f, Color.rgb(190, 215, 255))
        wakeStatus = wakeStatusView
        root.addView(wakeStatusView)
        root.addView(button("Test wake — say \"xs\"") {
            if (!Settings.canDrawOverlays(this)) {
                toast("Allow floating first (step 2), then test wake.")
            } else {
                startForegroundService(
                    Intent(this, OverlayService::class.java)
                        .setAction(OverlayService.ACTION_TEST_WAKE)
                )
                toast("Listening… say \"xs\" now.")
                moveTaskToBack(true)
            }
        })
        root.addView(label(
            "Honest battery note: there is no free magic wake word like " +
            "\"Hey Google\" — that uses a special chip normal apps cannot. " +
            "Low-battery always-listen is the cheap version and the " +
            "default: screen-on only, pauses at 25% battery unless " +
            "charging, mic restarts 0.8s after each listen so \"xs\" is " +
            "caught fast (a bit more battery — that is the honest trade). " +
            "It uses the ONLINE recognizer: the old offline preference " +
            "silently broke wake when no offline English model was " +
            "downloaded, while tap-to-talk still worked. " +
            "No beep: xs mutes the system + notification streams for 1 " +
            "second around each mic start/end and restores them exactly " +
            "(ringtone is never touched, so calls still ring). Android's " +
            "green mic dot still shows while he listens — that privacy " +
            "indicator cannot be hidden. Whatever you pick here sticks. " +
            "In both listen modes he pauses while he talks/thinks, after " +
            "opening an app, and while the screen is off.",
            13f, Color.GRAY
        ))

        root.addView(label("3) His voice", 16f, Color.WHITE))
        val voiceModeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val voiceModeOptions = listOf(
            Prefs.VoiceMode.KOKORO to
                "Kokoro offline voice (Fenrir) — natural deep male, " +
                "works with NO internet, no key, no quota. One-time " +
                "download below (~126 MB, use Wi-Fi). Until downloaded " +
                "he uses Edge Andrew, then Google, then phone voice.",
            Prefs.VoiceMode.EDGE to
                "Edge voice (free) — deep Microsoft neural voice, no key, " +
                "no quota. Needs internet; if Edge is unreachable he uses the " +
                "free Google voice, then phone voice. " +
                "Unofficial service, Microsoft may change it.",
            Prefs.VoiceMode.CLOUD to
                "Cloud voice (Gemini) — deep and natural, like the sample. " +
                "Uses your free Gemini quota + internet; when quota runs out " +
                "he falls back to the free Edge voice, then Google voice, " +
                "then phone voice.",
            Prefs.VoiceMode.PHONE to
                "Phone voice — built into the phone, free and offline, quality depends on the phone."
        )
        val currentVoiceMode = Prefs.voiceMode(this)
        for ((mode, text) in voiceModeOptions) {
            voiceModeGroup.addView(RadioButton(this).apply {
                this.text = text
                setTextColor(Color.rgb(190, 215, 255))
                isChecked = mode == currentVoiceMode
                setOnClickListener {
                    Prefs.setVoiceMode(this@MainActivity, mode)
                    toast(
                        when (mode) {
                            Prefs.VoiceMode.KOKORO ->
                                "Kokoro Fenrir on. Download his voice below if needed."
                            Prefs.VoiceMode.EDGE ->
                                "Edge voice on. Tap Test Edge voice to hear him."
                            Prefs.VoiceMode.CLOUD ->
                                "Cloud voice on. Tap Test cloud voice to hear him."
                            Prefs.VoiceMode.PHONE -> "Phone voice on."
                        }
                    )
                }
            })
        }
        root.addView(voiceModeGroup)

        root.addView(label("Kokoro offline voice — Fenrir", 15f, Color.WHITE))
        val kokoroStatus = label(
            if (KokoroTts.isInstalled(this))
                "Fenrir is downloaded (${KokoroTts.installedSizeMb(this)} MB). " +
                    "He works offline now."
            else
                "Not downloaded yet. One-time ~126 MB download " +
                    "(~181 MB on the phone). Use Wi-Fi — mobile data " +
                    "will eat your bundle.",
            13f, Color.rgb(190, 215, 255)
        )
        root.addView(kokoroStatus)
        root.addView(button("Download Fenrir voice (~126 MB, Wi-Fi)") {
            if (KokoroTts.isInstalled(this)) {
                toast("Fenrir already downloaded.")
            } else {
                toast("Downloading Fenrir… keep xs open.")
                kokoroTts.download(
                    onProgress = { pct ->
                        kokoroStatus.text = if (pct < 0)
                            "Download done. Unpacking his voice…"
                        else "Downloading Fenrir… $pct%"
                    },
                    onDone = {
                        kokoroStatus.text =
                            "Fenrir is downloaded (${KokoroTts.installedSizeMb(this)} MB). " +
                                "He works offline now."
                        Prefs.setVoiceMode(this, Prefs.VoiceMode.KOKORO)
                        toast("Fenrir ready. Tap Test Kokoro voice.")
                    },
                    onError = { why ->
                        kokoroStatus.text = "Download failed — $why. Tap download to retry."
                        toast("Fenrir download failed — $why")
                    }
                )
            }
        })
        root.addView(button("Test Kokoro voice") {
            if (!KokoroTts.isInstalled(this)) {
                toast("Download Fenrir first (button above).")
            } else {
                toast("Fenrir is thinking… (offline, a second or two)")
                kokoroTts.speak(
                    text = VoiceHelper.SAMPLE,
                    onStart = {},
                    onDone = {},
                    onFallback = { _, why ->
                        toast("Kokoro voice failed — $why")
                    }
                )
            }
        })

        root.addView(label("Edge voice (free, no key)", 15f, Color.WHITE))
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
                onFallback = { rest, why ->
                    // Last free online fallback before phone voice.
                    toast("Edge voice failed — $why. Trying free Google voice…")
                    googleTts.speak(
                        text = rest,
                        onStart = {},
                        onDone = {},
                        onFallback = { _, why2 ->
                            toast("Google voice failed too — $why2")
                        }
                    )
                }
            )
        })

        root.addView(label("Cloud voice (Gemini)", 15f, Color.WHITE))
        val cloudLabels = listOf(
            "Charon — deep male (default)",
            "Fenrir — strong male",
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
        root.addView(button("Test cloud voice") {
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
                        // Exact reason, no key: e.g. "HTTP 410: ...",
                        // "HTTP 401: API_KEY_INVALID ...", "HTTP 429: ...".
                        toast("Cloud voice failed — $why")
                    }
                )
            }
        })

        root.addView(label("Phone voice (best English voice picked for you)", 15f, Color.WHITE))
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
        refreshWakeStatus()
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
            Prefs.ListenMode.TAP_ONLY -> "tap only (wake OFF)"
            Prefs.ListenMode.LOW_BATTERY -> "low-battery always listen"
            Prefs.ListenMode.ALWAYS -> "always listen"
        }
        val err = Prefs.wakeError(this)
        view.text = "Wake status: $mode. " +
            "Last listen session: ${ago(Prefs.wakeSessionAt(this))}. " +
            "Last \"xs\" heard: ${ago(Prefs.wakeHeardAt(this))}. " +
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
        if (::kokoroTts.isInitialized) kokoroTts.stop()
        if (::googleTts.isInitialized) googleTts.stop()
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
