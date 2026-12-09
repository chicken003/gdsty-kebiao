package com.example.timetable

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import kotlin.math.cos
import kotlin.math.exp

/**
 * 2.0 的统一动效引擎。
 *
 * 三条原则：
 * 1. 只动「位置 + 透明度」，不动字号 / 布局。View 变换由渲染线程合成，不会触发重新测量，
 *    也不会让中文小字变糊——这是低端机上还能保持顺滑的关键。
 * 2. 所有时长 90–340ms。进场减速、离场加速，没有回弹过头的花活。
 * 3. 跟随系统「动画时长缩放」：无障碍里关掉动画、或开发者选项把倍率调成 0 时，
 *    全部动效退化为瞬时，只保留最终状态。
 *
 * 不引入任何第三方动画库：省体积，也避免 Rebound 那种「弹两下」的廉价感。
 */
object Motion {

    /** 强调进场：起步快、收尾极缓，Material 的 emphasized-decelerate 曲线 */
    val ENTER: Interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

    /** 离场：起步缓、收尾快，和进场反向 */
    val EXIT: Interpolator = PathInterpolator(0.4f, 0f, 1f, 1f)

    /** 通用标准曲线 */
    val STANDARD: Interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    /** 柔性弹簧：只过冲约 7%，用来替代 OvershootInterpolator 那种弹过头的手感 */
    val SPRING: Interpolator = SoftSpring()

    private class SoftSpring(
        private val freq: Float = 7.5f,
        private val damp: Float = 7f
    ) : Interpolator {
        override fun getInterpolation(t: Float): Float {
            if (t >= 1f) return 1f
            if (t <= 0f) return 0f
            return 1f - exp(-damp * t) * cos(freq * t)
        }
    }

    // ---- 系统动画倍率：缓存 3 秒，避免每次调用都走 Settings 的 Binder ----

    private var scaleReadAt = 0L
    private var scaleValue = 1f

