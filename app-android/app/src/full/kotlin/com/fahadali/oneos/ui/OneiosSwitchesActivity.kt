package com.fahadali.oneos.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosConf
import com.fahadali.oneos.core.model.OneiosConfLint.Issue
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosIkernelFeatures
import com.fahadali.oneos.core.model.OneiosIkernelGpuEngine
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosGunyahPrefs
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosToolJob
import dev.oneuiproject.oneui.layout.ToolbarLayout
import dev.oneuiproject.oneui.widget.SwitchItemView

/**
 * Switches (docs/oneios.md, "UI (2026-11-25)"): xnuhost's settings in config/xnuhost.conf,
 * from the staged runtime's catalog ([OneiosConf], [OneiosConfJob]), grouped by the catalog's groups. A toggle for an
 * on/off switch (a choice with an `off` value too: on is the default), a picker for the others; the help as the
 * summary, a badge for a switch not tested on a phone, its warning; a dot and Reset for one not at its default. Every
 * change is root's `conf set` or `conf unset` and the list is read again from root's answer. A runtime without the
 * catalog gets only Edit file. The primary button is Edit file.
 */
class OneiosSwitchesActivity : EdgeToEdgeActivity() {
    private lateinit var toolbar: ToolbarLayout
    private val ui = OneiosConfUi(this)
    private var unsubscribe: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_oneios_screen)
        toolbar = findViewById(R.id.oneios_toolbar)
        OneiosScreens.setUp(this, toolbar, getString(R.string.oneios_switches))
        applyEdgeToEdgeInsets(toolbar)
        toolbar.expandedSubtitle = getString(R.string.oneios_switches_next)
        findViewById<Button>(R.id.oneios_primary).apply {
            setText(R.string.oneios_switches_edit)
            setOnClickListener { startActivity(OneiosConfEditActivity.intent(this@OneiosSwitchesActivity)) }
        }
    }

    override fun onStart() {
        super.onStart()
        // The file may have changed in Edit file or via a new runtime or a PC's stage.
        if (!OneiosConfJob.state.busy) OneiosConfJob.load(this)
        // The list, its values and every answer of root (not the seconds of a write).
        val a = OneiosConfJob.observeBy({ listOf(it.loading, it.writing, it.loaded, it.catalog, it.noCatalog, it.show, it.problem, it.lastOp) }) { render() }
        val b = OneiosJob.observeBy({ listOf(it.status?.engine, it.status?.gunyahReady, it.status?.ikernelReady, it.status?.guestOs, it.status?.macosRootReady, it.status?.sessionOpen, it.status?.sessionReturning, it.busy) }) { render() }
        val tool = OneiosToolJob.observeBy({ it.busy }) { render() }
        unsubscribe = { a(); b(); tool() }
    }

    override fun onStop() {
        unsubscribe?.invoke()
        unsubscribe = null
        super.onStop()
    }

    private fun render() {
        if (isDestroyed) return
        val c = OneiosConfJob.state
        val column = findViewById<LinearLayout>(R.id.oneios_column)
        val scroll = findViewById<NestedScrollView>(R.id.oneios_scroll)
        val at = scroll.scrollY
        column.removeAllViews()
        val status = OneiosJob.state.status
        val session = status?.sessionOpen == true
        val returning = status?.sessionReturning == true
        val canWrite = c.loaded && OneiosConfJob.canWrite()
        val failure = ui.operation(c)?.takeUnless { c.busy || c.lastOp == "check" }

        val head = PrebootCards.section(column, gap = false)
        when {
            c.loading && !c.loaded -> PrebootCards.row(head, getString(R.string.oneios_switches_loading))
            c.writing -> PrebootCards.row(head, getString(R.string.oneios_switches_saving))
            failure != null -> {
                val action = if (c.lastOp == "load") {
                    OneiosErrors.Action(getString(R.string.oneios_switches_reload)) { OneiosConfJob.load(this) }
                } else {
                    OneiosErrors.Action(getString(R.string.oneios_switches_edit)) { startActivity(OneiosConfEditActivity.intent(this)) }
                }
                OneiosErrors.row(this, head, failure, action)
            }
            returning -> PrebootCards.row(head, getString(R.string.oneios_page_sub_returning), getString(R.string.oneios_switches_session_returning))
            session -> PrebootCards.row(head, getString(R.string.oneios_page_sub_open), getString(R.string.oneios_switches_session))
            c.loaded && c.noCatalog && c.tool -> PrebootCards.row(head, getString(R.string.oneios_switches_edit), getString(R.string.oneios_conf_no_rules))
            c.loaded && c.noCatalog -> PrebootCards.row(head, getString(R.string.oneios_switches_old, OneiosConf.FIRST_RUNTIME), getString(R.string.oneios_switches_old_line))
            else -> PrebootCards.row(head, getString(R.string.oneios_switches_next), getString(R.string.oneios_switches_line))
        }
        val show = c.show
        val errors = c.saved?.errors.orEmpty()
        val warnings = c.saved?.warnings.orEmpty()
        if (errors.isNotEmpty()) {
            val bad = PrebootCards.section(column, getString(R.string.oneios_conf_error_count, errors.size))
            fun open(issue: Issue) =
                OneiosErrors.Action(getString(R.string.oneios_switches_edit)) {
                    startActivity(OneiosConfEditActivity.intent(this, issue.line))
                }
            OneiosErrors.row(this, bad, ui.failure(errors.first()), open(errors.first()))
            if (errors.size > 1) PrebootCards.row(bad, getString(R.string.oneios_conf_review), chevron = true) {
                ui.review(errors, warnings = false) { OneiosErrors.show(this, ui.failure(it), open(it)) }
            }
        }
        if (warnings.isNotEmpty()) {
            val warn = PrebootCards.section(column)
            PrebootCards.row(warn, getString(R.string.oneios_conf_warning_count, warnings.size),
                getString(R.string.oneios_conf_warning_info), chevron = true) {
                ui.warnings(warnings, R.string.oneios_switches_edit) { startActivity(OneiosConfEditActivity.intent(this, it.line)) }
            }
        }
        val gpuEngineRow = c.catalog?.let { catalog -> show?.let { OneiosConf.ikernelGpuEngineRow(catalog, it) } }
        var placedGpuEngineTop = false
        if (status?.runtime != null) {
            val engine = OneiosGunyahPrefs.engine(this, status, show?.let { OneiosConf.engineOf(it) } ?: status.engine)
            val engineCard = PrebootCards.section(column, getString(R.string.oneios_engine_title))
            val engineTitle = when (engine) {
                OneiosEngine.IKERNEL -> getString(R.string.oneios_engine_ikernel_badge)
                OneiosEngine.GUNYAH -> getString(if (OneiosGunyahPrefs.testedHere()) R.string.oneios_engine_gunyah_badge else R.string.oneios_engine_gunyah_untested_badge)
                OneiosEngine.XNU -> engine.label
            }
            PrebootCards.row(
                engineCard,
                engineTitle,
                OneiosActions.engineSummary(this, engine, status.ikernelReady),
                chevron = !OneiosJob.automaticProfile,
                enabled = canWrite && !OneiosJob.automaticProfile,
            ) { OneiosActions.askEngine(this, engine) }
            if (status.ikernelReady && engine == OneiosEngine.IKERNEL) {
                val guestCard = PrebootCards.section(column, getString(R.string.oneios_guest_os_title))
                PrebootCards.row(
                    guestCard,
                    OneiosActions.guestOsTitle(this, status),
                    OneiosActions.guestOsSummary(this, status),
                    chevron = true,
                    enabled = canWrite,
                ) { OneiosActions.askGuestOs(this, status) }
                if (gpuEngineRow != null) {
                    placedGpuEngineTop = true
                    val gpuCard = PrebootCards.section(column, getString(R.string.oneios_ikernel_gpu_engine_title))
                    val gpuTitle = gpuEngineLabel(gpuEngineRow.value)
                    val gpuSummary = summary(gpuEngineRow)
                    val gpuRowView = PrebootCards.row(gpuCard, gpuTitle, gpuSummary, chevron = true, enabled = canWrite) {
                        pickIkernelGpuEngine(gpuEngineRow)
                    }
                    if (gpuEngineRow.changed) gpuRowView.setOnLongClickListener { confirmReset(gpuEngineRow); true }
                }
            }
        }
        val hardware = c.catalog?.let { catalog -> show?.let { OneiosConf.hardwareSettings(catalog, it) } }.orEmpty()
        if (hardware.isNotEmpty()) {
            val card = PrebootCards.section(column, getString(R.string.oneios_hardware_options))
            for (setting in hardware) hardwareRow(card, setting, canWrite)
        }
        val hiddenGroupKeys = hardware.mapTo(hashSetOf()) { it.feature.key }
        if (placedGpuEngineTop) hiddenGroupKeys += OneiosIkernelGpuEngine.SWITCH_NAME
        val ikernelFallback = c.catalog?.let { catalog -> show?.let { OneiosConf.ikernelFeaturesFallbackRow(catalog, it) } }
        var placedIkernelFallback = false
        for (g in c.groups) {
            val baseRows = g.rows.filter { it.switch.name !in hiddenGroupKeys }
            val rows = if (!placedIkernelFallback && ikernelFallback != null && g.name.equals(ikernelFallback.switch.group, ignoreCase = true)) {
                placedIkernelFallback = true
                baseRows + ikernelFallback
            } else baseRows
            if (rows.isEmpty()) continue
            val card = PrebootCards.section(column, g.name)
            for (r in rows) row(card, r, canWrite)
        }
        if (!placedIkernelFallback && ikernelFallback != null) {
            val card = PrebootCards.section(column, ikernelFallback.switch.group)
            row(card, ikernelFallback, canWrite)
        }
        invalidateOptionsMenu()
        scroll.post { scroll.scrollTo(0, if (failure != null) 0 else at) }
    }

    private fun hardwareRow(card: LinearLayout, setting: OneiosConf.HardwareSetting, canWrite: Boolean) {
        val feature = setting.feature
        val title = getString(when (feature) {
            OneiosConf.HardwareFeature.PEN -> R.string.oneios_hardware_pen
            OneiosConf.HardwareFeature.MOTION -> R.string.oneios_hardware_motion
            OneiosConf.HardwareFeature.HAPTICS -> R.string.oneios_hardware_haptics
            OneiosConf.HardwareFeature.WIFI -> R.string.oneios_hardware_wifi
            OneiosConf.HardwareFeature.VIDEO_ENCODER -> R.string.oneios_hardware_encoder
            OneiosConf.HardwareFeature.TAP_TO_WAKE -> R.string.oneios_hardware_tap_wake
        })
        val values = listOf(null, feature.onValue, feature.offValue)
        val labels = listOf(
            getString(R.string.oneios_hardware_device_default),
            getString(if (feature.onValue == "auto") R.string.oneios_hardware_auto else R.string.oneios_hardware_on),
            getString(R.string.oneios_hardware_off),
        )
        val selection = values.indexOf(setting.override)
        val current = labels.getOrNull(selection) ?: getString(R.string.oneios_hardware_custom, setting.override.orEmpty())
        PrebootCards.row(card, title, current, chevron = true, enabled = canWrite) {
            AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(labels.toTypedArray(), selection) { dialog, i ->
                    if (values[i] != setting.override) OneiosConfJob.change(this, listOf(setting.change(values[i])))
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /** The summary: the help, the value of a picker, the kernel's need, the phone badge and the warning in colour. */
    private fun summary(r: OneiosConf.Row): CharSequence {
        val s = r.switch
        val b = SpannableStringBuilder()
        fun line(text: CharSequence, color: Int? = null) {
            if (b.isNotEmpty()) b.append('\n')
            val from = b.length
            b.append(text)
            if (color != null) b.setSpan(ForegroundColorSpan(getColor(color)), from, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        s.badge?.let { line(it.replaceFirstChar { c -> c.uppercase() }, if (it == "broken") R.color.oneios_check_fail else R.color.oneios_check_skipped) }
        s.help?.let { line(it) }
        if (s.name == OneiosIkernelFeatures.SWITCH_NAME) {
            val summaryText = OneiosIkernelFeatures.summary(r.value) ?: getString(R.string.oneios_switches_ikernel_all_on)
            line(summaryText, if (r.changed) R.color.preboot_primary else null)
        } else if (s.name == OneiosIkernelGpuEngine.SWITCH_NAME) {
            line(gpuEngineLabel(r.value), if (r.changed) R.color.preboot_primary else null)
        } else if (s.control != OneiosConf.Control.TOGGLE) {
            line(getString(R.string.oneios_switches_value, r.value ?: getString(R.string.oneios_switches_default_none), s.default ?: getString(R.string.oneios_switches_default_none)),
                if (r.changed) R.color.preboot_primary else null)
        } else if (r.changed) line(getString(R.string.oneios_switches_changed), R.color.preboot_primary)
        if (s.needsKernel) line(getString(R.string.oneios_switches_kernel))
        s.warning?.let { line(it, R.color.oneios_check_fail) }
        return b
    }

    private fun row(card: LinearLayout, r: OneiosConf.Row, canWrite: Boolean) {
        val s = r.switch
        val summary = summary(r)
        if (s.control == OneiosConf.Control.TOGGLE) {
            val v = SwitchItemView(this)
            val previous = card.getChildAt(card.childCount - 1)
            v.showTopDivider = previous is SwitchItemView || previous is dev.oneuiproject.oneui.widget.CardItemView
            v.title = s.title
            v.summaryOn = summary
            v.summaryOff = summary
            v.isChecked = r.on == true
            v.showBadge = r.changed
            v.isEnabled = canWrite
            v.onCheckedChangedListener = { _: Int, on: Boolean -> OneiosConf.toggle(r, on)?.let { OneiosConfJob.change(this, listOf(it)) } }
            if (r.changed) v.setOnLongClickListener { confirmReset(r); true }
            v.contentDescription = listOf(s.title, summary).joinToString(", ")
            card.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        } else {
            val v = PrebootCards.row(card, s.title, summary, chevron = true, enabled = canWrite) { pick(r) }
            if (r.changed) v.setOnLongClickListener { confirmReset(r); true }
        }
    }

    /** A picker for a choice, a number or a text; Reset when the switch is not at its default. */
    private fun pick(r: OneiosConf.Row) {
        val s = r.switch
        if (s.name == OneiosIkernelFeatures.SWITCH_NAME) {
            pickIkernelFeatures(r)
            return
        }
        if (s.name == OneiosIkernelGpuEngine.SWITCH_NAME) {
            pickIkernelGpuEngine(r)
            return
        }
        val d = AlertDialog.Builder(this).setTitle(s.title)
        if (s.control == OneiosConf.Control.CHOICE && !s.values.isNullOrEmpty()) {
            val values = s.values!!
            val labels = values.map { v -> if (v == s.default) getString(R.string.oneios_switches_is_default, v) else v }.toTypedArray()
            d.setSingleChoiceItems(labels, values.indexOf(r.value)) { dialog, i ->
                OneiosConf.change(r, values[i])?.let { OneiosConfJob.change(this, listOf(it)) }
                dialog.dismiss()
            }
            d.setNegativeButton(android.R.string.cancel, null)
            if (r.changed) d.setNeutralButton(R.string.oneios_switches_reset) { _, _ -> OneiosConfJob.change(this, listOf(OneiosConf.reset(r))) }
            d.show()
        } else {
            pickRawText(r)
        }
    }

    private fun gpuEngineLabel(value: String?): String = when (OneiosIkernelGpuEngine.parse(value)) {
        OneiosIkernelGpuEngine.Engine.NATIVEMETAL -> getString(R.string.oneios_ikernel_gpu_engine_nativemetal_value)
        OneiosIkernelGpuEngine.Engine.REIMS -> getString(R.string.oneios_ikernel_gpu_engine_reims_value)
    }

    /** Friendly single-choice picker for `ikernel-gpu-engine` (Metal2Vulkan + Reims default vs UniXNU NativeMetal). */
    private fun pickIkernelGpuEngine(r: OneiosConf.Row) {
        val engines = listOf(OneiosIkernelGpuEngine.Engine.REIMS, OneiosIkernelGpuEngine.Engine.NATIVEMETAL)
        val labels = Array<CharSequence>(engines.size) { i ->
            val (titleRes, summaryRes) = when (engines[i]) {
                OneiosIkernelGpuEngine.Engine.REIMS ->
                    R.string.oneios_ikernel_gpu_engine_reims_title to R.string.oneios_ikernel_gpu_engine_reims_summary
                OneiosIkernelGpuEngine.Engine.NATIVEMETAL ->
                    R.string.oneios_ikernel_gpu_engine_nativemetal_title to R.string.oneios_ikernel_gpu_engine_nativemetal_summary
            }
            SpannableStringBuilder().apply {
                append(getString(titleRes))
                setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val descStart = length
                append('\n').append(getString(summaryRes))
                setSpan(ForegroundColorSpan(getColor(R.color.preboot_secondary)), descStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.85f), descStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val selected = engines.indexOf(OneiosIkernelGpuEngine.parse(r.value))
        val d = AlertDialog.Builder(this)
            .setTitle(getString(R.string.oneios_ikernel_gpu_engine_title))
            .setSingleChoiceItems(labels, selected) { dialog, i ->
                OneiosConf.change(r, engines[i].value)?.let { OneiosConfJob.change(this, listOf(it)) }
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (r.changed) d.setNeutralButton(R.string.oneios_switches_reset) { _, _ -> OneiosConfJob.change(this, listOf(OneiosConf.reset(r))) }
        d.show()
    }

    /** Multi-choice checklist for the 10 known iDroid features, preserving unknown future tokens, plus raw text editor. */
    private fun pickIkernelFeatures(r: OneiosConf.Row) {
        val parsed = OneiosIkernelFeatures.parse(r.value)
        val features = OneiosIkernelFeatures.KNOWN
        val checked = BooleanArray(features.size) { i -> parsed.isEnabled(features[i].name) }
        val labels = Array<CharSequence>(features.size) { i ->
            val f = features[i]
            SpannableStringBuilder().apply {
                append(f.title)
                setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val nameStart = length
                append(" (${f.name})")
                setSpan(ForegroundColorSpan(getColor(R.color.preboot_secondary)), nameStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.85f), nameStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val descStart = length
                append('\n').append(f.summary)
                setSpan(ForegroundColorSpan(getColor(R.color.preboot_secondary)), descStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.85f), descStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        AlertDialog.Builder(this)
            .setTitle(r.switch.title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val disabled = LinkedHashSet<String>()
                for (i in features.indices) {
                    if (!checked[i]) disabled += features[i].name
                }
                val formatted = OneiosIkernelFeatures.format(disabled, parsed.extraTokens)
                val change = if (formatted.isEmpty()) OneiosConf.reset(r)
                else OneiosConf.Change.Put(OneiosIkernelFeatures.SWITCH_NAME, formatted)
                OneiosConfJob.change(this, listOf(change))
            }
            .setNeutralButton(R.string.oneios_switches_edit_raw) { _, _ -> pickRawText(r) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickRawText(r: OneiosConf.Row) {
        val s = r.switch
        val d = AlertDialog.Builder(this).setTitle(s.title)
        val input = EditText(this).apply {
            isSingleLine = true
            setText(r.value.orEmpty())
            if (s.control == OneiosConf.Control.NUMBER) {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                if (s.min != null && s.max != null) hint = getString(R.string.oneios_switches_number_hint, s.min!!.toInt(), s.max!!.toInt())
            } else if (s.name == OneiosIkernelFeatures.SWITCH_NAME) {
                hint = getString(R.string.oneios_switches_ikernel_raw_hint)
            }
        }
        val frame = FrameLayout(this).apply {
            val p = PrebootCards.dp(input, 24)
            setPadding(p, p / 3, p, 0)
            addView(input)
        }
        d.setView(frame).setPositiveButton(android.R.string.ok, null)
        val dialog = d.setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val v = input.text?.toString().orEmpty().trim()
                val why = s.problem(v)
                if (why != null) input.error = why
                else {
                    val change = if (s.name == OneiosIkernelFeatures.SWITCH_NAME && v.isEmpty()) OneiosConf.reset(r)
                    else OneiosConf.change(r, v)
                    change?.let { OneiosConfJob.change(this, listOf(it)) }
                    dialog.dismiss()
                }
            }
        }
        if (r.changed) dialog.setButton(AlertDialog.BUTTON_NEUTRAL, getString(R.string.oneios_switches_reset)) { _, _ -> OneiosConfJob.change(this, listOf(OneiosConf.reset(r))) }
        dialog.show()
    }

    private fun confirmReset(r: OneiosConf.Row) {
        if (!OneiosConfJob.canWrite()) return
        AlertDialog.Builder(this).setTitle(r.switch.title)
            .setMessage(getString(R.string.oneios_switches_value, r.value.orEmpty(), r.switch.default ?: getString(R.string.oneios_switches_default_none)))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_switches_reset) { _, _ -> OneiosConfJob.change(this, listOf(OneiosConf.reset(r))) }.show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val c = OneiosConfJob.state
        menu.add(Menu.NONE, M_RELOAD, Menu.NONE, R.string.oneios_switches_reload).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            isEnabled = !c.busy
        }
        if (resetChanges(c).isNotEmpty()) menu.add(Menu.NONE, M_RESET_ALL, Menu.NONE, R.string.oneios_switches_reset_all).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            isEnabled = OneiosConfJob.canWrite() && OneiosJob.state.status?.sessionOpen != true
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            M_RELOAD -> OneiosConfJob.load(this)
            M_RESET_ALL -> {
                AlertDialog.Builder(this).setTitle(R.string.oneios_switches_reset_all).setMessage(R.string.oneios_switches_reset_all_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.oneios_switches_reset) { _, _ ->
                        val changes = resetChanges(OneiosConfJob.state).take(OneiosConf.MAX_CHANGES)
                        OneiosConfJob.change(this, changes)
                    }.show()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun resetChanges(c: OneiosConfJob.State): List<OneiosConf.Change> {
        val hardware = c.catalog?.let { catalog -> c.show?.let { OneiosConf.hardwareSettings(catalog, it) } }.orEmpty()
        val defaults = hardware.filter { it.override != null }.map { it.change(null) }
        val advanced = c.groups.flatMap { it.rows }.filter { it.changed }.map(OneiosConf::reset)
        val fallback = c.catalog?.let { catalog -> c.show?.let { OneiosConf.ikernelFeaturesFallbackRow(catalog, it) } }
            ?.takeIf { it.changed }?.let { listOf(OneiosConf.reset(it)) }.orEmpty()
        val gpuEngine = c.catalog?.let { catalog -> c.show?.let { OneiosConf.ikernelGpuEngineRow(catalog, it) } }
            ?.takeIf { it.changed }?.let { listOf(OneiosConf.reset(it)) }.orEmpty()
        return (defaults + advanced + fallback + gpuEngine).distinctBy { it.name }
    }

    companion object {
        private const val M_RELOAD = 1
        private const val M_RESET_ALL = 2

        fun intent(ctx: Context): Intent = Intent(ctx, OneiosSwitchesActivity::class.java)
    }
}
