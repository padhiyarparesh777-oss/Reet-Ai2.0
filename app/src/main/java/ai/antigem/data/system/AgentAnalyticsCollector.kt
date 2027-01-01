package ai.antigem.data.system

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Local, on-device telemetry for the AI agents (AGY, Claude Code, OpenCode, Codex, DSH).
 *
 * Events are appended as one JSON object per line to `filesDir/analytics/events.jsonl`:
 * - turn: `{"kind":"turn","ts":...,"agent":"claude","ok":true,"latency_ms":1234,"tokens":842,"error":"..."}`
 * - recovery: `{"kind":"recovery","ts":...,"agent":"agy","recovered":true,"note":"..."}`
 *
 * [snapshot] aggregates today's and the last 7 days' rollups (turns, successes/errors, success rate, average
 * latency, estimated tokens, auto-recovery events) plus a daily breakdown and recent recovery history.
 */
object AgentAnalyticsCollector {
    const val EVENTS_FILE_NAME = "events.jsonl"
    private const val DIR_NAME = "analytics"
    private const val TAG = "AgentAnalytics"
    private const val MAX_FILE_BYTES = 4L * 1024 * 1024
    private const val MAX_RETAINED_LINES = 5_000
    private const val MAX_RECENT_RECOVERIES = 25

    private val lock = Any()

    enum class AgentName(val id: String, val displayName: String) {
        AGY("agy", "AGY"),
        CLAUDE("claude", "Claude"),
        OPENCODE("opencode", "OpenCode"),
        CODEX("codex", "Codex"),
        DSH("dsh", "DSH");

        companion object {
            fun from(raw: String?): AgentName? {
                val v = raw?.trim()?.lowercase(Locale.US).orEmpty()
                if (v.isEmpty()) return null
                entries.firstOrNull {
                    it.id == v || it.name.lowercase(Locale.US) == v || it.displayName.lowercase(Locale.US) == v
                }?.let { return it }
                return when {
                    v.contains("antigravity") || v.contains("agy") || v == "gemini" -> AGY
                    v.contains("claude") -> CLAUDE
                    v.contains("opencode") || v == "oc" -> OPENCODE
                    v.contains("codex") -> CODEX
                    v.contains("dsh") || v.contains("deepseek") -> DSH
                    else -> null
                }
            }

            fun displayNameOf(agentId: String): String =
                entries.firstOrNull { it.id == agentId }?.displayName ?: agentId
        }
    }

    data class AgentStats(
        val agent: String,
        val displayName: String,
        val turns: Int = 0,
        val successes: Int = 0,
        val errors: Int = 0,
        val avgLatencyMs: Long = 0L,
        val estimatedTokens: Long = 0L,
        val recoveries: Int = 0,
        val recoverySuccesses: Int = 0
    ) {
        val successRate: Float get() = if (turns <= 0) 0f else successes.toFloat() / turns
    }

    data class DailyRollup(
        val day: String,
        val turns: Int = 0,
        val successes: Int = 0,
        val errors: Int = 0,
        val avgLatencyMs: Long = 0L,
        val estimatedTokens: Long = 0L,
        val recoveries: Int = 0
    ) {
        val successRate: Float get() = if (turns <= 0) 0f else successes.toFloat() / turns
    }

    data class RecoveryInfo(
        val timestamp: Long,
        val agent: String,
        val displayName: String,
        val success: Boolean,
        val note: String
    )

    data class AnalyticsSnapshot(
        val generatedAt: Long,
        val totalTurnsToday: Int,
        val totalTurnsWeek: Int,
        val totalRecoveriesWeek: Int,
        val successRateToday: Float,
        val successRateWeek: Float,
        val avgLatencyTodayMs: Long,
        val avgLatencyWeekMs: Long,
        val tokensToday: Long,
        val tokensWeek: Long,
        val today: List<AgentStats>,
        val week: List<AgentStats>,
        val allTime: List<AgentStats>,
        val daily: List<DailyRollup>,
        val recentRecoveries: List<RecoveryInfo>,
        val totalEvents: Int
    )

