package com.fahadali.oneos.core.model

/**
 * Plain bug-report text for sharing OneiOS session logs or pasting into a GitHub issue (the owner, 2026-11-28:
 * "sharing of logs needs to be better and simpler"). Carries only versions, phone model/build and the session summary:
 * no email address, no serial/IMEI, no personal data and nothing from Apple's files.
 */
object OneiosBugReport {
    data class Versions(
        val appName: String,
        val appCode: Int,
        val phoneModel: String,
        val phoneDevice: String,
        val androidRelease: String,
        val androidBuild: String,
        val runtimeVersion: String? = null,
        val imageVersion: String? = null,
        val imageBuild: String? = null,
        val imageKernel: String? = null,
        val runtimeKernel: String? = null,
        val engine: String? = null,
        val sessionAbi: String? = null,
        val androidSdk: Int? = null,
        val hostKernel: String? = null,
        val statusKnown: Boolean = true,
    ) {
        val runtimeLabel: String get() = runtimeVersion?.takeIf { it.isNotBlank() } ?: if (statusKnown) "not staged" else "unknown"

        val imageLabel: String get() {
            val build = imageBuild?.takeUnless { it.isBlank() || it == "unknown" }
            // Older manifests can use a package version. Only a known Apple build identifies a release.
            val known = listOf(OneiosImageChoice.IOS_27_2, OneiosImageChoice.IOS_27, OneiosImageChoice.IOS_16_5_A56)
                .firstOrNull { it.build == build }
            val version = known?.version ?: imageVersion?.takeUnless { it.isBlank() || it == "unknown" || it == build }
            return when {
                build != null -> "iOS ${version ?: "unknown"} ($build)"
                version != null -> "iOS $version"
                statusKnown && imageVersion == null && imageBuild == null -> "not staged"
                else -> "unknown"
            }
        }
    }

    // Exclude local build suffixes, which can include arbitrary text and identifiers.
    fun hostKernelRelease(raw: String?): String? =
        Regex("""^\d+\.\d+(?:\.\d+)?(?:-android\d+)?""").find(raw.orEmpty())?.value

    /** Short version lines for the zip's `summary.txt` and share-sheet body. */
    fun versionLines(v: Versions): List<String> = buildList {
        add("App: OneOS ${v.appName} (versionCode ${v.appCode})")
        add("Phone: ${v.phoneModel} (${v.phoneDevice}), Android ${v.androidRelease}, ${v.androidBuild}")
        v.androidSdk?.let { add("Android API: $it") }
        v.hostKernel?.let { add("Android kernel: $it") }
        add("Runtime: ${v.runtimeLabel}")
        v.engine?.let { add("Engine: $it") }
        v.sessionAbi?.let { add("Session ABI: $it") }
        add("Image: ${v.imageLabel}")
        if (v.imageKernel != null || v.runtimeKernel != null) {
            add("Kernel: image ${v.imageKernel ?: "unknown"}, runtime ${v.runtimeKernel ?: "none"}")
        }
    }

    /** Ready-to-paste Markdown summary for a GitHub issue (versions + last session summary). */
    fun issueMarkdown(v: Versions, summary: OneiosLogs.Summary?, logName: String? = null, iosLogIncluded: Boolean = false): String = buildString {
        appendLine("### Environment (current installation)")
        for (line in versionLines(v)) appendLine("- $line")
        appendLine()
        appendLine("### Last session summary")
        if (summary != null) {
            logName?.let { appendLine("- Log: `$it`") }
            for (line in OneiosLogs.summaryLines(summary)) appendLine("- $line")
        } else {
            appendLine("- No xnuhost session log was found on this phone.")
        }
        if (iosLogIncluded) appendLine("- iOS unified log (`ioslog-last-boot.txt`) is included in the zip.")
    }.trimEnd()
}
