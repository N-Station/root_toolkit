package com.toolbox.root.features.perf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

class SimpleLineChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var points: List<Float> = emptyList()
    private var lineColor: Int = Color.parseColor("#0B57D0")
    private var unit: String = ""

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = lineColor
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(45, 130, 140, 160)
        strokeWidth = 2f
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY
        textSize = 26f
    }

    private val path = Path()

    fun setData(values: List<Float>, color: Int = lineColor, unitLabel: String = "") {
        points = values
        lineColor = color
        linePaint.color = color
        unit = unitLabel
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val padL = 16f
        val padR = 16f
        val padT = 36f
        val padB = 24f

        val chartW = (w - padL - padR).coerceAtLeast(1f)
        val chartH = (h - padT - padB).coerceAtLeast(1f)

        // Draw 3 horizontal guide lines
        for (i in 0..2) {
            val y = padT + chartH * i / 2f
            canvas.drawLine(padL, y, w - padR, y, gridPaint)
        }

        if (points.isEmpty()) {
            canvas.drawText("暂无采样数据", padL + 12f, h / 2f, textPaint)
            return
        }

        val minVal = points.minOrNull() ?: 0f
        val maxVal = points.maxOrNull() ?: 1f
        val span = (maxVal - minVal).let { if (it < 0.01f) 1f else it }

        canvas.drawText("Max ${"%.1f".format(maxVal)}$unit  Min ${"%.1f".format(minVal)}$unit", padL, 26f, textPaint)

        path.reset()
        points.forEachIndexed { idx, value ->
            val x = if (points.size == 1) padL + chartW / 2f else padL + chartW * idx / (points.size - 1)
            val norm = (value - minVal) / span
            val y = padT + chartH * (1f - norm)
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, linePaint)
    }
}
