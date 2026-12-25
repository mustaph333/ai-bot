package com.jinxxs.phonecat

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.sin

/** Assistant status shown by the overlay orb/bar. */
enum class BroStatus { IDLE, LISTENING, THINKING, SPEAKING, PAUSED }

/** Explicit Skydive-style session state. OFF means Bro is not
 *  listening and is not reading/acting on the screen. */
enum class BroSessionState { OFF, ACTIVE, PAUSED }

/**
 * Professional overlay bar: a clean orb, the name "Bro", a
 * plain status word (Idle / Listening / Thinking / Speaking /
 * Paused) and a privacy detail line (mic/screen session state).
 * No character, no sprite. The orb pulses gently while
 * listening/speaking and reacts to mic/speech level.
 * Tap = start/pause/resume session, drag = move,
 * long-press = settings (touch handling in OverlayService).
 */
class BroOrbView(context: Context) : View(context) {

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

    /** 0..1 microphone level while listening. */
    var micLevel: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (status == BroStatus.LISTENING) invalidate()
        }

    /** 0..1 speech level while speaking. */
    var speechLevel: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (status == BroStatus.SPEAKING) invalidate()
        }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 13, 18, 32)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.argb(120, 110, 170, 255)
    }
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 44f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(170, 195, 230)
        textSize = 34f
        typeface = Typeface.SANS_SERIF
    }
    private val detailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(140, 170, 210)
        textSize = 25f
        typeface = Typeface.SANS_SERIF
    }

    private var displayedLevel = 0f
    private var lastFrameAt = 0L
    private fun smoothLevel(target: Float, now: Long): Float {
        val dt = if (lastFrameAt == 0L) 16L
            else (now - lastFrameAt).coerceIn(1L, 100L)
        lastFrameAt = now
        displayedLevel += (target - displayedLevel) *
            (dt / (dt + 90f))
        return displayedLevel
    }

    init {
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
        BroStatus.LISTENING -> Color.rgb(64, 196, 255)
        BroStatus.THINKING -> Color.rgb(150, 130, 255)
        BroStatus.SPEAKING -> Color.rgb(64, 230, 180)
        BroStatus.PAUSED -> Color.rgb(150, 160, 175)
        BroStatus.IDLE -> Color.rgb(90, 140, 220)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val bar = RectF(2f, 2f, w - 2f, h - 2f)
        val radius = h / 2f
        canvas.drawRoundRect(bar, radius, radius, barPaint)
        canvas.drawRoundRect(bar, radius, radius, borderPaint)

        // Low energy: animate only listening/speaking.
        val active = status == BroStatus.LISTENING ||
            status == BroStatus.SPEAKING
        val pulse = if (active) {
            1f + 0.06f * sin(
                SystemClock.uptimeMillis() / 280.0).toFloat()
        } else 1f
        val targetLevel = when (status) {
            BroStatus.LISTENING -> micLevel
            BroStatus.SPEAKING -> speechLevel
            else -> 0f
        }
        val level = if (active) smoothLevel(
            targetLevel, SystemClock.uptimeMillis())
            else { displayedLevel = 0f; lastFrameAt = 0L; 0f }
        val cx = h / 2f + 6f
        val cy = h / 2f
        val orbR = h * 0.30f * pulse * (1f + level * 0.25f)
        val color = accent()
        ringPaint.color = Color.argb(90, Color.red(color),
            Color.green(color), Color.blue(color))
        canvas.drawCircle(cx, cy, orbR + 10f + level * 14f, ringPaint)
        orbPaint.color = color
        canvas.drawCircle(cx, cy, orbR, orbPaint)
        // Small highlight so the orb reads as a clean sphere.
        orbPaint.color = Color.argb(160, 255, 255, 255)
        canvas.drawCircle(
            cx - orbR * 0.35f, cy - orbR * 0.35f,
            orbR * 0.28f, orbPaint)

        val textX = h + 18f
        canvas.drawText("Bro", textX, cy - 26f, namePaint)
        canvas.drawText(label(), textX, cy + 18f, statusPaint)
        canvas.drawText(detail, textX, cy + 54f, detailPaint)

        // Claude battery snippet: ~30fps while active.
        if (isShown && active) postInvalidateDelayed(33)
    }
}
