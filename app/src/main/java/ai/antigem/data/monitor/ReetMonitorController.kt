package ai.antigem.data.monitor

import ai.antigem.BuildConfig
import ai.antigem.crash.CrashBreadcrumbs
import ai.antigem.crash.CrashHandler
import ai.antigem.data.agent.ChatCompletionMonitor
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Central application-level orchestrator for the Reet AI Monitor Agent.
 * Completely independent of ChatViewModel and open chat screens.
 * Uses WorkManager for periodic maintenance — never starts an unnecessary permanent foreground service.
 */
object ReetMonitorController {
    private const val WORK_NAME = "reet_monitor_maintenance"
    private const val IO_LAG_THROTTLE_MS = 60_000L
    private const val MEMORY_THROTTLE_MS = 30_000L
    private const val API_THROTTLE_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var initialized = false
    @Volatile private var appContext: Context? = null
    @Volatile private var prefs: MonitorPreferences? = null
    @Volatile private var storage: MonitorStorage? = null
    @Volatile private var collector: MonitorEventCollector? = null
    @Volatile private var analyzer: MonitorAiAnalyzer? = null
    @Volatile private var transport: ConfiguredOpenAiMonitorTransport? = null

    @Volatile private var lastIoLagEventMs = 0L
    @Volatile private var lastMemoryEventMs = 0L
    @Volatile private var lastApiErrorMs = 0L

    private val _events = MutableStateFlow<List<MonitorEvent>>(emptyList())
    val events: StateFlow<List<MonitorEvent>> = _events.asStateFlow()

    private val _findings = MutableStateFlow<List<MonitorAiFinding>>(emptyList())
    val findings: StateFlow<List<MonitorAiFinding>> = _findings.asStateFlow()

    private val _health = MutableStateFlow(MonitorHealthSnapshot())
    val health: StateFlow<MonitorHealthSnapshot> = _health.asStateFlow()

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    private val _aiConsent = MutableStateFlow(false)
    val aiConsent: StateFlow<Boolean> = _aiConsent.asStateFlow()

    private val _aiModelLabel = MutableStateFlow("Rule Engine (configure AI in Pets)")
    val aiModelLabel: StateFlow<String> = _aiModelLabel.asStateFlow()

    private val _lastStatusMessage = MutableStateFlow("Ready")
    val lastStatusMessage: StateFlow<String> = _lastStatusMessage.asStateFlow()

    private val _maxEvents = MutableStateFlow(MonitorRetentionPolicy.DEFAULT_MAX_EVENTS)
    val maxEvents: StateFlow<Int> = _maxEvents.asStateFlow()

    private val _maxDays = MutableStateFlow(MonitorRetentionPolicy.DEFAULT_MAX_DAYS)
    val maxDays: StateFlow<Int> = _maxDays.asStateFlow()

    @Synchronized
    fun init(app: Application) {
        if (initialized) return
        initialized = true
        val ctx = app.applicationContext
        appContext = ctx
        val p = MonitorPreferences(ctx)
        val dir = File(ctx.filesDir, "monitor")
        val s = MonitorStorage(dir)
        val c = MonitorEventCollector(
            storage = s,
            packageName = ctx.packageName,
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        )
        val tr = ConfiguredOpenAiMonitorTransport(ctx)
        val an = MonitorAiAnalyzer(
            collector = c,
            packageName = ctx.packageName,
            transport = tr,
            isOnline = { MonitorAiAnalyzer.isDeviceOnline(ctx) },
            consentGiven = { p.aiConsentGiven.value },
            getLastRequestMs = { p.lastAiRequestMs },
            setLastRequestMs = { p.lastAiRequestMs = it }
        )

        prefs = p
        storage = s
        collector = c
        transport = tr
        analyzer = an

        _enabled.value = p.enabled.value
        _paused.value = p.paused.value
        _aiConsent.value = p.aiConsentGiven.value
        _maxEvents.value = p.maxEvents.value
        _maxDays.value = p.maxDays.value

        scope.launch {
            c.loadInitial(
                enabled = p.enabled.value,
                paused = p.paused.value,
                policy = p.retentionPolicy(),
                lastCheckMs = p.lastSuccessfulCheckMs
            )
            // Forward collector flows to UI-safe controller flows.
            launch { c.events.collect { _events.value = it } }
            launch { c.findings.collect { _findings.value = it } }
            launch { c.health.collect { _health.value = it } }
            launch {
                runCatching { tr.refreshConfig() }
                _aiModelLabel.value = if (tr.isConfigured) tr.label else "Rule Engine (no custom AI configured)"
            }
            importPreviousCrashReportIfNeeded(ctx, p, c)
            collectHistoricalProcessExits(ctx, p, c)
            val now = System.currentTimeMillis()
            p.lastSuccessfulCheckMs = now
            c.markSuccessfulCheck(now)
            observeChatCompletionSignals()
        }

        scheduleMaintenance(ctx)
    }

