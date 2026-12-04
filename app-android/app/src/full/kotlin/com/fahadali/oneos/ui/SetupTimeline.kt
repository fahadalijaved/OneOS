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
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.fahadali.oneos.R

/**
 * The setup's steps as a timeline (0.5.58). Finished steps fold into a stacked deck at the top ("3 steps done"),
 * which opens with a tap to list each one and how long it took; the running step is a highlighted card with its
 * ring, state and a thin bar; the steps still to come hang below it from a dashed rail. When a step finishes it
 * slides up into the deck and the next one opens out, animated.
 */
internal class SetupTimeline(private val host: LinearLayout) {
    enum class State { DONE, CURRENT, PENDING, FAILED }

    data class Item(
        val title: String,
        val state: State,
        val visible: Boolean = true,
        /** The line under the running or failed step (its state, or the reason it stopped). */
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
    private val accent = ctx.getColor(R.color.oneos_primary_text)
    private val ok = ctx.getColor(R.color.oneos_ok)
    private val warn = ctx.getColor(R.color.oneos_warn)
    private val track = ctx.getColor(R.color.oneos_ring_track)
    private val tile = ctx.getColor(R.color.oneos_tile_bg)
    private val secondary = ctx.getColor(R.color.oneos_text_secondary)
    private val primary: ColorStateList? = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary)).let {
        val c = it.getColorStateList(0); it.recycle(); c
    }

    private val deck = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val deckStack = FrameLayout(ctx)
    private val deckLayers = listOf(View(ctx), View(ctx))
    private val deckHeader = LinearLayout(ctx)
    private val deckTitle = TextView(ctx)
    private val deckSub = TextView(ctx)
    private val deckTime = TextView(ctx)
    private val deckChevron = ChevronView(ctx)
    private val deckList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val main = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private val doneRows = mutableListOf<DoneRow>()
    private val mainRows = mutableListOf<MainRow>()
    private var open = false
    private var lastShape: List<Any>? = null
    private var lastItems: List<Item> = emptyList()

    init {
        host.removeAllViews()
        host.setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
        buildDeck()
        host.addView(deck, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        host.addView(main, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** The row a step shows in now (for keeping the running step in view). */
    fun rowView(index: Int): View? {
        val item = lastItems.getOrNull(index) ?: return null
        return if (item.state == State.DONE) (if (open) doneRows.getOrNull(index)?.view else deckStack) else mainRows.getOrNull(index)?.view
    }

    fun update(items: List<Item>) {
        while (doneRows.size < items.size) doneRows += DoneRow().also { deckList.addView(it.view) }
        while (mainRows.size < items.size) mainRows += MainRow().also { main.addView(it.view) }
        // Animate only when steps move between groups, not on every new number.
        val shape = items.map { it.state to it.visible } + open
        if (lastShape != null && shape != lastShape && host.isLaidOut) {
            TransitionManager.beginDelayedTransition(host, AutoTransition().setDuration(340L))
        }
        lastShape = shape
        lastItems = items

        val done = items.withIndex().filter { it.value.visible && it.value.state == State.DONE }
        val shownMain = items.withIndex().filter { it.value.visible && it.value.state != State.DONE }
        items.forEachIndexed { i, item ->
            val d = doneRows[i]
            val isDone = item.visible && item.state == State.DONE
            d.view.visibility = if (isDone) View.VISIBLE else View.GONE
            if (isDone) {
                val pos = done.indexOfFirst { it.index == i }
                d.bind(item, first = pos == 0, last = pos == done.lastIndex)
            }
            val m = mainRows[i]
            val inMain = item.visible && item.state != State.DONE
            m.view.visibility = if (inMain) View.VISIBLE else View.GONE
            if (inMain) {
                val pos = shownMain.indexOfFirst { it.index == i }
                val next = shownMain.getOrNull(pos + 1)?.value
                m.bind(item, first = pos == 0, hasNext = next != null)
            }
        }

        deck.visibility = if (done.isEmpty()) View.GONE else View.VISIBLE
        if (done.isNotEmpty()) {
            val n = done.size
            deckTitle.text = ctx.resources.getQuantityString(R.plurals.setup_deck_title, n, n)
            deckSub.text = ctx.getString(R.string.setup_deck_last, done.last().value.title)
            val total = done.mapNotNull { it.value.tookMs }.takeIf { it.isNotEmpty() }?.sum()
            deckTime.text = total?.let { com.fahadali.oneos.core.model.OverallProgress.elapsedText(it / 1000) }.orEmpty()
            deckHeader.contentDescription = deckTitle.text.toString() + ". " + deckSub.text + ". " +
                ctx.getString(if (open) R.string.setup_deck_hide else R.string.setup_deck_show)
        }
        deckList.visibility = if (open) View.VISIBLE else View.GONE
        deckLayers.forEachIndexed { i, layer -> layer.visibility = if (!open && done.size > i + 1) View.VISIBLE else View.GONE }
        deckChevron.setOpen(open, animate = host.isLaidOut)
    }

    private fun toggle() {
        open = !open
        update(lastItems)
    }

    private fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        cornerRadius = radius * density
        setColor(color)
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

    private fun withAlpha(color: Int, alpha: Float) = (color and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24)

    private fun text(size: Float, bold: Boolean = false, color: ColorStateList? = primary) = TextView(ctx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        color?.let { setTextColor(it) }
        fontFeatureSettings = "tnum"
    }

    /** The deck of finished steps: a card with two edges peeking out below it while it is closed. */
    private fun buildDeck() {
        deckLayers.forEachIndexed { i, layer ->
            layer.background = rounded(withAlpha(tile, if (i == 0) 0.75f else 0.45f), 16f)
            deckStack.addView(layer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60f)).apply {
                topMargin = dp(6f + 5f * i); leftMargin = dp(10f + 10f * i); rightMargin = dp(10f + 10f * i)
            })
        }
        deckLayers.reversed().forEach { it.bringToFront() }
        deckHeader.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(tile, 16f)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            isClickable = true
            isFocusable = true
            foreground = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).let { a ->
                val d = a.getDrawable(0); a.recycle(); d
            }
            setOnClickListener { toggle() }
            val badge = RailView(ctx).apply { node = RailView.Node.DONE; nodeRadius = 12f }
            addView(badge, LinearLayout.LayoutParams(dp(28f), dp(28f)))
            val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            deckTitle.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setTypeface(typeface, android.graphics.Typeface.BOLD); primary?.let { setTextColor(it) } }
            deckSub.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(secondary); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            texts.addView(deckTitle)
            texts.addView(deckSub)
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12f) })
            deckTime.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(ok); fontFeatureSettings = "tnum" }
            addView(deckTime, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
            addView(deckChevron, LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginStart = dp(6f) })
        }
        deckStack.addView(deckHeader, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10f)
        })
        deck.addView(deckStack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        deckList.setPadding(dp(4f), 0, 0, dp(8f))
        deck.addView(deckList, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** A finished step inside the open deck: small check, its name, and how long it took. */
    private inner class DoneRow {
        val rail = RailView(ctx).apply { nodeRadius = 8f; nodeCenterDp = 20f }
        val title = text(14f)
        val took = text(12f, color = ColorStateList.valueOf(secondary))
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            minimumHeight = dp(40f)
            isScreenReaderFocusable = true
            addView(rail, LinearLayout.LayoutParams(dp(36f), ViewGroup.LayoutParams.MATCH_PARENT))
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f); topMargin = dp(10f) })
            addView(took, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(11f); marginEnd = dp(4f) })
        }

        fun bind(item: Item, first: Boolean, last: Boolean) {
            rail.node = RailView.Node.DONE
            rail.lineIn = if (first) RailView.Line.NONE else RailView.Line.SOLID
            rail.lineOut = if (last) RailView.Line.NONE else RailView.Line.SOLID
            title.text = item.title
            title.alpha = 0.85f
            took.text = item.took.orEmpty()
            view.contentDescription = item.description
            rail.invalidate()
        }
    }

    /** The running step (a highlighted card), a failed one, or one still to come (on the dashed rail). */
    private inner class MainRow {
        val rail = RailView(ctx)
        val title = text(16f)
        val detail = text(13f, color = ColorStateList.valueOf(secondary))
        val bar = android.widget.ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressDrawable = androidx.appcompat.content.res.AppCompatResources.getDrawable(ctx, R.drawable.setup_bar)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(detail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2f) })
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4f)).apply { topMargin = dp(10f) })
        }
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            isScreenReaderFocusable = true
            addView(rail, LinearLayout.LayoutParams(dp(36f), ViewGroup.LayoutParams.MATCH_PARENT))
            addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f) })
        }

        fun bind(item: Item, first: Boolean, hasNext: Boolean) {
            title.text = item.title
            view.contentDescription = item.description
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
            when (item.state) {
                State.CURRENT, State.FAILED -> {
                    val failed = item.state == State.FAILED
                    val tint = if (failed) warn else accent
                    view.background = rounded(withAlpha(tint, 0.10f), 18f, dp(1f), withAlpha(tint, 0.38f))
                    view.setPadding(dp(8f), dp(14f), dp(14f), dp(14f))
                    lp?.topMargin = if (first) 0 else dp(4f)
                    lp?.bottomMargin = if (hasNext) dp(6f) else 0
                    rail.node = if (failed) RailView.Node.FAILED else RailView.Node.CURRENT
                    rail.nodeRadius = 13f
                    rail.nodeCenterDp = 14f
                    rail.fraction = item.fraction
                    rail.lineIn = RailView.Line.NONE
                    rail.lineOut = RailView.Line.NONE
                    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    title.setTypeface(null, android.graphics.Typeface.BOLD)
                    title.setTextColor(if (failed) ColorStateList.valueOf(warn) else primary ?: ColorStateList.valueOf(accent))
                    title.alpha = 1f
                    detail.text = item.detail.orEmpty()
                    detail.visibility = if (item.detail.isNullOrBlank()) View.GONE else View.VISIBLE
                    detail.setTextColor(if (failed) warn else accent)
                    bar.visibility = if (!failed && item.fraction != null) View.VISIBLE else View.GONE
                    item.fraction?.let { bar.progress = (it * 1000).toInt().coerceIn(0, 1000) }
                }
                State.PENDING, State.DONE -> {
                    view.background = null
                    view.setPadding(dp(8f), dp(10f), dp(14f), dp(10f))
                    lp?.topMargin = 0
                    lp?.bottomMargin = 0
                    rail.node = RailView.Node.PENDING
                    rail.nodeRadius = 7f
                    rail.nodeCenterDp = 12f
                    rail.fraction = null
                    rail.lineIn = if (first) RailView.Line.NONE else RailView.Line.DASHED
                    rail.lineOut = if (hasNext) RailView.Line.DASHED else RailView.Line.NONE
                    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    title.setTypeface(null, android.graphics.Typeface.NORMAL)
                    primary?.let { title.setTextColor(it) }
                    title.alpha = 0.55f
                    detail.visibility = View.GONE
                    bar.visibility = View.GONE
                }
            }
            lp?.let { view.layoutParams = it }
            rail.invalidate()
        }
    }

    /** The open/close arrow of the deck. */
    private inner class ChevronView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2f * density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            color = secondary
        }
        private val path = Path()
        fun setOpen(open: Boolean, animate: Boolean) {
            val to = if (open) 180f else 0f
            if (animate) animate().rotation(to).setDuration(260L).start() else rotation = to
        }
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            path.reset()
            path.moveTo(w * 0.28f, h * 0.40f); path.lineTo(w * 0.5f, h * 0.62f); path.lineTo(w * 0.72f, h * 0.40f)
            canvas.drawPath(path, paint)
        }
    }
}

