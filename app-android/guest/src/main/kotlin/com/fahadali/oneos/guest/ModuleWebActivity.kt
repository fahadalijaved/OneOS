package com.fahadali.oneos.guest

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.MimeTypeMap
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import dev.oneuiproject.oneui.R as OuiIcons
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors

/** Local module assets only; the root bridge always uses this guest's authenticated broker. */
class ModuleWebActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var bar: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var module: String
    private val io = Executors.newCachedThreadPool()
    private val jobs = java.util.concurrent.ConcurrentHashMap.newKeySet<Process>()
    private lateinit var origin: String
    private val callback = Regex("[A-Za-z_$][A-Za-z0-9_$]*")
    private var info = "{}"
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = fileCallback
        fileCallback = null
        cb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data))
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        module = intent.getStringExtra("module").orEmpty()
        if (!module.matches(Regex("[A-Za-z][A-Za-z0-9._-]{1,63}"))) { finish(); return }
        origin = java.security.MessageDigest.getInstance("SHA-256").digest(module.toByteArray()).take(12).joinToString("") { "%02x".format(it) } + ".oneos-module.local"

        fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
        fun resolveAttrColor(attr: Int, fallback: Int): Int {
            val tv = TypedValue()
            if (!theme.resolveAttribute(attr, tv, true)) return fallback
            return when {
                tv.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT -> tv.data
                tv.resourceId != 0 -> runCatching { getColor(tv.resourceId) }.getOrDefault(fallback)
                else -> fallback
            }
        }
        val textPrimary = resolveAttrColor(android.R.attr.textColorPrimary, getColor(android.R.color.black))
        val selectableBg = TypedValue().apply {
            theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, this, true)
        }.resourceId

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(getColor(R.color.preboot_page))
        }
        setContentView(content)

        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(getColor(R.color.preboot_card))
            setPadding(dp(4), dp(6), dp(4), dp(6))
            elevation = dp(2).toFloat()
        }
        val backBtn = ImageButton(this).apply {
            setImageResource(OuiIcons.drawable.ic_oui_back)
            setColorFilter(textPrimary)
            setBackgroundResource(selectableBg)
            contentDescription = getString(R.string.gm_webui_back)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { finish() }
        }
        bar.addView(backBtn, LinearLayout.LayoutParams(dp(48), dp(48)))

        val titleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
        }
        titleView = TextView(this).apply {
            text = getString(R.string.gm_webui_title)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        subtitleView = TextView(this).apply {
            text = module
            textSize = 12f
            setTextColor(getColor(R.color.preboot_secondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleWrap.addView(titleView, LinearLayout.LayoutParams(-1, -2))
        titleWrap.addView(subtitleView, LinearLayout.LayoutParams(-1, -2))
        bar.addView(titleWrap, LinearLayout.LayoutParams(0, -2, 1f))

        val reloadBtn = ImageButton(this).apply {
            setImageResource(OuiIcons.drawable.ic_oui_refresh)
            setColorFilter(textPrimary)
            setBackgroundResource(selectableBg)
            contentDescription = getString(R.string.gm_webui_reload)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { if (::web.isInitialized) web.reload() }
        }
        bar.addView(reloadBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(bar, LinearLayout.LayoutParams(-1, -2))

        val divider = View(this).apply { setBackgroundColor(0x1F808080) }
        content.addView(divider, LinearLayout.LayoutParams(-1, 1))

        web = WebView(this)
        content.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
        }
        web.addJavascriptInterface(Bridge(), "ksu")
        web.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                if (isDestroyed || isFinishing) { result.cancel(); return true }
                var settled = false
                AlertDialog.Builder(this@ModuleWebActivity)
                    .setTitle(titleView.text)
                    .setMessage(message.orEmpty())
                    .setPositiveButton(android.R.string.ok) { _, _ -> if (!settled) { settled = true; result.confirm() } }
                    .setOnDismissListener { if (!settled) { settled = true; result.cancel() } }
                    .show()
                return true
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                if (isDestroyed || isFinishing) { result.cancel(); return true }
                var settled = false
                AlertDialog.Builder(this@ModuleWebActivity)
                    .setTitle(titleView.text)
                    .setMessage(message.orEmpty())
                    .setPositiveButton(android.R.string.ok) { _, _ -> if (!settled) { settled = true; result.confirm() } }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> if (!settled) { settled = true; result.cancel() } }
                    .setOnDismissListener { if (!settled) { settled = true; result.cancel() } }
                    .show()
                return true
            }

            override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean {
                if (isDestroyed || isFinishing) { result.cancel(); return true }
                var settled = false
                val wrap = FrameLayout(this@ModuleWebActivity).apply { setPadding(dp(24), dp(8), dp(24), 0) }
                val input = EditText(this@ModuleWebActivity).apply { setText(defaultValue.orEmpty()) }
                wrap.addView(input)
                AlertDialog.Builder(this@ModuleWebActivity)
                    .setTitle(titleView.text)
                    .setMessage(message.orEmpty())
                    .setView(wrap)
                    .setPositiveButton(android.R.string.ok) { _, _ -> if (!settled) { settled = true; result.confirm(input.text.toString()) } }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> if (!settled) { settled = true; result.cancel() } }
                    .setOnDismissListener { if (!settled) { settled = true; result.cancel() } }
                    .show()
                return true
            }

            override fun onShowFileChooser(
                view: WebView?,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams,
            ): Boolean {
                if (isDestroyed || isFinishing) { callback.onReceiveValue(null); return true }
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return runCatching {
                    fileChooser.launch(params.createIntent())
                    true
                }.getOrElse {
                    fileCallback = null
                    callback.onReceiveValue(null)
                    false
                }
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !local(request.url)
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                if (!local(request.url)) return failure()
                val rawPath = request.url.path.orEmpty().removePrefix("/")
                val path = when {
                    rawPath.isEmpty() -> "index.html"
                    rawPath.endsWith("/") -> "${rawPath}index.html"
                    else -> rawPath
                }
                return runCatching {
                    require(path.split('/').none { it == ".." || it == "." || it.isEmpty() })
                    val script = "/system/bin/sh /data/oneos_runtime.sh control asset ${GuestRuntime.quote(module)} ${GuestRuntime.quote(path)}"
                    val p = process(script)
                    val bytes = try {
                        val data = p.inputStream.use { input ->
                            val out = java.io.ByteArrayOutputStream()
                            val b = ByteArray(65536)
                            while (true) {
                                val n = input.read(b)
                                if (n < 0) break
                                require(out.size() + n <= 16 * 1024 * 1024)
                                out.write(b, 0, n)
                            }
                            out.toByteArray()
                        }
                        check(p.waitFor() == 0)
                        data
                    } finally {
                        jobs.remove(p)
                        p.destroy()
                    }
                    val ext = path.substringAfterLast('.', "").lowercase()
                    val mime = when (ext) {
                        "html", "htm" -> "text/html"
                        "js", "mjs", "cjs" -> "application/javascript"
                        "css" -> "text/css"
                        "json", "map" -> "application/json"
                        "svg" -> "image/svg+xml"
                        "png" -> "image/png"
                        "jpg", "jpeg" -> "image/jpeg"
                        "gif" -> "image/gif"
                        "webp" -> "image/webp"
                        "ico" -> "image/x-icon"
                        "woff" -> "font/woff"
                        "woff2" -> "font/woff2"
                        "ttf" -> "font/ttf"
                        "otf" -> "font/otf"
                        "wasm" -> "application/wasm"
                        "txt", "log", "prop" -> "text/plain"
                        "xml" -> "application/xml"
                        "mp3" -> "audio/mpeg"
                        "ogg" -> "audio/ogg"
                        "wav" -> "audio/wav"
                        "mp4" -> "video/mp4"
                        "webm" -> "video/webm"
                        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                    }
                    val encoding = if (mime.startsWith("text/") || mime in setOf(
                            "application/javascript", "application/json", "image/svg+xml", "application/xml"
                        )) "UTF-8" else null
                    val headers = mapOf(
                        "Access-Control-Allow-Origin" to "https://$origin",
                        "X-Content-Type-Options" to "nosniff",
                        "Content-Security-Policy" to "default-src 'self' data: blob:; script-src 'self' 'unsafe-inline' 'unsafe-eval' 'wasm-unsafe-eval' blob:; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data: blob:; frame-src 'none'; object-src 'none'",
                    )
                    WebResourceResponse(mime, encoding, 200, "OK", headers, ByteArrayInputStream(bytes))
                }.getOrElse {
                    if (path == "favicon.ico") notFound() else failure()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::web.isInitialized && web.canGoBack()) web.goBack() else finish()
            }
        })
        GuestRuntime.work({
            val state = GuestRuntime.read(applicationContext)
            val m = state.modules.first { it.id == module && it.installed && !it.removing }
            check(state.root && "webui" in m.capabilities)
            info = JSONObject().put("id", m.id).put("name", m.name).put("version", m.version).put("versionCode", m.versionCode)
                .put("author", m.author).put("description", m.description).put("moduleDir", "/data/adb/modules/$module").toString()
            state
        }) { state ->
            if (isDestroyed) return@work
            if (state.error != null) {
                AlertDialog.Builder(this).setTitle(getString(R.string.gm_webui_title)).setMessage(state.error)
                    .setPositiveButton(android.R.string.ok) { _, _ -> finish() }.show()
            } else {
                val m = state.modules.firstOrNull { it.id == module }
                if (m != null) {
                    titleView.text = m.name
                    subtitleView.text = m.version.ifBlank { getString(R.string.gm_webui_title) }
                }
                web.loadUrl("https://$origin/index.html")
            }
        }
    }

    private fun local(uri: android.net.Uri) = uri.scheme == "https" && uri.host == origin && uri.port in listOf(-1, 443)
    private fun failure() = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream("Module resource unavailable".toByteArray()))
    private fun notFound() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun process(script: String): Process {
        check(java.io.File("/data/adb/oneos/run/su.sock").exists()) { "Guest runtime unavailable" }
        return ProcessBuilder("/system/xbin/su", "-c", script).start().also { jobs.add(it) }
    }

    private fun script(cmd: String, options: String?): String {
        val opts = if (options.isNullOrBlank() || options == "null" || options == "undefined") JSONObject() else JSONObject(options)
        val cwd = opts.optString("cwd").ifBlank { "/data/adb/modules/$module" }
        val env = opts.optJSONObject("env")
        val modDir = GuestRuntime.quote("/data/adb/modules/$module")
        val exports = StringBuilder("export ASH_STANDALONE=1 MODPATH=$modDir MODDIR=$modDir NVBASE=/data/adb KSU=true KSU_VER=v1.0.0-oneos KSU_VER_CODE=99999 KSU_KERNEL_VER_CODE=99999 PATH=/system/bin:/system/xbin:/data/adb/ksu/bin; ")
        env?.keys()?.forEach { key ->
            require(key.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")))
            exports.append("export $key=${GuestRuntime.quote(env.getString(key))}; ")
        }
        return "cd ${GuestRuntime.quote(cwd)} || exit 1; $exports /data/oneos_bin/busybox timeout 120 /data/oneos_bin/busybox sh -c ${GuestRuntime.quote(cmd)}"
    }

    private fun js(code: String) { web.post { if (!isDestroyed) web.evaluateJavascript(code, null) } }

    inner class Bridge {
        @JavascriptInterface fun exec(cmd: String): String {
            val p = process(script(cmd, null))
            val err = io.submit<String> { GuestRuntime.boundedOutput(p.errorStream) }
            val output = GuestRuntime.boundedOutput(p.inputStream)
            p.waitFor()
            err.get()
            jobs.remove(p)
            return output
        }

        @JavascriptInterface fun exec(cmd: String, cb: String) = exec(cmd, null, cb)

        @JavascriptInterface fun exec(cmd: String, options: String?, cb: String) {
            require(callback.matches(cb))
            io.execute {
                runCatching {
                    val p = process(script(cmd, options))
                    val err = io.submit<String> { GuestRuntime.boundedOutput(p.errorStream) }
                    val out = GuestRuntime.boundedOutput(p.inputStream)
                    val status = p.waitFor()
                    val stderr = err.get()
                    jobs.remove(p)
                    js("window[${JSONObject.quote(cb)}]($status,${JSONObject.quote(out)},${JSONObject.quote(stderr)})")
                }.onFailure { js("window[${JSONObject.quote(cb)}](1,'',${JSONObject.quote(it.message ?: "Command failed")})") }
            }
        }

        @JavascriptInterface fun spawn(command: String, cb: String) = spawn(command, "[]", null, cb)

        @JavascriptInterface fun spawn(command: String, args: String?, cb: String) = spawn(command, args, null, cb)

        @JavascriptInterface fun spawn(command: String, args: String?, options: String?, cb: String) {
            require(callback.matches(cb))
            io.execute {
                runCatching {
                    val a = if (args.isNullOrBlank() || args == "null" || args == "undefined") JSONArray() else JSONArray(args)
                    val cmd = GuestRuntime.quote(command) + (0 until a.length()).joinToString("") { " " + GuestRuntime.quote(a.getString(it)) }
                    val p = process(script(cmd, options))
                    fun stream(name: String, input: java.io.InputStream) {
                        input.reader().use { reader ->
                            val buffer = CharArray(4096)
                            var sent = 0
                            while (true) {
                                val n = reader.read(buffer)
                                if (n < 0) break
                                if (sent < 1048576) {
                                    val data = String(buffer, 0, minOf(n, 1048576 - sent))
                                    sent += data.length
                                    js("window[${JSONObject.quote(cb)}].$name.emit('data',${JSONObject.quote(data)})")
                                }
                            }
                        }
                    }
                    val err = io.submit { stream("stderr", p.errorStream) }
                    stream("stdout", p.inputStream)
                    val code = p.waitFor()
                    err.get()
                    jobs.remove(p)
                    js("window[${JSONObject.quote(cb)}].emit('exit',$code)")
                }.onFailure { js("window[${JSONObject.quote(cb)}].emit('error',new Error(${JSONObject.quote(it.message ?: "Command failed")}))") }
            }
        }

        @JavascriptInterface fun listPackages(): String = listPackages("all")

        @JavascriptInterface fun listPackages(type: String): String {
            val apps = packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
            val wanted = when (type.lowercase()) {
                "user" -> apps.filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                "system" -> apps.filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0 }
                else -> apps
            }
            val arr = JSONArray()
            wanted.map { it.packageName }.distinct().sorted().forEach { arr.put(it) }
            return arr.toString()
        }

        @JavascriptInterface fun getPackagesInfo(packageNames: String): String {
            val names = runCatching { JSONArray(packageNames) }.getOrNull()?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } }
            } ?: listOf(packageNames).filter { it.isNotBlank() }
            val arr = JSONArray()
            val pm = packageManager
            for (pkg in names) {
                val item = runCatching {
                    val pi = pm.getPackageInfo(pkg, 0)
                    val ai = pi.applicationInfo
                    val isSys = ai != null && (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val label = ai?.let { pm.getApplicationLabel(it).toString() } ?: pkg
                    JSONObject()
                        .put("packageName", pkg)
                        .put("versionName", pi.versionName ?: "")
                        .put("versionCode", pi.longVersionCode)
                        .put("appLabel", label)
                        .put("isSystem", isSys)
                        .put("uid", ai?.uid ?: -1)
                }.getOrElse {
                    JSONObject().put("packageName", pkg).put("error", "Package not found")
                }
                arr.put(item)
            }
            return arr.toString()
        }

        @JavascriptInterface fun moduleInfo() = info
        @JavascriptInterface fun toast(message: String) { runOnUiThread { Toast.makeText(this@ModuleWebActivity, message, Toast.LENGTH_SHORT).show() } }
        @JavascriptInterface fun fullScreen(enabled: Boolean) {
            runOnUiThread {
                bar.visibility = if (enabled) View.GONE else View.VISIBLE
                if (enabled) window.insetsController?.hide(WindowInsets.Type.systemBars()) else window.insetsController?.show(WindowInsets.Type.systemBars())
            }
        }
        @JavascriptInterface fun enableEdgeToEdge(enabled: Boolean) { runOnUiThread { WindowCompat.setDecorFitsSystemWindows(window, !enabled) } }
        @JavascriptInterface fun exit() { runOnUiThread { finish() } }
    }

    override fun onDestroy() {
        jobs.forEach { it.destroyForcibly() }
        io.shutdownNow()
        if (::web.isInitialized) {
            web.removeJavascriptInterface("ksu")
            web.destroy()
        }
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        super.onDestroy()
    }
}
