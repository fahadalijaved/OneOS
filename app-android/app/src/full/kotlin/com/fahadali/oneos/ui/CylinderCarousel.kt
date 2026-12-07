package com.fahadali.oneos.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/**
 * The systems carousel as a closed drum (0.5.58). The cards stand edge to edge round a cylinder seen a little
 * from above: the front card faces you, the sides turn away and darken, and the cards round the back show
 * smaller, blurred and higher up, over the top of the front ones. RecyclerView still lays the cards out flat in
 * a row (and scrolls that row); this only draws each card where its place in the row puts it on the drum.
 *
 * The drum never stops on its own: it turns slowly ([AutoSpin]), a swipe drags it and a fling throws it, and
 * once the throw has slowed down it keeps turning slowly in the direction it was thrown.
 */
internal object CylinderCarousel {
    /** How dark a card is at the back of the drum (about half that at the sides). */
    private const val MAX_SHADE = 0.74f
    /** Viewer distance from the drum's axis, in radii: the lower, the stronger the perspective. */
    private const val VIEWER = 3.2f
    /** How far the back of the drum rises above the front, as a share of the front card's height. */
    private const val LIFT = 0.30f
    /** Blur of the card at the very back, in dp. */
    private const val MAX_BLUR_DP = 7f
    /** Space between two cards round the drum, as a share of a card's width. */
    private const val GAP = 0.18f

    /** The drum's shape, set by the fragment from its catalog and screen. */
    class Ring {
        /** Places round the drum: the catalog's size, repeated until there are at least [MIN_SLOTS]. */
        var slots = MIN_SLOTS
        /** The drum's radius as a share of the carousel's width: the cards are as wide as fits round it. */
        var radiusShare = 0.68f
        val step: Float get() = 360f / slots
        /** The card chosen and grown to fill the carousel (adapter position), or NO_POSITION. */
        var chosen = RecyclerView.NO_POSITION
        /** How far the chosen card has grown: 0 on the drum, 1 filling the carousel. */
        var grow = 0f

        fun catalog(count: Int) {
            val n = count.coerceAtLeast(1)
            slots = n * ceil(MIN_SLOTS / n.toFloat()).toInt()
        }

        private companion object { const val MIN_SLOTS = 10 }
    }

    /** A LinearLayoutManager that lays out the whole ring, the cards round the back included. */
    class LayoutManager(ctx: Context, private val ring: Ring, private val laidOut: () -> Unit) :
        LinearLayoutManager(ctx, HORIZONTAL, false) {
        override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
            val card = getChildAt(0)
            val pitch = if (card != null && card.width > 0) pitch(card) else width
            val extra = ((ring.slots / 2 + 1) * pitch - width / 2).coerceAtLeast(width)
            extraLayoutSpace[0] = extra
            extraLayoutSpace[1] = extra
        }

        /** A chosen card holds the drum: no swiping it round under the grown card. */
        override fun canScrollHorizontally(): Boolean = ring.chosen == RecyclerView.NO_POSITION && super.canScrollHorizontally()

