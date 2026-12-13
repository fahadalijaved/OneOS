package com.fahadali.oneos.core.model

/**
 * The OneOS APK of a OneiOS release (OneiOS `oneos/interface.md` section 1, `docs/releases.md`): the asset
 * `OneOS-oneios-<versionName>-debug.apk` with `<that name>.sha256` beside it, signed with the OneiOS debug key, and the
 * release notes naming its versionName and versionCode (`versionName **0.5.120**, versionCode **249**`). The app's own
 * update comes from here (2026-11-28): upstream's update.json names APKs signed with another key, which never install
 * over a fork build ([AppUpdate]'s certificate check refuses them).
 */
data class OneiosAppRelease(
    val tag: String,
    val versionName: String,
    val versionCode: Int,
    val assetName: String,
    val url: String,
    val bytes: Long,
    val sha256Url: String,
    val releaseName: String? = null,
    val body: String? = null,
    val publishedAt: String? = null,
    val htmlUrl: String? = null,
) {
    /** The [AppUpdate] the updater downloads and checks, once the `.sha256` file was read. */
    fun update(sha256: String): AppUpdate = AppUpdate(
        versionCode = versionCode,
        versionName = versionName,
        apk = url,
        bytes = bytes,
        sha256 = sha256.lowercase(),
        notes = "OneiOS release $tag",
        tag = tag,
        releaseName = releaseName,
        changelog = body,
        publishedAt = publishedAt,
        releaseUrl = htmlUrl ?: "${OneiosReleases.PAGE_URL}/tag/$tag",
    )
}

object OneiosAppReleases {
    private const val DOWNLOAD_PREFIX = "https://github.com/${OneiosReleases.REPO}/releases/download/"
    private const val TAG_URL_PREFIX = "https://github.com/${OneiosReleases.REPO}/releases/tag/"
    val ASSET = Regex("^OneOS(?:-(?:oneios|full))?-([0-9]{1,3}(?:\\.[0-9]{1,4}){1,3})(?:-(?:debug|release))?\\.apk$")
    private val CODE = Regex("""versionCode\s*[:=]?\s*(?:\*\*|`)?([0-9]{1,9})(?:\*\*|`)?""", RegexOption.IGNORE_CASE)
    private val SEMVER = Regex("^v?([0-9]+(?:\\.[0-9]+)*)(?:-([0-9A-Za-z.-]+))?(?:\\+.*)?$")

    /** Metadata and changelog text of one published `akshaynexus/OneiOS` release (app or runtime). */
    data class ReleaseNotes(
        val tag: String,
        val title: String,
        val body: String,
        val publishedAt: String? = null,
        val htmlUrl: String = "$TAG_URL_PREFIX$tag",
        val appVersionName: String? = null,
        val appVersionCode: Int? = null,
    )

