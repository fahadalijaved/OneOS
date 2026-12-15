package com.fahadali.oneos.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosConf
import com.fahadali.oneos.core.model.OneiosConfLint
import com.fahadali.oneos.core.model.OneiosConfLint.Issue
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosToolJob
import dev.oneuiproject.oneui.layout.ToolbarLayout

/** Edit config/xnuhost.conf in memory. Only Save, confirmed Save anyway and Restore write through root. */
class OneiosConfEditActivity : EdgeToEdgeActivity() {
    private lateinit var editor: EditText
    private val ui = OneiosConfUi(this)
    private var unsubscribe: (() -> Unit)? = null
    private var base: String? = null
    private var dirty = false
    private var quiet = false
    private var reloading = false
    private var saves = 0
    private var justSaved = false
    private var jumpTo = 0
    private var pendingCheck = false
    private var displayed: OneiosConfLint? = null
    private val marks = mutableListOf<BackgroundColorSpan>()
    private val liveCheck = Runnable { checkDraft() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_oneios_conf_edit)
        val toolbar = findViewById<ToolbarLayout>(R.id.oneios_toolbar)
        OneiosScreens.setUp(this, toolbar, getString(R.string.oneios_switches_edit))
        applyEdgeToEdgeInsets(toolbar)
        toolbar.expandedSubtitle = OneiosConf.FILE
        editor = findViewById(R.id.oneios_conf_text)
        saves = savedInstanceState?.getInt(KEY_SAVES) ?: OneiosConfJob.state.saves
        jumpTo = savedInstanceState?.getInt(KEY_LINE) ?: intent.getIntExtra(KEY_LINE, 0)
        base = savedInstanceState?.getString(KEY_BASE)
        reloading = savedInstanceState?.getBoolean(KEY_RELOAD) == true
        savedInstanceState?.getString(KEY_TEXT)?.let {
            editor.setText(it)
            editor.setSelection(savedInstanceState.getInt(KEY_CURSOR).coerceIn(0, it.length))
            dirty = base != null && it != base
        }
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(draft: Editable?) {
                if (quiet || draft == null) return
                val changed = !draft.contentEquals(base)
                val needsRender = !pendingCheck || changed != dirty
                dirty = changed
                justSaved = false
                // Invalidate old actions immediately. Coalesce edits while typing or a check is running.
                pendingCheck = OneiosConfJob.state.tool
                scheduleCheck()
                if (needsRender) render()
            }
        })
        findViewById<Button>(R.id.oneios_primary).setOnClickListener { save(force = false) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = discardIfNeeded { finish() }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_TEXT, editor.text.toString())
        outState.putString(KEY_BASE, base)
        outState.putInt(KEY_CURSOR, editor.selectionEnd)
        outState.putInt(KEY_LINE, jumpTo)
        outState.putBoolean(KEY_RELOAD, reloading)
        outState.putInt(KEY_SAVES, saves)
    }

    override fun onStart() {
        super.onStart()
        val c = OneiosConfJob.state
        if (!c.busy && (base == null || !c.loaded)) OneiosConfJob.load(this)
        pendingCheck = dirty && c.draft?.matches(editor.text) != true
        val conf = OneiosConfJob.observe { if (it === OneiosConfJob.state) taken(it) }
        val job = OneiosJob.observeBy({ listOf(it.busy, it.status?.sessionOpen, it.status?.sessionReturning) }) { render() }
        val tool = OneiosToolJob.observeBy({ it.busy }) { render() }
        unsubscribe = { conf(); job(); tool() }
    }

    override fun onStop() {
        editor.removeCallbacks(liveCheck)
        unsubscribe?.invoke()
        unsubscribe = null
        super.onStop()
    }

    private fun scheduleCheck() {
        editor.removeCallbacks(liveCheck)
        if (pendingCheck && !OneiosConfJob.state.busy) editor.postDelayed(liveCheck, CHECK_DELAY_MS)
    }

    private fun checkDraft() {
        val c = OneiosConfJob.state
        if (c.busy || !c.tool || base == null) return
        editor.removeCallbacks(liveCheck)
        pendingCheck = false
        OneiosConfJob.check(this, editor.text.toString())
    }

    /** The check result never replaces input. A failed reload or save keeps the entire draft. */
    private fun taken(c: OneiosConfJob.State) {
        if (!c.busy) {
            val text = c.show?.text
            val saved = c.lastOk && c.saves > saves && c.lastOp in WRITES
            saves = c.saves
            if (text != null && (base == null || saved || (c.lastOk && c.lastOp == "load" && (!dirty || reloading)))) {
                if (!editor.text.contentEquals(text)) {
                    quiet = true
                    try { editor.setText(text) } finally { quiet = false }
                }
                base = text
                dirty = false
                justSaved = saved
                pendingCheck = false
                editor.removeCallbacks(liveCheck)
            }
            reloading = false
            if (dirty && c.tool && c.lastOp == "load" && c.lastOk) pendingCheck = true
            if (!c.tool || c.draft?.matches(editor.text) == true) pendingCheck = false
            // An edit may have arrived after the previous check started. Check the newest text once.
            if (pendingCheck) scheduleCheck()
        }
        render()
        if (jumpTo > 0 && !c.busy) {
            val lint = displayed
            if (lint != null) (lint.errors + lint.warnings).firstOrNull { it.line == jumpTo }?.let { goTo(lint, it) }
            jumpTo = 0
        }
    }

    private fun discardIfNeeded(action: () -> Unit) {
        if (!dirty) return action()
        AlertDialog.Builder(this).setTitle(R.string.oneios_conf_discard)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_conf_discard_run) { _, _ -> action() }.show()
    }

    private fun reload() = discardIfNeeded {
        if (!OneiosConfJob.state.busy) {
            reloading = true
            pendingCheck = false
            editor.removeCallbacks(liveCheck)
            OneiosConfJob.load(this)
        }
    }

    private fun writable() = base != null && OneiosConfJob.state.loaded && OneiosConfJob.canWrite()

    private fun save(force: Boolean) {
        if (!dirty || !writable()) return
        val text = editor.text.toString()
        fun write() {
            if (!writable() || !editor.text.contentEquals(text)) return
            editor.removeCallbacks(liveCheck)
            pendingCheck = false
            OneiosConfJob.write(this, text, force)
            render()
        }
        if (!force) return write()
        AlertDialog.Builder(this).setTitle(R.string.oneios_conf_save_anyway).setMessage(R.string.oneios_conf_force_prompt)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.oneios_conf_save_anyway) { _, _ -> write() }.show()
    }

    private fun render() {
        if (isDestroyed) return
        val c = OneiosConfJob.state
        val session = OneiosJob.state.status
        val lint = if (c.busy || pendingCheck || !c.tool) null else
            c.draft?.takeIf { it.matches(editor.text) } ?: c.saved?.takeIf { it.matches(editor.text) }
        if (displayed !== lint) {
            displayed = lint
            mark(editor.text, lint?.errors.orEmpty())
        }
        val errors = lint?.errors.orEmpty()
        val warnings = lint?.warnings.orEmpty()
        val failure = if (pendingCheck || c.busy) null else ui.operation(c)
        when {
            c.writing -> status(getString(R.string.oneios_switches_saving))
            c.loading && (base == null || reloading) -> status(getString(R.string.oneios_switches_loading))
            failure != null -> {
                val safe = OneiosErrors.preview(failure)
                status(safe.step, safe.reason, R.string.oneios_conf_details) {
                    val retry = when (c.lastOp) {
                        "load" -> OneiosErrors.Action(getString(R.string.oneios_switches_reload)) { reload() }
                        "check" -> OneiosErrors.Action(getString(R.string.oneios_conf_check)) { checkDraft() }
                        else -> null
                    }
                    OneiosErrors.show(this, failure, retry)
                }
            }
            lint != null && errors.isNotEmpty() -> {
                val issue = errors.first()
                val heading = if (errors.size == 1) ui.location(issue) else getString(R.string.oneios_conf_error_count, errors.size)
                val detail = if (errors.size == 1) ui.summary(issue) else ui.location(issue) + " · " + ui.reason(issue)
                val action = if (errors.size == 1 && issue.choices.isNotEmpty()) R.string.oneios_conf_fix else R.string.oneios_conf_review
                status(heading, detail, action) { ui.review(errors, warnings = false) { review(lint, it) } }
            }
            pendingCheck || c.loading -> status(getString(R.string.oneios_conf_checking))
            session?.sessionReturning == true -> status(getString(R.string.oneios_page_sub_returning), getString(R.string.oneios_switches_session_returning))
            session?.sessionOpen == true -> status(getString(R.string.oneios_page_sub_open), getString(R.string.oneios_switches_session))
            !OneiosConfJob.canWrite() -> status(OneiosConf.FILE, getString(R.string.oneios_error_busy))
            c.loaded && !c.tool -> status(OneiosConf.FILE, getString(R.string.oneios_conf_plain))
            else -> status(
                if (justSaved) getString(R.string.oneios_conf_saved) else getString(R.string.oneios_conf_ok),
                when {
                    dirty -> getString(R.string.oneios_conf_unsaved)
                    warnings.isNotEmpty() -> getString(R.string.oneios_conf_warning_info)
                    else -> OneiosConf.FILE
                },
            )
        }
        val editable = base != null && !c.writing && !reloading
        if (editor.isEnabled != editable) editor.isEnabled = editable
        findViewById<Button>(R.id.oneios_conf_warnings).apply {
            visibility = if (warnings.isEmpty()) View.GONE else View.VISIBLE
            if (lint != null && warnings.isNotEmpty()) {
                text = getString(R.string.oneios_conf_warning_count, warnings.size)
                setOnClickListener { ui.warnings(warnings, R.string.oneios_conf_go) { goTo(lint, it) } }
            } else setOnClickListener(null)
        }
        findViewById<Button>(R.id.oneios_primary).isEnabled = dirty && writable() && errors.isEmpty()
        findViewById<View>(R.id.oneios_primary_spinner).visibility = if (c.writing) View.VISIBLE else View.GONE
        invalidateOptionsMenu()
    }

    private fun status(title: String, detail: String = OneiosConf.FILE, action: Int = 0, click: (() -> Unit)? = null) {
        findViewById<TextView>(R.id.oneios_conf_heading).apply {
            text = title
            setTextColor(getColor(if (click == null) R.color.oneios_check_title else R.color.oneios_check_fail))
        }
        findViewById<TextView>(R.id.oneios_conf_detail).text = detail
        val listener = click?.let { View.OnClickListener { _ -> it() } }
        findViewById<View>(R.id.oneios_conf_status).apply {
            setOnClickListener(listener)
            isClickable = listener != null
        }
        findViewById<Button>(R.id.oneios_conf_action).apply {
            visibility = if (action == 0) View.GONE else View.VISIBLE
            if (action != 0) setText(action)
            setOnClickListener(listener)
        }
    }

    private fun mark(text: Editable, errors: List<Issue>) {
        // Remove only our marks. IMEs use their own spans while composing.
        marks.forEach(text::removeSpan)
        marks.clear()
        val color = (getColor(R.color.oneios_check_fail) and 0x00FFFFFF) or 0x33000000
        for (issue in errors.distinctBy { it.line }) {
            if (issue.end <= issue.start) continue
            val span = BackgroundColorSpan(color)
            marks.add(span)
            text.setSpan(span, issue.start, issue.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun current(lint: OneiosConfLint): Boolean {
        if (displayed === lint && !OneiosConfJob.state.busy && editor.isEnabled && lint.matches(editor.text)) return true
        Toast.makeText(this, R.string.oneios_conf_changed, Toast.LENGTH_SHORT).show()
        return false
    }

    private fun goTo(lint: OneiosConfLint, issue: Issue) {
        if (issue.line == null || !current(lint)) return
        editor.requestFocus()
        editor.setSelection(issue.end)
        editor.bringPointIntoView(issue.end)
    }

    private fun review(lint: OneiosConfLint, issue: Issue) {
        if (!current(lint)) return
        goTo(lint, issue)
        val failure = ui.failure(issue)
        val go = issue.line?.let { OneiosErrors.Action(getString(R.string.oneios_conf_go)) { goTo(lint, issue) } }
        if (issue.choices.isEmpty()) return OneiosErrors.show(this, failure, go)

        val options = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = PrebootCards.dp(this, 20)
            setPadding(pad, pad / 2, pad, 0)
        }
        options.addView(TextView(this).apply {
            text = getString(R.string.oneios_conf_draft_hint, ui.reason(issue))
            textSize = 16f
        })
        val dialog = AlertDialog.Builder(this).setTitle(ui.location(issue))
            .setView(ScrollView(this).apply { addView(options) })
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.oneios_switch_copy_error, null)
            .setPositiveButton(R.string.oneios_conf_go) { _, _ -> goTo(lint, issue) }.create()
        for (value in issue.choices) {
            val assignment = "${issue.rule?.name}=$value"
            val label = if (issue.rule?.kind == OneiosConf.Kind.BOOL && (value == "1" || value == "0")) {
                val state = getString(if (value == "1") R.string.oneios_hardware_on else R.string.oneios_hardware_off)
                getString(R.string.oneios_conf_bool_option, assignment, state)
            } else assignment
            options.addView(Button(this).apply {
                isAllCaps = false
                text = label
                setOnClickListener {
                    dialog.dismiss()
                    if (!current(lint)) return@setOnClickListener
                    val replacement = lint.fix(editor.text, issue, value) ?: return@setOnClickListener
                    editor.text.replace(issue.start, issue.end, replacement)
                    editor.setSelection(issue.start + replacement.length)
                    editor.bringPointIntoView(editor.selectionEnd)
                    checkDraft()
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { OneiosErrors.copy(this, failure) }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val c = OneiosConfJob.state
        fun item(id: Int, title: Int, enabled: Boolean) = menu.add(Menu.NONE, id, Menu.NONE, title).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            isEnabled = enabled
        }
        if (c.tool) {
            item(M_CHECK, R.string.oneios_conf_check, !c.busy && base != null)
            item(M_FORCE, R.string.oneios_conf_save_anyway, writable() && dirty)
        }
        item(M_RESTORE, R.string.oneios_conf_restore, writable() && (!c.tool || c.show?.backup == true))
        item(M_RELOAD, R.string.oneios_switches_reload, !c.busy)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            M_CHECK -> checkDraft()
            M_FORCE -> save(force = true)
            M_RESTORE -> AlertDialog.Builder(this).setTitle(R.string.oneios_conf_restore).setMessage(R.string.oneios_conf_restore_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.oneios_conf_restore) { _, _ ->
                    if (writable()) {
                        pendingCheck = false
                        editor.removeCallbacks(liveCheck)
                        OneiosConfJob.restore(this)
                        render()
                    }
                }.show()
            M_RELOAD -> reload()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    companion object {
        private const val CHECK_DELAY_MS = 600L
        private val WRITES = setOf("write", "write-force", "restore")
        private const val KEY_TEXT = "conf_text"
        private const val KEY_BASE = "conf_base"
        private const val KEY_CURSOR = "conf_cursor"
        private const val KEY_RELOAD = "conf_reload"
        private const val KEY_LINE = "conf_line"
        private const val KEY_SAVES = "conf_saves"
        private const val M_CHECK = 1
        private const val M_FORCE = 2
        private const val M_RESTORE = 3
        private const val M_RELOAD = 4

        fun intent(ctx: Context, line: Int? = null): Intent =
            Intent(ctx, OneiosConfEditActivity::class.java).putExtra(KEY_LINE, line ?: 0)
    }
}
