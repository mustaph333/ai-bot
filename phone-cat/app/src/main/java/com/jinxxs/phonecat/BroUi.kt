package com.jinxxs.phonecat

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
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

/**
 * Fluid "liquid" orb painter (Skydive-like feel, original
 * Bro look): the edge is a soft morphing blob, not a hard
 * circle — radius varies gently around the circle with
 * low-frequency sine harmonics, voice level swells and
 * ripples it, and the inner colour gradient drifts slowly
 * so colour flows inside. No expanding rings (they read
 * cheap/poppy), no hard rim. All objects preallocated:
 * onDraw allocates nothing.
 */
internal class FluidOrb {
    val path = Path()
    val pts = FloatArray(56 * 2)
    val matrix = Matrix()
    // Claude OrbView integration (2026-12-25): orbiting
    // colour blobs inside the morphing body, two-stage
    // level smoothing, level-driven morph speed. Phases
    // integrate dt so motion is frame-rate independent;
    // they advance ONLY while active (listening/speaking)
    // — idle/thinking/paused stay static (Isaac low-energy
    // rule, overrides Claude's 30fps idle loop).
    var flow = 0f
    var morph = 0f
    var env = 0f
    var level2 = 0f
    var lastMs = 0L
    val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
    }
    val blobColors = intArrayOf(
        Color.rgb(64, 224, 255),   // cyan
        Color.rgb(168, 92, 255),   // violet
        Color.rgb(255, 112, 184),  // pink
        Color.rgb(36, 120, 255)    // blue
    )
    var blobShaders: Array<RadialGradient?> =
        arrayOfNulls(4)
    var blobShaderR = 0f
}

