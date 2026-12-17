package com.N.toolbox.features.power

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.N.toolbox.core.ThemeManager
import kotlin.math.min

/** MD3E 圆形电量环（对标 Battery Guru 首页 100% 电量环） */
class BatteryRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var level: Int = 0
    private var isCharging: Boolean = false

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        fontFeatureSettings = "tnum"
        ThemeManager.getExpressiveTypeface()?.let { typeface = it }
    }
    private val pctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
    }
    private val arcRect = RectF()

    fun setState(levelPct: Int, charging: Boolean) {
        level = levelPct.coerceIn(0, 100)
        isCharging = charging
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val stroke = size * 0.095f
        trackPaint.strokeWidth = stroke
        progressPaint.strokeWidth = stroke

        trackPaint.color = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerHighest,
            0x33888888
        )
        progressPaint.color = when {
            isCharging -> 0xFF2E7D5B.toInt()
            level <= 20 -> 0xFFE5534B.toInt()
            else -> ThemeManager.resolveColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFF4DABF7.toInt())
        }
        val onSurface = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSurface,
            Color.WHITE
        )
        textPaint.color = onSurface
        pctPaint.color = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            Color.GRAY
        )

        val pad = stroke / 2f + 2f
        val cx = width / 2f
        val cy = height / 2f
        val r = (size / 2f) - pad
        arcRect.set(cx - r, cy - r, cx + r, cy + r)

        canvas.drawArc(arcRect, -90f, 360f, false, trackPaint)
        canvas.drawArc(arcRect, -90f, (level / 100f) * 360f, false, progressPaint)

        textPaint.textSize = size * 0.27f
        pctPaint.textSize = size * 0.12f
        val numY = cy + textPaint.textSize * 0.34f
        canvas.drawText("$level%", cx, numY, textPaint)
    }
}

/** 7 天充入/放出双柱图（带 100% 虚线基准线） */
class DualBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class BarDay(val label: String, val chargedPct: Int, val dischargedPct: Int)

    private var days: List<BarDay> = emptyList()

    private val chargePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2E7D5B.toInt() }
    private val dischargePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF29B92.toInt() }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33888888 }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x559AA0AA
        strokeWidth = 2f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 26f
    }

    fun setDays(list: List<BarDay>) {
        days = list
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val isNight = ThemeManager.isNightModeActive(context)
        chargePaint.color = if (isNight) 0xFF7CC9A3.toInt() else 0xFF2E7D5B.toInt()
        dischargePaint.color = if (isNight) 0xFFE39B95.toInt() else 0xFFD47B73.toInt()
        labelPaint.color = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            0xFF9AA0AA.toInt()
        )
        if (days.isEmpty()) {
            canvas.drawText("暂无历史记录", w / 2f, h / 2f, labelPaint)
            return
        }

        val padTop = 16f
        val padBottom = 40f
        val chartH = (h - padTop - padBottom).coerceAtLeast(20f)
        val maxVal = maxOf(100, days.maxOf { maxOf(it.chargedPct, it.dischargedPct) })

        // 100% reference line
        val y100 = padTop + chartH * (1f - 100f / maxVal.toFloat())
        canvas.drawLine(8f, y100, w - 8f, y100, dashPaint)

        val slotW = w / days.size.toFloat()
        val barW = (slotW * 0.28f).coerceIn(8f, 22f)
        val gap = (barW * 0.35f).coerceAtLeast(4f)
        val radius = barW / 2f

        days.forEachIndexed { idx, d ->
            val cx = slotW * idx + slotW / 2f
            val baseY = padTop + chartH

            val chH = if (d.chargedPct > 0) (d.chargedPct / maxVal.toFloat()) * chartH else 10f
            val disH = if (d.dischargedPct > 0) (d.dischargedPct / maxVal.toFloat()) * chartH else 10f

            val leftL = cx - gap / 2f - barW
            val rightL = cx + gap / 2f
            canvas.drawRoundRect(
                leftL, baseY - chH.coerceAtLeast(10f), leftL + barW, baseY,
                radius, radius, if (d.chargedPct > 0) chargePaint else emptyPaint
            )
            canvas.drawRoundRect(
                rightL, baseY - disH.coerceAtLeast(10f), rightL + barW, baseY,
                radius, radius, if (d.dischargedPct > 0) dischargePaint else emptyPaint
            )
            canvas.drawText(d.label, cx, h - 8f, labelPaint)
        }
    }
}

/** 7×24 耗电时段热力图（单元格越亮代表该小时耗电越多） */
class HourlyHeatmapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class HeatRow(val label: String, val hours: FloatArray)

    private var rows: List<HeatRow> = emptyList()
    private val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 24f }

    fun setRows(list: List<HeatRow>) {
        rows = list
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val labelColor = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            0xFF9AA0AA.toInt()
        )
        val accent = ThemeManager.resolveColor(
            context,
            androidx.appcompat.R.attr.colorPrimary,
            0xFFA8C7FA.toInt()
        )
        val baseCell = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerHighest,
            0xFF282E38.toInt()
        )
        labelPaint.color = labelColor

        if (rows.isEmpty()) {
            labelPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("暂无时段数据", w / 2f, h / 2f, labelPaint)
            return
        }

        val leftLabelW = 110f
        val bottomAxisH = 34f
        val gridW = (w - leftLabelW - 8f).coerceAtLeast(48f)
        val gridH = (h - bottomAxisH - 8f).coerceAtLeast(40f)
        val rowCount = rows.size
        val cellGap = 4f
        val cellW = (gridW - cellGap * 23f) / 24f
        val cellH = (gridH - cellGap * (rowCount - 1)) / rowCount.toFloat()
        val maxVal = rows.maxOfOrNull { r -> r.hours.maxOrNull() ?: 0f }?.coerceAtLeast(1f) ?: 1f

        labelPaint.textAlign = Paint.Align.LEFT
        rows.forEachIndexed { rIdx, row ->
            val top = rIdx * (cellH + cellGap)
            canvas.drawText(row.label, 0f, top + cellH * 0.72f, labelPaint)
            for (hr in 0 until 24) {
                val left = leftLabelW + hr * (cellW + cellGap)
                val v = row.hours.getOrElse(hr) { 0f }
                if (v <= 0.1f) {
                    cellPaint.color = baseCell
                    cellPaint.alpha = 110
                } else {
                    val ratio = (v / maxVal).coerceIn(0.18f, 1f)
                    cellPaint.color = accent
                    cellPaint.alpha = (ratio * 255).toInt()
                }
                canvas.drawRoundRect(left, top, left + cellW, top + cellH, 4f, 4f, cellPaint)
            }
        }

        labelPaint.textAlign = Paint.Align.CENTER
        listOf(0, 6, 12, 18).forEach { hr ->
            val x = leftLabelW + hr * (cellW + cellGap) + cellW / 2f
            canvas.drawText("${hr}h", x, h - 6f, labelPaint)
        }
    }
}
