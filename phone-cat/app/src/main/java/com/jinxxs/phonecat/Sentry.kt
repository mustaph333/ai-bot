package com.jinxxs.phonecat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Sentry mode (Isaac 2026-12-19, from the Jarvis reel):
 * "sentry mode on" arms a motion guard. While armed AND the
 * screen is off / phone locked, sustained accelerometer
 * motion (someone picks the phone up and moves with it)
 * triggers: optional loud alarm, a front-camera photo saved
 * locally (only if Isaac granted CAMERA in settings), coarse
 * location, a high-priority notification, and — ONLY if Isaac
 * typed his own Telegram bot token + chat id into settings —
 * the photo/alert sent to his own Telegram. No token is
 * hardcoded or logged; empty fields = everything stays on
 * the phone. Disarm: "sentry off", tap the cat, settings
 * switch, or unlocking the phone (owner authentication).
 * 10s arm grace + 5min alert cooldown stop self-trigger spam.
 */
object Sentry {

    sealed class Command {
        object Arm : Command()
        object Disarm : Command()
        object Status : Command()
    }

    /** Parse a normalized phrase. Null = not sentry. */
    fun parse(raw: String): Command? {
        val t = raw.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        return when (t) {
            "sentry mode on", "sentry on", "arm sentry",
            "sentry arm", "guard mode on", "guard on",
            "turn on sentry", "turn sentry on",
            "enable sentry", "start sentry",
            "sentry mode", "guard my phone" -> Command.Arm
            "sentry mode off", "sentry off", "disarm sentry",
            "sentry disarm", "guard mode off", "guard off",
            "turn off sentry", "turn sentry off",
            "disable sentry", "stop sentry" -> Command.Disarm
            "sentry status", "is sentry on", "sentry",
            "guard status" -> Command.Status
            else -> null
        }
    }

    fun hasCameraPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    fun sentryDir(ctx: Context): File =
        File(ctx.filesDir, "sentry").apply { mkdirs() }

    fun lastPhoto(ctx: Context): File? =
        sentryDir(ctx).listFiles()
            ?.filter { it.name.matches(Regex("""sentry-\d+\.jpg""")) }
            ?.maxByOrNull { it.lastModified() }

    /**
     * Sustained-motion detector. Gravity is low-pass filtered
     * out; linear acceleration above [THRESHOLD] must persist
     * (several samples over ~0.6s) before firing, so a single
     * table bump does not trigger. A hard jolt counts extra.
     */
    class MotionDetector(
        private val ctx: Context,
        private val onMotion: () -> Unit
    ) : SensorEventListener {
        private val gravity = FloatArray(3)
        private var seeded = false
        private var hotCount = 0
        private var hotSince = 0L
        private var running = false

        fun start(): Boolean {
            if (running) return true
            val sm = ctx.getSystemService(Context.SENSOR_SERVICE)
                as? SensorManager ?: return false
            val sensor = sm.getDefaultSensor(
                Sensor.TYPE_ACCELEROMETER) ?: return false
            seeded = false
            hotCount = 0
            running = sm.registerListener(
                this, sensor, SensorManager.SENSOR_DELAY_GAME)
            return running
        }

        fun stop() {
            if (!running) return
            running = false
            try {
                (ctx.getSystemService(Context.SENSOR_SERVICE)
                    as? SensorManager)?.unregisterListener(this)
            } catch (_: Exception) {}
        }

        override fun onSensorChanged(event: SensorEvent?) {
            if (!running || event == null) return
            val v = event.values
            if (v.size < 3) return
            if (!seeded) {
                gravity[0] = v[0]; gravity[1] = v[1]
                gravity[2] = v[2]; seeded = true
                return
            }
            val alpha = 0.8f
            var sum = 0f
            for (i in 0..2) {
                gravity[i] = alpha * gravity[i] +
                    (1 - alpha) * v[i]
                val linear = v[i] - gravity[i]
                sum += linear * linear
            }
            val magnitude = sqrt(sum)
            val now = SystemClock.elapsedRealtime()
            if (magnitude > THRESHOLD) {
                if (hotCount == 0) hotSince = now
                hotCount += if (magnitude > JOLT) 4 else 1
                if (hotCount >= HOT_SAMPLES &&
                    now - hotSince >= HOT_MS
                ) {
                    hotCount = 0
                    onMotion()
                }
            } else if (hotCount > 0) {
                hotCount--
                if (hotCount == 0) hotSince = 0L
            }
        }

        override fun onAccuracyChanged(
            sensor: Sensor?, accuracy: Int
        ) {}

        companion object {
            private const val THRESHOLD = 2.4f // m/s^2 linear
            private const val JOLT = 9f
            private const val HOT_SAMPLES = 8
            private const val HOT_MS = 600L
        }
    }