    /**
     * Compares two version strings (`0.5.166`, `v0.1.72`, `0.5.166-alpha`).
     * Numeric segments are compared numerically; a release without a prerelease suffix ranks newer than one with a
     * prerelease suffix of the same core version (e.g. `0.5.166` > `0.5.166-alpha`).
     */
    fun compareVersions(a: String, b: String): Int {
        val ma = SEMVER.matchEntire(a.trim())
        val mb = SEMVER.matchEntire(b.trim())
        if (ma == null || mb == null) return a.trim().compareTo(b.trim())
        val pa = ma.groupValues[1].split('.').map { it.toIntOrNull() ?: 0 }
        val pb = mb.groupValues[1].split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val da = pa.getOrElse(i) { 0 }
            val db = pb.getOrElse(i) { 0 }
            if (da != db) return da.compareTo(db)
        }
        val preA = ma.groupValues[2]
        val preB = mb.groupValues[2]
        return when {
            preA.isEmpty() && preB.isEmpty() -> 0
            preA.isEmpty() -> 1
            preB.isEmpty() -> -1
            else -> preA.compareTo(preB)
        }
    }

    /**
     * The OneOS APK in GitHub's release JSON [text], or null when the release has none (a runtime-only release), or
     * its notes name no versionCode (then nothing is offered: the code is what says newer). Only assets of OneiOS's
     * own releases are taken.
     */
    fun parse(text: String): OneiosAppRelease? = runCatching {
        val root = JsonRead.parse(text) as? Map<*, *> ?: return null
        parse(root)
    }.getOrNull()

    private fun safeHtmlUrl(root: Map<*, *>, tag: String): String {
        val raw = (root["html_url"] as? String)?.trim()
        return raw?.takeIf { it.startsWith(TAG_URL_PREFIX) && !it.contains("..") } ?: "$TAG_URL_PREFIX$tag"
    }

    private fun parse(root: Map<*, *>): OneiosAppRelease? {
        if (root["draft"] == true || root["prerelease"] == true) return null
        val tag = (root["tag_name"] as? String)?.takeIf { OneiosReleases.validTag(it) } ?: return null
        val assets = (root["assets"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
        fun url(a: Map<*, *>): String? {
            val expected = "$DOWNLOAD_PREFIX$tag/${a["name"]}"
            return (a["browser_download_url"] as? String)?.takeIf { it == expected }
        }
        val apks = assets.filter { a -> (a["name"] as? String)?.let(ASSET::matches) == true }
        val a = apks.singleOrNull()
            ?: apks.filter { (it["name"] as String).contains("-oneios-") }.singleOrNull()
            ?: return null
        val name = a["name"] as String
        val bytes = (a["size"] as? Long)?.takeIf { it in 1..AppUpdate.MAX_BYTES } ?: return null
        val assetUrl = url(a) ?: return null
        val sha = assets.singleOrNull { it["name"] == "$name.sha256" }?.let(::url) ?: return null
        val body = (root["body"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val codes = CODE.findAll(body.orEmpty()).mapNotNull { it.groupValues[1].toIntOrNull() }.distinct().toList()
        val code = codes.singleOrNull()?.takeIf { it > 0 } ?: return null
        val releaseName = (root["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val publishedAt = (root["published_at"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        return OneiosAppRelease(
            tag = tag,
            versionName = ASSET.matchEntire(name)!!.groupValues[1],
            versionCode = code,
            assetName = name,
            url = assetUrl,
            bytes = bytes,
            sha256Url = sha,
            releaseName = releaseName,
            body = body,
            publishedAt = publishedAt,
            htmlUrl = safeHtmlUrl(root, tag),
        )
    }

    private fun parseReleaseNotes(root: Map<*, *>, app: OneiosAppRelease?): ReleaseNotes? {
        if (root["draft"] == true || root["prerelease"] == true) return null
        val tag = (root["tag_name"] as? String)?.takeIf { OneiosReleases.validTag(it) } ?: return null
        val title = (root["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: tag
        val body = (root["body"] as? String)?.trim().orEmpty()
        val publishedAt = (root["published_at"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        return ReleaseNotes(
            tag = tag,
            title = title,
            body = body,
            publishedAt = publishedAt,
            htmlUrl = safeHtmlUrl(root, tag),
            appVersionName = app?.versionName,
            appVersionCode = app?.versionCode,
        )
    }

    const val RECENT_API = "https://api.github.com/repos/${OneiosReleases.REPO}/releases?per_page=20"

    data class Recent(
        val runtime: OneiosRelease?,
        val app: OneiosAppRelease?,
        val releases: List<ReleaseNotes> = emptyList(),
    )

    /** Runtime-only releases must not hide an app update; choose APK by Android versionCode, not runtime tag. */
    fun recent(text: String): Result<Recent> = runCatching {
        val items = JsonRead.parse(text) as? List<*> ?: error("the releases answer is not a JSON array")
        val stable = items.mapNotNull { it as? Map<*, *> }
            .filter { it["draft"] != true && it["prerelease"] != true }
        recentFromMaps(stable)
    }

    /** Fallback parser for `https://api.github.com/repos/akshaynexus/OneiOS/releases/latest` (single JSON object). */
    fun latestFallback(text: String): Result<Recent> = runCatching {
        val root = JsonRead.parse(text) as? Map<*, *> ?: error("the latest release answer is not a JSON object")
        val stable = if (root["draft"] != true && root["prerelease"] != true) listOf(root) else emptyList()
        recentFromMaps(stable)
    }

    private fun recentFromMaps(stable: List<Map<*, *>>): Recent {
        val parsedApps = stable.map { it to parse(it) }
        val bestApp = parsedApps.mapNotNull { it.second }.maxWithOrNull(
            compareBy<OneiosAppRelease> { it.versionCode }
                .thenComparator { x, y -> compareVersions(x.versionName, y.versionName) },
        )
        val notes = parsedApps.mapNotNull { (map, app) -> parseReleaseNotes(map, app) }
        return Recent(
            runtime = stable.firstNotNullOfOrNull { OneiosReleases.parse(it).getOrNull() },
            app = bestApp,
            releases = notes,
        )
    }

    /**
     * Picks the best changelog notes for the currently installed app build: exact `versionCode` match first,
     * then exact `versionName` match, then null (callers can fall back to the latest release notes when browsing).
     */
    fun notesForInstalled(releases: List<ReleaseNotes>, currentCode: Int, currentName: String?): ReleaseNotes? {
        releases.firstOrNull { it.appVersionCode == currentCode }?.let { return it }
        val cleanName = currentName?.substringBefore('-')?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanName != null) {
            releases.firstOrNull { it.appVersionName?.substringBefore('-') == cleanName }?.let { return it }
        }
        return null
    }
}

/**
 * What the app can update (the owner, 2026-11-28: "Updates should be checked automatically: the runtime, the kernel
 * and the app itself"): one line for the main screen and iOS 27's page, "Update available: runtime 0.1.42 · kernel
 * (built for it) · app 0.5.121", and one tap that runs all of them in order (the runtime, then the kernel built from
 * it, then the app, whose install restarts it).
 */
object OneiosUpdates {
    data class Available(
        /** The newer release's runtime version; null: the staged one is the newest (or none is staged). */
        val runtime: String? = null,
        /** The kernel build id due ([KERNEL_NEXT] when a newer runtime brings its own); null: kernel.kc is current. */
        val kernel: String? = null,
        /** The newer OneOS versionName; null: this one is the newest. */
        val app: String? = null,
    ) {
        val any: Boolean get() = runtime != null || kernel != null || app != null

        /** Whether the tap needs iOS 27's page (the runtime and the kernel run there); false: only the app. */
        val needsPage: Boolean get() = runtime != null || kernel != null

        /** "Update available: runtime 0.1.42 · kernel (rebuilt if the new runtime's differs) · app 0.5.121"; null when nothing is. */
        val line: String?
            get() = if (!any) null else "Update available: " + parts.joinToString(" · ")

        val parts: List<String>
            get() = listOfNotNull(
                runtime?.let { "runtime $it" },
                kernel?.let { if (it == KERNEL_NEXT) "kernel (rebuilt if the new runtime's differs)" else "kernel $it" },
                app?.let { "app $it" },
            )
    }

    const val KERNEL_NEXT = "next"

    /**
     * [stagedRuntime]: the staged runtime's version (null: none staged, so no runtime update: the first one is the
     * user's choice); [latestRuntime]: the newest release's; [kernelDue]: the runtime's kernel build id when the image's
     * kernel.kc is not it (null: current, or not known); [appCode]: this OneOS's versionCode; [app]: the newest
     * release's OneOS APK.
     */
    fun of(stagedRuntime: String?, latestRuntime: String?, kernelDue: String?, appCode: Int, app: AppUpdate?): Available {
        val runtime = latestRuntime?.takeIf {
            stagedRuntime != null && it != stagedRuntime && OneiosManifests.versionAtLeast(it, stagedRuntime)
        }
        // A newer runtime may bring another kernel: Update the kernel runs after it when its kernel.kc differs.
        val kernel = if (runtime != null) KERNEL_NEXT else kernelDue
        return Available(runtime, kernel, app?.takeIf { it.versionCode > appCode }?.versionName)
    }

    /** How often the app looks for a newer release by itself: at most once an hour (no loop: at app start and a screen's resume). */
    const val CHECK_EVERY_MS = 60L * 60 * 1000

    /** After a look that got no answer (offline, GitHub refused), the next one in 10 minutes. */
    const val RETRY_MS = 10L * 60 * 1000

    /** Whether a look is due now: [lastOkAt] the last answered look, [nextTryAt] the retry time after one with no answer. */
    fun checkDue(now: Long, lastOkAt: Long, nextTryAt: Long, force: Boolean = false): Boolean =
        force || (now >= nextTryAt && now - lastOkAt >= CHECK_EVERY_MS)
}
