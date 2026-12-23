package com.jinxxs.phonecat

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * Bro home/overlay artwork, drawn in code so the installed app
 * matches the approved light-blue design exactly (no image
 * assets): silk light-blue background, navy "B" logo, and the
 * dark bottom listening bar with glowing orb, waveform,
 * transcript and stop button. The same bar is used on the
 * home screen and as the overlay over other apps.
 */

internal fun Context.dp(value: Float): Float =
    value * resources.displayMetrics.density

/** Light-blue silk background of the home screen. */
class BroHomeBackgroundView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)


    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        paint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                Color.rgb(205, 230, 252),
                Color.rgb(238, 247, 255),
                Color.rgb(214, 235, 253),
                Color.rgb(190, 220, 250)
            ),
            floatArrayOf(0f, 0.42f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.style = Paint.Style.FILL
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        // Soft silk waves sweeping across the lower half.
        wave(canvas, w, h, 0.52f, 0.16f,
            Color.argb(70, 255, 255, 255))
        wave(canvas, w, h, 0.62f, 0.20f,
            Color.argb(55, 140, 190, 245))
        wave(canvas, w, h, 0.74f, 0.18f,
            Color.argb(80, 255, 255, 255))
        wave(canvas, w, h, 0.86f, 0.22f,
            Color.argb(60, 120, 175, 240))
        // Gentle glow behind the greeting.
        paint.shader = RadialGradient(
            w / 2f, h * 0.30f, w * 0.75f,
            Color.argb(90, 255, 255, 255),
            Color.argb(0, 255, 255, 255),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
    }

    private fun wave(
        canvas: Canvas, w: Float, h: Float,
        baseY: Float, amp: Float, color: Int
    ) {
        val path = Path().apply {
            moveTo(0f, h * baseY)
            cubicTo(
                w * 0.30f, h * (baseY - amp),
                w * 0.55f, h * (baseY + amp * 0.7f),
                w, h * (baseY - amp * 0.55f)
            )
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        paint.color = color
        canvas.drawPath(path, paint)
    }
}

/** Navy circular "B" logo from the approved design. */
class BroLogoView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(
            Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val r = size / 2f
        paint.shader = LinearGradient(
            cx - r, cy - r, cx + r, cy + r,
            Color.rgb(16, 42, 96), Color.rgb(6, 18, 52),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, paint)
        paint.shader = null
        // Blue swoosh under the B.
        paint.color = Color.rgb(64, 150, 255)
        val swoosh = Path().apply {
            moveTo(cx - r * 0.62f, cy + r * 0.52f)
            quadTo(cx, cy + r * 0.05f, cx + r * 0.66f, cy - r * 0.30f)
            quadTo(cx + r * 0.10f, cy + r * 0.42f, cx - r * 0.62f, cy + r * 0.52f)
            close()
        }
        canvas.drawPath(swoosh, paint)
        textPaint.textSize = size * 0.62f
        val baseline = cy - (textPaint.descent() +
            textPaint.ascent()) / 2f - r * 0.06f
        canvas.drawText("B", cx - r * 0.05f, baseline, textPaint)
    }
}

/**
 * Dark bottom listening bar: glowing orb left, status +
 * privacy detail, live waveform, transcript, stop button
 * right. Used identically on the home screen and as the
 * overlay, so what the user sees in the app is what floats
 * over other apps. One window only — nothing overlaps it.
 */
class BroListeningBarView(context: Context) : View(context) {

    var status: BroStatus = BroStatus.IDLE
        set(value) {
            if (field != value) {
                field = value
                contentDescription = "Bro, ${label()}. $detail"
                invalidate()
            }
        }

    /** Privacy/session detail, e.g. "Mic on · Screen on". */
    var detail: String = "Mic off · Screen off"
        set(value) {
            if (field != value) {
                field = value
                contentDescription = "Bro, ${label()}. $value"
                invalidate()
            }
        }

