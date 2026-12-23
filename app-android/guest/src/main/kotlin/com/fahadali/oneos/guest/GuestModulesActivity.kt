package com.fahadali.oneos.guest

import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.NestedScrollView
import com.fahadali.oneos.core.model.GuestModuleBundle
import com.fahadali.oneos.shared.ModuleCards
import com.fahadali.oneos.shared.ModuleUpdates
import com.fahadali.oneos.shared.NativeCards
import com.google.android.material.appbar.AppBarLayout
import dev.oneuiproject.oneui.R as OuiIcons
import dev.oneuiproject.oneui.layout.ToolbarLayout
import dev.oneuiproject.oneui.utils.applyEdgeToEdge
import dev.oneuiproject.oneui.widget.RoundedLinearLayout
import java.io.File
import java.util.concurrent.Executors

/** Native module list, search/filters, quick actions, update checker, session log viewer and batch ZIP import. */
class GuestModulesActivity : AppCompatActivity() {
    private enum class Filter { ALL, ACTIVE, DISABLED, PENDING }

    private var state = GuestRuntime.State()
    private var busy = false
    private var loaded = false
    private var sessionChanged = false
    private var query = ""
    private var filter = Filter.ALL
    private val availableUpdates = LinkedHashMap<String, ModuleUpdates.UpdateInfo>()
    private val updateIo = Executors.newSingleThreadExecutor()

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty() && !busy) importUris(uris)
    }

    private fun importUris(uris: List<Uri>) {
        busy = true
        render()
        var stagedCount = 0
        val errors = mutableListOf<String>()
        GuestRuntime.work({
            uris.forEach { uri ->
                var zip: File? = null
                val bundle = File.createTempFile("guest-module-", ".bundle", cacheDir)
                runCatching {
                    val copied = ModuleUpdates.copyDocument(this, uri)
                    zip = copied
                    val info = GuestModuleBundle.write(copied, bundle)
                    GuestRuntime.control("import", info.id, bundle.absolutePath)
                    availableUpdates.remove(info.id)
                    stagedCount++
                }.onFailure { err ->
                    errors += (err.message ?: getString(R.string.module_zip_unreadable))
                }
                zip?.delete()
                bundle.delete()
            }
            GuestRuntime.read(applicationContext)
        }) { next ->
            if (isDestroyed) return@work
            busy = false
            if (stagedCount > 0) sessionChanged = true
            if (next.error == null) state = next
            when {
                next.error != null -> showDialog(getString(R.string.gm_title), next.error)
                errors.isEmpty() && stagedCount == 1 -> Toast.makeText(this, getString(R.string.gm_staged_boot), Toast.LENGTH_LONG).show()
                errors.isEmpty() && stagedCount > 1 -> Toast.makeText(this, getString(R.string.module_staged_many, stagedCount), Toast.LENGTH_LONG).show()
                errors.isNotEmpty() && stagedCount == 0 -> showDialog(getString(R.string.gm_title), errors.joinToString("\n"))
                errors.isNotEmpty() -> showDialog(getString(R.string.gm_title), getString(R.string.module_staged_partial, stagedCount, errors.size, errors.joinToString("\n")))
            }
            render()
        }
    }

    private fun importSingleZip(zip: File) {
        busy = true
        render()
        GuestRuntime.work({
            val bundle = File.createTempFile("guest-module-", ".bundle", cacheDir)
            try {
                val info = GuestModuleBundle.write(zip, bundle)
                GuestRuntime.control("import", info.id, bundle.absolutePath)
                availableUpdates.remove(info.id)
                sessionChanged = true
                GuestRuntime.read(applicationContext)
            } finally {
                zip.delete()
                bundle.delete()
            }
        }) { next -> finishChange(next, getString(R.string.gm_staged_boot)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyEdgeToEdge()
        setContentView(R.layout.activity_guest_modules)
        query = savedInstanceState?.getString("query").orEmpty()
        filter = Filter.entries.getOrElse(savedInstanceState?.getInt("filter") ?: 0) { Filter.ALL }
        sessionChanged = savedInstanceState?.getBoolean("session_changed") ?: false

        val toolbar = findViewById<ToolbarLayout>(R.id.guest_modules_toolbar)
        toolbar.setTitle(getString(R.string.gm_manage))
        toolbar.showNavigationButtonAsBack = true
        toolbar.setNavigationButtonOnClickListener { onBackPressedDispatcher.onBackPressed() }
        toolbar.setAdaptiveMarginProvider(dev.oneuiproject.oneui.widget.AdaptiveCoordinatorLayout.MARGIN_PROVIDER_ZERO)
        toolbar.setEdgeInsetHorizontal(0f)
        toolbar.appBarLayout.apply {
            seslSetAllowStateToHide(false)
            setUseFloatingToolbar(false)
        }
        (toolbar.findViewById<View>(dev.oneuiproject.oneui.design.R.id.toolbarlayout_collapsing_toolbar)
            ?.layoutParams as? AppBarLayout.LayoutParams)?.scrollFlags = 0

        val footer = findViewById<View>(R.id.guest_modules_footer)
        toolbar.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, ime.bottom)
            (footer.layoutParams as ViewGroup.MarginLayoutParams).apply {
                bottomMargin = if (ime.bottom > 0) 0 else bars.bottom
                footer.layoutParams = this
            }
            insets
        }
        toolbar.findViewById<dev.oneuiproject.oneui.widget.RoundedFrameLayout>(dev.oneuiproject.oneui.design.R.id.tbl_main_content).apply {
            roundedCorners = 0
            fillHorizontalPadding = false
        }
        toolbar.findViewById<View>(dev.oneuiproject.oneui.design.R.id.tbl_bottom_corners).visibility = View.GONE

        findViewById<RoundedLinearLayout>(R.id.guest_modules_search_wrap).apply {
            roundedCorners = androidx.appcompat.util.SeslRoundedCorner.ROUNDED_CORNER_ALL
            val value = android.util.TypedValue()
            theme.resolveAttribute(androidx.appcompat.R.attr.roundedCornerColor, value, true)
            roundedCornersColor = value.data
        }
        val searchClear = findViewById<ImageButton>(R.id.guest_modules_search_clear)
        val searchInput = findViewById<EditText>(R.id.guest_modules_search)
        searchInput.setText(query)
        searchClear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
        searchClear.setOnClickListener { searchInput.setText("") }
        searchInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                true
            } else false
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val next = s?.toString().orEmpty()
                searchClear.visibility = if (next.isEmpty()) View.GONE else View.VISIBLE
                if (next != query) {
                    query = next
                    render()
                }
            }
        })

        val scroll = findViewById<NestedScrollView>(R.id.guest_modules_scroll)
        if (GuestName.read()?.contains("Infinity", true) != true) {
            scroll.seslSetFadingEdgeEnabled(true)
            scroll.seslSetFadingEdgeColor(getColor(R.color.preboot_page))
        }
        footer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val n = (footer.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
            scroll.setPadding(0, 0, 0, footer.height + n + dp(24))
        }
        findViewById<Button>(R.id.guest_modules_import).setOnClickListener {
            AlertDialog.Builder(this).setTitle(getString(R.string.gm_import_title))
                .setMessage(getString(R.string.gm_import_msg))
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(getString(R.string.gm_choose_zip)) { _, _ ->
                    picker.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
                }.show()
        }
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("query", query)
        outState.putInt("filter", filter.ordinal)
        outState.putBoolean("session_changed", sessionChanged)
        super.onSaveInstanceState(outState)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, 2, 1, R.string.gm_session_log)
            .setIcon(OuiIcons.drawable.ic_oui_file_type_txt)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(Menu.NONE, 1, 2, R.string.module_check_all_updates)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(Menu.NONE, 3, 3, R.string.module_refresh)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val hasUpdatable = state.root && !busy && state.modules.any { it.updateUrl.isNotBlank() && !it.removing }
        menu.findItem(1)?.isEnabled = hasUpdatable
        menu.findItem(2)?.isEnabled = state.root && !busy
        menu.findItem(3)?.isEnabled = !busy
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            1 -> { checkAllUpdates(); true }
            2 -> { openSessionLog(); true }
            3 -> { refreshState(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!busy) refreshState()
    }

    override fun onDestroy() {
        updateIo.shutdownNow()
        super.onDestroy()
    }

    private fun refreshState() {
        busy = true
        render()
        GuestRuntime.refresh(this) { next ->
            if (!isDestroyed) {
                loaded = true
                state = next
                busy = false
                render()
            }
        }
    }

    private fun checkAllUpdates() {
        val candidates = state.modules.filter { it.updateUrl.isNotBlank() && !it.removing }
        if (candidates.isEmpty()) return
        busy = true
        render()
        Toast.makeText(this, getString(R.string.module_checking_updates), Toast.LENGTH_SHORT).show()
        updateIo.execute {
            val found = LinkedHashMap<String, ModuleUpdates.UpdateInfo>()
            candidates.forEach { m ->
                runCatching { ModuleUpdates.probe(m.updateUrl, m.versionCode) }
                    .getOrNull()?.let { found[m.id] = it }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy = false
                availableUpdates.clear()
                availableUpdates.putAll(found)
                val msg = if (found.isEmpty()) getString(R.string.module_all_up_to_date) else getString(R.string.module_updates_found, found.size)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                render()
            }
        }
    }

    private fun openSessionLog() {
        busy = true
        render()
        val holder = arrayOf("")
        GuestRuntime.work({
            holder[0] = GuestRuntime.readLogs()
            state
        }) { next ->
            if (isDestroyed) return@work
            busy = false
            if (next.error != null) showDialog(getString(R.string.gm_session_log), next.error)
            else ModuleCards.showOutputDialog(this, getString(R.string.gm_session_log), holder[0], getString(R.string.gm_session_log_empty))
            render()
        }
    }

    private fun finishChange(next: GuestRuntime.State, message: String) {
        if (isDestroyed) return
        busy = false
        if (next.error == null) {
            state = next
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        } else {
            showDialog(getString(R.string.gm_title), next.error)
        }
        render()
    }

    private fun showDialog(title: String, message: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
    }

    private fun render() {
        invalidateOptionsMenu()
        val cardColor = getColor(R.color.preboot_card)
        val list = findViewById<LinearLayout>(R.id.guest_modules_list)
        list.removeAllViews()

        val searchWrap = findViewById<View>(R.id.guest_modules_search_wrap)
        searchWrap.visibility = if (state.modules.isNotEmpty()) View.VISIBLE else View.GONE

        val hasPending = sessionChanged || state.modules.any { it.pending || it.updateStaged || it.removing }
        if (state.root && hasPending) {
            NativeCards.row(
                NativeCards.section(list, null, cardColor),
                getString(R.string.gm_pending_banner_title),
                getString(R.string.gm_pending_banner_msg),
            ) { GuestRestart.confirm(this) }.isEnabled = !busy
        }

        if (state.modules.isEmpty()) {
            NativeCards.row(
                NativeCards.section(list, null, cardColor),
                if (!loaded || busy) getString(R.string.gm_reading) else if (state.error != null) getString(R.string.gm_runtime_unavailable) else getString(R.string.gm_none),
                state.error ?: getString(R.string.gm_import_hint),
            )
        } else {
            val totalCount = state.modules.size
            val activeCount = state.modules.count { it.enabled && it.installed && !it.removing }
            val pendingCount = state.modules.count { it.pending || it.updateStaged || it.removing }
            val chips = listOf(
                Triple(getString(R.string.module_filter_all), filter == Filter.ALL) { filter = Filter.ALL; render() },
                Triple(getString(R.string.module_filter_active), filter == Filter.ACTIVE) { filter = Filter.ACTIVE; render() },
                Triple(getString(R.string.module_filter_disabled), filter == Filter.DISABLED) { filter = Filter.DISABLED; render() },
                Triple(getString(R.string.module_filter_pending), filter == Filter.PENDING) { filter = Filter.PENDING; render() },
            )
            ModuleCards.addFilterBar(
                list,
                chips,
                getString(R.string.module_counts, totalCount, activeCount, pendingCount),
                cardColor,
            )

            val q = query.trim()
            val visible = state.modules.filter { m ->
                val matchesFilter = when (filter) {
                    Filter.ALL -> true
                    Filter.ACTIVE -> m.enabled && m.installed && !m.removing
                    Filter.DISABLED -> !m.enabled || m.disabledReason.isNotBlank()
                    Filter.PENDING -> m.pending || m.updateStaged || m.removing
                }
                val matchesQuery = q.isBlank() || m.name.contains(q, true) || m.id.contains(q, true) ||
                    m.description.contains(q, true) || m.author.contains(q, true)
                matchesFilter && matchesQuery
            }

            if (visible.isEmpty()) {
                NativeCards.row(NativeCards.section(list, null, cardColor), getString(R.string.module_no_matches), null)
            } else {
                for (module in visible) {
                    val updateInfo = availableUpdates[module.id]
                    val statusText = when {
                        module.removing -> getString(R.string.gm_uninstall_pending)
                        module.updateStaged -> getString(R.string.module_update_staged, module.stagedVersion.ifBlank { "-" })
                        module.pending -> getString(R.string.gm_staged_status)
                        updateInfo != null -> getString(R.string.module_update_available, updateInfo.version)
                        else -> null
                    }
                    val quick = buildQuickActions(module, updateInfo)
                    val localizedReason = ModuleCards.formatDisabledReason(this, module.disabledReason)
                    ModuleCards.add(
                        parent = list,
                        name = module.name,
                        description = module.description,
                        checked = module.enabled,
                        enabled = !busy && state.root,
                        color = cardColor,
                        version = module.version.ifBlank { module.versionCode.takeIf { it > 0 }?.toString().orEmpty() },
                        author = module.author,
                        status = statusText,
                        toggleEnabled = !module.removing && (!module.framework || module.id == state.selected),
                        options = moduleOptions(module, updateInfo),
                        disabledReason = localizedReason,
                        statusError = module.removing,
                        quickActions = quick,
                        reasonActionLabel = getString(R.string.gm_view_log),
                        onReasonClick = { if (!busy && state.root) openSessionLog() },
                        onCardClick = { if (!busy && state.root) showDetails(module, statusText, quick, localizedReason) },
                    ) { enabled ->
                        busy = true
                        render()
                        GuestRuntime.work({
                            GuestRuntime.control("toggle", module.id, if (enabled) "on" else "off")
                            sessionChanged = true
                            GuestRuntime.read(applicationContext)
                        }) {
                            finishChange(it, getString(R.string.gm_change_saved_boot))
                        }
                    }
                }
            }
        }
        if (state.root && !hasPending) {
            NativeCards.row(
                NativeCards.section(list, null, cardColor),
                getString(R.string.gm_restart),
                getString(R.string.gm_restart_hint),
            ) { GuestRestart.confirm(this) }.isEnabled = !busy
        }
        findViewById<Button>(R.id.guest_modules_import).isEnabled = state.root && !busy
    }

    private fun openWebUi(module: GuestRuntime.Module) {
        startActivity(android.content.Intent(this, ModuleWebActivity::class.java).putExtra("module", module.id))
    }

    private fun runModuleAction(module: GuestRuntime.Module) {
        busy = true
        render()
        val outputHolder = arrayOf("")
        GuestRuntime.work({
            outputHolder[0] = GuestRuntime.control("action", module.id)
            GuestRuntime.read(applicationContext)
        }) { next ->
            if (isDestroyed) return@work
            busy = false
            if (next.error == null) {
                state = next
                ModuleCards.showOutputDialog(this, module.name, outputHolder[0], getString(R.string.gm_action_completed))
            } else {
                showDialog(module.name, next.error)
            }
            render()
        }
    }

    private fun triggerUpdate(module: GuestRuntime.Module, cached: ModuleUpdates.UpdateInfo?) {
        busy = true
        render()
        val onDone: (File?) -> Unit = { zip ->
            busy = false
            if (zip != null) importSingleZip(zip) else render()
        }
        if (cached != null) ModuleUpdates.confirmAndDownload(this, module.name, module.id, cached, onDone)
        else ModuleUpdates.check(this, module.name, module.id, module.versionCode, module.updateUrl, onDone)
    }

    private fun confirmRemoveOrRestore(module: GuestRuntime.Module) {
        AlertDialog.Builder(this)
            .setTitle(if (module.removing) getString(R.string.module_cancel_uninstall_q) else getString(R.string.module_uninstall_q, module.name))
            .setMessage(getString(R.string.gm_uninstall_msg))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                busy = true
                render()
                GuestRuntime.work({
                    GuestRuntime.control(if (module.removing) "restore" else "remove", module.id)
                    sessionChanged = true
                    GuestRuntime.read(applicationContext)
                }) {
                    finishChange(it, getString(R.string.gm_change_saved_restart))
                }
            }.show()
    }

    private fun buildQuickActions(module: GuestRuntime.Module, cachedUpdate: ModuleUpdates.UpdateInfo?): List<ModuleCards.QuickAction> = buildList {
        if ("webui" in module.capabilities && module.installed && !module.removing) {
            add(ModuleCards.QuickAction(getString(R.string.module_webui_btn), primary = module.enabled && module.disabledReason.isBlank()) { openWebUi(module) })
        }
        if ("action" in module.capabilities && module.installed && !module.removing) {
            add(ModuleCards.QuickAction(getString(R.string.module_action_btn)) { runModuleAction(module) })
        }
        if (module.updateUrl.isNotBlank() && !module.removing) {
            add(ModuleCards.QuickAction(getString(R.string.module_update_btn), primary = cachedUpdate != null) { triggerUpdate(module, cachedUpdate) })
        }
        if (!module.framework || module.id != state.selected) {
            add(
                ModuleCards.QuickAction(
                    label = if (module.removing) getString(R.string.module_restore_btn) else getString(R.string.module_remove_btn),
                    destructive = !module.removing,
                ) { confirmRemoveOrRestore(module) }
            )
        }
    }

    private fun showDetails(module: GuestRuntime.Module, statusText: String?, actions: List<ModuleCards.QuickAction>, localizedReason: String) {
        val ver = module.version.ifBlank { module.versionCode.takeIf { it > 0 }?.toString().orEmpty() }
        val versionLine = when {
            module.updateStaged && module.stagedVersion.isNotBlank() && ver.isNotBlank() -> "$ver -> ${module.stagedVersion}"
            module.updateStaged && module.stagedVersion.isNotBlank() -> module.stagedVersion
            else -> ver
        }
        val stateLabel = statusText ?: getString(if (module.enabled) R.string.module_status_active else R.string.module_status_disabled)
        val caps = buildList {
            if ("webui" in module.capabilities) add(getString(R.string.module_cap_webui))
            if ("action" in module.capabilities) add(getString(R.string.module_cap_action))
            if (module.updateUrl.isNotBlank()) add(getString(R.string.module_cap_updates))
        }.joinToString(" · ")
        val rows = listOf(
            "" to module.description,
            getString(R.string.module_detail_id) to module.id,
            getString(R.string.module_detail_version) to versionLine,
            getString(R.string.module_detail_author) to module.author,
            getString(R.string.module_detail_status) to stateLabel,
            getString(R.string.module_detail_capabilities) to caps,
            getString(R.string.module_detail_reason) to localizedReason,
        )
        ModuleCards.showDetailsDialog(this, module.name, rows, actions)
    }

    private fun moduleOptions(module: GuestRuntime.Module, cachedUpdate: ModuleUpdates.UpdateInfo?): List<Pair<String, () -> Unit>> = buildList {
        if ("webui" in module.capabilities && module.installed && !module.removing) {
            add(getString(R.string.gm_open_webui) to { openWebUi(module) })
        }
        if ("action" in module.capabilities && module.installed && !module.removing) {
            add(getString(R.string.gm_run_action) to { runModuleAction(module) })
        }
        if (module.updateUrl.isNotBlank() && !module.removing) {
            add(getString(R.string.module_check_updates) to { triggerUpdate(module, cachedUpdate) })
        }
        add(
            (if (module.removing) getString(R.string.module_cancel_uninstall) else getString(R.string.module_uninstall, module.name)) to {
                confirmRemoveOrRestore(module)
            }
        )
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
}
