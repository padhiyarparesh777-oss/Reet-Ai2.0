package ai.antigem.data.smartlife

import ai.antigem.data.andee.brain.NotebookStore
import ai.antigem.data.andee.brain.SceneStore
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** What starts a Smart Life routine. */
enum class RoutineTriggerType(val label: String) {
    MANUAL("Manual"),
    TIME("Time"),
    CHARGING("Charging"),
    HEADPHONES("Headphones"),
    APP_OPEN("App Open"),
    LOW_BATTERY("Low Battery")
}

/** A single editable trigger. [param] meaning depends on [type]. */
data class RoutineTrigger(
    val type: RoutineTriggerType = RoutineTriggerType.MANUAL,
    val param: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("type", type.name)
        .put("param", param)

    fun describe(): String = when (type) {
        RoutineTriggerType.MANUAL -> "Manual tap"
        RoutineTriggerType.TIME -> "At ${param.ifBlank { "07:00" }}"
        RoutineTriggerType.CHARGING -> if (param.equals("off", true)) "Charger unplugged" else "Charger connected"
        RoutineTriggerType.HEADPHONES -> if (param.equals("disconnected", true)) "Headphones disconnected" else "Headphones connected"
        RoutineTriggerType.APP_OPEN -> "When ${param.ifBlank { "an app" }} opens"
        RoutineTriggerType.LOW_BATTERY -> "Battery ≤ ${param.ifBlank { "20" }}%"
    }

    companion object {
        fun fromJson(o: JSONObject?): RoutineTrigger {
            if (o == null) return RoutineTrigger()
            val type = runCatching { RoutineTriggerType.valueOf(o.optString("type", "MANUAL")) }
                .getOrDefault(RoutineTriggerType.MANUAL)
            return RoutineTrigger(type = type, param = o.optString("param"))
        }
    }
}

/** A safe action a routine can perform. */
enum class RoutineActionType(val label: String) {
    RUN_SCENE("Run Scene"),
    TOGGLE_DND_HINT("Toggle DND / Hint"),
    SEND_NOTIFICATION("Send Notification"),
    ADD_NOTE("Add Note"),
    RUN_CALLBACK("Run Callback")
}

/** One editable action step. [param] meaning depends on [type]. */
data class RoutineAction(
    val type: RoutineActionType = RoutineActionType.SEND_NOTIFICATION,
    val param: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("type", type.name)
        .put("param", param)

    fun describe(): String = when (type) {
        RoutineActionType.RUN_SCENE -> "Scene: ${param.ifBlank { "focus" }}"
        RoutineActionType.TOGGLE_DND_HINT -> "DND hint: ${param.ifBlank { "Quiet mode" }}"
        RoutineActionType.SEND_NOTIFICATION -> "Notify: ${param.ifBlank { "Routine done" }}"
        RoutineActionType.ADD_NOTE -> "Note: ${param.substringBefore('|').ifBlank { "Routine note" }}"
        RoutineActionType.RUN_CALLBACK -> "Callback: ${param.ifBlank { "unnamed" }}"
    }

    companion object {
        fun fromJson(o: JSONObject?): RoutineAction? {
            if (o == null) return null
            val type = runCatching { RoutineActionType.valueOf(o.optString("type")) }.getOrNull() ?: return null
            return RoutineAction(type = type, param = o.optString("param"))
        }
    }
}

/** A complete IFTTT-style routine. */
data class SmartRoutine(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String,
    val description: String = "",
    val trigger: RoutineTrigger = RoutineTrigger(),
    val actions: List<RoutineAction> = emptyList(),
    val enabled: Boolean = true,
    val builtIn: Boolean = false,
    val lastRunAtMs: Long = 0L,
    val runCount: Int = 0
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("description", description)
        .put("trigger", trigger.toJson())
        .put("actions", JSONArray().apply { actions.forEach { put(it.toJson()) } })
        .put("enabled", enabled)
        .put("built_in", builtIn)
        .put("last_run_at_ms", lastRunAtMs)
        .put("run_count", runCount)

    companion object {
        fun fromJson(o: JSONObject): SmartRoutine {
            val acts = o.optJSONArray("actions") ?: JSONArray()
            return SmartRoutine(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
                name = o.optString("name", "Routine"),
                description = o.optString("description"),
                trigger = RoutineTrigger.fromJson(o.optJSONObject("trigger")),
                actions = (0 until acts.length()).mapNotNull { RoutineAction.fromJson(acts.optJSONObject(it)) },
                enabled = o.optBoolean("enabled", true),
                builtIn = o.optBoolean("built_in", false),
                lastRunAtMs = o.optLong("last_run_at_ms", 0L),
                runCount = o.optInt("run_count", 0)
            )
        }
    }
}

