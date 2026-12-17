package com.jinxxs.phonecat

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Kokoro offline voice — Isaac's pick #2: Fenrir (am_fenrir, sid 14
 * in the kokoro-int8-multi-lang-v1_0 bundle). Natural, not robotic,
 * runs fully on the phone: no internet, no key, no quota once the
 * model is downloaded.
 *
 * The model is NOT in the APK (it would make every install huge).
 * Isaac downloads it once in settings: ~126 MB compressed
 * (132,353,410 bytes), ~181 MB on disk, Wi-Fi strongly recommended.
 * Stored in app-private files; size + SHA-256 verified before use.
 * On his Galaxy S9 expect a short think (about a second or two)
 * before each sentence starts — that is the honest price of a real
 * neural voice offline on a 2018 phone.
 *
 * Chain position: Kokoro (Fenrir) -> Edge (Andrew) -> Google ->
 * phone voice. Any failure (not downloaded, corrupt, native error)
 * calls [onFallback] with the unspoken text + exact reason.
 */
class KokoroTts(private val context: Context, private val handler: Handler) {

    companion object {
        const val SID_FENRIR = 14 // am_fenrir in multi-lang v1_0
        const val MODEL_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/" +
                "tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2"
        const val MODEL_BYTES = 132_353_410L
        const val MODEL_SHA256 =
            "72c347230107ef8a31098ec4d468a605244beef5f1ed00db97efa13518800653"
        private const val DIR_NAME = "kokoro-int8-multi-lang-v1_0"

        fun modelDir(ctx: Context): File = File(ctx.filesDir, DIR_NAME)

        /** True when every file Fenrir needs is on disk. */
        fun isInstalled(ctx: Context): Boolean {
            val d = modelDir(ctx)
            return listOf(
                "model.int8.onnx", "voices.bin", "tokens.txt",
                "lexicon-us-en.txt", "lexicon-zh.txt"
            ).all { File(d, it).length() > 0 } &&
                File(d, "espeak-ng-data").isDirectory
        }

        fun installedSizeMb(ctx: Context): Long {
            fun size(f: File): Long =
                if (f.isDirectory) f.listFiles()?.sumOf { size(it) } ?: 0 else f.length()
            return size(modelDir(ctx)) / (1024 * 1024)
        }
    }

    @Volatile private var generation = 0
    @Volatile private var worker: Thread? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var downloading = false
    private var tts: OfflineTts? = null

    /**
     * Download + verify + extract the model. [onProgress] gets
     * 0..100 (download) then -1 while extracting; callbacks on the
     * main handler. Safe to call again after a failure.
     */
    fun download(
        onProgress: (Int) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (downloading) {
            handler.post { onError("download already running") }
            return
        }
        downloading = true
        Thread {
            try {
                val archive = File(context.cacheDir, "kokoro.tar.bz2")
                downloadArchive(archive, onProgress)
                verify(archive)
                handler.post { onProgress(-1) }
                extract(archive)
                archive.delete()
                if (!isInstalled(context)) {
                    throw IllegalStateException("model files missing after extract")
                }
                handler.post { onDone() }
            } catch (e: Exception) {
                handler.post { onError(e.message ?: e.javaClass.simpleName) }
            } finally {
                downloading = false
            }
        }.start()
    }

