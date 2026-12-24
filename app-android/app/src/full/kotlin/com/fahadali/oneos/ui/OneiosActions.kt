package com.fahadali.oneos.ui

import android.os.Bundle
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosConf
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosFix
import com.fahadali.oneos.core.model.OneiosImageChoice
import com.fahadali.oneos.core.model.OneiosKind
import com.fahadali.oneos.core.model.OneiosPlain
import com.fahadali.oneos.core.model.OneiosSystem
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.core.root.OneiosCorefp
import com.fahadali.oneos.core.root.OneiosFlow
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosGunyahPrefs
import com.fahadali.oneos.session.OneiosIkernelPrefs
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosToolJob

/**
 * The system picker for a runtime package or the image set, registered by the activity that shows the
 * iOS flow (before it starts, as ActivityResult wants). The kind asked for survives recreation.
 */
internal class OneiosPicker(private val a: AppCompatActivity, saved: Bundle?) {
    private var kind: OneiosKind =
        if (saved?.getString(KEY_KIND) == OneiosKind.RUNTIME.word) OneiosKind.RUNTIME else OneiosKind.IMAGE
    private var kernelcache: Boolean = saved?.getBoolean(KEY_KERNELCACHE) == true

    private val launcher: ActivityResultLauncher<Array<String>> =
        a.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                if (!OneiosJob.canStart()) {
                    OneiosErrors.busy(a, step())
                    return@registerForActivityResult
                }
                if (kernelcache) OneiosJob.importKernelcache(a, uri) else OneiosJob.importFile(a, kind, uri)
                OneiosActions.showProgress(a)
            }
        }

    fun save(out: Bundle) {
        out.putString(KEY_KIND, kind.word)
        out.putBoolean(KEY_KERNELCACHE, kernelcache)
    }

    fun pick(what: OneiosKind) {
        if (OneiosJob.state.busy) return OneiosErrors.busy(a,
            if (what == OneiosKind.RUNTIME) R.string.oneios_running_import_runtime else R.string.oneios_running_import_image)
        kind = what
        kernelcache = false
        launch(arrayOf("application/zstd", "application/octet-stream", "*/*"))
    }

    /** Apple's decoded kernelcache for a phone-built kernel (any file: it is checked against the profile's pin). */
    fun pickKernelcache() {
        if (OneiosJob.state.busy) return OneiosErrors.busy(a, R.string.oneios_running_stage_kb)
        kernelcache = true
        launch(arrayOf("application/octet-stream", "*/*"))
    }

    private fun step(): Int = when {
        kernelcache -> R.string.oneios_running_stage_kb
        kind == OneiosKind.RUNTIME -> R.string.oneios_running_import_runtime
        else -> R.string.oneios_running_import_image
    }

    private fun launch(types: Array<String>) {
        try {
            launcher.launch(types)
        } catch (e: RuntimeException) {
            OneiosErrors.show(a, step(), OneiosFailure.cause(e), R.string.oneios_error_picker_hint)
        }
    }

    private companion object {
        const val KEY_KIND = "oneios_pick_kind"
        const val KEY_KERNELCACHE = "oneios_pick_kernelcache"
    }
}

/**
 * What the iOS screens' buttons do ([OneiosFlow.Next]), as FixActions is the Android guests': each one
 * starts one job of [OneiosJob] (the root verbs as before) or asks first. A download or an import shows
 * its progress on Set up iOS 27 (OneiosSetupActivity), as an Android system's setup does on Setting up.
 */
internal object OneiosActions {