/**
 * Smart Life Module 2: IFTTT-style Scenes & Routines store.
 * Persists to filesDir/smartlife/routines.json and runs safe actions through existing Andee stores.
 */
object RoutineAutomationStore {
    private const val CHANNEL_ID = "smartlife_routines"
    private val callbackLock = Any()
    private val callbacks = HashMap<String, (Context, String) -> String>()

    private fun storeFile(context: Context): File =
        File(context.filesDir, "smartlife/routines.json").apply { parentFile?.mkdirs() }

    fun presets(): List<SmartRoutine> = listOf(
        SmartRoutine(
            id = "preset_morning",
            name = "Morning Boost",
            description = "Start your day with a calm scene and a friendly nudge.",
            trigger = RoutineTrigger(RoutineTriggerType.TIME, "07:00"),
            actions = listOf(
                RoutineAction(RoutineActionType.RUN_SCENE, "focus"),
                RoutineAction(RoutineActionType.SEND_NOTIFICATION, "Good morning! Morning Boost applied — focus scene is on.")
            ),
            builtIn = true
        ),
        SmartRoutine(
            id = "preset_editing",
            name = "Editing Mode",
            description = "Deep work for writing, coding & editing sessions.",
            trigger = RoutineTrigger(RoutineTriggerType.MANUAL),
            actions = listOf(
                RoutineAction(RoutineActionType.RUN_SCENE, "coding"),
                RoutineAction(RoutineActionType.TOGGLE_DND_HINT, "Editing Mode — quiet notifications"),
                RoutineAction(RoutineActionType.SEND_NOTIFICATION, "Editing Mode on — stay in the flow.")
            ),
            builtIn = true
        ),
        SmartRoutine(
            id = "preset_sleep",
            name = "Night Sleep",
            description = "Wind down: dim screen, silent scene & quiet DND hint.",
            trigger = RoutineTrigger(RoutineTriggerType.TIME, "22:30"),
            actions = listOf(
                RoutineAction(RoutineActionType.RUN_SCENE, "sleep"),
                RoutineAction(RoutineActionType.TOGGLE_DND_HINT, "Sleep mode — only priority calls"),
                RoutineAction(RoutineActionType.SEND_NOTIFICATION, "Night Sleep routine applied. Good night!")
            ),
            builtIn = true
        ),
        SmartRoutine(
            id = "preset_focus",
            name = "Focus Mode",
            description = "One tap to enter distraction-free focus with DND hint.",
            trigger = RoutineTrigger(RoutineTriggerType.MANUAL),
            actions = listOf(
                RoutineAction(RoutineActionType.RUN_SCENE, "focus"),
                RoutineAction(RoutineActionType.TOGGLE_DND_HINT, "Focus Mode — DND on"),
                RoutineAction(RoutineActionType.SEND_NOTIFICATION, "Focus Mode started. Stay sharp!")
            ),
            builtIn = true
        )
    )

