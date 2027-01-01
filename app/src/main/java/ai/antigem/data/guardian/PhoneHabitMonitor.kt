package ai.antigem.data.guardian

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Serializable
data class AppUsageEntry(
    val packageName: String,
    val appLabel: String,
    val category: String,
    val totalTimeMs: Long,
    val minutes: Int,
    val launchCount: Int = 0
)

@Serializable
data class CategoryUsageEntry(
    val category: String,
    val totalTimeMs: Long,
    val minutes: Int,
    val sharePercent: Int
)

@Serializable
data class DailyHabitSnapshot(
    val dateKey: String = PhoneHabitMonitor.todayDateKey(),
    val updatedAtMs: Long = 0L,
    val totalScreenTimeMs: Long = 0L,
    val topApps: List<AppUsageEntry> = emptyList(),
    val categoryBreakdown: List<CategoryUsageEntry> = emptyList(),
    val hourlyUsageMinutes: List<Int> = List(24) { 0 },
    val unlockCount: Int = 0,
    val sessionCount: Int = 0,
    val hasPermission: Boolean = false
)

/**
 * Privacy-respecting local phone habit monitor backed exclusively by Android's official
 * [UsageStatsManager]. Always checks [AppOpsManager.OPSTR_GET_USAGE_STATS] before querying
 * and never attempts to bypass system permissions.
 *
 * Daily snapshots are persisted as JSON under `filesDir/guardian/habits/<yyyy-MM-dd>.json`.
 */
class PhoneHabitMonitor(private val context: Context) {

    private val appContext = context.applicationContext
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val labelCache = HashMap<String, Pair<String, String>>() // pkg -> (label, category)

    private val _hasPermission = MutableStateFlow(hasUsageAccess(appContext))
    val hasPermission: StateFlow<Boolean> = _hasPermission.asStateFlow()

    private val _snapshot = MutableStateFlow(
        loadSnapshot(todayDateKey()) ?: DailyHabitSnapshot(hasPermission = _hasPermission.value)
    )
    val snapshot: StateFlow<DailyHabitSnapshot> = _snapshot.asStateFlow()

    private val _history = MutableStateFlow<List<DailyHabitSnapshot>>(emptyList())
    val history: StateFlow<List<DailyHabitSnapshot>> = _history.asStateFlow()

    fun habitsDir(): File = File(appContext.filesDir, "guardian/habits").apply { mkdirs() }

    fun hasUsageAccess(): Boolean {
        val granted = hasUsageAccess(appContext)
        _hasPermission.value = granted
        return granted
    }

    fun usageAccessSettingsIntent(): Intent = companionUsageAccessIntent(appContext)

    /**
     * Queries today's usage stats and events, persists the snapshot, and updates StateFlows.
     * Safe to call even when Usage Access is not granted (returns empty snapshot with `hasPermission = false`).
     */
    suspend fun refreshToday(topLimit: Int = 12): DailyHabitSnapshot = withContext(Dispatchers.IO) {
        val granted = hasUsageAccess(appContext)
        _hasPermission.value = granted
        val today = todayDateKey()
        if (!granted) {
            val empty = DailyHabitSnapshot(
                dateKey = today,
                updatedAtMs = System.currentTimeMillis(),
                hasPermission = false
            )
            _snapshot.value = empty
            return@withContext empty
        }

        val usm = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return@withContext DailyHabitSnapshot(
                dateKey = today,
                updatedAtMs = System.currentTimeMillis(),
                hasPermission = false
            )

        val now = System.currentTimeMillis()
        val startOfDay = startOfDayMs(now)

        val result = runCatching {
            buildSnapshot(usm, today, startOfDay, now, topLimit)
        }.getOrElse {
            DailyHabitSnapshot(
                dateKey = today,
                updatedAtMs = now,
                hasPermission = hasUsageAccess(appContext)
            )
        }

        saveSnapshot(result)
        _snapshot.value = result
        _history.value = loadRecentSnapshots(7)
        result
    }

