package com.N.toolbox.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.N.toolbox.core.ThemeManager

/**
 * 对齐 CustomLand ExpressiveSegmentedSelector 的居中对称分段胶囊标签栏：
 * - 外轨道：CircleShape, surfaceContainerHighest @ 72% alpha, 4dp 内边距
 * - 单项高度：44dp，圆角胶囊选中指示器（colorPrimary + colorOnPrimary）
 * - 动效：0.62/380 弹簧滑动指示器 + ArgbEvaluator 平滑前景色过渡 + 按压微缩放回弹
 */
class SegmentedPillTabView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val tabs = mutableListOf<TextView>()
    private val currentTextColors = mutableListOf<Int>()
    private var selectedIndex = 0
    private var indicatorPos = 0f
    private var indicatorAnimator: ValueAnimator? = null
    private var colorAnimator: ValueAnimator? = null
    private var onSelectListener: ((Int) -> Unit)? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val pad = dp(4f)
    private val argbEvaluator = ArgbEvaluator()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        setWillNotDraw(false)
        val p = pad.toInt()
        setPadding(p, p, p, p)
    }

    fun setTabs(labels: List<String>, initialIndex: Int = 0, onSelect: (Int) -> Unit) {
        onSelectListener = onSelect
        indicatorAnimator?.cancel()
        colorAnimator?.cancel()
        removeAllViews()
        tabs.clear()
        currentTextColors.clear()
        selectedIndex = initialIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
        indicatorPos = selectedIndex.toFloat()

        val itemH = dp(44f).toInt()
        val hPad = dp(8f).toInt()
        labels.forEachIndexed { idx, title ->
            val tv = TextView(context).apply {
                text = title
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                letterSpacing = 0.0115f
                paint.isFakeBoldText = true
                isClickable = true
                isFocusable = true
                setPadding(hPad, 0, hPad, 0)
                layoutParams = LayoutParams(0, itemH, 1f)
                ThemeManager.styleTextView(this)
                SpringMotion.attachPressBounce(this, 0.96f)
                setOnClickListener { SpringMotion.haptic(it); selectIndex(idx, animate = true, notify = true) }
            }
            addView(tv)
            tabs.add(tv)
            currentTextColors.add(0)
        }
        applyTextColors(animate = false)
        invalidate()
    }

    fun selectIndex(index: Int, animate: Boolean = true, notify: Boolean = false) {
        if (index !in tabs.indices) return
        val changed = selectedIndex != index
        selectedIndex = index
        applyTextColors(animate = animate && isLaidOut)

        indicatorAnimator?.cancel()
        if (animate && isLaidOut) {
            indicatorAnimator = ValueAnimator.ofFloat(indicatorPos, index.toFloat()).apply {
                duration = SpringMotion.EXPRESSIVE_SPRING_DURATION_MS
                interpolator = SpringMotion.EXPRESSIVE_SPRING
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

    private fun applyTextColors(animate: Boolean) {
        val activeColor = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnPrimary,
            0xFFFFFFFF.toInt()
        )
        val inactiveColor = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            0xFFC4C6D0.toInt()
        )

        colorAnimator?.cancel()
        if (!animate) {
            tabs.forEachIndexed { idx, tv ->
                val c = if (idx == selectedIndex) activeColor else inactiveColor
                currentTextColors[idx] = c
                tv.setTextColor(c)
            }
            return
        }

        val startColors = currentTextColors.toList()
        val targetColors = tabs.indices.map { idx -> if (idx == selectedIndex) activeColor else inactiveColor }
        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SpringMotion.COLOR_TRANSITION_DURATION_MS
            interpolator = SpringMotion.EMPHASIZED_DECELERATE
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                tabs.forEachIndexed { idx, tv ->
                    val c = argbEvaluator.evaluate(f, startColors[idx], targetColors[idx]) as Int
                    currentTextColors[idx] = c
                    tv.setTextColor(c)
                }
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val rawTrack = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerHighest,
            0xFF33363D.toInt()
        )
        trackPaint.color = ColorUtils.setAlphaComponent(rawTrack, 184) // 72% alpha 对齐 CustomLand

        pillPaint.color = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorPrimary,
            0xFFADC8FF.toInt()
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
