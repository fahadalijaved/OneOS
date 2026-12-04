package com.fahadali.oneos.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.fahadali.oneos.R

/**
 * The setup's steps (0.5.58). Finished steps stack into a scaffold at the top: overlapping cards, newest in
 * front, each older one peeking out above it with its name still readable, so what was done stays in sight in
 * little room; a tap fans the stack out into full rows with each step's time, and folds it back. Below it the
 * running step is a highlighted row with its ring and bar, then the steps still to come on a dashed rail. When
 * a step finishes it slides onto the stack and the next one lights up, animated. Everything is compact so the
 * whole setup fits on one screen.
 */
internal class SetupTimeline(private val host: LinearLayout) {
    enum class State { DONE, CURRENT, PENDING, FAILED }

    data class Item(
        val title: String,
        val state: State,
        val visible: Boolean = true,
        /** The line under a failed step (the reason it stopped). */
        val detail: String? = null,
        /** The running step's own progress, when it measures one. */
        val fraction: Float? = null,
        /** How long a finished step took, already written out ("11 s"). */
        val took: String? = null,
        val tookMs: Long? = null,
        val description: String = title,
    )

    private val ctx: Context = host.context
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    /** Rows grow to fill the card's height when there is room (0.5.58: no empty space under the list). */
    private var scale = 1f
    private var available = 0
    private fun sdp(v: Float) = (v * scale * density).toInt()
    private fun sp(v: Float) = v * (1f + (scale - 1f) * 0.35f)
    private val accent = ctx.getColor(R.color.oneos_primary_text)
    private val ok = ctx.getColor(R.color.oneos_ok)
    private val warn = ctx.getColor(R.color.oneos_warn)
    private val tile = ctx.getColor(R.color.oneos_tile_bg)
    private val card = ctx.getColor(R.color.oneos_check_surface)
    private val secondary = ctx.getColor(R.color.oneos_text_secondary)
    private val primary: ColorStateList? = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary)).let {
        val c = it.getColorStateList(0); it.recycle(); c
    }

    /** The scaffold of finished steps. */
    private val stack = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        isClickable = true
        isFocusable = true
        setOnClickListener { toggle() }
    }
    private val main = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private val strips = mutableListOf<Strip>()
    private val rows = mutableListOf<Row>()
    private var open = false
    private var lastShape: List<Any>? = null
    private var lastItems: List<Item> = emptyList()

    init {
        host.removeAllViews()
        host.clipChildren = false
        host.setPadding(dp(12f), dp(12f), dp(12f), dp(10f))
        host.addView(stack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        host.addView(main, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** The view a step shows in now (for keeping the running step in view). */
    fun rowView(index: Int): View? {
        val item = lastItems.getOrNull(index) ?: return null
        return if (item.state == State.DONE) strips.getOrNull(index)?.view else rows.getOrNull(index)?.view
    }

    /** The height the list may use; rows grow (up to half again) to fill it. Call when the page's size is known. */
    fun fitTo(heightPx: Int) {
        if (heightPx == available) return
        available = heightPx
        if (lastItems.isNotEmpty()) update(lastItems)
    }

    /** The list's height at its smallest, in dp, for [items]. */
    private fun naturalDp(items: List<Item>): Float {
        val shown = items.filter { it.visible }
        val done = shown.count { it.state == State.DONE }
        val active = shown.count { it.state == State.CURRENT || it.state == State.FAILED }
        val pending = shown.size - done - active
        val stack = when {
            done == 0 -> 0f
            open -> done * (STRIP_DP + 4f)
            else -> STRIP_DP + (done - 1) * PEEK_DP
        } + if (done > 0 && done < shown.size) 8f else 0f
        return 22f + stack + active * 62f + pending * 34f
    }

    fun update(items: List<Item>) {
        if (available > 0) {
            val fit = (available / density / naturalDp(items)).coerceIn(1f, 1.5f)
            // Small steps only, so a new number does not make the rows jump.
            if (kotlin.math.abs(fit - scale) > 0.02f) scale = fit
        } else scale = 1f
        while (strips.size < items.size) strips += Strip().also { stack.addView(it.view) }
        while (rows.size < items.size) rows += Row().also { main.addView(it.view) }
        // Animate only when steps move between groups or the stack opens, not on every new number.
        val shape = items.map { it.state to it.visible } + open
        if (lastShape != null && shape != lastShape && host.isLaidOut) {
            TransitionManager.beginDelayedTransition(host, TransitionSet().apply {
                addTransition(ChangeBounds())
                addTransition(Fade())
                ordering = TransitionSet.ORDERING_TOGETHER
                duration = 360L
            })
        }
        lastShape = shape
        lastItems = items

        val done = items.withIndex().filter { it.value.visible && it.value.state == State.DONE }
        val rest = items.withIndex().filter { it.value.visible && it.value.state != State.DONE }
        items.forEachIndexed { i, item ->
            val strip = strips[i]
            val depth = done.indexOfFirst { it.index == i }
            strip.view.visibility = if (depth >= 0) View.VISIBLE else View.GONE
            if (depth >= 0) strip.bind(item, fromNewest = done.lastIndex - depth, first = depth == 0)
            val row = rows[i]
            val pos = rest.indexOfFirst { it.index == i }
            row.view.visibility = if (pos >= 0) View.VISIBLE else View.GONE
            if (pos >= 0) row.bind(item, first = pos == 0, hasNext = pos < rest.lastIndex)
        }
        stack.visibility = if (done.isEmpty()) View.GONE else View.VISIBLE
        (stack.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.bottomMargin = if (done.isNotEmpty() && rest.isNotEmpty()) dp(8f) else 0
            stack.layoutParams = it
        }
        val n = done.size
        stack.contentDescription = ctx.resources.getQuantityString(R.plurals.setup_deck_title, n.coerceAtLeast(1), n) + ". " +
            ctx.getString(if (open) R.string.setup_deck_hide else R.string.setup_deck_show)
    }

    private fun toggle() {
        open = !open
        update(lastItems)
    }

    private fun mix(a: Int, b: Int, t: Float) = androidx.core.graphics.ColorUtils.blendARGB(a, b, t)
    private fun withAlpha(color: Int, alpha: Float) = (color and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24)

    /**
     * One finished step in the scaffold. Folded, it is a card whose top edge (with its name) peeks out above the
     * next one, narrower and dimmer the further back it sits; open, it is a full row with its time.
     */
    private inner class Strip {
        val check = RailView(ctx).apply { node = RailView.Node.DONE; nodeRadius = 8f }
        val title = TextView(ctx).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            primary?.let { setTextColor(it) }
        }
        val took = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(ok); fontFeatureSettings = "tnum"
        }
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(check, LinearLayout.LayoutParams(dp(22f), dp(22f)))
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10f) })
            addView(took, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
        }

        /** [fromNewest]: 0 for the last step finished (in front), 1 for the one behind it, and so on. */
        fun bind(item: Item, fromNewest: Int, first: Boolean) {
            title.text = item.title
            took.text = item.took.orEmpty()
            val front = fromNewest == 0
            val lp = (view.layoutParams as? LinearLayout.LayoutParams)
                ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(STRIP_DP))
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            lp.height = sdp(STRIP_DP)
            if (open) {
                lp.topMargin = if (first) 0 else sdp(4f)
                lp.marginStart = 0; lp.marginEnd = 0
                view.gravity = Gravity.CENTER_VERTICAL
                view.setPadding(dp(12f), 0, dp(14f), 0)
                view.background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(card) }
                view.alpha = 1f
                title.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14f))
                took.visibility = View.VISIBLE
            } else {
                // Each card sits on the one before it, showing only its top edge; the older, the narrower.
                lp.topMargin = if (first) 0 else -(sdp(STRIP_DP) - sdp(PEEK_DP))
                val inset = dp((fromNewest * 7f).coerceAtMost(28f))
                lp.marginStart = inset; lp.marginEnd = inset
                view.gravity = if (front) Gravity.CENTER_VERTICAL else Gravity.TOP
                view.setPadding(dp(12f), if (front) 0 else sdp(2f), dp(14f), 0)
                val shade = (fromNewest * 0.14f).coerceAtMost(0.5f)
                view.background = GradientDrawable().apply {
                    cornerRadius = dp(14f).toFloat()
                    setColor(mix(card, tile, shade))
                    setStroke(dp(1f), withAlpha(ok, if (front) 0.45f else 0.18f))
                }
                view.alpha = 1f - (fromNewest * 0.12f).coerceAtMost(0.45f)
                title.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(if (front) 14f else 12f))
                took.visibility = if (front) View.VISIBLE else View.GONE
                (check.layoutParams as LinearLayout.LayoutParams).apply {
                    width = dp(if (front) 22f else 16f); height = dp(if (front) 22f else 16f)
                    topMargin = if (front) 0 else dp(1f)
                }
            }
            if (open) (check.layoutParams as LinearLayout.LayoutParams).apply { width = dp(22f); height = dp(22f); topMargin = 0 }
            check.nodeRadius = if (open || front) 8f else 6f
            // Later cards are drawn over earlier ones, so the newest is in front.
            view.translationZ = 0f
            view.layoutParams = lp
            view.contentDescription = item.description
            check.invalidate()
        }
    }

    /** The running step (highlighted, with its ring and bar), a failed one, or one still to come. */
    private inner class Row {
        val rail = RailView(ctx)
        val title = TextView(ctx).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val percent = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTypeface(typeface, Typeface.BOLD); fontFeatureSettings = "tnum"
        }
        val detail = TextView(ctx).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) }
        val bar = android.widget.ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressDrawable = androidx.appcompat.content.res.AppCompatResources.getDrawable(ctx, R.drawable.setup_bar)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(percent, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
        }
        private val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(head)
            addView(detail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2f) })
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4f)).apply { topMargin = dp(6f) })
        }
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isScreenReaderFocusable = true
            // The node is centred in a rail wide enough for its glow: nothing is cut off (0.5.58 report).
            addView(rail, LinearLayout.LayoutParams(dp(RAIL_DP), ViewGroup.LayoutParams.MATCH_PARENT))
            addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6f) })
        }

        fun bind(item: Item, first: Boolean, hasNext: Boolean) {
            title.text = item.title
            view.contentDescription = item.description
            val lp = (view.layoutParams as? LinearLayout.LayoutParams)
                ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            rail.nodeCenterDp = null
            when (item.state) {
                State.CURRENT, State.FAILED -> {
                    val failed = item.state == State.FAILED
                    val tint = if (failed) warn else accent
                    view.background = GradientDrawable().apply {
                        cornerRadius = dp(16f).toFloat(); setColor(withAlpha(tint, 0.10f)); setStroke(dp(1f), withAlpha(tint, 0.40f))
                    }
                    view.minimumHeight = sdp(54f)
                    view.setPadding(dp(4f), sdp(10f), dp(14f), sdp(10f))
                    lp.topMargin = if (first) 0 else dp(4f)
                    lp.bottomMargin = if (hasNext) dp(4f) else 0
                    rail.node = if (failed) RailView.Node.FAILED else RailView.Node.CURRENT
                    rail.nodeRadius = 10f * (1f + (scale - 1f) * 0.5f)
                    rail.fraction = item.fraction
                    rail.lineIn = RailView.Line.NONE
                    rail.lineOut = RailView.Line.NONE
                    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(16f))
                    title.setTypeface(null, Typeface.BOLD)
                    if (failed) title.setTextColor(warn) else primary?.let { title.setTextColor(it) }
                    title.alpha = 1f
                    percent.visibility = if (!failed && item.fraction != null) View.VISIBLE else View.GONE
                    percent.setTextColor(tint)
                    item.fraction?.let { percent.text = ctx.getString(R.string.setup_percent, (it * 100).toInt()) }
                    detail.text = item.detail.orEmpty()
                    detail.setTextColor(warn)
                    detail.visibility = if (failed && !item.detail.isNullOrBlank()) View.VISIBLE else View.GONE
                    bar.visibility = if (!failed && item.fraction != null) View.VISIBLE else View.GONE
                    item.fraction?.let { bar.progress = (it * 1000).toInt().coerceIn(0, 1000) }
                }
                State.PENDING, State.DONE -> {
                    view.background = null
                    view.minimumHeight = sdp(34f)
                    view.setPadding(dp(4f), sdp(4f), dp(14f), sdp(4f))
                    lp.topMargin = 0
                    lp.bottomMargin = 0
                    rail.node = RailView.Node.PENDING
                    rail.nodeRadius = 6f * (1f + (scale - 1f) * 0.5f)
                    rail.fraction = null
                    rail.lineIn = if (first) RailView.Line.NONE else RailView.Line.DASHED
                    rail.lineOut = if (hasNext) RailView.Line.DASHED else RailView.Line.NONE
                    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14f))
                    title.setTypeface(null, Typeface.NORMAL)
                    primary?.let { title.setTextColor(it) }
                    title.alpha = 0.55f
                    percent.visibility = View.GONE
                    detail.visibility = View.GONE
                    bar.visibility = View.GONE
                }
            }
            view.layoutParams = lp
            rail.invalidate()
        }
    }

    private companion object {
        const val STRIP_DP = 40f
        /** How much of each older card shows above the next one in the folded stack. */
        const val PEEK_DP = 20f
        const val RAIL_DP = 40f
    }
}

