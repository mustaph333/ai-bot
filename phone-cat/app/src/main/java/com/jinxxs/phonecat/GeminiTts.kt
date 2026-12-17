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
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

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
 *          (16-bit signed little-endian, mono; rate parsed from mimeType,
 *          default 24 kHz) -> AudioTrack MODE_STREAM. Playback is chunked
 *          with a generous buffer, 8 ms fades and a soft limiter: the old
 *          MODE_STATIC whole-buffer playback crackled ("chach" static)
 *          on Isaac's S9.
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
    @Volatile private var worker: Thread? = null
    private val trackLock = Any()

    private class AudioClip(val pcm: ByteArray, val sampleRate: Int)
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
        val previous = worker
        val thread = Thread {
            // Never overlap two voices: wait for the replaced worker to
            // finish tearing its track down before fetching/playing.
            try { previous?.join(3000) } catch (_: InterruptedException) {}
            if (gen != generation) return@Thread
            var started = false
            try {
                var clip: AudioClip? = fetchPcm(apiKey, voice, sentences[0])
                for (i in sentences.indices) {
                    if (gen != generation) return@Thread // stopped/replaced
                    val current = clip
                    if (current == null) {
                        // Prefetch failed: hand the rest to the phone voice.
                        val rest = sentences.drop(i).joinToString(" ")
                        val why = lastError ?: "cloud voice failed"
                        handler.post { if (gen == generation) onFallback(rest, why) }
                        return@Thread
                    }
                    // Prefetch the next sentence while this one plays.
                    var next: Future<AudioClip?>? = null
                    if (i + 1 < sentences.size) {
                        val nextText = sentences[i + 1]
                        next = fetchPool.submit<AudioClip?> {
                            try { fetchPcm(apiKey, voice, nextText) }
                            catch (e: Exception) { lastError = reason(e); null }
                        }
                    }
                    if (!started) {
                        started = true
                        handler.post { if (gen == generation) onStart() }
                    }
                    playPcm(current, gen)
                    clip = try { next?.get() } catch (_: Exception) { null }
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
        }
        worker = thread
        thread.start()
    }

    /** Stop current cloud speech immediately. The playback thread owns
     *  stop()/release(); here we only pause+flush so its blocking write
     *  returns and it can tear down cleanly (double-release races crackle). */
    fun stop() {
        generation++
        synchronized(trackLock) {
            try { track?.pause() } catch (_: Exception) {}
            try { track?.flush() } catch (_: Exception) {}
        }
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
    private fun fetchPcm(apiKey: String, voiceName: String, sentence: String): AudioClip {
        val order = listOfNotNull(workingModel) + MODELS.filter { it != workingModel }
        var last: Exception? = null
        for (model in order) {
            try {
                val clip = fetchPcmFrom(model, apiKey, voiceName, sentence)
                workingModel = model
                return clip
            } catch (e: HttpError) {
                last = e
                if (e.code !in listOf(400, 403, 404, 410)) throw e
            }
        }
        throw last ?: IllegalStateException("Gemini TTS failed")
    }

    private fun fetchPcmFrom(
        model: String, apiKey: String, voiceName: String, sentence: String
    ): AudioClip {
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
            // Concatenate EVERY audio part (a reply can be split across
            // parts; playing only the first chops/crackles), and trust the
            // rate in mimeType ("audio/L16;codec=pcm;rate=24000") instead
            // of assuming 24 kHz — a rate mismatch sounds like static.
            var rate = SAMPLE_RATE
            val chunks = ArrayList<ByteArray>()
            var total = 0
            for (i in 0 until parts.length()) {
                val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                val data = inline.optString("data")
                if (data.isEmpty()) continue
                Regex("rate=(\\d+)").find(inline.optString("mimeType"))
                    ?.groupValues?.get(1)?.toIntOrNull()
                    ?.takeIf { it in 8000..48000 }?.let { rate = it }
                val bytes = Base64.decode(data, Base64.DEFAULT)
                if (bytes.isNotEmpty()) { chunks.add(bytes); total += bytes.size }
            }
            if (total == 0) throw IllegalStateException("Gemini TTS: empty audio")
            val pcm = ByteArray(total)
            var at = 0
            for (c in chunks) { c.copyInto(pcm, at); at += c.size }
            return AudioClip(pcm, rate)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Play 16-bit mono PCM via MODE_STREAM and wait until heard.
     * Anti-crackle measures (Isaac: voice "cracking like chach"):
     * generous buffer (4x minimum), 20 ms blocking chunk writes on this
     * worker thread, DC-offset removal, soft-knee limiter with -1 dB
     * headroom, 8 ms fade in/out (kills start/stop clicks), then drain by
     * playback head position before stop/release — never cut the tail.
     */
    private fun playPcm(clip: AudioClip, gen: Int) {
        val rate = clip.sampleRate
        val samples = decodeAndClean(clip.pcm, rate)
        if (samples.isEmpty()) return
        val minBuffer = AudioTrack.getMinBufferSize(
            rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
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
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuffer * 4)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
            .build()
        synchronized(trackLock) { track = audioTrack }
        try {
            audioTrack.setVolume(0.9f)
            audioTrack.play()
            val chunk = maxOf(1024, rate / 50) // ~20 ms of samples
            var offset = 0
            while (offset < samples.size && gen == generation) {
                val n = minOf(chunk, samples.size - offset)
                val written = audioTrack.write(
                    samples, offset, n, AudioTrack.WRITE_BLOCKING
                )
                if (written < 0) throw IllegalStateException("AudioTrack write $written")
                if (written == 0) Thread.sleep(5) else offset += written
            }
            if (gen == generation) {
                // Drain: wait until the head has actually played every
                // frame (timeout = duration + 2 s) before stopping.
                val deadline = System.currentTimeMillis() +
                    samples.size * 1000L / rate + 2000L
                while (gen == generation && System.currentTimeMillis() < deadline) {
                    val head = audioTrack.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    if (head >= samples.size) break
                    Thread.sleep(20)
                }
            }
        } finally {
            synchronized(trackLock) { if (track === audioTrack) track = null }
            try { audioTrack.pause() } catch (_: Exception) {}
            try { audioTrack.flush() } catch (_: Exception) {}
            try { audioTrack.stop() } catch (_: Exception) {}
            try { audioTrack.release() } catch (_: Exception) {}
        }
    }

    /** LE bytes -> samples, cleaned: drop a trailing odd byte, remove DC
     *  offset, soft-limit peaks (tanh knee above 0.8, -1 dB headroom so
     *  the DAC never clips), 8 ms linear fades at both ends. */
    private fun decodeAndClean(pcm: ByteArray, rate: Int): ShortArray {
        val count = pcm.size / 2
        if (count == 0) return ShortArray(0)
        val raw = DoubleArray(count)
        var sum = 0.0
        for (i in 0 until count) {
            val v = (pcm[i * 2].toInt() and 0xFF) or (pcm[i * 2 + 1].toInt() shl 8)
            raw[i] = v.toShort().toDouble() / 32768.0
            sum += raw[i]
        }
        val dc = sum / count
        val fade = minOf(count / 2, rate * 8 / 1000) // ~8 ms
        val out = ShortArray(count)
        for (i in 0 until count) {
            var x = raw[i] - dc
            val a = abs(x)
            if (a > 0.8) x = (if (x < 0) -1.0 else 1.0) *
                (0.8 + 0.2 * tanh((a - 0.8) / 0.2))
            var gain = 0.89
            if (fade > 0 && i < fade) gain *= i.toDouble() / fade
            if (fade > 0 && i >= count - fade) gain *= (count - 1 - i).toDouble() / fade
            out[i] = (x * gain * 32767.0).roundToInt()
                .coerceIn(-32768, 32767).toShort()
        }
        return out
    }

}
