package com.jinxxs.phonecat

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Simple on-phone voiceprint (EXPERIMENTAL, not security-grade).
 *
 * Enrollment: 3 short AudioRecord samples in settings -> averaged
 * features (median pitch, spectral band energies, centroid, zero
 * crossing rate) stored locally in Prefs. Live check: a parallel
 * AudioRecord capture runs beside the speech recognizer during
 * always-hear sessions and the phrase's features are compared.
 *
 * Honest limits: this is pitch/timbre matching, not real speaker
 * ID. A similar voice, TV, or a bad mic angle can fool it, and on
 * some phones AudioRecord + SpeechRecognizer fight over the mic —
 * then capture comes back silent/unavailable and the command is
 * ALLOWED (never block Isaac because the check could not run).
 */
object VoicePrint {
    const val SAMPLE_RATE = 16000
    /** Lenient on purpose: false-rejecting Isaac is worse than
     *  occasionally answering someone else. */
    const val MATCH_THRESHOLD = 0.55f

    class Features(
        val pitchHz: Float,
        val centroidHz: Float,
        val bands: FloatArray, // 6 relative band energies, sum ~1
        val zcr: Float,
        val voicedSeconds: Float
    ) {
        fun serialize(): String =
            (listOf(pitchHz, centroidHz, zcr, voicedSeconds) + bands.toList())
                .joinToString(",") { "%.4f".format(it) }

        companion object {
            fun parse(s: String): Features? {
                val v = s.split(",").mapNotNull { it.toFloatOrNull() }
                if (v.size < 10) return null
                return Features(v[0], v[1], v.subList(4, 10).toFloatArray(), v[2], v[3])
            }
        }
    }

    fun average(list: List<Features>): Features? {
        if (list.isEmpty()) return null
        val bands = FloatArray(6) { i -> list.map { it.bands[i] }.average().toFloat() }
        return Features(
            pitchHz = list.map { it.pitchHz }.average().toFloat(),
            centroidHz = list.map { it.centroidHz }.average().toFloat(),
            bands = bands,
            zcr = list.map { it.zcr }.average().toFloat(),
            voicedSeconds = list.map { it.voicedSeconds }.sum()
        )
    }

    /** 0..1 similarity: pitch 40%, spectral bands 40%, centroid 20%. */
    fun similarity(a: Features, b: Features): Float {
        fun ratioScore(x: Float, y: Float): Float {
            if (x <= 0f || y <= 0f) return 0.5f // unknown pitch: neutral
            val r = abs(ln((x / y).toDouble())).toFloat() // 0 = identical
            return (1f - min(r / 0.7f, 1f)).coerceIn(0f, 1f)
        }
        var dot = 0f; var na = 0f; var nb = 0f
        for (i in 0 until 6) {
            dot += a.bands[i] * b.bands[i]
            na += a.bands[i] * a.bands[i]
            nb += b.bands[i] * b.bands[i]
        }
        val cosine = if (na > 0f && nb > 0f) dot / sqrt(na * nb) else 0.5f
        return (0.4f * ratioScore(a.pitchHz, b.pitchHz) +
            0.4f * cosine +
            0.2f * ratioScore(a.centroidHz, b.centroidHz)).coerceIn(0f, 1f)
    }

    /** Blocking record (call on a background thread). Null on failure. */
    fun recordSample(seconds: Float = 3.5f): Features? {
        val pcm = capturePcm((SAMPLE_RATE * seconds).toInt()) ?: return null
        return analyze(pcm)
    }