    /**
     * One front-camera JPEG into [outFile] via Camera2, no
     * preview surface (screen is off/locked). Callback runs
     * on a background thread with the file, or null on any
     * failure (no permission, no front camera, timeout).
     * Caller must have CAMERA permission; checked again here.
     */
    fun captureFrontPhoto(
        ctx: Context,
        outFile: File,
        callback: (File?) -> Unit
    ) {
        if (!hasCameraPermission(ctx)) {
            callback(null); return
        }
        val thread = HandlerThread("xs-sentry-cam").apply { start() }
        val handler = Handler(thread.looper)
        val done = AtomicBoolean(false)
        var camera: CameraDevice? = null
        var reader: ImageReader? = null

        fun finish(result: File?) {
            if (!done.compareAndSet(false, true)) return
            try { camera?.close() } catch (_: Exception) {}
            try { reader?.close() } catch (_: Exception) {}
            thread.quitSafely()
            callback(result)
        }

        handler.postDelayed({ finish(null) }, 9000)
        try {
            val manager = ctx.getSystemService(
                Context.CAMERA_SERVICE) as CameraManager
            val frontId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(
                    CameraCharacteristics.LENS_FACING
                ) == CameraCharacteristics.LENS_FACING_FRONT
            } ?: manager.cameraIdList.firstOrNull()
            if (frontId == null) {
                finish(null); return
            }
            val sizes = manager.getCameraCharacteristics(frontId)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.JPEG)
                ?.toList().orEmpty()
            val size = sizes.filter { it.width <= 1600 }
                .maxByOrNull { it.width * it.height }
                ?: sizes.minByOrNull { it.width * it.height }
                ?: Size(1280, 720)
            val imageReader = ImageReader.newInstance(
                size.width, size.height, ImageFormat.JPEG, 1)
            reader = imageReader
            imageReader.setOnImageAvailableListener({ r ->
                try {
                    val image = r.acquireLatestImage()
                    if (image == null) {
                        finish(null); return@setOnImageAvailableListener
                    }
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    image.close()
                    outFile.parentFile?.mkdirs()
                    outFile.writeBytes(bytes)
                    finish(if (outFile.length() > 0) outFile else null)
                } catch (_: Exception) {
                    finish(null)
                }
            }, handler)

            @Suppress("MissingPermission")
            manager.openCamera(frontId, object :
                CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    try {
                        @Suppress("DEPRECATION")
                        device.createCaptureSession(
                            listOf(imageReader.surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(
                                    session: CameraCaptureSession
                                ) {
                                    try {
                                        val request = device
                                            .createCaptureRequest(
                                                CameraDevice
                                                    .TEMPLATE_STILL_CAPTURE
                                            ).apply {
                                                addTarget(
                                                    imageReader.surface)
                                                set(
                                                    CaptureRequest
                                                        .CONTROL_AF_MODE,
                                                    CaptureRequest
                                                        .CONTROL_AF_MODE_CONTINUOUS_PICTURE
                                                )
                                            }.build()
                                        session.capture(
                                            request, null, handler)
                                    } catch (_: Exception) {
                                        finish(null)
                                    }
                                }

                                override fun onConfigureFailed(
                                    session: CameraCaptureSession
                                ) = finish(null)
                            },
                            handler
                        )
                    } catch (_: Exception) {
                        finish(null)
                    }
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close(); finish(null)
                }

