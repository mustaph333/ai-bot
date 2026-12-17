package com.jinxxs.phonecat

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Cloud voice for xs: Gemini TTS with Isaac's own free Gemini key.
 *
 * Why: the phone's built-in TTS voices can sound robotic (or be missing
 * entirely). Gemini's prebuilt voices are deep and natural, close to the
 * Atlas sample Isaac picked. Charon is the default deep male voice;
 * Fenrir and Puck are offered in settings.
 *
 * API shape (REST, same key as the chat brain):
 *   POST https://generativelanguage.googleapis.com/v1beta/models/
 *        gemini-3.8-flash-tts:generateContent
 *   Header: x-goog-api-key: <Isaac's key>
 *   Body: {
 *     "contents": [{"parts": [{"text": "<sentence>"}]}],
 *     "generationConfig": {
 *       "responseModalities": ["AUDIO"],
 *       "speechConfig": {"voiceConfig": {"prebuiltVoiceConfig":
 *           {"voiceName": "Charon"}}}
 *     }
 *   }
 *   Reply: candidates[0].content.parts[].inlineData.data = base64 raw PCM,
 *          mimeType "audio/L16;codec=pcm;rate=24000"
 *          (24 kHz, 16-bit signed little-endian, mono) -> AudioTrack.
 *
 * Sentences are fetched/played as a queue, prefetching the next sentence
 * while the current one plays so there is no long gap between sentences.
 * Any failure (no key, offline, quota, bad reply) calls [onFallback] with
 * the not-yet-spoken text AND a short exact reason (HTTP code + Google's
 * error message, never the key) so the caller can show it once and use
 * the phone voice instead.
 * Cloud speech uses Isaac's free Gemini quota and needs internet.
 */
class GeminiTts(private val handler: Handler) {

    companion object {
        const val MODEL = "gemini-3.8-flash-tts"
        // gemini-2.5-flash-preview-tts retires 18 Dec 2026 (410 Gone was
        // NOT in the old fallback codes, so cloud voice silently fell back
        // to phone voice). Current GA model first, lite second, retiring
        // preview last; same generateContent shape on all three.
        private val MODELS = listOf(
            MODEL, "gemini-3.8-flash-lite-tts", "gemini-2.5-flash-preview-tts"
        )
        const val SAMPLE_RATE = 24000
        val VOICES = listOf("Charon", "Fenrir", "Puck")
        const val DEFAULT_VOICE = "Charon"
    }

    @Volatile private var generation = 0
    @Volatile private var workingModel: String? = null
    @Volatile private var track: AudioTrack? = null
    private val fetchPool = Executors.newSingleThreadExecutor()

    /**
     * Speak [text] in [voiceName]. Callbacks run on the main thread:
     * [onStart] when audio actually starts, [onDone] after the last
     * sentence, [onFallback] with the remaining text if cloud fails.
     * A new speak() replaces any current speech.
     */
    fun speak(
        apiKey: String,
        voiceName: String,
        text: String,
        onStart: () -> Unit,
        onDone: () -> Unit,
        onFallback: (String, String) -> Unit
    ) {
        stop()
        val sentences = VoiceHelper.sentences(VoiceHelper.cleanForSpeech(text))
        if (apiKey.isBlank() || sentences.isEmpty()) {
            handler.post { onFallback(text, "no Gemini key saved") }
            return
        }
        val voice = if (voiceName in VOICES) voiceName else DEFAULT_VOICE
        val gen = generation
        Thread {
            var started = false
            try {
                var pcm: ByteArray? = fetchPcm(apiKey, voice, sentences[0])
                for (i in sentences.indices) {
                    if (gen != generation) return@Thread // stopped/replaced
                    val current = pcm
                    if (current == null) {
                        // Prefetch failed: hand the rest to the phone voice.
                        val rest = sentences.drop(i).joinToString(" ")
                        val why = lastError ?: "cloud voice failed"
                        handler.post { if (gen == generation) onFallback(rest, why) }
                        return@Thread
                    }
                    // Prefetch the next sentence while this one plays.
                    var next: Future<ByteArray?>? = null
                    if (i + 1 < sentences.size) {
                        val nextText = sentences[i + 1]
                        next = fetchPool.submit<ByteArray?> {
                            try { fetchPcm(apiKey, voice, nextText) }
                            catch (e: Exception) { lastError = reason(e); null }
                        }
                    }
                    if (!started) {
                        started = true
                        handler.post { if (gen == generation) onStart() }
                    }
                    playPcm(current, gen)
                    pcm = try { next?.get() } catch (_: Exception) { null }
                }
                handler.post { if (gen == generation) onDone() }
            } catch (e: Exception) {
                // First fetch (or playback setup) failed before/without speech.
                if (!started) {
                    val why = reason(e)
                    handler.post { if (gen == generation) onFallback(text, why) }
                } else {
                    handler.post { if (gen == generation) onDone() }
                }
            }
        }.start()
    }

