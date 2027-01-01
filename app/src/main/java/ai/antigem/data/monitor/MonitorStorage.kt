package ai.antigem.data.monitor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * Persistent local JSONL storage for monitoring events and AI findings.
 * Supports atomic rewrites, crash-safe synchronous appends, corrupt-line recovery, and clean exports.
 * Works on both Android (`filesDir/monitor`) and pure JVM unit tests (temp dirs).
 */
class MonitorStorage(private val dir: File) {
    private val eventsFile = File(dir, "events.jsonl")
    private val findingsFile = File(dir, "ai_findings.jsonl")
    private val mutex = Mutex()
    private val syncLock = Any()

    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = false
    }

    private val prettyJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    init {
        runCatching { dir.mkdirs() }
    }

    suspend fun loadEvents(): List<MonitorEvent> = withContext(Dispatchers.IO) {
        mutex.withLock { readJsonl(eventsFile) { json.decodeFromString<MonitorEvent>(it) } }
    }

    suspend fun loadFindings(): List<MonitorAiFinding> = withContext(Dispatchers.IO) {
        mutex.withLock { readJsonl(findingsFile) { json.decodeFromString<MonitorAiFinding>(it) } }
    }

    /**
     * Crash-safe synchronous append used by [ai.antigem.crash.CrashHandler] before the process exits.
     */
    fun appendEventSync(event: MonitorEvent): Boolean = synchronized(syncLock) {
        runCatching {
            dir.mkdirs()
            val line = json.encodeToString(event) + "\n"
            FileOutputStream(eventsFile, true).use { fos ->
                fos.write(line.toByteArray(Charsets.UTF_8))
                fos.fd.sync()
            }
            true
        }.getOrDefault(false)
    }

    suspend fun appendEvent(event: MonitorEvent) = withContext(Dispatchers.IO) {
        mutex.withLock {
            synchronized(syncLock) {
                dir.mkdirs()
                val line = json.encodeToString(event) + "\n"
                FileOutputStream(eventsFile, true).use { fos ->
                    fos.write(line.toByteArray(Charsets.UTF_8))
                    fos.flush()
                }
            }
        }
    }

    suspend fun writeAllEvents(events: List<MonitorEvent>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            synchronized(syncLock) {
                writeJsonlAtomic(eventsFile, events.map { json.encodeToString(it) })
            }
        }
    }

    suspend fun writeAllFindings(findings: List<MonitorAiFinding>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            synchronized(syncLock) {
                writeJsonlAtomic(findingsFile, findings.map { json.encodeToString(it) })
            }
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            synchronized(syncLock) {
                runCatching { if (eventsFile.exists()) eventsFile.delete() }
                runCatching { if (findingsFile.exists()) findingsFile.delete() }
            }
        }
    }

    fun eventsFileSizeBytes(): Long = if (eventsFile.exists()) eventsFile.length() else 0L

    fun exportTxt(events: List<MonitorEvent>, findings: List<MonitorAiFinding>): String = buildString {
        appendLine("Reet AI Monitor Report")
        appendLine("Generated: ${MonitorTime.formatIso(System.currentTimeMillis())}")
        appendLine("Total events: ${events.size}")
        appendLine("Analysis findings: ${findings.size}")
        appendLine()
        if (findings.isNotEmpty()) {
            appendLine("=== ANALYSIS FINDINGS ===")
            findings.forEach { f ->
                appendLine("[${f.providerLabel}] ${f.title} (confidence: ${(f.confidence * 100).toInt()}%)")
                appendLine("  Root cause: ${f.rootCause}")
                appendLine("  Explanation: ${f.explanation}")
                appendLine("  Solution: ${f.suggestedSolution}")
                appendLine("  Supporting event IDs: ${f.supportingEventIds.joinToString(", ")}")
                appendLine()
            }
        }
        appendLine("=== EVENTS (OLDEST FIRST) ===")
        events.sortedBy { it.timestampMs }.forEach { e ->
            appendLine("[${e.timestampIso}] [${e.severity.name}] [${e.category.name}] ${e.source} (x${e.occurrences})")
            appendLine("  ID: ${e.id}")
            appendLine("  Message: ${e.message}")
            e.exceptionType?.let { appendLine("  Exception: $it") }
            if (e.context.isNotEmpty()) {
                appendLine("  Context: ${e.context.entries.joinToString(" | ") { "${it.key}=${it.value}" }}")
            }
            e.stackTrace?.takeIf { it.isNotBlank() }?.let {
                appendLine("  Stack trace:")
                it.lines().forEach { line -> appendLine("    $line") }
            }
            appendLine("  AI status: ${e.aiStatus.label}")
            appendLine()
        }
    }

    fun exportJson(events: List<MonitorEvent>, findings: List<MonitorAiFinding>): String {
        val export = MonitorExportBundle(
            generatedAt = MonitorTime.formatIso(System.currentTimeMillis()),
            events = events.sortedBy { it.timestampMs },
            findings = findings.sortedByDescending { it.createdAtMs }
        )
        return prettyJson.encodeToString(export)
    }

    private fun <T> readJsonl(file: File, decode: (String) -> T): List<T> = synchronized(syncLock) {
        if (!file.exists()) return emptyList()
        val out = ArrayList<T>()
        runCatching {
            file.useLines(Charsets.UTF_8) { lines ->
                for (raw in lines) {
                    val line = raw.trim()
                    if (line.isEmpty()) continue
                    runCatching { out.add(decode(line)) }
                }
            }
        }
        return out
    }

    private fun writeJsonlAtomic(target: File, lines: List<String>) {
        dir.mkdirs()
        val tmp = File(dir, "${target.name}.tmp")
        FileOutputStream(tmp, false).use { fos ->
            val bw = fos.bufferedWriter(Charsets.UTF_8)
            for (line in lines) {
                bw.write(line)
                bw.newLine()
            }
            bw.flush()
            fos.fd.sync()
        }
        if (target.exists() && !tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        } else if (!target.exists() && !tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }
}

@kotlinx.serialization.Serializable
private data class MonitorExportBundle(
    val generatedAt: String,
    val events: List<MonitorEvent>,
    val findings: List<MonitorAiFinding>
)
