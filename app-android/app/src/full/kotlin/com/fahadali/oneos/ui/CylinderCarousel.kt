package com.fahadali.oneos.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The systems carousel as a turning cylinder (0.5.58): the selected card faces you, its neighbours turn away
 * round the drum, shrink with depth and darken, and the cards round the back are hidden. RecyclerView still
 * lays the cards out flat in a row and PagerSnapHelper still snaps on those flat positions; this only draws
 * each card where it sits on the drum (translation, scale and rotationY from its distance to the centre).
 */
internal object CylinderCarousel {
    /** Cards whose turn is past this are edge-on or facing away: hidden, and out of the way of touches. */
    private const val HIDE_AFTER = 86f
    /** How dark a card is when it is turned all the way to the side. */
    private const val MAX_SHADE = 0.62f
    /** Viewer distance from the front of the drum, in card widths: the lower, the stronger the perspective. */
    private const val VIEWER = 2.6f

    /** A LinearLayoutManager that keeps a viewport of cards laid out off each side, so the drum's sides are filled. */
    class LayoutManager(ctx: Context, private val laidOut: () -> Unit) :
        LinearLayoutManager(ctx, HORIZONTAL, false) {
        override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
            extraLayoutSpace[0] = width
            extraLayoutSpace[1] = width
        }