    fun eventsFile(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME)
        return File(dir, EVENTS_FILE_NAME)
    }

    /** Rough token estimate from character count (≈4 chars per token). */
    fun estimateTokens(text: String?): Long = ((text?.length ?: 0) / 4).toLong().coerceAtLeast(0L)

    /** Records one agent turn. Never throws; telemetry failures are logged and ignored. */
    fun recordTurn(
        context: Context,
        agent: String,
        latencyMs: Long,
        success: Boolean,
        tokens: Long = 0L,
        error: String? = null
    ) {
        val agentId = normalizeAgent(agent)
        val event = JSONObject()
            .put("kind", "turn")
            .put("ts", System.currentTimeMillis())
            .put("agent", agentId)
            .put("ok", success)
            .put("latency_ms", latencyMs.coerceAtLeast(0L))
            .put("tokens", tokens.coerceAtLeast(0L))
        if (!error.isNullOrBlank()) event.put("error", error.take(240))
        appendLine(context, event)
    }

    fun recordTurn(
        context: Context,
        agent: AgentName,
        latencyMs: Long,
        success: Boolean,
        tokens: Long = 0L,
        error: String? = null
    ) = recordTurn(context, agent.id, latencyMs, success, tokens, error)

    /** Records an auto-recovery attempt (e.g. a stalled turn retried or a backend reconnected). */
    fun recordRecovery(
        context: Context,
        agent: String,
        success: Boolean,
        note: String = ""
    ) {
        val event = JSONObject()
            .put("kind", "recovery")
            .put("ts", System.currentTimeMillis())
            .put("agent", normalizeAgent(agent))
            .put("recovered", success)
        if (note.isNotBlank()) event.put("note", note.take(240))
        appendLine(context, event)
    }

    fun recordRecovery(context: Context, agent: AgentName, success: Boolean, note: String = "") =
        recordRecovery(context, agent.id, success, note)

    /** Deletes the local analytics log (used by a future clear/export action). */
    fun clearEvents(context: Context) {
        runCatching { synchronized(lock) { eventsFile(context).delete() } }
    }

    /** Reads the JSONL log and aggregates daily/weekly/per-agent statistics. Safe to call from any thread. */
    fun snapshot(context: Context, now: Long = System.currentTimeMillis()): AnalyticsSnapshot {
        val app = context.applicationContext
        val file = eventsFile(app)
        val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val todayKey = dayFormat.format(Date(now))
        val weekDays = buildList {
            val cal = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            repeat(7) {
                add(dayFormat.format(cal.time))
                cal.add(Calendar.DAY_OF_YEAR, -1)
            }
        }.reversed()
        val weekSet = weekDays.toSet()

        val todayAcc = LinkedHashMap<String, Acc>()
        val weekAcc = LinkedHashMap<String, Acc>()
        val allAcc = LinkedHashMap<String, Acc>()
        val dailyAcc = LinkedHashMap<String, Acc>()
        weekDays.forEach { dailyAcc[it] = Acc() }
        val recoveries = ArrayList<RecoveryInfo>()
        var totalEvents = 0

        if (file.isFile) {
            runCatching {
                file.useLines { lines ->
                    for (raw in lines) {
                        val line = raw.trim()
                        if (line.isEmpty()) continue
                        val obj = runCatching { JSONObject(line) }.getOrNull() ?: continue
                        totalEvents++
                        val kind = obj.optString("kind", "turn")
                        val ts = obj.optLong("ts", 0L)
                        val agentId = normalizeAgent(obj.optString("agent", ""))
                        val day = dayFormat.format(Date(ts))
                        val inWeek = day in weekSet
                        val isToday = day == todayKey
                        when (kind) {
                            "recovery" -> {
                                val recovered = obj.optBoolean("recovered", false)
                                val note = obj.optString("note", "")
                                Acc.recordRecovery(allAcc.getOrPut(agentId) { Acc() }, recovered)
                                if (inWeek) Acc.recordRecovery(weekAcc.getOrPut(agentId) { Acc() }, recovered)
                                if (isToday) Acc.recordRecovery(todayAcc.getOrPut(agentId) { Acc() }, recovered)
                                if (inWeek) Acc.recordRecovery(dailyAcc.getOrPut(day) { Acc() }, recovered)
                                recoveries.add(
                                    RecoveryInfo(ts, agentId, AgentName.displayNameOf(agentId), recovered, note)
                                )
                            }
                            else -> {
                                val ok = obj.optBoolean("ok", true)
                                val latency = obj.optLong("latency_ms", 0L).coerceAtLeast(0L)
                                val tokens = obj.optLong("tokens", 0L).coerceAtLeast(0L)
                                Acc.recordTurn(allAcc.getOrPut(agentId) { Acc() }, ok, latency, tokens)
                                if (inWeek) Acc.recordTurn(weekAcc.getOrPut(agentId) { Acc() }, ok, latency, tokens)
                                if (isToday) Acc.recordTurn(todayAcc.getOrPut(agentId) { Acc() }, ok, latency, tokens)
                                if (inWeek) Acc.recordTurn(dailyAcc.getOrPut(day) { Acc() }, ok, latency, tokens)
                            }
                        }
                    }
                }
            }.onFailure { Log.w(TAG, "snapshot: ${it.message}") }
        }

        val order = orderedAgentIds(allAcc.keys + weekAcc.keys + todayAcc.keys)
        val todayStats = order.map { id -> todayAcc[id]?.toStats(id) ?: emptyStats(id) }
        val weekStats = order.map { id -> weekAcc[id]?.toStats(id) ?: emptyStats(id) }
        val allStats = order.map { id -> allAcc[id]?.toStats(id) ?: emptyStats(id) }

        val todayTotal = todayAcc.values.foldTotals()
        val weekTotal = weekAcc.values.foldTotals()
        val daily = weekDays.map { day ->
            val a = dailyAcc[day] ?: Acc()
            DailyRollup(
                day = day,
                turns = a.turns,
                successes = a.successes,
                errors = a.errors,
                avgLatencyMs = a.avgLatency(),
                estimatedTokens = a.tokens,
                recoveries = a.recoveries
            )
        }
        val recentRecoveries = recoveries.sortedByDescending { it.timestamp }.take(MAX_RECENT_RECOVERIES)

        return AnalyticsSnapshot(
            generatedAt = now,
            totalTurnsToday = todayTotal.turns,
            totalTurnsWeek = weekTotal.turns,
            totalRecoveriesWeek = weekTotal.recoveries,
            successRateToday = todayTotal.successRate(),
            successRateWeek = weekTotal.successRate(),
            avgLatencyTodayMs = todayTotal.avgLatency(),
            avgLatencyWeekMs = weekTotal.avgLatency(),
            tokensToday = todayTotal.tokens,
            tokensWeek = weekTotal.tokens,
            today = todayStats,
            week = weekStats,
            allTime = allStats,
            daily = daily,
            recentRecoveries = recentRecoveries,
            totalEvents = totalEvents
        )
    }

    private fun normalizeAgent(raw: String): String {
        val trimmed = raw.trim().lowercase(Locale.US)
        return AgentName.from(trimmed)?.id ?: trimmed.ifEmpty { "unknown" }
    }

    private fun orderedAgentIds(seen: Set<String>): List<String> {
        val base = AgentName.entries.map { it.id }
        return base + seen.filter { it !in base }.sorted()
    }

    private fun emptyStats(id: String) = AgentStats(id, AgentName.displayNameOf(id))

    private fun appendLine(context: Context, event: JSONObject) {
        val file = eventsFile(context)
        try {
            synchronized(lock) {
                file.parentFile?.mkdirs()
                if (file.isFile && file.length() > MAX_FILE_BYTES) {
                    runCatching {
                        val kept = file.readLines().takeLast(MAX_RETAINED_LINES)
                        val tmp = File(file.parentFile, "$EVENTS_FILE_NAME.tmp")
                        tmp.writeText(kept.joinToString("\n", postfix = if (kept.isEmpty()) "" else "\n"))
                        if (!tmp.renameTo(file)) {
                            file.delete()
                            tmp.renameTo(file)
                        }
                    }
                }
                FileOutputStream(file, true).use { fos ->
                    fos.write((event.toString() + "\n").toByteArray(Charsets.UTF_8))
                    fos.flush()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "record: ${e.message}")
        }
    }

    private class Acc {
        var turns = 0
        var successes = 0
        var errors = 0
        var totalLatencyMs = 0L
        var tokens = 0L
        var recoveries = 0
        var recoverySuccesses = 0

        fun avgLatency(): Long = if (turns <= 0) 0L else totalLatencyMs / turns

        fun successRate(): Float = if (turns <= 0) 0f else successes.toFloat() / turns

        fun toStats(id: String) = AgentStats(
            agent = id,
            displayName = AgentName.displayNameOf(id),
            turns = turns,
            successes = successes,
            errors = errors,
            avgLatencyMs = avgLatency(),
            estimatedTokens = tokens,
            recoveries = recoveries,
            recoverySuccesses = recoverySuccesses
        )

        companion object {
            fun recordTurn(acc: Acc, ok: Boolean, latencyMs: Long, tokens: Long) {
                acc.turns++
                if (ok) acc.successes++ else acc.errors++
                acc.totalLatencyMs += latencyMs
                acc.tokens += tokens
            }

            fun recordRecovery(acc: Acc, recovered: Boolean) {
                acc.recoveries++
                if (recovered) acc.recoverySuccesses++
            }
        }
    }

    private fun Collection<Acc>.foldTotals(): Acc {
        val total = Acc()
        for (a in this) {
            total.turns += a.turns
            total.successes += a.successes
            total.errors += a.errors
            total.totalLatencyMs += a.totalLatencyMs
            total.tokens += a.tokens
            total.recoveries += a.recoveries
            total.recoverySuccesses += a.recoverySuccesses
        }
        return total
    }
}
