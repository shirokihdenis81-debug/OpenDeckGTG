package com.sotfar.oslmap

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/** Maneuver arrows (straight, left, right, exit, U-turn, roundabout, finish), drawn as vectors. */
object TurnArrow {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun angle(kind: String): Float? = when (kind) {
        "straight", "merge", "start" -> 0f
        "slight_right", "exit_right" -> 45f
        "right" -> 90f
        "sharp_right" -> 135f
        "slight_left", "exit_left" -> -45f
        "left" -> -90f
        "sharp_left" -> -135f
        else -> null
    }

    /** Draws the arrow for [kind] inside a circle of radius r centred at (cx, cy). */
    fun draw(c: Canvas, kind: String, cx: Float, cy: Float, r: Float, color: Int) {
        line.color = color; fill.color = color
        line.strokeWidth = r * 0.17f
        when (kind) {
            "finish" -> {   // checkered flag square
                val s = r * 0.32f
                for (i in 0 until 2) for (j in 0 until 2) if ((i + j) % 2 == 0)
                    c.drawRect(cx - s + i * s, cy - s + j * s, cx + i * s, cy + j * s, fill)
                line.strokeWidth = r * 0.08f
                c.drawRect(cx - s, cy - s, cx + s, cy + s, line)
                return
            }
            "uturn" -> {
                val p = Path()
                p.moveTo(cx + r * 0.28f, cy + r * 0.55f); p.lineTo(cx + r * 0.28f, cy - r * 0.1f)
                p.arcTo(RectF(cx - r * 0.28f, cy - r * 0.38f, cx + r * 0.28f, cy + r * 0.18f), 0f, -180f)
                p.lineTo(cx - r * 0.28f, cy + r * 0.2f)
                c.drawPath(p, line)
                head(c, cx - r * 0.28f, cy + r * 0.42f, 180f, r)
                return
            }
            "roundabout" -> {
                c.drawCircle(cx, cy - r * 0.05f, r * 0.24f, line)
                c.drawLine(cx, cy + r * 0.6f, cx, cy + r * 0.2f, line)
                val a = Math.toRadians(-45.0)
                val sx = cx + (r * 0.24f * sin(a)).toFloat() * -1; val sy = cy - r * 0.05f - (r * 0.24f * cos(a)).toFloat()
                c.drawLine(sx, sy, sx + r * 0.3f, sy - r * 0.3f, line)
                head(c, sx + r * 0.36f, sy - r * 0.36f, 45f, r)
                return
            }
        }
        val deg = angle(kind) ?: 0f
        val bend = cy + r * 0.05f
        val len = r * 0.45f
        val rad = Math.toRadians(deg.toDouble())
        val ex = cx + (len * sin(rad)).toFloat(); val ey = bend - (len * cos(rad)).toFloat()
        val p = Path(); p.moveTo(cx, cy + r * 0.6f); p.lineTo(cx, bend); p.lineTo(ex, ey)
        c.drawPath(p, line)
        if (kind == "start") c.drawCircle(cx, cy + r * 0.6f, r * 0.13f, fill)
        head(c, ex + (r * 0.12f * sin(rad)).toFloat(), ey - (r * 0.12f * cos(rad)).toFloat(), deg, r)
    }

    private fun head(c: Canvas, tx: Float, ty: Float, deg: Float, r: Float) {
        val h = r * 0.34f; val w = r * 0.24f
        val p = Path(); p.moveTo(0f, -h * 0.5f); p.lineTo(w, h * 0.5f); p.lineTo(-w, h * 0.5f); p.close()
        c.save(); c.translate(tx, ty); c.rotate(deg); c.drawPath(p, fill); c.restore()
    }
}

/** A round maneuver badge for the screen (top card, "then" card, list rows). */
class TurnIconView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var kind = "straight"; set(v) { field = v; invalidate() }
    var bg = 0xFF2E8B57.toInt(); set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val r = minOf(width, height) / 2f
        p.color = bg; c.drawCircle(width / 2f, height / 2f, r, p)
        TurnArrow.draw(c, kind, width / 2f, height / 2f, r, Color.WHITE)
    }
}
