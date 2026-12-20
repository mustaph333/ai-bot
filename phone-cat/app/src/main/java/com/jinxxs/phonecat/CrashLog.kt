package com.jinxxs.phonecat

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Last-crash note, kept on this phone only.
 * If xs dies, the next settings open shows when and why in one line,
 * so Isaac can screenshot it instead of guessing.
 */
object CrashLog {

    private const val FILE = "last-crash.txt"
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val whenText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                val firstLine = (error.message ?: error.javaClass.simpleName).take(160)
                File(appContext.filesDir, FILE).writeText("$whenText — $firstLine")
            } catch (_: Exception) {
                // Never let the crash note cause a second crash.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Non-fatal last error (recognizer/brain/TTS), same file,
     *  prefixed so settings can tell crash from error. */
    fun logError(context: Context, what: String) {
        try {
            val whenText = SimpleDateFormat(
                "yyyy-MM-dd HH:mm", Locale.US).format(Date())
            File(context.filesDir, FILE).writeText(
                "$whenText — error: ${what.take(160)}")
        } catch (_: Exception) {}
    }

    /** Shareable health text for settings (no key, no secrets). */
    fun shareText(context: Context): String {
        val crash = lastCrash(context) ?: "no crash/error logged"
        return "xs health log\nLast crash/error: $crash\n" +
            "Assistant name: ${Prefs.assistantName(context)}\n" +
            "Listen mode: ${Prefs.listenMode(context)}\n" +
            "Voice mode: ${Prefs.voiceMode(context)}\n" +
            "Fenrir downloaded: ${KokoroTts.isInstalled(context)}\n" +
            "Offline recognizer: ${Prefs.offlineRecognizer(context)}\n" +
            "Noise gate: ${Prefs.noiseGate(context)}"
    }

    fun lastCrash(context: Context): String? {
        return try {
            val file = File(context.filesDir, FILE)
            if (file.exists()) file.readText().trim().ifEmpty { null } else null
        } catch (_: Exception) {
            null
        }
    }
}
