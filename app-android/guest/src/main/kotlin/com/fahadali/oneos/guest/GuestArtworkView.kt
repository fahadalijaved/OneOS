package com.fahadali.oneos.guest

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View

/**
 * The Guest app's hero (0.5.57): one OneOS card for every system. Up to 0.5.56 each system had its own picture,
 * chosen from the image's name, and a system without one showed ColorOS's (owner: "rather than having ColorOS or
 * waeva hero in guest app where we keep forgetting new OS'es hero card, let's just have a OneOS styled Guest
 * HeroCard only"). Drawn here: OneOS's blue-to-purple (the Home hero's two phones), the OneOS mark, "OneOS",
 * the system's own name and one line under it. Decorative for TalkBack: the title above already says where you are.
 */
class GuestArtworkView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private var system: String? = null
    private val density = resources.displayMetrics.density
    private val scaled = resources.displayMetrics.scaledDensity
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val overline = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD9FFFFFF.toInt()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.12f
        textAlign = Paint.Align.CENTER
    }
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val line = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xC7FFFFFF.toInt()
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setBackgroundResource(R.drawable.catalog_card_bg)
        clipToOutline = true
    }

    fun bind(image: String?) {
        if (system == image) return
        system = image
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fill.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(BLUE, BLUE_DEEP, PURPLE), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
        val r = maxOf(w, h) * .55f
        glow.shader = RadialGradient(w * .82f, h * .12f, r, 0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.drawRect(0f, 0f, w, h, fill)
        canvas.drawRect(0f, 0f, w, h, glow)
        val name = system ?: context.getString(R.string.guest_hero_other)
        if (w / h > 1.6f) drawRow(canvas, w, h, name) else drawColumn(canvas, w, h, name)
    }

    /** The phone's card (0.5.57, owner: "That card takes too much space"): a short row, the mark at the start. */
    private fun drawRow(canvas: Canvas, w: Float, h: Float, name: String) {
        val size = minOf(64 * density, h * .52f)
        val pad = 22 * density
        val start = pad + size + 18 * density
        val maxWidth = w - start - pad
        overline.textSize = 12 * scaled
        line.textSize = 14 * scaled
        fitTitle(name, maxWidth, 26f)
        val shown = TextUtils.ellipsize(name, title, maxWidth, TextUtils.TruncateAt.END).toString()
        val gap1 = 4 * density
        val gap2 = 4 * density
        val block = overline.textSize + gap1 + title.textSize + gap2 + line.textSize
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        drawMark(canvas, if (rtl) w - pad - size else pad, (h - size) / 2f, size)
        val x = if (rtl) w - start else start
        val align = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT
        overline.textAlign = align; title.textAlign = align; line.textAlign = align
        var y = (h - block) / 2f
        canvas.drawText(context.getString(R.string.guest_hero_overline), x, y + overline.textSize * .8f, overline)
        y += overline.textSize + gap1
        canvas.drawText(shown, x, y + title.textSize * .8f, title)
        y += title.textSize + gap2
        canvas.drawText(context.getString(R.string.guest_hero_line), x, y + line.textSize * .8f, line)
    }

    /** The wide screen's side pane: the same card, centred in a tall column. */
    private fun drawColumn(canvas: Canvas, w: Float, h: Float, name: String) {
        val size = minOf(96 * density, h * .30f, w * .32f)
        overline.textSize = 13 * scaled
        line.textSize = 15 * scaled
        val maxWidth = w - 48 * density
        fitTitle(name, maxWidth, 34f)
        val shown = TextUtils.ellipsize(name, title, maxWidth, TextUtils.TruncateAt.END).toString()
        overline.textAlign = Paint.Align.CENTER; title.textAlign = Paint.Align.CENTER; line.textAlign = Paint.Align.CENTER
        val gap1 = 20 * density
        val gap2 = 6 * density
        val gap3 = 8 * density
        val block = size + gap1 + overline.textSize + gap2 + title.textSize + gap3 + line.textSize
        var y = (h - block) / 2f
        drawMark(canvas, (w - size) / 2f, y, size)
        y += size + gap1
        canvas.drawText(context.getString(R.string.guest_hero_overline), w / 2f, y + overline.textSize * .8f, overline)
        y += overline.textSize + gap2
        canvas.drawText(shown, w / 2f, y + title.textSize * .8f, title)
        y += title.textSize + gap3
        canvas.drawText(context.getString(R.string.guest_hero_line), w / 2f, y + line.textSize * .8f, line)
    }

    private fun fitTitle(name: String, maxWidth: Float, sp: Float) {
        var size = sp * scaled
        title.textSize = size
        while (title.measureText(name) > maxWidth && size > 18 * scaled) {
            size -= scaled
            title.textSize = size
        }
    }

    /** The OneOS mark (ic_oneos_mark: two rounded phones on a rounded square), white on the card. */
    private fun drawMark(canvas: Canvas, left: Float, top: Float, size: Float) {
        val s = size / 108f
        fun round(l: Float, t: Float, r: Float, b: Float, radius: Float, alpha: Int) {
            mark.color = 0xFFFFFF or (alpha shl 24)
            rect.set(left + l * s, top + t * s, left + r * s, top + b * s)
            canvas.drawRoundRect(rect, radius * s, radius * s, mark)
        }
        round(0f, 0f, 108f, 108f, 30f, 0x2E)
        round(46f, 26f, 78f, 80f, 8f, 0x8C)
        round(30f, 30f, 62f, 84f, 8f, 0xFF)
    }

    private companion object {
        const val BLUE = 0xFF2F6FE0.toInt()
        const val BLUE_DEEP = 0xFF1C5FD6.toInt()
        const val PURPLE = 0xFF5B3FCB.toInt()
    }
}