/**
 * The left rail of a timeline row: a line in from above, the step's node, and a line on down. Done nodes are
 * filled with a check, the running one is a ring that fills with the step's progress (or turns while it measures
 * nothing) inside a soft glow, steps still to come are hollow, and a failed one is orange with a bar. The node
 * and its glow always fit inside the view.
 */
internal class RailView(context: Context) : android.view.View(context) {
    enum class Node { DONE, CURRENT, PENDING, FAILED, NONE }
    enum class Line { NONE, SOLID, DASHED }

    var node = Node.NONE
        set(value) { field = value; updateSpin() }
    /** The line in from the row above, and the one on down to the row below. */
    var lineIn = Line.NONE
    var lineOut = Line.NONE
    var fraction: Float? = null
        set(value) { field = value; updateSpin() }
    /** The node's radius, in dp (shrunk if the view is too small for it and its glow). */
    var nodeRadius = 10f
    /** How far down the node's centre sits, in dp; null centres it. */
    var nodeCenterDp: Float? = null

    private val density = resources.displayMetrics.density
    private val accent = context.getColor(R.color.oneos_primary_text)
    private val purple = context.getColor(R.color.oneos_purple_text)
    private val warn = context.getColor(R.color.oneos_warn)
    private val trackColor = context.getColor(R.color.oneos_ring_track)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f * density; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = 0xFFFFFFFF.toInt()
    }
    private val dash = DashPathEffect(floatArrayOf(3f * density, 4f * density), 0f)
    private val oval = RectF()
    private val path = Path()
    private var spin = 0f
    private var spinner: ValueAnimator? = null

    private fun updateSpin() {
        val want = node == Node.CURRENT && fraction == null && isAttachedToWindow
        if (want && spinner == null) {
            spinner = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 1100L; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
                addUpdateListener { spin = it.animatedValue as Float; invalidate() }
                start()
            }
        } else if (!want) {
            spinner?.cancel(); spinner = null
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); updateSpin() }
    override fun onDetachedFromWindow() { spinner?.cancel(); spinner = null; super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val glow = if (node == Node.CURRENT) 4f * density else 0f
        // Never larger than the view allows, glow included.
        val r = minOf(nodeRadius * density, width / 2f - glow - density, height / 2f - glow - density).coerceAtLeast(2f * density)
        val cy = (nodeCenterDp?.let { it * density } ?: (height / 2f)).coerceIn(r + glow, height - r - glow)
        val gap = 4f * density
        drawLine(canvas, lineIn, cx, 0f, cy - r - gap)
        drawLine(canvas, lineOut, cx, cy + r + gap, height.toFloat())
        when (node) {
            Node.DONE -> {
                fill.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, accent, purple, Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, r, fill)
                fill.shader = null
                mark.strokeWidth = maxOf(1.4f * density, r * 0.22f)
                path.reset()
                path.moveTo(cx - r * 0.42f, cy + r * 0.02f)
                path.lineTo(cx - r * 0.1f, cy + r * 0.34f)
                path.lineTo(cx + r * 0.45f, cy - r * 0.3f)
                canvas.drawPath(path, mark)
            }
            Node.CURRENT -> {
                fill.color = (accent and 0x00FFFFFF) or (0x2E shl 24)
                canvas.drawCircle(cx, cy, r + glow, fill)
                stroke.strokeWidth = 2.5f * density
                stroke.color = trackColor
                stroke.shader = null
                val inset = 1.25f * density
                oval.set(cx - r + inset, cy - r + inset, cx + r - inset, cy + r - inset)
                canvas.drawArc(oval, 0f, 360f, false, stroke)
                stroke.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, accent, purple, Shader.TileMode.CLAMP)
                val f = fraction
                if (f != null) canvas.drawArc(oval, -90f, (f * 360f).coerceIn(6f, 360f), false, stroke)
                else canvas.drawArc(oval, spin - 90f, 100f, false, stroke)
                stroke.shader = null
                fill.color = accent
                canvas.drawCircle(cx, cy, r * 0.3f, fill)
            }
            Node.PENDING -> {
                stroke.strokeWidth = 2f * density
                stroke.color = trackColor
                stroke.shader = null
                canvas.drawCircle(cx, cy, r, stroke)
            }
            Node.FAILED -> {
                fill.color = warn
                canvas.drawCircle(cx, cy, r, fill)
                mark.strokeWidth = 2.2f * density
                canvas.drawLine(cx, cy - r * 0.45f, cx, cy + r * 0.12f, mark)
                canvas.drawPoint(cx, cy + r * 0.42f, mark)
            }
            Node.NONE -> Unit
        }
    }

    private fun drawLine(canvas: Canvas, kind: Line, x: Float, from: Float, to: Float) {
        if (kind == Line.NONE || to <= from) return
        line.pathEffect = if (kind == Line.DASHED) dash else null
        line.color = if (kind == Line.DASHED) trackColor else accent
        canvas.drawLine(x, from, x, to, line)
    }
}
