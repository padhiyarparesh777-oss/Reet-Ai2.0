package ai.antigem.data.monitor

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Thread-safe event ingestion, deduplication, scrubbing, retention, and health-snapshot pipeline.
 * Designed with injectable clock/policy/packageName so it is fully unit-testable on the JVM.
 */
class MonitorEventCollector(
    private val storage: MonitorStorage,
    private val packageName: String,
    private val appVersion: String,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val dedupWindowMs: Long = MonitorRuleEngine.DEFAULT_DEDUP_WINDOW_MS
) {
    private val stateMutex = Mutex()
    private val _events = MutableStateFlow<List<MonitorEvent>>(emptyList())
    val events: StateFlow<List<MonitorEvent>> = _events.asStateFlow()

    private val _findings = MutableStateFlow<List<MonitorAiFinding>>(emptyList())
    val findings: StateFlow<List<MonitorAiFinding>> = _findings.asStateFlow()

    private val _health = MutableStateFlow(MonitorHealthSnapshot())
    val health: StateFlow<MonitorHealthSnapshot> = _health.asStateFlow()

    @Volatile private var startedAtMs: Long = clock()
    @Volatile private var lastSuccessfulCheckMs: Long = 0L
    @Volatile private var isEnabled: Boolean = true
    @Volatile private var isPaused: Boolean = false
    @Volatile private var retentionPolicy: MonitorRetentionPolicy = MonitorRetentionPolicy()

    suspend fun loadInitial(enabled: Boolean, paused: Boolean, policy: MonitorRetentionPolicy, lastCheckMs: Long) {
        isEnabled = enabled
        isPaused = paused
        retentionPolicy = policy
        lastSuccessfulCheckMs = lastCheckMs
        stateMutex.withLock {
            val loaded = storage.loadEvents()
            val pruned = MonitorRetention.apply(loaded, clock(), policy)
            _events.value = pruned
            if (pruned.size != loaded.size) {
                storage.writeAllEvents(pruned)
            }
            _findings.value = storage.loadFindings().sortedByDescending { it.createdAtMs }
            recomputeHealthLocked()
        }
    }

    fun updateLifecycle(enabled: Boolean, paused: Boolean, policy: MonitorRetentionPolicy? = null) {
        isEnabled = enabled
        isPaused = paused
        if (policy != null) retentionPolicy = policy
        recomputeHealthLocked()
    }

    fun markSuccessfulCheck(nowMs: Long = clock()) {
        lastSuccessfulCheckMs = nowMs
        recomputeHealthLocked()
    }

    /**
     * Synchronous crash-safe path used inside [ai.antigem.crash.CrashHandler].
     * Always persists crashes even if monitoring was paused, so critical crash data is never lost.
     */
    fun recordCrashSync(
        source: String,
        message: String,
        exceptionType: String?,
        stackTrace: String?,
        context: Map<String, String> = emptyMap(),
        timestampMs: Long = clock()
    ): MonitorEvent {
        val fp = MonitorRuleEngine.computeFingerprint(MonitorCategory.CRASH, source, exceptionType, message)
        val raw = MonitorEvent(
            timestampMs = timestampMs,
            timestampIso = MonitorTime.formatIso(timestampMs),
            timezoneId = MonitorTime.currentTimezoneId(),
            severity = MonitorSeverity.CRITICAL,
            category = MonitorCategory.CRASH,
            source = source,
            message = message,
            exceptionType = exceptionType,
            stackTrace = stackTrace,
            appVersion = appVersion,
            context = context,
            fingerprint = fp,
            isPreservedCrash = true
        )
        val scrubbed = MonitorScrubber.scrubEvent(packageName, raw)
        storage.appendEventSync(scrubbed)
        return scrubbed
    }

    /**
     * Ingests a monitoring event asynchronously: classifies, scrubs, deduplicates, persists to JSONL,
     * enforces bounded retention, and refreshes the health snapshot.
     * Returns the stored/updated event, or null if monitoring is disabled/paused (except CRITICAL crashes).
     */
    suspend fun record(
        source: String,
        message: String,
        severity: MonitorSeverity = MonitorSeverity.ERROR,
        category: MonitorCategory = MonitorCategory.SYSTEM,
        exceptionType: String? = null,
        stackTrace: String? = null,
        context: Map<String, String> = emptyMap(),
        timestampMs: Long = clock(),
        isPreservedCrash: Boolean = false
    ): MonitorEvent? {
        val resolvedCategory = MonitorRuleEngine.classifyCategory(source, exceptionType, message, category)
        val resolvedSeverity = MonitorRuleEngine.classifySeverity(resolvedCategory, exceptionType, message, severity)
        val preserve = isPreservedCrash || resolvedCategory == MonitorCategory.CRASH

        if ((!isEnabled || isPaused) && !preserve) return null

        val fp = MonitorRuleEngine.computeFingerprint(resolvedCategory, source, exceptionType, message)
        val raw = MonitorEvent(
            timestampMs = timestampMs,
            timestampIso = MonitorTime.formatIso(timestampMs),
            timezoneId = MonitorTime.currentTimezoneId(),
            severity = resolvedSeverity,
            category = resolvedCategory,
            source = source,
            message = message,
            exceptionType = exceptionType,
            stackTrace = stackTrace,
            appVersion = appVersion,
            context = context,
            fingerprint = fp,
            isPreservedCrash = preserve
        )
        val scrubbed = MonitorScrubber.scrubEvent(packageName, raw)

        return stateMutex.withLock {
            val current = _events.value.toMutableList()
            val duplicate = MonitorRuleEngine.findDuplicate(current, scrubbed, dedupWindowMs)
            val resultEvent: MonitorEvent
            if (duplicate != null) {
                val idx = current.indexOfFirst { it.id == duplicate.id }
                val updated = duplicate.copy(
                    occurrences = duplicate.occurrences + 1,
                    lastSeenMs = maxOf(duplicate.lastSeenMs, scrubbed.timestampMs),
                    severity = if (scrubbed.severity.rank > duplicate.severity.rank) scrubbed.severity else duplicate.severity,
                    stackTrace = duplicate.stackTrace ?: scrubbed.stackTrace
                )
                current[idx] = updated
                val pruned = MonitorRetention.apply(current, clock(), retentionPolicy)
                storage.writeAllEvents(pruned)
                _events.value = pruned
                resultEvent = updated
            } else {
                current.add(scrubbed)
                val pruned = MonitorRetention.apply(current, clock(), retentionPolicy)
                if (pruned.size == current.size) {
                    storage.appendEvent(scrubbed)
                } else {
                    storage.writeAllEvents(pruned)
                }
                _events.value = pruned
                resultEvent = scrubbed
            }
            recomputeHealthLocked()
            resultEvent
        }
    }

    suspend fun applyRetention() {
        stateMutex.withLock {
            val current = _events.value
            val pruned = MonitorRetention.apply(current, clock(), retentionPolicy)
            if (pruned.size != current.size) {
                storage.writeAllEvents(pruned)
                _events.value = pruned
            }
            recomputeHealthLocked()
        }
    }

    suspend fun updateAnalysisResults(
        eventIds: Set<String>,
        status: AiAnalysisStatus,
        finding: MonitorAiFinding? = null
    ) {
        stateMutex.withLock {
            val updatedEvents = _events.value.map { ev ->
                if (ev.id in eventIds) {
                    ev.copy(aiStatus = status, aiAnalysisId = finding?.id ?: ev.aiAnalysisId)
                } else ev
            }
            storage.writeAllEvents(updatedEvents)
            _events.value = updatedEvents
            if (finding != null) {
                val updatedFindings = (_findings.value.filterNot { it.fingerprint == finding.fingerprint } + finding)
                    .sortedByDescending { it.createdAtMs }
                    .take(100)
                storage.writeAllFindings(updatedFindings)
                _findings.value = updatedFindings
            }
            recomputeHealthLocked()
        }
    }

    suspend fun clearAll() {
        stateMutex.withLock {
            storage.clearAll()
            _events.value = emptyList()
            _findings.value = emptyList()
            startedAtMs = clock()
            recomputeHealthLocked()
        }
    }

    private fun recomputeHealthLocked() {
        _health.value = MonitorRuleEngine.evaluateHealth(
            events = _events.value,
            nowMs = clock(),
            enabled = isEnabled,
            paused = isPaused,
            startedAtMs = startedAtMs,
            lastSuccessfulCheckMs = lastSuccessfulCheckMs
        )
    }
}
