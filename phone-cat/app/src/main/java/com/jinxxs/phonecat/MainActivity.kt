package com.jinxxs.phonecat

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
            "Floating cat on your phone. Tap him to chat, drag him anywhere.\n" +
            "Say \"xs\" with the mic button, or turn on always-listen below.",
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

        val wakeBox = CheckBox(this).apply {
            text = "Always listen for \"xs\" (uses more battery — honest warning)"
            setTextColor(Color.rgb(190, 215, 255))
            isChecked = Prefs.wakeAlways(this@MainActivity)
            setOnCheckedChangeListener { _, on -> Prefs.setWakeAlways(this@MainActivity, on) }
        }
        root.addView(wakeBox)

        root.addView(label("3) His voice (best English voice picked for you)", 16f, Color.WHITE))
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
        root.addView(button("Test voice") {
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
                toast("xs is out. Tap him to chat.")
                moveTaskToBack(true)
            }
        })
        root.addView(button("Stop floating cat") {
            stopService(Intent(this, OverlayService::class.java))
            toast("xs is sleeping. Start him again anytime.")
        })

        root.addView(label(
            "Notes he remembers: type \"remember: ...\" in chat.\n" +
            "He never asks for passwords, keys in chat, cards or seed words.",
            13f, Color.GRAY
        ))

        setContentView(ScrollView(this).apply { addView(root) })
        tts = TextToSpeech(this, this)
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
