package com.fahadali.oneos.core.model

import com.fahadali.oneos.core.model.OneiosConf.Kind
import com.fahadali.oneos.core.model.OneiosConf.Where

/**
 * Findings from the staged tool for one exact text. Even the 0.1.88 tool supplies line numbers and
 * rules for config-only keys. Never parse a quoted value out of a refusal or replay it into a fix.
 */
class OneiosConfLint(
    private val source: String,
    catalog: OneiosConf.Catalog?,
    errors: List<OneiosConf.LineError>,
    warnings: List<OneiosConf.LineError>,
) {
    enum class Reason {
        MISSING, INVALID, UNKNOWN, FORMAT, BOOT_KEY, BOOT_WORD,
        DUPLICATE, DUPLICATE_WORD, SHADOWED, CONF_WORD, WARNING,
    }

    /** Only catalog metadata and offsets leave the model. Messages can contain serials and other private values. */
    class Issue internal constructor(
        val line: Int?,
        val start: Int,
        val end: Int,
        val rule: OneiosConf.Switch?,
        val reason: Reason,
        val choices: List<String> = emptyList(),
    )

    val errors: List<Issue>
    val warnings: List<Issue>

    init {
        // One pass over the draft, even for many errors. xnuhost counts LF, not visual lines or bare CRs.
        val starts = mutableListOf<Int>()
        if (source.isNotEmpty()) starts.add(0)
        source.forEachIndexed { index, c -> if (c == '\n' && index + 1 < source.length) starts.add(index + 1) }
        val rules = catalog?.rules.orEmpty()
        fun issue(note: OneiosConf.LineError, warning: Boolean): Issue {
            val line = note.line?.takeIf { it in 1..starts.size }
                ?: return Issue(null, 0, 0, null, if (warning) Reason.WARNING else Reason.FORMAT)
            var start = starts[line - 1]
            var end = starts.getOrNull(line)?.minus(1) ?: source.length
            while (start < end && source[start] in SPACE) start++
            while (end > start && source[end - 1] in SPACE) end--
            val content = source.substring(start, end)
            val name = content.substringBefore('=')
            val rule = rules[name]
            val word = if (name == "boot-args-add" && note.message.startsWith("boot-args-add: ")) {
                val token = note.message.removePrefix("boot-args-add: ").takeWhile { it != '=' && it != ':' && !it.isWhitespace() }
                rules[token]
            } else null
            val discrete = rule?.kind == Kind.BOOL || rule?.kind == Kind.CHOICE
            val reason = when {
                warning && "is given again" in note.message ->
                    if (note.message.startsWith("boot-args-add: ")) Reason.DUPLICATE_WORD else Reason.DUPLICATE
                warning && note.message.startsWith("boot-args names ") -> Reason.SHADOWED
                warning && word?.where == Where.CONF -> Reason.CONF_WORD
                warning -> Reason.WARNING
                rule?.where == Where.BOOT_ARG -> Reason.BOOT_KEY
                word?.where == Where.BOOT_ARG -> Reason.BOOT_WORD
                rule == null -> if ('=' !in content || name.isBlank() || catalog == null) Reason.FORMAT else Reason.UNKNOWN
                discrete && (content.any { it == '#' || it.isWhitespace() } || content.count { it == '=' } > 1) -> Reason.FORMAT
                content.substringAfter('=', "").isEmpty() -> Reason.MISSING
                else -> Reason.INVALID
            }
            // Never rewrite an ambiguous line (a trailing comment, another assignment, a boot argument etc.).
            val choices = if (rule != null && discrete && (reason == Reason.MISSING || reason == Reason.INVALID) &&
                catalog?.version == 1 && !rule.many && !name.startsWith("identity-")
            ) {
                val values = if (rule.kind == Kind.BOOL) listOf("1", "0") else rule.values.orEmpty()
                (values + rule.also).distinct().filter { VALUE.matches(it) && content != "$name=$it" }
            } else emptyList()
            return Issue(line, start, end, word ?: rule, reason, choices)
        }
        this.errors = errors.map { issue(it, warning = false) }
        this.warnings = warnings.map { issue(it, warning = true) }
    }

    fun matches(draft: CharSequence): Boolean = source.contentEquals(draft)

    /** Replace only the content of this occurrence. Keep indentation, CRLF, final newline and every other byte. */
    fun fix(draft: CharSequence, issue: Issue, value: String): String? {
        if (!matches(draft) || issue !in errors || value !in issue.choices) return null
        val name = issue.rule?.name ?: return null
        return "$name=$value"
    }

    companion object {
        private const val SPACE = " \t\n\r\u000b\u000c"
        private val VALUE = Regex("[A-Za-z0-9._+-]{1,64}")

        fun saved(show: OneiosConf.Show, catalog: OneiosConf.Catalog?) =
            OneiosConfLint(show.text, catalog, show.errors, show.warnings)
    }
}
