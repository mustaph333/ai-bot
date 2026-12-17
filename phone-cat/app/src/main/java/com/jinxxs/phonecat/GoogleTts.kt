package com.jinxxs.phonecat

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Last free ONLINE fallback voice: Google Translate's read-aloud TTS
 * (translate.google.com/translate_tts). No key, no quota account —
 * just internet. Honest limits: this is an UNOFFICIAL endpoint meant
 * for the Translate web page; Google can throttle/block it, the voice
 * is one fixed English voice (not Andrew/deep), and each request is
 * capped (~200 chars), so text is chunked at word boundaries.
 *
 * Chain position: Gemini cloud -> Edge (Andrew) -> THIS -> phone
 * voice. It only runs when both better voices failed (e.g. Edge
 * hosts unreachable on Isaac's network), so xs keeps a natural
 * online voice instead of dropping straight to the robotic phone one.
 * Any failure calls [onFallback] with the unspoken text + exact
 * reason; the caller then uses the phone voice.
 */
class GoogleTts(private val context: Context, private val handler: Handler) {

    companion object {
        private const val MAX_CHUNK_CHARS = 180
        private const val CONNECT_TIMEOUT_MS = 6000
        private const val READ_TIMEOUT_MS = 15000
        private const val MAX_AUDIO_BYTES = 4 * 1024 * 1024
    }

    @Volatile private var generation = 0
    @Volatile private var player: MediaPlayer? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var lastError: String? = null
    private val fetchPool = Executors.newSingleThreadExecutor()

    fun speak(
        text: String,
        onStart: () -> Unit,
        onDone: () -> Unit,
        onFallback: (String, String) -> Unit
    ) {
        stop()
        val chunks = chunk(VoiceHelper.cleanForSpeech(text))
        if (chunks.isEmpty()) {
            handler.post { onFallback(text, "nothing to say") }
            return
        }
        val gen = generation
        val previous = worker
        val thread = Thread {
            try { previous?.join(3000) } catch (_: InterruptedException) {}
            if (gen != generation) return@Thread
            var started = false
            try {
                var clip: ByteArray? = fetchMp3(chunks[0])
                for (i in chunks.indices) {
                    if (gen != generation) return@Thread
                    val current = clip
                    if (current == null) {
                        val rest = chunks.drop(i).joinToString(" ")
                        val why = lastError ?: "Google voice failed"
                        handler.post { if (gen == generation) onFallback(rest, why) }
                        return@Thread
                    }
                    var next: Future<ByteArray?>? = null
                    if (i + 1 < chunks.size) {
                        val nextText = chunks[i + 1]
                        next = fetchPool.submit<ByteArray?> {
                            try { fetchMp3(nextText) }
                            catch (e: Exception) { lastError = reason(e); null }
                        }
                    }
                    if (!started) {
                        started = true
                        handler.post { if (gen == generation) onStart() }
                    }
                    playMp3(current, gen)
                    clip = try { next?.get() } catch (_: Exception) { null }
                }
                handler.post { if (gen == generation) onDone() }
            } catch (e: Exception) {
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

    fun stop() {
        generation++
        try { player?.stop() } catch (_: Exception) {}
    }

    private fun reason(e: Exception): String =
        (e.message ?: e.javaClass.simpleName).take(160)

    /** Split into <=180-char chunks on sentence/word boundaries
     *  (the endpoint rejects long q= values). */
    private fun chunk(text: String): List<String> {
        val out = mutableListOf<String>()
        for (sentence in VoiceHelper.sentences(text)) {
            var rest = sentence.trim()
            while (rest.length > MAX_CHUNK_CHARS) {
                var cut = rest.lastIndexOf(' ', MAX_CHUNK_CHARS)
                if (cut < 40) cut = MAX_CHUNK_CHARS
                out += rest.substring(0, cut).trim()
                rest = rest.substring(cut).trim()
            }
            if (rest.isNotEmpty()) out += rest
        }
        return out
    }

    private fun fetchMp3(chunkText: String): ByteArray {
        val q = URLEncoder.encode(chunkText, "UTF-8")
        val url = URL(
            "https://translate.google.com/translate_tts" +
                "?ie=UTF-8&client=tw-ob&tl=en&q=$q"
        )
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
            )
            conn.setRequestProperty("Referer", "https://translate.google.com/")
            val code = conn.responseCode
            if (code != 200) {
                throw IllegalStateException("Google voice HTTP $code")
            }
            val bytes = conn.inputStream.use { input ->
                val buffer = java.io.ByteArrayOutputStream()
                val tmp = ByteArray(8192)
                while (true) {
                    val read = input.read(tmp)
                    if (read < 0) break
                    buffer.write(tmp, 0, read)
                    if (buffer.size() > MAX_AUDIO_BYTES) {
                        throw IllegalStateException("Google voice: audio too large")
                    }
                }
                buffer.toByteArray()
            }
            if (bytes.isEmpty()) {
                throw IllegalStateException("Google voice: no audio received")
            }
            return bytes
        } finally {
            conn.disconnect()
        }
    }

    private fun playMp3(mp3: ByteArray, gen: Int) {
        val file = File.createTempFile("xs-google-", ".mp3", context.cacheDir)
        try {
            file.writeBytes(mp3)
            val mediaPlayer = MediaPlayer()
            player = mediaPlayer
            try {
                mediaPlayer.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                mediaPlayer.setDataSource(file.absolutePath)
                mediaPlayer.setVolume(0.95f, 0.95f)
                mediaPlayer.prepare()
                if (gen != generation) return
                mediaPlayer.start()
                val deadline = System.currentTimeMillis() +
                    mediaPlayer.duration.coerceAtLeast(1000) + 3000L
                while (gen == generation && System.currentTimeMillis() < deadline) {
                    val playing = try { mediaPlayer.isPlaying } catch (_: Exception) { false }
                    if (!playing) break
                    Thread.sleep(50)
                }
            } finally {
                if (player === mediaPlayer) player = null
                try { mediaPlayer.stop() } catch (_: Exception) {}
                try { mediaPlayer.release() } catch (_: Exception) {}
            }
        } finally {
            try { file.delete() } catch (_: Exception) {}
        }
    }
}
