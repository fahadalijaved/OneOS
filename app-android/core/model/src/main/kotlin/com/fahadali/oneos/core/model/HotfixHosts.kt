package com.fahadali.oneos.core.model

/**
 * Where OneOS fixes are published (docs/hotfix-spec.md, "Hosting"): the GitHub release `hotfix` of OneOS-files, and
 * the Hugging Face and SourceForge mirrors' `hotfix/` folders beside their `files/`. Here in core:model (12-20,
 * docs/guest-live-spec.md 3.3) so the app on One UI (HotfixStore) and the guest app fetch from the same hosts; the
 * signature, not the host, is what makes a manifest safe.
 */
object HotfixHosts {
    /** The repository whose releases hold the set files and the fixes (SetDownloader's too). */
    const val FILES_REPO = "fahadalijaved/OneOS-files"

    const val GH_URL = "https://github.com/$FILES_REPO/releases/download/hotfix/"

    /** SourceForge's folder of the set files (the source "sf"). */
    const val SF_FILES = "https://downloads.sourceforge.net/project/oneos-mirror/files/"

    private val ZERO = "0".repeat(64)
    val HF_URL: String = DownloadSources.hfSetUrl(ZERO).removeSuffix("files/$ZERO") + "hotfix/"
    val SF_URL: String = SF_FILES.removeSuffix("files/") + "hotfix/"

    private val SHA = Regex("^[0-9a-f]{64}$")

    /** The envelope's file name for app [versionCode] and [channel] (stable or testing). */
    fun envelopeName(versionCode: Int, channel: String): String = "hotfix-$versionCode-$channel.json"

    /**
     * Every host's URL for the envelope [name], as (label, url), in the order asked. GitHub's carries a query it
     * ignores, so a cache on the way does not hand out an older manifest (as PatchChannels does).
     */
    fun hosts(name: String, now: Long = System.currentTimeMillis()): List<Pair<String, String>> = listOf(
        "GitHub" to "$GH_URL$name?check=$now",
        "Hugging Face" to "$HF_URL$name",
        "SourceForge" to "$SF_URL$name",
    )

    /**
     * A fix file's URL on one of the fix's [Hotfix.sources] (only the forms [Hotfixes.validSource] allows), or null for
     * anything else: `gh:<tag>` / `gh:fahadalijaved/<repo>:<tag>` (a release asset named by its sha), `hf`, `sf`.
     */
    fun fileUrl(source: String, sha256: String): String? {
        if (!SHA.matches(sha256) || !Hotfixes.validSource(source)) return null
        return when {
            source == DownloadSources.HF -> DownloadSources.hfSetUrl(sha256)
            source == DownloadSources.SF -> SF_FILES + sha256
            source.startsWith("gh:") -> {
                val parts = source.removePrefix("gh:").split(':')
                val repo = if (parts.size == 2) parts[0] else FILES_REPO
                "https://github.com/$repo/releases/download/${parts.last()}/$sha256"
            }
            else -> null
        }
    }
}
