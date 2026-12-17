package com.N.toolkit.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.view.WindowCompat
import com.N.toolkit.R
import com.N.toolkit.core.ThemeManager
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * 全站统一 MD3E 28dp 顶部圆角底部弹层工具（操作菜单 / 单选列表 / 信息列表）
 */
object Md3BottomSheet {

    data class ActionItem(
        val label: String,
        @DrawableRes val iconRes: Int? = null,
        val isDanger: Boolean = false,
        val onClick: () -> Unit
    )

    fun showActionSheet(
        context: Context,
        title: String,
        subtitle: String? = null,
        headerDrawable: Drawable? = null,
        @DrawableRes headerIconRes: Int? = null,
        actions: List<ActionItem>
    ) {
        val dialog = createThemedSheet(context)
        val dp = { v: Int -> (v * context.resources.displayMetrics.density).toInt() }

        val surfaceBg = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorSurfaceContainerLow)
        val onSurface = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVar = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primaryContainer = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorPrimaryContainer)
        val onPrimaryContainer = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val itemSurface = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorSurfaceContainer)

        val isNight = ThemeManager.isNightModeActive(context)
        val softErrorBg = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorErrorContainer,
            if (isNight) 0xFF3B2324.toInt() else 0xFFFBE9E8.toInt()
        )
        val softErrorFg = ThemeManager.resolveColor(
            context,
            com.google.android.material.R.attr.colorOnErrorContainer,
            if (isNight) 0xFFF2B8B5.toInt() else 0xFF8C2B27.toInt()
        )
        val softErrorIconBg = (softErrorFg and 0x00FFFFFF) or 0x24000000

        val root = createSheetContainer(context, surfaceBg, onSurfaceVar, dp)

        // Header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), dp(14))
        }
        if (headerDrawable != null) {
            val iv = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                setImageDrawable(headerDrawable)
            }
            header.addView(iv)
        } else if (headerIconRes != null) {
            val iconCircle = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(primaryContainer)
                }
            }
            val iv = ImageView(context).apply {
                setImageResource(headerIconRes)
                imageTintList = ColorStateList.valueOf(onPrimaryContainer)
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            }
            iconCircle.addView(iv)
            header.addView(iconCircle)
        }

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (headerDrawable != null || headerIconRes != null) marginStart = dp(14)
            }
        }
        titleCol.addView(TextView(context).apply {
            text = title
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            paint.isFakeBoldText = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            ThemeManager.styleTextView(this, tabularNumbers = true)
        })
        if (!subtitle.isNullOrBlank()) {
            titleCol.addView(TextView(context).apply {
                text = subtitle
                setTextColor(onSurfaceVar)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                ThemeManager.styleTextView(this, tabularNumbers = true)
            })
        }
        header.addView(titleCol)
        root.addView(header)

        actions.forEachIndexed { idx, act ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(dp(14), dp(11), dp(14), dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) topMargin = dp(8)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(if (act.isDanger) softErrorBg else itemSurface)
                }
            }
            if (act.iconRes != null) {
                val iconCircle = FrameLayout(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (act.isDanger) softErrorIconBg else primaryContainer)
                    }
                }
                val iv = ImageView(context).apply {
                    setImageResource(act.iconRes)
                    imageTintList = ColorStateList.valueOf(if (act.isDanger) softErrorFg else onPrimaryContainer)
                    layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
                }
                iconCircle.addView(iv)
                row.addView(iconCircle)
            }

            val tv = TextView(context).apply {
                text = act.label
                setTextColor(if (act.isDanger) softErrorFg else onSurface)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (act.iconRes != null) marginStart = dp(12)
                }
                ThemeManager.styleTextView(this)
            }
            row.addView(tv)
            SpringMotion.attachPressSquish(row, 0.97f, 0.95f)
            row.setOnClickListener { v ->
                SpringMotion.haptic(v)
                dialog.dismiss()
                act.onClick()
            }
            root.addView(row)
        }

        presentSheet(dialog, root)
    }

    fun showOptionPicker(
        context: Context,
        title: String,
        options: List<String>,
        selectedValue: String? = null,
        onSelected: (Int, String) -> Unit
    ) {
        val dialog = createThemedSheet(context)
        val dp = { v: Int -> (v * context.resources.displayMetrics.density).toInt() }

        val surfaceBg = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorSurfaceContainerLow)
        val onSurface = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVar = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primaryContainer = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorPrimaryContainer)
        val onPrimaryContainer = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val itemSurface = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorSurfaceContainer)

        val root = createSheetContainer(context, surfaceBg, onSurfaceVar, dp)
        root.addView(TextView(context).apply {
            text = title
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            paint.isFakeBoldText = true
            setPadding(dp(4), 0, dp(4), dp(12))
            ThemeManager.styleTextView(this)
        })

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val listCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }

        val lastIdx = options.lastIndex
        options.forEachIndexed { idx, opt ->
            val isSelected = selectedValue != null && opt == selectedValue
            val topR = if (idx == 0) dp(20).toFloat() else dp(6).toFloat()
            val botR = if (idx == lastIdx) dp(20).toFloat() else dp(6).toFloat()
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                minimumHeight = dp(52)
                setPadding(dp(18), dp(14), dp(18), dp(14))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) topMargin = dp(3)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadii = floatArrayOf(topR, topR, topR, topR, botR, botR, botR, botR)
                    setColor(if (isSelected) primaryContainer else itemSurface)
                }
            }
            val tv = TextView(context).apply {
                text = opt
                setTextColor(if (isSelected) onPrimaryContainer else onSurface)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                paint.isFakeBoldText = isSelected
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                ThemeManager.styleTextView(this, tabularNumbers = true)
            }
            row.addView(tv)
            if (isSelected) {
                row.addView(TextView(context).apply {
                    text = "✓"
                    setTextColor(onPrimaryContainer)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    paint.isFakeBoldText = true
                    setPadding(dp(10), 0, 0, 0)
                })
            }
            SpringMotion.attachPressSquish(row, 0.97f, 0.95f)
            row.setOnClickListener { v ->
                SpringMotion.haptic(v)
                dialog.dismiss()
                onSelected(idx, opt)
            }
            listCol.addView(row)
        }
        scroll.addView(listCol)
        root.addView(scroll)
        presentSheet(dialog, root)
    }

    fun showInfoListSheet(
        context: Context,
        title: String,
        subtitle: String? = null,
        items: List<Pair<String, String>>
    ) {
        val dialog = createThemedSheet(context)
        val dp = { v: Int -> (v * context.resources.displayMetrics.density).toInt() }

        val surfaceBg = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorSurfaceContainerLow)
        val onSurface = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVar = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val itemSurface = ThemeManager.resolveColor(context, com.google.android.material.R.attr.colorSurfaceContainer)

        val root = createSheetContainer(context, surfaceBg, onSurfaceVar, dp)
        root.addView(TextView(context).apply {
            text = title
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            paint.isFakeBoldText = true
            setPadding(dp(4), 0, dp(4), dp(4))
            ThemeManager.styleTextView(this)
        })
        if (!subtitle.isNullOrBlank()) {
            root.addView(TextView(context).apply {
                text = subtitle
                setTextColor(onSurfaceVar)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(dp(4), 0, dp(4), dp(12))
                ThemeManager.styleTextView(this)
            })
        }

        val listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        items.forEachIndexed { idx, (k, v) ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(11), dp(14), dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (idx > 0) topMargin = dp(8) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(itemSurface)
                }
            }
            card.addView(TextView(context).apply {
                text = k
                setTextColor(onSurface)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                paint.isFakeBoldText = true
                ThemeManager.styleTextView(this)
            })
            if (v.isNotBlank()) {
                card.addView(TextView(context).apply {
                    text = v
                    setTextColor(onSurfaceVar)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    ThemeManager.styleTextView(this)
                })
            }
            listCol.addView(card)
        }
        root.addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(listCol)
        })
        presentSheet(dialog, root)
    }

    private fun createThemedSheet(context: Context): BottomSheetDialog {
        return BottomSheetDialog(context, R.style.ThemeOverlay_RootToolkit_BottomSheetDialog).apply {
            window?.let { win ->
                val isLight = !ThemeManager.isNightModeActive(context)
                WindowCompat.getInsetsController(win, win.decorView).isAppearanceLightNavigationBars = isLight
            }
        }
    }

    private fun createSheetContainer(
        context: Context,
        surfaceBg: Int,
        onSurfaceVar: Int,
        dp: (Int) -> Int
    ): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(24))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                val r = dp(28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(surfaceBg)
            }
        }
        val handle = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2).toFloat()
                setColor(onSurfaceVar)
                alpha = 90
            }
        }
        root.addView(handle)
        return root
    }

    private fun presentSheet(dialog: BottomSheetDialog, root: View) {
        dialog.setContentView(root)
        dialog.setOnShowListener {
            // 去除 Material BottomSheet 默认的灰底/遮罩，避免下拉时弹窗外侧变成灰色
            (root.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0f)
            }
            dialog.behavior.skipCollapsed = true
        }
        dialog.show()
    }
}