    @Synchronized
    fun list(context: Context): List<SmartRoutine> {
        val f = storeFile(context)
        if (!f.exists()) {
            val seeded = presets()
            writeAll(context, seeded)
            return seeded
        }
        val loaded = runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { SmartRoutine.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        return if (loaded.isEmpty()) {
            val seeded = presets()
            writeAll(context, seeded)
            seeded
        } else loaded
    }

    @Synchronized
    private fun writeAll(context: Context, routines: List<SmartRoutine>) {
        val arr = JSONArray()
        routines.forEach { arr.put(it.toJson()) }
        storeFile(context).writeText(arr.toString(2))
    }

    @Synchronized
    fun save(context: Context, routine: SmartRoutine): SmartRoutine {
        val clean = routine.copy(name = routine.name.trim().ifBlank { "Routine" })
        val current = list(context)
        val existingIdx = current.indexOfFirst { it.id == clean.id }
        val all = current.filterNot { it.id == clean.id }.toMutableList()
        if (existingIdx >= 0) all.add(existingIdx.coerceAtMost(all.size), clean) else all.add(0, clean)
        writeAll(context, all)
        return clean
    }

    @Synchronized
    fun delete(context: Context, id: String): Boolean {
        val current = list(context)
        val next = current.filterNot { it.id == id }
        if (next.size == current.size) return false
        writeAll(context, next)
        return true
    }

    @Synchronized
    fun setEnabled(context: Context, id: String, enabled: Boolean): Boolean {
        val current = list(context)
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return false
        val next = current.toMutableList()
        next[idx] = next[idx].copy(enabled = enabled)
        writeAll(context, next)
        return true
    }

    @Synchronized
    fun resetPresets(context: Context) {
        val custom = list(context).filterNot { it.builtIn || it.id.startsWith("preset_") }
        writeAll(context, presets() + custom)
    }

    /** Register a named callback for [RoutineActionType.RUN_CALLBACK] actions. */
    fun registerCallback(name: String, handler: (Context, String) -> String) {
        synchronized(callbackLock) { callbacks[name.trim().lowercase()] = handler }
    }

    fun unregisterCallback(name: String) {
        synchronized(callbackLock) { callbacks.remove(name.trim().lowercase()) }
    }

    /**
     * Executes a routine by id or name and returns a human-readable summary of each action result.
     * Never throws; unknown ids or failed actions are reported in the summary string.
     */
    fun runRoutine(context: Context, id: String): String {
        val q = id.trim().lowercase()
        val routine = synchronized(this) {
            list(context).firstOrNull { it.id.equals(q, true) || it.name.equals(q, true) }
        } ?: return "Routine '$id' not found."
        val results = mutableListOf<String>()
        for (action in routine.actions) {
            val res = runCatching { executeAction(context, action) }
                .getOrElse { e -> "failed (${e.message ?: "error"})" }
            results.add("${action.describe()} → $res")
        }
        val runAt = System.currentTimeMillis()
        synchronized(this) {
            val current = list(context)
            val idx = current.indexOfFirst { it.id == routine.id }
            if (idx >= 0) {
                val next = current.toMutableList()
                val latest = next[idx]
                next[idx] = latest.copy(
                    lastRunAtMs = runAt,
                    runCount = latest.runCount + 1
                )
                writeAll(context, next)
            }
        }
        val body = if (results.isEmpty()) "no actions configured" else results.joinToString("; ")
        return "${routine.name} ran (${results.size} step${if (results.size == 1) "" else "s"}): $body"
    }

    private fun executeAction(context: Context, action: RoutineAction): String = when (action.type) {
        RoutineActionType.RUN_SCENE -> {
            val scene = action.param.trim().ifBlank { "focus" }
            val r = SceneStore.enter(context, scene)
            if (r.optBoolean("ok")) "scene '$scene' active" else r.optString("error").ifBlank { "scene '$scene' failed" }
        }
        RoutineActionType.TOGGLE_DND_HINT -> toggleDnd(context, action.param.trim())
        RoutineActionType.SEND_NOTIFICATION -> postRoutineNotification(context, action.param.trim().ifBlank { "Routine complete" })
        RoutineActionType.ADD_NOTE -> {
            val raw = action.param.trim()
            val title = raw.substringBefore('|').trim().ifBlank { "Routine note" }
            val content = raw.substringAfter('|', "").trim()
            val entry = NotebookStore.add(context, "note", title, content, listOf("smartlife", "routine"))
            "saved note [${entry.id}] \"${entry.title}\""
        }
        RoutineActionType.RUN_CALLBACK -> {
            val key = action.param.trim().lowercase()
            val handler = synchronized(callbackLock) { callbacks[key] }
            if (handler == null) "callback '${action.param.ifBlank { "unnamed" }}' not registered"
            else runCatching { handler(context, action.param) }.getOrElse { e -> "callback failed (${e.message ?: "error"})" }
        }
    }

    private fun toggleDnd(context: Context, hint: String): String {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val canPolicy = runCatching { nm?.isNotificationPolicyAccessGranted == true }.getOrDefault(false)
        if (nm == null || !canPolicy) {
            return "DND hint only — $hint (grant DND access to toggle automatically)"
        }
        return runCatching {
            val next = if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
                NotificationManager.INTERRUPTION_FILTER_PRIORITY
            } else {
                NotificationManager.INTERRUPTION_FILTER_ALL
            }
            nm.setInterruptionFilter(next)
            if (next == NotificationManager.INTERRUPTION_FILTER_ALL) "DND off ($hint)" else "DND on — priority only ($hint)"
        }.getOrElse { e -> "DND toggle failed: ${e.message ?: "error"}" }
    }

