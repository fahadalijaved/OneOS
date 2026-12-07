package com.fahadali.oneos.core.model

/**
 * Matches a finished English text against its Android string template (`%1$s` arguments, `%%` for a percent
 * sign), so the app can show a translated template for model texts that carry values (a vendor level, a system
 * name) without the model keeping the values apart. Pure Kotlin: the app and the unit test share it.
 */
object TextTemplate {
    private val TOKEN = Regex("%%|%(\\d+)\\\$s")

    /** The arguments (in `%n$s` order) that turn [template] into [text]; null when [text] is not an instance of it. */
    fun extract(template: String, text: String): List<String>? {
        val pattern = StringBuilder()
        val groupIndex = ArrayList<Int>()
        var last = 0
        for (m in TOKEN.findAll(template)) {
            pattern.append(Regex.escape(template.substring(last, m.range.first)))
            if (m.value == "%%") {
                pattern.append(Regex.escape("%"))
            } else {
                pattern.append("(.+?)")
                groupIndex += m.groupValues[1].toInt()
            }
            last = m.range.last + 1
        }
        pattern.append(Regex.escape(template.substring(last)))
        val match = Regex(pattern.toString(), RegexOption.DOT_MATCHES_ALL).matchEntire(text) ?: return null
        val args = arrayOfNulls<String>(groupIndex.maxOrNull() ?: 0)
        groupIndex.forEachIndexed { i, n -> args[n - 1] = match.groupValues[i + 1] }
        return args.map { it.orEmpty() }
    }
}
