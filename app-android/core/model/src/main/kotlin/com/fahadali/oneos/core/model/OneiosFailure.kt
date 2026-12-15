package com.fahadali.oneos.core.model

/**
 * A single failed operation. Keep the actual refusal separate from the suggested fix. Never feed a
 * log, a configuration dump, a report draft, or a tool's raw event map into an error diagnostic.
 */
data class OneiosFailure(val step: String, val reason: String, val advice: String, val detail: String = "") {
    val body: String get() = listOf(reason, advice, detail).filter { it.isNotBlank() }.distinct().joinToString("\n\n")

    fun diagnostic(secret: String = "", appVersion: String? = null, runtimeVersion: String? = null): String {
        val safe = sanitized(secret)
        val versions = listOfNotNull(
            appVersion?.takeIf(RELEASE::matches)?.let { "OneOS $it" },
            runtimeVersion?.takeIf(RELEASE::matches)?.let { "Runtime $it" },
        ).joinToString(" · ")
        return listOf("OneiOS · ${safe.step}", versions, safe.body).filter(String::isNotBlank).joinToString("\n").take(MAX_COPY)
    }

    /** Use the same redaction for the preview, clipboard and any stored status. Bound work before matching. */
    fun sanitized(secret: String = ""): OneiosFailure {
        val redactor = Redactor.forBundle()
        fun field(value: String, limit: Int): String {
            if (value.isEmpty()) return ""
            // Look past the display limit to avoid copying the start of a credential at the cut.
            var text = value.take(MAX_INPUT)
            if (secret.isNotBlank()) text = text.replace(secret, HIDDEN)
            text = CONTROL.replace(text, " ").trim()
            text = URI.replace(text, HIDDEN)
            text = PRIVATE_PATH.replace(text, HIDDEN)
            text = CREDENTIAL.replace(text, HIDDEN)
            if (text.contains("xnuhost.conf", ignoreCase = true)) {
                text = CONF_ASSIGNMENT.replace(text) { it.groupValues[1] + HIDDEN }
            }
            text = ADDRESS.replace(text, HIDDEN)
            text = LONG_TOKEN.replace(text, HIDDEN)
            text = redactor.redactText(text, "oneios-error")
            return if (text.length <= limit && value.length <= MAX_INPUT) text else text.take(limit - 1) + "…"
        }
        return OneiosFailure(field(step, 180), field(reason, 640), field(advice, 512), field(detail, 1600))
    }

    companion object {
        const val MAX_COPY = 3000
        private const val MAX_INPUT = 8192
        private val RELEASE = Regex("""v?[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,6}""")
        private const val HIDDEN = "[redacted]"
        private val CONTROL = Regex("""[\p{Cc}\p{Cf}&&[^\n]]""")
        private val URI = Regex("""(?i)\b(?:https?|content|file|ftp)://\S+""")
        private val PRIVATE_PATH = Regex("""(?i)/(?:storage|sdcard|mnt/(?:user|media_rw|expand)|data/(?:media|user|user_de|data|app)|home|Users)/[^\n]*""")
        private val CONF_ASSIGNMENT = Regex("""(?i)(xnuhost\.conf[^\n=]*=)[^\n]*""")
        // A field may contain spaces (cookies, quoted secrets, Authorization schemes). Drop its
        // value through the end of that line, including any following fields of a JSON reply.
        private val CREDENTIAL = Regex(
            """(?i)(?:\b(?:bearer|basic|token|password|passwd|passcode|secret)\s+|(?:authorization|cookie|token|password|passwd|passcode|secret|""" +
                """(?:api|tracker|private|access|auth)[_-]?key|x-oneios-report|attestation|fingerprint|""" +
                """serial(?:no|number)?|imei|imsi|ssid|apple[_-]?id|account|identity[-_][\w-]+|nonce|\bsig|\bkey)["']?\s*[:=]\s*)[^\n]*""",
        )
        private val ADDRESS = Regex("""(?i)(?:\b(?:\d{1,3}\.){3}\d{1,3}\b|(?<![a-z0-9:])(?:[a-f0-9]{0,4}:){3,7}[a-f0-9:]{0,4}(?![a-z0-9:]))""")
        private val LONG_TOKEN = Regex("""[A-Za-z0-9_+/-]{40,}={0,2}""")

        fun of(step: String, message: OneiosMessage, phase: String? = null): OneiosFailure {
            val detail = listOfNotNull(phase?.takeIf { it.isNotBlank() && it != step }, message.detail)
                .filter { it.isNotBlank() }.distinct().joinToString("\n")
            return OneiosFailure(step, message.title, message.line, detail)
        }

        /** Keep the code and exact text even when a newer runtime also offers plain-language advice. */
        fun toolError(event: OneiosTool.Event): String? {
            fun words(code: String?, text: String, hint: String? = null) =
                listOfNotNull(code, text, hint).filter { it.isNotBlank() }.distinct().joinToString(": ")
            return when (event) {
                is OneiosTool.Event.Refused -> words(event.code, event.text, event.plainLine)
                is OneiosTool.Event.Failed -> words(event.code, event.text, event.plainLine)
                is OneiosTool.Event.Error -> words(event.code, event.text)
                is OneiosTool.Event.Cancelled -> words("cancelled", event.text.orEmpty())
                else -> null
            }
        }

        /** Keep the useful inner exception when a transport or storage layer wraps it. */
        fun cause(error: Throwable): String = generateSequence(error) { it.cause }.take(4)
            .map { it.message?.takeIf(String::isNotBlank) ?: it.javaClass.simpleName }
            .distinct().joinToString("\n")
    }
}
