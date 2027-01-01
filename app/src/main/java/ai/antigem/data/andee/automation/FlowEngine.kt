package ai.antigem.data.andee.automation

import ai.antigem.data.andee.device.DeviceCommsTools
import ai.antigem.data.automation.AutomationAccessibilityService
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phase 2: Flow Recorder + Player built over Reet2.0's AutomationAccessibilityService.
 * Hooked lightly into AutomationAccessibilityService.onAccessibilityEvent() — zero cost when not recording.
 */
object FlowEngine {
    @Volatile var isRecording: Boolean = false
        private set
    @Volatile private var recordingName: String = ""
    private val recorded = ArrayList<FlowStep>()
    @Volatile private var lastEventKey: String = ""
    @Volatile private var lastStepMs: Long = 0L

    @Synchronized
    fun startRecording(name: String): JSONObject {
        recordingName = name.trim().ifEmpty { "flow_${System.currentTimeMillis() % 10_000}" }
        recorded.clear()
        lastEventKey = ""
        lastStepMs = System.currentTimeMillis()
        isRecording = true
        return JSONObject().put("ok", true).put("recording", true).put("name", recordingName)
    }

    @Synchronized
    fun stopRecording(context: Context, save: Boolean = true): JSONObject {
        isRecording = false
        val name = recordingName.ifEmpty { "recorded_flow" }
        val steps = recorded.toList()
        if (save && steps.isNotEmpty()) {
            FlowStore.save(context, SavedFlow(name = name, steps = steps))
        }
        val arr = JSONArray()
        steps.forEach { arr.put(it.toJson()) }
        return JSONObject()
            .put("ok", true)
            .put("saved", save && steps.isNotEmpty())
            .put("name", name)
            .put("step_count", steps.size)
            .put("steps", arr)
    }

    fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!isRecording) return
        val now = System.currentTimeMillis()
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString().orEmpty()
                if (pkg.isBlank() || pkg == "android" || pkg == "com.android.systemui") return
                val key = "launch:$pkg"
                if (key == lastEventKey && now - lastStepMs < 1500L) return
                appendStep(FlowStep(type = "launch", target = pkg), key, now)
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val label = event.text?.joinToString(" ")?.trim().orEmpty()
                    .ifEmpty { event.contentDescription?.toString()?.trim().orEmpty() }
                if (label.isNotEmpty()) {
                    appendStep(FlowStep(type = "tap_text", target = label.take(60)), "tap:$label", now)
                } else {
                    val rect = Rect()
                    event.source?.getBoundsInScreen(rect)
                    if (!rect.isEmpty) {
                        appendStep(
                            FlowStep(type = "tap_xy", x = rect.exactCenterX(), y = rect.exactCenterY()),
                            "xy:${rect.centerX()}:${rect.centerY()}",
                            now
                        )
                    }
                }
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val txt = event.text?.joinToString(" ")?.trim().orEmpty()
                if (txt.isNotEmpty() && txt.length <= 120) {
                    synchronized(this) {
                        val last = recorded.lastOrNull()
                        if (last != null && last.type == "type" && now - lastStepMs < 1800L) {
                            recorded[recorded.lastIndex] = last.copy(value = txt)
                            lastStepMs = now
                            return
                        }
                    }
                    appendStep(FlowStep(type = "type", value = txt), "type:$txt", now)
                }
            }
        }
    }

    @Synchronized
    private fun appendStep(step: FlowStep, key: String, now: Long) {
        if (recorded.size >= 80) return
        if (key == lastEventKey && now - lastStepMs < 600L) return
        recorded.add(step)
        lastEventKey = key
        lastStepMs = now
    }

    suspend fun runFlow(context: Context, name: String): JSONObject {
        val flow = FlowStore.get(context, name)
            ?: return JSONObject().put("ok", false).put("error", "Flow '$name' not found")
        return executeSteps(context, flow.name, flow.steps)
    }

    suspend fun executeSteps(context: Context, name: String, steps: List<FlowStep>): JSONObject {
        val svc = AutomationAccessibilityService.instance
        val log = JSONArray()
        for ((idx, step) in steps.withIndex()) {
            val ok = when (step.type.lowercase()) {
                "launch" -> DeviceCommsTools.launchApp(context, step.target).optBoolean("ok")
                "wait" -> {
                    delay(step.durationMs.coerceIn(100L, 15_000L))
                    true
                }
                "back" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: false
                "home" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) ?: false
                "recents" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) ?: false
                "type" -> A11yImeHelper.typeText(context, step.value, submit = step.target.equals("submit", true))
                "tap_xy" -> if (svc != null) {
                    val p = Path().apply { moveTo(step.x, step.y) }
                    svc.gesture(p, 80L)
                } else false
                "swipe" -> if (svc != null) {
                    val p = Path().apply { moveTo(step.x, step.y); lineTo(step.x2, step.y2) }
                    svc.gesture(p, step.durationMs.coerceIn(100L, 2000L))
                } else false
                "tap_text" -> tapByText(svc, step.target)
                else -> false
            }
            log.put(JSONObject().put("index", idx).put("type", step.type).put("ok", ok))
            if (svc != null && step.type != "wait") svc.awaitIdle(quietMs = 250L, maxMs = 1500L)
        }
        return JSONObject().put("ok", true).put("name", name).put("executed", log.length()).put("results", log)
    }

    private suspend fun tapByText(svc: AutomationAccessibilityService?, query: String): Boolean {
        svc ?: return false
        val root = svc.rootInActiveWindow ?: return false
        val target = query.trim().lowercase()
        if (target.isEmpty()) return false
        val node = findNodeByText(root, target) ?: return false
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty) return false
        val p = Path().apply { moveTo(rect.exactCenterX(), rect.exactCenterY()) }
        return svc.gesture(p, 80L)
    }

    private fun findNodeByText(root: AccessibilityNodeInfo, target: String): AccessibilityNodeInfo? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val n = stack.removeFirst()
            val txt = n.text?.toString()?.lowercase().orEmpty()
            val desc = n.contentDescription?.toString()?.lowercase().orEmpty()
            if ((txt.contains(target) || desc.contains(target)) && n.isVisibleToUser) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
        return null
    }

    fun statusJson(): JSONObject = JSONObject()
        .put("recording", isRecording)
        .put("name", recordingName)
        .put("recorded_steps", synchronized(this) { recorded.size })
}
