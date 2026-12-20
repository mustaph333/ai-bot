package com.jinxxs.phonecat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.Choreographer
import android.view.View
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class CatState { IDLE, LISTENING, THINKING, SPEAKING, SLEEP }

/**
 * The whole xs UI: just the blue cat, floating, with a Siri-like glow.
 * No buttons, no panel. Soft blue/cyan rings pulse around him:
 *  - idle:      gentle breathing scale, faint halo
 *  - listening: rings expand with your voice (mic RMS) + waveform bars
 *  - thinking:  slow orbiting shimmer
 *  - speaking:  brighter pulse in time with his voice
 *  - sleep:     dim, slow, small
 * State changes ease in/out (values lerp every frame, ~60fps via
 * Choreographer), so nothing ever snaps.
 */
class SiriCatView(context: Context) : View(context) {

    var state: CatState = CatState.IDLE
        set(value) { field = value }

    /** Mic level 0..1 from SpeechRecognizer.onRmsChanged, smoothed here. */
    @Volatile var micLevel: Float = 0f

    /** Speaking level estimate 0..1, set by OverlayService from
     *  the spoken text (vowel/syllable energy per sentence) so
     *  the waveform moves with his voice, not a fixed sine. */
    @Volatile var speechLevel: Float = 0f
    private var speech = 0f // smoothed speechLevel

    private var poseRes: Int = R.drawable.pose_idle
    private var poseBitmap: Bitmap? = null

    // Eased animation values (current -> target each frame).
    private var glow = 0.25f       // halo strength
    private var pulseSpeed = 1f
    private var catScale = 1f
    private var level = 0f         // smoothed mic level
    private var phase = 0f         // continuous time for sine waves
    private var lastFrameNs = 0L
    private var running = false

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(230, 120, 220, 255)
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastFrameNs == 0L) 0.016f
                else min(0.05f, (frameTimeNanos - lastFrameNs) / 1_000_000_000f)
            lastFrameNs = frameTimeNanos
            step(dt)
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun setPose(resId: Int) {
        if (resId == poseRes && poseBitmap != null) return
        poseRes = resId
        poseBitmap = BitmapFactory.decodeResource(resources, resId)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (poseBitmap == null) poseBitmap = BitmapFactory.decodeResource(resources, poseRes)
        running = true
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    override fun onDetachedFromWindow() {
        running = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        super.onDetachedFromWindow()
    }

    private fun ease(current: Float, target: Float, dt: Float, speed: Float = 6f): Float =
        current + (target - current) * min(1f, dt * speed)

    private fun step(dt: Float) {
        val (targetGlow, targetSpeed, targetScale) = when (state) {
            CatState.IDLE -> Triple(0.25f, 1f, 1f)
            CatState.LISTENING -> Triple(0.9f, 2.2f, 1.04f)
            CatState.THINKING -> Triple(0.55f, 1.4f, 1f)
            CatState.SPEAKING -> Triple(0.85f, 2.6f, 1.03f)
            CatState.SLEEP -> Triple(0.08f, 0.4f, 0.96f)
        }
        glow = ease(glow, targetGlow, dt)
        pulseSpeed = ease(pulseSpeed, targetSpeed, dt)
        catScale = ease(catScale, targetScale, dt)
        // Mic level: fast attack, slow release — feels alive, not jittery.
        val target = if (state == CatState.LISTENING) micLevel else 0f
        level = if (target > level) ease(level, target, dt, 18f) else ease(level, target, dt, 4f)
        // Speaking waveform: fast attack on syllables, slow decay.
        val sTarget = if (state == CatState.SPEAKING) speechLevel else 0f
        speech = if (sTarget > speech) ease(speech, sTarget, dt, 14f)
            else ease(speech, sTarget, dt, 3.5f)
        phase += dt * pulseSpeed
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val baseR = min(width, height) * 0.30f
        val breathe = 1f + 0.03f * sin(phase * 2f * PI.toFloat() * 0.5f)
        val voiceBoost = when (state) {
            CatState.LISTENING -> level * 0.35f
            CatState.SPEAKING -> 0.06f + speech * 0.30f +
                0.04f * (0.5f + 0.5f * sin(phase * 2f * PI.toFloat() * 1.8f))
            else -> 0f
        }

        // Soft halo behind the cat (layered translucent discs = cheap blur).
        for (i in 4 downTo 1) {
            val r = baseR * (1.25f + i * 0.28f) * breathe * (1f + voiceBoost)
            val alpha = (glow * 46f / i).toInt().coerceIn(0, 255)
            glowPaint.color = Color.argb(alpha, 40, 150, 255)
            canvas.drawCircle(cx, cy, r, glowPaint)
        }

        // Siri rings: 3 expanding rings, staggered phase, fade as they grow.
        if (glow > 0.12f) {
            for (i in 0..2) {
                val t = ((phase * 0.45f + i / 3f) % 1f)
                val r = baseR * (1.15f + t * 0.85f) * (1f + voiceBoost * 0.7f)
                val alpha = (glow * 190f * (1f - t)).toInt().coerceIn(0, 255)
                ringPaint.color = Color.argb(alpha, 80, 200, 255)
                ringPaint.strokeWidth = max(2f, baseR * 0.055f * (1f - t * 0.6f))
                canvas.drawCircle(cx, cy, r, ringPaint)
            }
            // One steady bright rim close to the cat.
            ringPaint.color = Color.argb((glow * 160f).toInt().coerceIn(0, 255), 150, 230, 255)
            ringPaint.strokeWidth = max(2f, baseR * 0.04f)
            canvas.drawCircle(cx, cy, baseR * 1.12f * breathe * (1f + voiceBoost * 0.5f), ringPaint)
        }

        // The cat himself, breathing.
        poseBitmap?.let { bmp ->
            val size = baseR * 2f * catScale * breathe
            val scale = size / max(bmp.width, bmp.height)
            val w = bmp.width * scale
            val h = bmp.height * scale
            val bob = sin(phase * 2f * PI.toFloat() * 0.5f) * baseR * 0.05f
            canvas.drawBitmap(
                bmp, null,
                RectF(cx - w / 2f, cy - h / 2f + bob, cx + w / 2f, cy + h / 2f + bob),
                bitmapPaint
            )
        }

        // Waveform bars under the cat: mic RMS while listening,
        // estimated voice energy while speaking.
        val barLevel = when (state) {
            CatState.LISTENING -> level
            CatState.SPEAKING -> speech
            else -> 0f
        }
        if (barLevel > 0.02f) {
            val bars = 7
            val barW = baseR * 0.11f
            val gap = baseR * 0.09f
            val totalW = bars * barW + (bars - 1) * gap
            var x = cx - totalW / 2f
            val yBase = cy + baseR * 1.45f
            for (i in 0 until bars) {
                val wave = 0.45f + 0.55f * sin(phase * 9f + i * 1.1f).let { (it + 1f) / 2f }
                val h = baseR * (0.12f + barLevel * 0.75f * wave)
                canvas.drawRoundRect(
                    RectF(x, yBase - h / 2f, x + barW, yBase + h / 2f),
                    barW / 2f, barW / 2f, barPaint
                )
                x += barW + gap
            }
        }
    }
}
