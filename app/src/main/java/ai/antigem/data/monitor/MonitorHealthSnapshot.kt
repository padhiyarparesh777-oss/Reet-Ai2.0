package ai.antigem.data.monitor

import kotlinx.serialization.Serializable

@Serializable
enum class MonitorHealthLevel(val label: String) {
    HEALTHY("Healthy"),
    DEGRADED("Degraded"),
    CRITICAL("Critical"),
    PAUSED("Paused"),
    DISABLED("Disabled")
}

/**
 * Snapshot of overall application monitoring health computed from persisted events and lifecycle state.
 */
@Serializable
data class MonitorHealthSnapshot(
    val level: MonitorHealthLevel = MonitorHealthLevel.HEALTHY,
    val score: Int = 100,
    val summary: String = "No issues detected",
    val totalEvents: Int = 0,
    val criticalCount: Int = 0,
    val errorCount: Int = 0,
    val warningCount: Int = 0,
    val activeIssues24h: Int = 0,
    val startedAtMs: Long = 0L,
    val uptimeMs: Long = 0L,
    val lastSuccessfulCheckMs: Long = 0L,
    val lastErrorAtMs: Long? = null,
    val topCategories: List<String> = emptyList(),
    val isMonitoringActive: Boolean = true
)
