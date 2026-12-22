package com.fahadali.oneos.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosSystem
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.session.OneiosGunyahPrefs
import com.fahadali.oneos.session.OneiosJob

/**
 * Switch to iOS 27? (docs/oneios.md, "In the app"): the Android systems' Switch confirm
 * (dialog_switch, home_way_tile, home_switch_ack), with the ways back of an iOS session as its tiles
 * (OneiOS's oneos/interface.md, section 6, and docs/oneios.md, "Getting back to One UI"): Volume Up +
 * Volume Down for 3 s, the same keys while iOS is still starting (a return asked during the switch
 * wins), One UI coming back by itself when iOS never shows, and Power + Volume Down. Three boxes:
 * "I have read how to get back" and the experimental tick (root's `switch` gets it, as before) every
 * time, and on a phone that is not the Galaxy S24 Ultra the device warning (the owner, 2026-11-16:
 * another phone may try it, told what to expect), the Galaxy A56 too ([OneiosJob.tested]), with what is known of
 * the phone ([OneiosJob.notThisPhoneNote]). Switch is on only with all. On a phone whose profile offers it
 * ([OneiosJob.takeoverOffered]: every phone since 2026-12-18) one more box, unticked every time and not
 * needed for Switch: the Android takeover's toggle with its warning ([OneiosSystem.TAKEOVER_WARNING]; docs/oneios.md,
 * "Android takeover"). Where the takeover was not tested ([OneiosJob.takeoverTested] false), the
 * [OneiosSystem.TAKEOVER_UNTESTED_ACK] tick shows while the takeover is on (iKernel, or the toggle ticked) and is
 * needed for Switch then. Then [OneiosJob.switch]:
 * the same root verbs and preflight as before; a refusal comes back in plain words on the switching screen.
 */