                override fun onError(
                    device: CameraDevice, error: Int
                ) {
                    device.close(); finish(null)
                }
            }, handler)
        } catch (_: Exception) {
            finish(null)
        }
    }

    /**
     * Send the alert to Isaac's OWN Telegram bot — only when
     * he typed token + chat id into settings (stored on the
     * phone, never hardcoded, never logged). Photo when
     * available, else a text message. Blocking: call off the
     * main thread. Returns (ok, short reason without token).
     */
    fun sendTelegram(
        token: String,
        chatId: String,
        photo: File?,
        caption: String
    ): Pair<Boolean, String> {
        val cleanToken = token.filterNot { it.isWhitespace() }
        val cleanChat = chatId.trim()
        if (cleanToken.isEmpty() || cleanChat.isEmpty()) {
            return false to "Telegram not set up in settings"
        }
        return try {
            if (photo != null && photo.exists() &&
                photo.length() > 0
            ) {
                sendPhoto(cleanToken, cleanChat, photo, caption)
            } else {
                sendMessage(cleanToken, cleanChat, caption)
            }
        } catch (e: Exception) {
            false to "Telegram send failed: " +
                (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun sendMessage(
        token: String, chatId: String, text: String
    ): Pair<Boolean, String> {
        val url = URL(
            "https://api.telegram.org/bot$token/sendMessage")
        val conn = (url.openConnection() as HttpURLConnection)
            .apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 20000
                doOutput = true
                setRequestProperty(
                    "Content-Type",
                    "application/x-www-form-urlencoded")
            }
        try {
            val body = "chat_id=" +
                URLEncoder.encode(chatId, "UTF-8") +
                "&text=" + URLEncoder.encode(text, "UTF-8")
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8)
                .use { it.write(body) }
            val code = conn.responseCode
            return if (code in 200..299) {
                true to "Telegram alert sent"
            } else {
                false to "Telegram refused (HTTP $code) — " +
                    "check token/chat id in settings"
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun sendPhoto(
        token: String, chatId: String, photo: File, caption: String
    ): Pair<Boolean, String> {
        val boundary = "xs-sentry-" + System.currentTimeMillis()
        val url = URL(
            "https://api.telegram.org/bot$token/sendPhoto")
        val conn = (url.openConnection() as HttpURLConnection)
            .apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 30000
                doOutput = true
                setRequestProperty(
                    "Content-Type",
                    "multipart/form-data; boundary=$boundary")
            }
        try {
            conn.outputStream.use { out ->
                fun field(name: String, value: String) {
                    out.write(
                        ("--$boundary\r\n" +
                            "Content-Disposition: form-data; " +
                            "name=\"$name\"\r\n\r\n$value\r\n")
                            .toByteArray(Charsets.UTF_8))
                }
                field("chat_id", chatId)
                field("caption", caption.take(1000))
                out.write(
                    ("--$boundary\r\n" +
                        "Content-Disposition: form-data; " +
                        "name=\"photo\"; " +
                        "filename=\"${photo.name}\"\r\n" +
                        "Content-Type: image/jpeg\r\n\r\n")
                        .toByteArray(Charsets.UTF_8))
                photo.inputStream().use { it.copyTo(out) }
                out.write(
                    "\r\n--$boundary--\r\n"
                        .toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            return if (code in 200..299) {
                true to "Telegram photo sent"
            } else {
                false to "Telegram refused photo (HTTP $code) — " +
                    "check token/chat id in settings"
            }
        } finally {
            conn.disconnect()
        }
    }
}
