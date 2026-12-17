package com.N.toolbox.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import com.N.toolbox.core.ThemeManager
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 轻量级 MD3 Expressive 弹性物理动效与统一触感工具（零第三方依赖）
 */
object SpringMotion {
    val EMPHASIZED_DECELERATE = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
    val EMPHASIZED_ACCELERATE = PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f)
    val SPRING_OVERSHOOT = OvershootInterpolator(1.35f)

    /** CustomLand 主交互弹簧：spring(dampingRatio = 0.62f, stiffness = 380f) */
    const val EXPRESSIVE_SPRING_DURATION_MS = 420L
    val EXPRESSIVE_SPRING: Interpolator = DampedSpringInterpolator(
        dampingRatio = 0.62f,
        stiffness = 380f,
        durationSeconds = EXPRESSIVE_SPRING_DURATION_MS / 1000f
    )

    /** CustomLand 收起/退出弹簧：spring(dampingRatio = 0.75f, stiffness = 420f) */
    const val EXIT_SPRING_DURATION_MS = 340L
    val EXIT_SPRING: Interpolator = DampedSpringInterpolator(
        dampingRatio = 0.75f,
        stiffness = 420f,
        durationSeconds = EXIT_SPRING_DURATION_MS / 1000f
    )

    /** 颜色状态切换默认时长 */
    const val COLOR_TRANSITION_DURATION_MS = 220L

    private val argbEvaluator = ArgbEvaluator()

    /** 统一触感反馈收口（遵循全局设置中的触感反馈总开关） */
    fun haptic(view: View?, feedbackConstant: Int = HapticFeedbackConstants.CLOCK_TICK) {
        if (view == null) return
        if (!ThemeManager.isHapticEnabled(view.context)) return
        view.performHapticFeedback(feedbackConstant)
    }

    /**
     * 精确解析解阻尼谐振子插值器（用于 1:1 还原 Compose spring(dampingRatio, stiffness) 物理曲线）
     */
    class DampedSpringInterpolator(
        private val dampingRatio: Float,
        private val stiffness: Float,
        private val durationSeconds: Float
    ) : Interpolator {
        private val omega0 = sqrt(stiffness.toDouble())
        private val zeta = dampingRatio.toDouble().coerceIn(0.05, 0.999)
        private val omegaD = omega0 * sqrt(1.0 - zeta * zeta)
        private val sinFactor = zeta / sqrt(1.0 - zeta * zeta)
        private val endValue = rawAt(durationSeconds.toDouble())

        private fun rawAt(t: Double): Double {
            val decay = exp(-zeta * omega0 * t)
            return 1.0 - decay * (cos(omegaD * t) + sinFactor * sin(omegaD * t))
        }

        override fun getInterpolation(input: Float): Float {
            if (input <= 0f) return 0f
            if (input >= 1f) return 1f
            val t = input.toDouble() * durationSeconds.toDouble()
            return (rawAt(t) / endValue).toFloat()
        }
    }

    /** 平滑颜色过渡（带 ArgbEvaluator） */
    fun animateColor(
        fromColor: Int,
        toColor: Int,
        durationMs: Long = COLOR_TRANSITION_DURATION_MS,
        onUpdate: (Int) -> Unit
    ): ValueAnimator {
        return ValueAnimator.ofObject(argbEvaluator, fromColor, toColor).apply {
            duration = durationMs
            interpolator = EMPHASIZED_DECELERATE
            addUpdateListener { anim ->
                onUpdate(anim.animatedValue as Int)
            }
            start()
        }
    }

    /**
     * Pixel Android 17 快速设置磁贴风格按压挤压动效：
     * 按下轻微非对称挤压（X/Y 弹性张力），松手沿 DampedSpringInterpolator 回弹。
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachPressSquish(
        view: View,
        pressedScaleX: Float = 0.96f,
        pressedScaleY: Float = 0.935f
    ) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(pressedScaleX)
                        .scaleY(pressedScaleY)
                        .setDuration(105L)
                        .setInterpolator(EMPHASIZED_DECELERATE)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(EXPRESSIVE_SPRING_DURATION_MS)
                        .setInterpolator(EXPRESSIVE_SPRING)
                        .start()
                }
            }
            false
        }
    }

    /** 兼容既有调用：为按钮或卡片附加按压回弹动效 */
    fun attachPressBounce(view: View, pressedScale: Float = 0.96f) {
        attachPressSquish(view, pressedScaleX = pressedScale, pressedScaleY = (pressedScale - 0.015f).coerceAtLeast(0.88f))
    }

    /** 切换面板内容时的轻盈淡入+微位移上浮 */
    fun revealSection(view: View) {
        view.animate().cancel()
        view.alpha = 0f
        view.translationY = 16f
        view.visibility = View.VISIBLE
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(240L)
            .setInterpolator(EMPHASIZED_DECELERATE)
            .start()
    }
}
