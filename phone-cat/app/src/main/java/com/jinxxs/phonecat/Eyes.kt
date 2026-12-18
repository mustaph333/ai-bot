package com.jinxxs.phonecat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.max

/**
 * Eyes for xs (Isaac: "add eyes — camera + screen vision",
 * Jarvis-style). Pure parsing/prompts/image prep here;
 * CaptureActivity takes the photo, OverlayService runs screen
 * vision through XsAccessibilityService, GeminiClient.vision
 * does the looking with Isaac's own key.
 *
 * Privacy rules, enforced by the callers + helpers here:
 *  - Camera opens ONLY on his voice command (or settings test).
 *    The photo lives in app-private cache, is sent once to
 *    Gemini, then deleted — never saved to the gallery, never
 *    learned into memory.
 *  - Screen vision sends masked accessibility text and, on
 *    Android 11+ only, an in-memory screenshot (never a file).
 *    Password fields are never read, and if one is on screen
 *    no screenshot is taken at all. Codes/keys/long numbers
 *    are masked before anything leaves the phone, and the
 *    prompt orders Gemini never to repeat a secret it can see.
 *  - Settings toggles: camera eyes, screen eyes, screenshot.
 */
object Eyes {

    enum class Mode { DESCRIBE, READ, TRANSLATE }

    sealed class Command {
        /** Open the camera. [extra] = his follow-up question
         *  ("look at this and tell me the price") or the target
         *  language for TRANSLATE ("translate this to french"). */
        data class Camera(val mode: Mode, val extra: String = "") : Command()
        /** Explain the current screen (accessibility text +
         *  screenshot on Android 11+, text-only before that). */
        object Screen : Command()
    }

