package com.fahadali.oneos.guest

import dev.oneuiproject.oneui.utils.applyEdgeToEdge

import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.TextView

/** Native guest landing page; all return entry points confirm before the handoff frame. */
class MainActivity : AppCompatActivity() {

    private lateinit var back: Button
    private lateinit var status: TextView
    private lateinit var addTile: dev.oneuiproject.oneui.widget.CardItemView
    private var confirm: AlertDialog? = null
    private var confirmReason: String? = null
    private val handler = Handler(Looper.getMainLooper())
    // The watcher deletes the request when it takes it; then the return is under way (it can take a few minutes).
    private val noAnswer = Runnable { status.setText(if (ReturnRequest.pending(this)) R.string.status_no_answer else R.string.status_taken) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyEdgeToEdge()
        setContentView(R.layout.activity_main)
        ensureShortcuts()
        for (id in listOf(R.id.add_tile, R.id.checklist)) {
            findViewById<dev.oneuiproject.oneui.widget.CardItemView>(id).showTopDivider = false
        }
        for (id in listOf(R.id.tile_card, R.id.report_card)) {
            findViewById<dev.oneuiproject.oneui.widget.RoundedLinearLayout>(id).apply {
                roundedCorners = androidx.appcompat.util.SeslRoundedCorner.ROUNDED_CORNER_ALL
                val color = android.util.TypedValue()
                theme.resolveAttribute(androidx.appcompat.R.attr.roundedCornerColor, color, true)
                roundedCornersColor = color.data
            }
        }
        val system = GuestName.read()
        findViewById<GuestArtworkView>(R.id.guest_artwork).bind(system)
        // Where you are, in words (0.4.43, UX audit: the bare system name over artwork that repeats it).
        findViewById<TextView>(R.id.title).text = system?.let { getString(R.string.title_in, it) } ?: getString(R.string.title_in_other)
        val root = findViewById<View>(R.id.root)
        val footer = findViewById<View>(R.id.guest_footer)
        val scroll = findViewById<androidx.core.widget.NestedScrollView>(R.id.guest_scroll)
        val wide = root is android.widget.LinearLayout
        val left = root.paddingLeft; val top = root.paddingTop; val right = root.paddingRight; val bottom = root.paddingBottom
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + if (wide) bars.bottom else 0)
            if (!wide) {
                (footer.layoutParams as android.view.ViewGroup.MarginLayoutParams).apply { bottomMargin = bars.bottom; footer.layoutParams = this }
            }
            insets
        }
        scroll.seslSetFadingEdgeColor(getColor(R.color.guest_page_background))
        scroll.seslSetFadingEdgeWindowBottomAlignment(!wide)
        val fadeGap = (24 * resources.displayMetrics.density).toInt()
        val noFade = GuestName.read()?.contains("Infinity", ignoreCase = true) == true
        footer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val nav = if (wide) 0 else (footer.layoutParams as android.view.ViewGroup.MarginLayoutParams).bottomMargin
            val clearance = if (wide) fadeGap else footer.height + nav + fadeGap
            if (scroll.paddingBottom != clearance) scroll.setPadding(0, 0, 0, clearance)
            // Not on Infinity-X (0.4.43): its own libhwui crashed on this screen's first frame
            // (SkCanvas::internalQuickReject, RenderThread, 37 times in report 71a26ead), so Back to
            // One UI could not be reached from the app there. The fade is cosmetic.
            if (!noFade) {
                scroll.seslSetFadingEdgeEnabled(true, fadeGap, clearance)
                if (!wide) scroll.seslForceBottomFadingEdgeClamped(clearance)
            }
        }
        back = findViewById(R.id.back)
        status = findViewById(R.id.status)
        addTile = findViewById(R.id.add_tile)
        findViewById<dev.oneuiproject.oneui.widget.CardItemView>(R.id.checklist).getEndImageView()?.apply {
            setImageResource(dev.oneuiproject.oneui.R.drawable.ic_oui_arrow_right)
            visibility = View.VISIBLE
        }
        back.setOnClickListener { ask(ReturnRequest.REASON_APP) }
        findViewById<dev.oneuiproject.oneui.widget.CardItemView>(R.id.checklist).apply {
            summary = getString(R.string.checklist_card_summary)
            setOnClickListener { startActivity(Intent(this@MainActivity, ChecklistActivity::class.java)) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            addTile.setOnClickListener { requestTile() }
        } else {
            // Only the tile row: the volume keys work on every Android (0.4.43).
            addTile.visibility = View.GONE
        }
        showState()
        if (savedInstanceState != null) {
            // Rotated or folded while the question was open: ask again.
            savedInstanceState.getString(STATE_CONFIRM)?.let { ask(it) }
        } else {
            fromTile(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::back.isInitialized) {
            showState()
            renderRuntime(GuestRuntime.State(error = getString(R.string.gm_main_reading)))
            GuestRuntime.refresh(this) { if (!isDestroyed) renderRuntime(it) }
        }
    }
    private fun renderRuntime(state: GuestRuntime.State) {
        val list = findViewById<android.widget.LinearLayout>(R.id.guest_runtime_cards)
        list.removeAllViews()
        val cards = com.fahadali.oneos.shared.NativeCards
        val apps = cards.section(list, getString(R.string.bring_title), getColor(R.color.preboot_card))
        cards.row(apps, getString(R.string.bring_entry_title), getString(R.string.bring_entry_summary)) {
            startActivity(Intent(this, BringAppsActivity::class.java))
        }
        soundEffectsCard(list)
        animLevelCard(list)
        fullLogsCard(list)
        shareLogsCard(list)
        fixesCard(list)
        val root = cards.section(list, getString(R.string.gm_main_root), getColor(R.color.preboot_card))
        cards.row(root, getString(R.string.gm_main_root_status), if (state.root) getString(R.string.gm_main_root_active) else state.error ?: getString(R.string.gm_main_inactive))
        cards.row(root, getString(R.string.gm_main_root_permissions), getString(R.string.gm_main_root_permissions_hint)) {
            startActivity(Intent(this, GuestRootActivity::class.java))
        }.isEnabled = state.root
        cards.row(root, getString(R.string.gm_manage), getString(R.string.gm_main_modules_hint)) {
            startActivity(Intent(this, GuestModulesActivity::class.java))
        }.isEnabled = state.root
        cards.row(root, getString(R.string.gm_restart), getString(R.string.gm_main_restart_hint)) { GuestRestart.confirm(this) }
        val xposed = cards.section(list, getString(R.string.gm_main_xposed), getColor(R.color.preboot_card))
        cards.row(xposed, getString(R.string.gm_main_framework_status), if (state.active) getString(R.string.gm_main_provider_active, state.providerName) else if (state.provider != "none") getString(R.string.gm_main_provider_not_active, state.providerName) else getString(R.string.gm_main_inactive))
        cards.row(xposed, getString(R.string.gm_main_open, if(state.provider == "none") getString(R.string.gm_main_framework_manager) else state.providerName), getString(R.string.gm_main_reopen_hint)) {
            GuestRuntime.work({ GuestRuntime.openFramework(this, state); state }) { next ->
                if (!isDestroyed && next.error != null) AlertDialog.Builder(this).setTitle(getString(R.string.gm_main_framework_manager_title))
                    .setMessage(next.error).setPositiveButton(android.R.string.ok,null).show()
            }
        }.isEnabled = state.active
    }

    /** Dolby Atmos, SoundBoosterPlus speaker balance & SoundAlive EQ settings card. */
    private fun soundEffectsCard(list: android.widget.LinearLayout) {
        val cfg = SoundEffectsConfig.read(this)
        val dolbyLabel = if (cfg.dolbyEnable) {
            getString(SoundEffectsConfig.dolbyProfileLabelRes(cfg.dolbyProfile))
        } else {
            getString(R.string.sound_off)
        }
        val eqLabel = getString(SoundEffectsConfig.presetLabelRes(cfg.eqPreset))
        val cards = com.fahadali.oneos.shared.NativeCards
        val sound = cards.section(list, getString(R.string.sound_section_title), getColor(R.color.preboot_card))
        cards.row(sound, getString(R.string.sound_title), getString(R.string.sound_card_summary, dolbyLabel, eqLabel)) {
            startActivity(Intent(this, SoundEffectsActivity::class.java))
        }
    }

    /** ColorOS's lighter animation level (0.5.32): only where the session says which level is in effect. */
    private fun animLevelCard(list: android.widget.LinearLayout) {
        val level = AnimLevel.current() ?: return
        val pending = AnimLevel.pending(this)
        val cards = com.fahadali.oneos.shared.NativeCards
        val perf = cards.section(list, getString(R.string.anim_title), getColor(R.color.preboot_card))
        val light = level >= AnimLevel.LIGHT
        val summary = getString(when {
            pending -> R.string.anim_applying
            light -> R.string.anim_light_on
            else -> R.string.anim_light_off
        })
        cards.row(perf, getString(R.string.anim_light_title), summary) {
            runCatching { AnimLevel.request(this, if (light) AnimLevel.FULL else AnimLevel.LIGHT) }.onFailure { e ->
                android.widget.Toast.makeText(this, getString(R.string.anim_failed, e.message ?: e.javaClass.simpleName), android.widget.Toast.LENGTH_LONG).show()
            }
            // The watcher checks every second, then ColorOS's home screen and status bar restart.
            list.postDelayed({ if (!isDestroyed) GuestRuntime.refresh(this) { if (!isDestroyed) renderRuntime(it) } }, 2500)
            GuestRuntime.refresh(this) { if (!isDestroyed) renderRuntime(it) }
        }.isEnabled = !pending
    }

    /** Record full logs from now (0.5.17): hidden when the session's OneOS is too old to answer. */
    private fun fullLogsCard(list: android.widget.LinearLayout) {
        val status = FullLogs.status(this)
        if (status == FullLogs.Status.UNSUPPORTED) return
        val cards = com.fahadali.oneos.shared.NativeCards
        val logs = cards.section(list, getString(R.string.logs_title), getColor(R.color.preboot_card))
        val summary = getString(when (status) {
            FullLogs.Status.ON -> R.string.full_logs_on
            FullLogs.Status.STARTING -> R.string.full_logs_starting
            else -> R.string.full_logs_off
        })
        cards.row(logs, getString(R.string.full_logs_title), summary) {
            AlertDialog.Builder(this).setTitle(R.string.full_logs_title).setMessage(R.string.full_logs_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.full_logs_start) { _, _ ->
                    runCatching { FullLogs.request(this) }.onFailure { e ->
                        android.widget.Toast.makeText(this, getString(R.string.full_logs_failed, e.message ?: e.javaClass.simpleName), android.widget.Toast.LENGTH_LONG).show()
                    }
                    // The watcher checks every second: show its answer shortly.
                    list.postDelayed({ if (!isDestroyed) GuestRuntime.refresh(this) { if (!isDestroyed) renderRuntime(it) } }, 2500)
                    GuestRuntime.refresh(this) { if (!isDestroyed) renderRuntime(it) }
                }.show()
        }.isEnabled = status == FullLogs.Status.OFF
    }

    /**
     * Share logs while the system runs (guest-live-spec 2.2): only where the session's agent answers
     * (agent.info), like the full logs card. A job under way, or logs collected and not sent yet, comes first.
     */
    private fun shareLogsCard(list: android.widget.LinearLayout) {
        if (!GuestAgent.logsOffered()) return
        val cards = com.fahadali.oneos.shared.NativeCards
        val card = cards.section(list, getString(R.string.share_logs_title), getColor(R.color.preboot_card))
        val follow = { startActivity(Intent(this, ShareLogsActivity::class.java).putExtra(ShareLogsActivity.EXTRA_FOLLOW, true)) }
        val ready = ShareLogs.unshared(this)
        when {
            ShareLogs.job(this).running -> cards.row(card, getString(R.string.share_logs_busy), getString(R.string.share_logs_busy_summary), follow)
            ready != null -> cards.row(card, getString(R.string.share_logs_ready),
                getString(R.string.share_logs_ready_summary, java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ready.at))), follow)
        }
        for ((mode, title, summary) in listOf(
            Triple(GuestAgent.Mode.SHORT, R.string.share_logs_short, R.string.share_logs_short_summary),
            Triple(GuestAgent.Mode.FULL, R.string.share_logs_full, R.string.share_logs_full_summary),
            Triple(GuestAgent.Mode.PREV, R.string.share_logs_prev, R.string.share_logs_prev_summary),
        )) {
            cards.row(card, getString(title), getString(summary)) { startActivity(ShareLogsActivity.intent(this, mode)) }
        }
        cards.row(card, getString(R.string.share_logs_note))
    }

    /**
     * OneOS fixes while the system runs (guest-live-spec 3.6): only where the session's agent says fixes are on for
     * this phone (agent.info `fix=on`; "Use built-in files only" turns it off). It says what is in use or under way.
     */
    private fun fixesCard(list: android.widget.LinearLayout) {
        val info = GuestAgent.fixInfo()?.takeIf { it.on } ?: return
        val cards = com.fahadali.oneos.shared.NativeCards
        val card = cards.section(list, getString(R.string.fixes_title), getColor(R.color.preboot_card))
        val live = GuestAgent.fixLive()
        val title = when {
            LiveFixes.busy(this) -> getString(R.string.fixes_card_busy)
            live != null -> getString(R.string.fixes_card_live, live.serial)
            info.staged > 0 -> getString(R.string.fixes_card_staged, info.staged)
            else -> getString(R.string.fixes_check)
        }
        cards.row(card, title, getString(if (info.apply) R.string.fixes_card_summary else R.string.fixes_card_summary_next)) {
            startActivity(Intent(this, GuestFixesActivity::class.java))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        fromTile(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        confirmReason?.let { outState.putString(STATE_CONFIRM, it) }
    }

    override fun onDestroy() {
        handler.removeCallbacks(noAnswer)
        confirm?.let {
            it.setOnDismissListener(null)
            it.dismiss()
        }
        confirm = null
        super.onDestroy()
    }

    private fun fromTile(i: Intent?) {
        val reason = i?.getStringExtra(EXTRA_REASON) ?: return
        if (reason == ReturnRequest.REASON_TILE || reason == REASON_SHORTCUT) ask(reason)
    }

    /**
     * Existing staged system apps can retain an older manifest-shortcut cache: the shortcuts it lacks are added
     * as dynamic ones (Share logs only where the session's agent answers).
     */
    private fun ensureShortcuts() {
        val shortcuts = getSystemService(ShortcutManager::class.java) ?: return
        runCatching {
            val have = shortcuts.manifestShortcuts.map { it.id }.toSet()
            val add = mutableListOf<ShortcutInfo>()
            if ("return_to_oneui" !in have) {
                add += ShortcutInfo.Builder(this, "return_to_oneui")
                    .setShortLabel(getString(R.string.return_shortcut))
                    .setLongLabel(getString(R.string.return_shortcut))
                    .setIcon(Icon.createWithResource(this, R.drawable.ic_tile))
                    .setActivity(ComponentName(this, MainActivity::class.java))
                    .setIntent(Intent(this, MainActivity::class.java)
                        .setAction(Intent.ACTION_VIEW).putExtra(EXTRA_REASON, REASON_SHORTCUT))
                    .build()
            }
            if ("share_logs" !in have && GuestAgent.logsOffered()) {
                add += ShortcutInfo.Builder(this, "share_logs")
                    .setShortLabel(getString(R.string.share_logs_title))
                    .setLongLabel(getString(R.string.share_logs_title))
                    .setIcon(Icon.createWithResource(this, R.drawable.ic_logs_tile))
                    .setActivity(ComponentName(this, MainActivity::class.java))
                    .setIntent(Intent(this, ShareLogsActivity::class.java).setAction(Intent.ACTION_VIEW))
                    .build()
            }
            if (add.isNotEmpty()) shortcuts.addDynamicShortcuts(add)
        }.onFailure { android.util.Log.w("OneOSGuest", "Could not refresh the shortcuts", it) }
    }

    /** "Return to One UI now? Unsaved work in apps will be lost." Cancel from the tile closes the screen again. */
    private fun ask(reason: String) {
        if (ReturnRequest.pending(this)) {
            showState()
            return
        }
        confirm?.let {
            it.setOnDismissListener(null)
            it.dismiss()
        }
        var answered = false
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.confirm_title)
            .setMessage(R.string.confirm_message)
            .setPositiveButton(R.string.confirm_return) { _, _ ->
                answered = true
                send(reason)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener {
            confirm = null
            confirmReason = null
            // Cancel (button, back, outside): from the tile, back to where the user was.
            if (reason in setOf(ReturnRequest.REASON_TILE, REASON_SHORTCUT) && !answered) finish()
        }
        confirm = dialog
        confirmReason = reason
        dialog.show()
    }

    private fun send(reason: String) {
        startActivity(Intent(this, ReturnSplashActivity::class.java).putExtra(EXTRA_REASON, reason)
            .putExtra(ReturnSplashActivity.EXTRA_ASKED_AT, System.currentTimeMillis()))
    }

    /** A request is pending until the watcher takes it (and the phone restarts into One UI). */
    private fun showState() {
        val pending = ReturnRequest.pending(this)
        back.isEnabled = !pending
        handler.removeCallbacks(noAnswer)
        if (pending) {
            status.setText(R.string.status_returning)
            status.visibility = View.VISIBLE
            handler.postDelayed(noAnswer, NO_ANSWER_MS)
        } else {
            status.visibility = View.GONE
        }
    }

    /** Android 13+: SystemUI asks the user to add the tile (onCreate hides the button before). */
    private fun requestTile() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, ReturnTileService::class.java),
            getString(R.string.tile_label),
            Icon.createWithResource(this, R.drawable.ic_tile),
            mainExecutor,
        ) { result ->
            if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
            ) {
                addTile.title = getString(R.string.tile_added)
                addTile.contentDescription = getString(R.string.tile_added_description)
                addTile.isEnabled = false
            }
        }
    }

    companion object {
        private const val REASON_SHORTCUT = "shortcut"
        const val EXTRA_REASON = "com.fahadali.oneos.guest.REASON"
        private const val STATE_CONFIRM = "confirm"

        /** The watcher looks every second, but its diagnostics can hold it up for a while. */
        private const val NO_ANSWER_MS = 30_000L
    }
}
