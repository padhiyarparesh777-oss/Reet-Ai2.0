package ai.antigem.data.monitor

/**
 * Bounded retention policy that preserves critical crash reports longer than lower-severity events.
 */
data class MonitorRetentionPolicy(
    val maxEvents: Int = DEFAULT_MAX_EVENTS,
    val maxDays: Int = DEFAULT_MAX_DAYS,
    val maxBytes: Long = DEFAULT_MAX_BYTES,
    val minPreservedCrashes: Int = DEFAULT_MIN_PRESERVED_CRASHES
) {
    companion object {
        const val DEFAULT_MAX_EVENTS = 500
        const val DEFAULT_MAX_DAYS = 30
        const val DEFAULT_MAX_BYTES = 4L * 1024L * 1024L // 4 MB
        const val DEFAULT_MIN_PRESERVED_CRASHES = 50
    }
}

object MonitorRetention {
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    /**
     * Applies age, count, and byte-size bounds while prioritizing critical crash reports.
     * Returned list is strictly ordered chronologically (oldest first).
     */
    fun apply(
        events: List<MonitorEvent>,
        nowMs: Long,
        policy: MonitorRetentionPolicy,
        estimateSizeBytes: (MonitorEvent) -> Int = { defaultEstimate(it) }
    ): List<MonitorEvent> {
        if (events.isEmpty()) return emptyList()
        val sorted = events.sortedBy { it.timestampMs }
        val cutoffMs = if (policy.maxDays > 0) nowMs - policy.maxDays * DAY_MS else Long.MIN_VALUE

        val preservedCrashes = sorted.filter { it.isPreservedCrash || it.category == MonitorCategory.CRASH }
        val recentPreservedCrashIds = preservedCrashes
            .takeLast(policy.minPreservedCrashes.coerceAtLeast(0))
            .mapTo(HashSet()) { it.id }

        // 1. Age filter (keep recent preserved crashes even if older than cutoff).
        val afterAge = sorted.filter { ev ->
            ev.lastSeenMs >= cutoffMs || ev.id in recentPreservedCrashIds
        }.toMutableList()

        // 2. Count filter: drop oldest non-preserved events first, then oldest preserved if still over cap.
        val maxEvents = policy.maxEvents.coerceAtLeast(1)
        if (afterAge.size > maxEvents) {
            pruneToFit(afterAge, recentPreservedCrashIds) { afterAge.size > maxEvents }
        }

        // 3. Byte-size filter: drop oldest non-preserved events first.
        val maxBytes = policy.maxBytes.coerceAtLeast(1024L)
        var totalBytes = afterAge.sumOf { estimateSizeBytes(it).toLong() + 1L }
        if (totalBytes > maxBytes) {
            var idx = afterAge.indexOfFirst { it.id !in recentPreservedCrashIds }
            while (totalBytes > maxBytes && idx >= 0) {
                val removed = afterAge.removeAt(idx)
                totalBytes -= estimateSizeBytes(removed).toLong() + 1L
                idx = afterAge.indexOfFirst { it.id !in recentPreservedCrashIds }
            }
            // Last resort if crashes alone exceed byte cap: drop oldest crash except the very newest one.
            while (totalBytes > maxBytes && afterAge.size > 1) {
                val removed = afterAge.removeAt(0)
                totalBytes -= estimateSizeBytes(removed).toLong() + 1L
            }
        }
        return afterAge
    }

    private fun pruneToFit(
        list: MutableList<MonitorEvent>,
        preservedIds: Set<String>,
        overLimit: () -> Boolean
    ) {
        while (overLimit()) {
            val nonCrashIdx = list.indexOfFirst { it.id !in preservedIds }
            if (nonCrashIdx >= 0) {
                list.removeAt(nonCrashIdx)
            } else if (list.size > 1) {
                list.removeAt(0)
            } else {
                break
            }
        }
    }

    private fun defaultEstimate(ev: MonitorEvent): Int {
        val base = 220
        val ctx = ev.context.entries.sumOf { it.key.length + it.value.length + 6 }
        return base + ev.source.length + ev.message.length +
            (ev.exceptionType?.length ?: 0) + (ev.stackTrace?.length ?: 0) + ctx
    }
}