    /** Transcript / prompt shown under the waveform. */
    var transcript: String = "Tap to start a session"
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var micLevel: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (status == BroStatus.LISTENING) invalidate()
        }

    var speechLevel: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (status == BroStatus.SPEAKING) invalidate()
        }

    /** Compact overlay form (76dp): smaller orb/text, one
     *  transcript line. Home screen keeps the full bar. */
    var compact: Boolean = false
        set(value) { field = value; invalidate() }

    /** Stop square is shown only while a session can end. */
    var stopVisible: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Smooth animation state: displayed level interpolates
    // toward the mic/speech target every vsync frame, so
    // motion is fluid at 30-60fps instead of jumping on
    // each recognizer level update.
    private var displayedLevel = 0f
    private var lastFrameAt = 0L
    private fun smoothLevel(target: Float, now: Long): Float {
        val dt = if (lastFrameAt == 0L) 16L
            else (now - lastFrameAt).coerceIn(1L, 100L)
        lastFrameAt = now
        val alpha = dt / (dt + 90f) // ~90ms time constant
        displayedLevel += (target - displayedLevel) * alpha
        if (kotlin.math.abs(target - displayedLevel) < 0.001f) {
            displayedLevel = target
        }
        return displayedLevel
    }
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(205, 222, 245)
        typeface = Typeface.SANS_SERIF
    }
    private val detailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(140, 170, 210)
        typeface = Typeface.SANS_SERIF
    }
    private val transcriptPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.SANS_SERIF
    }

    init {
        // Transparent circular window: no square background,
        // no halo plate — only the round orb is drawn.
        setBackgroundColor(Color.TRANSPARENT)
        contentDescription = "Bro, Idle. Mic off · Screen off"
    }

    private fun label(): String = when (status) {
        BroStatus.IDLE -> "Idle"
        BroStatus.LISTENING -> "Listening"
        BroStatus.THINKING -> "Thinking"
        BroStatus.SPEAKING -> "Speaking"
        BroStatus.PAUSED -> "Paused"
    }

    private fun accent(): Int = when (status) {
        BroStatus.LISTENING -> Color.rgb(80, 190, 255)
        BroStatus.THINKING -> Color.rgb(160, 140, 255)
        BroStatus.SPEAKING -> Color.rgb(80, 230, 190)
        BroStatus.PAUSED -> Color.rgb(160, 170, 185)
        BroStatus.IDLE -> Color.rgb(100, 155, 230)
    }

    /** True when a tap at (x, y) hits the stop button. */
    fun isStopTap(x: Float, y: Float): Boolean {
        if (!stopVisible) return false
        val r = context.dp(if (compact) 20f else 26f)
        val cx = width -
            context.dp(if (compact) 36f else 44f)
        val cy = height / 2f
        val dx = x - cx
        val dy = y - cy
        return dx * dx + dy * dy <= (r + context.dp(10f)) *
            (r + context.dp(10f))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density

        // Dark navy rounded bar. Reset alpha/style first:
        // the waveform sets paint alpha < 255, and a reused
        // paint made the whole bar translucent next frame
        // (the see-through overlap in the .5 screenshots).
        paint.alpha = 255
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            0f, 0f, 0f, h,
            Color.rgb(16, 28, 58), Color.rgb(7, 13, 32),
            Shader.TileMode.CLAMP
        )
        val bar = RectF(1f, 1f, w - 1f, h - 1f)
        val corner = if (compact) 22f * d else 28f * d
        canvas.drawRoundRect(bar, corner, corner, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f * d
        paint.color = Color.argb(110, 120, 180, 255)
        canvas.drawRoundRect(bar, corner, corner, paint)
        paint.style = Paint.Style.FILL

        // Low energy: animation ONLY while listening or
        // speaking. Thinking/idle/paused draw once, static —
        // no constant redraw loop.
        val active = status == BroStatus.LISTENING ||
            status == BroStatus.SPEAKING
        val now = SystemClock.uptimeMillis()
        val targetLevel = when (status) {
            BroStatus.LISTENING -> micLevel
            BroStatus.SPEAKING -> speechLevel
            else -> 0f
        }
        val level = if (active) smoothLevel(targetLevel, now)
            else { displayedLevel = 0f; lastFrameAt = 0L; 0f }

        // Glowing orb, left.
        val orbCx = if (compact) 40f * d else 58f * d
        val orbCy = h / 2f
        val pulse = if (active) {
            1f + 0.05f * sin(now / 300.0).toFloat()
        } else 1f
        val orbR = (if (compact) 23f else 34f) * d *
            pulse * (1f + level * 0.18f)
        val color = accent()
        paint.shader = RadialGradient(
            orbCx, orbCy, orbR * 1.9f,
            Color.argb(120, Color.red(color),
                Color.green(color), Color.blue(color)),
            Color.argb(0, Color.red(color),
                Color.green(color), Color.blue(color)),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(orbCx, orbCy, orbR * 1.9f, paint)
        paint.shader = RadialGradient(
            orbCx - orbR * 0.3f, orbCy - orbR * 0.35f, orbR * 1.25f,
            intArrayOf(
                Color.WHITE,
                Color.rgb(150, 205, 255),
                color,
                Color.rgb(20, 70, 170)
            ),
            floatArrayOf(0f, 0.35f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(orbCx, orbCy, orbR, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.6f * d
        paint.color = Color.argb(90, 160, 210, 255)
        canvas.drawCircle(orbCx, orbCy, orbR + 7f * d, paint)
        paint.style = Paint.Style.FILL

        // Text column: status, waveform, transcript.
        val textX = if (compact) 76f * d else 112f * d
        val stopReserve = if (stopVisible)
            (if (compact) 64f else 84f) * d else 20f * d
        val textRight = w - stopReserve
        statusPaint.textSize =
            (if (compact) 13.5f else 15f) * d
        val statusY = if (compact) 23f * d else 34f * d
        canvas.drawText(label(), textX, statusY, statusPaint)
        val labelWidth = statusPaint.measureText(label())
        paint.color = color
        canvas.drawCircle(
            textX + labelWidth + 12f * d, statusY - 5f * d,
            4f * d, paint)
        detailPaint.textSize =
            (if (compact) 10.5f else 11.5f) * d
        canvas.drawText(
            detail, textX + labelWidth + 24f * d, statusY,
            detailPaint)

        // Waveform.
        val waveY = if (compact) 38f * d else 56f * d
        val waveLeft = textX
        val waveRight = min(textRight, textX + 210f * d)
        val bars = 36
        val step = (waveRight - waveLeft) / bars
        paint.color = Color.argb(220, 120, 190, 255)
        for (i in 0 until bars) {
            val seed = sin(i * 12.9898) * 43758.5453
            val frac = abs(seed - seed.toInt()).toFloat()
            val anim = if (active) {
                0.55f + 0.45f *
                    sin(now / 160.0 + i * 0.55).toFloat()
            } else 0.35f
            val amp = (3f + (if (compact) 8f else 13f) *
                frac * anim * (0.45f + level)) * d
            val x = waveLeft + i * step + step / 2f
            canvas.drawRoundRect(
                RectF(x - 1.1f * d, waveY - amp,
                    x + 1.1f * d, waveY + amp),
                1.1f * d, 1.1f * d, paint)
        }

        // Transcript, up to two lines, ellipsised.
        transcriptPaint.textSize =
            (if (compact) 14.5f else 16.5f) * d
        val maxWidth = textRight - textX
        val lines = wrapText(transcript, transcriptPaint, maxWidth)
        var ty = if (compact) 62f * d else 86f * d
        for (line in lines.take(if (compact) 1 else 2)) {
            canvas.drawText(line, textX, ty, transcriptPaint)
            ty += 21f * d
        }

        // Stop button: outlined circle with white square.
        if (stopVisible) {
            val cx = w - (if (compact) 36f else 44f) * d
            val cy = h / 2f
            val r = (if (compact) 20f else 26f) * d
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f * d
            paint.color = Color.argb(170, 190, 215, 245)
            canvas.drawCircle(cx, cy, r, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            val s = 9f * d
            canvas.drawRoundRect(
                RectF(cx - s, cy - s, cx + s, cy + s),
                3f * d, 3f * d, paint)
        }

        // Vsync-driven (30-60fps) ONLY while listening or
        // speaking; idle/thinking/paused draw once and stay
        // static — low energy, no redraw loop.
        if (active) postInvalidateOnAnimation()
    }

    private fun wrapText(
        text: String, p: Paint, maxWidth: Float
    ): List<String> {
        if (maxWidth <= 0f) return listOf(text)
        val words = text.split(" ")
        val lines = mutableListOf<String>()
        var current = ""
        for (word in words) {
            val trial = if (current.isEmpty()) word
                else "$current $word"
            if (p.measureText(trial) <= maxWidth) {
                current = trial
            } else {
                if (current.isNotEmpty()) lines.add(current)
                current = word
            }
            if (lines.size == 2) break
        }
        if (lines.size < 2 && current.isNotEmpty()) {
            lines.add(current)
        }
        if (lines.size == 2) {
            var last = lines[1]
            while (last.isNotEmpty() &&
                p.measureText("$last…") > maxWidth
            ) {
                last = last.dropLast(1).trimEnd()
            }
            // Only mark truncation when text was actually cut.
            val joined = lines.joinToString(" ")
            if (joined.length < text.length) lines[1] = "$last…"
        }
        return lines.ifEmpty { listOf("") }
    }
}

/**
 * Outside-app overlay: ONLY a circular animated orb.
 * No bar, no text, no buttons, no transcript — the long
 * bottom bar covered the screen and could not be moved.
 * Status is shown by colour/animation alone:
 * listening = blue pulse + expanding rings (mic level),
 * speaking = green pulse (speech level),
 * thinking = violet static arc, paused = dim grey,
 * idle = soft blue. Transcript/detail are kept only as
 * the accessibility content description, never drawn.
 * Drag to move, tap = pause/resume, double-tap = stop
 * session, long-press = settings (touch handling in
 * OverlayService).
 */
class BroFloatingOrbView(context: Context) : View(context) {

    var status: BroStatus = BroStatus.IDLE
        set(value) {
            if (field != value) {
                field = value
                contentDescription = "Bro, ${label()}. $detail"
                invalidate()
            }
        }

    var detail: String = "Mic off · Screen off"
        set(value) {
            if (field != value) {
                field = value
                contentDescription = "Bro, ${label()}. $value"
            }
        }

    /** Heard/understood text: accessibility only, not drawn. */
    var transcript: String = ""
        set(value) {
            field = value
            contentDescription =
                "Bro, ${label()}. $detail. $value"
        }

    // Low energy: tiny level wiggles do not redraw; the
    // vsync animation already refreshes while active.
    var micLevel: Float = 0f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (abs(v - field) >= 0.05f || v == 0f) {
                field = v
                if (status == BroStatus.LISTENING) invalidate()
            } else {
                field = v
            }
        }

    var speechLevel: Float = 0f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (abs(v - field) >= 0.05f || v == 0f) {
                field = v
                if (status == BroStatus.SPEAKING) invalidate()
            } else {
                field = v
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Smooth animation state: displayed level interpolates
    // toward the mic/speech target every vsync frame, so
    // motion is fluid at 30-60fps instead of jumping on
    // each recognizer level update.
    private var displayedLevel = 0f
    private var lastFrameAt = 0L
    private fun smoothLevel(target: Float, now: Long): Float {
        val dt = if (lastFrameAt == 0L) 16L
            else (now - lastFrameAt).coerceIn(1L, 100L)
        lastFrameAt = now
        val alpha = dt / (dt + 90f) // ~90ms time constant
        displayedLevel += (target - displayedLevel) * alpha
        if (kotlin.math.abs(target - displayedLevel) < 0.001f) {
            displayedLevel = target
        }
        return displayedLevel
    }

    init {
        // Transparent circular window: no square background,
        // no halo plate — only the round orb is drawn.
        setBackgroundColor(Color.TRANSPARENT)
        contentDescription = "Bro, Idle. Mic off · Screen off"
    }

    private fun label(): String = when (status) {
        BroStatus.IDLE -> "Idle"
        BroStatus.LISTENING -> "Listening"
        BroStatus.THINKING -> "Thinking"
        BroStatus.SPEAKING -> "Speaking"
        BroStatus.PAUSED -> "Paused"
    }

    private fun accent(): Int = when (status) {
        BroStatus.LISTENING -> Color.rgb(80, 190, 255)
        BroStatus.THINKING -> Color.rgb(160, 140, 255)
        BroStatus.SPEAKING -> Color.rgb(80, 230, 190)
        BroStatus.PAUSED -> Color.rgb(150, 160, 175)
        BroStatus.IDLE -> Color.rgb(100, 155, 230)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density
        val cx = w / 2f
        val cy = h / 2f
        val now = SystemClock.uptimeMillis()
        // Low energy: animation ONLY while listening or
        // speaking. Thinking shows a static arc, idle/paused
        // a static orb — drawn once, no redraw loop. Screen
        // off pauses the session (OverlayService), so the
        // orb is hidden and never animates then either.
        val active = status == BroStatus.LISTENING ||
            status == BroStatus.SPEAKING
        val targetLevel = when (status) {
            BroStatus.LISTENING -> micLevel
            BroStatus.SPEAKING -> speechLevel
            else -> 0f
        }
        val level = if (active) smoothLevel(targetLevel, now)
            else { displayedLevel = 0f; lastFrameAt = 0L; 0f }
        val color = accent()
        val baseR = min(w, h) * 0.30f
        val pulse = if (active) {
            1f + 0.06f * sin(now / 280.0).toFloat()
        } else 1f
        val orbR = baseR * pulse * (1f + level * 0.22f)
        // Hard cap: glow/rings/arc/rim never reach the square
        // window edge, so no clipped square halo can appear.
        val maxR = min(w, h) / 2f - 2f * d

        paint.alpha = 255
        // Soft outer glow.
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx, cy, min(orbR * 1.45f, maxR),
            Color.argb(55, Color.red(color),
                Color.green(color), Color.blue(color)),
            Color.argb(0, Color.red(color),
                Color.green(color), Color.blue(color)),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, min(orbR * 1.45f, maxR), paint)
        paint.shader = null

        // Expanding rings while listening/speaking.
        if (status == BroStatus.LISTENING ||
            status == BroStatus.SPEAKING
        ) {
            paint.style = Paint.Style.STROKE
            for (i in 0 until 2) {
                val phase =
                    ((now + i * 700L) % 1400L) / 1400f
                val ringR = min(
                    orbR + phase * 9f * d * (0.6f + level),
                    maxR)
                paint.strokeWidth = 2f * d
                paint.color = Color.argb(
                    ((1f - phase) * 150).toInt(),
                    Color.red(color), Color.green(color),
                    Color.blue(color))
                canvas.drawCircle(cx, cy, ringR, paint)
            }
        }

        // Static arc while thinking (no animation loop).
        if (status == BroStatus.THINKING) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * d
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = Color.argb(220, Color.red(color),
                Color.green(color), Color.blue(color))
            val arcR = min(orbR + 8f * d, maxR)
            val start = -60f
            canvas.drawArc(
                RectF(cx - arcR, cy - arcR,
                    cx + arcR, cy + arcR),
                start, 110f, false, paint)
            paint.strokeCap = Paint.Cap.BUTT
        }

        // Orb body: glossy sphere, dimmed when paused.
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx - orbR * 0.3f, cy - orbR * 0.35f,
            orbR * 1.25f,
            intArrayOf(
                Color.WHITE,
                Color.rgb(150, 205, 255),
                color,
                Color.rgb(20, 70, 170)
            ),
            floatArrayOf(0f, 0.35f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        if (status == BroStatus.PAUSED) paint.alpha = 150
        canvas.drawCircle(cx, cy, orbR, paint)
        paint.shader = null
        paint.alpha = 255

        // Thin rim so the orb reads on any background.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f * d
        paint.color = Color.argb(120, 170, 215, 255)
        canvas.drawCircle(cx, cy, min(orbR + 5f * d, maxR), paint)
        paint.style = Paint.Style.FILL

        // Vsync-driven (30-60fps) ONLY while listening or
        // speaking; idle/thinking/paused draw once and stay
        // static — low energy, no redraw loop.
        if (active) postInvalidateOnAnimation()
    }
}
