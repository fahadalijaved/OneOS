package com.fahadali.oneos.core.model

/**
 * Parses and formats GitHub Release markdown (`body`) for the in-app Update Available and What's New
 * changelog viewers, and holds pure update-banner / snooze / What's New eligibility rules.
 */
object OneiosChangelog {
    enum class BlockKind { HEADING, BULLET, PARAGRAPH }

    data class Block(
        val kind: BlockKind,
        val text: String,
        /** Heading level (1..3) for [BlockKind.HEADING], indentation level (0..2) for [BlockKind.BULLET]. */
        val level: Int = 0,
    )

    private val HTML_COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val IMAGE_MD = Regex("!\\[[^\\]]*]\\([^)]*\\)")
    private val LINK_MD = Regex("\\[([^\\]]+)]\\(([^)]+)\\)")
    private val HEADING = Regex("^(#{1,6})\\s+(.+)$")
    private val BULLET = Regex("^(\\s*)[-*+]\\s+(.+)$")
    private val NUMBERED = Regex("^(\\s*)[0-9]+\\.\\s+(.+)$")
    private val HR = Regex("^[-*_]{3,}$")
    private val BOLD_STAR = Regex("\\*\\*([^*]+)\\*\\*")
    private val BOLD_UNDER = Regex("__([^_]+)__")
    private val CODE_INLINE = Regex("`([^`]+)`")
    private val MULTI_SPACE = Regex("[ \\t]{2,}")
    private val ISO_DATE = Regex("^([0-9]{4}-[0-9]{2}-[0-9]{2})")

    /** Parses GitHub release markdown into structured headings, bullets, and paragraphs. */
    fun parse(markdown: String?): List<Block> {
        if (markdown.isNullOrBlank()) return emptyList()
        val cleaned = HTML_COMMENT.replace(markdown, "").replace("\r\n", "\n").replace('\r', '\n')
        val out = mutableListOf<Block>()
        val para = StringBuilder()
        var inCodeFence = false

        fun flushParagraph() {
            val text = para.toString().trim()
            if (text.isNotEmpty()) out += Block(BlockKind.PARAGRAPH, text)
            para.setLength(0)
        }

        for (rawLine in cleaned.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("```")) {
                flushParagraph()
                inCodeFence = !inCodeFence
                continue
            }
            if (inCodeFence) {
                if (trimmed.isNotEmpty()) out += Block(BlockKind.PARAGRAPH, trimmed)
                continue
            }
            if (trimmed.isEmpty() || HR.matches(trimmed)) {
                flushParagraph()
                continue
            }
            val heading = HEADING.matchEntire(trimmed)
            if (heading != null) {
                flushParagraph()
                val text = cleanInline(heading.groupValues[2])
                if (text.isNotEmpty()) {
                    out += Block(BlockKind.HEADING, text, level = heading.groupValues[1].length.coerceIn(1, 3))
                }
                continue
            }
            val bullet = BULLET.matchEntire(rawLine) ?: NUMBERED.matchEntire(rawLine)
            if (bullet != null) {
                flushParagraph()
                val indent = (bullet.groupValues[1].length / 2).coerceIn(0, 2)
                val text = cleanInline(bullet.groupValues[2])
                if (text.isNotEmpty()) {
                    out += Block(BlockKind.BULLET, text, level = indent)
                }
                continue
            }
            val line = cleanInline(trimmed.removePrefix(">").trim())
            if (line.isNotEmpty()) {
                if (para.isNotEmpty()) para.append(' ')
                para.append(line)
            }
        }
        flushParagraph()
        return out
    }

    /** Formats markdown into clean readable plain text with section headers and bullet points. */
    fun formatPlain(markdown: String?): String {
        val blocks = parse(markdown)
        if (blocks.isEmpty()) return ""
        val sb = StringBuilder()
        for ((index, block) in blocks.withIndex()) {
            if (index > 0) {
                if (block.kind == BlockKind.HEADING || blocks[index - 1].kind == BlockKind.PARAGRAPH) {
                    sb.append("\n\n")
                } else {
                    sb.append('\n')
                }
            }
            when (block.kind) {
                BlockKind.HEADING -> sb.append(block.text)
                BlockKind.BULLET -> {
                    repeat(block.level) { sb.append("  ") }
                    sb.append("• ").append(block.text)
                }
                BlockKind.PARAGRAPH -> sb.append(block.text)
            }
        }
        return sb.toString()
    }

    /** Extracts a single concise highlight line for an update banner/card, or null if none. */
    fun firstHighlight(markdown: String?, maxChars: Int = 120): String? {
        val blocks = parse(markdown)
        val candidate = blocks.firstOrNull { it.kind == BlockKind.BULLET }?.text
            ?: blocks.firstOrNull { it.kind == BlockKind.PARAGRAPH }?.text
            ?: return null
        return if (candidate.length <= maxChars) candidate
        else candidate.take((maxChars - 1).coerceAtLeast(1)).trimEnd() + "\u2026"
    }

    /** Extracts a clean `YYYY-MM-DD` release date from a GitHub ISO-8601 `published_at` string. */
    fun formatDate(publishedAt: String?): String? =
        publishedAt?.trim()?.let { ISO_DATE.find(it)?.groupValues?.get(1) }

    internal fun cleanInline(raw: String): String {
        var s = IMAGE_MD.replace(raw, "")
        s = LINK_MD.replace(s) { m -> m.groupValues[1].trim() }
        s = BOLD_STAR.replace(s) { m -> m.groupValues[1] }
        s = BOLD_UNDER.replace(s) { m -> m.groupValues[1] }
        s = CODE_INLINE.replace(s) { m -> m.groupValues[1] }
        s = MULTI_SPACE.replace(s, " ")
        return s.trim()
    }
}

