package com.N.toolbox.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.google.android.material.card.MaterialCardView
import com.N.toolbox.core.ThemeManager

/**
 * MD3 Expressive 标志性底部悬浮胶囊导航栏：
 * 未选中仅展示图标，选中项通过弹性动画横向展开为「图标 + 名称」胶囊指示器。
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

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val padH = dp(8)
        val padV = dp(6)
        setPadding(padH, padV, padH, padV)
    }

    private val holders = mutableListOf<TabHolder>()
    private var selectedId: Int = -1
    private var onSelectListener: ((Int) -> Unit)? = null

    init {
        radius = dp(32).toFloat()
        strokeWidth = 0
        cardElevation = dp(6).toFloat()
        useCompatPadding = false
        preventCornerOverlap = false
        setCardBackgroundColor(
            ThemeManager.resolveColor(
                context,
                com.google.android.material.R.attr.colorSurfaceContainerHigh,
                0xFF23262E.toInt()
            )
        )
        addView(
            row,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
    }

    fun setTabs(tabs: List<NavTab>, onSelect: (Int) -> Unit) {
        onSelectListener = onSelect
        row.removeAllViews()
        holders.clear()

        tabs.forEachIndexed { idx, tab ->
            val pill = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                minimumHeight = dp(44)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(44)
                )
                if (idx > 0) lp.marginStart = dp(4)
                layoutParams = lp
                setPadding(dp(16), 0, dp(16), 0)
            }

            val icon = ImageView(context).apply {
                setImageResource(tab.iconRes)
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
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
                    marginStart = dp(8)
                }
                ThemeManager.styleTextView(this)
            }

            pill.addView(icon)
            pill.addView(label)
            pill.setOnClickListener { selectTab(tab.id, animate = true, notify = true) }

            row.addView(pill)
            holders.add(TabHolder(tab, pill, icon, label))
        }
    }

    fun selectTab(tabId: Int, animate: Boolean = true, notify: Boolean = false) {
        if (selectedId == tabId) return
        selectedId = tabId

        if (animate && isLaidOut) {
            val transition = AutoTransition().apply {
                duration = 260L
                interpolator = OvershootInterpolator(0.85f)
            }
            TransitionManager.beginDelayedTransition(row, transition)
        }

        val activeBg = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorSecondaryContainer,
            0xFFD3E3FD.toInt()
        )
        val activeFg = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSecondaryContainer,
            0xFF041E49.toInt()
        )
        val inactiveFg = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            0xFF5C626E.toInt()
        )

        holders.forEach { h ->
            val isSelected = h.tab.id == tabId
            h.label.visibility = if (isSelected) View.VISIBLE else View.GONE
            h.label.setTextColor(activeFg)
            h.icon.imageTintList = ColorStateList.valueOf(if (isSelected) activeFg else inactiveFg)
            if (isSelected) {
                h.container.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(24).toFloat()
                    setColor(activeBg)
                }
                h.container.setPadding(dp(18), 0, dp(18), 0)
            } else {
                h.container.setBackgroundColor(Color.TRANSPARENT)
                h.container.setPadding(dp(14), 0, dp(14), 0)
            }
        }

        if (notify) {
            onSelectListener?.invoke(tabId)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}
