package com.trainer.cueassist

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

class OverlayView(ctx: Context) : View(ctx) {
    private var scene: Scene? = null
    private var segs: List<Seg> = emptyList()
    private var debug = false
    private var sw = 1f
    private var sh = 1f
    private val loc = IntArray(2)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    fun update(s: Scene, g: List<Seg>, d: Boolean, screenW: Int, screenH: Int) {
        scene = s; segs = g; debug = d; sw = screenW.toFloat(); sh = screenH.toFloat()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val s = scene ?: return
        if (!s.ok) return
        getLocationOnScreen(loc)
        val kx = sw / s.w
        val ky = sh / s.h
        val ox = loc[0].toFloat()
        val oy = loc[1].toFloat()
        fun X(v: Float) = v * kx - ox
        fun Y(v: Float) = v * ky - oy
        p.strokeWidth = 5f
        for (g in segs) {
            if (g.kind == 3) {
                p.color = Color.rgb(255, 230, 0)
                c.drawCircle(X(g.x1), Y(g.y1), s.r * kx, p)
            } else {
                p.color = when (g.kind) {
                    0 -> Color.rgb(255, 230, 0)
                    1 -> Color.rgb(255, 70, 0)
                    else -> Color.rgb(255, 105, 180)
                }
                c.drawLine(X(g.x1), Y(g.y1), X(g.x2), Y(g.y2), p)
            }
        }
        if (debug) {
            p.strokeWidth = 2f
            p.color = Color.MAGENTA
            c.drawRect(X(s.l - s.r), Y(s.t - s.r), X(s.rt + s.r), Y(s.bt + s.r), p)
            p.color = Color.GREEN
            for (b in s.balls) c.drawCircle(X(b[0]), Y(b[1]), s.r * kx, p)
            p.color = Color.RED
            s.cue?.let { c.drawCircle(X(it[0]), Y(it[1]), s.r * kx, p) }
        }
    }
}
