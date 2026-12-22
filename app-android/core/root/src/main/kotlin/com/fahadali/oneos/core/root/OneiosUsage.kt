package com.fahadali.oneos.core.root

import com.fahadali.oneos.core.model.OneiosEngine

/** What iOS uses on this phone, from root's `storage show`: bytes by [Part], and the phone's free space. */
data class OneiosUsage(val parts: Map<Part, Long>, val freeBytes: Long) {

    /** One line of the storage page. Root answers with [id]. */
    enum class Part(val id: String) {
        OTHER("other"),
        IMAGE("image"),
        RUNTIME("runtime"),
        HOSTED_DATA("hosted-data"),
        IKERNEL("ikernel"),
        MACOS("remove-macos"),
        DOWNLOADS("downloads"),
        OLD_IOS("old-ios"),
        KERNEL_BACKUP("kernel-backup"),
        GUNYAH("gunyah"),
    }

    val total: Long get() = parts.values.sum()

    /**
     * In use, biggest first: shown, never deleted from here.
     * [Part.IKERNEL] is in use only while [engine] is [OneiosEngine.IKERNEL]; [Part.HOSTED_DATA] only while [engine]
     * is [OneiosEngine.XNU]. An unfinished update ([oldCopy] = false) counts as [Part.OTHER].
     */
    fun inUse(oldCopy: Boolean, engine: OneiosEngine = OneiosEngine.XNU): List<Pair<Part, Long>> {
        val clean = cleanableParts(oldCopy, engine)
        val used = parts.filterKeys { it !in clean }.toMutableMap()
        if (!oldCopy) {
            parts[Part.OLD_IOS]?.let {
                used.remove(Part.OLD_IOS)
                used[Part.OTHER] = (used[Part.OTHER] ?: 0L) + it
            }
        }
        return used.toList().filter { it.second > 0 }.sortedByDescending { it.second }
    }

    /**
     * What can go, in the order of how little it costs. The old iOS copy only when the status says it is safe to
     * delete ([oldCopy]): the same folder holds a 27.3 update that is not finished yet. Unused other-engine files
     * ([Part.IKERNEL] when not on iKernel, [Part.HOSTED_DATA] when not on Hosted XNU) are offered unchecked by default.
     */
    fun cleanable(oldCopy: Boolean, engine: OneiosEngine = OneiosEngine.XNU): List<Pair<Part, Long>> {
        val allowed = cleanableParts(oldCopy, engine)
        return CLEANABLE.mapNotNull { part ->
            parts[part]?.takeIf { it > 0 && part in allowed }?.let { part to it }
        }
    }

    private fun cleanableParts(oldCopy: Boolean, engine: OneiosEngine): Set<Part> = buildSet {
        add(Part.DOWNLOADS)
        if (oldCopy) add(Part.OLD_IOS)
        add(Part.KERNEL_BACKUP)
        if (engine != OneiosEngine.IKERNEL) add(Part.IKERNEL)
        if (engine != OneiosEngine.XNU) add(Part.HOSTED_DATA)
        add(Part.MACOS)
        add(Part.GUNYAH)
    }

    companion object {
        val CLEANABLE: List<Part> = listOf(
            Part.DOWNLOADS,
            Part.OLD_IOS,
            Part.KERNEL_BACKUP,
            Part.IKERNEL,
            Part.HOSTED_DATA,
            Part.MACOS,
            Part.GUNYAH,
        )

        /** The ones root's `storage clean` deletes; `old-ios` and `gunyah` have verbs with checks of their own. */
        val PLAIN: Set<Part> = setOf(Part.DOWNLOADS, Part.KERNEL_BACKUP, Part.IKERNEL, Part.HOSTED_DATA, Part.MACOS)

        /** Null when root did not measure. An id of a newer script is counted as [Part.OTHER]. */
        fun parse(results: List<String>): OneiosUsage? {
            val parts = mutableMapOf<Part, Long>()
            var free: Long? = null
            for (line in results) {
                val words = line.split(' ')
                val kib = words.last().toLongOrNull()?.takeIf { it in 0..(Long.MAX_VALUE shr 20) } ?: continue
                when {
                    words.size == 3 && words[0] == "storage-item" -> {
                        val part = Part.entries.firstOrNull { it.id == words[1] } ?: Part.OTHER
                        parts[part] = (parts[part] ?: 0L) + kib * 1024
                    }
                    words.size == 2 && words[0] == "storage-free" -> free = kib * 1024
                }
            }
            return free?.let { OneiosUsage(parts, it) }
        }
    }
}
