package com.krish.advancegamespace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

// Thin live graph: filled area + line. push() adds a sample (newest on the right); load() restores history.
// autoMin > 0: the scale grows from autoMin up to the highest value shown, so small values stay visible.
class GraphView(ctx: Context, private val lineColor: Int, private val maxV: Float, private val autoMin: Float = 0f) : View(ctx) {
    private val values = ArrayDeque<Float>()
    private fun scale(): Float = if (autoMin > 0f) maxOf(autoMin, values.maxOrNull() ?: autoMin) else maxV
    private val maxPoints = 60
    private val path = Path()
    private val fillPath = Path()
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        strokeJoin = Paint.Join.ROUND
        color = lineColor
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = lineColor
        alpha = 45
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = lineColor
    }

    fun push(v: Float) {
        values.addLast(v.coerceIn(0f, maxV))
        while (values.size > maxPoints) values.removeFirst()
        postInvalidate()
    }

    fun load(list: List<Float>) {
        values.clear()
        for (v in list.takeLast(maxPoints)) values.addLast(v.coerceIn(0f, maxV))
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (values.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val n = values.size
        val xs = FloatArray(n)
        val ys = FloatArray(n)
        val sc = scale()
        values.forEachIndexed { i, v ->
            xs[i] = if (n == 1) w else w * (i + 1) / maxPoints.toFloat()
            ys[i] = h - (v / sc) * (h - 2f) - 1f
        }
        // Draw from the right edge so the newest sample sits at the right.
        val offset = w - xs[n - 1]
        path.reset()
        fillPath.reset()
        for (i in 0 until n) {
            val x = xs[i] + offset
            if (i == 0) {
                path.moveTo(x, ys[i])
                fillPath.moveTo(x, h)
                fillPath.lineTo(x, ys[i])
            } else {
                path.lineTo(x, ys[i])
                fillPath.lineTo(x, ys[i])
            }
        }
        fillPath.lineTo(xs[n - 1] + offset, h)
        fillPath.close()
        canvas.drawPath(fillPath, fillPaint)
        if (n >= 2) canvas.drawPath(path, linePaint)
        canvas.drawCircle(xs[n - 1] + offset, ys[n - 1], 4f, dotPaint)
    }
}