    private fun clean(raw: String): String = raw.lowercase(Locale.US)
        .replace(Regex("[.,!?;:'\"]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    /** Parse a normalized (lowercase, dictionary-cleaned) phrase.
     *  Exact-ish on purpose: "what is this app" and "translate
     *  hello to french" stay chat/brain, "read screen" stays
     *  the local phone-control command. */
    fun parse(raw: String): Command? {
        val t = clean(raw)
        if (t.isEmpty()) return null

        // ---- screen vision ----
        if (t in setOf(
                "explain this screen", "explain the screen",
                "explain my screen", "describe this screen",
                "describe my screen", "what is on my screen",
                "what s on my screen", "whats on my screen",
                "what does this screen mean", "what does this screen say",
                "help me with this screen", "explain this page",
                "what am i looking at on screen"
            ) ||
            Regex("""^(?:explain|describe) (?:this|the|my) (?:screen|page)$""")
                .matches(t)
        ) return Command.Screen

        // ---- translate a photo ----
        Regex("""^translate (?:this|that|the text|this text)(?: text)?(?: to (.+))?$""")
            .find(t)?.let { m ->
                return Command.Camera(
                    Mode.TRANSLATE, m.groupValues[1].trim()
                )
            }
        Regex("""^translate this (?:sign|label|photo|picture|paper|document|menu)(?: to (.+))?$""")
            .find(t)?.let { m ->
                return Command.Camera(
                    Mode.TRANSLATE, m.groupValues[1].trim()
                )
            }

        // ---- read text in a photo (OCR) ----
        // "read screen" / "read the screen" are NOT here: those
        // stay local phone control, nothing sent anywhere.
        if (t in setOf(
                "read this", "read that", "read the text",
                "read this text", "read this for me",
                "read that for me", "read this out loud",
                "read this sign", "read this label",
                "read this photo", "read this picture",
                "read this paper", "read this document",
                "read this menu"
            )
        ) return Command.Camera(Mode.READ)

        // ---- describe what the camera sees ----
        Regex("""^(?:look at this|look at that|look here)(?: and (.+))?$""")
            .find(t)?.let { m ->
                return Command.Camera(
                    Mode.DESCRIBE, m.groupValues[1].trim()
                )
            }
        Regex("""^take a (?:photo|picture)(?: and (.+))?$""")
            .find(t)?.let { m ->
                return Command.Camera(
                    Mode.DESCRIBE, m.groupValues[1].trim()
                )
            }
        if (t in setOf(
                "what is this", "what is that", "what is this thing",
                "what do you see", "what can you see",
                "describe this", "describe that", "identify this",
                "use your eyes", "open your eyes", "look around",
                "what am i looking at", "tell me what this is",
                "what is in front of me"
            )
        ) return Command.Camera(Mode.DESCRIBE)

        return null
    }

    // ---------- prompts (spoken answers, bro voice) ----------

    private val SPOKEN_RULES = """
        You are xs, Isaac's blue cat. Answer in warm, plain spoken
        English like a big brother, verdict first, 2 to 5 sentences.
        No markdown, lists, links or emoji — your words are read
        aloud. Never invent details you cannot see; if the image
        is blurry or dark, say so and tell him how to retake it.
        PRIVACY: if you can see a password, PIN, one-time code, API
        key, card number or seed words, NEVER repeat or spell them
        — say only that a secret is visible and he should hide it.
    """.trimIndent()

    fun cameraPrompt(mode: Mode, extra: String): String = when (mode) {
        Mode.DESCRIBE -> SPOKEN_RULES + "\n\nIsaac pointed his " +
            "phone camera at this and asked what it is. Say what " +
            "you see, what it is for, and anything useful or " +
            "important about it (brand, price, warning, condition) " +
            "only if clearly visible." +
            if (extra.isNotBlank()) {
                "\nHis exact question: $extra. Answer that first."
            } else ""
        Mode.READ -> SPOKEN_RULES + "\n\nRead the text in this " +
            "photo out loud, in order, exactly as written. If " +
            "there is a lot, read the important parts first " +
            "(title, price, date, instructions) and say there is " +
            "more. If no text is readable, say so plainly. " +
            "Numbers that look like codes, cards or passwords " +
            "stay hidden — say \"a code is here\" instead."
        Mode.TRANSLATE -> {
            val target = extra.ifBlank { "english" }
            SPOKEN_RULES + "\n\nTranslate the text in this photo " +
                "into $target and speak the translation. Start " +
                "with which language it was, in a few words. If " +
                "$target is not English, still explain briefly " +
                "in English because your voice speaks English. " +
                "If no text is readable, say so plainly."
        }
    }

    /** Screen prompt. [texts] are already masked on the phone;
     *  [hasScreenshot] says whether an image rides along. */
    fun screenPrompt(texts: List<String>, hasScreenshot: Boolean): String {
        val textBlock = if (texts.isEmpty()) {
            "(no readable text found by accessibility)"
        } else {
            texts.take(60).joinToString("\n") { "- $it" }
        }
        return SPOKEN_RULES + "\n\nIsaac asked you to explain " +
            "what is on his phone screen right now. " +
            (if (hasScreenshot) {
                "A screenshot is attached; ignore the floating " +
                    "blue cat and its caption — that is you. "
            } else {
                "No screenshot is available on this Android " +
                    "version, so work from the screen text only " +
                    "and say if something is unclear. "
            }) +
            "Explain what app/screen this is, what it means, " +
            "and what he can do next — one clear next step. " +
            "Warn him plainly if it looks like a payment, " +
            "permission, delete or scam screen. Money guard: " +
            "if it shows a price, subscription, trial or " +
            "auto-renew, say the total cost and renewal trap " +
            "plainly and tell him not to pay until he checks " +
            "queued charges. Never repeat " +
            "codes, passwords or long numbers; they are masked " +
            "as [hidden].\n\nVisible screen text (masked):\n" +
            textBlock
    }

    // ---------- secret masking (before anything is sent) ----------

    /** Mask codes/keys/long numbers in one line of screen text. */
    fun maskSecrets(text: String): String {
        var out = text
        out = out.replace(
            Regex("""AIza[0-9A-Za-z_-]{10,}"""), "[hidden]"
        )
        out = out.replace(
            Regex("""\b(sk|ghp|gsk)_[0-9A-Za-z]{10,}"""), "[hidden]"
        )
        // "code 123456", "otp: 4321", "pin 9876" — keep the word,
        // hide the digits.
        out = out.replace(
            Regex(
                """\b(code|otp|pin|password|passcode)\b(\D{0,20}?)(\d{4,8})\b""",
                RegexOption.IGNORE_CASE
            )
        ) { m -> "${m.groupValues[1]}${m.groupValues[2]}[hidden]" }
        // Long digit runs (cards, account numbers, phone numbers).
        out = out.replace(
            Regex("""\b\d[\d -]{7,}\d\b"""), "[hidden]"
        )
        return out
    }

    /** Screen texts safe to send: masked, blanks and lines that
     *  still look secret dropped entirely. A bare "Password"
     *  label is kept (it explains a login screen, no value). */
    fun safeScreenTexts(texts: List<String>): List<String> =
        texts.map { maskSecrets(it.trim()) }
            .filter { it.isNotBlank() }
            .filter { line ->
                val lower = line.lowercase(Locale.US)
                val secretWord = listOf(
                    "password", "passcode", "api key", "seed phrase",
                    "card number", "private key"
                ).any { it in lower }
                // Keep short labels ("Password"), drop values.
                !(secretWord && line.length > 14)
            }
            .distinct()

    // ---------- image prep (downscale + JPEG + base64) ----------

    /** Bitmap -> base64 JPEG, longest side at most [maxDim]. */
    fun encodeBitmap(bitmap: Bitmap, maxDim: Int, quality: Int = 82): String {
        val scaled = scaleDown(bitmap, maxDim)
        val bytes = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, bytes)
        if (scaled !== bitmap) scaled.recycle()
        return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    private fun scaleDown(bitmap: Bitmap, maxDim: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    /** Decode a camera photo file, honour EXIF rotation,
     *  downscale, base64 JPEG. Null when unreadable. The caller
     *  deletes the temp file right after this returns. */
    fun encodePhotoFile(file: File, maxDim: Int): String? {
        if (!file.exists() || file.length() == 0L) return null
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
        }
        var bitmap = BitmapFactory.decodeFile(file.absolutePath, options)
            ?: return null
        bitmap = applyExifRotation(file, bitmap)
        val encoded = encodeBitmap(bitmap, maxDim)
        bitmap.recycle()
        return encoded
    }

    private fun applyExifRotation(file: File, bitmap: Bitmap): Bitmap {
        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true
        )
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }
}