    private fun observeChatCompletionSignals() {
        scope.launch {
            runCatching {
                ChatCompletionMonitor.events.collect { conv ->
                    // Record health check heartbeat when agent turns complete cleanly.
                    val now = System.currentTimeMillis()
                    prefs?.lastSuccessfulCheckMs = now
                    collector?.markSuccessfulCheck(now)
                    // Avoid capturing private chat titles or text; only agent kind metadata if needed.
                    if (conv.notFullyIdle) {
                        recordAgentFailure(
                            source = "ChatCompletionMonitor",
                            message = "Agent turn settled while still marked incomplete (${conv.agent.name}).",
                            context = mapOf("agent" to conv.agent.name)
                        )
                    }
                }
            }
        }
    }

    private suspend fun importPreviousCrashReportIfNeeded(
        ctx: Context,
        p: MonitorPreferences,
        c: MonitorEventCollector
    ) {
        runCatching {
            val file = CrashHandler.reportFile(ctx)
            if (!file.exists() || file.length() == 0L) return
            val sig = "${file.lastModified()}:${file.length()}"
            if (sig == p.lastImportedCrashSignature) return
            val text = file.readText()
            val afterBlank = text.substringAfter("\n\n", "")
            val firstLine = afterBlank.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val exType = firstLine.substringBefore(':').takeIf { it.contains("Exception") || it.contains("Error") }
            val alreadyStored = c.events.value.any {
                it.category == MonitorCategory.CRASH && it.context["crashFileSig"] == sig
            }
            if (!alreadyStored) {
                c.record(
                    source = "CrashHandler",
                    message = firstLine.ifBlank { "Preserved previous crash report" },
                    severity = MonitorSeverity.CRITICAL,
                    category = MonitorCategory.CRASH,
                    exceptionType = exType,
                    stackTrace = afterBlank.take(12_000),
                    context = mapOf("crashFileSig" to sig, "imported" to "true"),
                    timestampMs = file.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis(),
                    isPreservedCrash = true
                )
            }
            p.lastImportedCrashSignature = sig
        }
    }