internal object OneiosSwitchConfirm {
    fun show(a: AppCompatActivity, afterUpdate: Boolean = false) {
        val s = OneiosJob.state
        if (s.busy) return OneiosErrors.busy(a, R.string.oneios_running_switch)
        if (!s.flow.ready && !(s.offered != null && OneiosGunyahPrefs.readyToCheck(a, s.status))) {
            // Root's last check no longer passes (the page shows why): check again instead of asking.
            OneiosJob.refresh(a)
            return
        }
        val engine = OneiosGunyahPrefs.engine(a, s.status)
        // Gunyah picked before this app asked: its one-time alpha disclaimer comes first.
        if (engine == OneiosEngine.GUNYAH && OneiosGunyahPrefs.needsDisclaimer(a)) {
            return OneiosActions.withGunyahDisclaimer(a) { show(a, afterUpdate) }
        }
        val inflater = LayoutInflater.from(a)
        val view = inflater.inflate(R.layout.dialog_switch, null)
        val isMacos = engine == OneiosEngine.IKERNEL && s.status?.guestOs == OneiosStatus.GUEST_OS_MACOS
        val updated = !isMacos && engine != OneiosEngine.GUNYAH && s.status?.nativeUpdated == true
        val title = when {
            isMacos -> a.getString(R.string.confirm_switch_title, a.getString(R.string.oneios_guest_os_macos_label))
            afterUpdate && updated -> a.getString(R.string.oneios_updated_title)
            updated -> a.getString(R.string.confirm_switch_title, OneiosSystem.shortName(s.status?.bootVersion))
            else -> a.getString(R.string.confirm_switch_title, a.getString(R.string.oneios_short))
        }
        view.findViewById<TextView>(R.id.switch_title).text = title
        view.accessibilityPaneTitle = title
        view.findViewById<TextView>(R.id.switch_message).text = buildString {
            append(a.getString(R.string.oneios_switch_message))
            if (afterUpdate && updated) {
                append("\n\n").append(a.getString(R.string.oneios_updated_setup))
                append("\n\n").append(a.getString(R.string.oneios_updated_data))
            }
        }
        val engineNote = a.getString(
            R.string.oneios_engine_switch_note,
            when (engine) {
                OneiosEngine.IKERNEL -> a.getString(R.string.oneios_engine_state_ikernel_avail)
                OneiosEngine.GUNYAH -> OneiosActions.engineSummary(a, engine, s.status?.ikernelReady == true)
                OneiosEngine.XNU -> a.getString(R.string.oneios_engine_xnu)
            },
        )
        val notes = listOfNotNull(
            s.flow.runtimeLine?.let { a.getString(R.string.oneios_switch_note_runtime, it) },
            engineNote,
            when {
                isMacos -> a.getString(R.string.oneios_guest_os_switch_note)
                engine == OneiosEngine.GUNYAH -> a.getString(R.string.oneios_gunyah_prepare_done)
                updated -> a.getString(R.string.oneios_native_current)
                else -> s.flow.imageLine?.let { a.getString(R.string.oneios_switch_note_image, it) }
            },
        )
        view.findViewById<TextView>(R.id.switch_notes).apply {
            text = notes.joinToString("\n")
            visibility = if (notes.isEmpty()) View.GONE else View.VISIBLE
        }

        // The ways back to One UI, always listed, the keys first (they are the usual way).
        val ways = listOf(
            Way(R.drawable.ic_home_back_keys, a.getString(R.string.home_sheet_back_keys), a.getString(R.string.oneios_back_keys_line), primary = true),
            Way(R.drawable.ic_home_back_keys, a.getString(R.string.oneios_back_starting), a.getString(R.string.oneios_back_starting_line)),
            Way(R.drawable.ic_oneos_row_last_time, a.getString(R.string.oneios_back_by_itself), a.getString(R.string.oneios_back_by_itself_line)),
            Way(R.drawable.ic_home_back_power, a.getString(R.string.oneios_back_stuck), a.getString(R.string.oneios_back_stuck_line)),
        )
        view.findViewById<TextView>(R.id.switch_ways_title).setText(R.string.oneios_ways_four)
        val wayList = view.findViewById<LinearLayout>(R.id.switch_ways)
        for (w in ways) {
            val tile = inflater.inflate(R.layout.home_way_tile, wayList, false)
            tile.findViewById<View>(R.id.way_chip).setBackgroundResource(if (w.primary) R.drawable.home_way_chip_primary_bg else R.drawable.home_way_chip_bg)
            tile.findViewById<ImageView>(R.id.way_icon).apply {
                setImageResource(w.icon)
                imageTintList = ColorStateList.valueOf(a.getColor(if (w.primary) R.color.home_way_icon_on_primary else R.color.home_way_icon))
            }
            tile.findViewById<TextView>(R.id.way_title).text = w.title
            tile.findViewById<TextView>(R.id.way_line).text = w.line
            wayList.addView(tile)
        }

        // Both boxes, every time (the One UI check box of the Switch sheet).
        val ackList = view.findViewById<LinearLayout>(R.id.switch_acks)
        val readBox = (inflater.inflate(R.layout.home_switch_ack, ackList, false) as CheckBox).apply {
            setText(R.string.oneios_ack_read)
            ackList.addView(this)
        }
        val experimentalBox = (inflater.inflate(R.layout.home_switch_ack, ackList, false) as CheckBox).apply {
            text = a.getString(R.string.oneios_ack)
            ackList.addView(this)
        }
        val deviceBox = if (OneiosJob.state.offered == false || OneiosJob.tested == false) {
            (inflater.inflate(R.layout.home_switch_ack, ackList, false) as CheckBox).apply {
                text = a.getString(R.string.oneios_not_this_phone_ack) + OneiosJob.notThisPhoneNote?.let { " $it" }.orEmpty()
                ackList.addView(this)
            }
        } else null
        // The Android takeover: automatic (and locked on) for iKernel; an opt-in toggle for Hosted XNU; none for Gunyah
        // (its own session stops One UI).
        val takeoverBox = when {
            engine == OneiosEngine.GUNYAH -> null
            engine == OneiosEngine.IKERNEL -> (inflater.inflate(R.layout.home_switch_ack, ackList, false) as CheckBox).apply {
                text = a.getString(R.string.oneios_engine_takeover_auto)
                isChecked = true
                isEnabled = false
                ackList.addView(this)
            }
            OneiosJob.takeoverOffered == true -> (inflater.inflate(R.layout.home_switch_ack, ackList, false) as CheckBox).apply {
                text = "${OneiosSystem.TAKEOVER_TITLE}: ${OneiosSystem.TAKEOVER_WARNING}"
                isChecked = false
                ackList.addView(this)
            }
            else -> null
        }
        // The Android takeover on a phone where it was not tested (every phone may run it since 2026-12-18): one more
        // tick, shown while the switch would use the takeover (iKernel, or the toggle on), and needed for Switch then.
        val takeoverUntestedBox = if (engine != OneiosEngine.GUNYAH && OneiosJob.takeoverTested == false && takeoverBox != null) {
            (inflater.inflate(R.layout.home_switch_ack, ackList, false) as CheckBox).apply {
                text = OneiosSystem.TAKEOVER_UNTESTED_ACK
                ackList.addView(this)
            }
        } else null
        fun takeoverUntestedNeeded() = takeoverUntestedBox != null && takeoverBox?.isChecked == true
        ackList.visibility = View.VISIBLE

        val dialog = AlertDialog.Builder(a).setView(view).create()
        val go = view.findViewById<Button>(R.id.switch_go)
        go.setText(when {
            isMacos -> R.string.oneios_switch_macos
            updated -> R.string.oneios_switch_updated
            else -> R.string.oneios_switch
        })
        if (afterUpdate) view.findViewById<Button>(R.id.switch_cancel).setText(R.string.oneios_update_later)
        fun update() {
            takeoverUntestedBox?.visibility = if (takeoverUntestedNeeded()) View.VISIBLE else View.GONE
            go.isEnabled = readBox.isChecked && experimentalBox.isChecked && (deviceBox?.isChecked ?: true) &&
                (!takeoverUntestedNeeded() || takeoverUntestedBox?.isChecked == true)
        }
        readBox.setOnCheckedChangeListener { _, _ -> update() }
        experimentalBox.setOnCheckedChangeListener { _, _ -> update() }
        deviceBox?.setOnCheckedChangeListener { _, _ -> update() }
        takeoverBox?.setOnCheckedChangeListener { _, _ -> update() }
        takeoverUntestedBox?.setOnCheckedChangeListener { _, _ -> update() }
        update()
        view.findViewById<Button>(R.id.switch_cancel).setOnClickListener { dialog.dismiss() }
        go.setOnClickListener {
            if (!readBox.isChecked || !experimentalBox.isChecked || deviceBox?.isChecked == false) return@setOnClickListener
            if (takeoverUntestedNeeded() && takeoverUntestedBox?.isChecked != true) return@setOnClickListener
            if (OneiosJob.state.busy) {
                OneiosErrors.busy(a, R.string.oneios_running_switch)
                return@setOnClickListener
            }
            dialog.dismiss()
            // The experimental tick is what root's switch verb takes; the read box only gates this button.
            val useTakeover = engine == OneiosEngine.IKERNEL || takeoverBox?.isChecked == true
            OneiosJob.switch(a, experimentalBox.isChecked, deviceBox?.isChecked == true, takeover = useTakeover, engine = engine)
            if (OneiosJob.state.busy) a.startActivity(OneiosSwitchActivity.intent(a))
        }
        dialog.show()
    }

    private class Way(@DrawableRes val icon: Int, val title: String, val line: String, val primary: Boolean = false)
}