    /** The button text for [next]; null when there is no button. */
    fun label(a: AppCompatActivity, next: OneiosFlow.Next): String? = when (next) {
        OneiosFlow.Next.WAIT, OneiosFlow.Next.NOT_THIS_PHONE -> null
        OneiosFlow.Next.SWITCH -> a.getString(R.string.oneios_switch)
        OneiosFlow.Next.CHECK_AGAIN -> OneiosPlain.label(OneiosFix.CHECK_AGAIN)
        OneiosFlow.Next.REPAIR_IKERNEL -> OneiosPlain.label(OneiosFix.REPAIR_IKERNEL)
        OneiosFlow.Next.RUNTIME_ENGINE -> a.getString(R.string.oneios_engine_title)
        OneiosFlow.Next.GET_RUNTIME -> OneiosPlain.label(OneiosFix.GET_RUNTIME)
        OneiosFlow.Next.DOWNLOAD_RUNTIME -> OneiosPlain.label(OneiosFix.DOWNLOAD_RUNTIME)
        OneiosFlow.Next.IMPORT_RUNTIME -> OneiosPlain.label(OneiosFix.IMPORT_RUNTIME)
        OneiosFlow.Next.IMPORT_IMAGE -> OneiosPlain.label(OneiosFix.IMPORT_IMAGE)
        OneiosFlow.Next.BACK_TO_ONE_UI -> OneiosPlain.label(OneiosFix.BACK_TO_ONE_UI)
        OneiosFlow.Next.REMOVE -> OneiosPlain.label(OneiosFix.REMOVE)
        OneiosFlow.Next.SESSION_LOGS -> OneiosPlain.label(OneiosFix.SESSION_LOGS)
    }

    fun run(a: AppCompatActivity, next: OneiosFlow.Next, picker: OneiosPicker) {
        if (OneiosJob.state.busy && next != OneiosFlow.Next.SESSION_LOGS) {
            return OneiosErrors.show(a, OneiosFailure(label(a, next) ?: a.getString(R.string.oneios_title),
                a.getString(R.string.oneios_error_busy), a.getString(R.string.oneios_error_check)))
        }
        when (next) {
            OneiosFlow.Next.WAIT, OneiosFlow.Next.NOT_THIS_PHONE -> Unit
            OneiosFlow.Next.CHECK_AGAIN -> OneiosJob.refresh(a)
            OneiosFlow.Next.REPAIR_IKERNEL -> askRepairIkernel(a)
            OneiosFlow.Next.RUNTIME_ENGINE -> askEngine(a)
            OneiosFlow.Next.GET_RUNTIME -> askRuntime(a, picker)
            OneiosFlow.Next.DOWNLOAD_RUNTIME -> download(a, null)
            OneiosFlow.Next.IMPORT_RUNTIME -> picker.pick(OneiosKind.RUNTIME)
            OneiosFlow.Next.IMPORT_IMAGE -> askImage(a, picker)
            OneiosFlow.Next.BACK_TO_ONE_UI -> OneiosJob.backToOneUi(a)
            OneiosFlow.Next.REMOVE -> confirmRemove(a)
            OneiosFlow.Next.SESSION_LOGS -> a.startActivity(OneiosLogsActivity.intent(a))
            OneiosFlow.Next.SWITCH -> OneiosSwitchConfirm.show(a)
        }
    }

    /** iOS 27's page shows a download or an import while it runs, in its checklist (opened from another screen). */
    fun showProgress(a: AppCompatActivity) {
        if (a !is OneiosActivity && OneiosJob.state.copying) a.startActivity(OneiosActivity.intent(a))
    }

    fun download(a: AppCompatActivity, tag: String?) {
        OneiosJob.downloadRuntime(a, tag)
        showProgress(a)
    }