/** Pure policy rules for update snoozing ("Later") and post-upgrade "What's New" display. */
object AppUpdatePolicy {
    fun snoozeKey(update: AppUpdate): String = update.releaseKey

    fun isSnoozed(update: AppUpdate?, snoozedKey: String?): Boolean {
        if (update == null || snoozedKey.isNullOrBlank()) return false
        return snoozedKey == snoozeKey(update)
    }

    /**
     * Whether the home/systems screen should show the app-update banner: shown when a newer update is
     * available and not snoozed for that release tag (or always shown while actively downloading/confirming/failed).
     */
    fun shouldShowBanner(
        update: AppUpdate?,
        currentCode: Int,
        snoozedKey: String?,
        activeTransferOrError: Boolean,
    ): Boolean {
        if (update == null || !update.newerThan(currentCode)) return false
        return activeTransferOrError || !isSnoozed(update, snoozedKey)
    }

    /**
     * Whether to show "What's New" automatically once after an app upgrade:
     * - Only when upgrading from an earlier recorded version (`lastSeenCode in 1 until currentCode`),
     *   never on a brand-new install (`lastSeenCode <= 0`).
     * - Only when changelog text is available, no newer update dialog is pending, and nothing is busy.
     */
    fun shouldShowWhatsNewAfterUpgrade(
        currentCode: Int,
        lastSeenCode: Int,
        changelogBody: String?,
        hasAvailableUpdate: Boolean,
        busy: Boolean,
    ): Boolean = lastSeenCode in 1 until currentCode &&
        !changelogBody.isNullOrBlank() &&
        !hasAvailableUpdate &&
        !busy

    /**
     * Snapshot of active background jobs when the user asks to install a OneOS APK update.
     *
     * Read-only status/stage/log checks (`StageCheck`, `LogJob`, `OneiosJob` in `CHECKING`,
     * `OneiosToolJob` read flows, `OldStagesJob` listing) run automatically on resume and must NOT
     * block self-updating the APK (issue #436). Only mutating jobs that stage, write, delete,
     * resize, or switch systems block [AppUpdater.install].
     */
    data class ActiveJobs(
        val oneiosMutating: Boolean = false,
        val oneiosToolWork: Boolean = false,
        val prepareBusy: Boolean = false,
        val launchBusy: Boolean = false,
        val oldStagesMutating: Boolean = false,
        val removeBusy: Boolean = false,
        val confWriting: Boolean = false,
        val storageSaving: Boolean = false,
        // Read-only activities tracked explicitly so callers never accidentally treat them as blockers.
        val oneiosChecking: Boolean = false,
        val oneiosToolRead: Boolean = false,
        val stageCheckBusy: Boolean = false,
        val logJobBusy: Boolean = false,
        val oldStagesListing: Boolean = false,
    )

    fun isBlockedByOtherJobs(jobs: ActiveJobs): Boolean =
        jobs.oneiosMutating ||
            jobs.oneiosToolWork ||
            jobs.prepareBusy ||
            jobs.launchBusy ||
            jobs.oldStagesMutating ||
            jobs.removeBusy ||
            jobs.confWriting ||
            jobs.storageSaving
}
