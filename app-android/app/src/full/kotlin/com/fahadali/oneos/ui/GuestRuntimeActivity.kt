package com.fahadali.oneos.ui

import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.GuestModuleBundle
import com.fahadali.oneos.core.root.RootScript
import com.fahadali.oneos.core.root.RootShell
import com.fahadali.oneos.session.GuestRuntimeStore
import com.fahadali.oneos.session.RootVerbs
import com.fahadali.oneos.shared.ModuleCards
import com.fahadali.oneos.shared.ModuleUpdates
import dev.oneuiproject.oneui.layout.ToolbarLayout
import dev.oneuiproject.oneui.widget.RoundedLinearLayout
import java.io.File
import java.util.concurrent.Executors

/** Pre-boot module manager with search, status filters, batch ZIP import and update checks. */
class GuestRuntimeActivity : EdgeToEdgeActivity() {
    private enum class Filter { ALL, ACTIVE, DISABLED, PENDING }

    private val io = Executors.newSingleThreadExecutor()
    private val updateIo = Executors.newSingleThreadExecutor()
    private lateinit var image: String
    private lateinit var state: GuestRuntimeStore.State
    private var busy = false
    private var loaded = false
    private var importFramework = false
    private var query = ""
    private var filter = Filter.ALL
    private val availableUpdates = LinkedHashMap<String, ModuleUpdates.UpdateInfo>()

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty() && !busy) importUris(uris)
    }

    private fun stageZipFile(zip: File): String {
        val bundle = File.createTempFile("guest-module-", ".bundle", cacheDir)
        try {
            val info = GuestModuleBundle.write(zip, bundle)
            val md = java.security.MessageDigest.getInstance("SHA-256")
            bundle.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    md.update(buffer, 0, n)
                }
            }
            val sum = md.digest().joinToString("") { "%02x".format(it) }
            val reply = RootVerbs.run(
                applicationContext,
                RootScript.Verb.GUEST_MODULE,
                listOf(image, info.id, bundle.length().toString(), sum),
                RootShell.Feed { out -> bundle.inputStream().use { it.copyTo(out) } },
            )
            check(reply.ok) { reply.problem ?: getString(R.string.guest_modules_import_failed) }
            availableUpdates.remove(info.id)
            return info.name
        } finally {
            zip.delete()
            bundle.delete()
        }
    }

    private fun importUris(uris: List<Uri>) {
        busy = true
        render()
        io.execute {
            var stagedCount = 0
            var lastName = ""
            val errors = mutableListOf<String>()
            uris.forEach { uri ->
                runCatching {
                    val zip = ModuleUpdates.copyDocument(this, uri)
                    lastName = stageZipFile(zip)
                    stagedCount++
                }.onFailure { err ->
                    errors += (err.message ?: getString(R.string.guest_modules_import_error))
                }
            }
            val next = runCatching { GuestRuntimeStore.read(applicationContext, image) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy = false
                next.onSuccess { state = it }
                    .onFailure { errors += (it.message ?: getString(R.string.guest_modules_read_failed)) }
                when {
                    errors.isEmpty() && stagedCount == 1 -> Toast.makeText(this, getString(R.string.guest_modules_staged, lastName), Toast.LENGTH_LONG).show()
                    errors.isEmpty() && stagedCount > 1 -> Toast.makeText(this, getString(R.string.module_staged_many, stagedCount), Toast.LENGTH_LONG).show()
                    errors.isNotEmpty() && stagedCount == 0 -> showError(errors.joinToString("\n"))
                    errors.isNotEmpty() -> showError(getString(R.string.module_staged_partial, stagedCount, errors.size, errors.joinToString("\n")))
                }
                render()
            }
        }
    }

    private fun importSingleZip(zip: File) {
        busy = true
        render()
        io.execute {
            val result = runCatching {
                val name = stageZipFile(zip)
                GuestRuntimeStore.read(applicationContext, image) to name
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy = false
                result.onSuccess { (next, name) ->
                    state = next
                    Toast.makeText(this, getString(R.string.guest_modules_staged, name), Toast.LENGTH_LONG).show()
                }.onFailure {
                    showError(it.message ?: getString(R.string.guest_modules_import_error))
                }
                render()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        image = intent.getStringExtra("image") ?: run { finish(); return }
        state = GuestRuntimeStore.State(image)
        importFramework = intent.getBooleanExtra("import_framework", false)
        query = savedInstanceState?.getString("query").orEmpty()
        filter = Filter.entries.getOrElse(savedInstanceState?.getInt("filter") ?: 0) { Filter.ALL }
        setContentView(R.layout.activity_guest_modules)

        val footer = findViewById<View>(R.id.guest_modules_footer)
        val toolbar = findViewById<ToolbarLayout>(R.id.guest_modules_toolbar)
        toolbar.setTitle(getString(R.string.guest_modules_manage))
        toolbar.showNavigationButtonAsBack = true
        toolbar.setNavigationButtonOnClickListener { onBackPressedDispatcher.onBackPressed() }
        toolbar.setAdaptiveMarginProvider(dev.oneuiproject.oneui.widget.AdaptiveCoordinatorLayout.MARGIN_PROVIDER_ZERO)
        toolbar.setEdgeInsetHorizontal(0f)
        applyEdgeToEdgeInsets(toolbar) { bottom -> footer.updateBottomMarginForNavigationBar(0, bottom) }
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
        scroll.seslSetFadingEdgeEnabled(true)
        scroll.seslSetFadingEdgeColor(getColor(R.color.preboot_page))
        scroll.seslSetFadingEdgeWindowBottomAlignment(true)
        scroll.seslSetAllowTopFadingEdgeWithoutEdgeToEdge(true)
        footer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val navigation = (footer.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
            val space = footer.height + navigation + dp(24)
            scroll.setPadding(0, 0, 0, space)
            scroll.seslForceBottomFadingEdgeClamped(space)
        }
        findViewById<Button>(R.id.guest_modules_import).setOnClickListener {
            picker.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
        }
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("query", query)
        outState.putInt("filter", filter.ordinal)
        super.onSaveInstanceState(outState)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, 1, 1, R.string.module_check_all_updates)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(Menu.NONE, 2, 2, R.string.module_refresh)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(1)?.isEnabled = loaded && state.ready && !busy && state.modules.any { it.updateUrl.isNotBlank() && !it.removing }
        menu.findItem(2)?.isEnabled = !busy
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            1 -> { checkAllUpdates(); true }
            2 -> { refreshState(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::state.isInitialized || busy) return
        refreshState()
    }

    override fun onDestroy() {
        io.shutdownNow()
        updateIo.shutdownNow()
        super.onDestroy()
    }

    private fun refreshState() {
        busy = true
        render()
        GuestRuntimeStore.refresh(this, image) { next ->
            if (isDestroyed) return@refresh
            busy = false
            loaded = true
            state = if (next.error == null) next else state.copy(error = next.error)
            render()
            if (importFramework && state.ready) {
                importFramework = false
                picker.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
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

    private fun render() {
        if (!::state.isInitialized) return
        invalidateOptionsMenu()
        val cardColor = getColor(R.color.preboot_card)
        val list = findViewById<LinearLayout>(R.id.guest_modules_list)
        list.removeAllViews()
        findViewById<View>(R.id.guest_modules_search_wrap).visibility = if (state.modules.isNotEmpty()) View.VISIBLE else View.GONE

        when {
            !loaded -> empty(list, getString(R.string.guest_modules_reading), null)
            state.error != null -> empty(list, getString(R.string.guest_modules_read_failed), state.error)
            state.modules.isEmpty() -> empty(
                list,
                getString(R.string.guest_modules_none),
                if (state.ready) getString(R.string.guest_modules_import_hint) else getString(R.string.guest_modules_update_hint),
            )
            else -> {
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
                    empty(list, getString(R.string.module_no_matches), null)
                } else {
                    visible.forEach { module ->
                        val updateInfo = availableUpdates[module.id]
                        val statusText = when {
                            module.removing -> getString(R.string.guest_modules_uninstall_pending)
                            module.updateStaged -> getString(R.string.module_update_staged, module.stagedVersion.ifBlank { "-" })
                            module.pending -> getString(R.string.guest_modules_staged_status)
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
                            enabled = !busy && state.ready,
                            color = cardColor,
                            version = module.version.ifBlank { module.versionCode.takeIf { it > 0 }?.toString().orEmpty() },
                            author = module.author,
                            status = statusText,
                            toggleEnabled = !module.removing && (module.framework == null || module.id == state.selected),
                            options = moduleOptions(module, updateInfo),
                            disabledReason = localizedReason,
                            statusError = module.removing,
                            quickActions = quick,
                            onCardClick = { if (!busy && state.ready) showDetails(module, statusText, quick, localizedReason) },
                        ) { value ->
                            busy = true
                            render()
                            GuestRuntimeStore.setModule(this, image, module.id, value) { next ->
                                if (isDestroyed) return@setModule
                                busy = false
                                if (next.error != null) showError(next.error) else state = next
                                render()
                            }
                        }
                    }
                }
            }
        }
        findViewById<Button>(R.id.guest_modules_import).isEnabled = loaded && state.ready && !busy
    }

    private fun triggerUpdate(module: GuestRuntimeStore.Module, cached: ModuleUpdates.UpdateInfo?) {
        busy = true
        render()
        val onDone: (File?) -> Unit = { zip ->
            busy = false
            if (zip != null) importSingleZip(zip) else render()
        }
        if (cached != null) ModuleUpdates.confirmAndDownload(this, module.name, module.id, cached, onDone)
        else ModuleUpdates.check(this, module.name, module.id, module.versionCode, module.updateUrl, onDone)
    }

    private fun confirmRemoveOrRestore(module: GuestRuntimeStore.Module) {
        AlertDialog.Builder(this)
            .setTitle(if (module.removing) getString(R.string.module_cancel_uninstall_q) else getString(R.string.module_uninstall_q, module.name))
            .setMessage(getString(R.string.guest_modules_uninstall_msg))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                busy = true
                render()
                GuestRuntimeStore.changeModule(this, image, module.id, if (module.removing) "restore" else "remove") { next ->
                    busy = false
                    if (next.error != null) showError(next.error) else state = next
                    render()
                }
            }.show()
    }

    private fun buildQuickActions(module: GuestRuntimeStore.Module, cachedUpdate: ModuleUpdates.UpdateInfo?): List<ModuleCards.QuickAction> = buildList {
        if (module.updateUrl.isNotBlank() && !module.removing) {
            add(ModuleCards.QuickAction(getString(R.string.module_update_btn), primary = cachedUpdate != null) { triggerUpdate(module, cachedUpdate) })
        }
        if (module.id != state.selected) {
            add(
                ModuleCards.QuickAction(
                    label = if (module.removing) getString(R.string.module_restore_btn) else getString(R.string.module_remove_btn),
                    destructive = !module.removing,
                ) { confirmRemoveOrRestore(module) }
            )
        }
    }

    private fun showDetails(module: GuestRuntimeStore.Module, statusText: String?, actions: List<ModuleCards.QuickAction>, localizedReason: String) {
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
        val guestHint = buildList {
            if ("webui" in module.capabilities) add(getString(R.string.guest_modules_webui_hint))
            if ("action" in module.capabilities) add(getString(R.string.guest_modules_action_hint))
        }.joinToString("\n")
        val rows = listOf(
            "" to module.description,
            getString(R.string.module_detail_id) to module.id,
            getString(R.string.module_detail_version) to versionLine,
            getString(R.string.module_detail_author) to module.author,
            getString(R.string.module_detail_status) to stateLabel,
            getString(R.string.module_detail_capabilities) to caps,
            getString(R.string.module_detail_reason) to localizedReason,
            "" to guestHint,
        )
        ModuleCards.showDetailsDialog(this, module.name, rows, actions)
    }

    private fun moduleOptions(module: GuestRuntimeStore.Module, cachedUpdate: ModuleUpdates.UpdateInfo?): List<Pair<String, () -> Unit>> = buildList {
        if ("webui" in module.capabilities) add(getString(R.string.guest_modules_webui) to { showError(getString(R.string.guest_modules_webui_hint)) })
        if ("action" in module.capabilities) add(getString(R.string.guest_modules_action) to { showError(getString(R.string.guest_modules_action_hint)) })
        if (module.updateUrl.isNotBlank() && !module.removing) add(getString(R.string.module_check_updates) to { triggerUpdate(module, cachedUpdate) })
        add((if (module.removing) getString(R.string.module_cancel_uninstall) else getString(R.string.module_uninstall, module.name)) to {
            confirmRemoveOrRestore(module)
        })
    }

    private fun empty(list: LinearLayout, title: String, line: String?) {
        PrebootCards.row(PrebootCards.section(list, gap = false), title, line)
    }

    private fun showError(message: String) {
        AlertDialog.Builder(this).setTitle(getString(R.string.guest_modules_title)).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}