    /** One choice of a [choose] list: its name, and under it in smaller, quieter text what it does. */
    private fun choice(a: AppCompatActivity, title: Int, line: Int): CharSequence {
        val t = a.getString(title)
        val l = a.getString(line)
        return android.text.SpannableStringBuilder(t).append('\n').append(l).apply {
            val from = t.length + 1
            setSpan(android.text.style.RelativeSizeSpan(0.85f), from, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.ForegroundColorSpan(a.getColor(R.color.preboot_secondary)), from, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** A list of ways, the recommended one first; each item's action runs when it is tapped. */
    private fun choose(a: AppCompatActivity, title: Int, items: List<Pair<CharSequence, () -> Unit>>) {
        AlertDialog.Builder(a).setTitle(title)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /**
     * The runtime step: where the runtime comes from, as a list with the recommended way first (OneiOS's latest
     * release), then an older release by its tag, then a file the user has. Before 2026-11-22 this was "Do you have the
     * file? Yes / No, download it", where the usual way was the second button.
     */
    fun askRuntime(a: AppCompatActivity, picker: OneiosPicker) = choose(
        a, R.string.oneios_runtime_choose_title,
        listOf(
            choice(a, R.string.oneios_runtime_choice_download, R.string.oneios_runtime_choice_download_line) to { download(a, null) },
            choice(a, R.string.oneios_runtime_choice_tag, R.string.oneios_runtime_choice_tag_line) to { askTag(a) },
            choice(a, R.string.oneios_runtime_choice_file, R.string.oneios_runtime_choice_file_line) to { picker.pick(OneiosKind.RUNTIME) },
        ),
    )

    /**
     * Runtime engine summary line for [OneiosActivity] and [OneiosSwitchesActivity], combining the active engine
     * selection with whether the staged runtime includes both native executables.
     */
    fun engineSummary(a: android.content.Context, engine: OneiosEngine, ikernelAvailable: Boolean): String = a.getString(
        when (engine) {
            OneiosEngine.IKERNEL -> if (ikernelAvailable) R.string.oneios_engine_state_ikernel_avail else R.string.oneios_engine_state_ikernel_missing
            OneiosEngine.GUNYAH -> if (OneiosGunyahPrefs.testedHere()) R.string.oneios_engine_state_gunyah else R.string.oneios_engine_state_gunyah_untested
            OneiosEngine.XNU -> when {
                !ikernelAvailable && OneiosIkernelPrefs.pendingIkernel(a) -> R.string.oneios_engine_state_ikernel_pending
                ikernelAvailable -> R.string.oneios_engine_state_xnu_avail
                else -> R.string.oneios_engine_state_xnu_missing
            }
        },
    )

    private fun askRepairIkernel(a: AppCompatActivity) {
        val detail = OneiosJob.state.flow.problem?.let { OneiosErrors.preview(OneiosFailure.of("", it)).detail }.orEmpty()
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_repair_ikernel_title)
            .setMessage(a.getString(R.string.oneios_repair_ikernel_about) + "\n\n" + detail)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.oneios_engine_title) { _, _ -> askEngine(a) }
            .setPositiveButton(OneiosPlain.label(OneiosFix.REPAIR_IKERNEL)) { _, _ -> startRepairIkernel(a) }
            .show()
    }

    fun startRepairIkernel(a: AppCompatActivity) {
        if (OneiosJob.canStart()) OneiosJob.repairIkernel(a)
        else OneiosErrors.show(a, R.string.oneios_running_repair_ikernel, a.getString(R.string.oneios_repair_ikernel_busy), R.string.oneios_error_check)
    }

    /** Why this phone cannot run Gunyah, as root's probe found it. Null: it may try. */
    fun gunyahBlock(st: OneiosStatus?): Int? = when {
        st?.gunyahDevice == false -> R.string.oneios_engine_gunyah_no_device
        st?.gunyahBlocked == "firmware" -> R.string.oneios_engine_gunyah_firmware
        st?.gunyahBlocked == "reset" -> R.string.oneios_engine_gunyah_reset
        st?.gunyahBlocked == "refused" -> R.string.oneios_engine_gunyah_refused
        else -> null
    }

    /**
     * Runs [go] once the user accepted that Gunyah is alpha and not tested on this phone. The question comes once per
     * phone, before the first thing that uses Gunyah: the engine pick, the guest's setup or a switch. Never on the
     * Galaxy S25, where it was tested.
     */
    fun withGunyahDisclaimer(a: AppCompatActivity, go: () -> Unit) {
        if (!OneiosGunyahPrefs.needsDisclaimer(a)) return go()
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_gunyah_alpha_title)
            .setMessage(R.string.oneios_gunyah_alpha_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_gunyah_alpha_accept) { _, _ ->
                OneiosGunyahPrefs.acceptDisclaimer(a)
                go()
            }
            .show()
    }

    fun askPrepareGunyah(a: AppCompatActivity, st: OneiosStatus?) {
        val no = gunyahBlock(st) ?: return withGunyahDisclaimer(a) { confirmPrepareGunyah(a) }
        OneiosErrors.show(a, R.string.oneios_error_engine, a.getString(no), R.string.oneios_engine_unavailable_toast, allowReport = false)
    }

    private fun confirmPrepareGunyah(a: AppCompatActivity) {
        if (!OneiosJob.canStart()) return OneiosErrors.busy(a, R.string.oneios_gunyah_prepare)
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_gunyah_prepare)
            .setMessage(R.string.oneios_gunyah_prepare_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_gunyah_prepare_start) { _, _ -> OneiosJob.prepareGunyah(a) }
            .show()
    }

