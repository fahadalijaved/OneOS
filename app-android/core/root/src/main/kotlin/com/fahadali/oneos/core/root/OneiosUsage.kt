package com.fahadali.oneos.core.root

/** What iOS uses on this phone, from root's `storage show`: bytes by [Part], and the phone's free space. */
data class OneiosUsage(val parts: Map<Part, Long>, val freeBytes: Long) {

    /** One line of the storage page. Root answers with [id]; only [CLEANABLE] can be deleted. */
    enum class Part(val id: String) {
        OTHER("other"),
        IMAGE("image"),
        RUNTIME("runtime"),
        DOWNLOADS("downloads"),
        OLD_IOS("old-ios"),
        KERNEL_BACKUP("kernel-backup"),
        GUNYAH("gunyah"),
    }

    val total: Long get() = parts.values.sum()

    /** In use, biggest first: shown, never deleted from here. An update that is not finished counts as iOS itself. */
    fun inUse(oldCopy: Boolean): List<Pair<Part, Long>> {
        val used = parts.filterKeys { it !in CLEANABLE }.toMutableMap()
        if (!oldCopy) parts[Part.OLD_IOS]?.let { used[Part.OTHER] = (used[Part.OTHER] ?: 0L) + it }
        return used.toList().filter { it.second > 0 }.sortedByDescending { it.second }
    }

    /**
     * What can go, in the order of how little it costs. The old iOS copy only when the status says that iOS 27.3
     * replaced it ([oldCopy]): the same folder holds a 27.3 update that is not finished yet.
     */
    fun cleanable(oldCopy: Boolean): List<Pair<Part, Long>> =
        CLEANABLE.mapNotNull { part -> parts[part]?.takeIf { it > 0 && (part != Part.OLD_IOS || oldCopy) }?.let { part to it } }

    companion object {
        val CLEANABLE: List<Part> = listOf(Part.DOWNLOADS, Part.OLD_IOS, Part.KERNEL_BACKUP, Part.GUNYAH)

        /** The ones root's `storage clean` deletes; the others have a verb with checks of their own. */
        val PLAIN: Set<Part> = setOf(Part.DOWNLOADS, Part.KERNEL_BACKUP)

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
