package com.fahadali.oneos.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosReportDraft
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosLogsJob
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Local drafts and explicit sharing only: no log upload, account sign-in, or background issue monitoring. */
object OneiosReporting {
    private const val REPO = "akshaynexus/OneiOS"
    private const val ISSUE_PAGE = "https://github.com/$REPO/issues"
    private const val OFFERED = "offeredAppVersion"
    private const val ZIP = "offerPrivateZip"
    private const val WATCHED = "watchedIssues"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("oneios_reporting", Context.MODE_PRIVATE)

    fun offerAfterInstallOrUpgrade(a: EdgeToEdgeActivity) {
        val job = OneiosJob.state
        if (job.busy || job.status?.sessionOpen == true || job.status?.sessionReturning == true) return
        val p = prefs(a)
        if (p.getInt(OFFERED, -1) == BuildConfig.VERSION_CODE || a.isFinishing || a.isDestroyed) return
        p.edit().putInt(OFFERED, BuildConfig.VERSION_CODE).apply()
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_opt_title)
            .setMessage(R.string.oneios_reporting_opt_explain)
            .setPositiveButton(R.string.oneios_reporting_opt_enable) { _, _ -> p.edit().putBoolean(ZIP, true).apply() }
            .setNegativeButton(R.string.oneios_reporting_opt_skip, null)
            .show()
    }

    fun menu(a: EdgeToEdgeActivity) {
        val items = intArrayOf(
            R.string.oneios_reporting_write,
            R.string.oneios_reporting_track,
            R.string.oneios_reporting_settings,
        )
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_title)
            .setItems(items.map { a.getString(it) }.toTypedArray()) { _, which ->
                when (which) {
                    0 -> edit(a)
                    1 -> issues(a)
                    2 -> settings(a)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun settings(a: EdgeToEdgeActivity) {
        val p = prefs(a)
        var enabled = p.getBoolean(ZIP, false)
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_settings)
            .setMultiChoiceItems(arrayOf(a.getString(R.string.oneios_reporting_opt_enable)), booleanArrayOf(enabled)) { _, _, checked -> enabled = checked }
            .setPositiveButton(android.R.string.ok) { _, _ -> p.edit().putBoolean(ZIP, enabled).apply() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private data class Notes(val works: String = "", val broken: String = "", val changed: String = "")

    private fun edit(a: EdgeToEdgeActivity, notes: Notes = Notes()) {
        if (OneiosJob.state.status?.staged == true) OneiosConfJob.load(a)
        val content = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        fun field(label: Int, value: String): EditText {
            content.addView(TextView(a).apply { setText(label) })
            return EditText(a).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                filters = arrayOf(InputFilter.LengthFilter(2000))
                minLines = 2
                maxLines = 5
                contentDescription = a.getString(label)
                setText(value)
                content.addView(this)
            }
        }
        content.addView(TextView(a).apply { setText(R.string.oneios_reporting_write_explain) })
        val works = field(R.string.oneios_reporting_works, notes.works)
        val broken = field(R.string.oneios_reporting_broken, notes.broken)
        val changed = field(R.string.oneios_reporting_changed, notes.changed)
        AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_write)
            .setView(ScrollView(a).apply { addView(content) })
            .setPositiveButton(R.string.oneios_reporting_preview) { _, _ ->
                preview(a, Notes(works.text.toString(), broken.text.toString(), changed.text.toString()))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun preview(a: EdgeToEdgeActivity, notes: Notes) {
        val versions = OneiosLogsActivity.versions(a)
        val conf = OneiosConfJob.state.takeUnless { it.loading || it.problem != null }?.show
        val text = OneiosReportDraft.markdown(versions, OneiosReportDraft.settings(conf), notes.works, notes.broken, notes.changed)
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_preview)
            .setMessage(a.getString(R.string.oneios_reporting_preview_explain) + "\n\n" + text)
            .setPositiveButton(R.string.oneios_reporting_open_issue) { _, _ ->
                val clipboard = a.getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("OneiOS issue draft", text))
                Toast.makeText(a, R.string.oneios_reporting_copied, Toast.LENGTH_LONG).show()
                open(a, "$ISSUE_PAGE/new")
            }
            .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> edit(a, notes) }
        if (prefs(a).getBoolean(ZIP, false) && OneiosJob.state.status?.staged == true) {
            dialog.setNeutralButton(R.string.oneios_reporting_private_zip) { _, _ -> privateZip(a, notes, text) }
        }
        dialog.show()
    }

    private fun privateZip(a: EdgeToEdgeActivity, notes: Notes, text: String) {
        AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_private_zip)
            .setMessage(R.string.oneios_reporting_zip_warning)
            .setPositiveButton(R.string.oneios_reporting_prepare_zip) { _, _ ->
                OneiosLogsJob.shareBugReport(a, OneiosLogsActivity.header(a), OneiosLogsActivity.versions(a), text)
            }
            .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> preview(a, notes) }
            .show()
    }

    private fun issues(a: EdgeToEdgeActivity) {
        val watched = prefs(a).getString(WATCHED, "").orEmpty().split(",").mapNotNull(OneiosReportDraft::issueNumber)
        val options = listOf(a.getString(R.string.oneios_reporting_add_issue)) + watched.map { "#$it" }
        AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_track)
            .setItems(options.toTypedArray()) { _, which -> if (which == 0) addIssue(a) else issue(a, watched[which - 1]) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addIssue(a: EdgeToEdgeActivity) {
        val input = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(9))
            setHint(R.string.oneios_reporting_number)
        }
        val dialog = AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_add_issue).setView(input)
            .setMessage(R.string.oneios_reporting_number_explain)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = OneiosReportDraft.issueNumber(input.text.toString())
            if (n == null) input.error = a.getString(R.string.oneios_reporting_number)
            else {
                dialog.dismiss()
                issue(a, n)
            }
        }
    }

    private fun issue(a: EdgeToEdgeActivity, n: Int) {
        val p = prefs(a)
        val found = AlertDialog.Builder(a).setTitle("#$n")
            .setMessage(R.string.oneios_reporting_loading)
            .setPositiveButton(R.string.oneios_reporting_view_github) { _, _ -> open(a, "$ISSUE_PAGE/$n") }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.oneios_reporting_forget) { _, _ ->
                val numbers = p.getString(WATCHED, "").orEmpty().split(",").mapNotNull(OneiosReportDraft::issueNumber).filter { it != n }
                p.edit().putString(WATCHED, numbers.joinToString(",")).apply()
            }
            .show()
        Thread({
            val result = runCatching { fetchIssue(n) }
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed || !found.isShowing) return@runOnUiThread
                result.onSuccess { latest ->
                    val numbers = p.getString(WATCHED, "").orEmpty().split(",").mapNotNull(OneiosReportDraft::issueNumber)
                    p.edit().putString(WATCHED, OneiosReportDraft.rememberIssue(numbers, n).joinToString(",")).apply()
                    val status = when {
                        !latest.closed -> R.string.oneios_reporting_issue_open
                        latest.completed -> R.string.oneios_reporting_issue_completed
                        else -> R.string.oneios_reporting_issue_closed
                    }
                    found.setTitle("#$n • ${latest.title}")
                    found.setMessage(buildString {
                        append(a.getString(R.string.oneios_reporting_issue_state, a.getString(status), latest.updated, latest.comments))
                        if (latest.labels.isNotEmpty()) append("\n").append(a.getString(R.string.oneios_reporting_labels, latest.labels.joinToString(", ")))
                        latest.lastComment?.let { append("\n\n").append(a.getString(R.string.oneios_reporting_last_comment)).append("\n").append(it) }
                        append("\n\n").append(a.getString(R.string.oneios_reporting_github_details))
                    })
                }.onFailure { found.setMessage(a.getString(R.string.oneios_reporting_fetch_failed)) }
            }
        }, "oneos-oneios-issue-status").start()
    }

    private data class Issue(
        val title: String,
        val closed: Boolean,
        val completed: Boolean,
        val updated: String,
        val comments: Int,
        val labels: List<String>,
        val lastComment: String?,
    )

    private fun fetchIssue(n: Int): Issue {
        val data = JSONObject(publicIssueGet("issues/$n"))
        check(data.getInt("number") == n && !data.has("pull_request"))
        val state = data.getString("state").also { check(it == "open" || it == "closed") }
        val comments = data.optInt("comments").coerceAtLeast(0)
        val labels = data.optJSONArray("labels") ?: JSONArray()
        // The documented issue-comments list is chronological. A page size of one avoids loading all comments.
        // If the count changes between the two requests, status still works without the excerpt.
        val recent = if (comments in 1..10_000) runCatching {
            val list = JSONArray(publicIssueGet("issues/$n/comments?per_page=1&page=$comments"))
            list.optJSONObject(0)?.optString("body")?.trim()?.take(500)?.takeIf(String::isNotEmpty)
        }.getOrNull() else null
        return Issue(data.getString("title").take(240), state == "closed", data.optString("state_reason") == "completed",
            data.getString("updated_at").take(10), comments,
            (0 until labels.length().coerceAtMost(8)).mapNotNull { labels.optJSONObject(it)?.optString("name")?.take(80) },
            recent)
    }

    /** Manual unauthenticated lookups from one known HTTPS origin; never send private data. */
    private fun publicIssueGet(endpoint: String): String {
        val connection = URL("https://api.github.com/repos/$REPO/$endpoint").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 7000
            connection.readTimeout = 7000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "OneOS-OneiOS")
            check(connection.responseCode == HttpURLConnection.HTTP_OK)
            return connection.inputStream.bufferedReader().use { reader ->
                val body = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    val size = reader.read(buffer)
                    if (size < 0) break
                    check(body.length + size <= 256 * 1024)
                    body.append(buffer, 0, size)
                }
                body.toString()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(a: EdgeToEdgeActivity, url: String) {
        try {
            a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(a, R.string.fix_no_app, Toast.LENGTH_LONG).show()
        }
    }
}
