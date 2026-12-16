package com.N.toolbox.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator

/**
 * 轻量级 MD3 Expressive 弹性物理动效工具（零第三方依赖）
 */
object SpringMotion {
    val EMPHASIZED_DECELERATE = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
    val EMPHASIZED_ACCELERATE = PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f)
    val SPRING_OVERSHOOT = OvershootInterpolator(1.35f)

    /** 为卡片或按钮附加按压回弹缩放动效 */
    @SuppressLint("ClickableViewAccessibility")
    fun attachPressBounce(view: View, pressedScale: Float = 0.965f) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(110L)
                        .setInterpolator(EMPHASIZED_DECELERATE)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(240L)
                        .setInterpolator(SPRING_OVERSHOOT)
                        .start()
                }
            }
            false
        }
    }

    /** 切换面板内容时的轻盈淡入+微位移上浮 */
    fun revealSection(view: View) {
        view.animate().cancel()
        view.alpha = 0f
        view.translationY = 18f
        view.visibility = View.VISIBLE
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(220L)
            .setInterpolator(EMPHASIZED_DECELERATE)
            .start()
    }
}
