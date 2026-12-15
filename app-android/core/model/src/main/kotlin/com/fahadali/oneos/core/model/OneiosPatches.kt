package com.fahadali.oneos.core.model

/**
 * What the staged image set and its runtime carry of the FairPlay, Apple ID shim and SAPD pieces, as root's
 * `patches` verb printed it (the staged runtime's `oneios-tool image patches --stage STAGE`, checked by root):
 * one `@@RESULT patch <id> <state> <detail>` line per item, in the tool's fixed order, and one
 * `@@RESULT patches <applied> <missing> <unknown>` line. [parse] reads root's `@@RESULT` lines; the words the
 * screens show for an item are the app's own strings, so this file holds no text.
 */
object OneiosPatches {
    /** The items, in the order the tool prints them (root refuses an answer in another order). */
    val IDS: List<String> = listOf(
        "kernel", "kernel-fairplay", "kernel-service-addon", "kernel-sapd-inject", "kernel-appleid-compat",
        "addon", "shim-appleid", "shim-activation", "shim-location", "shim-fairplay",
        "sapd-service", "sapd-mescal", "sapd-assets", "corefp-kit", "conf", "boot",
    )

    /** What the tool says of an item. */
    enum class State(val word: String) { APPLIED("applied"), MISSING("missing"), UNKNOWN("unknown") }

    /**
     * What puts an item that is not applied in: the kernel update ([KERNEL_UPDATE]), the runtime's add-on
     * ([ADDON_MERGE]), Apple Music's FairPlay kit ([COREFP]) or the SAPD kit ([SAPD]), fetched and placed.
     * [NONE]: nothing in the app fixes it (the set's own settings and boot items).
     */
    enum class Action { NONE, KERNEL_UPDATE, ADDON_MERGE, COREFP, SAPD }

    /** Root can complete a request successfully without installing anything. Keep its reason. */
    fun notPlaced(results: List<String>): String? = results.firstOrNull { line ->
        line.substringBefore(' ') in setOf("corefp", "corefetch", "kit", "sapd", "addon") &&
            line.substringAfter(' ', "").substringBefore(' ') == "none"
    }

    data class Item(val id: String, val state: State, val detail: String)

    data class Report(val items: List<Item>, val applied: Int, val missing: Int, val unknown: Int) {
        /** "12 applied, 3 missing, 1 unknown": the line the screen shows under the list. */
        val line: String get() = "$applied applied, $missing missing, $unknown unknown"

        /** Every item is applied: nothing to put in. */
        val complete: Boolean get() = missing == 0 && unknown == 0

        fun item(id: String): Item? = items.firstOrNull { it.id == id }

        /** The actions that would put a missing or unknown item in, in the order of [IDS]. */
        fun actions(): List<Action> = IDS.mapNotNull { id -> items.firstOrNull { it.id == id } }
            .filter { it.state != State.APPLIED }
            .map { actionOf(it.id) }
            .filter { it != Action.NONE }
            .distinct()
    }

    /** Which action fixes [id] (the kernel items come with the kernel, the shims with the runtime's add-on). */
    fun actionOf(id: String): Action = when {
        id.startsWith("kernel") -> Action.KERNEL_UPDATE
        id == "addon" || id.startsWith("shim-") -> Action.ADDON_MERGE
        id == "corefp-kit" -> Action.COREFP
        id.startsWith("sapd-") -> Action.SAPD
        else -> Action.NONE
    }

    /**
     * Root's `@@RESULT` lines of a `patches` run; null when it named no item (a refusal, or an answer this
     * OneOS does not know). A line with an id or a state that is not one of [IDS] / [State] is left out; the
     * counts are the tool's own when it printed them, else the items'.
     */
    fun parse(results: List<String>): Report? {
        val items = mutableListOf<Item>()
        var counts: Triple<Int, Int, Int>? = null
        for (line in results) {
            val w = line.trim().split(' ').filter { it.isNotEmpty() }
            when (w.firstOrNull()) {
                "patch" -> {
                    val id = w.getOrNull(1) ?: continue
                    val state = State.entries.firstOrNull { it.word == w.getOrNull(2) } ?: continue
                    if (id !in IDS) continue
                    items += Item(id, state, w.drop(3).joinToString(" "))
                }
                "patches" -> {
                    val a = w.getOrNull(1)?.toIntOrNull() ?: continue
                    val m = w.getOrNull(2)?.toIntOrNull() ?: continue
                    val u = w.getOrNull(3)?.toIntOrNull() ?: continue
                    counts = Triple(a, m, u)
                }
            }
        }
        if (items.isEmpty()) return null
        val (a, m, u) = counts ?: Triple(
            items.count { it.state == State.APPLIED },
            items.count { it.state == State.MISSING },
            items.count { it.state == State.UNKNOWN },
        )
        return Report(items, a, m, u)
    }
}
