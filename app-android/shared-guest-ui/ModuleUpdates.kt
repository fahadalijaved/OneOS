package com.fahadali.oneos.shared

import android.app.Activity
import android.net.Uri
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Fetches module-provided update metadata and ZIPs. Installation is always the existing verified importer. */
object ModuleUpdates {
    data class UpdateInfo(
        val version: String,
        val versionCode: Long,
        val zipUrl: String,
        val changelog: String,
        val sha256: String,
    )

    private val io = Executors.newCachedThreadPool()
    private const val LIMIT = 512L * 1024 * 1024

    private fun connection(url: String): HttpURLConnection {
        var next = url
        repeat(6) {
            val uri = URI(next)
            require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null) { "Module updates require an HTTPS URL" }
            val c = uri.toURL().openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "OneOS-GuestModules/1")
            if (c.responseCode in 300..399) {
                val location = c.getHeaderField("Location") ?: error("Invalid update redirect")
                next = uri.resolve(location).toString(); c.disconnect()
            } else { check(c.responseCode == 200) { "Update server returned HTTP ${c.responseCode}" }; return c }
        }
        error("Too many update redirects")
    }

    private fun download(url: String, target: File, limit: Long) {
        val c = connection(url)
        try {
            require(c.contentLengthLong <= limit) { "Download is too large" }
            c.inputStream.use { input -> target.outputStream().use { out ->
                val buffer = ByteArray(65536); var total = 0L
                while (true) { val n = input.read(buffer); if (n < 0) break; total += n; require(total <= limit) { "Download is too large" }; out.write(buffer, 0, n) }
            } }
        } finally { c.disconnect() }
    }

    fun copyDocument(activity: Activity, uri: Uri): File {
        val target = File.createTempFile("guest-module-", ".zip", activity.cacheDir)
        try {
            activity.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { activity.sharedText("module_zip_unreadable") }
                target.outputStream().use { out -> val b = ByteArray(65536); var total = 0L
                    while (true) { val n = input.read(b); if (n < 0) break; total += n; require(total <= LIMIT) { activity.sharedText("module_zip_too_big") }; out.write(b, 0, n) }
                }
            }
            return target
        } catch (t: Throwable) { target.delete(); throw t }
    }

    fun probe(url: String, installedCode: Long): UpdateInfo? {
        val metadata = File.createTempFile("module-update-", ".json")
        val json = try { download(url, metadata, 64 * 1024); JSONObject(metadata.readText(Charsets.UTF_8)) } finally { metadata.delete() }
        val code = runCatching { json.getLong("versionCode") }.getOrNull()
            ?: json.optString("versionCode").trim().toLongOrNull()
            ?: error("Missing update versionCode")
        if (code <= installedCode) return null
        val zipUrl = json.getString("zipUrl").trim()
        require(URI(zipUrl).let { it.scheme == "https" && !it.host.isNullOrBlank() }) { "Module updates require an HTTPS ZIP URL" }
        val changelog = json.optString("changelog").trim()
            .takeIf { runCatching { URI(it).let { u -> u.scheme == "https" && !u.host.isNullOrBlank() } }.getOrDefault(false) }
            .orEmpty()
        val sha = json.optString("sha256").trim().lowercase()
        require(sha.isEmpty() || sha.matches(Regex("[a-f0-9]{64}"))) { "Invalid update SHA-256" }
        val version = json.optString("version").ifBlank { code.toString() }
        return UpdateInfo(version, code, zipUrl, changelog, sha)
    }

    fun confirmAndDownload(activity: Activity, name: String, id: String, info: UpdateInfo, done: (File?) -> Unit) {
        fun finish(file: File? = null) { if (!activity.isDestroyed) done(file) else file?.delete() }
        fun failure(t: Throwable) {
            activity.runOnUiThread {
                if (!activity.isDestroyed) {
                    AlertDialog.Builder(activity).setTitle(activity.sharedText("module_update_title"))
                        .setMessage(t.message ?: activity.sharedText("module_update_failed"))
                        .setPositiveButton(android.R.string.ok, null).show()
                }
                finish()
            }
        }
        activity.runOnUiThread {
            if (activity.isDestroyed) { finish(); return@runOnUiThread }
            var accepted = false
            val host = runCatching { URI(info.zipUrl).host }.getOrNull().orEmpty()
            val builder = AlertDialog.Builder(activity).setTitle(activity.sharedText("module_update_q", name))
                .setMessage(activity.sharedText("module_update_msg", info.version, host))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(activity.sharedText("module_download_update")) { _, _ ->
                    accepted = true
                    io.execute {
                        val zip = File.createTempFile("guest-module-", ".zip", activity.cacheDir)
                        try {
                            download(info.zipUrl, zip, LIMIT)
                            if (info.sha256.isNotEmpty()) {
                                val md = MessageDigest.getInstance("SHA-256")
                                zip.inputStream().use { input ->
                                    val b = ByteArray(65536)
                                    while (true) { val n = input.read(b); if (n < 0) break; md.update(b, 0, n) }
                                }
                                check(md.digest().joinToString("") { "%02x".format(it) } == info.sha256) {
                                    activity.sharedText("module_update_sha_mismatch")
                                }
                            }
                            java.util.zip.ZipFile(zip).use { archive ->
                                val prop = archive.getEntry("module.prop") ?: error(activity.sharedText("module_update_no_prop"))
                                require(prop.size < 0 || prop.size in 1..16384) { activity.sharedText("module_update_bad_prop") }
                                val propBytes = archive.getInputStream(prop).use { input ->
                                    val out = java.io.ByteArrayOutputStream()
                                    val buf = ByteArray(4096)
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        require(out.size() + n <= 16384) { activity.sharedText("module_update_bad_prop") }
                                        out.write(buf, 0, n)
                                    }
                                    out.toByteArray()
                                }
                                require(propBytes.isNotEmpty()) { activity.sharedText("module_update_bad_prop") }
                                val p = java.util.Properties()
                                propBytes.inputStream().reader(Charsets.UTF_8).use(p::load)
                                check(p.getProperty("id")?.trim() == id) { activity.sharedText("module_update_other_module") }
                                check(p.getProperty("versionCode")?.trim()?.toLongOrNull() == info.versionCode) {
                                    activity.sharedText("module_update_version_mismatch")
                                }
                            }
                            activity.runOnUiThread { finish(zip) }
                        } catch (t: Throwable) { zip.delete(); failure(t) }
                    }
                }
                .setOnDismissListener { if (!accepted) finish() }
            if (info.changelog.isNotBlank()) {
                builder.setNeutralButton(activity.sharedText("module_changelog")) { _, _ ->
                    runCatching { activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(info.changelog))) }
                        .onFailure { android.widget.Toast.makeText(activity, activity.sharedText("module_no_browser"), android.widget.Toast.LENGTH_LONG).show() }
                    finish()
                }
            }
            builder.show()
        }
    }

    fun check(activity: Activity, name: String, id: String, installedCode: Long, url: String, done: (File?) -> Unit) {
        fun finish(file: File? = null) { if (!activity.isDestroyed) done(file) else file?.delete() }
        fun failure(t: Throwable) {
            activity.runOnUiThread {
                if (!activity.isDestroyed) {
                    AlertDialog.Builder(activity).setTitle(activity.sharedText("module_update_title"))
                        .setMessage(t.message ?: activity.sharedText("module_update_failed"))
                        .setPositiveButton(android.R.string.ok, null).show()
                }
                finish()
            }
        }
        io.execute {
            try {
                val info = probe(url, installedCode)
                if (info == null) {
                    activity.runOnUiThread {
                        if (!activity.isDestroyed) {
                            AlertDialog.Builder(activity).setTitle(name)
                                .setMessage(activity.sharedText("module_up_to_date"))
                                .setPositiveButton(android.R.string.ok, null).show()
                        }
                        finish()
                    }
                    return@execute
                }
                confirmAndDownload(activity, name, id, info, done)
            } catch (t: Throwable) { failure(t) }
        }
    }
}