    fun openDndAccessSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun postRoutineNotification(context: Context, message: String): String {
        return runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return "notification skipped (no NotificationManager)"
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Smart Life Routines", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("Reet Smart Life")
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .build()
            nm.notify(message.hashCode(), notif)
            "notification sent"
        }.getOrElse { e -> "notification failed: ${e.message ?: "error"}" }
    }

    /** Runs every enabled routine matching [type] + trigger context value. Returns one summary per routine. */
    fun trigger(context: Context, type: RoutineTriggerType, value: String = ""): List<String> {
        if (type == RoutineTriggerType.MANUAL) return emptyList()
        val matched = list(context).filter { r ->
            r.enabled && r.trigger.type == type && triggerMatches(r.trigger, value)
        }
        return matched.map { runRoutine(context, it.id) }
    }

    private fun triggerMatches(trigger: RoutineTrigger, value: String): Boolean {
        val p = trigger.param.trim()
        val v = value.trim()
        return when (trigger.type) {
            RoutineTriggerType.TIME -> {
                fun minutesOf(raw: String): Int? {
                    val parts = raw.trim().split(":")
                    if (parts.size < 2) return null
                    val h = parts[0].toIntOrNull() ?: return null
                    val m = parts[1].take(2).toIntOrNull() ?: return null
                    return h.coerceIn(0, 23) * 60 + m.coerceIn(0, 59)
                }
                val a = minutesOf(p.ifBlank { "07:00" })
                val b = minutesOf(v)
                a != null && b != null && a == b
            }
            RoutineTriggerType.CHARGING -> {
                val wantOn = !(p.equals("off", true) || p.equals("false", true) || p.equals("unplugged", true) || p.equals("disconnected", true))
                val actualOn = v.equals("true", true) || v.equals("on", true) || v.equals("charging", true) ||
                    v.equals("connected", true) || v.equals("plugged", true)
                actualOn == wantOn
            }
            RoutineTriggerType.HEADPHONES -> {
                val wantConnected = !(p.equals("disconnected", true) || p.equals("off", true) || p.equals("false", true))
                val connected = v.equals("true", true) || v.equals("connected", true) || v.equals("on", true) || v.equals("plugged", true)
                connected == wantConnected
            }
            RoutineTriggerType.APP_OPEN -> p.isBlank() || v.equals(p, true) ||
                v.contains(p, true) || (p.contains(v, true) && v.isNotBlank())
            RoutineTriggerType.LOW_BATTERY -> {
                val threshold = p.toIntOrNull() ?: 20
                val level = v.toIntOrNull() ?: return false
                level <= threshold
            }
            RoutineTriggerType.MANUAL -> false
        }
    }

    /** Hook: call when charging state changes. */
    fun onChargingChanged(context: Context, charging: Boolean): List<String> =
        trigger(context, RoutineTriggerType.CHARGING, if (charging) "connected" else "unplugged")

    /** Hook: call when wired/BT headphones connect or disconnect. */
    fun onHeadphonesChanged(context: Context, connected: Boolean): List<String> =
        trigger(context, RoutineTriggerType.HEADPHONES, if (connected) "connected" else "disconnected")

    /** Hook: call when a package comes to foreground (needs usage access or an app event source). */
    fun onAppOpened(context: Context, packageName: String): List<String> =
        trigger(context, RoutineTriggerType.APP_OPEN, packageName)

    /** Hook: call on battery level changes; only fires Low Battery routines when not charging. */
    fun onBatteryLevelChanged(context: Context, levelPct: Int, charging: Boolean = false): List<String> {
        if (charging) return emptyList()
        return trigger(context, RoutineTriggerType.LOW_BATTERY, levelPct.toString())
    }

    /** Hook: call from a periodic tick with current time formatted "HH:mm". */
    fun onTimeTick(context: Context, hhmm: String): List<String> =
        trigger(context, RoutineTriggerType.TIME, hhmm)

    fun listJson(context: Context): JSONObject {
        val arr = JSONArray()
        list(context).forEach { arr.put(it.toJson()) }
        return JSONObject().put("count", arr.length()).put("routines", arr)
    }
}
