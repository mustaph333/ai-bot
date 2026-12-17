package com.jinxxs.phonecat

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Free voice for xs: Microsoft Edge "Read Aloud" neural TTS.
 *
 * Why: Gemini cloud voice is deep and natural, but its free quota runs
 * out (HTTP 429) and then xs falls back to the robotic phone voice.
 * Edge neural voices need NO key and NO quota — just internet.
 * Default voice en-US-AndrewNeural (warm male, Isaac's pick
 * 2026-12-17); Christopher, Eric, Roger and Guy are in settings.
 *
 * Protocol (the same one the edge-tts project speaks; UNOFFICIAL
 * endpoint, Microsoft can change/break it at any time — the fallback
 * chain Gemini -> Edge -> phone voice covers that):
 *
 *   WSS wss://api.msedgeservices.com/tts/cognitiveservices/websocket/v1
 *       ?Ocp-Apim-Subscription-Key=<trusted client token>
 *       &ConnectionId=<uuid hex>
 *       &Sec-MS-GEC=<token, below>
 *       &Sec-MS-GEC-Version=1-159.0.4402.55
 *   Fallback host (pre-Oct-2026 endpoint, now 403s for many regions):
 *   WSS wss://speech.platform.bing.com/consumer/speech/synthesize/
 *       readaloud/edge/v1?TrustedClientToken=<same token>&...
 *
 *   Sec-MS-GEC = UPPERCASE hex SHA-256 of
 *     "<windows-filetime-ticks><trusted client token>"
 *   where ticks = (unixSeconds + 11644473600) rounded DOWN to a
 *   5-minute boundary, times 10^7 (100 ns ticks). On HTTP 403 the
 *   server Date header is used to correct local clock skew and the
 *   handshake is retried once (what edge-tts does).
 *
 *   Handshake headers must look like Edge: Origin
 *   chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold and a matching
 *   Chrome/Edg User-Agent (major version must match Sec-MS-GEC-Version).
 *
 *   Then two text messages:
 *     Path:speech.config  (JSON: outputFormat
 *                          audio-24khz-48kbitrate-mono-mp3, boundaries off)
 *     Path:ssml           (SSML with the voice + escaped sentence)
 *   Replies: binary messages whose first 2 bytes are a big-endian
 *   header length; header contains "Path:audio", the rest is MP3.
 *   A text message with "Path:turn.end" ends the sentence.
 *
 * No third-party dependencies: the WebSocket client is implemented by
 * hand over SSLSocket (HTTP upgrade handshake, masked client frames,
 * ping->pong, fragmented-message reassembly). MP3 sentences are played
 * with MediaPlayer from a temp cache file, prefetching the next
 * sentence while the current one plays (same queue shape as GeminiTts).
 * Any failure calls [onFallback] with the not-yet-spoken text and a
 * short exact reason so the caller can drop to the phone voice.
 */
class EdgeTts(private val context: Context, private val handler: Handler) {

    companion object {
        // Edge's public read-aloud client token (not Isaac's secret;
        // it ships inside Edge itself and in every edge-tts client).
        private const val TRUSTED_CLIENT_TOKEN =
            "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        // Must stay plausible/current: Microsoft 403s stale versions and
        // a User-Agent whose major version disagrees with this string.
        // Bump this one constant when Edge voice suddenly 403s everywhere.
        private const val CHROMIUM_FULL_VERSION = "159.0.4402.55"
        private val CHROMIUM_MAJOR = CHROMIUM_FULL_VERSION.substringBefore(".")
        private const val SEC_MS_GEC_VERSION = "1-$CHROMIUM_FULL_VERSION"
        private const val OUTPUT_FORMAT = "audio-24khz-48kbitrate-mono-mp3"
        private const val WIN_EPOCH_SECONDS = 11644473600.0
        private const val CONNECT_TIMEOUT_MS = 4000 // per address; IPv4 first
        private const val HANDSHAKE_TIMEOUT_MS = 15000
        private const val READ_TIMEOUT_MS = 20000
        const val MAX_FRAME_BYTES = 4 * 1024 * 1024
        const val MAX_AUDIO_BYTES = 8 * 1024 * 1024

        val VOICES = listOf(
            "en-US-AndrewNeural",
            "en-US-ChristopherNeural",
            "en-US-EricNeural",
            "en-US-RogerNeural",
            "en-US-GuyNeural"
        )
        const val DEFAULT_VOICE = "en-US-AndrewNeural"

        /** (host, path, token query-parameter name), best first. */
        private val ENDPOINTS = listOf(
            Triple(
                "api.msedgeservices.com",
                "/tts/cognitiveservices/websocket/v1",
                "Ocp-Apim-Subscription-Key"
            ),
            Triple(
                "speech.platform.bing.com",
                "/consumer/speech/synthesize/readaloud/edge/v1",
                "TrustedClientToken"
            )
        )
    }

