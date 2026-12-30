package com.fahadali.oneos.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.session.AppUpdater
import com.fahadali.oneos.session.HotfixStore

class DebugSettingsActivity : ToolbarActivity() {
    override val screenTitle: CharSequence get() = getString(R.string.team_title)
    override val preferenceInsets = true
    override fun createFragment(): Fragment = DebugSettingsFragment()
}

class DebugSettingsFragment : InsetPreferenceFragment() {
    override fun onResume() { super.onResume(); onCreatePreferences(null, null) }

    // OneOS fixes (12-20, moved here from Settings: the app checks on its own, and each system's page shows its fix).
    // Check now: one check at a time; the row says Checking… until it ends, then the new status and the result as a
    // toast (HotfixStore.refreshAsync never throws; its callback may come on any thread).
    private var hotfixChecking = false
    private fun checkHotfix() {
        if (hotfixChecking) return
        val app = requireContext().applicationContext
        hotfixChecking = true
        onCreatePreferences(null, null)
        HotfixStore.refreshAsync(app) { result ->
            Handler(Looper.getMainLooper()).post {
                hotfixChecking = false
                if (result.isNotBlank()) Toast.makeText(app, result, Toast.LENGTH_LONG).show()
                if (isAdded) onCreatePreferences(null, null)
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx)
        if (BuildConfig.DEBUG) {
            preferenceScreen.addDescribedPreference(SwitchPreferenceCompat(ctx).apply {
                key = "setup_preview"
                setTitle(R.string.setup_preview_setting)
                setSummary(R.string.setup_preview_setting_summary)
                isPersistent = false
                isIconSpaceReserved = false
                isChecked = DebugPreview.enabled(ctx)
                setOnPreferenceChangeListener { _, value -> DebugPreview.setEnabled(ctx, value as Boolean); true }
            })
        }
        fun category(title: Int) = androidx.preference.PreferenceCategory(ctx).apply {
            setTitle(title); preferenceScreen.addPreference(this)
        }
        fun entry(group: androidx.preference.PreferenceCategory, title: Int, summary: Int, target: Class<*>, team: Boolean = false) {
            group.addPreference(Preference(ctx).apply {
                setTitle(title); setSummary(summary); isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    startActivity(Intent(ctx, target).apply { if (team) putExtra(ImageActivity.EXTRA_TEAM, true) }); true
                }
            })
        }
        val checks = category(R.string.team_card_checks)
        entry(checks, R.string.switch_title, R.string.team_switch_summary, SwitchActivity::class.java)
        entry(checks, R.string.report_title, R.string.team_phone_summary, DeviceReportActivity::class.java)
        entry(checks, R.string.tests_title, R.string.team_tests_summary, RunTestsActivity::class.java)
        val setup = category(R.string.team_card_setup)
        entry(setup, R.string.prepare_title_team, R.string.team_setup_summary, PrepareActivity::class.java, true)
        entry(setup, R.string.image_title_team, R.string.team_file_summary, ImageActivity::class.java, true)
        // 0.4.56: a code the owner enters (the test channel's Drive id), not a switch anyone can turn on.
        setup.addPreference(EditTextPreference(ctx).apply {
            key = "update_test_code"
            setTitle(R.string.team_update_test)
            isPersistent = false; isIconSpaceReserved = false
            fun summary() = setSummary(if (AppUpdater.testChannel(ctx)) R.string.team_update_test_on else R.string.team_update_test_summary)
            text = AppUpdater.testCode(ctx).orEmpty(); summary()
            setDialogMessage(R.string.team_update_test_dialog)
            setOnPreferenceChangeListener { _, value ->
                val ok = AppUpdater.setTestCode(ctx, value as String)
                if (!ok) Toast.makeText(ctx, R.string.team_update_test_invalid, Toast.LENGTH_LONG).show()
                summary(); ok
            }
        })
        // OneOS fixes: the fix in use (Check now), and the support switch back to the built-in files.
        val fixes = category(R.string.hotfix_category)
        fixes.addPreference(Preference(ctx).apply {
            key = "hotfix_status"
            setTitle(if (hotfixChecking) R.string.hotfix_checking else R.string.hotfix_check_now)
            summary = HotfixStore.statusLine(ctx)
            isEnabled = !hotfixChecking
            isIconSpaceReserved = false
            setOnPreferenceClickListener { checkHotfix(); true }
        })
        fixes.addPreference(SwitchPreferenceCompat(ctx).apply {
            key = "hotfix_opt_out"
            setTitle(R.string.hotfix_opt_out_title)
            setSummary(R.string.hotfix_opt_out_summary)
            isPersistent = false
            isIconSpaceReserved = false
            isChecked = HotfixStore.isOptOut(ctx)
            setOnPreferenceChangeListener { _, value ->
                HotfixStore.setOptOut(ctx, value as Boolean)
                view?.post { if (isAdded) onCreatePreferences(null, null) }
                true
            }
        })
        preferenceScreen.addBottomInset()
    }
}