internal fun drawFluidOrb(
    canvas: Canvas, paint: Paint, fluid: FluidOrb,
    cx: Float, cy: Float, orbR: Float, now: Long,
    levelIn: Float, color: Int, d: Float, active: Boolean,
    bodyShader: RadialGradient?, glowShader: RadialGradient?,
    alpha: Int = 255
) {
    // Claude two-stage smoothing + dt-integrated phases.
    // Inactive: phases/level frozen, drawn once, no loop.
    val dt = if (!active || fluid.lastMs == 0L) 0f
        else ((now - fluid.lastMs) / 1000f).coerceAtMost(0.05f)
    fluid.lastMs = if (active) now else 0L
    if (active && dt > 0f) {
        val tau = if (levelIn > fluid.env) 0.08f else 0.35f
        fluid.env += (levelIn - fluid.env) *
            (1f - kotlin.math.exp(-dt / tau))
        fluid.level2 += (fluid.env - fluid.level2) *
            (1f - kotlin.math.exp(-dt / 0.09f))
        fluid.flow += dt
        fluid.morph += dt * (0.7f + fluid.level2 * 1.8f)
    } else if (!active) {
        fluid.env = 0f; fluid.level2 = 0f
    }
    val level = if (active) fluid.level2 else 0f

    // Morphing edge: Claude harmonics (2/3/5, weighted),
    // amp grows with voice level; frozen shape inactive.
    val n = 56
    val amp = if (active) 0.035f + 0.07f * level else 0.012f
    val m = if (active) fluid.morph else 0.7f
    for (i in 0 until n) {
        val t = i * 2.0 * Math.PI / n
        val wave = 0.55f * sin(2.0 * t + m).toFloat() +
            0.30f * sin(3.0 * t - m * 1.3f).toFloat() +
            0.15f * sin(5.0 * t + m * 1.7f).toFloat()
        val r = orbR * (1f + amp * wave)
        fluid.pts[i * 2] = cx + r * cos(t).toFloat()
        fluid.pts[i * 2 + 1] = cy + r * sin(t).toFloat()
    }
    val path = fluid.path
    path.reset()
    val last = (n - 1) * 2
    path.moveTo(
        (fluid.pts[last] + fluid.pts[0]) / 2f,
        (fluid.pts[last + 1] + fluid.pts[1]) / 2f)
    for (i in 0 until n) {
        val j = ((i + 1) % n) * 2
        path.quadTo(
            fluid.pts[i * 2], fluid.pts[i * 2 + 1],
            (fluid.pts[i * 2] + fluid.pts[j]) / 2f,
            (fluid.pts[i * 2 + 1] + fluid.pts[j + 1]) / 2f)
    }
    path.close()

    // Soft halo (replaces Claude BlurMaskFilter, which is
    // unreliable on the hardware layer and costlier on S9).
    paint.style = Paint.Style.FILL
    paint.alpha = alpha
    paint.shader = glowShader
    canvas.save()
    canvas.translate(cx, cy)
    canvas.scale(1.22f, 1.22f)
    canvas.translate(-cx, -cy)
    canvas.drawPath(path, paint)
    canvas.restore()

    // Body gradient, centre drifting with flow phase.
    if (bodyShader != null) {
        val driftX = if (active)
            orbR * 0.16f * sin(fluid.flow * 0.77f) else 0f
        val driftY = if (active)
            orbR * 0.12f * cos(fluid.flow * 0.59f) else 0f
        fluid.matrix.setTranslate(driftX, driftY)
        bodyShader.setLocalMatrix(fluid.matrix)
    }
    paint.shader = bodyShader
    canvas.drawPath(path, paint)
    paint.shader = null

    // Claude orbiting colour blobs, clipped to the body
    // (clipPath instead of saveLayer: cheaper per frame).
    // Shaders cached, rebuilt only on radius-bucket change.
    val blobR = orbR * 1.15f
    val bucket = (blobR / (2f * d)).toInt() * 2f * d
    if (fluid.blobShaders[0] == null ||
        fluid.blobShaderR != bucket) {
        fluid.blobShaderR = bucket
        for (i in 0 until 4) {
            val c = fluid.blobColors[i]
            fluid.blobShaders[i] = RadialGradient(
                0f, 0f, bucket.coerceAtLeast(1f),
                c, c and 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
    }
    canvas.save()
    canvas.clipPath(path)
    for (i in 0 until 4) {
        val a = fluid.flow * (0.35f + i * 0.09f) *
            (if (i % 2 == 0) 1f else -1f) + i * 1.6f
        val orbit = orbR *
            (0.45f + 0.15f * sin(fluid.flow * 0.5f + i))
        fluid.blobPaint.shader = fluid.blobShaders[i]
        fluid.blobPaint.alpha = alpha
        canvas.save()
        canvas.translate(cx + orbit * cos(a),
            cy + orbit * sin(a))
        canvas.drawCircle(0f, 0f, blobR, fluid.blobPaint)
        canvas.restore()
    }
    canvas.restore()
    fluid.blobPaint.shader = null

    // Soft edge stroke following the morph, no hard rim.
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.2f * d
    paint.color = Color.argb(75, 170, 215, 255)
    canvas.drawPath(path, paint)
    paint.style = Paint.Style.FILL
    paint.alpha = 255
}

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

    // Level setters never invalidate while the vsync loop
    // runs: extra invalidate() calls from recognizer/TTS
    // updates landed between vsyncs and made frame pacing
    // uneven (visible jank on the S9). The loop reads the
    // newest level each frame. Only kick one draw if the
    // loop is not running yet (lastFrameAt == 0).
    var micLevel: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (status == BroStatus.LISTENING &&
                lastFrameAt == 0L) invalidate()
        }

    var speechLevel: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (status == BroStatus.SPEAKING &&
                lastFrameAt == 0L) invalidate()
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

    // Cached per-frame drawing objects: onDraw allocates
    // nothing. Gradients are rebuilt only when size, colour
    // or the radius bucket changes (radius is quantised to
    // 2dp steps; the drawn circle keeps its exact radius,
    // so the look is unchanged). Two fresh RadialGradients
    // + arrays + RectFs every frame caused GC jank.
    private val fluid = FluidOrb()
    private val barRect = RectF()
    private val waveRect = RectF()
    private val stopRect = RectF()
    private val orbStops = floatArrayOf(0f, 0.35f, 0.72f, 1f)
    private val orbColors = IntArray(4)
    private val waveFrac = FloatArray(36) { i ->
        val seed = sin(i * 12.9898) * 43758.5453
        abs(seed - seed.toInt()).toFloat()
    }
    private var barShader: LinearGradient? = null
    private var barShaderH = -1f
    private var glowShader: RadialGradient? = null
    private var glowKey = Long.MIN_VALUE
    private var bodyShader: RadialGradient? = null
    private var cachedLabel = ""
    private var cachedLabelWidth = 0f
    private var cachedLabelKey = -1
    private var cachedWrapFor: String? = null
    private var cachedWrapWidth = -1f
    private var cachedWrapCompact = false
    private var cachedLines: List<String> = emptyList()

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
        // Attack/release: swell fast on voice (~45ms),
        // settle slowly (~220ms) — liquid, not jumpy.
        val tau = if (target > displayedLevel) 45f else 220f
        val alpha = dt / (dt + tau)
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
        if (barShader == null || barShaderH != h) {
            barShaderH = h
            barShader = LinearGradient(
                0f, 0f, 0f, h,
                Color.rgb(16, 28, 58), Color.rgb(7, 13, 32),
                Shader.TileMode.CLAMP
            )
        }
        paint.shader = barShader
        barRect.set(1f, 1f, w - 1f, h - 1f)
        val bar = barRect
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
            else {
                // Short settle decay (Claude battery snippet):
                // a few 33ms frames while level falls to rest,
                // then fully static — no idle loop.
                displayedLevel =
                    if (displayedLevel > 0.01f)
                        displayedLevel * 0.72f else 0f
                lastFrameAt = 0L
                displayedLevel
            }

        // Glowing orb, left.
        val orbCx = if (compact) 40f * d else 58f * d
        val orbCy = h / 2f
        // Slow breathing (~4s), not a hard pulse.
        val pulse = if (active) {
            1f + 0.03f * sin(now / 650.0).toFloat()
        } else 1f
        val orbR = (if (compact) 23f else 34f) * d *
            pulse * (1f + level * 0.18f)
        val color = accent()
        val bucket = (orbR / (2f * d)).toInt()
        val key = (color.toLong() shl 32) or
            (bucket.toLong() and 0xFFFFFFFFL) or
            (if (compact) 1L shl 31 else 0L)
        if (glowShader == null || glowKey != key) {
            glowKey = key
            val qR = bucket * 2f * d
            glowShader = RadialGradient(
                orbCx, orbCy, qR * 1.9f,
                Color.argb(70, Color.red(color),
                    Color.green(color), Color.blue(color)),
                Color.argb(0, Color.red(color),
                    Color.green(color), Color.blue(color)),
                Shader.TileMode.CLAMP
            )
            orbColors[0] = Color.WHITE
            orbColors[1] = Color.rgb(150, 205, 255)
            orbColors[2] = color
            orbColors[3] = Color.rgb(20, 70, 170)
            bodyShader = RadialGradient(
                orbCx - qR * 0.3f, orbCy - qR * 0.35f,
                qR * 1.25f, orbColors, orbStops,
                Shader.TileMode.CLAMP
            )
        }
        drawFluidOrb(
            canvas, paint, fluid, orbCx, orbCy, orbR, now,
            level, color, d, active, bodyShader, glowShader)

        // Text column: status, waveform, transcript.
        val textX = if (compact) 76f * d else 112f * d
        val stopReserve = if (stopVisible)
            (if (compact) 64f else 84f) * d else 20f * d
        val textRight = w - stopReserve
        statusPaint.textSize =
            (if (compact) 13.5f else 15f) * d
        val statusY = if (compact) 23f * d else 34f * d
        val labelKey = status.ordinal * 2 +
            (if (compact) 1 else 0)
        if (cachedLabelKey != labelKey) {
            cachedLabelKey = labelKey
            cachedLabel = label()
            cachedLabelWidth =
                statusPaint.measureText(cachedLabel)
        }
        canvas.drawText(cachedLabel, textX, statusY, statusPaint)
        val labelWidth = cachedLabelWidth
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
            val anim = if (active) {
                0.55f + 0.45f *
                    sin(now / 160.0 + i * 0.55).toFloat()
            } else 0.35f
            val amp = (3f + (if (compact) 8f else 13f) *
                waveFrac[i] * anim * (0.45f + level)) * d
            val x = waveLeft + i * step + step / 2f
            waveRect.set(x - 1.1f * d, waveY - amp,
                x + 1.1f * d, waveY + amp)
            canvas.drawRoundRect(
                waveRect, 1.1f * d, 1.1f * d, paint)
        }

        // Transcript, up to two lines, ellipsised.
        transcriptPaint.textSize =
            (if (compact) 14.5f else 16.5f) * d
        val maxWidth = textRight - textX
        if (cachedWrapFor != transcript ||
            cachedWrapWidth != maxWidth ||
            cachedWrapCompact != compact) {
            cachedWrapFor = transcript
            cachedWrapWidth = maxWidth
            cachedWrapCompact = compact
            cachedLines = wrapText(
                transcript, transcriptPaint, maxWidth)
        }
        val lines = cachedLines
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
            stopRect.set(cx - s, cy - s, cx + s, cy + s)
            canvas.drawRoundRect(
                stopRect, 3f * d, 3f * d, paint)
        }

        // Claude battery snippet (2026-12-25): ~30fps cap
        // while listening/speaking, plus a short settle
        // while the level decays; idle/thinking/paused
        // draw once and stay static — low energy.
        if (isShown && (active || displayedLevel > 0.01f))
            postInvalidateDelayed(33)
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

    // Level setters never invalidate while the vsync loop
    // runs: recognizer RMS updates arrive many times a
    // second, and each extra invalidate() landed between
    // vsyncs, making frame pacing uneven (visible jank on
    // the S9). The loop reads the newest level each frame
    // and smoothLevel interpolates it. Only kick one draw
    // if the loop is not running yet (lastFrameAt == 0).
    var micLevel: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (status == BroStatus.LISTENING &&
                lastFrameAt == 0L) invalidate()
        }

    var speechLevel: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (status == BroStatus.SPEAKING &&
                lastFrameAt == 0L) invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Cached per-frame drawing objects: onDraw allocates
    // nothing. Gradients rebuild only when colour or the
    // radius bucket changes (quantised to 2dp steps; the
    // drawn circle keeps its exact radius, look unchanged).
    // Two fresh RadialGradients + arrays every frame, in a
    // software-rendered overlay window, caused GC/raster
    // jank on the S9.
    private val fluid = FluidOrb()
    private val arcRect = RectF()
    private val orbStops = floatArrayOf(0f, 0.35f, 0.72f, 1f)
    private val orbColors = IntArray(4)
    private var glowShader: RadialGradient? = null
    private var bodyShader: RadialGradient? = null
    private var shaderKey = Long.MIN_VALUE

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
        // Attack/release: swell fast on voice (~45ms),
        // settle slowly (~220ms) — liquid, not jumpy.
        val tau = if (target > displayedLevel) 45f else 220f
        val alpha = dt / (dt + tau)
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
        // GPU layer for the small transparent orb: gradients
        // rasterise on GPU instead of the CPU every frame.
        // Safe here — tiny view, no text, alpha preserved.
        // The overlay window also sets
        // FLAG_HARDWARE_ACCELERATED (OverlayService).
        setLayerType(LAYER_TYPE_HARDWARE, null)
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
            else {
                // Short settle decay (Claude battery snippet):
                // a few 33ms frames while level falls to rest,
                // then fully static — no idle loop.
                displayedLevel =
                    if (displayedLevel > 0.01f)
                        displayedLevel * 0.72f else 0f
                lastFrameAt = 0L
                displayedLevel
            }
        val color = accent()
        val baseR = min(w, h) * 0.30f
        // Slow breathing (~4s), not a hard pulse.
        val pulse = if (active) {
            1f + 0.03f * sin(now / 650.0).toFloat()
        } else 1f
        val orbR = baseR * pulse * (1f + level * 0.22f)
        // Hard cap: glow/rings/arc/rim never reach the square
        // window edge, so no clipped square halo can appear.
        val maxR = min(w, h) / 2f - 2f * d

        paint.alpha = 255
        // Soft outer glow + body gradients, cached by
        // colour + radius bucket (see fields above).
        val bucket = (orbR / (2f * d)).toInt()
        val key = (color.toLong() shl 32) or
            (bucket.toLong() and 0xFFFFFFFFL) or
            (width.toLong() shl 16)
        if (glowShader == null || shaderKey != key) {
            shaderKey = key
            val qR = bucket * 2f * d
            glowShader = RadialGradient(
                cx, cy, min(qR * 1.45f, maxR),
                Color.argb(55, Color.red(color),
                    Color.green(color), Color.blue(color)),
                Color.argb(0, Color.red(color),
                    Color.green(color), Color.blue(color)),
                Shader.TileMode.CLAMP
            )
            orbColors[0] = Color.WHITE
            orbColors[1] = Color.rgb(150, 205, 255)
            orbColors[2] = color
            orbColors[3] = Color.rgb(20, 70, 170)
            bodyShader = RadialGradient(
                cx - qR * 0.3f, cy - qR * 0.35f,
                qR * 1.25f, orbColors, orbStops,
                Shader.TileMode.CLAMP
            )
        }

        // Static arc while thinking (no animation loop).
        if (status == BroStatus.THINKING) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f * d
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = Color.argb(180, Color.red(color),
                Color.green(color), Color.blue(color))
            val arcR = min(orbR + 8f * d, maxR)
            val start = -60f
            arcRect.set(cx - arcR, cy - arcR,
                cx + arcR, cy + arcR)
            canvas.drawArc(arcRect, start, 110f, false, paint)
            paint.strokeCap = Paint.Cap.BUTT
        }

        // Fluid orb body: morphing liquid edge, soft halo,
        // flowing colour — dimmed when paused.
        drawFluidOrb(
            canvas, paint, fluid, cx, cy, orbR, now,
            level, color, d, active, bodyShader, glowShader,
            alpha = if (status == BroStatus.PAUSED) 150 else 255)

        // Claude battery snippet (2026-12-25): ~30fps cap
        // while listening/speaking, plus a short settle
        // while the level decays; idle/thinking/paused
        // draw once and stay static — low energy.
        if (isShown && (active || displayedLevel > 0.01f))
            postInvalidateDelayed(33)
    }
}