    /** The guest's own iOS data goes too, so it is asked first. */
    fun confirmResetGunyah(a: AppCompatActivity) {
        if (!OneiosJob.canStart() || OneiosToolJob.state.busy) return OneiosErrors.busy(a, R.string.oneios_gunyah_reset)
        AlertDialog.Builder(a).setTitle(R.string.oneios_gunyah_reset).setMessage(R.string.oneios_gunyah_reset_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_gunyah_reset_run) { _, _ -> OneiosJob.resetGunyah(a) }.show()
    }

    /**
     * Picker for switching between Hosted XNU (`xnu`) and iKernel (Native) (`ikernel`) in `config/xnuhost.conf`, and
     * Gunyah (alpha, on every phone with /dev/gunyah), which the app keeps itself ([OneiosGunyahPrefs]).
     */
    fun askEngine(a: AppCompatActivity, current: OneiosEngine? = null) {
        val st = OneiosJob.state.status
        if (st?.sessionOpen == true || st?.sessionReturning == true || !OneiosConfJob.canWrite()) {
            OneiosErrors.show(a, R.string.oneios_error_engine, a.getString(R.string.oneios_error_busy), R.string.oneios_error_engine_hint, allowReport = false)
            return
        }
        val confEngine = OneiosConfJob.state.show?.let { OneiosConf.engineOf(it) } ?: st?.engine ?: OneiosEngine.XNU
        val active = current ?: OneiosGunyahPrefs.engine(a, st, confEngine)
        val available = st?.ikernelReady == true
        val xnuTitle = a.getString(R.string.oneios_engine_xnu).let {
            if (active == OneiosEngine.XNU) a.getString(R.string.oneios_engine_selected, it) else it
        }
        val ikernelTitle = a.getString(R.string.oneios_engine_ikernel_badge).let {
            if (active == OneiosEngine.IKERNEL) a.getString(R.string.oneios_engine_selected, it) else it
        }
        val ikernelLine = a.getString(if (available) R.string.oneios_engine_ikernel_line else R.string.oneios_engine_ikernel_missing)
        val gunyahTitle = a.getString(if (OneiosGunyahPrefs.testedHere()) R.string.oneios_engine_gunyah_badge else R.string.oneios_engine_gunyah_untested_badge).let {
            if (active == OneiosEngine.GUNYAH) a.getString(R.string.oneios_engine_selected, it) else it
        }
        val gunyahNo = gunyahBlock(st)
        val gunyahLine = a.getString(
            when {
                gunyahNo != null -> gunyahNo
                OneiosGunyahPrefs.testedHere() -> R.string.oneios_engine_gunyah_line
                else -> R.string.oneios_engine_gunyah_untested_line
            },
        )
        val ikernelRecommended = OneiosSystem.ikernelRecommendedOn(
            OneiosJob.resolvedProfile(),
            st?.image?.build,
            android.os.Build.MODEL,
        )
        val xnuOption = pair(a, xnuTitle, a.getString(R.string.oneios_engine_xnu_line)) to {
            OneiosGunyahPrefs.pickConfEngine(a)
            OneiosIkernelPrefs.recordKeepXnu(a)
            OneiosConfJob.setEngine(a, OneiosEngine.XNU)
        }
        val ikernelOption = pair(a, ikernelTitle, ikernelLine) to {
            if (!available) {
                OneiosErrors.show(a, R.string.oneios_error_engine, a.getString(R.string.oneios_engine_ikernel_missing), R.string.oneios_engine_unavailable_toast, allowReport = false)
            } else {
                OneiosGunyahPrefs.pickConfEngine(a)
                OneiosConfJob.setEngine(a, OneiosEngine.IKERNEL)
            }
        }
        val gunyahOption = pair(a, gunyahTitle, gunyahLine) to {
            if (gunyahNo != null) {
                OneiosErrors.show(a, R.string.oneios_error_engine, a.getString(gunyahNo), R.string.oneios_engine_unavailable_toast, allowReport = false)
            } else {
                withGunyahDisclaimer(a) {
                    OneiosGunyahPrefs.pickGunyah(a)
                    OneiosIkernelPrefs.setPendingLatest(a, false)
                    OneiosJob.refresh(a)
                }
            }
        }
        val ordered = if (ikernelRecommended) {
            listOf(ikernelOption, xnuOption, gunyahOption)
        } else {
            listOf(xnuOption, ikernelOption, gunyahOption)
        }
        choose(a, R.string.oneios_engine_title, ordered)
    }

