package com.N.toolkit.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.graphics.ColorUtils
import com.google.android.material.card.MaterialCardView
import com.N.toolkit.core.ThemeManager

/**
 * 1:1 迁移自 CustomLand FloatingPillNavBar (M3 Expressive):
 * - 外层胶囊：CircleShape, surfaceContainerHigh, 无描边, 8dp 柔和阴影 (6% ambient / 12% spot)
 * - 内层容器：padding(horizontal = 8dp, vertical = 6dp), 项间距 6dp
 * - 单项尺寸：minHeight = 48dp, CircleShape, 选中水平 padding 18dp / 未选中 16dp, 垂直 10dp
 * - 图标动效：22dp, 选中 scale 1.0 -> 1.06 (spring damping=0.62, stiffness=380)
 * - 文字动效：8dp 间距 + 13sp SemiBold labelLarge, 水平弹性展开(0.62/380)+淡入 / 收缩(0.75/420)+淡出
 * - 颜色动效：背景 Transparent <-> secondaryContainer, 前景 onSurfaceVariant <-> onSecondaryContainer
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
        val bgDrawable: GradientDrawable,
        val icon: ImageView,
        val labelClip: FrameLayout,
        val label: TextView,
        val fullLabelClipWidth: Int,
        var currentBgColor: Int = Color.TRANSPARENT,
        var currentFgColor: Int = Color.GRAY,
        var isSelectedState: Boolean = false,
        var expandAnimator: ValueAnimator? = null,
        var colorAnimator: ValueAnimator? = null
    )

    private val holders = mutableListOf<TabHolder>()
    private var selectedId: Int = -1
    private var onSelectListener: ((Int) -> Unit)? = null
    private val argbEvaluator = ArgbEvaluator()

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(6), dp(8), dp(6))
    }

    init {
        radius = dp(30).toFloat()
        strokeWidth = 0
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        cardElevation = dp(if (isDark) 8 else 12).toFloat()
        useCompatPadding = false
        preventCornerOverlap = false
        setCardBackgroundColor(
            ThemeManager.resolveColor(
                context,
                com.google.android.material.R.attr.colorSurfaceContainerHigh,
                0xFF2B313E.toInt()
            )
        )
        // 浅色模式增强 CircleShape 柔和投影（ambient 14% / spot 24%），深色模式柔和深度，零矩形灰斑
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            outlineAmbientShadowColor = if (isDark) 0x1A000000 else 0x24000000
            outlineSpotShadowColor = if (isDark) 0x33000000 else 0x3D000000
        }
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h > 0) {
            val circleRadius = h / 2f
            if (radius != circleRadius) {
                radius = circleRadius
            }
        }
    }

    fun setTabs(tabs: List<NavTab>, onSelect: (Int) -> Unit) {
        onSelectListener = onSelect
        holders.forEach {
            it.expandAnimator?.cancel()
            it.colorAnimator?.cancel()
        }
        row.removeAllViews()
        holders.clear()

        val inactiveFg = resolveInactiveFg()
        val rippleColor = ColorUtils.setAlphaComponent(
            ThemeManager.resolveColor(
                context,
                com.google.android.material.R.attr.colorOnSecondaryContainer,
                0xFFD8E3FA.toInt()
            ),
            36
        )

        val itemHeight = dp(48)
        val pillCorner = itemHeight / 2f
        val iconSize = dp(22)
        val labelSpacer = dp(8)

        tabs.forEachIndexed { idx, tab ->
            val bgDrawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = pillCorner
                setColor(Color.TRANSPARENT)
            }
            val maskDrawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = pillCorner
                setColor(Color.WHITE)
            }
            val rippleBg = RippleDrawable(
                ColorStateList.valueOf(rippleColor),
                bgDrawable,
                maskDrawable
            )

            val itemBox = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                background = rippleBg
                minimumHeight = itemHeight
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    itemHeight
                ).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setPadding(dp(16), dp(10), dp(16), dp(10))
            }

            val icon = ImageView(context).apply {
                setImageResource(tab.iconRes)
                imageTintList = ColorStateList.valueOf(inactiveFg)
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }

            val label = TextView(context).apply {
                text = tab.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                letterSpacing = 0.0115f
                paint.isFakeBoldText = true
                maxLines = 1
                isSingleLine = true
                setTextColor(inactiveFg)
                ThemeManager.styleTextView(this)
            }

            // 预测量标签自然宽度，支持 1:1 水平弹簧展开/收缩而不换行
            label.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            val fullClipWidth = labelSpacer + label.measuredWidth

            val labelClip = FrameLayout(context).apply {
                clipChildren = true
                clipToPadding = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT)
                visibility = View.GONE
            }
            labelClip.addView(
                label,
                FrameLayout.LayoutParams(
                    label.measuredWidth,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_VERTICAL or Gravity.START
                ).apply {
                    marginStart = labelSpacer
                }
            )

            itemBox.addView(icon)
            itemBox.addView(labelClip)
            SpringMotion.attachPressBounce(itemBox, 0.94f)
            itemBox.setOnClickListener { SpringMotion.haptic(it); selectTab(tab.id, animate = true, notify = true) }

            row.addView(itemBox)
            holders.add(
                TabHolder(
                    tab = tab,
                    container = itemBox,
                    bgDrawable = bgDrawable,
                    icon = icon,
                    labelClip = labelClip,
                    label = label,
                    fullLabelClipWidth = fullClipWidth,
                    currentBgColor = Color.TRANSPARENT,
                    currentFgColor = inactiveFg
                )
            )
        }
    }

    fun selectTab(tabId: Int, animate: Boolean = true, notify: Boolean = false) {
        if (selectedId == tabId) return
        selectedId = tabId

        val activeBg = resolveActiveBg()
        val activeFg = resolveActiveFg()
        val inactiveFg = resolveInactiveFg()
        val shouldAnimate = animate && isLaidOut

        holders.forEach { h ->
            val isSelected = h.tab.id == tabId
            val targetBg = if (isSelected) activeBg else Color.TRANSPARENT
            val targetFg = if (isSelected) activeFg else inactiveFg
            val targetHPad = if (isSelected) dp(18) else dp(16)
            val targetWidth = if (isSelected) h.fullLabelClipWidth else 0
            val targetAlpha = if (isSelected) 1f else 0f
            val targetIconScale = if (isSelected) 1.06f else 1.0f

            h.expandAnimator?.cancel()
            h.colorAnimator?.cancel()
            h.icon.animate().cancel()

            if (!shouldAnimate) {
                h.isSelectedState = isSelected
                h.currentBgColor = targetBg
                h.currentFgColor = targetFg
                h.bgDrawable.setColor(targetBg)
                h.icon.imageTintList = ColorStateList.valueOf(targetFg)
                h.label.setTextColor(targetFg)
                h.icon.scaleX = targetIconScale
                h.icon.scaleY = targetIconScale
                h.container.setPadding(targetHPad, dp(10), targetHPad, dp(10))
                h.labelClip.layoutParams = (h.labelClip.layoutParams as LinearLayout.LayoutParams).apply {
                    width = targetWidth
                }
                h.labelClip.alpha = targetAlpha
                h.labelClip.visibility = if (isSelected) View.VISIBLE else View.GONE
            } else {
                val stateChanged = h.isSelectedState != isSelected
                h.isSelectedState = isSelected

                // 1. 图标弹簧缩放：1.0f <-> 1.06f (spring 0.62 / 380)
                h.icon.animate()
                    .scaleX(targetIconScale)
                    .scaleY(targetIconScale)
                    .setDuration(SpringMotion.EXPRESSIVE_SPRING_DURATION_MS)
                    .setInterpolator(SpringMotion.EXPRESSIVE_SPRING)
                    .start()

                // 2. 背景与前景平滑着色过渡 (animateColorAsState)
                val startBg = h.currentBgColor
                val startFg = h.currentFgColor
                if (startBg != targetBg || startFg != targetFg) {
                    h.colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = SpringMotion.COLOR_TRANSITION_DURATION_MS
                        interpolator = SpringMotion.EMPHASIZED_DECELERATE
                        addUpdateListener { anim ->
                            val f = anim.animatedValue as Float
                            val bg = argbEvaluator.evaluate(f, startBg, targetBg) as Int
                            val fg = argbEvaluator.evaluate(f, startFg, targetFg) as Int
                            h.currentBgColor = bg
                            h.currentFgColor = fg
                            h.bgDrawable.setColor(bg)
                            h.icon.imageTintList = ColorStateList.valueOf(fg)
                            h.label.setTextColor(fg)
                        }
                        start()
                    }
                }

                // 3. 标签水平弹性展开/收缩 + 水平内边距平滑过渡 (0.62/380 enter, 0.75/420 exit)
                if (stateChanged) {
                    val startWidth = if (h.labelClip.visibility == View.VISIBLE) h.labelClip.layoutParams.width else 0
                    val startAlpha = if (h.labelClip.visibility == View.VISIBLE) h.labelClip.alpha else 0f
                    val startPad = h.container.paddingLeft
                    if (isSelected) {
                        h.labelClip.visibility = View.VISIBLE
                    }
                    h.expandAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = if (isSelected) {
                            SpringMotion.EXPRESSIVE_SPRING_DURATION_MS
                        } else {
                            SpringMotion.EXIT_SPRING_DURATION_MS
                        }
                        interpolator = if (isSelected) {
                            SpringMotion.EXPRESSIVE_SPRING
                        } else {
                            SpringMotion.EXIT_SPRING
                        }
                        addUpdateListener { anim ->
                            val f = anim.animatedValue as Float
                            val newW = (startWidth + (targetWidth - startWidth) * f).toInt().coerceAtLeast(0)
                            val newPad = (startPad + (targetHPad - startPad) * f).toInt()
                            h.container.setPadding(newPad, dp(10), newPad, dp(10))
                            val lp = h.labelClip.layoutParams as LinearLayout.LayoutParams
                            if (lp.width != newW) {
                                lp.width = newW
                                h.labelClip.layoutParams = lp
                            }
                            h.labelClip.alpha = (startAlpha + (targetAlpha - startAlpha) * f).coerceIn(0f, 1f)
                        }
                        addListener(object : android.animation.AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: android.animation.Animator) {
                                if (!h.isSelectedState) {
                                    h.labelClip.visibility = View.GONE
                                }
                            }
                        })
                        start()
                    }
                }
            }
        }

        if (notify) {
            onSelectListener?.invoke(tabId)
        }
    }

    private fun resolveActiveBg(): Int = ThemeManager.resolveColor(
        context,
        com.google.android.material.R.attr.colorSecondaryContainer,
        0xFF394761.toInt()
    )

    private fun resolveActiveFg(): Int = ThemeManager.resolveColor(
        context,
        com.google.android.material.R.attr.colorOnSecondaryContainer,
        0xFFD8E3FA.toInt()
    )

    private fun resolveInactiveFg(): Int = ThemeManager.resolveColor(
        context,
        com.google.android.material.R.attr.colorOnSurfaceVariant,
        0xFFC4C6D0.toInt()
    )

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}
