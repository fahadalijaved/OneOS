package com.fahadali.oneos.core.root

import android.content.pm.PackageManager

/**
 * The FairPlay kit onto a staged image set (OneiOS's docs/corefp.md): Apple ships its CoreFoundation
 * port ("CoreFP") inside Apple Music for Android as `lib/arm64-v8a/libCoreFP.so` and its siblings.
 * `oneios-tool image corefp-place` extracts the set from the installed package and patches it in as
 * `overlay/userland/corefp/...` of the image set, and root's `corefp-place` verb moves the files in
 * ([OneiosRoot.Verb.COREFP_PLACE]).
 *
 * What the kit is, honestly: the .so set is an ARM64 **Android** ELF importing only bionic libc —
 * iOS's dyld cannot load it — and it holds no FairPlay key code. It is the audit artifact of the
 * FairPlayIOKit selector map a staged boot prints; the channel itself is the kernel's FairPlayIOKit
 * bridge (series 0118, default on) and the `liboneios-fairplay.dylib` companion hosted 0124 injects
 * into `fairplayd.H2`, both in the runtime's boot addon. So this is safe to run: it adds a record
 * under the image's overlay and nothing a running iOS loads.
 */
object OneiosCorefp {
    /** The Apple Music package (Google Play's, and the Amazon Appstore build's). */
    val PACKAGES: List<String> = listOf("com.apple.android.music", "com.apple.android.music.india")

    /** What the installed package is: its base APK, or null when it is not installed. */
    data class Installed(val packageName: String, val versionName: String?, val base: String)

    /** The installed Apple Music package (a split install keeps `libCoreFP.so` in the **base** APK). */
    fun installed(pm: PackageManager): Installed? {
        for (name in PACKAGES) {
            val info = runCatching { pm.getPackageInfo(name, 0) }.getOrNull() ?: continue
            val base = info.applicationInfo?.sourceDir.orEmpty()
            if (base.isNotBlank()) return Installed(name, info.versionName, base)
        }
        return null
    }

    /**
     * Why the kit cannot be placed with [installed], or null when it can: the base APK must be a file
     * root may read (an adopted/`/mnt/expand` install, or a missing app, answers a reason).
     */
    fun problem(installed: Installed?): String? = when {
        installed == null -> "Apple Music is not installed on this phone: install it, open it once, then try again"
        !installed.base.endsWith(".apk") -> "the Apple Music package's base APK is not a plain file (${installed.base})"
        else -> null
    }

    /**
     * The relative paths the tool placed, from its own `@@COREFP file: PATH SHA256 BYTES` lines (all
     * under `overlay/userland/`), in the set. Empty for a `none` or an older tool.
     */
    fun placedFiles(output: String): List<String> = output.lineSequence()
        .filter { it.startsWith("@@COREFP file: ") }
        .map { line -> line.removePrefix("@@COREFP file: ").trim().substringBefore(' ') }
        .filter { it.startsWith("overlay/userland/") }
        .toList()

    /** What root said it did (`@@RESULT corefp ...`), or null. */
    fun result(reply: RootReply): String? = reply.results.lastOrNull { it.startsWith("corefp ") }
}