    private suspend fun collectHistoricalProcessExits(
        ctx: Context,
        p: MonitorPreferences,
        c: MonitorEventCollector
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = ctx.getSystemService(ActivityManager::class.java) ?: return
            val sinceMs = p.lastExitCheckMs
            val exits = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 10)
            var newest = sinceMs
            for (info in exits) {
                if (info.timestamp <= sinceMs) continue
                if (info.timestamp > newest) newest = info.timestamp
                val (cat, sev, label) = when (info.reason) {
                    ApplicationExitInfo.REASON_ANR -> Triple(MonitorCategory.ANR, MonitorSeverity.CRITICAL, "ANR (Application Not Responding)")
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> Triple(MonitorCategory.CRASH, MonitorSeverity.CRITICAL, "Native crash")
                    ApplicationExitInfo.REASON_CRASH -> Triple(MonitorCategory.CRASH, MonitorSeverity.CRITICAL, "Uncaught Java/Kotlin crash")
                    ApplicationExitInfo.REASON_LOW_MEMORY -> Triple(MonitorCategory.MEMORY, MonitorSeverity.WARNING, "Killed by OS due to low memory")
                    ApplicationExitInfo.REASON_SIGNALED -> Triple(MonitorCategory.PROCESS_EXIT, MonitorSeverity.ERROR, "Terminated by signal ${info.status}")
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> Triple(MonitorCategory.PROCESS_EXIT, MonitorSeverity.WARNING, "Stopped for excessive resource usage")
                    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> Triple(MonitorCategory.PROCESS_EXIT, MonitorSeverity.ERROR, "Process initialization failure")
                    else -> continue
                }
                val desc = info.description?.takeIf { it.isNotBlank() } ?: label
                c.record(
                    source = "ApplicationExitInfo",
                    message = "$label: $desc",
                    severity = sev,
                    category = cat,
                    context = mapOf(
                        "process" to info.processName,
                        "pid" to info.pid.toString(),
                        "pssMb" to (info.pss / 1024).toString(),
                        "rssMb" to (info.rss / 1024).toString(),
                        "reasonCode" to info.reason.toString()
                    ),
                    timestampMs = info.timestamp,
                    isPreservedCrash = cat == MonitorCategory.CRASH || cat == MonitorCategory.ANR
                )
            }
            if (newest > sinceMs) p.lastExitCheckMs = newest
        }
    }

    // ------------------------------------------------------------------------------------------------ public hooks

    /** Synchronous crash hook called from [CrashHandler] before terminating the process. */
    fun recordCrashSync(context: Context, thread: Thread, error: Throwable, reportText: String? = null) {
        runCatching {
            val s = storage ?: MonitorStorage(File(context.filesDir, "monitor"))
            val c = collector ?: MonitorEventCollector(
                storage = s,
                packageName = context.packageName,
                appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
            )
            val crumbs = runCatching { CrashBreadcrumbs.lines().joinToString(" | ") }.getOrDefault("")
            c.recordCrashSync(
                source = "CrashHandler",
                message = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName,
                exceptionType = error.javaClass.name,
                stackTrace = reportText ?: error.stackTraceToString(),
                context = buildMap {
                    put("thread", thread.name)
                    put("foreground", CrashBreadcrumbs.isInForeground.toString())
                    CrashBreadcrumbs.chatAgent?.let { put("agent", it) }
                    if (crumbs.isNotBlank()) put("breadcrumbs", crumbs.take(400))
                }
            )
        }
    }

    @Suppress("DEPRECATION")
    fun recordMemoryPressure(level: Int) {
        val now = System.currentTimeMillis()
        if (now - lastMemoryEventMs < MEMORY_THROTTLE_MS) return
        val (severity, label) = when {
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> MonitorSeverity.CRITICAL to "TRIM_MEMORY_RUNNING_CRITICAL"
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> MonitorSeverity.WARNING to "TRIM_MEMORY_COMPLETE"
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> MonitorSeverity.WARNING to "TRIM_MEMORY_RUNNING_LOW"
            else -> return
        }
        lastMemoryEventMs = now
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        enqueueEvent(
            source = "AntiGemApplication",
            message = "Memory pressure ($label): heap ${usedMb} MB / ${maxMb} MB",
            severity = severity,
            category = MonitorCategory.MEMORY,
            context = mapOf("trimLevel" to level.toString(), "heapUsedMb" to usedMb.toString(), "heapMaxMb" to maxMb.toString())
        )
    }

    fun recordIoLag(lagMs: Long, activeThreads: Int, blockedThreads: List<String>) {
        val now = System.currentTimeMillis()
        if (now - lastIoLagEventMs < IO_LAG_THROTTLE_MS) return
        lastIoLagEventMs = now
        enqueueEvent(
            source = "AntiGemLiveDiagnostics",
            message = "Dispatcher IO lag spike: ${lagMs} ms ($activeThreads JVM threads)",
            severity = if (lagMs > 500) MonitorSeverity.ERROR else MonitorSeverity.WARNING,
            category = MonitorCategory.IO_LAG,
            context = mapOf(
                "lagMs" to lagMs.toString(),
                "threads" to activeThreads.toString(),
                "blocked" to blockedThreads.take(3).joinToString("; ")
            )
        )
    }

    fun recordAgentFailure(
        source: String,
        message: String,
        throwable: Throwable? = null,
        context: Map<String, String> = emptyMap()
    ) {
        enqueueEvent(
            source = source,
            message = message,
            severity = MonitorSeverity.ERROR,
            category = MonitorCategory.AGENT,
            exceptionType = throwable?.javaClass?.name,
            stackTrace = throwable?.stackTraceToString(),
            context = context
        )
    }

    fun recordApiError(
        source: String,
        code: Int,
        message: String,
        path: String = "",
        throwable: Throwable? = null,
        isTimeout: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        if (now - lastApiErrorMs < API_THROTTLE_MS) return
        lastApiErrorMs = now
        enqueueEvent(
            source = source,
            message = if (code > 0) "HTTP $code: $message" else message,
            severity = if (code in listOf(401, 403) || code >= 500) MonitorSeverity.ERROR else MonitorSeverity.WARNING,
            category = if (isTimeout) MonitorCategory.TIMEOUT else MonitorCategory.API,
            exceptionType = throwable?.javaClass?.name,
            stackTrace = throwable?.stackTraceToString(),
            context = buildMap {
                if (code > 0) put("httpCode", code.toString())
                if (path.isNotBlank()) put("path", path.take(120))
            }
        )
    }

    fun recordVoiceFailure(
        source: String,
        message: String,
        cause: Throwable? = null,
        context: Map<String, String> = emptyMap()
    ) {
        enqueueEvent(
            source = source,
            message = message,
            severity = MonitorSeverity.ERROR,
            category = MonitorCategory.VOICE,
            exceptionType = cause?.javaClass?.name,
            stackTrace = cause?.stackTraceToString(),
            context = context
        )
    }

    fun recordAutomationFailure(
        source: String,
        message: String,
        cause: Throwable? = null,
        context: Map<String, String> = emptyMap()
    ) {
        enqueueEvent(
            source = source,
            message = message,
            severity = MonitorSeverity.ERROR,
            category = MonitorCategory.AUTOMATION,
            exceptionType = cause?.javaClass?.name,
            stackTrace = cause?.stackTraceToString(),
            context = context
        )
    }

    fun recordServiceFailure(
        source: String,
        message: String,
        cause: Throwable? = null,
        context: Map<String, String> = emptyMap()
    ) {
        enqueueEvent(
            source = source,
            message = message,
            severity = MonitorSeverity.ERROR,
            category = MonitorCategory.BACKGROUND_SERVICE,
            exceptionType = cause?.javaClass?.name,
            stackTrace = cause?.stackTraceToString(),
            context = context
        )
    }

    fun recordDiagnosticsFinding(source: String, title: String, detail: String, isSevere: Boolean) {
        enqueueEvent(
            source = source,
            message = if (detail.isNotBlank()) "$title — $detail" else title,
            severity = if (isSevere) MonitorSeverity.ERROR else MonitorSeverity.WARNING,
            category = MonitorCategory.DIAGNOSTICS
        )
    }

    fun recordLogError(source: String, line: String) {
        enqueueEvent(
            source = source,
            message = line.take(500),
            severity = MonitorSeverity.ERROR,
            category = MonitorCategory.DIAGNOSTICS
        )
    }

    private fun enqueueEvent(
        source: String,
        message: String,
        severity: MonitorSeverity,
        category: MonitorCategory,
        exceptionType: String? = null,
        stackTrace: String? = null,
        context: Map<String, String> = emptyMap()
    ) {
        val c = collector ?: return
        scope.launch {
            runCatching {
                c.record(
                    source = source,
                    message = message,
                    severity = severity,
                    category = category,
                    exceptionType = exceptionType,
                    stackTrace = stackTrace,
                    context = context
                )
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ controls

    fun setEnabled(value: Boolean) {
        val p = prefs ?: return
        p.setEnabled(value)
        _enabled.value = value
        collector?.updateLifecycle(value, p.paused.value, p.retentionPolicy())
        _lastStatusMessage.value = if (value) "Monitoring enabled" else "Monitoring turned off"
    }

    fun setPaused(value: Boolean) {
        val p = prefs ?: return
        p.setPaused(value)
        _paused.value = value
        collector?.updateLifecycle(p.enabled.value, value, p.retentionPolicy())
        _lastStatusMessage.value = if (value) "Monitoring paused" else "Monitoring resumed"
    }

    fun setAiConsent(value: Boolean) {
        val p = prefs ?: return
        p.setAiConsentGiven(value)
        _aiConsent.value = value
        _lastStatusMessage.value = if (value) "External AI diagnostic consent enabled" else "Local rule-only analysis active"
    }

    fun setRetention(maxEvents: Int, maxDays: Int) {
        val p = prefs ?: return
        p.setRetention(maxEvents, maxDays)
        _maxEvents.value = p.maxEvents.value
        _maxDays.value = p.maxDays.value
        collector?.updateLifecycle(p.enabled.value, p.paused.value, p.retentionPolicy())
        scope.launch { collector?.applyRetention() }
    }

    fun runHealthCheckNow() {
        val ctx = appContext ?: return
        val p = prefs ?: return
        val c = collector ?: return
        scope.launch {
            _lastStatusMessage.value = "Running health check…"
            runCatching { transport?.refreshConfig() }
            transport?.let { tr ->
                _aiModelLabel.value = if (tr.isConfigured) tr.label else "Rule Engine (no custom AI configured)"
            }
            collectHistoricalProcessExits(ctx, p, c)
            c.applyRetention()
            val now = System.currentTimeMillis()
            p.lastSuccessfulCheckMs = now
            c.markSuccessfulCheck(now)
            _lastStatusMessage.value = "Health check completed (${MonitorTime.formatCompact(now)})"
        }
    }

    fun analyzePendingNow(force: Boolean = false) {
        val an = analyzer ?: return
        scope.launch {
            _lastStatusMessage.value = "Analyzing events…"
            runCatching { transport?.refreshConfig() }
            transport?.let { tr ->
                _aiModelLabel.value = if (tr.isConfigured) tr.label else "Rule Engine (no custom AI configured)"
            }
            val outcome = an.analyzePending(forceIgnoreRateLimit = force)
            _lastStatusMessage.value = outcome.message
        }
    }

    fun clearHistory() {
        scope.launch {
            collector?.clearAll()
            _lastStatusMessage.value = "Monitor history cleared"
        }
    }

    fun exportTxt(): String = storage?.exportTxt(_events.value, _findings.value).orEmpty()
    fun exportJson(): String = storage?.exportJson(_events.value, _findings.value).orEmpty()
    fun storageSizeBytes(): Long = storage?.eventsFileSizeBytes() ?: 0L

    internal suspend fun runMaintenanceFromWorker(context: Context) {
        val p = prefs ?: MonitorPreferences(context)
        val c = collector ?: return
        collectHistoricalProcessExits(context, p, c)
        c.applyRetention()
        val now = System.currentTimeMillis()
        p.lastSuccessfulCheckMs = now
        c.markSuccessfulCheck(now)
        if (p.enabled.value && !p.paused.value) {
            runCatching { transport?.refreshConfig() }
            analyzer?.analyzePending(forceIgnoreRateLimit = false)
        }
    }

    private fun scheduleMaintenance(context: Context) {
        runCatching {
            val req = PeriodicWorkRequestBuilder<MonitorMaintenanceWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }
}

/**
 * Lightweight periodic maintenance worker (retention pruning, exit reason checks, queued AI retries).
 */
class MonitorMaintenanceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return runCatching {
            ReetMonitorController.runMaintenanceFromWorker(applicationContext)
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }
}
