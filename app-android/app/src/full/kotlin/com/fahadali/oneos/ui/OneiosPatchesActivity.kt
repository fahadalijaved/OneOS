package com.fahadali.oneos.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosPatches
import com.fahadali.oneos.core.model.OneiosPlain
import com.fahadali.oneos.core.root.OneiosFlow
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosToolJob
import dev.oneuiproject.oneui.layout.ToolbarLayout

/**
 * The FairPlay, Apple ID shim and SAPD pieces of the staged iOS 27 (OneiOS) set (docs/oneios.md, "Patches"):
 * one row per piece the staged runtime's `oneios-tool image patches` names (root's read-only `patches` verb),
 * each Applied, Missing or Unknown with a short explanation and the tool's own words, and for a piece that is
 * not in, the button that puts it in from this phone: Update the kernel, Merge the add-on, Put the kit in
 * (Apple Music's FairPlay kit) or Fetch and place (the SAPD kit). The two that change the set ask first
 * ([OneiosActions.confirmAddonMerge], [OneiosActions.confirmSapd]); a refusal leaves the set as it was.
 */
class OneiosPatchesActivity : EdgeToEdgeActivity() {
    private var unsubscribe: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_oneios_patches)
        val toolbar = findViewById<ToolbarLayout>(R.id.oneios_patches_toolbar)
        toolbar.setTitle(getString(R.string.oneios_patches))
        toolbar.showNavigationButtonAsBack = true
        toolbar.setNavigationButtonOnClickListener { onBackPressedDispatcher.onBackPressed() }
        toolbar.setAdaptiveMarginProvider(dev.oneuiproject.oneui.widget.AdaptiveCoordinatorLayout.MARGIN_PROVIDER_ZERO)
        toolbar.setEdgeInsetHorizontal(0f)
        val scroll = findViewById<NestedScrollView>(R.id.oneios_patches_scroll)
        applyEdgeToEdgeInsets(toolbar) { bottom -> scroll.setPadding(0, 0, 0, bottom) }
        toolbar.findViewById<dev.oneuiproject.oneui.widget.RoundedFrameLayout>(dev.oneuiproject.oneui.design.R.id.tbl_main_content).apply {
            roundedCorners = 0; fillHorizontalPadding = false
        }
        toolbar.findViewById<View>(dev.oneuiproject.oneui.design.R.id.tbl_bottom_corners).visibility = View.GONE
    }

    override fun onStart() {
        super.onStart()
        unsubscribe = OneiosJob.observe { render() }
    }

    override fun onResume() {
        super.onResume()
        // Read only: what the staged set carries. It asks root again every time the screen comes back, so a
        // set that changed (an import, a kernel update) is never shown as it was.
        if (!OneiosJob.state.busy && !OneiosToolJob.state.busy) OneiosJob.patches(this)
    }

    override fun onStop() {
        unsubscribe?.invoke()
        unsubscribe = null
        super.onStop()
    }

    private fun render() {
        val s = OneiosJob.state
        val list = findViewById<LinearLayout>(R.id.oneios_patches_list)
        val scroll = findViewById<NestedScrollView>(R.id.oneios_patches_scroll)
        val at = scroll.scrollY
        list.removeAllViews()
        val st = s.status
        val idle = !s.busy && !OneiosToolJob.state.busy
        val canRun = idle && st?.runtime != null && st.image != null && st.sessionOpen != true

        PrebootCards.row(PrebootCards.section(list, gap = false), getString(R.string.oneios_patches), getString(R.string.oneios_patches_about))

        val state = PrebootCards.section(list)
        val report = s.patches
        when {
            s.job == OneiosFlow.Job.PATCHES -> PrebootCards.row(state, getString(R.string.oneios_patches_loading))
            report != null -> PrebootCards.row(
                state,
                getString(R.string.oneios_patches_counts, report.applied, report.missing, report.unknown),
                if (report.complete) getString(R.string.oneios_patches_all_applied) else null,
            )
            s.busy -> PrebootCards.row(state, getString(R.string.oneios_patches_loading))
            else -> PrebootCards.row(state, getString(R.string.oneios_patches_none))
        }
        if (st?.sessionReturning == true) PrebootCards.row(state, getString(R.string.oneios_patches_session_returning))
        else if (st?.sessionOpen == true) PrebootCards.row(state, getString(R.string.oneios_patches_session_open))
        // What stopped the last run, in plain words and as root said it.
        s.failure?.takeIf { it.isNotBlank() }?.let { raw ->
            val plain = OneiosPlain.refused(raw, null)
            PrebootCards.row(state, plain.title, plain.line)
            PrebootCards.row(state, getString(R.string.oneios_patches_problem), raw)
        }
        if (s.job == null && s.message != null && s.failure == null && !s.busy) PrebootCards.row(state, s.message)
        PrebootCards.row(state, getString(R.string.oneios_patches_read_again), getString(R.string.oneios_patches_read_again_line), chevron = true, enabled = idle) {
            OneiosJob.patches(this)
        }

        if (report != null) {
            val card = PrebootCards.section(list, getString(R.string.oneios_patches))
            for (item in report.items) itemRow(card, item, canRun)
        }
        scroll.post { scroll.scrollTo(0, at) }
    }

    /** One piece: its name, Applied / Missing / Unknown, what it is, the tool's own words, and the button that puts it in. */
    private fun itemRow(card: LinearLayout, item: OneiosPatches.Item, canRun: Boolean) {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(12), dp(16), dp(12))
            minimumHeight = dp(73)
        }
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        text.addView(TextView(this).apply {
            this.text = titleOf(item.id)
            textSize = 18f
            setTextColor(getColor(R.color.oneios_check_title))
        })
        val (word, colour) = when (item.state) {
            OneiosPatches.State.APPLIED -> getString(R.string.oneios_patches_state_applied) to R.color.oneios_check_pass
            OneiosPatches.State.MISSING -> getString(R.string.oneios_patches_state_missing) to R.color.oneios_check_fail
            OneiosPatches.State.UNKNOWN -> getString(R.string.oneios_patches_state_unknown) to R.color.oneios_check_skipped
        }
        text.addView(TextView(this).apply {
            this.text = word
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(getColor(colour))
        })
        text.addView(TextView(this).apply {
            this.text = aboutOf(item.id)
            textSize = 14f
            setTextColor(getColor(R.color.preboot_secondary))
        })
        item.detail.takeIf { it.isNotBlank() }?.let { detail ->
            text.addView(TextView(this).apply {
                this.text = detail
                textSize = 13f
                maxLines = 4
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(getColor(R.color.preboot_secondary))
            })
        }
        line.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        val action = OneiosPatches.actionOf(item.id)
        if (action != OneiosPatches.Action.NONE && item.state != OneiosPatches.State.APPLIED) {
            line.addView(Button(this).apply {
                this.text = getString(runLabel(action))
                contentDescription = this.text.toString() + " " + titleOf(item.id)
                isEnabled = canRun
                setOnClickListener { run(action) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }
        if (card.childCount > 0) {
            card.addView(View(this).apply { setBackgroundColor(getColor(R.color.oneios_check_divider)) },
                LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(24); marginEnd = dp(24) })
        }
        card.addView(line, LinearLayout.LayoutParams(-1, -2))
    }

    /** The action that puts a missing piece in; the two that change the set ask first. */
    private fun run(action: OneiosPatches.Action) = when (action) {
        OneiosPatches.Action.KERNEL_UPDATE -> OneiosToolActivity.start(this, OneiosToolJob.Flow.KERNEL)
        OneiosPatches.Action.ADDON_MERGE -> OneiosActions.confirmAddonMerge(this)
        OneiosPatches.Action.COREFP -> OneiosActions.confirmCorefp(this)
        OneiosPatches.Action.SAPD -> OneiosActions.confirmSapd(this)
        OneiosPatches.Action.NONE -> Unit
    }

    private fun runLabel(action: OneiosPatches.Action): Int = when (action) {
        OneiosPatches.Action.KERNEL_UPDATE -> R.string.oneios_patches_run_kernel
        OneiosPatches.Action.ADDON_MERGE -> R.string.oneios_patches_run_addon
        OneiosPatches.Action.COREFP -> R.string.oneios_patches_run_corefp
        OneiosPatches.Action.SAPD -> R.string.oneios_patches_run_sapd
        OneiosPatches.Action.NONE -> R.string.oneios_patches_read_again
    }

    private fun titleOf(id: String): String = getString(
        when (id) {
            "kernel" -> R.string.oneios_patches_id_kernel
            "kernel-fairplay" -> R.string.oneios_patches_id_kernel_fairplay
            "kernel-service-addon" -> R.string.oneios_patches_id_kernel_service_addon
            "kernel-sapd-inject" -> R.string.oneios_patches_id_kernel_sapd_inject
            "kernel-appleid-compat" -> R.string.oneios_patches_id_kernel_appleid_compat
            "addon" -> R.string.oneios_patches_id_addon
            "shim-appleid" -> R.string.oneios_patches_id_shim_appleid
            "shim-activation" -> R.string.oneios_patches_id_shim_activation
            "shim-location" -> R.string.oneios_patches_id_shim_location
            "shim-fairplay" -> R.string.oneios_patches_id_shim_fairplay
            "sapd-service" -> R.string.oneios_patches_id_sapd_service
            "sapd-mescal" -> R.string.oneios_patches_id_sapd_mescal
            "sapd-assets" -> R.string.oneios_patches_id_sapd_assets
            "corefp-kit" -> R.string.oneios_patches_id_corefp_kit
            "conf" -> R.string.oneios_patches_id_conf
            "boot" -> R.string.oneios_patches_id_boot
            else -> R.string.oneios_patches_id_other
        },
    )

    private fun aboutOf(id: String): String = getString(
        when (id) {
            "kernel" -> R.string.oneios_patches_id_kernel_about
            "kernel-fairplay" -> R.string.oneios_patches_id_kernel_fairplay_about
            "kernel-service-addon" -> R.string.oneios_patches_id_kernel_service_addon_about
            "kernel-sapd-inject" -> R.string.oneios_patches_id_kernel_sapd_inject_about
            "kernel-appleid-compat" -> R.string.oneios_patches_id_kernel_appleid_compat_about
            "addon" -> R.string.oneios_patches_id_addon_about
            "shim-appleid" -> R.string.oneios_patches_id_shim_appleid_about
            "shim-activation" -> R.string.oneios_patches_id_shim_activation_about
            "shim-location" -> R.string.oneios_patches_id_shim_location_about
            "shim-fairplay" -> R.string.oneios_patches_id_shim_fairplay_about
            "sapd-service" -> R.string.oneios_patches_id_sapd_service_about
            "sapd-mescal" -> R.string.oneios_patches_id_sapd_mescal_about
            "sapd-assets" -> R.string.oneios_patches_id_sapd_assets_about
            "corefp-kit" -> R.string.oneios_patches_id_corefp_kit_about
            "conf" -> R.string.oneios_patches_id_conf_about
            "boot" -> R.string.oneios_patches_id_boot_about
            else -> R.string.oneios_patches_id_other_about
        },
    )

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    companion object {
        fun intent(ctx: Context): Intent = Intent(ctx, OneiosPatchesActivity::class.java)
    }
}