        override fun onLayoutCompleted(state: RecyclerView.State?) {
            super.onLayoutCompleted(state)
            laidOut()
        }
    }

    /** Degrees between two cards round the drum: a full ring for the catalog, but never flatter or steeper than this. */
    fun step(count: Int): Float = (360f / count.coerceAtLeast(1)).coerceIn(30f, 40f)

    /** The darkening layer of a card holder, with the card's own corner radius. */
    fun shade(box: FrameLayout, radiusPx: Float) {
        box.foreground = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(0xFF000000.toInt())
            alpha = 0
        }
    }

    /** Offset of a card's flat centre from the carousel's centre, in cards (signed: right is positive). */
    private fun offset(rv: RecyclerView, child: View): Float {
        val centre = rv.paddingLeft + (rv.width - rv.paddingLeft - rv.paddingRight) / 2f
        val params = child.layoutParams as RecyclerView.LayoutParams
        val pitch = (child.width + params.leftMargin + params.rightMargin).coerceAtLeast(1)
        return ((child.left + child.right) / 2f - centre) / pitch
    }

    /** Places every laid-out card on the drum. Call after every scroll and layout. */
    fun apply(rv: RecyclerView, stepDegrees: Float) {
        for (index in 0 until rv.childCount) {
            val child = rv.getChildAt(index)
            val w = child.width
            if (w == 0) continue
            val params = child.layoutParams as RecyclerView.LayoutParams
            val pitch = (w + params.leftMargin + params.rightMargin).toFloat()
            val d = offset(rv, child)
            val degrees = d * stepDegrees
            val turn = abs(degrees)
            val shade = child.foreground as? GradientDrawable
            if (turn >= HIDE_AFTER) {
                child.visibility = View.INVISIBLE
                continue
            }
            child.visibility = View.VISIBLE
            val theta = Math.toRadians(degrees.toDouble())
            val half = Math.toRadians(stepDegrees / 2.0)
            // Cards meet edge to edge round the drum: a chord of one step is one card pitch.
            val radius = pitch / (2.0 * sin(half))
            val viewer = VIEWER * w
            val depth = radius * (1.0 - cos(theta))
            val scale = (viewer / (viewer + depth)).toFloat()
            val x = (radius * sin(theta) * scale).toFloat()
            child.pivotX = w / 2f
            child.pivotY = child.height / 2f
            child.cameraDistance = viewer * 1.6f
            child.translationX = x - d * pitch
            child.scaleX = scale
            child.scaleY = scale
            child.rotationY = degrees
            val t = (turn / 90f).coerceIn(0f, 1f)
            shade?.alpha = (255 * MAX_SHADE * t * (2f - t)).toInt()
        }
        rv.invalidate()
    }

    /** Front card drawn last: children ordered from the farthest round the drum to the nearest. */
    fun drawOrder(rv: RecyclerView): RecyclerView.ChildDrawingOrderCallback =
        RecyclerView.ChildDrawingOrderCallback { count, i ->
            if (count != rv.childCount) return@ChildDrawingOrderCallback i
            val order = (0 until count).sortedByDescending { abs(offset(rv, rv.getChildAt(it))) }
            order.getOrElse(i) { i }
        }

    /**
     * A tap on a card turned to the side turns the drum to it instead of acting on it; the front card
     * takes its taps as before. The tap is caught by where the card is drawn, front card first.
     */
    fun tapToTurn(rv: RecyclerView): RecyclerView.OnItemTouchListener = object : RecyclerView.OnItemTouchListener {
        private val slop = ViewConfiguration.get(rv.context).scaledTouchSlop
        private val tapTimeout = ViewConfiguration.getLongPressTimeout()
        private var downX = 0f
        private var downY = 0f
        private var downAt = 0L

        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; downAt = e.eventTime }
                MotionEvent.ACTION_UP -> {
                    if (rv.scrollState != RecyclerView.SCROLL_STATE_IDLE) return false
                    if (abs(e.x - downX) > slop || abs(e.y - downY) > slop || e.eventTime - downAt > tapTimeout) return false
                    val hit = (0 until rv.childCount).map(rv::getChildAt)
                        .filter { it.visibility == View.VISIBLE && it.width > 0 }
                        .sortedBy { abs(offset(rv, it)) }
                        .firstOrNull { drawnContains(it, e.x, e.y) } ?: return false
                    val d = offset(rv, hit)
                    if (abs(d) < 0.5f) return false
                    val params = hit.layoutParams as RecyclerView.LayoutParams
                    val pitch = hit.width + params.leftMargin + params.rightMargin
                    rv.smoothScrollBy((d * pitch).toInt(), 0)
                    return true
                }
            }
            return false
        }

        override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) = Unit
        override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit
    }

    /** Whether a point falls inside the card as drawn (turned cards are narrower by cos of their turn). */
    private fun drawnContains(v: View, x: Float, y: Float): Boolean {
        val cx = (v.left + v.right) / 2f + v.translationX
        val cy = (v.top + v.bottom) / 2f + v.translationY
        val halfW = v.width / 2f * v.scaleX * cos(Math.toRadians(v.rotationY.toDouble())).toFloat()
        val halfH = v.height / 2f * v.scaleY
        return abs(x - cx) <= halfW && abs(y - cy) <= halfH
    }

    /**
     * The drum turns slowly on its own while nobody touches it (0.5.58). A touch stops it at once, swiping and
     * tapping work as before, and it starts again [resumeAfterMs] after the drum has settled. It stays still
     * while a dialog or menu has the window and with TalkBack on. It turns with animations off too: the owner
     * asked for it, and on a phone set up for testing the animation scale is often 0.
     */
    class AutoSpin(
        private val rv: RecyclerView,
        private val secondsPerCard: Float = 7f,
        private val resumeAfterMs: Long = 4000L,
    ) : Choreographer.FrameCallback {
        private var running = false
        private var heldUntil = 0L
        private var lastFrame = 0L
        private var carry = 0f
        /** Lost when a dialog or menu takes the window; a window that never reported counts as focused. */
        private var focused = true
        private var lastReason = ""
        private val focusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { has ->
            focused = has
            if (has) hold()
        }

        fun start() {
            stop()
            if (!allowed()) return
            running = true
            lastFrame = 0L
            focused = true
            rv.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
            Choreographer.getInstance().postFrameCallback(this)
        }

        fun stop() {
            running = false
            if (rv.viewTreeObserver.isAlive) rv.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            Choreographer.getInstance().removeFrameCallback(this)
        }

        /** Stop turning for now; turn again [resumeAfterMs] from now. */
        fun hold() {
            heldUntil = SystemClock.uptimeMillis() + resumeAfterMs
            lastFrame = 0L
        }

        /** A touch on the drum holds the spin (added as an item touch listener; it never takes the touch). */
        val touch = object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                hold()
                return false
            }
        }

        private fun allowed(): Boolean {
            val a11y = rv.context.getSystemService(AccessibilityManager::class.java)
            val ok = a11y?.isTouchExplorationEnabled != true
            if (!ok) log("not turning: TalkBack is on")
            return ok
        }

        private fun log(reason: String) {
            if (reason != lastReason && com.fahadali.oneos.BuildConfig.DEBUG) android.util.Log.d("OneOSCarousel", "spin: $reason")
            lastReason = reason
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            // The person is swiping or the drum is settling, or a dialog or menu is open: wait until it rests.
            if (rv.scrollState != RecyclerView.SCROLL_STATE_IDLE || !focused) hold()
            val first = rv.getChildAt(0)
            val reason = when {
                rv.scrollState != RecyclerView.SCROLL_STATE_IDLE -> "held: scrolling"
                !focused -> "held: a dialog or menu has the window"
                SystemClock.uptimeMillis() < heldUntil -> "held: touched"
                !rv.isAttachedToWindow -> "waiting: not attached"
                rv.alpha < 0.99f -> "waiting: carousel not shown yet"
                first == null || first.width == 0 -> "waiting: no cards laid out"
                else -> "turning"
            }
            log(reason)
            if (reason != "turning") {
                lastFrame = 0L
            } else {
                if (lastFrame != 0L) {
                    val card = first!!
                    val params = card.layoutParams as RecyclerView.LayoutParams
                    val pitch = card.width + params.leftMargin + params.rightMargin
                    val seconds = ((frameTimeNanos - lastFrame) / 1e9f).coerceIn(0f, 0.1f)
                    carry += pitch * seconds / secondsPerCard
                    val px = carry.toInt()
                    if (px != 0) {
                        carry -= px
                        rv.scrollBy(px, 0)
                    }
                }
                lastFrame = frameTimeNanos
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
}