    private fun newRecorder(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
        for (source in intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )) {
            try {
                val rec = AudioRecord(
                    source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, max(minBuf, SAMPLE_RATE)
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) return rec
                rec.release()
            } catch (_: Exception) {}
        }
        return null
    }

    private fun capturePcm(maxSamples: Int): ShortArray? {
        val rec = newRecorder() ?: return null
        val out = ShortArray(maxSamples)
        var filled = 0
        try {
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) return null
            while (filled < maxSamples) {
                val n = rec.read(out, filled, maxSamples - filled)
                if (n <= 0) break
                filled += n
            }
        } catch (_: Exception) {
            return null
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
        }
        if (filled < SAMPLE_RATE / 2) return null
        return out.copyOf(filled)
    }

    /**
     * Parallel capture beside the recognizer. Start/stop from the
     * main thread; reading happens on its own thread. If the phone
     * will not share the mic, samples come back silent and
     * [stopAndAnalyze] returns null (= check unavailable, allow).
     */
    class LiveCapture {
        @Volatile private var running = false
        private var thread: Thread? = null
        private val chunks = mutableListOf<ShortArray>()
        @Volatile var failed = false
            private set

        fun start() {
            if (running) return
            running = true
            failed = false
            chunks.clear()
            thread = Thread {
                val rec = newRecorder()
                if (rec == null) { failed = true; running = false; return@Thread }
                try {
                    rec.startRecording()
                    if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        failed = true
                    } else {
                        val buf = ShortArray(SAMPLE_RATE / 10) // 100ms
                        var total = 0
                        while (running && total < SAMPLE_RATE * 30) {
                            val n = rec.read(buf, 0, buf.size)
                            if (n > 0) {
                                synchronized(chunks) { chunks.add(buf.copyOf(n)) }
                                total += n
                            } else if (n < 0) { failed = true; break }
                        }
                    }
                } catch (_: Exception) {
                    failed = true
                } finally {
                    try { rec.stop() } catch (_: Exception) {}
                    rec.release()
                }
            }.apply { isDaemon = true; start() }
        }

        /** Stop and analyze; null = unavailable/silent/too short. */
        fun stopAndAnalyze(): Features? {
            if (!running && thread == null) return null
            running = false
            try { thread?.join(600) } catch (_: Exception) {}
            thread = null
            if (failed) return null
            val all: ShortArray
            synchronized(chunks) {
                val total = chunks.sumOf { it.size }
                if (total < SAMPLE_RATE / 2) return null
                all = ShortArray(total)
                var pos = 0
                for (c in chunks) { c.copyInto(all, pos); pos += c.size }
                chunks.clear()
            }
            // Silent capture = mic was not shared; not Isaac being quiet.
            var peak = 0
            for (s in all) peak = max(peak, abs(s.toInt()))
            if (peak < 300) return null
            return analyze(all)
        }

        fun discard() {
            running = false
            try { thread?.join(300) } catch (_: Exception) {}
            thread = null
            synchronized(chunks) { chunks.clear() }
        }
    }

    /** Features from PCM16 mono 16kHz. Null if not enough voiced audio. */
    fun analyze(pcm: ShortArray): Features? {
        val frame = 400 // 25ms
        val hop = 200
        val pitches = mutableListOf<Float>()
        val bandSums = DoubleArray(6)
        var centroidSum = 0.0
        var centroidFrames = 0
        var zcrSum = 0.0
        var voiced = 0
        // Band edges (Hz): voice fundamentals + formants + sibilance.
        val edges = doubleArrayOf(100.0, 300.0, 600.0, 1200.0, 2400.0, 4000.0, 7000.0)

        var start = 0
        while (start + frame <= pcm.size) {
            var energy = 0.0
            var crossings = 0
            for (i in start until start + frame) {
                val v = pcm[i] / 32768.0
                energy += v * v
                if (i > start && (pcm[i] >= 0) != (pcm[i - 1] >= 0)) crossings++
            }
            val rms = sqrt(energy / frame)
            if (rms > 0.02) { // voiced-ish frame
                voiced++
                zcrSum += crossings.toDouble() / frame
                pitchOf(pcm, start, frame)?.let { pitches.add(it) }
                // Goertzel energy at each band centre.
                var frameTotal = 0.0
                val frameBands = DoubleArray(6)
                for (b in 0 until 6) {
                    val centre = sqrt(edges[b] * edges[b + 1])
                    frameBands[b] = goertzel(pcm, start, frame, centre)
                    frameTotal += frameBands[b]
                }
                if (frameTotal > 0) {
                    var weighted = 0.0
                    for (b in 0 until 6) {
                        bandSums[b] += frameBands[b] / frameTotal
                        weighted += sqrt(edges[b] * edges[b + 1]) *
                            (frameBands[b] / frameTotal)
                    }
                    centroidSum += weighted
                    centroidFrames++
                }
            }
            start += hop
        }
        val voicedSeconds = voiced * hop.toFloat() / SAMPLE_RATE
        if (voicedSeconds < 0.4f || centroidFrames == 0) return null
        val bandTotal = bandSums.sum()
        if (bandTotal <= 0) return null
        val bands = FloatArray(6) { (bandSums[it] / bandTotal).toFloat() }
        val pitch = if (pitches.isEmpty()) 0f
            else pitches.sorted()[pitches.size / 2]
        return Features(
            pitchHz = pitch,
            centroidHz = (centroidSum / centroidFrames).toFloat(),
            bands = bands,
            zcr = (zcrSum / max(voiced, 1)).toFloat(),
            voicedSeconds = voicedSeconds
        )
    }

    /** Autocorrelation pitch, 70–400 Hz. Null if no clear period. */
    private fun pitchOf(pcm: ShortArray, start: Int, len: Int): Float? {
        val minLag = SAMPLE_RATE / 400
        val maxLag = min(SAMPLE_RATE / 70, len - 1)
        var bestLag = -1
        var bestCorr = 0.0
        var energy0 = 0.0
        for (i in 0 until len) {
            val v = pcm[start + i] / 32768.0
            energy0 += v * v
        }
        if (energy0 <= 0) return null
        for (lag in minLag..maxLag) {
            var corr = 0.0
            for (i in 0 until len - lag) {
                corr += (pcm[start + i] / 32768.0) * (pcm[start + i + lag] / 32768.0)
            }
            val norm = corr / energy0
            if (norm > bestCorr) { bestCorr = norm; bestLag = lag }
        }
        if (bestLag <= 0 || bestCorr < 0.35) return null
        return SAMPLE_RATE.toFloat() / bestLag
    }

    private fun goertzel(pcm: ShortArray, start: Int, len: Int, freq: Double): Double {
        val w = 2.0 * Math.PI * freq / SAMPLE_RATE
        val coeff = 2.0 * cos(w)
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0
        for (i in 0 until len) {
            s0 = (pcm[start + i] / 32768.0) + coeff * s1 - s2
            s2 = s1; s1 = s0
        }
        return max(s1 * s1 + s2 * s2 - coeff * s1 * s2, 0.0)
    }
}
