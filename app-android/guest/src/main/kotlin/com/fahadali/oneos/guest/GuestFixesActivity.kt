package com.fahadali.oneos.guest

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.NestedScrollView
import com.fahadali.oneos.core.model.Hotfixes
import com.fahadali.oneos.core.model.LiveAgent
import com.fahadali.oneos.core.model.LiveAgent.FixStatus
import com.fahadali.oneos.core.model.LiveScope
import com.fahadali.oneos.core.model.LiveScopes
import com.fahadali.oneos.shared.NativeCards
import dev.oneuiproject.oneui.layout.ToolbarLayout
import dev.oneuiproject.oneui.utils.applyEdgeToEdge
import dev.oneuiproject.oneui.widget.CardItemView
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/**
 * OneOS fixes while this system runs (docs/guest-live-spec.md 3.6 and 3.7; owner 12-20: "live fixes inside the
 * guest; only go back to One UI if something will cause a full reboot"). The page shows the fix in use (applied
 * live, or added by the start), "Check for fixes" ([LiveFixes]: download, then the session's agent checks it), the
 * agent's progress from fix.status, and Undo. What a fix restarts is said in words before it applies: an app,
 * SystemUI (about 2 s), this system's own Android (a few seconds, you stay here), or only the next start from One UI.
 *
 * Everything on it is read from the agent's files every second, not kept here: an applied fix may restart this
 * app (its own fix) or this system's Android, and the page opened again afterwards shows how it ended. A request's
 * result is shown once, in a dialog, to the screen that follows it ([LiveFixes.follow]).
 */
class GuestFixesActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var dialog: AlertDialog? = null
    private lateinit var list: LinearLayout
    private lateinit var check: Button
    private var shown: Page? = null
    private var progressRow: CardItemView? = null
    private var progressBar: ProgressBar? = null

    private val poll = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            tick()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyEdgeToEdge()
        setContentView(R.layout.activity_guest_fixes)
        val toolbar = findViewById<ToolbarLayout>(R.id.guest_fixes_toolbar)
        toolbar.setTitle(getString(R.string.fixes_title))
        toolbar.showNavigationButtonAsBack = true
        toolbar.setNavigationButtonOnClickListener { onBackPressedDispatcher.onBackPressed() }
        toolbar.setAdaptiveMarginProvider(dev.oneuiproject.oneui.widget.AdaptiveCoordinatorLayout.MARGIN_PROVIDER_ZERO)
        toolbar.setEdgeInsetHorizontal(0f)
        val footer = findViewById<View>(R.id.guest_fixes_footer)
        toolbar.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, 0)
            (footer.layoutParams as ViewGroup.MarginLayoutParams).apply { bottomMargin = bars.bottom; footer.layoutParams = this }
            insets
        }
        toolbar.findViewById<dev.oneuiproject.oneui.widget.RoundedFrameLayout>(dev.oneuiproject.oneui.design.R.id.tbl_main_content).apply {
            roundedCorners = 0
            fillHorizontalPadding = false
        }
        toolbar.findViewById<View>(dev.oneuiproject.oneui.design.R.id.tbl_bottom_corners).visibility = View.GONE
        val scroll = findViewById<NestedScrollView>(R.id.guest_fixes_scroll)
        if (GuestName.read()?.contains("Infinity", true) != true) {
            scroll.seslSetFadingEdgeEnabled(true)
            scroll.seslSetFadingEdgeColor(getColor(R.color.preboot_page))
        }
        footer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val n = (footer.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
            val want = footer.height + n + dp(24)
            if (scroll.paddingBottom != want) scroll.setPadding(0, 0, 0, want)
        }
        list = findViewById(R.id.guest_fixes_list)
        check = findViewById(R.id.guest_fixes_check)
        check.setOnClickListener {
            if (LiveFixes.localBusy) {
                LiveFixes.cancel()
            } else if (!LiveFixes.check(this)) {
                return@setOnClickListener
            }
            tick()
        }
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        dialog?.let {
            it.setOnDismissListener(null)
            it.dismiss()
        }
        dialog = null
        super.onDestroy()
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()

    private fun show(d: AlertDialog) {
        dialog?.let {
            it.setOnDismissListener(null)
            it.dismiss()
        }
        d.setOnDismissListener { if (dialog === d) dialog = null }
        dialog = d
        d.show()
    }

    private fun message(text: String, title: String = getString(R.string.fixes_title)) {
        show(AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton(android.R.string.ok, null).create())
    }

    // ------------------------------------------------------------------ words

    private fun appLabel(pkg: String): String =
        runCatching { packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString() }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg

    /** What applying (or taking off) a fix of [scope] restarts, in a sentence (LiveScopes.labelId picks it). */
    private fun scopeText(scope: LiveScope): String = when (LiveScopes.labelId(scope)) {
        "app" -> {
            val others = scope.pkgs.filter { it != packageName }
            when {
                others.isEmpty() -> getString(R.string.fixes_scope_self)
                others.size < scope.pkgs.size -> getString(R.string.fixes_scope_app_and_self, others.joinToString(", ", transform = ::appLabel))
                else -> getString(R.string.fixes_scope_app, others.joinToString(", ", transform = ::appLabel))
            }
        }
        "systemui" -> getString(R.string.fixes_scope_systemui)
        "soft" -> getString(R.string.fixes_scope_soft)
        "none" -> getString(R.string.fixes_scope_none)
        else -> getString(R.string.fixes_scope_next)
    }

    /** The agent's working line in words, with its step count when it has one. */
    private fun statusText(s: FixStatus): Triple<String, Int, Int> = when (s) {
        FixStatus.Checking -> Triple(getString(R.string.fixes_st_checking), -1, 0)
        FixStatus.Staging -> Triple(getString(R.string.fixes_st_staging), -1, 0)
        is FixStatus.Applying -> Triple(getString(R.string.fixes_st_applying, s.done, s.total), s.done, s.total)
        is FixStatus.Restarting -> Triple(
            when (LiveScopes.labelId(s.scope)) {
                "app" -> if (s.scope.pkgs.all { it == packageName }) getString(R.string.fixes_st_restarting_self)
                else getString(R.string.fixes_st_restarting_app, s.scope.pkgs.filter { it != packageName }.joinToString(", ", transform = ::appLabel))
                "systemui" -> getString(R.string.fixes_st_restarting_systemui)
                "soft" -> getString(R.string.fixes_st_restarting_soft)
                else -> getString(R.string.fixes_st_working)
            }, -1, 0,
        )
        is FixStatus.Watching -> Triple(getString(R.string.fixes_st_watching, s.secondsLeft), -1, 0)
        else -> Triple(getString(R.string.fixes_st_working), -1, 0)
    }

    private fun entryTitle(serial: Long, testing: Boolean) =
        getString(if (testing) R.string.fixes_entry_testing else R.string.fixes_entry, serial)

    private fun notesText(notes: String) = Hotfixes.displayNotes(notes) ?: getString(R.string.fixes_notes_fallback)

    private fun time(epochMs: Long) = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(epochMs))

    // ------------------------------------------------------------------ the page

    /** What the page shows; rebuilt only when it changes (the progress line is updated in place). */
    private data class Page(
        val on: Boolean,
        val apply: Boolean,
        val live: LiveAgent.Live?,
        /** The live fix's notes, from the plan that applied it. */
        val liveNotes: String?,
        val staged: Long,
        val busy: Boolean,
        val localBusy: Boolean,
        val undoNow: Boolean,
        val progress: Boolean,
        val result: String?,
        val planned: Long?,
    )

    private fun tick() {
        val now = System.currentTimeMillis()
        // This screen's request, answered: shown once.
        when (val f = LiveFixes.follow(this, now)) {
            is LiveFixes.Follow.NoAnswer -> {
                LiveFixes.forget(this)
                GuestAgent.cancelFix()
                // A check's downloads the agent never took go too.
                if (f.request == LiveAgent.Request.PLAN) GuestAgent.clearFixDownloads()
                message(getString(if (f.request == LiveAgent.Request.UNDO) R.string.fixes_no_answer_undo else R.string.fixes_no_answer))
            }
            is LiveFixes.Follow.Agent -> if (f.status.finished) {
                LiveFixes.forget(this)
                result(f.request, f.status)
            }
            else -> Unit
        }
        // The check's own answer (nothing reached the agent): shown once.
        (LiveFixes.local as? LiveFixes.Local.Answer)?.let {
            LiveFixes.local = null
            answer(it)
        }
        render(now)
    }

    private fun render(now: Long) {
        val info = GuestAgent.fixInfo()
        val live = GuestAgent.fixLive()
        val status = GuestAgent.fixStatus()
        val local = LiveFixes.local
        val follow = LiveFixes.follow(this, now)
        // The progress line: the check here, a request not taken yet, or the agent's work (anyone's, also after
        // this app was restarted by the fix it applied).
        val working = LiveFixes.agentWorking(now)
        val progress: Triple<String, Int, Int>? = when {
            local is LiveFixes.Local.Looking -> Triple(getString(R.string.fixes_st_looking), -1, 0)
            local is LiveFixes.Local.Downloading -> Triple(
                getString(R.string.fixes_st_downloading, local.done + 1, local.total,
                    android.text.format.Formatter.formatShortFileSize(this, local.totalBytes)),
                (local.bytes / 1024).toInt(), (local.totalBytes / 1024).toInt().coerceAtLeast(1),
            )
            LiveFixes.localBusy -> Triple(getString(R.string.fixes_st_looking), -1, 0)
            follow is LiveFixes.Follow.Waiting -> Triple(getString(if (follow.slow) R.string.fixes_st_slow else R.string.fixes_st_asking), -1, 0)
            follow is LiveFixes.Follow.Agent && !follow.status.finished -> statusText(follow.status)
            working != null -> statusText(working.first)
            else -> null
        }
        val busy = progress != null
        // During the watch, Undo is how the user ends it early; otherwise not while anything runs.
        val watching = (working?.first ?: (follow as? LiveFixes.Follow.Agent)?.status) is FixStatus.Watching
        val recent = status?.takeIf { it.first.finished && now - it.second in -2_000L..LiveFixes.RESULT_KEEP_MS }
        val result = if (busy) null else when (val s = recent?.first) {
            is FixStatus.Undone -> getString(R.string.fixes_last_undone, s.reason)
            is FixStatus.Failed -> getString(R.string.fixes_last_failed, s.reason)
            else -> null
        }
        val top = maxOf(live?.serial ?: 0L, info?.live ?: 0L, info?.staged ?: 0L)
        val planned = (recent?.first as? FixStatus.Planned)?.takeIf { !busy && it.serial > top && it.live > 0 }?.serial
        val page = Page(
            on = info?.on == true, apply = info?.apply == true, live = live,
            liveNotes = live?.let { l -> GuestAgent.fixPlan()?.first?.takeIf { it.serial == l.serial }?.notes?.let(Hotfixes::displayNotes) },
            staged = info?.staged ?: 0L,
            busy = busy, localBusy = LiveFixes.localBusy, undoNow = live != null && (!busy || watching),
            progress = busy, result = result, planned = planned,
        )
        if (page != shown) build(page)
        progress?.let { (text, done, total) ->
            progressRow?.title = text
            progressBar?.apply {
                if (total > 0 && done >= 0) {
                    isIndeterminate = false
                    max = total
                    this.progress = done.coerceAtMost(total)
                } else {
                    isIndeterminate = true
                }
            }
        }
    }

    private fun build(p: Page) {
        shown = p
        list.removeAllViews()
        progressRow = null
        progressBar = null
        val color = getColor(R.color.preboot_card)
        if (!p.on) {
            NativeCards.row(NativeCards.section(list, null, color), getString(R.string.fixes_off), getString(R.string.fixes_off_summary))
            check.isEnabled = false
            return
        }
        // In use now.
        val inUse = NativeCards.section(list, getString(R.string.fixes_in_use), color)
        val live = p.live
        when {
            live != null -> {
                val at = time(live.at * 1000)
                val state = getString(if (live.healthy) R.string.fixes_live_at else R.string.fixes_live_checking, at)
                NativeCards.row(inUse, getString(R.string.fixes_entry, live.serial), p.liveNotes?.let { "$state\n$it" } ?: state)
                NativeCards.row(inUse, getString(R.string.fixes_undo), scopeText(live.scope)) { confirmUndo(live) }.isEnabled = p.undoNow
            }
            p.staged > 0 -> NativeCards.row(inUse, getString(R.string.fixes_entry, p.staged), getString(R.string.fixes_staged_summary))
            else -> NativeCards.row(inUse, getString(R.string.fixes_none), getString(R.string.fixes_none_summary))
        }
        if (live != null && p.staged > 0 && p.staged != live.serial) {
            NativeCards.row(inUse, getString(R.string.fixes_entry, p.staged), getString(R.string.fixes_staged_under_live))
        }
        // Under way.
        if (p.progress) {
            val card = NativeCards.section(list, null, color)
            progressRow = NativeCards.row(card, getString(R.string.fixes_st_working), getString(R.string.fixes_progress_note))
            progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
            card.addView(progressBar, LinearLayout.LayoutParams(-1, -2).apply {
                leftMargin = dp(24); rightMargin = dp(24); bottomMargin = dp(16)
            })
        }
        // Checked, not applied yet.
        p.planned?.let { serial ->
            NativeCards.row(NativeCards.section(list, null, color), getString(R.string.fixes_planned, serial), getString(R.string.fixes_planned_summary)) {
                planDialog()
            }
        }
        // How the last one ended.
        p.result?.let { NativeCards.row(NativeCards.section(list, null, color), getString(R.string.fixes_last), it) }
        NativeCards.row(NativeCards.section(list, null, color), getString(if (p.apply) R.string.fixes_note else R.string.fixes_note_off))
        check.setText(if (p.localBusy) android.R.string.cancel else R.string.fixes_check)
        check.isEnabled = p.localBusy || !p.busy
    }

    // ------------------------------------------------------------------ dialogs

    /** The check's answer when it ended here. */
    private fun answer(a: LiveFixes.Local.Answer) {
        val title = if (a.serial > 0) entryTitle(a.serial, a.testing) else getString(R.string.fixes_title)
        val text = when (a.kind) {
            LiveFixes.Kind.NONE_PUBLISHED -> getString(R.string.fixes_none_published)
            LiveFixes.Kind.OFFLINE -> getString(R.string.fixes_offline, a.detail)
            LiveFixes.Kind.ALREADY_STAGED -> getString(R.string.fixes_already_staged, a.serial)
            LiveFixes.Kind.ALREADY_LIVE -> getString(R.string.fixes_already_live, a.serial)
            LiveFixes.Kind.NOT_THIS_SYSTEM -> getString(R.string.fixes_not_this_system)
            LiveFixes.Kind.REVERT -> getString(R.string.fixes_revert)
            LiveFixes.Kind.NEXT_ONLY -> notesText(a.notes) + "\n\n" + getString(R.string.fixes_next_only)
            LiveFixes.Kind.APPLY_OFF -> notesText(a.notes) + "\n\n" + getString(R.string.fixes_apply_off)
            LiveFixes.Kind.NOT_READY -> getString(R.string.fixes_not_ready)
            LiveFixes.Kind.BUSY -> getString(R.string.fixes_busy)
            LiveFixes.Kind.DOWNLOAD_FAILED -> getString(R.string.fixes_download_failed, a.detail)
            LiveFixes.Kind.NO_SPACE -> getString(R.string.fixes_no_space)
            LiveFixes.Kind.FAILED -> getString(R.string.fixes_request_failed, a.detail)
        }
        message(text, title)
    }

    /** The agent's answer to this screen's request. */
    private fun result(request: LiveAgent.Request, s: FixStatus) {
        when (s) {
            is FixStatus.Planned -> planDialog()
            is FixStatus.Done -> message(getString(R.string.fixes_done), getString(R.string.fixes_entry, s.serial))
            // The agent's own words for the user's Undo; anything else (a failed health check) says why.
            is FixStatus.Undone -> message(
                if (request == LiveAgent.Request.UNDO && s.reason == UNDO_REASON) getString(R.string.fixes_undone_by_you)
                else getString(R.string.fixes_undone, s.reason),
            )
            is FixStatus.Failed -> message(
                getString(
                    when (request) {
                        LiveAgent.Request.PLAN -> R.string.fixes_check_failed
                        // An Undo that was refused: the fix stays on, nothing was taken off.
                        LiveAgent.Request.UNDO -> R.string.fixes_undo_failed
                        else -> R.string.fixes_failed
                    },
                    s.reason,
                ),
            )
            else -> Unit
        }
    }

    /** The checked fix (fix.plan): its notes, what applies now and what it restarts, what waits for the next start. */
    private fun planDialog() {
        val plan = GuestAgent.fixPlan()?.first
        if (plan == null) {
            message(getString(R.string.fixes_plan_gone))
            return
        }
        val info = GuestAgent.fixInfo()
        val nowN = plan.files.size
        val nextN = plan.next.size + plan.ops.size
        // The fix applied now comes off first, and the agent restarts for both (guest_agent.sh do_apply: smax).
        val replaces = GuestAgent.fixLive()?.takeIf { it.serial != plan.serial }
        val scope = replaces?.let { LiveScopes.max(plan.scope, it.scope) } ?: plan.scope
        val soft = scope.level == LiveScope.Level.SOFT
        val blocked = when {
            nowN == 0 -> null
            info?.apply != true -> getString(R.string.fixes_apply_off)
            soft && !info.soft -> getString(R.string.fixes_soft_unavailable)
            else -> null
        }
        val text = buildString {
            append(notesText(plan.notes))
            if (nowN > 0) append("\n\n").append(getString(R.string.fixes_plan_now, scopeText(scope)))
            if (nowN > 0 && replaces != null) append("\n").append(getString(R.string.fixes_plan_replaces, replaces.serial))
            if (nextN > 0) append("\n\n").append(getString(R.string.fixes_plan_next, nextN))
            if (nowN == 0) append("\n\n").append(getString(R.string.fixes_next_only))
            blocked?.let { append("\n\n").append(it) }
        }
        val b = AlertDialog.Builder(this).setTitle(entryTitle(plan.serial, plan.channel == "testing")).setMessage(text)
        if (nowN > 0 && blocked == null) {
            b.setPositiveButton(R.string.fixes_apply_now) { _, _ -> send(LiveAgent.Request.APPLY) }
            b.setNegativeButton(R.string.fixes_at_next_start) { _, _ ->
                android.widget.Toast.makeText(applicationContext, R.string.fixes_at_next_start_toast, android.widget.Toast.LENGTH_LONG).show()
            }
        } else {
            b.setPositiveButton(android.R.string.ok, null)
        }
        show(b.create())
    }

    private fun confirmUndo(live: LiveAgent.Live) {
        show(AlertDialog.Builder(this).setTitle(getString(R.string.fixes_undo_q, live.serial))
            .setMessage(getString(R.string.fixes_undo_msg, scopeText(live.scope)))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.fixes_undo) { _, _ -> send(LiveAgent.Request.UNDO) }
            .create())
    }

    private fun send(request: LiveAgent.Request) {
        try {
            LiveFixes.ask(this, request)
        } catch (_: LiveFixes.NotReady) {
            message(getString(R.string.fixes_not_ready))
            return
        } catch (e: IOException) {
            message(getString(R.string.fixes_request_failed, e.message ?: e.javaClass.simpleName))
            return
        }
        tick()
    }

    private companion object {
        /** guest_agent.sh's reason for the user's Undo (undo_live "you took the fix off"). */
        const val UNDO_REASON = "you took the fix off"
    }
}
