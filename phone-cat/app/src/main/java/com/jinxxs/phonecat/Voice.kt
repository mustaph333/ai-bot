package com.jinxxs.phonecat

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Voice quality helpers for Bro (phone emergency TTS).
 *
 * The phone's default TTS voice is often a small "compact" offline voice,
 * which sounds robotic. Most phones also carry better voices (Google's
 * network / high-quality English voices especially) — we enumerate them,
 * score them, and pick the best deep English one automatically. The user can
 * override the choice in the settings screen; his pick is saved in Prefs.
 */
object VoiceHelper {

    /** Deep and calm, not cartoonish. */
    const val PITCH = 0.85f
    const val RATE = 0.95f

    const val SAMPLE = "Hi, I am Bro. How can I help?"

    /** All English voices the engine offers, best first. */
    fun englishVoices(tts: TextToSpeech): List<Voice> {
        val all = try {
            tts.voices ?: emptySet()
        } catch (_: Exception) {
            emptySet()
        }
        return all
            .filter { it.locale?.language == Locale.ENGLISH.language }
            .sortedByDescending { score(it) }
    }

    /**
     * Higher is better. Prefers en-US / en-GB, network and high-quality
     * voices, and male voices (Bro is a deep male voice). Penalises the
     * small compact / low-quality offline voices that sound bad.
     */
    fun score(voice: Voice): Int {
        var s = 0
        when (voice.locale?.country?.uppercase(Locale.US)) {
            "US" -> s += 30
            "GB" -> s += 25
            else -> s += 10
        }
        s += when {
            voice.quality >= Voice.QUALITY_VERY_HIGH -> 40
            voice.quality >= Voice.QUALITY_HIGH -> 30
            voice.quality >= Voice.QUALITY_NORMAL -> 10
            else -> -30 // LOW / VERY_LOW: the robotic ones
        }
        if (voice.isNetworkConnectionRequired) s += 15

        val name = voice.name.lowercase(Locale.US)
        if ("-network" in name || "network" in name) s += 25
        if ("female" in name) s -= 20
        else if ("male" in name) s += 20
        if ("compact" in name) s -= 40
        if ("low" in name) s -= 20
        if (isNotInstalled(voice)) s -= 100
        return s
    }

    /** Voice data not downloaded on this phone yet — selecting it won't speak. */
    fun isNotInstalled(voice: Voice): Boolean =
        voice.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true

    /** Human-readable label for the settings picker. */
    fun label(voice: Voice): String {
        val locale = voice.locale?.getDisplayName(Locale.US) ?: "English"
        val tags = mutableListOf<String>()
        val name = voice.name.lowercase(Locale.US)
        when {
            "female" in name -> tags += "female"
            "male" in name -> tags += "male"
        }
        if (voice.isNetworkConnectionRequired || "network" in name) tags += "network"
        tags += when {
            voice.quality >= Voice.QUALITY_VERY_HIGH -> "best quality"
            voice.quality >= Voice.QUALITY_HIGH -> "high quality"
            voice.quality >= Voice.QUALITY_NORMAL -> "normal quality"
            else -> "low quality"
        }
        if (isNotInstalled(voice)) tags += "not downloaded"
        return "$locale — ${voice.name} (${tags.joinToString(", ")})"
    }

    /**
     * Apply the saved voice (or the best-scoring one if none picked)
     * plus the deep/calm pitch and rate. Safe to call before every utterance,
     * so a voice change in settings takes effect without restarting Bro.
     * Returns the voice actually applied, or null if the engine has none.
     */
    fun apply(tts: TextToSpeech, savedVoiceName: String): Voice? {
        val voices = englishVoices(tts)
        val chosen = voices.firstOrNull { it.name == savedVoiceName && !isNotInstalled(it) }
            ?: voices.firstOrNull { !isNotInstalled(it) }
            ?: voices.firstOrNull()
        if (chosen != null) {
            if (tts.voice?.name != chosen.name) {
                try {
                    tts.voice = chosen
                } catch (_: Exception) {
                    // Engine refused it; fall through to language default below.
                }
            }
            tts.language = chosen.locale ?: Locale.US
        } else {
            tts.language = Locale.US
        }
        tts.setPitch(PITCH)
        tts.setSpeechRate(RATE)
        return chosen
    }