    /** Stop current cloud speech immediately. */
    fun stop() {
        generation++
        try { track?.pause() } catch (_: Exception) {}
        try { track?.flush() } catch (_: Exception) {}
        try { track?.stop() } catch (_: Exception) {}
        try { track?.release() } catch (_: Exception) {}
        track = null
    }

    @Volatile private var lastError: String? = null

    private class HttpError(val code: Int, val detail: String) :
        Exception("HTTP $code" + if (detail.isBlank()) "" else ": $detail")

    /** Short exact failure reason for caption/toast. Never contains the key:
     *  Google error messages don't echo it, and we strip it defensively. */
    private fun reason(e: Exception): String =
        (e.message ?: e.javaClass.simpleName).take(160)

    /** One sentence -> raw PCM. Model-gone errors (400/404/410) and
     *  model-access errors (403) try the next model; 401 (bad key),
     *  429 (quota) and network errors fail fast with the exact reason. */
    private fun fetchPcm(apiKey: String, voiceName: String, sentence: String): ByteArray {
        val order = listOfNotNull(workingModel) + MODELS.filter { it != workingModel }
        var last: Exception? = null
        for (model in order) {
            try {
                val pcm = fetchPcmFrom(model, apiKey, voiceName, sentence)
                workingModel = model
                return pcm
            } catch (e: HttpError) {
                last = e
                if (e.code !in listOf(400, 403, 404, 410)) throw e
            }
        }
        throw last ?: IllegalStateException("Gemini TTS failed")
    }

    private fun fetchPcmFrom(
        model: String, apiKey: String, voiceName: String, sentence: String
    ): ByteArray {
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", sentence)))
            }))
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().put("AUDIO"))
                put("speechConfig", JSONObject().apply {
                    put("voiceConfig", JSONObject().apply {
                        put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
                    })
                })
            })
        }.toString()

        val url = URL(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) {
                // Surface Google's exact error (status + message), key-free.
                val detail = try {
                    val err = JSONObject(text).optJSONObject("error")
                    listOfNotNull(
                        err?.optString("status")?.ifBlank { null },
                        err?.optString("message")?.ifBlank { null }
                    ).joinToString(" — ").replace(apiKey, "***")
                } catch (_: Exception) { "" }
                throw HttpError(code, detail.take(140))
            }
            val parts = JSONObject(text)
                .optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
                ?: throw IllegalStateException("Gemini TTS: no audio parts")
            for (i in 0 until parts.length()) {
                val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                val data = inline.optString("data")
                if (data.isNotEmpty()) {
                    val pcm = Base64.decode(data, Base64.DEFAULT)
                    if (pcm.isNotEmpty()) return pcm
                }
            }
            throw IllegalStateException("Gemini TTS: empty audio")
        } finally {
            conn.disconnect()
        }
    }

    /** Play raw 24 kHz 16-bit mono PCM and wait until it has been heard. */
    private fun playPcm(pcm: ByteArray, gen: Int) {
        val minBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuffer, pcm.size))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track = audioTrack
        try {
            audioTrack.write(pcm, 0, pcm.size)
            audioTrack.play()
            // MODE_STATIC has no completion callback we can rely on across
            // phones, so wait out the exact PCM duration (bytes / 2 per
            // sample / 24000 samples per second), checking for stop().
            val durationMs = pcm.size * 1000L / (SAMPLE_RATE * 2L) + 120L
            var waited = 0L
            while (waited < durationMs && gen == generation) {
                Thread.sleep(50)
                waited += 50
            }
        } finally {
            if (track === audioTrack) track = null
            try { audioTrack.stop() } catch (_: Exception) {}
            try { audioTrack.release() } catch (_: Exception) {}
        }
    }
}
