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
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.session.AppUpdater
import com.fahadali.oneos.session.UpdateCheck
import org.json.JSONArray

/**
 * Full-edition extras on About (Contributors card + Check for app updates + What's New / Changelog viewer),
 * called by AboutFragment (src/main) so only OneOS has them; the probe app's [addAboutExtras] does nothing.
 */
internal fun addAboutExtras(fragment: PreferenceFragmentCompat) {
    val screen = fragment.preferenceScreen ?: return
    val ctx = fragment.requireContext()
    // Add Check for app updates and What's New / Changelog inside the App category (full edition only).
    val appCategory = (0 until screen.preferenceCount)
        .map { screen.getPreference(it) }
        .filterIsInstance<PreferenceCategory>()
        .firstOrNull { it.findPreference<Preference>("version") != null }
    if (appCategory != null) {
        val next = AppUpdater.state.update?.takeIf { it.newerThan(BuildConfig.VERSION_CODE) }
        appCategory.addPreference(Preference(ctx).apply {
            key = "about_check_updates"
            setTitle(R.string.settings_check_updates_title)
            summary = if (next != null) {
                ctx.getString(R.string.settings_check_updates_available, next.versionName)
            } else {
                ctx.getString(R.string.settings_check_updates_summary, BuildConfig.VERSION_NAME)
            }
            order = 1
            isIconSpaceReserved = false
            setOnPreferenceClickListener {
                fragment.activity?.let { AppUpdateDialog.checkForUpdatesWithFeedback(it) }
                true
            }
        })
        appCategory.addPreference(Preference(ctx).apply {
            key = "about_whats_new"
            setTitle(R.string.settings_whats_new_title)
            val cached = UpdateCheck.whatsNewNotes(ctx)
            summary = if (cached != null) {
                ctx.getString(R.string.settings_whats_new_summary_tag, cached.tag)
            } else {
                ctx.getString(R.string.settings_whats_new_summary, BuildConfig.VERSION_NAME)
            }
            order = 2
            isIconSpaceReserved = false
            setOnPreferenceClickListener {
                fragment.activity?.let { AppUpdateDialog.showWhatsNew(it) }
                true
            }
        })
    }
    val people = try {
        loadContributors(ctx)
    } catch (_: Exception) {
        return
    }
    if (people.isEmpty()) return
    val category = PreferenceCategory(ctx).apply { isIconSpaceReserved = false }
    // Order by position: the card comes first, above the App section.
    val children = (0 until screen.preferenceCount).map { screen.getPreference(it) }.toMutableList()
    children.add(0, category)
    children.forEachIndexed { i, p -> p.order = i }
    screen.addPreference(category)
    category.addPreference(ContributorsPreference(ctx, people))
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