    /** Active Guest OS label for [OneiosSwitchesActivity]. */
    fun guestOsTitle(a: android.content.Context, st: OneiosStatus): String = a.getString(
        if (st.guestOs == OneiosStatus.GUEST_OS_MACOS) R.string.oneios_guest_os_macos_label else R.string.oneios_guest_os_ios_label,
    )

    /** Active Guest OS + macOS root readiness summary for [OneiosActivity] and [OneiosSwitchesActivity]. */
    fun guestOsSummary(a: android.content.Context, st: OneiosStatus): String {
        val os = guestOsTitle(a, st)
        val rootState = a.getString(if (st.macosRootReady) R.string.oneios_guest_os_macos_ready else R.string.oneios_guest_os_macos_missing)
        return a.getString(R.string.oneios_guest_os_summary, os, rootState)
    }

    /**
     * Picker for switching between iOS (default) and macOS (experimental, iKernel) in `config/xnuhost.conf`.
     * Never auto-enables macOS; if the macOS root is not prepared yet, offers preparing it on-device or via PC CLI.
     */
    fun askGuestOs(a: AppCompatActivity, st: OneiosStatus) {
        if (st.sessionOpen || st.sessionReturning || !OneiosConfJob.canWrite()) {
            OneiosErrors.show(a, R.string.oneios_guest_os_title, a.getString(R.string.oneios_error_busy), R.string.oneios_error_check)
            return
        }
        val isMacos = st.guestOs == OneiosStatus.GUEST_OS_MACOS
        val iosTitle = a.getString(R.string.oneios_guest_os_ios_label).let {
            if (!isMacos) a.getString(R.string.oneios_engine_selected, it) else it
        }
        val macosTitle = a.getString(R.string.oneios_guest_os_macos_choice).let {
            if (isMacos) a.getString(R.string.oneios_engine_selected, it) else it
        }
        val macosLine = a.getString(if (st.macosRootReady) R.string.oneios_guest_os_macos_choice_ready else R.string.oneios_guest_os_macos_choice_missing)
        val items = listOf(
            pair(a, iosTitle, a.getString(R.string.oneios_guest_os_ios_line)) to {
                OneiosConfJob.setGuestOs(a, macos = false)
            },
            pair(a, macosTitle, macosLine) to {
                if (st.macosRootReady) {
                    OneiosConfJob.setGuestOs(a, macos = true)
                } else {
                    confirmPrepareMacos(a)
                }
            },
        )
        choose(a, R.string.oneios_guest_os_title, items)
    }

