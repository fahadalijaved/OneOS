package com.fahadali.oneos.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.Level

/**
 * The pieces of a system's page (0.5.58), in the look of the refreshed setup screen: bold small section
 * headers, round tinted icon badges on rows, a readiness summary with a status node, check tiles with a
 * coloured icon, and a tinted note for warnings.
 */
internal object SystemPage {
    private fun dp(ctx: Context, v: Float) = (v * ctx.resources.displayMetrics.density).toInt()

    private fun primaryText(ctx: Context): ColorStateList? = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary)).let {
        val c = it.getColorStateList(0); it.recycle(); c
    }

    fun withAlpha(color: Int, alpha: Float) = (color and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24)

    /** The colour that says a level: green ready, orange warning, red blocked, blue otherwise. */
    fun levelColor(ctx: Context, level: Level?): Int = when (level) {
        Level.OK -> ctx.getColor(R.color.oneos_ok)
        Level.WARN -> ctx.getColor(R.color.oneos_warn)
        Level.BLOCK -> ctx.getColor(R.color.oneos_block)
        else -> ctx.getColor(R.color.oneos_primary_text)
    }

    /** A section header like the setup screen's "Steps". */
    fun header(parent: LinearLayout, title: CharSequence) {
        val ctx = parent.context
        parent.addView(TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ctx.getColor(R.color.preboot_secondary))
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(ctx, 14f); topMargin = dp(ctx, if (parent.childCount > 0) 22f else 4f); bottomMargin = dp(ctx, 8f)
        })
    }

    /** A row icon in a round badge tinted with [color]. */
    fun badge(ctx: Context, @DrawableRes icon: Int, color: Int): Drawable {
        val size = dp(ctx, 38f)
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(withAlpha(color, 0.16f))
            setSize(size, size)
        }
        val glyph = androidx.appcompat.content.res.AppCompatResources.getDrawable(ctx, icon)!!.mutate().apply { setTint(color) }
        return LayerDrawable(arrayOf(circle, glyph)).apply {
            val inset = dp(ctx, 9f)
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    /** What the readiness summary says. */
    enum class Status { READY, CHECKING, UPDATE, ATTENTION, BLOCKED }

    /**
     * The summary at the top of the checks: a status node (a gradient check when ready, a turning ring while
     * checking, orange or red when something needs doing), a title and its line, and "3/4" on the right.
     */
    fun status(parent: LinearLayout, status: Status, title: CharSequence, line: CharSequence?, passed: Int, total: Int) {
        val ctx = parent.context
        val color = when (status) {
            Status.READY -> ctx.getColor(R.color.oneos_ok)
            Status.CHECKING, Status.UPDATE -> ctx.getColor(R.color.oneos_primary_text)
            Status.ATTENTION -> ctx.getColor(R.color.oneos_warn)
            Status.BLOCKED -> ctx.getColor(R.color.oneos_block)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(ctx, 18f).toFloat()
                setColor(withAlpha(color, 0.10f))
                setStroke(dp(ctx, 1f), withAlpha(color, 0.35f))
            }
            setPadding(dp(ctx, 10f), dp(ctx, 14f), dp(ctx, 16f), dp(ctx, 14f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = listOfNotNull(title, line).joinToString(". ")
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val node = RailView(ctx).apply {
            nodeRadius = 15f
            node = when (status) {
                Status.READY -> RailView.Node.DONE
                Status.CHECKING -> RailView.Node.CURRENT
                Status.UPDATE -> RailView.Node.CURRENT.also { fraction = 1f }
                Status.ATTENTION, Status.BLOCKED -> RailView.Node.FAILED
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(node, LinearLayout.LayoutParams(dp(ctx, 46f), dp(ctx, 46f)))
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        texts.addView(TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
            primaryText(ctx)?.let { setTextColor(it) }
        })
        if (!line.isNullOrBlank()) texts.addView(TextView(ctx).apply {
            text = line
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(if (status == Status.READY) ctx.getColor(R.color.preboot_secondary) else color)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, 2f) })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(ctx, 10f) })
        if (total > 0 && status != Status.CHECKING) row.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.system_page_passed, passed, total)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color)
            fontFeatureSettings = "tnum"
            background = GradientDrawable().apply { cornerRadius = dp(ctx, 12f).toFloat(); setColor(withAlpha(color, 0.16f)) }
            setPadding(dp(ctx, 10f), dp(ctx, 4f), dp(ctx, 10f), dp(ctx, 4f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(ctx, 8f) })
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** One check tile: its icon in a badge of its level's colour, the check's name small, its value bold. */
    fun tile(ctx: Context, @DrawableRes icon: Int, label: CharSequence, value: CharSequence, level: Level): View {
        val color = levelColor(ctx, level.takeIf { it != Level.INFO })
        val attention = level == Level.WARN || level == Level.BLOCK
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(ctx, 104f)
            setPadding(dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 12f), dp(ctx, 14f))
            background = GradientDrawable().apply {
                cornerRadius = dp(ctx, 16f).toFloat()
                setColor(ctx.getColor(R.color.oneos_check_surface))
                if (attention) setStroke(dp(ctx, 1.5f), withAlpha(color, 0.7f))
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "$label: $value"
            val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(ImageView(ctx).apply {
                setImageDrawable(badge(ctx, icon, color))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(ctx, 34f), dp(ctx, 34f)))
            top.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            // A dot in the corner: the check's state at a glance.
            top.addView(View(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (level == Level.INFO) withAlpha(color, 0.4f) else color) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(ctx, 8f), dp(ctx, 8f)))
            addView(top)
            addView(TextView(ctx).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ctx.getColor(R.color.preboot_secondary))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, 12f) })
            addView(TextView(ctx).apply {
                text = value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, Typeface.BOLD)
                if (attention) setTextColor(color) else primaryText(ctx)?.let { setTextColor(it) }
                maxLines = 2
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, 2f) })
        }
    }

    /** A tinted note inside a card (for a warning that is not a setting). */
    fun note(card: LinearLayout, @DrawableRes icon: Int, title: CharSequence, line: CharSequence, color: Int) {
        val ctx = card.context
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = dp(ctx, 14f).toFloat(); setColor(withAlpha(color, 0.10f)) }
            setPadding(dp(ctx, 12f), dp(ctx, 12f), dp(ctx, 14f), dp(ctx, 12f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "$title. $line"
        }
        box.addView(ImageView(ctx).apply {
            setImageDrawable(androidx.appcompat.content.res.AppCompatResources.getDrawable(ctx, icon)?.mutate()?.apply { setTint(color) })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(ctx, 22f), dp(ctx, 22f)).apply { topMargin = dp(ctx, 1f) })
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        texts.addView(TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color)
        })
        texts.addView(TextView(ctx).apply {
            text = line
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ctx.getColor(R.color.preboot_secondary))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, 2f) })
        box.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(ctx, 12f) })
        card.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(ctx, 14f), dp(ctx, 8f), dp(ctx, 14f), dp(ctx, 10f))
        })
    }
}
