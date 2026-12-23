package com.fahadali.oneos.shared

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import dev.oneuiproject.oneui.widget.RoundedLinearLayout
import dev.oneuiproject.oneui.widget.SwitchItemView

/** Shared SESL card: compact information, independent switch, status badges and quick actions. */
object ModuleCards {
    data class QuickAction(
        val label: String,
        val primary: Boolean = false,
        val destructive: Boolean = false,
        val enabled: Boolean = true,
        val onClick: () -> Unit,
    )

    private fun dp(ctx: Context, n: Int) = (n * ctx.resources.displayMetrics.density + .5f).toInt()

    private fun attrColor(ctx: Context, attr: Int, fallback: Int): Int {
        val tv = TypedValue()
        if (!ctx.theme.resolveAttribute(attr, tv, true)) return fallback
        return when {
            tv.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT -> tv.data
            tv.resourceId != 0 -> runCatching { ctx.getColor(tv.resourceId) }.getOrDefault(fallback)
            else -> fallback
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun pillBackground(fill: Int, ripple: Int, radius: Float, strokeColor: Int = 0, strokeWidth: Int = 0): RippleDrawable {
        val shape = GradientDrawable().apply {
            cornerRadius = radius
            setColor(fill)
            if (strokeColor != 0 && strokeWidth > 0) setStroke(strokeWidth, strokeColor)
        }
        val mask = GradientDrawable().apply {
            cornerRadius = radius
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(ripple), shape, mask)
    }

    private fun buildPillButton(ctx: Context, action: QuickAction, enabled: Boolean, radius: Float): TextView {
        val primaryColor = attrColor(ctx, androidx.appcompat.R.attr.colorPrimary, 0xFF387AFF.toInt())
        val errorColor = attrColor(ctx, android.R.attr.colorError, 0xFFD93025.toInt())
        val (bg, fg, ripple) = when {
            action.primary -> Triple(primaryColor, Color.WHITE, 0x33FFFFFF)
            action.destructive -> Triple(withAlpha(errorColor, 0x1E), errorColor, withAlpha(errorColor, 0x33))
            else -> Triple(withAlpha(primaryColor, 0x1A), primaryColor, withAlpha(primaryColor, 0x33))
        }
        val active = enabled && action.enabled
        return TextView(ctx).apply {
            text = action.label
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(fg)
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 32)
            setPadding(dp(ctx, 14), dp(ctx, 6), dp(ctx, 14), dp(ctx, 6))
            background = pillBackground(bg, ripple, radius)
            isEnabled = active
            isClickable = active
            isFocusable = active
            alpha = if (active) 1f else 0.45f
            if (active) setOnClickListener { action.onClick() }
        }
    }

    fun formatDisabledReason(context: Context, raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        Regex("""^Its installer failed \(exit ([0-9]+)\)""").find(trimmed)?.let { m ->
            return context.sharedText("module_reason_installer_failed", m.groupValues[1])
        }
        if (trimmed.startsWith("Needs SELinux policy changes")) {
            return context.sharedText("module_reason_selinux")
        }
        return trimmed
    }

    fun add(
        parent: LinearLayout,
        name: String,
        description: String?,
        checked: Boolean,
        enabled: Boolean,
        color: Int,
        version: String = "",
        author: String = "",
        status: String? = null,
        toggleEnabled: Boolean = true,
        options: List<Pair<String, () -> Unit>> = emptyList(),
        disabledReason: String? = null,
        statusError: Boolean = false,
        quickActions: List<QuickAction> = emptyList(),
        reasonActionLabel: String? = null,
        onReasonClick: (() -> Unit)? = null,
        onCardClick: (() -> Unit)? = null,
        onToggle: (Boolean) -> Unit,
    ): View {
        val ctx = parent.context
        val primaryColor = attrColor(ctx, androidx.appcompat.R.attr.colorPrimary, 0xFF387AFF.toInt())
        val errorColor = attrColor(ctx, android.R.attr.colorError, 0xFFD93025.toInt())

        val card = RoundedLinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color)
            roundedCorners = androidx.appcompat.util.SeslRoundedCorner.ROUNDED_CORNER_ALL
            val value = TypedValue()
            ctx.theme.resolveAttribute(androidx.appcompat.R.attr.roundedCornerColor, value, true)
            roundedCornersColor = value.data
            fillHorizontalPadding = false
        }
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { if (parent.childCount > 0) topMargin = dp(ctx, 12) })

        val meta = listOfNotNull(
            version.takeIf { it.isNotBlank() }?.let { ctx.sharedText("module_version", it) },
            author.takeIf { it.isNotBlank() }?.let { ctx.sharedText("module_author", it) },
        ).joinToString(" · ")
        val summary = listOfNotNull(
            description?.takeIf { it.isNotBlank() },
            meta.takeIf { it.isNotBlank() },
        ).joinToString("\n")

        val row = SwitchItemView(ctx).apply {
            title = name
            summaryOn = summary
            summaryOff = summary
            showTopDivider = false
            showBottomDivider = false
            separateSwitch = true
            isChecked = checked
            isEnabled = enabled
            setSwitchEnabled(enabled && toggleEnabled)
            findViewById<View>(dev.oneuiproject.oneui.design.R.id.vertical_divider).visibility = View.GONE
            findViewById<TextView>(dev.oneuiproject.oneui.design.R.id.switch_card_title).textSize = 18f
            findViewById<TextView>(dev.oneuiproject.oneui.design.R.id.switch_card_summary)?.apply {
                textSize = 13.5f
                maxLines = Int.MAX_VALUE
                ellipsize = null
                setLineSpacing(dp(ctx, 2).toFloat(), 1f)
            }
            val content = findViewById<View>(dev.oneuiproject.oneui.design.R.id.content_frame)
            content.setOnClickListener { if (onCardClick != null) onCardClick() }
            if (options.isNotEmpty()) {
                content.setOnLongClickListener { anchor ->
                    if (!enabled) return@setOnLongClickListener false
                    PopupMenu(ctx, anchor, Gravity.END).apply {
                        options.forEachIndexed { index, option ->
                            val uninstall = ctx.sharedText("module_uninstall", "").trim()
                            val label = if (uninstall.isNotEmpty() && option.first.startsWith(uninstall)) {
                                SpannableString(option.first).apply {
                                    setSpan(ForegroundColorSpan(errorColor), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                }
                            } else option.first
                            menu.add(0, index, index, label)
                        }
                        setOnMenuItemClickListener { item -> options[item.itemId].second(); true }
                        show()
                    }
                    true
                }
            }
            onCheckedChangedListener = { _, value -> onToggle(value) }
        }
        card.addView(row, LinearLayout.LayoutParams(-1, -2))

        val hasStatus = !status.isNullOrBlank()
        val hasReason = !disabledReason.isNullOrBlank()
        val hasActions = quickActions.isNotEmpty()

        if (hasStatus) {
            card.addView(TextView(ctx).apply {
                text = status
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (statusError) errorColor else primaryColor)
                setPadding(dp(ctx, 24), 0, dp(ctx, 24), if (hasReason || hasActions) dp(ctx, 8) else dp(ctx, 14))
            }, LinearLayout.LayoutParams(-1, -2))
        }

        if (hasReason) {
            val clickableReason = enabled && onReasonClick != null
            val radius = dp(ctx, 10).toFloat()
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = if (clickableReason) {
                    pillBackground(withAlpha(errorColor, 0x1A), withAlpha(errorColor, 0x33), radius)
                } else {
                    GradientDrawable().apply {
                        cornerRadius = radius
                        setColor(withAlpha(errorColor, 0x1A))
                    }
                }
                setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8))
                if (clickableReason) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onReasonClick() }
                }
            }
            box.addView(TextView(ctx).apply {
                text = disabledReason
                textSize = 13f
                setTextColor(errorColor)
            }, LinearLayout.LayoutParams(-1, -2))
            if (clickableReason && !reasonActionLabel.isNullOrBlank()) {
                box.addView(TextView(ctx).apply {
                    text = "$reasonActionLabel ›"
                    textSize = 12f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(errorColor)
                    alpha = 0.85f
                    setPadding(0, dp(ctx, 4), 0, 0)
                }, LinearLayout.LayoutParams(-1, -2))
            }
            card.addView(box, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(ctx, 20), 0, dp(ctx, 20), if (hasActions) dp(ctx, 10) else dp(ctx, 14))
            })
        }

        if (hasActions) {
            card.addView(View(ctx).apply { setBackgroundColor(0x1F808080) }, LinearLayout.LayoutParams(-1, 1).apply {
                setMargins(dp(ctx, 18), 0, dp(ctx, 18), 0)
            })
            val scroller = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                setPadding(dp(ctx, 18), dp(ctx, 10), dp(ctx, 18), dp(ctx, 12))
            }
            val actionRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val radius = dp(ctx, 16).toFloat()
            quickActions.forEachIndexed { index, action ->
                actionRow.addView(buildPillButton(ctx, action, enabled, radius), LinearLayout.LayoutParams(-2, -2).apply {
                    if (index > 0) marginStart = dp(ctx, 8)
                })
            }
            scroller.addView(actionRow)
            card.addView(scroller, LinearLayout.LayoutParams(-1, -2))
        }

        return row
    }

    fun addFilterBar(
        parent: LinearLayout,
        chips: List<Triple<String, Boolean, () -> Unit>>,
        countSummary: String?,
        cardColor: Int,
    ) {
        val ctx = parent.context
        val primaryColor = attrColor(ctx, androidx.appcompat.R.attr.colorPrimary, 0xFF387AFF.toInt())
        val secondaryColor = attrColor(ctx, android.R.attr.textColorSecondary, 0xFF707073.toInt())
        val radius = dp(ctx, 18).toFloat()

        val wrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        parent.addView(wrap, LinearLayout.LayoutParams(-1, -2).apply {
            if (parent.childCount > 0) topMargin = dp(ctx, 8)
            bottomMargin = dp(ctx, 4)
        })

        val scroller = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4))
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chips.forEachIndexed { index, (label, selected, onClick) ->
            val bg = if (selected) primaryColor else cardColor
            val fg = if (selected) Color.WHITE else secondaryColor
            val stroke = if (selected) 0 else 0x26808080
            val ripple = if (selected) 0x33FFFFFF else withAlpha(primaryColor, 0x22)
            row.addView(TextView(ctx).apply {
                text = label
                textSize = 13.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(fg)
                gravity = Gravity.CENTER
                minHeight = dp(ctx, 34)
                setPadding(dp(ctx, 14), dp(ctx, 6), dp(ctx, 14), dp(ctx, 6))
                background = pillBackground(bg, ripple, radius, stroke, if (selected) 0 else 1)
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(-2, -2).apply {
                if (index > 0) marginStart = dp(ctx, 8)
            })
        }
        scroller.addView(row)
        wrap.addView(scroller, LinearLayout.LayoutParams(-1, -2))

        if (!countSummary.isNullOrBlank()) {
            wrap.addView(TextView(ctx).apply {
                text = countSummary
                textSize = 12.5f
                setTextColor(secondaryColor)
                setPadding(dp(ctx, 10), dp(ctx, 4), dp(ctx, 10), 0)
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    fun showOutputDialog(context: Context, title: String, output: String, emptyText: String) {
        val text = output.trimEnd().ifBlank { emptyText }
        val scroll = ScrollView(context).apply {
            setPadding(dp(context, 20), dp(context, 12), dp(context, 20), dp(context, 4))
        }
        scroll.addView(TextView(context).apply {
            this.text = text
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
        }, LinearLayout.LayoutParams(-1, -2))
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(scroll)
            .setNeutralButton(context.sharedText("module_copy")) { _, _ ->
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(title, text))
                Toast.makeText(context, context.sharedText("module_copied"), Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    fun showDetailsDialog(
        context: Context,
        title: String,
        rows: List<Pair<String, String>>,
        actions: List<QuickAction> = emptyList(),
    ) {
        val primaryText = attrColor(context, android.R.attr.textColorPrimary, Color.BLACK)
        val secondaryText = attrColor(context, android.R.attr.textColorSecondary, 0xFF707073.toInt())

        val scroll = ScrollView(context).apply {
            setPadding(dp(context, 22), dp(context, 12), dp(context, 22), dp(context, 6))
        }
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        rows.forEachIndexed { idx, (label, value) ->
            if (value.isBlank()) return@forEachIndexed
            if (label.isNotBlank()) {
                box.addView(TextView(context).apply {
                    text = label
                    textSize = 12f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(secondaryText)
                    if (idx > 0) setPadding(0, dp(context, 10), 0, dp(context, 2))
                })
            }
            box.addView(TextView(context).apply {
                text = value
                textSize = 14.5f
                setTextColor(primaryText)
                setTextIsSelectable(true)
                if (label.isBlank() && idx > 0) setPadding(0, dp(context, 6), 0, 0)
            })
        }

        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        if (actions.isNotEmpty()) {
            val scroller = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(context, 16), 0, dp(context, 4))
            }
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val radius = dp(context, 16).toFloat()
            actions.forEachIndexed { index, action ->
                val wrapped = action.copy(onClick = {
                    dialogHolder[0]?.dismiss()
                    action.onClick()
                })
                row.addView(buildPillButton(context, wrapped, true, radius), LinearLayout.LayoutParams(-2, -2).apply {
                    if (index > 0) marginStart = dp(context, 8)
                })
            }
            scroller.addView(row)
            box.addView(scroller, LinearLayout.LayoutParams(-1, -2))
        }

        scroll.addView(box, LinearLayout.LayoutParams(-1, -2))
        val dlg = AlertDialog.Builder(context)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialogHolder[0] = dlg
        dlg.show()
    }
}
