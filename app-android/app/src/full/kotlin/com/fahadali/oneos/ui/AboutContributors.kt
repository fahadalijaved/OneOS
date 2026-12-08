package com.fahadali.oneos.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceViewHolder
import com.fahadali.oneos.R
import org.json.JSONArray

/**
 * The Contributors card on About (0.5.57), called by AboutFragment (src/main) so only OneOS has it; the probe
 * app's [addAboutExtras] does nothing. The card is a preference of its own, the first on the screen (owner: "it should be
 * the top one").
 */
internal fun addAboutExtras(fragment: PreferenceFragmentCompat) {
    val screen = fragment.preferenceScreen ?: return
    val people = try {
        loadContributors(fragment.requireContext())
    } catch (_: Exception) {
        return
    }
    if (people.isEmpty()) return
    val category = PreferenceCategory(fragment.requireContext()).apply { isIconSpaceReserved = false }
    // Order by position: the card comes first, above the App section.
    val children = (0 until screen.preferenceCount).map { screen.getPreference(it) }.toMutableList()
    children.add(0, category)
    children.forEachIndexed { i, p -> p.order = i }
    screen.addPreference(category)
    category.addPreference(ContributorsPreference(fragment.requireContext(), people))
}

private fun loadContributors(context: Context): List<Contributor> {
    val json = context.assets.open("contributors.json").bufferedReader().use { it.readText() }
    val arr = JSONArray(json)
    return (0 until arr.length()).map {
        val o = arr.getJSONObject(it)
        Contributor(o.getString("login"), o.getString("name"), o.getString("description"), o.getString("url"))
    }
}

private class ContributorsPreference(context: Context, private val people: List<Contributor>) : Preference(context) {
    init {
        layoutResource = R.layout.oneos_contributors_card
        isSelectable = false
        isIconSpaceReserved = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        val ctx = holder.itemView.context
        holder.itemView.findViewById<TextView>(R.id.contributors_count).text = people.size.toString()
        val view = holder.itemView.findViewById<ContributorsBubbleView>(R.id.contributors_bubbles)
        view.contentDescription = ctx.getString(R.string.contributors_card_description, people.size)
        view.setContributors(people)
        view.onContributorClick = { showDetails(ctx, view, it) }
    }
}

private fun showDetails(ctx: Context, view: ContributorsBubbleView, c: Contributor) {
    val density = ctx.resources.displayMetrics.density
    val pad = (24 * density).toInt()
    val size = (96 * density).toInt()
    val avatar = ImageView(ctx).apply {
        setImageDrawable(
            RoundedBitmapDrawableFactory.create(ctx.resources, view.renderAvatar(c, size * 2)).apply { isCircular = true },
        )
        contentDescription = ctx.getString(R.string.contributors_avatar_description, c.name)
    }
    val name = TextView(ctx).apply {
        text = c.name
        gravity = Gravity.CENTER
        textSize = 20f
    }
    val login = TextView(ctx).apply {
        text = "@" + c.login
        gravity = Gravity.CENTER
        setTextColor(ctx.getColor(R.color.oneos_text_secondary))
    }
    val about = TextView(ctx).apply {
        text = c.description
        gravity = Gravity.CENTER
        textSize = 16f
    }
    val box = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(pad, pad, pad, pad / 2)
        addView(avatar, LinearLayout.LayoutParams(size, size))
        addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad / 2 })
        addView(login, LinearLayout.LayoutParams(-1, -2))
        addView(about, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad / 2 })
    }
    AlertDialog.Builder(ctx)
        .setView(box)
        .setPositiveButton(if (c.onTelegram) R.string.contributors_open_telegram else R.string.contributors_open_github) { _, _ -> openGithub(ctx, c.url) }
        .setNegativeButton(R.string.contributors_close, null)
        .show()
}

private fun openGithub(ctx: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
    try {
        ctx.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(ctx, R.string.contributors_no_browser, Toast.LENGTH_SHORT).show()
    }
}