    /**
     * Returns the most recently resumed foreground app package within [windowMs],
     * or `null` when Usage Access is not granted or no event is available.
     */
    fun getForegroundPackageNow(windowMs: Long = 120_000L): String? {
        if (!hasUsageAccess(appContext)) return null
        val usm = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        return runCatching {
            val end = System.currentTimeMillis()
            val start = (end - windowMs).coerceAtLeast(0L)
            val events = usm.queryEvents(start, end)
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            var latestTs = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (isResumedEvent(event.eventType) && event.timeStamp >= latestTs) {
                    latestTs = event.timeStamp
                    latestPkg = event.packageName
                }
            }
            latestPkg
        }.getOrNull()
    }

    fun loadSnapshot(dateKey: String): DailyHabitSnapshot? = runCatching {
        val file = File(habitsDir(), "$dateKey.json")
        if (!file.isFile) return null
        json.decodeFromString<DailyHabitSnapshot>(file.readText(Charsets.UTF_8))
    }.getOrNull()

    fun loadRecentSnapshots(days: Int = 7): List<DailyHabitSnapshot> {
        val dir = habitsDir()
        val files = dir.listFiles { f -> f.isFile && f.extension == "json" }
            ?.sortedByDescending { it.nameWithoutExtension }
            ?.take(days.coerceAtLeast(1))
            ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching {
                json.decodeFromString<DailyHabitSnapshot>(file.readText(Charsets.UTF_8))
            }.getOrNull()
        }
    }

    private fun saveSnapshot(snapshot: DailyHabitSnapshot) {
        runCatching {
            val dir = habitsDir()
            val target = File(dir, "${snapshot.dateKey}.json")
            val tmp = File(dir, "${snapshot.dateKey}.json.tmp")
            tmp.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
            pruneOldSnapshots(dir, keepDays = 60)
        }
    }

    private fun pruneOldSnapshots(dir: File, keepDays: Int) {
        val files = dir.listFiles { f -> f.isFile && f.extension == "json" }
            ?.sortedByDescending { it.nameWithoutExtension }
            ?: return
        files.drop(keepDays).forEach { runCatching { it.delete() } }
    }

    private fun buildSnapshot(
        usm: UsageStatsManager,
        dateKey: String,
        startOfDay: Long,
        now: Long,
        topLimit: Int
    ): DailyHabitSnapshot {
        val appTimeFromEvents = HashMap<String, Long>()
        val launchCounts = HashMap<String, Int>()
        val hourlyMs = LongArray(24)

        var unlockCount = 0
        var sessionCount = 0
        var lastResumePkg: String? = null
        var lastResumeTime = 0L
        var lastScreenInteractive = false

        val events = usm.queryEvents(startOfDay, now)
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName
            val ts = event.timeStamp
            val type = event.eventType

            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && type == UsageEvents.Event.KEYGUARD_HIDDEN -> {
                    unlockCount++
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && type == UsageEvents.Event.SCREEN_INTERACTIVE -> {
                    sessionCount++
                    lastScreenInteractive = true
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && type == UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                    if (lastResumePkg != null && lastResumeTime in startOfDay..ts) {
                        addInterval(lastResumePkg, lastResumeTime, ts, startOfDay, appTimeFromEvents, hourlyMs)
                    }
                    lastResumePkg = null
                    lastResumeTime = 0L
                    lastScreenInteractive = false
                }
                isResumedEvent(type) && !pkg.isNullOrBlank() -> {
                    if (lastResumePkg != null && lastResumePkg != pkg && lastResumeTime in startOfDay..ts) {
                        addInterval(lastResumePkg, lastResumeTime, ts, startOfDay, appTimeFromEvents, hourlyMs)
                    }
                    if (lastResumePkg != pkg) {
                        launchCounts[pkg] = (launchCounts[pkg] ?: 0) + 1
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O && !lastScreenInteractive) {
                            sessionCount++
                            lastScreenInteractive = true
                        }
                    }
                    lastResumePkg = pkg
                    lastResumeTime = ts
                }
                isPausedEvent(type) && pkg == lastResumePkg && lastResumeTime in startOfDay..ts -> {
                    addInterval(pkg, lastResumeTime, ts, startOfDay, appTimeFromEvents, hourlyMs)
                    lastResumePkg = null
                    lastResumeTime = 0L
                }
            }
        }

        // Fallback unlock estimate on Android 7.x/8.0 where KEYGUARD_HIDDEN is unavailable.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P && unlockCount == 0 && sessionCount > 0) {
            unlockCount = sessionCount
        }
        // Fallback session estimate if screen events weren't emitted by OEM firmware.
        if (sessionCount == 0 && launchCounts.isNotEmpty()) {
            sessionCount = launchCounts.values.sum()
        }

        // Merge with queryUsageStats(INTERVAL_DAILY) so totals stay accurate if early events rolled off.
        val statsMap = HashMap<String, Long>()
        runCatching {
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startOfDay, now)
            for (item in stats.orEmpty()) {
                val pkg = item.packageName ?: continue
                if (item.totalTimeInForeground <= 0L) continue
                // Only include intervals overlapping today.
                if (item.lastTimeUsed < startOfDay) continue
                val existing = statsMap[pkg] ?: 0L
                statsMap[pkg] = maxOf(existing, item.totalTimeInForeground)
            }
        }

        val mergedAppTime = HashMap<String, Long>()
        val allPackages = HashSet<String>().apply {
            addAll(appTimeFromEvents.keys)
            addAll(statsMap.keys)
        }
        for (pkg in allPackages) {
            if (isSystemNoisePackage(pkg)) continue
            val eventMs = appTimeFromEvents[pkg] ?: 0L
            // Prefer exact same-day event durations when available; fall back to UsageStats daily aggregate.
            val duration = if (eventMs > 0L) eventMs else (statsMap[pkg] ?: 0L)
            if (duration >= 10_000L) {
                mergedAppTime[pkg] = duration
            }
        }

        val totalMs = mergedAppTime.values.sum()
        val entries = mergedAppTime.entries
            .sortedByDescending { it.value }
            .map { (pkg, ms) ->
                val (label, category) = resolveAppInfo(pkg)
                AppUsageEntry(
                    packageName = pkg,
                    appLabel = label,
                    category = category,
                    totalTimeMs = ms,
                    minutes = (ms / 60_000L).toInt(),
                    launchCount = launchCounts[pkg] ?: 0
                )
            }

        val categoryTotals = HashMap<String, Long>()
        for (entry in entries) {
            categoryTotals[entry.category] = (categoryTotals[entry.category] ?: 0L) + entry.totalTimeMs
        }
        val categories = categoryTotals.entries
            .sortedByDescending { it.value }
            .map { (cat, ms) ->
                val share = if (totalMs > 0L) ((ms * 100L) / totalMs).toInt().coerceIn(0, 100) else 0
                CategoryUsageEntry(
                    category = cat,
                    totalTimeMs = ms,
                    minutes = (ms / 60_000L).toInt(),
                    sharePercent = share
                )
            }

        val hourlyMinutes = hourlyMs.map { (it / 60_000L).toInt().coerceIn(0, 60) }

        return DailyHabitSnapshot(
            dateKey = dateKey,
            updatedAtMs = now,
            totalScreenTimeMs = totalMs,
            topApps = entries.take(topLimit),
            categoryBreakdown = categories,
            hourlyUsageMinutes = hourlyMinutes,
            unlockCount = unlockCount,
            sessionCount = sessionCount,
            hasPermission = true
        )
    }

    private fun addInterval(
        pkg: String,
        startMs: Long,
        endMs: Long,
        dayStartMs: Long,
        appTotals: MutableMap<String, Long>,
        hourlyMs: LongArray
    ) {
        val duration = endMs - startMs
        // Ignore obviously corrupt or overnight-stuck spans (> 6 hours in a single session).
        if (duration <= 0L || duration > 6 * 3_600_000L) return
        if (isSystemNoisePackage(pkg)) return
        appTotals[pkg] = (appTotals[pkg] ?: 0L) + duration

        var cursor = startMs.coerceAtLeast(dayStartMs)
        val cal = Calendar.getInstance()
        while (cursor < endMs) {
            cal.timeInMillis = cursor
            val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            cal.set(Calendar.MINUTE, 59)
            cal.set(Calendar.SECOND, 59)
            cal.set(Calendar.MILLISECOND, 999)
            val sliceEnd = minOf(endMs, cal.timeInMillis + 1L)
            hourlyMs[hour] += (sliceEnd - cursor).coerceAtLeast(0L)
            cursor = sliceEnd
        }
    }

    private fun isResumedEvent(type: Int): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            type == UsageEvents.Event.ACTIVITY_RESUMED
        } else {
            @Suppress("DEPRECATION")
            type == UsageEvents.Event.MOVE_TO_FOREGROUND
        }
    }

    private fun isPausedEvent(type: Int): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            type == UsageEvents.Event.ACTIVITY_PAUSED
        } else {
            @Suppress("DEPRECATION")
            type == UsageEvents.Event.MOVE_TO_BACKGROUND
        }
    }

    private fun isSystemNoisePackage(pkg: String): Boolean {
        val lower = pkg.lowercase(Locale.US)
        return lower == "android" ||
            lower == "com.android.systemui" ||
            lower.contains("launcher") && !lower.contains("game") ||
            lower == "com.google.android.inputmethod.latin" ||
            lower == "com.android.settings.intelligence"
    }

    private fun resolveAppInfo(pkg: String): Pair<String, String> {
        labelCache[pkg]?.let { return it }
        val pm = appContext.packageManager
        val info = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
        }.getOrNull()

        val label = info?.let {
            runCatching { pm.getApplicationLabel(it).toString() }.getOrNull()
        }?.takeIf { it.isNotBlank() } ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }

        val category = classifyCategory(pkg, info)
        val pair = label to category
        labelCache[pkg] = pair
        return pair
    }

    private fun classifyCategory(pkg: String, info: ApplicationInfo?): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && info != null) {
            when (info.category) {
                ApplicationInfo.CATEGORY_GAME -> return "Games"
                ApplicationInfo.CATEGORY_SOCIAL -> return "Social"
                ApplicationInfo.CATEGORY_VIDEO -> return "Video"
                ApplicationInfo.CATEGORY_AUDIO -> return "Audio"
                ApplicationInfo.CATEGORY_IMAGE -> return "Media"
                ApplicationInfo.CATEGORY_NEWS -> return "News"
                ApplicationInfo.CATEGORY_MAPS -> return "Maps"
                ApplicationInfo.CATEGORY_PRODUCTIVITY -> return "Productivity"
            }
        }
        val lower = pkg.lowercase(Locale.US)
        return when {
            lower == appContext.packageName.lowercase(Locale.US) -> "Productivity"
            listOf("whatsapp", "instagram", "telegram", "facebook", "snapchat", "twitter", "x.android", "reddit", "discord", "linkedin").any { lower.contains(it) } -> "Social"
            listOf("youtube", "netflix", "prime", "hotstar", "twitch", "vlc", "mxtech").any { lower.contains(it) } -> "Video"
            listOf("spotify", "music", "audio", "podcast", "gaana", "jiosaavn").any { lower.contains(it) } -> "Audio"
            listOf("chrome", "firefox", "brave", "opera", "browser", "edge").any { lower.contains(it) } -> "Browser"
            listOf("docs", "sheets", "notion", "slack", "gmail", "outlook", "calendar", "office", "code", "termux", "github").any { lower.contains(it) } -> "Productivity"
            listOf("game", "pubg", "bgmi", "minecraft", "supercell", "roblox").any { lower.contains(it) } -> "Games"
            listOf("maps", "uber", "ola", "zomato", "swiggy", "amazon", "flipkart").any { lower.contains(it) } -> "Utility"
            else -> "Other"
        }
    }

    companion object {
        fun hasUsageAccess(context: Context): Boolean = runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)

        fun companionUsageAccessIntent(context: Context): Intent =
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

        fun openUsageAccessSettings(context: Context): Boolean {
            return runCatching {
                context.startActivity(companionUsageAccessIntent(context))
                true
            }.getOrElse {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    )
                    true
                }.getOrDefault(false)
            }
        }

        fun todayDateKey(nowMs: Long = System.currentTimeMillis()): String =
            SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))

        fun startOfDayMs(nowMs: Long = System.currentTimeMillis()): Long {
            val cal = Calendar.getInstance()
            cal.timeInMillis = nowMs
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            return cal.timeInMillis
        }

        fun formatDuration(ms: Long): String {
            if (ms < 60_000L) return if (ms <= 0L) "0m" else "<1m"
            val totalMinutes = ms / 60_000L
            val hours = totalMinutes / 60L
            val minutes = totalMinutes % 60L
            return when {
                hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
                hours > 0L -> "${hours}h"
                else -> "${minutes}m"
            }
        }
    }
}
