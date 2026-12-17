package com.N.toolkit.features.perf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class SimpleLineChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var values: List<Float> = emptyList()
    private var timestamps: List<Long> = emptyList()
    private var unit: String = ""
    private var minYRange: Float = 0.5f
    private var smoothCurve: Boolean = false

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = Color.parseColor("#0B57D0")
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.argb(40, 128, 128, 128)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 26f
        color = Color.argb(190, 120, 120, 120)
    }
    private val path = Path()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun setData(
        samples: List<Float>,
        color: Int,
        unitLabel: String,
        timeAxisMs: List<Long> = emptyList(),
        minSpan: Float = 0.5f,
        smooth: Boolean = false
    ) {
        values = samples
        timestamps = timeAxisMs
        linePaint.color = color
        unit = unitLabel
        minYRange = minSpan
        smoothCurve = smooth
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padLeft = 16f
        val padRight = 16f
        val padTop = 34f
        val padBottom = 38f
        val plotW = (w - padLeft - padRight).coerceAtLeast(1f)
        val plotH = (h - padTop - padBottom).coerceAtLeast(1f)

        canvas.drawLine(padLeft, padTop + plotH / 2f, w - padRight, padTop + plotH / 2f, gridPaint)
        canvas.drawLine(padLeft, padTop + plotH, w - padRight, padTop + plotH, gridPaint)

        if (values.size < 2) {
            canvas.drawText("等待采样数据...", padLeft + 8f, h / 2f, textPaint)
            return
        }

        val rawMin = values.minOrNull() ?: 0f
        val rawMax = values.maxOrNull() ?: 1f
        val center = (rawMin + rawMax) / 2f
        val span = max(rawMax - rawMin, minYRange)
        val yMin = center - span * 0.6f
        val yMax = center + span * 0.6f
        val yRange = max(yMax - yMin, minYRange)

        val count = values.size
        val pts = values.mapIndexed { idx, v ->
            val x = padLeft + (idx.toFloat() / (count - 1)) * plotW
            val norm = (v - yMin) / yRange
            val y = padTop + plotH - min(1f, max(0f, norm)) * plotH
            x to y
        }

        path.reset()
        path.moveTo(pts[0].first, pts[0].second)
        if (smoothCurve && pts.size >= 3) {
            for (i in 1 until pts.size) {
                val (prevX, prevY) = pts[i - 1]
                val (curX, curY) = pts[i]
                val midX = (prevX + curX) / 2f
                val midY = (prevY + curY) / 2f
                path.quadTo(prevX, prevY, midX, midY)
            }
            path.lineTo(pts.last().first, pts.last().second)
        } else {
            for (i in 1 until pts.size) {
                path.lineTo(pts[i].first, pts[i].second)
            }
        }
        canvas.drawPath(path, linePaint)

        val latest = values.last()
        canvas.drawText(
            "最新: ${"%.1f".format(latest)}$unit | 峰值: ${"%.1f".format(rawMax)}$unit",
            padLeft,
            24f,
            textPaint
        )

        if (timestamps.size == values.size && timestamps.size >= 2) {
            val startText = timeFmt.format(Date(timestamps.first()))
            val endText = timeFmt.format(Date(timestamps.last()))
            canvas.drawText(startText, padLeft, h - 8f, textPaint)
            val endWidth = textPaint.measureText(endText)
            canvas.drawText(endText, w - padRight - endWidth, h - 8f, textPaint)
        }
    }
}