    /**
     * Speak [text] nicely: markdown and emoji stripped (he should never say
     * "asterisk asterisk" or read out a link), long replies split into
     * sentences queued one after another so the prosody stays natural
     * instead of one rushed robot paragraph.
     */
    fun speak(tts: TextToSpeech, text: String, utterancePrefix: String = "xs") {
        val sentences = sentences(cleanForSpeech(text))
        if (sentences.isEmpty()) return
        sentences.forEachIndexed { i, sentence ->
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts.speak(sentence, mode, null, "$utterancePrefix-$i")
        }
    }

    /** Strip things that look fine on screen but sound awful read aloud. */
    fun cleanForSpeech(raw: String): String {
        var t = raw
        // Code fences and inline code: keep the words, drop the backticks.
        t = t.replace(Regex("```[a-zA-Z]*"), " ")
        t = t.replace("`", "")
        // Markdown links/images: keep the visible text, drop the URL.
        t = t.replace(Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        // Bare URLs read terribly; say "link" instead.
        t = t.replace(Regex("https?://\\S+|www\\.\\S+"), "link")
        // Headings, quotes, bold/italic markers, strikethrough.
        t = t.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s*"), "")
        t = t.replace(Regex("(?m)^\\s*>\\s?"), "")
        t = t.replace(Regex("(\\*\\*|__|~~|\\*|_)"), "")
        // Bullet / numbered list markers at line starts.
        t = t.replace(Regex("(?m)^\\s*[-+•]\\s+"), "")
        t = t.replace(Regex("(?m)^\\s*\\d+[.)]\\s+"), "")
        // Emoji and pictographs: supplementary-plane code points, dingbats,
        // variation selectors and zero-width joiners. Normal letters
        // (including Arabic) are untouched.
        t = t.filter { ch ->
            val cp = ch.code
            cp !in 0x2600..0x27BF && cp !in 0xFE00..0xFE0F && cp != 0x200D &&
                !ch.isHighSurrogate() && !ch.isLowSurrogate()
        }
        // A few symbols that read better as words or pauses.
        t = t.replace("&", " and ")
        t = t.replace(Regex("\\s*[-—–]\\s+"), ", ")
        t = t.replace(Regex("[|\\\\^~<>]"), " ")
        // Name pronunciation (2026-12-23): Rais is rah-EES,
        // not "Rice". Speech-only respelling — captions and
        // stored text keep the real spelling "Rais". Edge
        // Andrew and the phone fallback both read Rah-ees
        // with the right two syllables.
        t = t.replace(
            Regex("(?i)\\b(?:Rais|Raïs|Ra['’]is)\\b"),
            "Rah-ees")
        // Guard: if the brain/history still emits the old
        // mishearing as a vocative ("..., Rice." / "Hi Rice"),
        // speak the name right. Plain food "rice" is untouched.
        t = t.replace(
            Regex("(?i)(,\\s*)Rice(?=\\s*[.!?])"), "$1Rah-ees")
        t = t.replace(
            Regex("(?i)\\b(Hi|Hello|Yes|Okay|Welcome back) Rice\\b"),
            "$1 Rah-ees")
        // Collapse whitespace/newlines into single spaces.
        t = t.replace(Regex("\\s+"), " ").trim()
        return t
    }

    /** Split into speakable sentences; very long ones break at commas too. */
    fun sentences(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val rough = text.split(Regex("(?<=[.!?…])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        for (part in rough) {
            if (part.length <= 180) {
                out += part
            } else {
                // Break long sentences at commas/semicolons, packing chunks
                // back together so we don't queue one-word fragments.
                var chunk = StringBuilder()
                for (piece in part.split(Regex("(?<=[,;:])\\s+"))) {
                    if (chunk.isNotEmpty() && chunk.length + piece.length > 180) {
                        out += chunk.toString().trim()
                        chunk = StringBuilder()
                    }
                    if (chunk.isNotEmpty()) chunk.append(' ')
                    chunk.append(piece)
                }
                if (chunk.isNotBlank()) out += chunk.toString().trim()
            }
        }
        return out
    }
}
