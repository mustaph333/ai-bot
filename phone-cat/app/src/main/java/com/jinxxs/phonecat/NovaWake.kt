package com.jinxxs.phonecat

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Bixby-like wake for Nova (2026-12-20, Isaac: "i want him to
 * hear like bixby").
 *
 * Honest split: Bixby uses a Samsung low-power wake chip that
 * normal apps cannot touch. The closest free route is an
 * offline keyword spotter that hears ONLY the wake name, then
 * hands the mic to the normal recognizer for the command.
 *
 * Engine choice (researched 2026-12-20):
 *  - openWakeWord: smallest/best (~2.8 MB of TFLite models),
 *    and "Nova"/"Hey Nova" models exist — but downloads sit
 *    behind a sign-in on openwakeword.com (personal/
 *    non-commercial licence), so Nova cannot fetch one by
 *    itself. Training our own needs a big synthetic-speech
 *    pipeline. Future upgrade if Isaac downloads a model.
 *  - Porcupine: tiny and accurate, but a custom "Nova"
 *    keyword needs Picovoice's paid/enterprise tier now.
 *  - Vosk keyword spotting (chosen): free Apache-2.0, no
 *    account/key, grammar restricted to "nova" phrases +
 *    [unk]. Model vosk-model-small-en-us-0.15 is a 41 MB
 *    download (71 MB unpacked, ~300 MB RAM while loaded) —
 *    downloaded once in settings (Wi-Fi), verified by size +
 *    SHA-256, stored app-private. APK only grows by the
 *    native library (~10 MB arm64).
 *
 * Low battery: the mic stays open (like Bixby; Android shows
 * the mic dot), but the Vosk decoder only runs while there is
 * actual sound — an energy gate with an adaptive noise floor
 * and a 0.6s pre-roll ring means silence costs almost no CPU.
 * Audio never leaves the phone and is never saved.
 */
object NovaWake {
    const val MODEL_NAME = "vosk-model-small-en-us-0.15"
    const val MODEL_URL =
        "https://alphacephei.com/vosk/models/$MODEL_NAME.zip"
    const val MODEL_BYTES = 41_205_931L
    const val MODEL_SHA256 =
        "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"

    fun wakeDir(ctx: Context): File =
        File(ctx.filesDir, "nova-wake")

    fun modelDir(ctx: Context): File =
        File(wakeDir(ctx), MODEL_NAME)

    /** Installed = complete marker + the files Vosk loads. */
    fun isInstalled(ctx: Context): Boolean {
        val dir = modelDir(ctx)
        if (!File(dir, ".complete").isFile) return false
        return listOf(
            "am/final.mdl", "graph/HCLr.fst", "graph/Gr.fst",
            "conf/model.conf", "ivector/final.ie"
        ).all { File(dir, it).length() > 0 }
    }

    fun installedSizeMb(ctx: Context): Long {
        fun size(f: File): Long =
            if (f.isDirectory) f.listFiles()?.sumOf { size(it) } ?: 0L
            else f.length()
        return size(modelDir(ctx)) / (1024 * 1024)
    }

    fun deleteModel(ctx: Context) {
        wakeDir(ctx).deleteRecursively()
    }

    /**
     * Download + verify + unpack the model. Blocking: call on a
     * background thread. Progress 0..100. Throws with a plain
     * message on any failure; a half download never installs.
     */
    fun download(ctx: Context, progress: (Int) -> Unit) {
        val dir = wakeDir(ctx).apply { mkdirs() }
        val zip = File(dir, "$MODEL_NAME.zip.part")
        val staging = File(dir, "staging")
        try {
            var url = MODEL_URL
            var conn: HttpURLConnection? = null
            for (hop in 0..4) {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 20_000
                c.readTimeout = 30_000
                c.instanceFollowRedirects = false
                c.setRequestProperty("User-Agent", "xs-phone-cat")
                val code = c.responseCode
                if (code in 301..308) {
                    val loc = c.getHeaderField("Location")
                        ?: throw Exception("download redirect with no target")
                    url = URL(URL(url), loc).toString()
                    c.disconnect()
                    continue
                }
                if (code != 200) {
                    c.disconnect()
                    throw Exception("download failed (HTTP $code)")
                }
                conn = c
                break
            }
            val http = conn ?: throw Exception("download failed (redirects)")
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            http.inputStream.use { input ->
                FileOutputStream(zip).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        progress(
                            (done * 90 / MODEL_BYTES).toInt()
                                .coerceIn(0, 90))
                    }
                }
            }
            http.disconnect()
            if (done != MODEL_BYTES) {
                throw Exception(
                    "download incomplete ($done of $MODEL_BYTES bytes)")
            }
            val sha = digest.digest()
                .joinToString("") { "%02x".format(it) }
            if (sha != MODEL_SHA256) {
                throw Exception("download checksum mismatch — try again")
            }
            progress(92)
            staging.deleteRecursively()
            staging.mkdirs()
            unzipSafe(zip, staging)
            val unpacked = File(staging, MODEL_NAME)
            if (!File(unpacked, "am/final.mdl").isFile) {
                throw Exception("model archive looks wrong")
            }
            File(unpacked, ".complete").writeText(MODEL_SHA256)
            val target = modelDir(ctx)
            target.deleteRecursively()
            if (!unpacked.renameTo(target)) {
                unpacked.copyRecursively(target, overwrite = true)
                unpacked.deleteRecursively()
            }
            progress(100)
        } finally {
            zip.delete()
            staging.deleteRecursively()
        }
    }

    /** Unzip with path-traversal guard (entries stay inside). */
    private fun unzipSafe(zip: File, dest: File) {
        val destPath = dest.canonicalPath + File.separator
        ZipInputStream(BufferedInputStream(FileInputStream(zip))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val out = File(dest, entry.name)
                if (!out.canonicalPath.startsWith(destPath)) {
                    throw Exception("bad path in model archive")
                }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { zis.copyTo(it) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    /** Wake phrases for the grammar. Nova always; a renamed
     *  assistant is added when it is simple ASCII words Vosk
     *  can plausibly know. [unk] absorbs everything else. */
    fun phrases(assistantName: String): List<String> {
        val out = linkedSetOf(
            "nova", "hey nova", "ok nova", "okay nova")
        val name = assistantName.trim().lowercase(Locale.US)
        if (name.isNotEmpty() && name != "nova" &&
            name.all { it in 'a'..'z' || it == ' ' }
        ) {
            out.add(name)
            out.add("hey $name")
        }
        return out.toList()
    }

    fun grammarJson(assistantName: String): String {
        val arr = JSONArray()
        phrases(assistantName).forEach { arr.put(it) }
        arr.put("[unk]")
        return arr.toString()
    }

    /**
     * True when a Vosk result/partial JSON contains a wake
     * phrase as adjacent words, with mean word confidence at
     * or above [minConf] when confidences are present.
     */
    fun isWakeHit(
        json: String, assistantName: String, minConf: Float
    ): Boolean {
        return try {
            val obj = JSONObject(json)
            val text = (obj.optString("text")
                .ifBlank { obj.optString("partial") })
                .lowercase(Locale.US).trim()
            if (text.isEmpty()) return false
            val tokens = text.split(Regex("\\s+"))
                .filter { it.isNotEmpty() && it != "[unk]" }
            val hit = phrases(assistantName).any { phrase ->
                val words = phrase.split(" ")
                if (words.size > tokens.size) false
                else (0..tokens.size - words.size).any { i ->
                    tokens.subList(i, i + words.size) == words
                }
            }
            if (!hit) return false
            val wordsArr = obj.optJSONArray("result")
            if (wordsArr != null && wordsArr.length() > 0) {
                var sum = 0.0
                var count = 0
                for (i in 0 until wordsArr.length()) {
                    val w = wordsArr.optJSONObject(i) ?: continue
                    if (w.has("conf")) {
                        sum += w.optDouble("conf", 1.0)
                        count++
                    }
                }
                if (count > 0 && sum / count < minConf) return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * The always-on wake ear. One capture thread owns the mic,
 * the Vosk model and the recognizer. start()/stop() are safe
 * from any thread; stop() releases the mic so the command
 * recognizer can take it (never two captures at once — that
 * conflict broke hearing on the S9 before). The model stays
 * loaded between pauses; shutdown() frees it.
 */
class NovaWakeEngine(
    private val ctx: Context,
    private val onWake: () -> Unit,
    private val onError: (String) -> Unit,
    private val onLevel: (Float) -> Unit
) {
    @Volatile private var desired = false
    @Volatile private var generation = 0
    @Volatile private var closeAfterStop = false
    @Volatile private var closeGeneration = -1
    @Volatile private var recorder: AudioRecord? = null
    private var thread: Thread? = null
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var grammarFor = ""

    val isRunning: Boolean get() = desired

    @Synchronized
    fun start() {
        if (desired) return
        desired = true
        closeAfterStop = false
        val gen = ++generation
        val old = thread
        thread = Thread({
            // Never overlap the previous capture: it must have
            // released the mic and recognizer first.
            try { old?.join(3000) } catch (_: Exception) {}
            runLoop(gen)
        }, "nova-wake").apply { isDaemon = true; start() }
    }

    /** Pause capture, keep the model loaded for a fast resume.
     *  Generation bump makes a stop-then-start race safe: the
     *  old loop always exits, the new one always runs. */
    fun stop() {
        desired = false
        generation++
        try { recorder?.stop() } catch (_: Exception) {}
    }

    /** Stop and free the model (~300 MB RAM back). */
    @Synchronized
    fun shutdown() {
        closeAfterStop = true
        closeGeneration = generation
        val wasDesired = desired
        stop()
        if (!wasDesired && thread?.isAlive != true) closeModel()
    }

    private fun closeModel() {
        try { recognizer?.close() } catch (_: Exception) {}
        try { model?.close() } catch (_: Exception) {}
        recognizer = null
        model = null
        grammarFor = ""
    }

    @SuppressLint("MissingPermission")
    private fun runLoop(gen: Int) {
        var woke = false
        var failure: String? = null
        try {
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                failure = "mic permission missing"
                return
            }
            if (!NovaWake.isInstalled(ctx)) {
                failure = "wake model not downloaded"
                return
            }
            val name = Prefs.assistantName(ctx)
            if (model == null) {
                model = Model(NovaWake.modelDir(ctx).absolutePath)
            }
            if (recognizer == null || grammarFor != name) {
                try { recognizer?.close() } catch (_: Exception) {}
                recognizer = Recognizer(
                    model, SAMPLE_RATE.toFloat(),
                    NovaWake.grammarJson(name))
                recognizer?.setWords(true)
                recognizer?.setPartialWords(true)
                grammarFor = name
            }
            val rec = recognizer ?: run {
                failure = "wake recognizer failed to start"
                return
            }
            rec.reset()

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT)
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf * 2, SAMPLE_RATE))
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                failure = "mic busy (wake ear could not open it)"
                return
            }
            recorder = record
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                failure = "mic busy (wake ear could not start)"
                return
            }
            woke = captureLoop(record, rec, name, gen)
        } catch (e: Exception) {
            if (desired && gen == generation) {
                failure = "wake ear failed: ${e.message ?: e.javaClass.simpleName}"
            }
        } finally {
            try { recorder?.stop() } catch (_: Exception) {}
            try { recorder?.release() } catch (_: Exception) {}
            recorder = null
            if (gen == generation) desired = false
            if (closeAfterStop && gen == closeGeneration) closeModel()
            // Callbacks last: the mic is already free for the
            // command recognizer when onWake runs.
            if (gen == generation) {
                if (woke) onWake()
                else failure?.let { onError(it) }
            }
        }
    }

    /**
     * Energy-gated decode. Silence: only RMS math on 50 ms
     * frames (near-zero CPU), keeping a 0.6 s pre-roll ring.
     * Sound: pre-roll + live audio go to Vosk until 0.7 s of
     * quiet or 4 s max, then reset. Returns true on wake.
     */
    private fun captureLoop(
        record: AudioRecord, rec: Recognizer, name: String,
        gen: Int
    ): Boolean {
        val sensitivity = Prefs.wakeSensitivity(ctx)
        val marginDb = when (sensitivity) { 0 -> 15f; 2 -> 9f; else -> 12f }
        val minConf = when (sensitivity) { 0 -> 0.75f; 2 -> 0.45f; else -> 0.60f }
        val partialHitsNeeded = when (sensitivity) { 0 -> 3; 2 -> 1; else -> 2 }

        val frame = ShortArray(FRAME_SAMPLES)
        val preRoll = ShortArray(PRE_ROLL_SAMPLES)
        var preRollFilled = 0
        var noiseFloorDb = -55f
        var loudFrames = 0
        var active = false
        var activeFrames = 0
        var quietFrames = 0
        var partialHits = 0
        var levelTick = 0

        while (desired && gen == generation) {
            val n = record.read(frame, 0, frame.size)
            if (n <= 0) {
                if (!desired || gen != generation) break
                // Transient read error: brief pause, keep ear open.
                try { Thread.sleep(50) } catch (_: Exception) {}
                continue
            }
            val rmsDb = rmsDb(frame, n)
            if (++levelTick % 4 == 0) {
                onLevel(((rmsDb + 60f) / 55f).coerceIn(0f, 1f))
            }
            val threshold = max(-45f, noiseFloorDb + marginDb)
            val loud = rmsDb > threshold

            if (!active) {
                if (!loud) {
                    // Track the room: floor follows quiet slowly,
                    // so a fan/TV does not keep the decoder awake.
                    noiseFloorDb = (noiseFloorDb * 0.98f + rmsDb * 0.02f)
                        .coerceIn(-70f, -35f)
                    loudFrames = 0
                } else if (++loudFrames >= 2) {
                    active = true
                    activeFrames = 0
                    quietFrames = 0
                    partialHits = 0
                    rec.reset()
                    if (preRollFilled > 0) {
                        rec.acceptWaveForm(preRoll, preRollFilled)
                    }
                }
                // Keep the pre-roll ring fresh either way.
                pushPreRoll(preRoll, frame, n)
                preRollFilled = min(PRE_ROLL_SAMPLES, preRollFilled + n)
                if (!active) continue
            }

            // Active: decode this frame.
            activeFrames++
            val endpoint = rec.acceptWaveForm(frame, n)
            if (endpoint) {
                if (NovaWake.isWakeHit(rec.result, name, minConf)) {
                    return true
                }
                // Phrase ended, not Nova: back to silent watch.
                active = false
                loudFrames = 0
                preRollFilled = 0
                continue
            }
            if (NovaWake.isWakeHit(rec.partialResult, name, minConf)) {
                if (++partialHits >= partialHitsNeeded) return true
            } else {
                partialHits = 0
            }
            quietFrames = if (loud) 0 else quietFrames + 1
            val quietTooLong = quietFrames * FRAME_MS >= QUIET_END_MS
            val activeTooLong = activeFrames * FRAME_MS >= MAX_ACTIVE_MS
            if (quietTooLong || activeTooLong) {
                if (NovaWake.isWakeHit(rec.finalResult, name, minConf)) {
                    return true
                }
                rec.reset()
                active = false
                loudFrames = 0
                preRollFilled = 0
            }
        }
        return false
    }

    private fun pushPreRoll(ring: ShortArray, frame: ShortArray, n: Int) {
        if (n >= ring.size) {
            System.arraycopy(frame, n - ring.size, ring, 0, ring.size)
            return
        }
        System.arraycopy(ring, n, ring, 0, ring.size - n)
        System.arraycopy(frame, 0, ring, ring.size - n, n)
    }

    private fun rmsDb(frame: ShortArray, n: Int): Float {
        var sum = 0.0
        for (i in 0 until n) {
            val v = frame[i].toDouble()
            sum += v * v
        }
        val rms = sqrt(sum / max(1, n))
        if (rms < 1.0) return -90f
        return (20.0 * log10(rms / 32768.0)).toFloat()
    }

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val FRAME_SAMPLES = 800 // 50 ms
        private const val FRAME_MS = 50
        private const val PRE_ROLL_SAMPLES = 9600 // 0.6 s
        private const val QUIET_END_MS = 700
        private const val MAX_ACTIVE_MS = 4000
    }
}