    @Volatile private var generation = 0
    @Volatile private var clockSkewSeconds = 0.0
    @Volatile private var activeSocket: SSLSocket? = null
    @Volatile private var player: MediaPlayer? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var lastError: String? = null
    private val fetchPool = Executors.newSingleThreadExecutor()
    private val random = SecureRandom()

    /**
     * Speak [text] in [voiceName]. Callbacks run on the main thread:
     * [onStart] when audio actually starts, [onDone] after the last
     * sentence, [onFallback] with the remaining text if Edge fails.
     * A new speak() replaces any current speech.
     */
    fun speak(
        voiceName: String,
        text: String,
        onStart: () -> Unit,
        onDone: () -> Unit,
        onFallback: (String, String) -> Unit
    ) {
        stop()
        val sentences = VoiceHelper.sentences(VoiceHelper.cleanForSpeech(text))
        if (sentences.isEmpty()) {
            handler.post { onFallback(text, "nothing to say") }
            return
        }
        val voice = if (voiceName in VOICES) voiceName else DEFAULT_VOICE
        val gen = generation
        val previous = worker
        val thread = Thread {
            // Never overlap two voices: wait for the replaced worker to
            // finish tearing down before fetching/playing.
            try { previous?.join(3000) } catch (_: InterruptedException) {}
            if (gen != generation) return@Thread
            var started = false
            try {
                var clip: ByteArray? = fetchMp3(voice, sentences[0])
                for (i in sentences.indices) {
                    if (gen != generation) return@Thread // stopped/replaced
                    val current = clip
                    if (current == null) {
                        // Prefetch failed: hand the rest to the phone voice.
                        val rest = sentences.drop(i).joinToString(" ")
                        val why = lastError ?: "Edge voice failed"
                        handler.post { if (gen == generation) onFallback(rest, why) }
                        return@Thread
                    }
                    // Prefetch the next sentence while this one plays.
                    var next: Future<ByteArray?>? = null
                    if (i + 1 < sentences.size) {
                        val nextText = sentences[i + 1]
                        next = fetchPool.submit<ByteArray?> {
                            try { fetchMp3(voice, nextText) }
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

    /** Stop current Edge speech immediately (fetch + playback). */
    fun stop() {
        generation++
        try { activeSocket?.close() } catch (_: Exception) {}
        activeSocket = null
        try { player?.stop() } catch (_: Exception) {}
        // The playback thread owns release(); stopping here makes its
        // completion wait return so it can tear down cleanly.
    }

    private fun reason(e: Exception): String =
        (e.message ?: e.javaClass.simpleName).take(160)

    // ---------- Sec-MS-GEC token ----------

    /** SHA-256 of 5-minute-rounded Windows file-time ticks + token. */
    private fun secMsGec(): String {
        var ticks = System.currentTimeMillis() / 1000.0 +
            clockSkewSeconds + WIN_EPOCH_SECONDS
        ticks -= ticks % 300.0
        ticks *= 1e9 / 100.0 // seconds -> 100 ns ticks
        // Same IEEE-754 double formatting edge-tts uses ("{:.0f}").
        val payload = String.format(Locale.US, "%.0f", ticks) + TRUSTED_CLIENT_TOKEN
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.US_ASCII))
        return digest.joinToString("") { "%02X".format(it) }
    }

    // ---------- synthesis fetch (one sentence -> MP3 bytes) ----------

    private class HandshakeError(val code: Int, val serverDate: String?) :
        Exception("Edge voice handshake HTTP $code")

    /** Try the current endpoint, then the legacy one. A 403 with a Date
     *  header far from our clock adjusts the skew and retries once. */
    private fun fetchMp3(voiceName: String, sentence: String): ByteArray {
        var last: Exception? = null
        for ((host, path, tokenParam) in ENDPOINTS) {
            try {
                return fetchMp3From(host, path, tokenParam, voiceName, sentence)
            } catch (e: HandshakeError) {
                last = e
                if (e.code == 403 && adjustClockSkew(e.serverDate)) {
                    try {
                        return fetchMp3From(host, path, tokenParam, voiceName, sentence)
                    } catch (e2: Exception) {
                        last = e2
                    }
                }
                // else: fall through to the next endpoint
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("Edge voice failed")
    }

    /** True if the server clock differs enough to change the token. */
    private fun adjustClockSkew(serverDate: String?): Boolean {
        if (serverDate.isNullOrBlank()) return false
        val parsed = try {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                .parse(serverDate)?.time
        } catch (_: Exception) { null } ?: return false
        val skew = parsed / 1000.0 - System.currentTimeMillis() / 1000.0
        if (kotlin.math.abs(skew - clockSkewSeconds) < 30.0) return false
        clockSkewSeconds = skew
        return true
    }

    private fun fetchMp3From(
        host: String, path: String, tokenParam: String,
        voiceName: String, sentence: String
    ): ByteArray {
        val connectionId = UUID.randomUUID().toString().replace("-", "")
        val query = "$tokenParam=$TRUSTED_CLIENT_TOKEN" +
            "&ConnectionId=$connectionId" +
            "&Sec-MS-GEC=${secMsGec()}" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"
        val socket = connectTls(host)
        activeSocket = socket
        try {
            val input = socket.inputStream
            val output = socket.outputStream
            handshake(socket, host, path, query)
            val ws = WsConnection(input, output, random)

            val config = "{\"context\":{\"synthesis\":{\"audio\":{" +
                "\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\"," +
                "\"wordBoundaryEnabled\":\"false\"}," +
                "\"outputFormat\":\"$OUTPUT_FORMAT\"}}}}"
            ws.sendText(
                "X-Timestamp:${dateString()}\r\n" +
                    "Content-Type:application/json; charset=utf-8\r\n" +
                    "Path:speech.config\r\n\r\n" + config
            )
            val ssml = "<speak version='1.0' " +
                "xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
                "<voice name='$voiceName'>" +
                "<prosody pitch='+0Hz' rate='+0%' volume='+0%'>" +
                escapeXml(sentence) +
                "</prosody></voice></speak>"
            ws.sendText(
                "X-RequestId:$connectionId\r\n" +
                    "Content-Type:application/ssml+xml\r\n" +
                    "X-Timestamp:${dateString()}Z\r\n" +
                    "Path:ssml\r\n\r\n" + ssml
            )

            val audio = ByteArrayOutputStream()
            val deadline = System.currentTimeMillis() + 45000
            while (System.currentTimeMillis() < deadline) {
                val (opcode, payload) = ws.receiveMessage()
                    ?: break // server closed
                when (opcode) {
                    WsConnection.OP_TEXT -> {
                        val msg = String(payload, Charsets.UTF_8)
                        if ("Path:turn.end" in msg) {
                            if (audio.size() == 0) {
                                throw IllegalStateException(
                                    "Edge voice: no audio received"
                                )
                            }
                            return audio.toByteArray()
                        }
                        // turn.start / response / audio.metadata: ignore
                    }
                    WsConnection.OP_BINARY -> {
                        if (payload.size < 2) continue
                        val headerLen =
                            ((payload[0].toInt() and 0xFF) shl 8) or
                                (payload[1].toInt() and 0xFF)
                        if (2 + headerLen > payload.size) continue
                        val header = String(
                            payload, 2, headerLen, Charsets.UTF_8
                        )
                        if ("Path:audio" in header) {
                            val chunk = payload.size - 2 - headerLen
                            if (audio.size() + chunk > MAX_AUDIO_BYTES) {
                                throw IllegalStateException(
                                    "Edge voice: audio too large"
                                )
                            }
                            audio.write(payload, 2 + headerLen, chunk)
                        }
                    }
                    WsConnection.OP_CLOSE -> break
                }
            }
            if (audio.size() == 0) {
                throw IllegalStateException("Edge voice: no audio received")
            }
            return audio.toByteArray()
        } finally {
            if (activeSocket === socket) activeSocket = null
            try { socket.close() } catch (_: Exception) {}
        }
    }

    /**
     * Connect trying EVERY resolved address, IPv4 first, short
     * timeout each. Isaac's network handed us an IPv6 address for
     * speech.platform.bing.com that black-holed (10s timeout in the
     * screenshot) while IPv4 would have worked — a raw SSLSocket does
     * no happy-eyeballs fallback, so we do it by hand. SNI and the
     * HTTPS endpoint check always use the HOSTNAME, never the IP.
     */
    private fun connectTls(host: String): SSLSocket {
        val addresses = InetAddress.getAllByName(host).toList()
            .sortedBy { if (it is Inet4Address) 0 else 1 }
        if (addresses.isEmpty()) {
            throw IllegalStateException("Edge voice: no address for $host")
        }
        var last: Exception? = null
        for (address in addresses) {
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val socket = factory.createSocket() as SSLSocket
            try {
                socket.connect(InetSocketAddress(address, 443), CONNECT_TIMEOUT_MS)
                socket.soTimeout = HANDSHAKE_TIMEOUT_MS
                val params = socket.sslParameters
                params.serverNames = listOf(SNIHostName(host))
                params.endpointIdentificationAlgorithm = "HTTPS"
                if (Build.VERSION.SDK_INT >= 29) {
                    // The service expects HTTP/1.1 upgrade; without
                    // ALPN some edges tarpit the handshake.
                    params.applicationProtocols = arrayOf("http/1.1")
                }
                socket.sslParameters = params
                socket.startHandshake()
                socket.soTimeout = READ_TIMEOUT_MS
                return socket
            } catch (e: Exception) {
                last = e
                try { socket.close() } catch (_: Exception) {}
                // try the next address (IPv6 after IPv4, etc.)
            }
        }
        throw IllegalStateException(
            "Edge voice: cannot connect to $host " +
                "(${addresses.size} addresses tried): " +
                (last?.message ?: last?.javaClass?.simpleName ?: "unknown")
        )
    }

    /** HTTP/1.1 WebSocket upgrade; throws [HandshakeError] unless 101. */
    private fun handshake(socket: SSLSocket, host: String, path: String, query: String) {
        val keyBytes = ByteArray(16).also { random.nextBytes(it) }
        val key = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
        val muid = UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US)
        val request = buildString {
            append("GET $path?$query HTTP/1.1\r\n")
            append("Host: $host\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: $key\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("Pragma: no-cache\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Origin: chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold\r\n")
            append("Accept-Encoding: gzip, deflate, br\r\n")
            append("Accept-Language: en-US,en;q=0.9\r\n")
            append(
                "User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                    "AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/$CHROMIUM_MAJOR.0.0.0 Safari/537.36 " +
                    "Edg/$CHROMIUM_MAJOR.0.0.0\r\n"
            )
            append("Cookie: muid=$muid;\r\n")
            append("\r\n")
        }
        socket.outputStream.write(request.toByteArray(Charsets.US_ASCII))
        socket.outputStream.flush()

        // Read response headers byte-wise so no frame bytes are swallowed
        // into a buffered reader (server speaks only after our messages,
        // but leftover bytes are handed to the frame reader anyway).
        val head = ByteArrayOutputStream()
        val input = socket.inputStream
        var matched = 0
        val terminator = byteArrayOf(13, 10, 13, 10)
        while (head.size() < 16384) {
            val b = input.read()
            if (b < 0) throw IllegalStateException("Edge voice: closed in handshake")
            head.write(b)
            matched = if (b.toByte() == terminator[matched]) matched + 1 else
                if (b == 13) 1 else 0
            if (matched == 4) break
        }
        val headText = String(head.toByteArray(), Charsets.US_ASCII)
        val statusLine = headText.lineSequence().firstOrNull() ?: ""
        val code = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: -1
        if (code != 101) {
            val date = headText.lineSequence()
                .firstOrNull { it.startsWith("Date:", ignoreCase = true) }
                ?.substringAfter(":")?.trim()
            throw HandshakeError(code, date)
        }
        // Verify Sec-WebSocket-Accept when present (RFC 6455).
        val accept = headText.lineSequence()
            .firstOrNull { it.startsWith("Sec-WebSocket-Accept:", ignoreCase = true) }
            ?.substringAfter(":")?.trim()
        if (accept != null) {
            val expected = Base64.encodeToString(
                MessageDigest.getInstance("SHA-1").digest(
                    (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                        .toByteArray(Charsets.US_ASCII)
                ),
                Base64.NO_WRAP
            )
            if (accept != expected) {
                throw IllegalStateException("Edge voice: bad handshake accept")
            }
        }
    }

    /** JS-style date string the service expects in message headers. */
    private fun dateString(): String {
        val format = SimpleDateFormat(
            "EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'",
            Locale.US
        )
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date())
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    // ---------- MP3 playback ----------

    /** Play one MP3 sentence and wait until heard (or stopped). */
    private fun playMp3(mp3: ByteArray, gen: Int) {
        val file = File.createTempFile("xs-edge-", ".mp3", context.cacheDir)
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
                // Poll completion; stop() interrupts via generation and
                // MediaPlayer.stop() from the caller thread.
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

    // ---------- minimal WebSocket client (RFC 6455, client side) ----------

    /**
     * Just enough WebSocket for this service: masked client text frames,
     * server frame parsing with 16/64-bit lengths, fragmented message
     * reassembly, ping -> pong, close. No extensions are offered, so
     * permessage-deflate never applies; an RSV1 frame is an error.
     */
    private class WsConnection(
        private val input: InputStream,
        private val output: OutputStream,
        private val random: SecureRandom
    ) {
        companion object {
            const val OP_CONTINUATION = 0x0
            const val OP_TEXT = 0x1
            const val OP_BINARY = 0x2
            const val OP_CLOSE = 0x8
            const val OP_PING = 0x9
            const val OP_PONG = 0xA
        }

        fun sendText(text: String) = sendFrame(OP_TEXT, text.toByteArray(Charsets.UTF_8))

        fun sendFrame(opcode: Int, payload: ByteArray) {
            val mask = ByteArray(4).also { random.nextBytes(it) }
            val out = ByteArrayOutputStream(payload.size + 14)
            out.write(0x80 or opcode) // FIN + opcode
            when {
                payload.size < 126 -> out.write(0x80 or payload.size)
                payload.size <= 0xFFFF -> {
                    out.write(0x80 or 126)
                    out.write(payload.size shr 8)
                    out.write(payload.size)
                }
                else -> {
                    out.write(0x80 or 127)
                    val len = payload.size.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        out.write((len shr shift).toInt())
                    }
                }
            }
            out.write(mask)
            for (i in payload.indices) {
                out.write(payload[i].toInt() xor mask[i % 4].toInt())
            }
            output.write(out.toByteArray())
            output.flush()
        }

        /** Next complete message (opcode, payload); null on clean EOF.
         *  Control frames are handled inline (ping answered with pong). */
        fun receiveMessage(): Pair<Int, ByteArray>? {
            var fragmentOpcode = -1
            var fragments: ByteArrayOutputStream? = null
            while (true) {
                val frame = readFrame() ?: return null
                val (fin, opcode, payload) = frame
                when (opcode) {
                    OP_PING -> {
                        sendFrame(OP_PONG, payload)
                        continue
                    }
                    OP_PONG -> continue
                    OP_CLOSE -> {
                        try { sendFrame(OP_CLOSE, ByteArray(0)) } catch (_: Exception) {}
                        return OP_CLOSE to payload
                    }
                    OP_CONTINUATION -> {
                        val acc = fragments
                            ?: throw IllegalStateException("Edge voice: stray fragment")
                        acc.write(payload)
                        if (acc.size() > MAX_FRAME_BYTES) {
                            throw IllegalStateException("Edge voice: message too large")
                        }
                        if (fin) return fragmentOpcode to acc.toByteArray()
                    }
                    OP_TEXT, OP_BINARY -> {
                        if (fin) return opcode to payload
                        fragmentOpcode = opcode
                        fragments = ByteArrayOutputStream().apply { write(payload) }
                    }
                    else -> throw IllegalStateException(
                        "Edge voice: unknown opcode $opcode"
                    )
                }
            }
        }

        private data class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

        private fun readFrame(): Frame? {
            val b0 = input.read()
            if (b0 < 0) return null
            val b1 = readByteOrThrow()
            val fin = b0 and 0x80 != 0
            if (b0 and 0x40 != 0) { // RSV1: compression we never offered
                throw IllegalStateException("Edge voice: compressed frame")
            }
            val opcode = b0 and 0x0F
            val masked = b1 and 0x80 != 0
            var length = (b1 and 0x7F).toLong()
            when (length) {
                126L -> length = ((readByteOrThrow() shl 8) or readByteOrThrow()).toLong()
                127L -> {
                    length = 0
                    repeat(8) { length = (length shl 8) or readByteOrThrow().toLong() }
                }
            }
            if (length < 0 || length > MAX_FRAME_BYTES) {
                throw IllegalStateException("Edge voice: frame too large")
            }
            val mask = if (masked) readExactly(4) else null
            val payload = readExactly(length.toInt())
            if (mask != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
            }
            return Frame(fin, opcode, payload)
        }

        private fun readByteOrThrow(): Int {
            val b = input.read()
            if (b < 0) throw IllegalStateException("Edge voice: connection closed")
            return b
        }

        private fun readExactly(count: Int): ByteArray {
            val buffer = ByteArray(count)
            var offset = 0
            while (offset < count) {
                val read = input.read(buffer, offset, count - offset)
                if (read < 0) {
                    throw IllegalStateException("Edge voice: connection closed")
                }
                offset += read
            }
            return buffer
        }
    }
}
