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
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Settings screen: key, permissions, start/stop the floating cat. */
class MainActivity : Activity() {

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

        root.addView(label("3) Cat on / off", 16f, Color.WHITE))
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
