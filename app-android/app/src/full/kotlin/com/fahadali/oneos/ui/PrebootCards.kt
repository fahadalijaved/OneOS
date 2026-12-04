package com.fahadali.oneos.ui

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.fahadali.oneos.R
import dev.oneuiproject.oneui.widget.CardItemView

/** Figma's grouped pre-boot cards, built from the existing SESL components. */
internal object PrebootCards {
    fun section(parent: LinearLayout, title: String? = null, gap: Boolean = parent.childCount > 0): LinearLayout {
        val ctx = parent.context
        // 0.5.58: a bold small header like the setup screen's "Steps" (was the SESL settings category).
        if (title != null) SystemPage.header(parent, title)
        return Cards.section(parent, null, rows = true, gapAbove = false).apply {
            setBackgroundColor(ctx.getColor(R.color.preboot_card))
            if (title == null && gap) (layoutParams as ViewGroup.MarginLayoutParams).topMargin = dp(this, 20)
        }
    }
    fun row(card: LinearLayout, title: CharSequence, summary: CharSequence? = null, chevron: Boolean = false,
        enabled: Boolean = true, @androidx.annotation.DrawableRes icon: Int = 0, iconColor: Int? = null,
        onClick: ((View) -> Unit)? = null): View =
        Cards.row(card, 0, title, summary, onClick).also { view ->
            val item = view as CardItemView
            // 0.5.58: the row's icon in a round tinted badge.
            if (icon != 0) item.icon = SystemPage.badge(view.context, icon, iconColor ?: view.context.getColor(R.color.oneos_primary_text))
            item.minimumHeight = dp(view, if (summary.isNullOrBlank()) 52 else 73)
            item.getTitleView().textSize = 18f
            item.getSummaryView().apply { textSize = 14f; setTextColor(context.getColor(R.color.preboot_secondary)) }
            view.isEnabled = enabled
            if (chevron) Cards.setRowEnd(view, dev.oneuiproject.oneui.R.drawable.ic_oui_keyboard_arrow_right)
        }
    fun dp(view: View, value: Int): Int = (value * view.resources.displayMetrics.density + .5f).toInt()
}