    /** Asks before preparing `$STAGE/ikernel-macos-root` via `OneiosRoot.Verb.PREPARE_MACOS`. */
    fun confirmPrepareMacos(a: AppCompatActivity) {
        if (!OneiosJob.canStart() || OneiosToolJob.state.busy) return OneiosErrors.busy(a, R.string.oneios_macos_prepare)
        val input = EditText(a).apply {
            hint = a.getString(R.string.oneios_macos_prepare_ipsw_hint)
            isSingleLine = true
        }
        val frame = FrameLayout(a).apply {
            val d = a.resources.displayMetrics.density
            setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.oneios_macos_prepare)
            .setMessage(R.string.oneios_macos_prepare_confirm)
            .setView(frame)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_macos_prepare_start, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = input.text?.toString().orEmpty().trim()
                val args = if (raw.isEmpty()) emptyList() else listOf(raw)
                val problems = OneiosRoot.problems(OneiosRoot.Verb.PREPARE_MACOS, args)
                if (problems.isNotEmpty()) {
                    input.error = problems.first()
                } else {
                    dialog.dismiss()
                    OneiosJob.prepareMacos(a, raw.ifEmpty { null })
                    if (a !is OneiosActivity && a !is OnemacosActivity) a.startActivity(OnemacosActivity.intent(a))
                }
            }
        }
        dialog.show()
    }

    /** The runtime's other ways (an older release, a file), for the runtime section of iOS 27's page. */
    fun askRuntimeOther(a: AppCompatActivity, picker: OneiosPicker) = choose(
        a, R.string.oneios_runtime_choose_title,
        listOf(
            choice(a, R.string.oneios_runtime_choice_tag, R.string.oneios_runtime_choice_tag_line) to { askTag(a) },
            choice(a, R.string.oneios_runtime_choice_file, R.string.oneios_runtime_choice_file_line) to { picker.pick(OneiosKind.RUNTIME) },
        ),
    )

    /**
     * The image step (docs/oneios.md, "Make iOS image"): where the image comes from, as a list with the recommended
     * way first. Make it on this phone goes on to [makeImage], which says what it downloads from Apple, the room it
     * needs at its peak and this phone's free room. Use an image set I have is the picker. Nothing in it needs a PC.
     * OneOS never ships the image set: this phone makes it from Apple's own files, for its owner. Before 2026-11-22
     * the picker was a third button of Make iOS image's own dialog.
     */
    fun askImage(a: AppCompatActivity, picker: OneiosPicker) {
        if (OneiosToolJob.state.busy) {
            a.startActivity(OneiosToolActivity.intent(a))
            return
        }
        choose(
            a, R.string.oneios_image_choose_title,
            listOf(
                choice(a, R.string.oneios_image_choice_make, R.string.oneios_image_choice_make_line) to { makeImage(a) },
                choice(a, R.string.oneios_image_choice_file, R.string.oneios_image_choice_file_line) to { picker.pick(OneiosKind.IMAGE) },
            ),
        )
    }

    /**
     * Make iOS image ([OneiosToolJob.Flow.MAKE_IMAGE]), asked first: which iOS this phone makes when it offers more
     * than one ([OneiosJob.imageChoices]: "iOS 27.3 (24C69), recommended" first, then "iOS 27.2.1 (24B156), older",
     * then "iOS 27.0.1 (24A446), older", each with its download and the room it needs; the Galaxy A56 only iOS 16.5),
     * then the pick's download (about 11-12 GB from Apple, once; iOS 16.5 about 5.8 GB), the free room it needs while
     * it builds (the choice's room; the tool checks the exact room itself before it downloads anything) and the room
     * this phone has now. The pick is what make-image builds for both Hosted XNU and iKernel. While the flow runs, its
     * screen opens instead.
     */
    fun makeImage(a: AppCompatActivity) {
        if (OneiosToolJob.state.busy) {
            a.startActivity(OneiosToolActivity.intent(a))
            return
        }
        val choices = OneiosJob.imageChoices()
        if (choices.size == 1) return confirmMakeImage(a, choices.first())
        val items = choices.map { c ->
            val line = a.getString(R.string.oneios_make_image_pick_line, Units.bytes(c.downloadBytes), Units.bytes(c.roomBytes))
            pair(a, c.label, line) to { confirmMakeImage(a, c) }
        }
        AlertDialog.Builder(a).setTitle(R.string.oneios_make_image_pick_title)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Make iOS image's confirm for [image]: its download, its room and this phone's free room; Make it starts that build. */
    fun confirmMakeImage(a: AppCompatActivity, image: OneiosImageChoice) {
        val free = runCatching { android.os.StatFs(android.os.Environment.getDataDirectory().path).availableBytes }.getOrNull()
        val text = buildString {
            append(a.getString(R.string.oneios_make_image_confirm, Units.bytes(image.downloadBytes), Units.bytes(image.roomBytes), "${image.version} (${image.build})"))
            if (image.build in OneiosImageChoice.NOT_BOOTED) {
                append("\n\n")
                append(a.getString(R.string.oneios_make_image_not_booted))
            }
            if (free != null) {
                append("\n\n")
                append(a.getString(if (free < image.roomBytes) R.string.oneios_make_image_free_short else R.string.oneios_make_image_free, Units.bytes(free)))
            }
        }
        val d = AlertDialog.Builder(a).setTitle(image.title).setMessage(text)
            .setPositiveButton(R.string.oneios_make_image_start) { _, _ ->
                OneiosIkernelPrefs.setPendingLatest(a, false)
                OneiosToolActivity.start(a, OneiosToolJob.Flow.MAKE_IMAGE, image.build)
            }
            .setNegativeButton(android.R.string.cancel, null)
        d.show()
    }

    /** A list item of two lines: [title] and a smaller, dimmer [line] (as [choice]'s). */
    private fun pair(a: AppCompatActivity, title: String, line: String): CharSequence =
        android.text.SpannableStringBuilder(title).append('\n').append(line).apply {
            val from = title.length + 1
            setSpan(android.text.style.RelativeSizeSpan(0.85f), from, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.ForegroundColorSpan(a.getColor(R.color.preboot_secondary)), from, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    /** A release by its tag (empty: the latest). */
    fun askTag(a: AppCompatActivity) {
        if (OneiosJob.state.busy) return OneiosErrors.busy(a, R.string.oneios_runtime_download)
        val input = EditText(a).apply {
            hint = a.getString(R.string.oneios_tag_hint)
            isSingleLine = true
        }
        val frame = FrameLayout(a).apply {
            val d = a.resources.displayMetrics.density
            setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0)
            addView(input)
        }
        AlertDialog.Builder(a).setTitle(R.string.oneios_tag_title).setView(frame)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_runtime_download) { _, _ -> download(a, input.text?.toString()) }
            .show()
    }

    fun confirmRemove(a: AppCompatActivity) {
        AlertDialog.Builder(a).setTitle(R.string.oneios_remove).setMessage(R.string.oneios_remove_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_remove_run) { _, _ -> OneiosJob.remove(a) }.show()
    }

    /** The iOS 27.2.1 copy the 27.3 update replaced. There is no way back to it, so it is asked first. */
    fun confirmRemoveOldIos(a: AppCompatActivity) {
        if (!OneiosJob.canStart() || OneiosToolJob.state.busy) return OneiosErrors.busy(a, R.string.oneios_old_ios)
        AlertDialog.Builder(a).setTitle(R.string.oneios_old_ios).setMessage(R.string.oneios_old_ios_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_old_ios_run) { _, _ -> OneiosJob.removeOldIos(a) }.show()
    }

    /** The kept kernel set becomes the image's again (root's `restore kernel`, with its own receipt). */
    fun confirmRestoreKernel(a: AppCompatActivity) {
        AlertDialog.Builder(a).setTitle(R.string.oneios_kernel_restore).setMessage(R.string.oneios_kernel_restore_line)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_kernel_restore) { _, _ -> OneiosJob.restoreKernel(a) }.show()
    }

    /**
     * Apple Music's FairPlay kit onto the staged image set ([OneiosCorefp]; docs/corefp.md): if Apple Music is
     * installed on this phone, places directly from its APK (no network); otherwise asks for explicit one-tap
     * consent to download the APK from APKPure (never installed), extract only `libCoreFP.so`, and delete the APK.
     */
    fun confirmCorefp(a: AppCompatActivity) {
        if (OneiosJob.state.busy || OneiosToolJob.state.busy) return OneiosErrors.busy(a, R.string.oneios_corefp)
        val installed = OneiosCorefp.installed(a.applicationContext.packageManager)
        val problem = OneiosCorefp.problem(installed)
        if (problem != null) {
            // The installer may be present at an unsupported path. Keep the full consent text
            // separate from the diagnostic and use the actual reason in place of the first line.
            val consent = a.getString(R.string.oneios_corefp_fetch_confirm).substringAfter("\n\n")
            val issue = OneiosFailure(a.getString(R.string.oneios_corefp_fetch_title), problem, a.getString(R.string.oneios_error_patch_hint))
            OneiosErrors.show(a, issue, OneiosErrors.Action(a.getString(R.string.oneios_corefp_fetch_run)) {
                OneiosJob.fetchAndPlaceCorefp(a)
            }, extra = consent)
            return
        }
        val who = buildString {
            append(installed!!.packageName)
            installed.versionName?.let { append(" ").append(it) }
        }
        AlertDialog.Builder(a).setTitle(R.string.oneios_corefp)
            .setMessage(a.getString(R.string.oneios_corefp_confirm, who))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_corefp_run) { _, _ -> OneiosJob.placeCorefp(a) }.show()
    }

    /** The step's name, as Set up iOS 27's checklist says it. */
    fun stepTitle(a: AppCompatActivity, step: OneiosFlow.Step): String = a.getString(
        when (step) {
            OneiosFlow.Step.PHONE -> R.string.setup_step_check_phone
            OneiosFlow.Step.RUNTIME -> R.string.oneios_step_runtime
            OneiosFlow.Step.IMAGE -> R.string.oneios_step_image
            OneiosFlow.Step.DATA -> R.string.oneios_step_data
            OneiosFlow.Step.READY -> R.string.oneios_step_ready
        },
    )

    /** What a step does, shown while it waits for the user. */
    fun stepAbout(a: AppCompatActivity, step: OneiosFlow.Step): String = a.getString(
        when (step) {
            OneiosFlow.Step.PHONE -> R.string.setup_step_check_phone_pending
            OneiosFlow.Step.RUNTIME -> R.string.oneios_step_runtime_about
            OneiosFlow.Step.IMAGE -> R.string.oneios_step_image_about
            OneiosFlow.Step.DATA -> R.string.oneios_step_data_about
            OneiosFlow.Step.READY -> R.string.oneios_step_ready_about
        },
    )

    /** The title of what runs now. */
    fun runningTitle(a: AppCompatActivity, job: OneiosFlow.Job): String = a.getString(
        when (job) {
            OneiosFlow.Job.CHECK -> R.string.oneios_running_check
            OneiosFlow.Job.REPAIR_IKERNEL -> R.string.oneios_running_repair_ikernel
            OneiosFlow.Job.UPDATE_IKERNEL -> R.string.oneios_running_update_ikernel
            OneiosFlow.Job.REMOVE_OLD_IOS -> R.string.oneios_running_old_ios
            OneiosFlow.Job.PREPARE_MACOS -> R.string.oneios_macos_prepare_running
            OneiosFlow.Job.GUNYAH_PREPARE -> R.string.oneios_gunyah_prepare_running
            OneiosFlow.Job.GUNYAH_RESET -> R.string.oneios_gunyah_reset_running
            OneiosFlow.Job.CLEAN_STORAGE -> R.string.oneios_usage_running
            OneiosFlow.Job.DOWNLOAD_RUNTIME -> R.string.oneios_running_download
            OneiosFlow.Job.IMPORT_RUNTIME -> R.string.oneios_running_import_runtime
            OneiosFlow.Job.IMPORT_IMAGE -> R.string.oneios_running_import_image
            OneiosFlow.Job.SWITCH -> R.string.oneios_running_switch
            OneiosFlow.Job.RETURN -> R.string.oneios_running_return
            OneiosFlow.Job.REMOVE -> R.string.oneios_running_remove
            OneiosFlow.Job.STAGE_KB -> R.string.oneios_running_stage_kb
            OneiosFlow.Job.FINISH_KERNEL -> R.string.oneios_running_finish_kernel
            OneiosFlow.Job.RESTORE_KERNEL -> R.string.oneios_running_restore_kernel
            OneiosFlow.Job.COREFP_PLACE -> R.string.oneios_running_corefp
            OneiosFlow.Job.COREFP_FETCH -> R.string.oneios_running_corefp_fetch
            OneiosFlow.Job.PATCHES -> R.string.oneios_running_patches
            OneiosFlow.Job.ADDON_MERGE -> R.string.oneios_running_addon
            OneiosFlow.Job.SAPD_KIT -> R.string.oneios_running_sapd_kit
            OneiosFlow.Job.SAPD_PLACE -> R.string.oneios_running_sapd
        },
    )

    /**
     * The staged runtime's add-on into the image set ([OneiosJob.mergeAddon]; root's `addon-merge`), asked first:
     * the dialog says which three files change and that a refusal leaves the set as it was.
     */
    fun confirmAddonMerge(a: AppCompatActivity) {
        if (OneiosJob.state.busy || OneiosToolJob.state.busy) return OneiosErrors.busy(a, R.string.oneios_patches_addon)
        AlertDialog.Builder(a).setTitle(R.string.oneios_patches_addon)
            .setMessage(R.string.oneios_patches_addon_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_patches_addon_run) { _, _ -> OneiosJob.mergeAddon(a) }.show()
    }

    /**
     * The SAPD kit fetched into the stage and placed in the image set ([OneiosJob.placeSapd]; root's `sapd-kit`
     * and `sapd-place`), asked first: the dialog says what is fetched and which three files change.
     */
    fun confirmSapd(a: AppCompatActivity) {
        if (OneiosJob.state.busy || OneiosToolJob.state.busy) return OneiosErrors.busy(a, R.string.oneios_patches_sapd)
        AlertDialog.Builder(a).setTitle(R.string.oneios_patches_sapd)
            .setMessage(R.string.oneios_patches_sapd_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_patches_sapd_run) { _, _ -> OneiosJob.placeSapd(a) }.show()
    }
}
