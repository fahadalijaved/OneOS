package com.fahadali.oneos.ui

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.DialogFragment
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosImageChoice
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.core.root.OneiosUsage
import com.fahadali.oneos.core.root.OneiosUsage.Part
import com.fahadali.oneos.session.OneiosGunyahPrefs
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosToolJob
import com.fahadali.oneos.session.OneiosUsageJob

/** iOS storage: what iOS uses on the phone, and the old/unused files that can go, picked and deleted in one step. */
class OneiosUsageDialog : DialogFragment() {
    private var unsubscribe: (() -> Unit)? = null
    private var shown: OneiosUsage? = null
    private val picked = linkedSetOf<Part>()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val builder = AlertDialog.Builder(requireContext())
        val view = LayoutInflater.from(builder.context).inflate(R.layout.dialog_oneios_usage, null)
        if (savedInstanceState == null || OneiosUsageJob.state == OneiosUsageJob.State()) {
            picked += Part.DOWNLOADS
            OneiosUsageJob.load(requireContext())
        } else {
            savedInstanceState.getStringArrayList(PICKED)?.mapNotNullTo(picked) { id -> Part.entries.firstOrNull { it.id == id } }
        }
        val dialog = builder.setTitle(R.string.oneios_storage_title).setView(view)
            .setNegativeButton(R.string.oneios_usage_close, null)
            .setPositiveButton(R.string.oneios_menu_check_again, null).create()
        val limit = view.findViewById<View>(R.id.usage_limit)
        limit.visibility = if (OneiosJob.state.status?.engine == OneiosEngine.IKERNEL) View.VISIBLE else View.GONE
        limit.setOnClickListener {
            OneiosStorageDialog().show(parentFragmentManager, "oneios-storage")
            dismiss()
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val usage = shown
                if (usage == null) OneiosUsageJob.load(requireContext()) else confirm(usage)
            }
        }
        return dialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(PICKED, ArrayList(picked.map { it.id }))
    }

    override fun onStart() {
        super.onStart()
        val dialog = requireDialog() as AlertDialog
        unsubscribe = OneiosUsageJob.observe { state ->
            val usage = state.usage
            shown = usage
            dialog.findViewById<ProgressBar>(R.id.usage_progress)!!.visibility = if (state.busy) View.VISIBLE else View.GONE
            dialog.findViewById<View>(R.id.usage_parts)!!.visibility = if (usage != null) View.VISIBLE else View.GONE
            dialog.findViewById<TextView>(R.id.usage_status)!!.text = when {
                usage != null -> getString(R.string.oneios_usage_total, Units.bytes(usage.total), Units.bytes(usage.freeBytes))
                state.problem != null -> state.problem
                else -> getString(R.string.oneios_storage_reading)
            }
            if (usage != null) bind(dialog, usage)
            button(dialog)
        }
    }

    private fun activeEngine(st: OneiosStatus?): OneiosEngine =
        OneiosGunyahPrefs.engine(requireContext(), st)

    private fun bind(dialog: AlertDialog, usage: OneiosUsage) {
        val st = OneiosJob.state.status
        val engine = activeEngine(st)
        val oldCopy = st?.nativeOldCopy == true
        dialog.findViewById<TextView>(R.id.usage_in_use)!!.text =
            usage.inUse(oldCopy, engine).joinToString("\n") { (part, bytes) ->
                getString(R.string.oneios_usage_row, label(part, st, inUse = true), Units.bytes(bytes))
            }
        val mismatch = dialog.findViewById<TextView>(R.id.usage_mismatch)!!
        val hosted = st?.image
        when {
            st?.hostedOlderThanNative == true && hosted != null -> {
                mismatch.visibility = View.VISIBLE
                mismatch.text = getString(R.string.oneios_usage_mismatch_hosted, hosted.version, hosted.build)
                mismatch.setOnClickListener {
                    val activity = activity as? AppCompatActivity ?: return@setOnClickListener
                    dismissAllowingStateLoss()
                    OneiosActions.confirmMakeImage(activity, OneiosImageChoice.IOS_27_3)
                }
            }
            st?.nativeOlderThanHosted == true -> {
                mismatch.visibility = View.VISIBLE
                mismatch.text = getString(R.string.oneios_usage_mismatch_native)
                mismatch.setOnClickListener(null)
            }
            else -> {
                mismatch.visibility = View.GONE
                mismatch.setOnClickListener(null)
            }
        }
        val items = usage.cleanable(oldCopy, engine)
        picked.retainAll(items.map { it.first }.toSet())
        val list = dialog.findViewById<LinearLayout>(R.id.usage_items)!!
        list.removeAllViews()
        for ((part, bytes) in items) {
            val row = LayoutInflater.from(dialog.context).inflate(R.layout.row_oneios_usage, list, false)
            val box = row.findViewById<CheckBox>(R.id.usage_item)
            // The rows share one layout: Android must not restore one row's tick into the others.
            box.isSaveEnabled = false
            box.text = getString(R.string.oneios_usage_row, label(part, st, inUse = false), Units.bytes(bytes))
            box.isChecked = part in picked
            box.setOnCheckedChangeListener { _, on ->
                if (on) picked += part else picked -= part
                button(dialog)
            }
            row.findViewById<TextView>(R.id.usage_item_about).setText(about(part))
            list.addView(row)
        }
        dialog.findViewById<View>(R.id.usage_none)!!.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun button(dialog: AlertDialog) {
        val usage = shown
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            val bytes = usage?.let { u -> picked.sumOf { u.parts[it] ?: 0L } } ?: 0L
            text = if (usage == null) getString(R.string.oneios_menu_check_again) else getString(R.string.oneios_usage_free, Units.bytes(bytes))
            isEnabled = if (usage == null) !OneiosUsageJob.state.busy else bytes > 0
        }
    }

    private fun confirm(usage: OneiosUsage) {
        val a = requireActivity() as AppCompatActivity
        if (!OneiosJob.canStart() || OneiosToolJob.state.busy) return OneiosErrors.busy(a, R.string.oneios_storage_title)
        val st = OneiosJob.state.status
        val engine = activeEngine(st)
        val oldCopy = st?.nativeOldCopy == true
        val parts = usage.cleanable(oldCopy, engine).filter { it.first in picked }
        if (parts.isEmpty()) return
        val text = parts.joinToString("\n\n") { (part, bytes) ->
            getString(R.string.oneios_usage_row, label(part, st, inUse = false), Units.bytes(bytes)) + "\n" + getString(about(part))
        }
        AlertDialog.Builder(a).setTitle(R.string.oneios_usage_confirm)
            .setMessage(text + "\n\n" + getString(R.string.oneios_usage_confirm_line))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_usage_delete) { _, _ ->
                OneiosJob.cleanStorage(a, parts.map { it.first })
                dismissAllowingStateLoss()
            }.show()
    }

    override fun onStop() {
        unsubscribe?.invoke()
        unsubscribe = null
        super.onStop()
    }

    private fun label(part: Part, st: OneiosStatus?, inUse: Boolean): String = when (part) {
        Part.OTHER -> getString(R.string.oneios_usage_other)
        Part.IMAGE -> st?.image?.let { img ->
            val tag = "${img.version} (${img.build})"
            if (st.nativeVersion != null && img.build != st.nativeBuild) {
                getString(R.string.oneios_usage_image_hosted, tag)
            } else {
                getString(R.string.oneios_usage_image_version, tag)
            }
        } ?: getString(R.string.oneios_usage_image)
        Part.RUNTIME -> getString(R.string.oneios_usage_runtime)
        Part.HOSTED_DATA -> getString(if (inUse) R.string.oneios_usage_hosted_data else R.string.oneios_usage_hosted_data_unused)
        Part.IKERNEL -> {
            val ver = st?.nativeVersion?.let { v -> "$v (${st.nativeBuild})" }
            when {
                inUse && ver != null -> getString(R.string.oneios_usage_ikernel_version, ver)
                inUse -> getString(R.string.oneios_usage_ikernel)
                ver != null -> getString(R.string.oneios_usage_ikernel_unused_version, ver)
                else -> getString(R.string.oneios_usage_ikernel_unused)
            }
        }
        Part.DOWNLOADS -> getString(R.string.oneios_usage_downloads)
        Part.OLD_IOS -> getString(R.string.oneios_usage_old_ios)
        Part.KERNEL_BACKUP -> getString(R.string.oneios_usage_kernel)
        Part.MACOS -> getString(R.string.oneios_usage_macos)
        Part.GUNYAH -> getString(R.string.oneios_usage_gunyah)
    }

    private fun about(part: Part): Int = when (part) {
        Part.DOWNLOADS -> R.string.oneios_usage_downloads_line
        Part.OLD_IOS -> R.string.oneios_usage_old_ios_line
        Part.KERNEL_BACKUP -> R.string.oneios_usage_kernel_line
        Part.IKERNEL -> R.string.oneios_usage_ikernel_line
        Part.HOSTED_DATA -> R.string.oneios_usage_hosted_data_line
        Part.MACOS -> R.string.oneios_usage_macos_line
        else -> R.string.oneios_usage_gunyah_line
    }

    private companion object {
        const val PICKED = "picked"
    }
}
