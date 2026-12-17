package com.N.toolkit.core

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors
import com.N.toolkit.R

data class ThemePaletteOption(
    val index: Int,
    val name: String,
    @ColorInt val seedColor: Int,
    val overlayRes: Int
)

/**
 * MD3 Expressive 主题、动态取色、深浅色、触感总开关与字体管理（对齐 CustomLand 7 色阶体系）
 */
object ThemeManager {
    private const val PREFS = "md3e_theme_prefs"
    private const val KEY_DYNAMIC_COLOR = "dynamic_color"
    private const val KEY_NIGHT_MODE = "night_mode"
    private const val KEY_PALETTE_INDEX = "palette_index"
    private const val KEY_HAPTIC_ENABLED = "haptic_enabled"

    const val NIGHT_FOLLOW_SYSTEM = 0
    const val NIGHT_LIGHT = 1
    const val NIGHT_DARK = 2

    val palettes: List<ThemePaletteOption> = listOf(
        ThemePaletteOption(0, "谷歌蓝", 0xFF4285F4.toInt(), R.style.ThemeOverlay_RootToolkit_Blue),
        ThemePaletteOption(1, "青碧", 0xFF00897B.toInt(), R.style.ThemeOverlay_RootToolkit_Teal),
        ThemePaletteOption(2, "靛紫", 0xFF6750A4.toInt(), R.style.ThemeOverlay_RootToolkit_Indigo),
        ThemePaletteOption(3, "珊瑚", 0xFFD85643.toInt(), R.style.ThemeOverlay_RootToolkit_Coral),
        ThemePaletteOption(4, "琥珀", 0xFFD9820B.toInt(), R.style.ThemeOverlay_RootToolkit_Amber),
        ThemePaletteOption(5, "森绿", 0xFF2E7D32.toInt(), R.style.ThemeOverlay_RootToolkit_Green),
        ThemePaletteOption(6, "玫红", 0xFFC2185B.toInt(), R.style.ThemeOverlay_RootToolkit_Rose)
    )

    @Volatile
    private var cachedRoundedTypeface: Typeface? = null
    @Volatile
    private var typefaceChecked = false
    @Volatile
    private var cachedHapticEnabled: Boolean? = null

    fun isHapticEnabled(context: Context): Boolean {
        cachedHapticEnabled?.let { return it }
        val enabled = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_HAPTIC_ENABLED, true)
        cachedHapticEnabled = enabled
        return enabled
    }

    fun setHapticEnabled(context: Context, enabled: Boolean) {
        cachedHapticEnabled = enabled
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HAPTIC_ENABLED, enabled)
            .apply()
    }

    fun isDynamicColorAvailable(): Boolean = DynamicColors.isDynamicColorAvailable()

    fun isDynamicColorEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DYNAMIC_COLOR, true)

    fun setDynamicColorEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DYNAMIC_COLOR, enabled)
            .commit()
    }

    fun getNightModeSetting(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_NIGHT_MODE, NIGHT_FOLLOW_SYSTEM)

    fun isNightModeActive(context: Context): Boolean {
        return when (getNightModeSetting(context)) {
            NIGHT_LIGHT -> false
            NIGHT_DARK -> true
            else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
    }

    fun setNightModeSetting(context: Context, mode: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_NIGHT_MODE, mode)
            .commit()
        applyNightMode(context, mode)
    }

    fun getPaletteIndex(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_PALETTE_INDEX, 0)
            .coerceIn(0, palettes.lastIndex)

    fun setPaletteIndex(context: Context, index: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PALETTE_INDEX, index.coerceIn(0, palettes.lastIndex))
            .commit()
    }

    fun applyNightMode(mode: Int) = applyNightMode(null, mode)

    fun applyNightMode(context: Context?, mode: Int) {
        val delegateMode = when (mode) {
            NIGHT_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            NIGHT_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(delegateMode)
        if (context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val umm = context.applicationContext.getSystemService(UiModeManager::class.java)
            val platformMode = when (mode) {
                NIGHT_LIGHT -> UiModeManager.MODE_NIGHT_NO
                NIGHT_DARK -> UiModeManager.MODE_NIGHT_YES
                else -> UiModeManager.MODE_NIGHT_AUTO
            }
            runCatching { umm?.setApplicationNightMode(platformMode) }
        }
    }

    /** 在 Activity super.onCreate 之前调用 */
    fun applyToActivity(activity: Activity) {
        applyNightMode(activity, getNightModeSetting(activity))
        val useDynamic = isDynamicColorEnabled(activity) && isDynamicColorAvailable()
        if (useDynamic) {
            DynamicColors.applyToActivityIfAvailable(activity)
        } else {
            val palette = palettes[getPaletteIndex(activity)]
            activity.theme.applyStyle(palette.overlayRes, true)
        }
    }

    @ColorInt
    fun resolveColor(context: Context, @AttrRes attrRes: Int, @ColorInt fallback: Int = 0): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attrRes, tv, true)) {
            if (tv.resourceId != 0) context.getColor(tv.resourceId) else tv.data
        } else {
            fallback
        }
    }

    /** 尝试加载系统 Google Sans Flex（ROND=100），旧版本自动回退系统无衬线字体 */
    fun getExpressiveTypeface(): Typeface? {
        if (typefaceChecked) return cachedRoundedTypeface
        typefaceChecked = true
        if (Build.VERSION.SDK_INT >= 35) {
            val families = listOf("google-sans-flex", "google-sans-text", "google-sans")
            for (name in families) {
                val tf = runCatching { Typeface.create(name, Typeface.NORMAL) }.getOrNull()
                if (tf != null && tf != Typeface.DEFAULT) {
                    cachedRoundedTypeface = tf
                    break
                }
            }
        }
        return cachedRoundedTypeface
    }

    /** 对单个 TextView 应用圆角可变轴与等宽数字 */
    fun styleTextView(tv: TextView, tabularNumbers: Boolean = false) {
        val tf = getExpressiveTypeface()
        if (tf != null) {
            val style = tv.typeface?.style ?: Typeface.NORMAL
            tv.typeface = Typeface.create(tf, style)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { tv.fontVariationSettings = "'ROND' 100" }
        }
        if (tabularNumbers) {
            tv.fontFeatureSettings = "tnum"
        }
    }

    /** 轻量遍历视图树应用 Google Sans Flex（避免重复递归开销） */
    fun applyExpressiveTypography(root: View?) {
        if (root == null) return
        if (root is TextView) {
            styleTextView(root, tabularNumbers = root.fontFeatureSettings == "tnum")
        } else if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                applyExpressiveTypography(root.getChildAt(i))
            }
        }
    }
}
