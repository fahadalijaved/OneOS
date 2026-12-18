package com.fahadali.oneos.core.model

import java.util.Base64
import java.util.UUID

/** Small, durable outbox. Freeze the ZIP and incident nonce across retries, never per installation. */
object OneiosUpgradeQueue {
    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR
    private const val LIMIT = 6

    data class Entry(
        val key: String,
        val cause: OneiosUpgrade.Cause,
        val created: Long,
        val incident: String,
        val zip: String,
        val attempts: Int = 0,
        val next: Long = created,
    ) {
        val pending: Boolean get() = zip.isNotEmpty() && attempts < 4
        fun attempted(now: Long) = copy(attempts = attempts + 1, next = now + when (attempts) {
            0 -> 10 * 60_000L
            1 -> HOUR
            else -> 4 * HOUR
        })
        // After acknowledgement retain only a short-lived dedup key, not a second copy of the log.
        fun done() = copy(zip = "", incident = "")
    }

    fun enqueue(entries: List<Entry>, report: OneiosUpgrade.Failure, now: Long, consent: Boolean): List<Entry> {
        if (!consent) return emptyList()
        val recent = entries.filter { now - it.created in 0 until DAY }
        if (recent.any { it.key == report.key }) return recent
        val id = UUID.randomUUID().toString().replace("-", "")
        val entry = Entry(report.key, report.cause, now, id, Base64.getEncoder().encodeToString(report.bundle()))
        return (recent + entry).takeLast(LIMIT)
    }

    fun due(entries: List<Entry>, now: Long, consent: Boolean): Entry? =
        if (!consent) null else entries.firstOrNull { it.pending && now >= it.next && now - it.created in 0 until DAY }

    fun encode(entries: List<Entry>): String = Json.write(entries.map {
        listOf(it.key, it.cause.name, it.created, it.incident, it.zip, it.attempts, it.next)
    })

    fun decode(raw: String?): List<Entry> = runCatching {
        if (raw == null || raw.length > 100_000) return emptyList()
        (JsonRead.parse(raw) as List<*>).takeLast(LIMIT).map { row ->
            val a = row as List<*>
            Entry(a[0] as String, OneiosUpgrade.Cause.valueOf(a[1] as String), (a[2] as Number).toLong(),
                a[3] as String, a[4] as String, (a[5] as Number).toInt(), (a[6] as Number).toLong())
        }
    }.getOrDefault(emptyList())
}
