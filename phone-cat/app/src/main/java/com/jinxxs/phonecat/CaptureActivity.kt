package com.jinxxs.phonecat

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import java.io.File

/**
 * Camera capture for xs eyes. OverlayService (a Service) cannot
 * receive a camera result, so this translucent activity does:
 * it opens the SYSTEM camera app (no CAMERA permission needed,
 * Isaac frames and taps the shutter himself), receives the
 * photo in app-private cache, sends it once to Gemini vision
 * with his key, deletes the temp photo, and hands the spoken
 * answer back to the floating cat.
 *
 * Privacy: the photo exists only between shutter and answer,
 * in cacheDir/eyes, never in the gallery. Cancel = deleted,
 * nothing sent.
 */
class CaptureActivity : Activity() {

    private var launched = false
    private var photoFile: File? = null
    private var mode = Eyes.Mode.DESCRIBE
    private var extra = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = try {
            Eyes.Mode.valueOf(
                intent.getStringExtra(EXTRA_MODE) ?: Eyes.Mode.DESCRIBE.name
            )
        } catch (_: Exception) {
            Eyes.Mode.DESCRIBE
        }
        extra = intent.getStringExtra(EXTRA_TEXT).orEmpty()
        launched = savedInstanceState?.getBoolean("launched") ?: false
        val savedPath = savedInstanceState?.getString("photo_path")
        if (savedPath != null) photoFile = File(savedPath)
        if (!launched) {
            launched = true
            openCamera()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("launched", launched)
        photoFile?.let { outState.putString("photo_path", it.absolutePath) }
    }

    private fun openCamera() {
        val dir = File(cacheDir, "eyes").apply { mkdirs() }
        // One photo at a time; clear any stale temp first.
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "photo-${System.currentTimeMillis()}.jpg")
        photoFile = file
        val uri = Uri.parse(
            "content://${EyesFileProvider.AUTHORITY}/eyes/${file.name}"
        )
        val camera = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        // Grant the resolved camera app write access to the temp
        // file (flag grants alone are flaky on some OEM cameras).
        try {
            val resolved = packageManager.resolveActivity(camera, 0)
            resolved?.activityInfo?.packageName?.let { pkg ->
                grantUriPermission(
                    pkg, uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
        } catch (_: Exception) {
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(camera, REQUEST_PHOTO)
        } catch (_: Exception) {
            deliver(
                "I cannot open the camera app, Isaac. " +
                    "Check a camera app is installed and try again.",
                speak = true
            )
        }
    }

    @Deprecated("startActivityForResult is fine for one camera shot")
    override fun onActivityResult(
        requestCode: Int, resultCode: Int, data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PHOTO) return
        val file = photoFile
        if (resultCode != RESULT_OK || file == null ||
            !file.exists() || file.length() == 0L
        ) {
            file?.delete()
            deliver("Camera closed, no photo taken, Isaac.", speak = false)
            return
        }
        Toast.makeText(this, "xs is looking…", Toast.LENGTH_SHORT).show()
        val key = Prefs.geminiKey(this)
        val prompt = Eyes.cameraPrompt(mode, extra)
        // OCR/translate keep more detail than describe.
        val maxDim = if (mode == Eyes.Mode.DESCRIBE) 1280 else 1600
        Thread {
            val answer = try {
                val image = Eyes.encodePhotoFile(file, maxDim)
                if (image == null) {
                    "That photo did not save properly, Isaac. " +
                        "Try again, hold the phone steady."
                } else {
                    GeminiClient.vision(key, prompt, image)
                }
            } catch (_: Exception) {
                "Something went wrong looking at that photo, Isaac. " +
                    "Try again in a bit."
            } finally {
                // The photo is deleted as soon as it has been
                // encoded/sent — it never stays on the phone.
                try { file.delete() } catch (_: Exception) {}
            }
            runOnUiThread { deliver(answer, speak = true) }
        }.start()
    }

    /** Hand the answer to the floating cat (it speaks + captions
     *  + remembers the exchange). If the cat is not running
     *  (settings test), start it with the speak action. */
    private fun deliver(text: String, speak: Boolean) {
        if (OverlayService.isRunning) {
            sendBroadcast(
                Intent(OverlayService.ACTION_EYES_RESULT)
                    .setPackage(packageName)
                    .putExtra(OverlayService.EXTRA_EYES_TEXT, text)
                    .putExtra(OverlayService.EXTRA_EYES_SPEAK, speak)
            )
        } else if (speak) {
            try {
                startForegroundService(
                    Intent(this, OverlayService::class.java)
                        .setAction(OverlayService.ACTION_SPEAK)
                        .putExtra(OverlayService.EXTRA_SPEAK_TEXT, text)
                )
            } catch (_: Exception) {
                Toast.makeText(this, text, Toast.LENGTH_LONG).show()
            }
        } else {
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        }
        finish()
    }

    companion object {
        const val EXTRA_MODE = "eyes_mode"
        const val EXTRA_TEXT = "eyes_text"
        private const val REQUEST_PHOTO = 41
    }
}
