package com.fahadali.oneos.ui

import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import com.fahadali.oneos.R
import com.fahadali.oneos.core.device.FactProbe
import com.fahadali.oneos.core.model.CompatEvaluator
import com.fahadali.oneos.core.model.CompatReport
import com.fahadali.oneos.core.model.CpuRules
import com.fahadali.oneos.core.model.DeviceFacts
import com.fahadali.oneos.core.model.Level
import com.fahadali.oneos.core.model.ModelFamily
import com.fahadali.oneos.core.model.PackageSets
import com.fahadali.oneos.core.model.Profiles
import com.fahadali.oneos.core.model.RootKind
import com.fahadali.oneos.core.model.SpaceRule
import com.fahadali.oneos.core.model.SuProbeResult
import com.fahadali.oneos.core.model.SuState
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.core.model.Verdict
import com.fahadali.oneos.core.root.RootProbe
import com.fahadali.oneos.core.root.SuProbe
import com.fahadali.oneos.probe.CarrierProps
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import dev.oneuiproject.oneui.R as OuiIcons

/** Device report: the read-only facts plus the Compatible / Warning / Not supported summary. */
class DeviceReportActivity : ToolbarActivity() {
    override val screenTitle: CharSequence get() = getString(R.string.report_title)

    override fun createFragment(): Fragment = DeviceReportFragment()
}

class DeviceReportFragment : PreferenceFragmentCompat() {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Result of the user-started `su -c id`, kept across recreation. */
    private var probe: SuProbeResult? = null
    private var probing = false
    private var checkRootPref: Preference? = null

