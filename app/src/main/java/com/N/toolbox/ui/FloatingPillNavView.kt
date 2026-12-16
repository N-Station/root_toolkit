package com.N.toolbox.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.google.android.material.card.MaterialCardView
import com.N.toolbox.core.ThemeManager

/**
 * 精致紧凑的 MD3E 悬浮胶囊导航栏（对标参考图比例）：
 * 硬件加速弹性指示器平滑滑动 + 选中项图标与文字轻盈展开，零 TransitionManager 布局卡顿。
 */
class FloatingPillNavView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : MaterialCardView(context, attrs, defStyleAttr) {

    data class NavTab(
        val id: Int,
        val label: String,
        @DrawableRes val iconRes: Int
    )

    private data class TabHolder(
        val tab: NavTab,
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView
    )

    private val holders = mutableListOf<TabHolder>()
    private var selectedId: Int = -1
    private var onSelectListener: ((Int) -> Unit)? = null

    private var pillLeft = 0f
    private var pillRight = 0f
    private var pillInitialized = false
    private var pillAnimator: ValueAnimator? = null

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillRect = RectF()

    private val row = object : LinearLayout(context) {
        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = dp(6)
            setPadding(pad, pad, pad, pad)
            setWillNotDraw(false)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val active = holders.firstOrNull { it.tab.id == selectedId } ?: return
            val targetL = active.container.left.toFloat()
            val targetR = active.container.right.toFloat()
            if (!pillInitialized || (pillAnimator?.isRunning != true && (pillLeft != targetL || pillRight != targetR))) {
                if (!pillInitialized) {
                    pillLeft = targetL
                    pillRight = targetR
                    pillInitialized = true
                    invalidate()
                } else {
                    animatePillTo(targetL, targetR)
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (pillInitialized && pillRight > pillLeft) {
                pillPaint.color = ThemeManager.resolveColor(
                    context,
                    com.google.android.material.R.attr.colorSecondaryContainer,
                    0xFF3A4458.toInt()
                )
                val vPad = dp(6).toFloat()
                val radius = (height - vPad * 2f) / 2f
                pillRect.set(pillLeft, vPad, pillRight, height - vPad)
                canvas.drawRoundRect(pillRect, radius, radius, pillPaint)
            }
            super.onDraw(canvas)
        }
    }

    init {
        radius = dp(30).toFloat()
        strokeWidth = 0
        cardElevation = dp(8).toFloat()
        useCompatPadding = false
        preventCornerOverlap = false
        setCardBackgroundColor(
            ThemeManager.resolveColor(
                context,
                com.google.android.material.R.attr.colorSurfaceContainerHigh,
                0xFF20242C.toInt()
            )
        )
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun setTabs(tabs: List<NavTab>, onSelect: (Int) -> Unit) {
        onSelectListener = onSelect
        row.removeAllViews()
        holders.clear()
        pillInitialized = false

        tabs.forEachIndexed { idx, tab ->
            val itemBox = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                minimumWidth = dp(52)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(44)
                ).apply {
                    if (idx > 0) marginStart = dp(4)
                }
                setPadding(dp(14), 0, dp(14), 0)
            }

            val icon = ImageView(context).apply {
                setImageResource(tab.iconRes)
                layoutParams = LinearLayout.LayoutParams(dp(21), dp(21))
            }

            val label = TextView(context).apply {
                text = tab.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                paint.isFakeBoldText = true
                maxLines = 1
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(7)
                }
                ThemeManager.styleTextView(this)
            }

            itemBox.addView(icon)
            itemBox.addView(label)
            SpringMotion.attachPressBounce(itemBox, 0.94f)
            itemBox.setOnClickListener { selectTab(tab.id, animate = true, notify = true) }

            row.addView(itemBox)
            holders.add(TabHolder(tab, itemBox, icon, label))
        }
    }

    fun selectTab(tabId: Int, animate: Boolean = true, notify: Boolean = false) {
        if (selectedId == tabId) return
        selectedId = tabId

        val activeFg = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSecondaryContainer,
            0xFFDBE2F9.toInt()
        )
        val inactiveFg = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            0xFF8E95A3.toInt()
        )

        holders.forEach { h ->
            val isSelected = h.tab.id == tabId
            h.label.visibility = if (isSelected) View.VISIBLE else View.GONE
            h.label.setTextColor(activeFg)
            h.icon.imageTintList = ColorStateList.valueOf(if (isSelected) activeFg else inactiveFg)
            if (isSelected) {
                h.container.setPadding(dp(18), 0, dp(18), 0)
                if (animate && isLaidOut) {
                    h.label.alpha = 0f
                    h.label.animate().alpha(1f).setDuration(180L).start()
                    h.icon.scaleX = 0.86f
                    h.icon.scaleY = 0.86f
                    h.icon.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(240L)
                        .setInterpolator(SpringMotion.SPRING_OVERSHOOT)
                        .start()
                }
            } else {
                h.container.setPadding(dp(14), 0, dp(14), 0)
            }
        }

        if (!animate) {
            pillInitialized = false
        }
        row.requestLayout()

        if (notify) {
            onSelectListener?.invoke(tabId)
        }
    }

    private fun animatePillTo(targetL: Float, targetR: Float) {
        val startL = pillLeft
        val startR = pillRight
        pillAnimator?.cancel()
        pillAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = SpringMotion.SPRING_OVERSHOOT
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                pillLeft = startL + (targetL - startL) * f
                pillRight = startR + (targetR - startR) * f
                row.invalidate()
            }
            start()
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}