/**
 * The left rail of a timeline row: a line in from above, the step's node, and a line on down. Done nodes are
 * filled with a check, the running one is a ring that fills with the step's progress (or turns while it measures
 * nothing) inside a soft glow, steps still to come are hollow, and a failed one is orange with a bar.
 */
internal class RailView(context: Context) : View(context) {
    enum class Node { DONE, CURRENT, PENDING, FAILED, NONE }
    enum class Line { NONE, SOLID, DASHED }

    var node = Node.NONE
        set(value) { field = value; updateSpin() }
    /** The line in from the row above, and the one on down to the row below. */
    var lineIn = Line.NONE
    var lineOut = Line.NONE
    var fraction: Float? = null
        set(value) { field = value; updateSpin() }
    /** The node's radius, in dp. */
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
        val cy = nodeCenterDp?.let { it * density } ?: (height / 2f)
        val r = nodeRadius * density
        val gap = 4f * density
        drawLine(canvas, lineIn, cx, 0f, cy - r - gap)
        drawLine(canvas, lineOut, cx, cy + r + gap, height.toFloat())
        when (node) {
            Node.DONE -> {
                fill.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, accent, purple, Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, r, fill)
                fill.shader = null
                mark.strokeWidth = maxOf(1.6f * density, r * 0.22f)
                path.reset()
                path.moveTo(cx - r * 0.42f, cy + r * 0.02f)
                path.lineTo(cx - r * 0.1f, cy + r * 0.34f)
                path.lineTo(cx + r * 0.45f, cy - r * 0.3f)
                canvas.drawPath(path, mark)
            }
            Node.CURRENT -> {
                fill.color = (accent and 0x00FFFFFF) or (0x2E shl 24)
                canvas.drawCircle(cx, cy, r + 5f * density, fill)
                stroke.strokeWidth = 3f * density
                stroke.color = trackColor
                stroke.shader = null
                oval.set(cx - r + 1.5f * density, cy - r + 1.5f * density, cx + r - 1.5f * density, cy + r - 1.5f * density)
                canvas.drawArc(oval, 0f, 360f, false, stroke)
                stroke.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, accent, purple, Shader.TileMode.CLAMP)
                val f = fraction
                if (f != null) canvas.drawArc(oval, -90f, (f * 360f).coerceIn(6f, 360f), false, stroke)
                else canvas.drawArc(oval, spin - 90f, 100f, false, stroke)
                stroke.shader = null
                fill.color = accent
                canvas.drawCircle(cx, cy, r * 0.28f, fill)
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
                mark.strokeWidth = 2.4f * density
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