    /** Set once a report is drawn: the screen lock it showed (null = unknown). */
    private var rendered = false
    private var shownScreenLock: Boolean? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        probe = savedInstanceState?.let(::restoreProbe)
        preferenceScreen = preferenceManager.createPreferenceScreen(preferenceManager.context)
        category(getString(R.string.report_cat_summary))
            .row(getString(R.string.report_reading), null)
        refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        probe?.let { p ->
            outState.putString(KEY_STATE, p.state.name)
            p.uid?.let { outState.putInt(KEY_UID, it) }
            outState.putString(KEY_CONTEXT, p.context)
            outState.putString(KEY_OUTPUT, p.output)
        }
    }

    override fun onResume() {
        super.onResume()
        // Back from Settings after removing (or setting) the screen lock: read again.
        if (rendered && !probing && FactProbe.screenLockSet(requireContext()) != shownScreenLock) refresh()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** Re-reads every fact off the main thread, then redraws. */
    private fun refresh() {
        val ctx = requireContext().applicationContext
        val probeNow = probe
        val app = getString(R.string.app_name)
        executor.execute {
            // An exception escaping execute() would kill the app: show it instead.
            val result = runCatching {
                val facts = CarrierProps.withCarrier(FactProbe(ctx).collect(RootProbe(ctx).signals(probeNow)))
                facts to CompatEvaluator.evaluate(facts, app = app)
            }
            main.post {
                if (!isAdded) return@post
                result.fold(
                    onSuccess = { (facts, report) -> render(facts, report) },
                    onFailure = ::renderError,
                )
            }
        }
    }

    private fun renderError(e: Throwable) {
        preferenceScreen.removeAll()
        category(getString(R.string.report_cat_summary))
            .row(getString(R.string.report_failed), "${e.javaClass.simpleName}: ${e.message.orEmpty()}".take(500))
    }

    private fun render(f: DeviceFacts, report: CompatReport) {
        val screen = preferenceScreen
        screen.removeAll()
        rendered = true
        shownScreenLock = f.screenLockSet
        (activity as? ToolbarActivity)?.setExpandedSubtitle("${f.model} · ${report.verdict.label}")

        // Summary + findings, worst first.
        val summary = category(getString(R.string.report_cat_summary))
        summary.row(verdictTitle(report.verdict), verdictSummary(report))
        for (finding in report.sorted) {
            val shown = com.fahadali.oneos.ModelText.finding(requireContext(), finding)
            summary.row(shown.title, shown.detail.ifEmpty { null }, icon = levelIcon(finding.level))
        }

        val phone = category(getString(R.string.report_cat_phone))
        val family = f.family
        phone.row(getString(R.string.device_row_model), if (family == ModelFamily.OTHER) f.model else "${f.model} · ${family.label}")
        phone.row(getString(R.string.device_row_codename), f.device.ifEmpty { getString(R.string.device_not_reported) })
        phone.row(getString(R.string.device_row_maker), "${f.brand} / ${f.manufacturer}")
        phone.row(getString(R.string.device_row_form_factor), buildString {
            append(f.form.form.label)
            append("\n")
            append(f.form.evidence.joinToString("; "))
            if (f.form.mismatch) append(getString(R.string.device_model_number_says, f.form.prefixForm?.label))
        })
        phone.row(getString(R.string.device_row_displays), displaysText(f))

        val chip = category(getString(R.string.report_cat_chip))
        chip.row(getString(R.string.device_row_soc), f.soc.display)
        chip.row(getString(R.string.device_row_chip_maker), buildString {
            append(f.soc.vendor.label)
            if (f.socProps.manufacturer.isNotEmpty()) append(getString(R.string.device_soc_manufacturer_prop, f.socProps.manufacturer))
        })
        chip.row(getString(R.string.device_row_graphics), f.socProps.egl.ifEmpty { getString(R.string.device_not_reported) })
        chip.row(getString(R.string.device_row_abis), f.abis64.joinToString().ifEmpty { getString(R.string.device_none) })
        // Every image this phone takes: its CPU rule and what preparing it needs.
        val profile = Profiles.resolve(f).profile
        val images = profile?.images().orEmpty()
        chip.row(getString(R.string.device_row_cpu), f.cpu?.let { cpu ->
            if (images.isNotEmpty()) {
                "${cpu.summary}\n${CpuRules.presence(cpu)}\n" +
                    images.joinToString("\n") { getString(R.string.device_cpu_image_rule, it.shortName, CpuRules.forImage(it, cpu).title) }
            } else {
                val missing = CpuRules.missingForColorOs(cpu)
                "${cpu.summary}\n${CpuRules.presence(cpu)}\n" + getString(
                    R.string.device_cpu_needs,
                    CpuRules.COLOROS_REQUIRED.joinToString(", ") { it.uppercase(Locale.ROOT) },
                    if (missing.isEmpty()) getString(R.string.device_cpu_all_present)
                    else getString(R.string.device_cpu_missing, missing.joinToString(", ") { it.uppercase(Locale.ROOT) }),
                )
            }
        } ?: getString(R.string.device_not_reported))

        val sw = category(getString(R.string.report_cat_software))
        sw.row(getString(R.string.device_row_oneui), f.oneUi?.let { "$it (${f.oneUiRaw})" } ?: getString(R.string.device_not_found))
        sw.row(getString(R.string.device_row_android), getString(R.string.device_android_sdk, f.androidRelease, f.sdk))
        sw.row(getString(R.string.device_row_build_id), f.buildId.ifEmpty { getString(R.string.device_not_reported) })
        sw.row(getString(R.string.device_row_fingerprint), f.fingerprint.ifEmpty { getString(R.string.device_not_reported) })
        sw.row(getString(R.string.device_row_vendor_api), f.vendorApiLevel.ifEmpty { getString(R.string.device_not_reported) })
        sw.row(getString(R.string.device_row_kernel), f.kernel.ifEmpty { getString(R.string.device_not_reported) })

        val root = category(getString(R.string.report_cat_root))
        root.row(getString(R.string.device_row_root_manager), rootText(f))
        checkRootPref = root.row(
            getString(R.string.check_root_title),
            if (probing) getString(R.string.check_root_running) else probeText(probe),
            onClick = ::confirmRootCheck,
        )

        val storage = category(getString(R.string.report_cat_storage))
        storage.row(getString(R.string.device_row_free_space), f.storage?.let {
            getString(R.string.device_free_of, Units.bytes(it.freeBytes), Units.bytes(it.totalBytes)) +
                if (profile != null && images.isNotEmpty()) {
                    images.joinToString("\n") { image ->
                        getString(R.string.device_prepare_needs, image.shortName) +
                            Units.bytes(SpaceRule.toStage(image, profile.choice(image.id)?.let { c -> PackageSets.byId(c.packageSetId) }))
                    }
                } else {
                    getString(R.string.device_session_needs, Units.bytes(SpaceRule.TYPICAL_IMAGE_BYTES)) + Units.bytes(SpaceRule.required())
                }
        } ?: getString(R.string.device_not_reported))
        storage.row(getString(R.string.device_row_battery), f.battery?.let { b ->
            buildString {
                append("${b.levelPercent}%")
                append(if (b.charging) getString(R.string.device_charging) else getString(R.string.device_not_charging))
                b.temperatureC?.let { append(String.format(Locale.ROOT, ", %.1f °C", it)) }
            }
        } ?: getString(R.string.device_not_reported))

        val boot = category(getString(R.string.report_cat_boot))
        boot.row(getString(R.string.device_row_bootloader), when (f.flashLocked) {
            "1" -> getString(R.string.device_bootloader_locked)
            "0" -> getString(R.string.device_bootloader_unlocked)
            else -> getString(R.string.device_not_reported)
        })
        boot.row(getString(R.string.device_row_verified_boot), f.verifiedBootState.ifEmpty { getString(R.string.device_not_reported) })
        boot.row(getString(R.string.device_row_screen_lock), when (f.screenLockSet) {
            true -> getString(R.string.device_lock_set)
            false -> getString(R.string.device_none)
            null -> getString(R.string.device_not_reported)
        })
        boot.row(getString(R.string.report_readonly_title), getString(R.string.report_readonly_summary))
    }

    private fun displaysText(f: DeviceFacts): String {
        if (f.panels.isEmpty()) return getString(R.string.device_displays_none)
        val lines = f.panels.map { p ->
            val size = p.diagonalInches?.let { String.format(Locale.ROOT, ", %.1f in", it) } ?: ""
            "#${p.displayId} ${p.name}: ${p.widthPx} x ${p.heightPx} px$size"
        }.toMutableList()
        if (!f.panelsComplete) {
            lines += getString(R.string.device_displays_active_only)
        }
        return lines.joinToString("\n")
    }

    private fun rootText(f: DeviceFacts): String = buildString {
        append(f.rootKind.label)
        if (f.root.managerPackages.isNotEmpty()) append(getString(R.string.device_root_app, f.root.managerPackages.joinToString()))
        append(
            if (f.root.suPaths.isNotEmpty()) getString(R.string.device_su_visible, f.root.suPaths.joinToString())
            else getString(R.string.device_su_not_visible, getString(R.string.app_name)),
        )
        if (f.rootKind == RootKind.KERNELSU && f.root.suPaths.isEmpty()) {
            append(getString(R.string.device_kernelsu_note))
        }
    }

    private fun probeText(p: SuProbeResult?): String = when (p?.state) {
        null -> getString(R.string.check_root_summary)
        SuState.GRANTED -> getString(R.string.device_root_works, p.output)
        SuState.TIMEOUT -> getString(R.string.device_root_timeout, getString(R.string.app_name))
        SuState.NOT_FOUND -> getString(R.string.device_su_not_found, getString(R.string.app_name), p.output)
        SuState.DENIED -> getString(R.string.device_root_refused, p.output.ifEmpty { getString(R.string.probe_no_output) })
        SuState.ERROR -> getString(R.string.device_check_failed, p.output)
    }

    private fun confirmRootCheck() {
        if (probing) return
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.check_root_dialog_title)
            .setMessage(R.string.check_root_dialog_message)
            .setPositiveButton(R.string.check_root_run) { _, _ -> runRootCheck() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** The one root command of M1, started only from the dialog above. */
    private fun runRootCheck() {
        if (probing) return
        probing = true
        checkRootPref?.summary = getString(R.string.check_root_running)
        executor.execute {
            val result = SuProbe.runId()
            main.post {
                probing = false
                probe = result
                if (isAdded) refresh()
            }
        }
    }

    private fun verdictTitle(v: Verdict): CharSequence {
        val color = requireContext().getColor(
            when (v) {
                Verdict.COMPATIBLE -> R.color.verdict_ok
                Verdict.WARNING -> R.color.verdict_warn
                Verdict.NOT_SUPPORTED -> R.color.verdict_block
            },
        )
        return SpannableString(v.label).apply {
            setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun verdictSummary(r: CompatReport): String {
        val warns = r.count(Level.WARN)
        val blocks = r.count(Level.BLOCK)
        return when (r.verdict) {
            Verdict.COMPATIBLE -> getString(R.string.device_verdict_ok, CompatEvaluator.TESTED_SCOPE)
            Verdict.WARNING -> getString(R.string.device_verdict_warn, resources.getQuantityString(R.plurals.device_warnings_count, warns, warns), getString(R.string.report_warning_next))
            Verdict.NOT_SUPPORTED -> resources.getQuantityString(R.plurals.device_verdict_blocked, blocks, blocks)
        }
    }

    private fun levelIcon(level: Level): Drawable? {
        val ctx = requireContext()
        val (icon, color) = when (level) {
            Level.BLOCK -> OuiIcons.drawable.ic_oui_block to R.color.verdict_block
            Level.WARN -> OuiIcons.drawable.ic_oui_info to R.color.verdict_warn
            Level.OK -> OuiIcons.drawable.ic_oui_checkbox_checked to R.color.verdict_ok
            Level.INFO -> OuiIcons.drawable.ic_oui_info_outline to R.color.verdict_info
        }
        return ctx.getDrawable(icon)?.mutate()?.apply { setTint(ctx.getColor(color)) }
    }

    private fun category(title: String): PreferenceCategory {
        val c = PreferenceCategory(preferenceManager.context)
        c.title = title
        c.isIconSpaceReserved = false
        preferenceScreen.addPreference(c)
        return c
    }

    private fun PreferenceCategory.row(
        title: CharSequence,
        summary: CharSequence?,
        icon: Drawable? = null,
        onClick: (() -> Unit)? = null,
    ): Preference {
        val p = Preference(context)
        p.title = title
        p.summary = summary
        p.icon = icon
        p.isIconSpaceReserved = icon != null
        if (onClick == null) {
            p.isSelectable = false
        } else {
            p.setOnPreferenceClickListener { onClick(); true }
        }
        addPreference(p)
        return p
    }

    private fun restoreProbe(b: Bundle): SuProbeResult? {
        val state = b.getString(KEY_STATE)?.let { runCatching { SuState.valueOf(it) }.getOrNull() } ?: return null
        return SuProbeResult(
            state = state,
            uid = if (b.containsKey(KEY_UID)) b.getInt(KEY_UID) else null,
            context = b.getString(KEY_CONTEXT),
            output = b.getString(KEY_OUTPUT).orEmpty(),
        )
    }

    private companion object {
        const val KEY_STATE = "probe_state"
        const val KEY_UID = "probe_uid"
        const val KEY_CONTEXT = "probe_context"
        const val KEY_OUTPUT = "probe_output"
    }
}
