package com.fahadali.oneos.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.session.AppUpdater
import com.fahadali.oneos.session.LogJob
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosGunyahPrefs
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.RemoveJob
import com.fahadali.oneos.session.SessionPrefs
import com.fahadali.oneos.session.UpdateCheck
import dev.oneuiproject.oneui.R as OuiIcons

/** SESL9 preference rows, the same settings component used by Twidget. */
class SettingsPreferenceFragment : InsetPreferenceFragment() {
    override fun onResume() { super.onResume(); onCreatePreferences(null, null) }

    // Remove OneOS data says while it runs and how it ended (0.4.43, UX audit: no feedback at all before).
    private var unsubscribe: (() -> Unit)? = null
    private var lastRemove: RemoveJob.Phase? = null
    override fun onStart() {
        super.onStart()
        lastRemove = RemoveJob.state.phase
        val a = RemoveJob.observe { st ->
            if (!isAdded) return@observe
            val ended = lastRemove == RemoveJob.Phase.REMOVING && (st.phase == RemoveJob.Phase.DONE || st.phase == RemoveJob.Phase.FAILED)
            lastRemove = st.phase
            onCreatePreferences(null, null)
            if (ended) st.message?.let { msg ->
                AlertDialog.Builder(requireContext()).setTitle(R.string.remove_title).setMessage(msg).setPositiveButton(android.R.string.ok, null).show()
            }
        }
        val b = AppUpdater.observe { if (isAdded) onCreatePreferences(null, null) }
        val c = UpdateCheck.observe { if (isAdded) onCreatePreferences(null, null) }
        val d = OneiosJob.observeBy({ listOf(it.offered, it.status?.runtime?.version, it.status?.engine, it.status?.gunyahReady, it.status?.ikernelReady) }) {
            if (isAdded) onCreatePreferences(null, null)
        }
        var writingEngine = OneiosConfJob.state.writing
        val e = OneiosConfJob.observeBy({ it.writing }) { config ->
            if (writingEngine && !config.writing && config.lastOp == "engine" && config.problem != null && isAdded) {
                OneiosErrors.show(requireActivity(), R.string.oneios_error_engine, config.problem, R.string.oneios_error_engine_hint)
            }
            writingEngine = config.writing
        }
        unsubscribe = { a(); b(); c(); d(); e() }
    }
    override fun onStop() { unsubscribe?.invoke(); unsubscribe = null; super.onStop() }
    override fun onCreatePreferences(state: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx)
        fun category(title: Int) = PreferenceCategory(ctx).apply { setTitle(title); preferenceScreen.addPreference(this) }
        fun row(group: PreferenceCategory, title: Int, summary: Int? = null, icon: Int = 0, target: Class<*>) {
            group.addDescribedPreference(Preference(ctx).apply {
                key = "setting_$title"
                setTitle(title)
                if (summary != null) setSummary(summary)
                isIconSpaceReserved = icon != 0
                if (icon != 0) setIcon(icon)
                setOnPreferenceClickListener { startActivity(Intent(ctx, target)); true }
            })
        }
        val setup = category(R.string.advanced_card_system)
        row(setup, R.string.image_title, R.string.advanced_file_summary, OuiIcons.drawable.ic_oui_folder_open, ImageActivity::class.java)
        row(setup, R.string.space_title, R.string.advanced_space_summary, OuiIcons.drawable.ic_oui_manage_storage_outline, OldStagesActivity::class.java)
        row(setup, R.string.prepare_title, R.string.advanced_setup_summary, OuiIcons.drawable.ic_oui_refresh, PrepareActivity::class.java)
        setup.addDescribedPreference(Preference(ctx).apply {
            key = "remove_data"
            val rs = RemoveJob.state
            setTitle(if (rs.busy) R.string.remove_running else R.string.remove_title)
            if (!rs.busy && rs.message != null) summary = rs.message else setSummary(R.string.remove_summary)
            isEnabled = !rs.busy
            setIcon(OuiIcons.drawable.ic_oui_delete_outline)
            setOnPreferenceClickListener {
                if (!RemoveJob.canStart()) android.widget.Toast.makeText(ctx, R.string.remove_busy, android.widget.Toast.LENGTH_LONG).show()
                else AlertDialog.Builder(ctx).setTitle(R.string.remove_confirm_title).setMessage(R.string.remove_confirm_message)
                    .setPositiveButton(R.string.remove_confirm_run) { _, _ -> activity?.let { SystemManage.removeAll(it) } }
                    .setNegativeButton(android.R.string.cancel, null).show()
                true
            }
        })
        fun toggle(group: PreferenceCategory, title: Int, summary: Int, value: Boolean, save: (Boolean) -> Unit) {
            group.addDescribedPreference(SwitchPreferenceCompat(ctx).apply {
                key = "setting_$title"
                setTitle(title); setSummary(summary); isIconSpaceReserved = false; isPersistent = false; isChecked = value
                setOnPreferenceChangeListener { _, next -> save(next as Boolean); true }
            })
        }
        // Download source (0.5.57): where system images and OneOS files come from; Auto picks the fastest.
        setup.addDescribedPreference(androidx.preference.ListPreference(ctx).apply {
            key = "setting_download_source"
            setTitle(R.string.settings_download_source_title)
            setSummary(R.string.settings_download_source_summary)
            setDialogTitle(R.string.settings_download_source_dialog)
            setEntries(R.array.settings_download_source_entries)
            setEntryValues(R.array.settings_download_source_values)
            isIconSpaceReserved = false
            isPersistent = false
            value = com.fahadali.oneos.session.MirrorProbe.preference(ctx)
            setOnPreferenceChangeListener { _, next -> com.fahadali.oneos.session.MirrorProbe.setPreference(ctx, next as String); true }
        })
        val sessions = category(R.string.advanced_card_sessions)
        row(sessions, R.string.last_title, target = LastSessionActivity::class.java)
        toggle(sessions, R.string.advanced_heat_cap_title, R.string.advanced_heat_cap_summary, SessionPrefs.heatCap(ctx)) { SessionPrefs.setHeatCap(ctx, it) }
        toggle(sessions, R.string.advanced_full_logs_title, R.string.advanced_full_logs_summary, SessionPrefs.fullLogs(ctx)) { SessionPrefs.setFullLogs(ctx, it) }
        toggle(sessions, R.string.advanced_share_files_title, R.string.advanced_share_files_summary, SessionPrefs.shareFiles(ctx)) { SessionPrefs.setShareFiles(ctx, it) }
        toggle(sessions, R.string.usage_count_title, R.string.usage_count_summary, SessionPrefs.usageCount(ctx)) { SessionPrefs.setUsageCount(ctx, it) }
        val experimental = category(R.string.settings_experimental)
        val iosState = OneiosJob.state
        val iosStatus = iosState.status
        if (iosState.offered == true || iosStatus?.runtime != null) {
            experimental.addDescribedPreference(Preference(ctx).apply {
                key = "setting_oneios_engine"
                setTitle(R.string.settings_oneios_engine_title)
                summary = if (iosStatus?.runtime != null) {
                    OneiosActions.engineSummary(ctx, OneiosGunyahPrefs.engine(ctx, iosStatus), iosStatus.ikernelReady)
                } else {
                    getString(R.string.settings_oneios_engine_no_runtime)
                }
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    val act = activity as? AppCompatActivity
                    if (iosStatus?.runtime != null && act != null) {
                        OneiosActions.askEngine(act)
                    } else {
                        startActivity(OneiosActivity.intent(ctx))
                    }
                    true
                }
            })
        }
        toggle(experimental, R.string.advanced_sec_ims_title, R.string.advanced_sec_ims_summary, SessionPrefs.secIms(ctx)) { SessionPrefs.setSecIms(ctx, it) }
        toggle(experimental, R.string.advanced_edm_stub_title, R.string.advanced_edm_stub_summary, SessionPrefs.edmStub(ctx)) { SessionPrefs.setEdmStub(ctx, it) }
        toggle(experimental, R.string.verbose_boot_title, R.string.verbose_boot_summary, SessionPrefs.verboseBoot(ctx)) { SessionPrefs.setVerboseBoot(ctx, it) }
        val risky = category(R.string.advanced_card_risky)
        // 0.5.17 (owner): turning it on asks first, in red, with a 5 s wait (LockRiskDialog); off needs no question.
        risky.addDescribedPreference(SwitchPreferenceCompat(ctx).apply {
            key = "setting_${R.string.advanced_allow_lock_title}"
            setTitle(R.string.advanced_allow_lock_title); setSummary(R.string.advanced_allow_lock_summary)
            isIconSpaceReserved = false; isPersistent = false; isChecked = SessionPrefs.allowScreenLock(ctx)
            setOnPreferenceChangeListener { pref, next ->
                if (next != true) { SessionPrefs.setAllowScreenLock(ctx, false); return@setOnPreferenceChangeListener true }
                LockRiskDialog.show(requireActivity()) { yes ->
                    if (yes) { SessionPrefs.setAllowScreenLock(ctx, true); (pref as SwitchPreferenceCompat).isChecked = true }
                }
                false
            }
        })
        LogJob.latestZip(ctx)?.let { zip ->
            sessions.addDescribedPreference(Preference(ctx).apply {
                key = "session_logs"
                setTitle(R.string.logs_title)
                setSummary(R.string.advanced_logs_summary)
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    startActivity(Intent(ctx, FindingsActivity::class.java).putExtra(FindingsActivity.EXTRA_ZIP, zip.path)); true
                }
            })
        }
        // Fingerprints added in other systems (0.5.57, owner): a guest's own fingerprints stay in the phone's
        // fingerprint chip under a user One UI never uses, also after that system is removed. One tap removes them;
        // One UI's fingerprints stay (root: guest-fp-clear).
        sessions.addDescribedPreference(Preference(ctx).apply {
            key = "guest_fingerprints"
            setTitle(R.string.guest_fp_clear_title)
            setSummary(R.string.guest_fp_clear_summary)
            isIconSpaceReserved = false
            setOnPreferenceClickListener {
                val act = activity ?: return@setOnPreferenceClickListener true
                AlertDialog.Builder(act).setTitle(R.string.guest_fp_clear_title).setMessage(R.string.guest_fp_clear_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.guest_fp_clear_action) { _, _ ->
                        val app = act.applicationContext
                        Thread {
                            val r = com.fahadali.oneos.session.RootVerbs.run(app, com.fahadali.oneos.core.root.RootScript.Verb.GUEST_FP_CLEAR, emptyList())
                            val msg = if (r.ok) app.getString(R.string.guest_fp_clear_done)
                                else app.getString(R.string.guest_fp_clear_failed, r.problem ?: "")
                            act.runOnUiThread { android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_LONG).show() }
                        }.start()
                    }.show()
                true
            }
        })
        if (SessionRestore.offered(ctx)) {
            sessions.addDescribedPreference(Preference(ctx).apply {
                setTitle(R.string.last_restore_title); isIconSpaceReserved = false
                setOnPreferenceClickListener { activity?.let { SessionRestore.confirm(it) }; true }
            })
        }
        // Interface style: Classic (default) or the New look by wr3cckl3ss; each screen reads it when it opens.
        val appearance = category(R.string.settings_appearance)
        appearance.addDescribedPreference(androidx.preference.ListPreference(ctx).apply {
            key = "setting_interface_style"
            setTitle(R.string.settings_interface_style_title)
            setDialogTitle(R.string.settings_interface_style_dialog)
            setEntries(R.array.settings_interface_style_entries)
            setEntryValues(R.array.settings_interface_style_values)
            isIconSpaceReserved = false
            isPersistent = false
            value = SessionPrefs.uiStyle(ctx)
            summary = getString(R.string.settings_interface_style_summary, entry ?: "")
            setOnPreferenceChangeListener { _, next ->
                SessionPrefs.setUiStyle(ctx, next as String)
                // This screen takes the new style at once; the others when they open (Home on its return).
                view?.post { if (isAdded) onCreatePreferences(null, null) }
                true
            }
        })
        val updates = category(R.string.settings_updates_category)
        updates.addDescribedPreference(Preference(ctx).apply {
            key = "setting_app_updates"
            val st = AppUpdater.state
            val next = st.update?.takeIf { it.newerThan(BuildConfig.VERSION_CODE) }
            setTitle(R.string.settings_check_updates_title)
            summary = when {
                st.phase == AppUpdater.Phase.CHECKING -> getString(R.string.settings_check_updates_checking)
                st.phase == AppUpdater.Phase.DOWNLOADING -> getString(R.string.home_update_downloading, st.percent)
                st.phase == AppUpdater.Phase.INSTALLING -> getString(R.string.home_app_update_installing)
                next != null -> getString(R.string.settings_check_updates_available, next.versionName)
                st.phase == AppUpdater.Phase.CURRENT -> getString(R.string.settings_check_updates_current, BuildConfig.VERSION_NAME)
                st.phase == AppUpdater.Phase.FAILED && !st.message.isNullOrBlank() -> st.message
                else -> getString(R.string.settings_check_updates_summary, BuildConfig.VERSION_NAME)
            }
            isEnabled = !st.busy
            isIconSpaceReserved = false
            setOnPreferenceClickListener {
                activity?.let { AppUpdateDialog.checkForUpdatesWithFeedback(it) }
                true
            }
        })
        updates.addDescribedPreference(Preference(ctx).apply {
            key = "setting_whats_new"
            setTitle(R.string.settings_whats_new_title)
            val cached = UpdateCheck.whatsNewNotes(ctx)
            summary = if (cached != null) {
                getString(R.string.settings_whats_new_summary_tag, cached.tag)
            } else {
                getString(R.string.settings_whats_new_summary, BuildConfig.VERSION_NAME)
            }
            isIconSpaceReserved = false
            setOnPreferenceClickListener {
                activity?.let { AppUpdateDialog.showWhatsNew(it) }
                true
            }
        })
        val help = category(R.string.settings_help)
        row(help, R.string.about_title, target = AboutActivity::class.java)
        row(help, R.string.team_title, R.string.advanced_team_summary, target = DebugSettingsActivity::class.java)
        if (SessionPrefs.newLook(ctx)) badgeIcons()
        preferenceScreen.addBottomInset()
    }

    /**
     * New look (wr3cckl3ss): every setting gets its icon in a round badge, in its group's colour (system blue, sessions green,
     * experimental purple, risky orange, help blue), as on a system's page; toggles get one too.
     */
    private fun badgeIcons() {
        val ctx = preferenceManager.context
        val icons = mapOf(
            "setting_download_source" to OuiIcons.drawable.ic_oui_download,
            "remove_data" to OuiIcons.drawable.ic_oui_delete_outline,
            "setting_${R.string.last_title}" to OuiIcons.drawable.ic_oui_time,
            "setting_${R.string.advanced_heat_cap_title}" to OuiIcons.drawable.ic_oui_battery_filled,
            "setting_${R.string.advanced_full_logs_title}" to OuiIcons.drawable.ic_oui_file_type_txt,
            "setting_${R.string.advanced_share_files_title}" to OuiIcons.drawable.ic_oui_share,
            "setting_${R.string.usage_count_title}" to OuiIcons.drawable.ic_oui_report,
            "session_logs" to OuiIcons.drawable.ic_oui_file_type_zip,
            "guest_fingerprints" to OuiIcons.drawable.ic_oui_privacy,
            "setting_oneios_engine" to OuiIcons.drawable.ic_oui_settings_outline,
            "setting_${R.string.advanced_sec_ims_title}" to OuiIcons.drawable.ic_oui_phone_outline,
            "setting_${R.string.advanced_edm_stub_title}" to OuiIcons.drawable.ic_oui_tool_outline,
            "setting_${R.string.verbose_boot_title}" to OuiIcons.drawable.ic_oui_info_outline,
            "setting_${R.string.advanced_allow_lock_title}" to OuiIcons.drawable.ic_oui_lock_outline,
            "setting_app_updates" to OuiIcons.drawable.ic_oui_refresh,
            "setting_whats_new" to OuiIcons.drawable.ic_oui_info_outline,
            "setting_${R.string.about_title}" to OuiIcons.drawable.ic_oui_info_outline,
            "setting_${R.string.team_title}" to OuiIcons.drawable.ic_oui_tool_outline,
        )
        val colors = listOf(
            ctx.getColor(R.color.oneos_primary_text),
            ctx.getColor(R.color.oneos_ok),
            ctx.getColor(R.color.oneos_purple_text),
            ctx.getColor(R.color.oneos_warn),
            ctx.getColor(R.color.oneos_primary_text),
        )
        val screen = preferenceScreen
        var group = 0
        for (i in 0 until screen.preferenceCount) {
            val category = screen.getPreference(i) as? PreferenceCategory ?: continue
            val color = colors.getOrElse(group++) { colors.first() }
            for (j in 0 until category.preferenceCount) {
                val pref = category.getPreference(j)
                // The page-coloured captions under rows are text, not settings.
                if (pref.key?.endsWith("_description") == true || pref.javaClass.simpleName.contains("Caption")) continue
                val res = icons[pref.key]
                val drawable = when {
                    res != null -> SystemPage.badge(ctx, res, color)
                    pref.icon != null -> SystemPage.badge(ctx, pref.icon!!, color)
                    pref.key == null && pref.title == getString(R.string.last_restore_title) -> SystemPage.badge(ctx, OuiIcons.drawable.ic_oui_restart, color)
                    else -> SystemPage.badge(ctx, OuiIcons.drawable.ic_oui_settings_outline, color)
                }
                pref.icon = drawable
                pref.isIconSpaceReserved = true
            }
        }
    }
}
