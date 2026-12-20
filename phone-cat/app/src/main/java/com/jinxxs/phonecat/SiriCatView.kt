package com.jinxxs.phonecat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Choreographer
import android.view.View
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

enum class CatState { IDLE, LISTENING, THINKING, SPEAKING, SLEEP }

/**
 * The whole xs UI: just the blue cat, floating, with a Siri-like glow.
 * No buttons, no panel. Soft blue/cyan rings pulse around him:
 *  - idle:      gentle breathing scale, faint halo
 *  - listening: rings expand with your voice (mic RMS) + waveform bars
 *  - thinking:  slow orbiting shimmer
 *  - speaking:  brighter pulse in time with his voice
 *  - sleep:     dim, slow, small, rising Zzz
 * Living-cat overlays on the exact sprite (art untouched):
 * blink, ear twitch, tail wag, mouth synced to speechLevel,
 * head tilt following touch, happy bounce on task done.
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
    private var animTime = 0f      // seconds, drives blink/twitch/Zzz
    private var nextBlinkAt = 2.2f
    private var blinkAmt = 0f      // 0 open .. 1 closed
    private var nextTwitchAt = 4.5f
    private var twitchEar = 1      // -1 left, +1 right
    private var twitchAmt = 0f
    /** Touch look target -1..1, set by OverlayService. */
    @Volatile var lookTargetX = 0f
    @Volatile var lookTargetY = 0f
    private var lookX = 0f
    private var lookY = 0f
    private var bounceStart = -10f // animTime of last celebrate()

    /** Happy bounce: task done. Two decaying hops + squash. */
    fun celebrate() { bounceStart = animTime }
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
    private val overlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val zPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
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
        animTime += dt
        // Blink: 180ms envelope every ~2.4-4.5s (not in sleep).
        if (state != CatState.SLEEP && animTime >= nextBlinkAt) {
            val t = (animTime - nextBlinkAt) / 0.18f
            blinkAmt = if (t >= 1f) 0f else sin(t * PI.toFloat())
            if (t >= 1f) nextBlinkAt = animTime + 2.4f +
                ((animTime * 7919f) % 2.1f)
        } else blinkAmt = 0f
        // Ear twitch: quick 300ms flick, alternating ears.
        if (state != CatState.SLEEP && animTime >= nextTwitchAt) {
            val t = (animTime - nextTwitchAt) / 0.30f
            twitchAmt = if (t >= 1f) 0f else sin(t * PI.toFloat() * 2f)
            if (t >= 1f) {
                twitchEar = -twitchEar
                nextTwitchAt = animTime + 4f + ((animTime * 104729f) % 5f)
            }
        } else twitchAmt = 0f
        // Head look eases toward touch, drifts back to centre.
        lookX = ease(lookX, lookTargetX, dt, 5f)
        lookY = ease(lookY, lookTargetY, dt, 5f)
        lookTargetX = ease(lookTargetX, 0f, dt, 0.7f)
        lookTargetY = ease(lookTargetY, 0f, dt, 0.7f)
    }

    /** Bounce offset/squash from celebrate(), decaying hops. */
    private fun bounce(): Pair<Float, Float> {
        val t = animTime - bounceStart
        if (t < 0f || t > 1.1f) return 0f to 1f
        val decay = 1f - t / 1.1f
        val hop = abs(sin(t * PI.toFloat() * 2.2f)) * decay
        return hop to (1f - 0.10f * decay *
            cos(t * PI.toFloat() * 4.4f))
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

        // The cat himself, breathing, tilting toward touch,
        // bouncing when a task just finished.
        poseBitmap?.let { bmp ->
            val (hop, squash) = bounce()
            val size = baseR * 2f * catScale * breathe
            val scale = size / max(bmp.width, bmp.height)
            val w = bmp.width * scale
            val h = bmp.height * scale * squash
            val bob = sin(phase * 2f * PI.toFloat() * 0.5f) *
                baseR * 0.05f - hop * baseR * 0.38f
            val left = cx - w / 2f + lookX * baseR * 0.10f
            val top = cy - h / 2f + bob + lookY * baseR * 0.06f
            val rect = RectF(left, top, left + w, top + h)
            drawTailWag(canvas, rect, baseR)
            canvas.save()
            canvas.rotate(lookX * 7f + twitchAmt * twitchEar * 1.5f,
                cx, cy + bob)
            canvas.drawBitmap(bmp, null, rect, bitmapPaint)
            drawFaceOverlays(canvas, rect)
            canvas.restore()
            if (state == CatState.SLEEP) drawZzz(canvas, cx, cy, baseR)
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

    /** Wagging tail drawn behind the sprite, tip swinging. */
    private fun drawTailWag(canvas: Canvas, r: RectF, baseR: Float) {
        val wagSpeed = if (state == CatState.SLEEP) 1.2f else 3.4f
        val wag = sin(animTime * wagSpeed * PI.toFloat()) *
            r.width() * 0.055f
        val baseX = r.left + r.width() * 0.80f
        val baseY = r.top + r.height() * 0.86f
        val tipX = r.left + r.width() * 0.94f + wag
        val tipY = r.top + r.height() * 0.70f - abs(wag) * 0.4f
        val path = Path().apply {
            moveTo(baseX, baseY)
            quadTo(r.left + r.width() * 0.97f + wag * 0.6f,
                r.top + r.height() * 0.86f, tipX, tipY)
        }
        strokePaint.color = Color.argb(235, 24, 105, 230)
        strokePaint.strokeWidth = baseR * 0.17f
        canvas.drawPath(path, strokePaint)
        overlayPaint.color = Color.argb(235, 130, 195, 255)
        canvas.drawCircle(tipX, tipY, baseR * 0.085f, overlayPaint)
    }

    /** Blink lids, ear twitch tip, speaking mouth — sprite
     *  coordinates measured on the idle art; only on poses
     *  with the same front-facing head. */
    private fun drawFaceOverlays(canvas: Canvas, r: RectF) {
        if (poseRes != R.drawable.pose_idle &&
            poseRes != R.drawable.pose_happy &&
            poseRes != R.drawable.pose_wave) return
        val w = r.width(); val h = r.height()
        fun px(fx: Float) = r.left + w * fx
        fun py(fy: Float) = r.top + h * fy
        // Ear twitch: small tip flick on the twitching ear.
        if (twitchAmt != 0f) {
            val ex = if (twitchEar < 0) 0.17f else 0.80f
            val flick = twitchAmt * w * 0.018f * twitchEar
            overlayPaint.color = Color.argb(255, 30, 125, 245)
            val ear = Path().apply {
                moveTo(px(ex - 0.055f), py(0.16f))
                lineTo(px(ex) + flick, py(0.015f))
                lineTo(px(ex + 0.055f), py(0.16f))
                close()
            }
            canvas.drawPath(ear, overlayPaint)
            overlayPaint.color = Color.argb(255, 255, 158, 181)
            val inner = Path().apply {
                moveTo(px(ex - 0.028f), py(0.14f))
                lineTo(px(ex) + flick, py(0.055f))
                lineTo(px(ex + 0.028f), py(0.14f))
                close()
            }
            canvas.drawPath(inner, overlayPaint)
        }
        // Blink: blue lids sweep down over both eyes.
        if (blinkAmt > 0.03f) {
            for (ex in floatArrayOf(0.265f, 0.65f)) {
                val ew = w * 0.115f; val eh = h * 0.105f
                overlayPaint.color = Color.argb(255, 18, 100, 235)
                canvas.drawOval(RectF(px(ex) - ew, py(0.385f) - eh,
                    px(ex) + ew,
                    py(0.385f) - eh + 2 * eh * blinkAmt), overlayPaint)
                strokePaint.color = Color.argb(255, 8, 35, 95)
                strokePaint.strokeWidth = w * 0.012f
                canvas.drawArc(RectF(px(ex) - ew, py(0.385f) - eh,
                    px(ex) + ew, py(0.385f) + eh),
                    15f, 150f, false, strokePaint)
            }
        }
        // Mouth opens with his voice while speaking.
        if (state == CatState.SPEAKING && speech > 0.03f) {
            val open = (0.25f + speech * 0.75f) *
                (0.7f + 0.3f * sin(animTime * 22f))
            val mw = w * 0.045f
            val mh = h * 0.038f * open.coerceIn(0.1f, 1f)
            overlayPaint.color = Color.argb(255, 120, 35, 70)
            canvas.drawOval(RectF(px(0.462f) - mw, py(0.525f),
                px(0.462f) + mw, py(0.525f) + 2 * mh), overlayPaint)
            overlayPaint.color = Color.argb(255, 255, 140, 170)
            canvas.drawOval(RectF(px(0.462f) - mw * 0.6f,
                py(0.525f) + mh * 1.1f, px(0.462f) + mw * 0.6f,
                py(0.525f) + 2 * mh), overlayPaint)
        }
    }

    /** Three Z's rising and fading in a loop while asleep. */
    private fun drawZzz(canvas: Canvas, cx: Float, cy: Float,
                        baseR: Float) {
        for (i in 0..2) {
            val t = ((animTime * 0.35f + i / 3f) % 1f)
            val alpha = (sin(t * PI.toFloat()) * 230f).toInt()
                .coerceIn(0, 255)
            zPaint.color = Color.argb(alpha, 170, 220, 255)
            zPaint.textSize = baseR * (0.28f + t * 0.30f)
            canvas.drawText("Z",
                cx + baseR * (0.75f + t * 0.45f),
                cy - baseR * (0.55f + t * 0.85f), zPaint)
        }
    }
}
