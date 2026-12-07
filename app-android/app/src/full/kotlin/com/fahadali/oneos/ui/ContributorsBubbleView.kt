package com.fahadali.oneos.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.OverScroller
import com.fahadali.oneos.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** One person or project on the Contributors card (assets/contributors.json). */
internal data class Contributor(val login: String, val name: String, val description: String, val url: String) {
    /** A Telegram-only credit (0.5.63, translators): no GitHub avatar is looked up for it. */
    val onTelegram: Boolean get() = url.startsWith("https://t.me/")
}

/**
 * The Contributors bubbles (0.5.57): circular avatars on a hex grid whose size follows the distance from the
 * visible centre (a fisheye, like a watch home screen), dragged with a fling, pinched to zoom, tapped for
 * details. Avatars arrive in the background ([ContributorAvatars]); until then a coloured circle with initials.
 * The maths is in [ContributorsGeometry].
 */
internal class ContributorsBubbleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private class Item(val c: Contributor, val q: Int, val r: Int) {
        var bitmap: Bitmap? = null
        var shader: BitmapShader? = null
        val color: Int = Color.HSVToColor(floatArrayOf((c.login.hashCode().and(0x7fffffff) % 360).toFloat(), 0.45f, 0.62f))
        val initials: String = c.name.split(' ', '-').filter { it.isNotEmpty() }.let { w ->
            (if (w.size > 1) "${w[0][0]}${w[1][0]}" else c.name.take(2)).uppercase()
        }
    }

    var onContributorClick: ((Contributor) -> Unit)? = null

    private var items: List<Item> = emptyList()
    private var cx = FloatArray(0)
    private var cy = FloatArray(0)
    private var rad = FloatArray(0)
    private var alpha = FloatArray(0)

    private var zoom = 1f
    private var offX = 0f
    private var offY = 0f

    // 0.5.57 (owner: "that gentle drift would be dope"): the honeycomb drifts slowly on its own, eased toward a
    // slow looping path about a third of a bubble wide; a touch stops it, and it picks up again 3 s after the finger
    // lifts. Only while the card is on screen, never with animations turned off (read once per attach).
    private var touching = false
    private var driftResumeAt = 0L
    private var motionOff = false

    private val density = resources.displayMetrics.density
    private val scroller = OverScroller(context)
    private val matrix = Matrix()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = context.getColor(R.color.oneos_text_secondary)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    // The page must not take a drag that starts on the bubbles; the card is only part of the screen.
    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                scroller.forceFinished(true)
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (scaler.isInProgress) return false
                offX = rubber(offX, -dx, maxOffX())
                offY = rubber(offY, -dy, maxOffY())
                invalidate()
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (scaler.isInProgress || reducedMotion()) return false
                val mx = maxOffX().toInt()
                val my = maxOffY().toInt()
                scroller.fling(offX.toInt(), offY.toInt(), vx.toInt(), vy.toInt(), -mx, mx, -my, my, margin(), margin())
                postInvalidateOnAnimation()
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                hitIndex(e.x, e.y)?.let { onContributorClick?.invoke(items[it].c) }
                return true
            }
        },
    )

    private val scaler = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val z = (zoom * d.scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
                // The pan scales with the zoom, so the bubble in the middle stays in the middle.
                offX *= z / zoom
                offY *= z / zoom
                zoom = z
                clampPan()
                invalidate()
                return true
            }
        },
    )

    init {
        isClickable = true
        isFocusable = true
    }

    /** Sets the people, the first one in the middle. */
    fun setContributors(list: List<Contributor>) {
        val cells = ContributorsGeometry.spiral(list.size)
        items = list.mapIndexed { i, c -> Item(c, cells[i].first, cells[i].second) }
        cx = FloatArray(items.size)
        cy = FloatArray(items.size)
        rad = FloatArray(items.size)
        alpha = FloatArray(items.size)
        offX = 0f
        offY = 0f
        items.forEach { item ->
            if (item.c.onTelegram) return@forEach // initials: github.com/<login> would be someone else
            ContributorAvatars.load(context, item.c.login, AVATAR_PX) { bmp ->
                item.bitmap = bmp
                item.shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                invalidate()
            }
        }
        invalidate()
    }

    /** The avatar of [c] (or its initials circle) as a [px] square, for the details dialog. */
    fun renderAvatar(c: Contributor, px: Int): Bitmap {
        val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        items.firstOrNull { it.c.login == c.login }?.let { drawBubble(Canvas(out), it, px / 2f, px / 2f, px / 2f - 1f, 1f) }
        return out
    }

    // 0.5.57 (owner: "very spread out"): the bubbles are sized so the whole honeycomb fits the card at zoom 1,
    // from its outermost ring: across, 2R gaps plus one bubble; down, sqrt(3)R gaps plus one bubble.
    private fun rings() = items.maxOfOrNull { maxOf(abs(it.q), abs(it.r), abs(it.q + it.r)) } ?: 0
    private fun baseDiameter(): Float {
        val r = rings().coerceAtLeast(1)
        val across = width / (2f * r * GAP + 1f)
        val down = height / (ContributorsGeometry.SQRT3 * r * GAP + 1f)
        return min(across, down) * 0.96f
    }
    private fun spacing() = baseDiameter() * GAP * zoom
    private fun fisheyeRadius() = spacing() * (rings() + 0.6f)
    private fun margin() = (baseDiameter() * 0.5f).toInt()

    // Every bubble can be brought to the middle, and a little past that gives under the finger (a soft edge).
    private fun maxOffX() = (items.maxOfOrNull { abs(ContributorsGeometry.cellX(it.q, it.r, spacing())) } ?: 0f)
    private fun maxOffY() = (items.maxOfOrNull { abs(ContributorsGeometry.cellY(it.r, spacing())) } ?: 0f)

    private fun rubber(cur: Float, delta: Float, limit: Float): Float {
        val beyond = (cur >= limit && delta > 0) || (cur <= -limit && delta < 0)
        return (cur + if (beyond) delta * 0.35f else delta).coerceIn(-limit - margin(), limit + margin())
    }

    private fun clampPan() {
        offX = offX.coerceIn(-maxOffX() - margin(), maxOffX() + margin())
        offY = offY.coerceIn(-maxOffY() - margin(), maxOffY() + margin())
    }

    private fun reducedMotion() =
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    /** Fills the position, radius and opacity of every bubble for the current pan and zoom. */
    private fun layoutBubbles() {
        val s = spacing()
        val fr = fisheyeRadius()
        val base = baseDiameter() * zoom / 2f
        for (i in items.indices) {
            val it = items[i]
            val x = width / 2f + ContributorsGeometry.cellX(it.q, it.r, s) + offX
            val y = height / 2f + ContributorsGeometry.cellY(it.r, s) + offY
            val d = hypot(x - width / 2f, y - height / 2f)
            cx[i] = x
            cy[i] = y
            // The bubble at the centre, whoever it is, grows a little more (0.5.57: it followed the first entry only).
            val boost = 1f + (ContributorsGeometry.CENTER_BOOST - 1f) * (1f - ContributorsGeometry.smoothstep(0f, s * 0.6f, d))
            rad[i] = base * ContributorsGeometry.scaleAt(d, fr) * boost
            alpha[i] = ContributorsGeometry.alphaAt(d, fr)
        }
    }

    private fun hitIndex(x: Float, y: Float): Int? {
        layoutBubbles()
        var best: Int? = null
        for (i in items.indices) {
            if (ContributorsGeometry.hit(x, y, cx[i], cy[i], max(rad[i], 6f * density)) &&
                (best == null || rad[i] > rad[best])
            ) {
                best = i
            }
        }
        return best
    }

    override fun onDraw(canvas: Canvas) {
        layoutBubbles()
        for (i in items.indices) {
            if (cx[i] + rad[i] < 0 || cx[i] - rad[i] > width || cy[i] + rad[i] < 0 || cy[i] - rad[i] > height) continue
            drawBubble(canvas, items[i], cx[i], cy[i], rad[i], alpha[i])
        }
    }

    private fun drawBubble(canvas: Canvas, item: Item, x: Float, y: Float, r: Float, a: Float) {
        if (r < 1f) return
        val shader = item.shader
        if (shader != null) {
            val bmp = item.bitmap!!
            matrix.setScale(2f * r / bmp.width, 2f * r / bmp.height)
            matrix.postTranslate(x - r, y - r)
            shader.setLocalMatrix(matrix)
            fill.shader = shader
            fill.color = Color.BLACK
        } else {
            fill.shader = null
            fill.color = item.color
        }
        fill.alpha = (255 * a).toInt()
        canvas.drawCircle(x, y, r, fill)
        if (shader == null) {
            text.textSize = r * 0.8f
            text.alpha = (255 * a).toInt()
            canvas.drawText(item.initials, x, y - (text.ascent() + text.descent()) / 2f, text)
        }
        ring.alpha = (110 * a).toInt()
        canvas.drawCircle(x, y, r, ring)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offX = scroller.currX.toFloat()
            offY = scroller.currY.toFloat()
            postInvalidateOnAnimation()
            return
        }
        if (touching || motionOff || !isShown || items.isEmpty()) return
        if (SystemClock.uptimeMillis() >= driftResumeAt) driftStep()
        postInvalidateOnAnimation()
    }

    // The drift glides from one person to the next (owner: "highlighting the next one"): every DRIFT_DWELL_MS the next
    // bubble of a shuffled tour is eased into the centre, where the fisheye and the centre boost make it the big one.
    private var tour: List<Int> = emptyList()
    private var tourPos = 0
    private var tourAt = 0L

    private fun driftStep() {
        val now = SystemClock.uptimeMillis()
        if (tour.size != items.size) { tour = items.indices.shuffled(); tourPos = 0; tourAt = now }
        if (now - tourAt >= DRIFT_DWELL_MS) { tourPos = (tourPos + 1) % tour.size; tourAt = now }
        val target = items[tour[tourPos]]
        val s = spacing()
        val tx = -ContributorsGeometry.cellX(target.q, target.r, s)
        val ty = -ContributorsGeometry.cellY(target.r, s)
        offX += (tx - offX) * 0.035f
        offY += (ty - offY) * 0.035f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        motionOff = reducedMotion()
        postInvalidateOnAnimation()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent?.requestDisallowInterceptTouchEvent(true); touching = true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                touching = false
                driftResumeAt = SystemClock.uptimeMillis() + 3_000
                postInvalidateOnAnimation()
            }
        }
        scaler.onTouchEvent(e)
        gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            // Let go past the edge without a fling: ease back inside.
            if (scroller.isFinished) {
                val mx = maxOffX().toInt()
                val my = maxOffY().toInt()
                if (scroller.springBack(offX.toInt(), offY.toInt(), -mx, mx, -my, my)) postInvalidateOnAnimation()
            }
            if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
        }
        return true
    }

    // The bubble in the middle is the one TalkBack's double-tap opens, scrolling moves to the next or previous.
    override fun performClick(): Boolean {
        super.performClick()
        return false
    }

    private fun centerIndex(): Int {
        layoutBubbles()
        var best = 0
        var bestD = Float.MAX_VALUE
        for (i in items.indices) {
            val d = hypot(cx[i] - width / 2f, cy[i] - height / 2f)
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        return best
    }

    private fun centerOn(i: Int) {
        val s = spacing()
        val tx = -ContributorsGeometry.cellX(items[i].q, items[i].r, s)
        val ty = -ContributorsGeometry.cellY(items[i].r, s)
        scroller.forceFinished(true)
        scroller.startScroll(offX.toInt(), offY.toInt(), (tx - offX).toInt(), (ty - offY).toInt(), if (reducedMotion()) 0 else 350)
        postInvalidateOnAnimation()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (items.isEmpty()) return
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        info.stateDescription = items[centerIndex()].c.name
    }

    override fun performAccessibilityAction(action: Int, args: android.os.Bundle?): Boolean {
        if (items.isEmpty()) return super.performAccessibilityAction(action, args)
        val i = centerIndex()
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> centerOn((i + 1) % items.size)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> centerOn((i + items.size - 1) % items.size)
            AccessibilityNodeInfo.ACTION_CLICK -> onContributorClick?.invoke(items[i].c)
            else -> return super.performAccessibilityAction(action, args)
        }
        return true
    }

    private companion object {
        /** Centre-to-centre distance in bubble diameters: a small gap between neighbours. */
        const val GAP = 1.08f
        /** How long each person stays in the centre during the drift. */
        const val DRIFT_DWELL_MS = 3_200L
        const val MIN_ZOOM = 0.6f
        const val MAX_ZOOM = 2.5f
        const val AVATAR_PX = 200
    }
}