    private fun downloadArchive(archive: File, onProgress: (Int) -> Unit) {
        var url = MODEL_URL
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 30000
                instanceFollowRedirects = false
            }
            val code = conn.responseCode
            if (code in 301..308) {
                url = conn.getHeaderField("Location")
                    ?: throw IllegalStateException("redirect with no location")
                conn.disconnect()
                if (++redirects > 5) throw IllegalStateException("too many redirects")
            } else if (code == 200) {
                break
            } else {
                throw IllegalStateException("HTTP $code downloading voice model")
            }
        }
        conn.inputStream.use { input ->
            FileOutputStream(archive).use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var lastPct = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val pct = (done * 100 / MODEL_BYTES).toInt()
                    if (pct != lastPct) {
                        lastPct = pct
                        handler.post { onProgress(pct) }
                    }
                }
            }
        }
        conn.disconnect()
    }

    private fun verify(archive: File) {
        if (archive.length() != MODEL_BYTES) {
            throw IllegalStateException(
                "download incomplete: ${archive.length()} of $MODEL_BYTES bytes"
            )
        }
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(archive).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        if (hex != MODEL_SHA256) {
            archive.delete()
            throw IllegalStateException("voice model checksum mismatch — try again")
        }
    }

    private fun extract(archive: File) {
        val root = context.filesDir.canonicalFile
        TarArchiveInputStream(
            BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive)))
        ).use { tar ->
            var entry = tar.nextEntry
            while (entry != null) {
                val out = File(root, entry.name).canonicalFile
                // Never write outside app files, whatever the archive says.
                if (out.path.startsWith(root.path)) {
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { tar.copyTo(it) }
                    }
                }
                entry = tar.nextEntry
            }
        }
    }

    private fun engine(): OfflineTts {
        tts?.let { return it }
        val d = modelDir(context).absolutePath
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = "$d/model.int8.onnx",
                    voices = "$d/voices.bin",
                    tokens = "$d/tokens.txt",
                    dataDir = "$d/espeak-ng-data",
                    lexicon = "$d/lexicon-us-en.txt,$d/lexicon-zh.txt",
                    lang = "en"
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu"
            ),
            maxNumSentences = 1
        )
        return OfflineTts(config = config).also { tts = it }
    }

    fun speak(
        text: String,
        onStart: () -> Unit,
        onDone: () -> Unit,
        onFallback: (String, String) -> Unit
    ) {
        stop()
        if (!isInstalled(context)) {
            handler.post {
                onFallback(text, "Kokoro voice not downloaded yet (settings, step 3)")
            }
            return
        }
        val sentences = VoiceHelper.sentences(VoiceHelper.cleanForSpeech(text))
        if (sentences.isEmpty()) {
            handler.post { onFallback(text, "nothing to say") }
            return
        }
        val gen = generation
        val previous = worker
        val thread = Thread {
            try { previous?.join(3000) } catch (_: InterruptedException) {}
            var started = false
            try {
                val engine = engine()
                for ((index, sentence) in sentences.withIndex()) {
                    if (gen != generation) return@Thread
                    val audio = engine.generate(
                        text = sentence, sid = SID_FENRIR, speed = 1.0f
                    )
                    if (audio.samples.isEmpty()) {
                        throw IllegalStateException("Kokoro produced no audio")
                    }
                    if (!started) {
                        started = true
                        handler.post { if (gen == generation) onStart() }
                    }
                    play(audio.samples, audio.sampleRate, gen)
                    if (gen != generation) return@Thread
                    if (index == sentences.lastIndex) {
                        handler.post { if (gen == generation) onDone() }
                    }
                }
            } catch (e: Exception) {
                if (gen == generation) {
                    val rest = if (started) "" else text
                    handler.post {
                        onFallback(rest, e.message ?: e.javaClass.simpleName)
                    }
                }
            }
        }
        worker = thread
        thread.start()
    }

    /** Float samples [-1,1] -> PCM16 AudioTrack, drained fully. */
    private fun play(samples: FloatArray, sampleRate: Int, gen: Int) {
        val pcm = ShortArray(samples.size) { i ->
            (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, 8192) * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = audioTrack
        try {
            audioTrack.play()
            var offset = 0
            while (offset < pcm.size && gen == generation) {
                val written = audioTrack.write(
                    pcm, offset, minOf(4096, pcm.size - offset),
                    AudioTrack.WRITE_BLOCKING
                )
                if (written < 0) throw IllegalStateException("audio write failed ($written)")
                offset += written
            }
            // Wait for the tail to actually play before releasing.
            val deadline = System.currentTimeMillis() +
                (pcm.size * 1000L / sampleRate) + 2000
            while (gen == generation &&
                audioTrack.playbackHeadPosition < pcm.size &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(50)
            }
        } finally {
            try { audioTrack.pause(); audioTrack.flush() } catch (_: Exception) {}
            audioTrack.release()
            if (track === audioTrack) track = null
        }
    }

    fun stop() {
        generation++
        try { track?.pause(); track?.flush() } catch (_: Exception) {}
    }
}
