package com.N.toolbox.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.N.toolbox.core.ThemeManager

/**
 * 居中对称、带顺滑弹性滑动胶囊指示器的 MD3E 分段标签栏（纯 Canvas 渲染，零重排卡顿）
 */
class SegmentedPillTabView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val tabs = mutableListOf<TextView>()
    private var selectedIndex = 0
    private var indicatorPos = 0f
    private var indicatorAnimator: ValueAnimator? = null
    private var onSelectListener: ((Int) -> Unit)? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val pad = dp(4f)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        setWillNotDraw(false)
        val p = pad.toInt()
        setPadding(p, p, p, p)
    }

    fun setTabs(labels: List<String>, initialIndex: Int = 0, onSelect: (Int) -> Unit) {
        onSelectListener = onSelect
        removeAllViews()
        tabs.clear()
        selectedIndex = initialIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
        indicatorPos = selectedIndex.toFloat()

        labels.forEachIndexed { idx, title ->
            val tv = TextView(context).apply {
                text = title
                gravity = Gravity.CENTER
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                paint.isFakeBoldText = true
                isClickable = true
                isFocusable = true
                layoutParams = LayoutParams(0, dp(36f).toInt(), 1f)
                ThemeManager.styleTextView(this)
                setOnClickListener { selectIndex(idx, animate = true, notify = true) }
            }
            addView(tv)
            tabs.add(tv)
        }
        updateTextColors()
        invalidate()
    }

    fun selectIndex(index: Int, animate: Boolean = true, notify: Boolean = false) {
        if (index !in tabs.indices) return
        val changed = selectedIndex != index
        selectedIndex = index
        updateTextColors()

        indicatorAnimator?.cancel()
        if (animate && isLaidOut) {
            indicatorAnimator = ValueAnimator.ofFloat(indicatorPos, index.toFloat()).apply {
                duration = 260L
                interpolator = SpringMotion.SPRING_OVERSHOOT
                addUpdateListener {
                    indicatorPos = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            indicatorPos = index.toFloat()
            invalidate()
        }

        if (notify && changed) {
            onSelectListener?.invoke(index)
        }
    }

    private fun updateTextColors() {
        val activeColor = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSecondaryContainer,
            0xFFFFFFFF.toInt()
        )
        val inactiveColor = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            0xFF9AA0AA.toInt()
        )
        tabs.forEachIndexed { idx, tv ->
            tv.setTextColor(if (idx == selectedIndex) activeColor else inactiveColor)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        trackPaint.color = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            0xFF23262E.toInt()
        )
        pillPaint.color = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorSecondaryContainer,
            0xFF3A4458.toInt()
        )

        val outerRadius = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, outerRadius, outerRadius, trackPaint)

        if (tabs.isNotEmpty()) {
            val innerW = (w - pad * 2f).coerceAtLeast(1f)
            val slotW = innerW / tabs.size.toFloat()
            val left = pad + indicatorPos * slotW
            val innerRadius = (h - pad * 2f) / 2f
            rect.set(left, pad, left + slotW, h - pad)
            canvas.drawRoundRect(rect, innerRadius, innerRadius, pillPaint)
        }
        super.onDraw(canvas)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}
