package com.fahadali.oneos.core.model

/**
 * Pure parsing, formatting, and validation for xnuhost's `ikernel-features` switch
 * (the 10 changes taken over from iDroid `60710777` in `runtime/ikernel/src/features.rs`).
 *
 * Semantics:
 * - Every feature defaults to ON when `ikernel-features` is unset or empty.
 * - Comma-separated `name` turns a feature on; `-name` turns it off; the last word on a name wins.
 * - Unknown extra tokens (e.g. features added in future runtimes) are preserved across edits so the
 *   checklist UI never discards settings from newer runtimes.
 */
object OneiosIkernelFeatures {
    const val SWITCH_NAME = "ikernel-features"
    const val MAX_LEN = 256

    data class Feature(val name: String, val title: String, val summary: String)

    val KNOWN: List<Feature> = listOf(
        Feature(
            name = "port-limit",
            title = "Mach port queue limit",
            summary = "Wait or time out at 1024 queued messages instead of letting port queues grow without bound.",
        ),
        Feature(
            name = "fault-handlers",
            title = "App signal fault handlers",
            summary = "Deliver faults to an app's own signal handler instead of ending the process immediately.",
        ),
        Feature(
            name = "export-remap",
            title = "Remapped memory exports",
            summary = "Back remapped memory with a shareable file so memory entries keep both addresses linked.",
        ),
        Feature(
            name = "queued-present",
            title = "Queued GPU presentation",
            summary = "Queue display copies behind GPU rendering instead of waiting for each frame to finish.",
        ),
        Feature(
            name = "qos-policy",
            title = "Thread QoS & priority policies",
            summary = "Apply thread QoS overrides plus background, realtime, and fixed-priority Mach policies.",
        ),
        Feature(
            name = "compass-motion",
            title = "Compass motion services",
            summary = "Publish compass device-motion services for Maps and the Compass app.",
        ),
        Feature(
            name = "soft-pacga",
            title = "Software PACGA stubs",
            summary = "Use stubs for PACGA instructions on hosts whose cores lack or disagree on PACGA.",
        ),
        Feature(
            name = "home-cores",
            title = "Faster SpringBoard touch cores",
            summary = "Move SpringBoard's main thread to faster cores briefly after touch until the next frame.",
        ),
        Feature(
            name = "tsd-reads",
            title = "Safe thread-pointer reads",
            summary = "Read the thread pointer from iKernel's thread record instead of x18 in shared cache code.",
        ),
        Feature(
            name = "frame-hint",
            title = "Frame performance hints",
            summary = "Send frame-thread performance hints to Android's power HAL for smoother frame pacing.",
        ),
    )

    private val KNOWN_NAMES: Set<String> = KNOWN.mapTo(LinkedHashSet()) { it.name }

    data class Parsed(
        val enabled: Map<String, Boolean>,
        val extraTokens: List<String> = emptyList(),
    ) {
        fun isEnabled(name: String): Boolean = enabled[name] ?: true

        val disabledKnown: List<String>
            get() = KNOWN.mapNotNull { f -> f.name.takeIf { enabled[f.name] == false } }

        val isDefault: Boolean
            get() = disabledKnown.isEmpty() && extraTokens.isEmpty()
    }

    /**
     * Parses a comma-separated `ikernel-features` string (`name` = on, `-name` = off, last word wins).
     * Unknown feature names are kept in [Parsed.extraTokens] (also last-word-wins per base name).
     */
    fun parse(raw: String?): Parsed {
        val state = LinkedHashMap<String, Boolean>(KNOWN.size)
        for (f in KNOWN) state[f.name] = true
        if (raw.isNullOrBlank()) return Parsed(state, emptyList())

        val extras = LinkedHashMap<String, String>()
        for (part in raw.split(',')) {
            val token = part.trim()
            if (token.isEmpty()) continue
            val off = token.startsWith('-')
            val name = (if (off) token.substring(1) else token).trim()
            if (name.isEmpty()) continue
            if (name in KNOWN_NAMES) {
                state[name] = !off
            } else {
                // Re-insert so the last occurrence defines both value and order.
                extras.remove(name)
                extras[name] = if (off) "-$name" else name
            }
        }
        return Parsed(state, extras.values.toList())
    }

    /**
     * Formats disabled known features and preserved unknown extra tokens into xnuhost's comma list.
     * Returns `""` when all known features are enabled and no extra tokens are present (unset/default).
     */
    fun format(disabledKnown: Set<String>, extraTokens: List<String> = emptyList()): String {
        val tokens = ArrayList<String>()
        for (f in KNOWN) {
            if (f.name in disabledKnown) tokens += "-${f.name}"
        }
        for (raw in extraTokens) {
            val t = raw.trim()
            if (t.isNotEmpty()) tokens += t
        }
        return tokens.joinToString(",")
    }

    /** Formats from a [Parsed] state (e.g. after toggling items in the checklist). */
    fun format(parsed: Parsed): String = format(parsed.disabledKnown.toSet(), parsed.extraTokens)

    /**
     * Validates raw text against xnuhost's `options.rs` rule for `ikernel-features`:
     * at most 256 bytes, lowercase ASCII letters, commas, and hyphens only. Returns null when valid.
     */
    fun validate(raw: String): String? {
        if (raw.isEmpty()) return null
        if (raw.length > MAX_LEN) return "at most $MAX_LEN characters"
        if (!raw.all { it in 'a'..'z' || it == ',' || it == '-' }) {
            return "use lowercase letters, hyphens and commas only (no spaces)"
        }
        return null
    }

    /** Short summary for the Switches row; null when every feature is at its default (all on). */
    fun summary(raw: String?): String? {
        val parsed = parse(raw)
        if (parsed.isDefault) return null
        val off = parsed.disabledKnown
        val parts = mutableListOf<String>()
        if (off.isNotEmpty()) {
            val list = off.take(3).joinToString(", ") { "-$it" } + if (off.size > 3) ", +${off.size - 3} more" else ""
            parts += "${off.size} off: $list"
        } else {
            parts += "All ${KNOWN.size} on"
        }
        if (parsed.extraTokens.isNotEmpty()) {
            parts += "${parsed.extraTokens.size} custom"
        }
        return parts.joinToString(" · ")
    }

    /** Synthesized switch metadata when an older runtime lists `ikernel-features` in `keys` instead of `switches`. */
    fun fallbackSwitch(): OneiosConf.Switch = OneiosConf.Switch(
        name = SWITCH_NAME,
        where = OneiosConf.Where.CONF,
        kind = OneiosConf.Kind.TEXT,
        values = null,
        min = null,
        max = null,
        default = "",
        off = null,
        group = "iKernel",
        title = "iKernel iDroid features",
        help = "Turn individual iKernel iDroid features off (-name) or on (name). All 10 features are on by default.",
        phone = null,
        warning = null,
        restart = "session",
        maxLen = (MAX_LEN + 1).toLong(),
    )
}
