package com.fahadali.oneos.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.fahadali.oneos.R

/**
 * The whole setup's progress as a ring round the percent (0.5.58): a soft track and a blue-to-purple arc that
 * glides to each new value instead of jumping, with a rounded head. The percent text sits on top of it in the
 * layout; this view only draws the ring.
 */
class OverallRingView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val stroke = 9f * density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; color = context.getColor(R.color.oneos_ring_track)
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
    }
    private val oval = RectF()
    private val start = context.getColor(R.color.oneos_primary_text)
    private val end = context.getColor(R.color.oneos_purple_text)
    private var shown = 0f
    private var animator: ValueAnimator? = null

    /** Moves the arc to [fraction] (0..1), animated unless [animate] is false. */
    fun setFraction(fraction: Float, animate: Boolean = true) {
        val target = fraction.coerceIn(0f, 1f)
        animator?.cancel()
        if (!animate || !isLaidOut) { shown = target; invalidate(); return }
        animator = ValueAnimator.ofFloat(shown, target).apply {
            duration = 650L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val inset = stroke / 2f + density
        val side = minOf(w, h).toFloat()
        val left = (w - side) / 2f
        val top = (h - side) / 2f
        oval.set(left + inset, top + inset, left + side - inset, top + side - inset)
        // The gradient runs clockwise from the top, where the arc starts.
        arc.shader = SweepGradient(oval.centerX(), oval.centerY(), intArrayOf(start, end, start), floatArrayOf(0f, 0.85f, 1f)).apply {
            setLocalMatrix(Matrix().apply { setRotate(-90f, oval.centerX(), oval.centerY()) })
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawArc(oval, 0f, 360f, false, track)
        if (shown > 0f) canvas.drawArc(oval, -90f, (shown * 360f).coerceAtLeast(1f), false, arc)
    }
}