    private fun uiScale(ctx: Context): Float {
        val now = SystemClock.uptimeMillis()
        if (scaleReadAt != 0L && now - scaleReadAt < 3000) return scaleValue
        scaleValue = runCatching {
            Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        scaleReadAt = now
        return scaleValue
    }

    /** 系统是否允许播放动画 */
    fun allowed(ctx: Context): Boolean = uiScale(ctx) > 0.01f

    /** 把设计时长换算成系统倍率下的真实时长 */
    fun ms(ctx: Context, base: Long): Long =
        (base * uiScale(ctx)).toLong().coerceIn(1L, 3000L)

    private fun dp(v: View, value: Float): Float = value * v.resources.displayMetrics.density

    // ---- 基础动作 ----

    /** 单元素浮现：透明度 0→1，同时从下方 dy 处归位 */
    fun reveal(v: View, dy: Float = 10f, dur: Long = 210, delay: Long = 0) {
        v.animate().cancel()
        if (!allowed(v.context)) {
            v.alpha = 1f
            v.translationY = 0f
            v.translationX = 0f
            return
        }
        v.alpha = 0f
        v.translationY = dp(v, dy)
        v.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(ms(v.context, delay))
            .setDuration(ms(v.context, dur))
            .setInterpolator(ENTER)
            .start()
    }

    /** 一组元素依次浮现。step 是相邻两个的间隔，maxDelay 兜住总延迟不让后面的等太久 */
    fun stagger(
        views: List<View>,
        step: Long = 26,
        dy: Float = 9f,
        dur: Long = 210,
        maxDelay: Long = 220
    ) {
        if (views.isEmpty()) return
        if (!allowed(views[0].context)) {
            views.forEach {
                it.animate().cancel()
                it.alpha = 1f
                it.translationY = 0f
                it.translationX = 0f
            }
            return
        }
        views.forEachIndexed { i, v ->
            reveal(v, dy = dy, dur = dur, delay = (i * step).coerceAtMost(maxDelay))
        }
    }

    /** 整页进入（冷启动第一次切到某个页签）：位移更大、时间更长，像是页面被托上来 */
    fun pageIn(v: View, dy: Float = 18f) {
        v.animate().cancel()
        if (!allowed(v.context)) {
            v.alpha = 1f
            v.translationY = 0f
            v.translationX = 0f
            return
        }
        v.alpha = 0f
        v.translationY = dp(v, dy)
        v.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(ms(v.context, 360))
            .setInterpolator(ENTER)
            .start()
    }

    /** 页签之间横移切换：新页从移动方向的一侧轻推入位 */
    fun slideIn(v: View, dx: Float, dur: Long = 230) {
        v.animate().cancel()
        if (!allowed(v.context)) {
            v.alpha = 1f
            v.translationX = 0f
            v.translationY = 0f
            return
        }
        v.alpha = 0f
        v.translationX = dp(v, dx)
        v.translationY = dp(v, 5f)
        v.animate()
            .alpha(1f)
            .translationX(0f)
            .translationY(0f)
            .setDuration(ms(v.context, dur))
            .setInterpolator(ENTER)
            .start()
    }

    /** 页签之间的退场：反向轻推出去，由调用方在 endAction 里真正隐藏 */
    fun slideOut(v: View, dx: Float, dur: Long = 170, onEnd: () -> Unit) {
        v.animate().cancel()
        if (!allowed(v.context)) {
            onEnd()
            return
        }
        v.animate()
            .alpha(0f)
            .translationX(dp(v, dx))
            .setDuration(ms(v.context, dur))
            .setInterpolator(EXIT)
            .withEndAction(onEnd)
            .start()
    }

    /** 从略小的尺寸弹回原大小：用于「被选中」的反馈，过冲由 SPRING 提供 */
    fun pop(v: View, from: Float = 0.93f, dur: Long = 300) {
        v.animate().cancel()
        if (!allowed(v.context)) {
            v.scaleX = 1f
            v.scaleY = 1f
            v.alpha = 1f
            return
        }
        v.scaleX = from
        v.scaleY = from
        v.alpha = 0.72f
        v.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(ms(v.context, dur))
            .setInterpolator(SPRING)
            .start()
    }

    /** 轻微点亮一次：数值更新时用，比整块重绘更不容易被察觉成「闪」 */
    fun pulse(v: View, low: Float = 0.45f, dur: Long = 240) {
        v.animate().cancel()
        if (!allowed(v.context)) {
            v.alpha = 1f
            return
        }
        v.alpha = low
        v.animate().alpha(1f).setDuration(ms(v.context, dur)).setInterpolator(ENTER).start()
    }

    // ---- 按压反馈 ----

    /**
     * 按住时整块轻微缩小、松手弹回。
     * 监听器返回 false，不抢事件，原来的 click 照常生效。
     */
    fun pressable(v: View, scale: Float = 0.972f) {
        if (!allowed(v.context)) return
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.animate().cancel()
                    view.animate()
                        .scaleX(scale).scaleY(scale)
                        .setDuration(ms(view.context, 90))
                        .setInterpolator(STANDARD)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.animate().cancel()
                    view.animate()
                        .scaleX(1f).scaleY(1f)
                        .setDuration(ms(view.context, 260))
                        .setInterpolator(SPRING)
                        .start()
                }
            }
            false
        }
    }

    /** 文字按钮的按压：只压暗，不缩放，避免中文小字在缩放时变虚 */
    fun pressDim(v: View, low: Float = 0.62f) {
        if (!allowed(v.context)) return
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.animate().cancel()
                    view.animate().alpha(low)
                        .setDuration(ms(view.context, 80))
                        .setInterpolator(STANDARD)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.animate().cancel()
                    view.animate().alpha(1f)
                        .setDuration(ms(view.context, 200))
                        .setInterpolator(ENTER)
                        .start()
                }
            }
            false
        }
    }
}
