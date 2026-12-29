package com.krish.advancegamespace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View

// Small live line graph. push() adds a sample, the newest sample is on the right.
class GraphView(ctx: Context, private val lineColor: Int, private val maxV: Float) : View(ctx) {
    private val values = ArrayDeque<Float>()
    private val maxPoints = 60
    private val path = Path()
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = lineColor
    }
    private val bgPaint = Paint().apply { color = Color.argb(51, 255, 255, 255) }

    fun push(v: Float) {
        values.addLast(v.coerceIn(0f, maxV))
        while (values.size > maxPoints) values.removeFirst()
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        if (values.size < 2) return
        path.reset()
        values.forEachIndexed { i, v ->
            val x = w * i / (maxPoints - 1)
            val y = h - (v / maxV) * h
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, linePaint)
    }
}