        override fun onLayoutCompleted(state: RecyclerView.State?) {
            super.onLayoutCompleted(state)
            laidOut()
        }
    }

    /** The darkening layer of a card holder, with the card's own corner radius. */
    fun shade(box: FrameLayout, radiusPx: Float) {
        box.foreground = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(0xFF000000.toInt())
            alpha = 0
        }
    }

    private fun pitch(child: View): Int {
        val params = child.layoutParams as RecyclerView.LayoutParams
        return (child.width + params.leftMargin + params.rightMargin).coerceAtLeast(1)
    }

    /** Offset of a card's flat place from the carousel's centre, in cards (signed: right is positive). */
    private fun offset(rv: RecyclerView, child: View): Float {
        val centre = rv.paddingLeft + (rv.width - rv.paddingLeft - rv.paddingRight) / 2f
        return ((child.left + child.right) / 2f - centre) / pitch(child)
    }

    /** How near the viewer a card is: 1 at the front, -1 at the back. */
    private fun nearness(rv: RecyclerView, child: View, ring: Ring): Float =
        cos(Math.toRadians((offset(rv, child) * ring.step).toDouble())).toFloat()

    private val blurLevels = WeakHashMap<View, Int>()

    /** Places every laid-out card on the drum. Call after every scroll and layout. */
    fun apply(rv: RecyclerView, ring: Ring) {
        val availableW = (rv.width - rv.paddingLeft - rv.paddingRight).toFloat()
        val availableH = (rv.height - rv.paddingTop - rv.paddingBottom).toFloat()
        if (availableW <= 0f || availableH <= 0f) return
        // Where a grown card fits whole (0.5.58, owner: its top looked cut off): the carousel's own bounds, less
        // any part under the navigation bar, with a margin all round so its rounded corners show.
        val margin = 12f * rv.resources.displayMetrics.density
        val location = IntArray(2).also { rv.getLocationInWindow(it) }
        val navigation = rv.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.navigationBars())?.bottom ?: 0
        val hidden = (location[1] + rv.height - (rv.rootView.height - navigation)).coerceAtLeast(0)
        val fitTop = margin
        val fitBottom = rv.height - hidden - margin
        val fitH = (fitBottom - fitTop).coerceAtLeast(1f)
        val fitCentre = (fitTop + fitBottom) / 2f
        val density = rv.resources.displayMetrics.density
        for (index in 0 until rv.childCount) {
            val child = rv.getChildAt(index)
            val w = child.width
            val h = child.height
            if (w == 0 || h == 0) continue
            val d = offset(rv, child)
            // Each place round the ring is shown once: the copy of a card a whole turn away stays hidden.
            if (abs(d) > ring.slots / 2f) {
                child.visibility = View.INVISIBLE
                continue
            }
            child.visibility = View.VISIBLE
            // The front card's size on screen: as wide as fits round the drum with a gap to the next card, and low
            // enough to leave room above it for the back of the drum.
            val chord = 2f * sin(Math.toRadians(ring.step / 2.0)).toFloat()
            val base = minOf(ring.radiusShare * availableW * chord / (1f + GAP) / w, 0.88f * availableH / h)
            val front = base * w
            val frontH = base * h
            val degrees = d * ring.step
            val theta = Math.toRadians(degrees.toDouble())
            // A chord of one step is one card and its gap.
            val radius = front * (1f + GAP) / chord.toDouble()
            val viewer = VIEWER * radius
            val depth = radius * (1.0 - cos(theta))
            val perspective = ((viewer - radius) / (viewer - radius + depth)).toFloat()
            val back = ((1.0 - cos(theta)) / 2.0).toFloat()
            child.pivotX = w / 2f
            child.pivotY = h / 2f
            child.cameraDistance = (viewer / base).toFloat() * 1.4f
            var tx = (radius * sin(theta)).toFloat() * perspective - d * pitch(child)
            // Seen from a little above: the drum's far side rises; the whole drum sits a little low to make room.
            var ty = frontH * (0.06f - LIFT * back)
            var scale = base * perspective
            // Past the side the card's face turns inward, so the back of the drum shows faces, not mirror images.
            var turn = when {
                degrees > 90f -> degrees - 180f
                degrees < -90f -> degrees + 180f
                else -> degrees
            }
            var shade = MAX_SHADE * back.pow(0.8f)
            var level = if (abs(degrees) <= 90f) 0 else ((back - 0.5f) * 8f).toInt().coerceIn(1, 4)
            var alpha = 1f
            // A chosen card grows from its place on the drum to fill the carousel; the others fade away.
            val g = ring.grow
            if (ring.chosen != RecyclerView.NO_POSITION && g > 0f) {
                if (rv.getChildAdapterPosition(child) == ring.chosen) {
                    val fill = minOf((availableW - 2f * margin) / w, fitH / h)
                    val lift = fitCentre - (child.top + child.bottom) / 2f
                    tx += (-d * pitch(child) - tx) * g
                    ty += (lift - ty) * g
                    scale += (fill - scale) * g
                    turn -= turn * g
                    shade -= shade * g
                    level = 0
                } else {
                    alpha = 1f - g
                }
            }
            child.translationX = tx
            child.translationY = ty
            child.scaleX = scale
            child.scaleY = scale
            child.rotationY = turn
            child.alpha = alpha
            (child.foreground as? GradientDrawable)?.alpha = (255 * shade).toInt()
            if (blurLevels[child] != level) {
                blurLevels[child] = level
                val blur = MAX_BLUR_DP * density * level / 4f
                child.setRenderEffect(if (level == 0) null else RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL))
            }
        }
        rv.invalidate()
    }

    /** Back of the drum drawn first, front card last. */
    fun drawOrder(rv: RecyclerView, ring: Ring): RecyclerView.ChildDrawingOrderCallback =
        RecyclerView.ChildDrawingOrderCallback { count, i ->
            if (count != rv.childCount) return@ChildDrawingOrderCallback i
            val order = (0 until count).sortedBy {
                val child = rv.getChildAt(it)
                if (ring.chosen != RecyclerView.NO_POSITION && rv.getChildAdapterPosition(child) == ring.chosen) 2f
                else nearness(rv, child, ring)
            }
            order.getOrElse(i) { i }
        }

    /**
     * Taps on the drum. A tap on the front card chooses it ([Chooser]: it grows to fill the carousel and its
     * buttons take taps from then on); a tap on a card turned away turns the drum to it. While a card is chosen,
     * taps on it reach it as usual and a tap anywhere else puts it back on the drum. Taps are caught by where the
     * card is drawn, nearest card first.
     */
    fun taps(rv: RecyclerView, ring: Ring, chooser: Chooser, spin: AutoSpin?): RecyclerView.OnItemTouchListener = object : RecyclerView.OnItemTouchListener {
        private val slop = ViewConfiguration.get(rv.context).scaledTouchSlop
        private val tapTimeout = ViewConfiguration.getLongPressTimeout()
        private var downX = 0f
        private var downY = 0f
        private var downAt = 0L

        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
            if (chooser.open) {
                if (e.actionMasked != MotionEvent.ACTION_DOWN) return false
                chooser.touched()
                val chosen = chooser.chosenView()
                // Outside the chosen card: this touch is ours, and its lift puts the card back.
                return chosen == null || !drawnContains(chosen, e.x, e.y)
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; downAt = e.eventTime }
                MotionEvent.ACTION_UP -> {
                    if (rv.scrollState != RecyclerView.SCROLL_STATE_IDLE) return false
                    if (abs(e.x - downX) > slop || abs(e.y - downY) > slop || e.eventTime - downAt > tapTimeout) return false
                    val hit = (0 until rv.childCount).map(rv::getChildAt)
                        .filter { it.visibility == View.VISIBLE && it.width > 0 }
                        .sortedByDescending { nearness(rv, it, ring) }
                        .firstOrNull { drawnContains(it, e.x, e.y) } ?: return false
                    val d = offset(rv, hit)
                    if (abs(d) < 0.5f) chooser.choose(hit)
                    else rv.smoothScrollBy((d * pitch(hit)).toInt(), 0)
                    return true
                }
            }
            return false
        }

        override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
            when (e.actionMasked) {
                // The spin's own listener never sees the lift of a touch taken here.
                MotionEvent.ACTION_UP -> { spin?.release(); chooser.collapse() }
                MotionEvent.ACTION_CANCEL -> spin?.release()
            }
        }

        override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit
    }

    /**
     * The chosen card (0.5.58): a tap on the front card grows it to fill the carousel and stops the drum, so the
     * person can go on with it (its button, or a tap on it). If they do not, it goes back onto the drum after
     * [idleMs] without a touch, and the drum turns again. The wait stops while a dialog or menu is open or the
     * screen is away, and starts over after each touch.
     */
    class Chooser(
        private val rv: RecyclerView,
        private val ring: Ring,
        private val idleMs: Long = 10_000L,
        private val changed: (open: Boolean) -> Unit = {},
    ) {
        private var animator: ValueAnimator? = null
        private val putBack = Runnable { collapse() }
        private var running = false
        private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { has -> if (has) touched() else wait(false) }

        val open: Boolean get() = ring.chosen != RecyclerView.NO_POSITION

        fun chosenView(): View? = rv.layoutManager?.findViewByPosition(ring.chosen)

        fun choose(card: View) {
            val position = rv.getChildAdapterPosition(card)
            if (position == RecyclerView.NO_POSITION) return
            ring.chosen = position
            rv.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            card.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
            animate(1f) {}
            touched()
            changed(true)
        }

        /** Puts the chosen card back on the drum, animated or at once. */
        fun collapse(animated: Boolean = true) {
            wait(false)
            if (!open) return
            if (!animated) {
                animator?.cancel()
                finishCollapse()
                return
            }
            animate(0f) { finishCollapse() }
        }

        private fun finishCollapse() {
            ring.grow = 0f
            ring.chosen = RecyclerView.NO_POSITION
            CylinderCarousel.apply(rv, ring)
            changed(false)
        }

        /** The person did something: the [idleMs] wait starts over. */
        fun touched() = wait(open && running)

        /** Counts down while the screen is showing (call from onResume and onPause). */
        fun start() {
            running = true
            rv.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
            touched()
        }

        fun stop() {
            running = false
            if (rv.viewTreeObserver.isAlive) rv.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            wait(false)
        }

        private fun wait(on: Boolean) {
            rv.removeCallbacks(putBack)
            if (on) rv.postDelayed(putBack, idleMs)
        }

        private fun animate(to: Float, end: () -> Unit) {
            animator?.cancel()
            animator = ValueAnimator.ofFloat(ring.grow, to).apply {
                duration = 320L
                interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener { ring.grow = it.animatedValue as Float; CylinderCarousel.apply(rv, ring) }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) end() }
                })
                start()
            }
        }
    }

    /** Whether a point falls inside the card as drawn (turned cards are narrower by cos of their turn). */
    private fun drawnContains(v: View, x: Float, y: Float): Boolean {
        val cx = (v.left + v.right) / 2f + v.translationX
        val cy = (v.top + v.bottom) / 2f + v.translationY
        val halfW = v.width / 2f * v.scaleX * abs(cos(Math.toRadians(v.rotationY.toDouble()))).toFloat()
        val halfH = v.height / 2f * v.scaleY
        return abs(x - cx) <= halfW && abs(y - cy) <= halfH
    }

    /**
     * Keeps the drum turning: slowly on its own from the first frame, held still under a finger, dragged by a
     * swipe, thrown by a fling and then easing back to the slow turn in the direction it was thrown.
     * It stays still while a dialog or menu has the window and with TalkBack on.
     */
    class AutoSpin(
        private val rv: RecyclerView,
        private val ring: Ring,
        private val secondsPerCard: Float = 7f,
        /** How quickly a throw slows down to the slow turn (time constant, seconds). */
        private val easeSeconds: Float = 0.75f,
    ) : Choreographer.FrameCallback {
        private var running = false
        private var lastFrame = 0L
        private var carry = 0f
        /** px per second; positive scrolls the row forward (the cards move left). */
        private var velocity = 0f
        private var direction = 1f
        private var pressed = false
        private var focused = true
        private var lastReason = ""
        private val maxVelocity = ViewConfiguration.get(rv.context).scaledMaximumFlingVelocity.toFloat()
        private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { has -> focused = has }

        /** Whether the drum is still running from a throw (for the tick as cards pass the front). */
        val thrown: Boolean get() = abs(velocity) > 2.5f * cruise()

        fun start() {
            stop()
            val a11y = rv.context.getSystemService(AccessibilityManager::class.java)
            if (a11y?.isTouchExplorationEnabled == true) { log("not turning: TalkBack is on"); return }
            running = true
            lastFrame = 0L
            focused = true
            pressed = false
            rv.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
            Choreographer.getInstance().postFrameCallback(this)
        }

        fun stop() {
            running = false
            if (rv.viewTreeObserver.isAlive) rv.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            Choreographer.getInstance().removeFrameCallback(this)
        }

        /** The row moved under a finger: the drum keeps turning that way afterwards. */
        fun dragged(dx: Int) {
            if (dx != 0) direction = sign(dx.toFloat())
        }

        /** The finger is up (for a touch another listener took). */
        fun release() { pressed = false }

        /** A finger on the drum holds it; lifting it lets it turn again at once. */
        val touch = object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { pressed = true; velocity = 0f }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pressed = false
                }
                return false
            }
        }

        /** A fling throws the drum instead of RecyclerView's own fling, so it never comes to a stop. */
        val fling = object : RecyclerView.OnFlingListener() {
            override fun onFling(velocityX: Int, velocityY: Int): Boolean {
                if (velocityX == 0) return false
                velocity = velocityX.toFloat().coerceIn(-maxVelocity, maxVelocity)
                direction = sign(velocity)
                pressed = false
                // RecyclerView leaves its drag state set when a fling listener takes the fling.
                rv.post { if (rv.scrollState == RecyclerView.SCROLL_STATE_DRAGGING) rv.stopScroll() }
                return true
            }
        }

        private fun cruise(): Float {
            val card = rv.getChildAt(0) ?: return 0f
            return pitch(card) / secondsPerCard
        }

        private fun log(reason: String) {
            if (reason != lastReason && com.fahadali.oneos.BuildConfig.DEBUG) android.util.Log.d("OneOSCarousel", "spin: $reason")
            lastReason = reason
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastFrame == 0L) 0f else ((frameTimeNanos - lastFrame) / 1e9f).coerceIn(0f, 0.05f)
            lastFrame = frameTimeNanos
            val reason = when {
                rv.scrollState == RecyclerView.SCROLL_STATE_DRAGGING && velocity == 0f -> "held: dragging"
                rv.scrollState == RecyclerView.SCROLL_STATE_SETTLING -> "held: turning to a tapped card"
                ring.chosen != RecyclerView.NO_POSITION -> "held: a card is chosen"
                pressed -> "held: finger down"
                !focused -> "held: a dialog or menu has the window"
                !rv.isAttachedToWindow -> "waiting: not attached"
                rv.alpha <= 0f -> "waiting: carousel not shown yet"
                rv.childCount == 0 || rv.getChildAt(0).width == 0 -> "waiting: no cards laid out"
                else -> "turning"
            }
            log(reason)
            if (reason != "turning") {
                velocity = 0f
                carry = 0f
            } else if (dt > 0f) {
                val target = direction * cruise()
                velocity += (target - velocity) * (1f - exp(-dt / easeSeconds))
                carry += velocity * dt
                val px = carry.toInt()
                if (px != 0) {
                    carry -= px
                    rv.scrollBy(px, 0)
                }
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
}
