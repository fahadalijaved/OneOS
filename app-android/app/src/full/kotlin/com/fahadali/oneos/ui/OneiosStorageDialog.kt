package com.fahadali.oneos.ui

import android.app.Dialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import com.fahadali.oneos.R
import com.fahadali.oneos.core.root.OneiosStorage
import com.fahadali.oneos.session.OneiosStorageJob

/** The native guest shares /data with One UI. Only an explicit Save changes the next boot's capacity. */
class OneiosStorageDialog : DialogFragment() {
    private var unsubscribe: (() -> Unit)? = null
    private var bound: OneiosStorage? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val builder = AlertDialog.Builder(requireContext())
        val view = LayoutInflater.from(builder.context).inflate(R.layout.dialog_oneios_storage, null)
        val dialog = builder.setTitle(R.string.oneios_storage_title).setView(view)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_conf_save, null).create()
        if (savedInstanceState == null || OneiosStorageJob.state == OneiosStorageJob.State()) {
            OneiosStorageJob.load(requireContext())
        }
        val mode = view.findViewById<RadioGroup>(R.id.storage_mode)
        val field = view.findViewById<EditText>(R.id.storage_gib)
        mode.setOnCheckedChangeListener { _, _ -> bound?.let { validate(dialog, it) } }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { bound?.let { validate(dialog, it) } }
        })
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (OneiosStorageJob.state.problem != null) OneiosStorageJob.load(requireContext())
                else OneiosStorageJob.save(requireContext(), mode.checkedRadioButtonId == R.id.storage_auto, field.text.toString())
            }
        }
        return dialog
    }

    override fun onStart() {
        super.onStart()
        val dialog = requireDialog() as AlertDialog
        unsubscribe = OneiosStorageJob.observe { state ->
            val status = dialog.findViewById<TextView>(R.id.storage_status)!!
            val meter = dialog.findViewById<ProgressBar>(R.id.storage_meter)!!
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val report = state.report
            dialog.findViewById<View>(R.id.storage_options)!!.visibility = if (report != null) View.VISIBLE else View.GONE
            meter.visibility = if (state.problem == null) View.VISIBLE else View.GONE
            meter.isIndeterminate = state.busy
            isCancelable = !state.saving
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = !state.saving
            save.setText(if (state.problem != null) R.string.oneios_menu_check_again else R.string.oneios_conf_save)
            save.isEnabled = state.problem != null
            if (report == null) {
                bound = null
                status.text = state.problem ?: getString(if (state.saving) R.string.oneios_storage_saving else R.string.oneios_storage_reading)
                return@observe
            }
            status.text = getString(R.string.oneios_storage_usage, gib(report.used), gib(report.capacity))
            meter.progress = if (report.capacity == 0L) 0 else (1000.0 * report.used / report.capacity).toInt()
            dialog.findViewById<TextView>(R.id.storage_shared)!!.text =
                getString(R.string.oneios_storage_shared, gib(report.available), gib(report.hostAvailable), gib(report.reserve))
            dialog.findViewById<RadioButton>(R.id.storage_auto)!!.text = getString(R.string.oneios_storage_auto, gib(report.maximum))
            dialog.findViewById<RadioButton>(R.id.storage_custom)!!.isEnabled = report.minGiB <= report.maxGiB
            val mode = dialog.findViewById<RadioGroup>(R.id.storage_mode)!!
            val field = dialog.findViewById<EditText>(R.id.storage_gib)!!
            // Android restores the selected option and unsaved input on rotation.
            if (mode.checkedRadioButtonId == View.NO_ID || state.saved) {
                mode.check(if (report.limit == 0L) R.id.storage_auto else R.id.storage_custom)
                field.setText(if (report.limit == 0L) "" else (report.limit / OneiosStorage.GIB).toString())
            }
            bound = report
            validate(dialog, report)
            if (state.saved) {
                Toast.makeText(requireContext(), R.string.oneios_conf_saved, Toast.LENGTH_SHORT).show()
                dismiss()
            }
        }
    }

    private fun validate(dialog: AlertDialog, report: OneiosStorage) {
        val auto = dialog.findViewById<RadioButton>(R.id.storage_auto)!!.isChecked
        val field = dialog.findViewById<EditText>(R.id.storage_gib)!!
        val input = field.text.toString()
        val change = report.change(auto, input)
        field.visibility = if (auto) View.GONE else View.VISIBLE
        field.isEnabled = !auto && report.minGiB <= report.maxGiB
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = change != null
        dialog.findViewById<TextView>(R.id.storage_detail)!!.apply {
            visibility = if (!auto || report.minGiB > report.maxGiB) View.VISIBLE else View.GONE
            text = when {
                report.minGiB > report.maxGiB -> getString(R.string.oneios_storage_full)
                change != null && !auto -> getString(R.string.oneios_storage_preview, change.toLong() - gib(report.used))
                else -> getString(R.string.oneios_storage_range, report.minGiB, report.maxGiB)
            }
        }
    }

    override fun onStop() {
        unsubscribe?.invoke()
        unsubscribe = null
        super.onStop()
    }

    private fun gib(bytes: Long) = bytes.toDouble() / OneiosStorage.GIB
}
