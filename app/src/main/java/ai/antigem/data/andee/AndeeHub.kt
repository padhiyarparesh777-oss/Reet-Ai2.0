package ai.antigem.data.andee

import ai.antigem.data.andee.automation.A11yImeHelper
import ai.antigem.data.andee.automation.FlowEngine
import ai.antigem.data.andee.automation.FlowStore
import ai.antigem.data.andee.automation.NotifyPriority
import ai.antigem.data.andee.automation.NotifyRule
import ai.antigem.data.andee.automation.NotifyRules
import ai.antigem.data.andee.automation.Phase2CommandRouter
import ai.antigem.data.andee.brain.CronScheduler
import ai.antigem.data.andee.brain.LocalWikiStore
import ai.antigem.data.andee.brain.NotebookStore
import ai.antigem.data.andee.brain.Phase4CommandRouter
import ai.antigem.data.andee.brain.SceneStore
import ai.antigem.data.andee.brain.StageCardStore
import ai.antigem.data.andee.device.DeviceCommsTools
import ai.antigem.data.andee.device.DeviceInfoTools
import ai.antigem.data.andee.device.Phase1CommandRouter
import ai.antigem.data.andee.hardware.CameraLookHelper
import ai.antigem.data.andee.hardware.DogLink
import ai.antigem.data.andee.hardware.Phase5CommandRouter
import ai.antigem.data.andee.hardware.ScanResultStore
import ai.antigem.data.andee.voice.MeetingRecorder
import ai.antigem.data.andee.voice.Phase3CommandRouter
import ai.antigem.data.andee.voice.WakeWordEngine
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Unified entry point for all 5 Andee capability phases integrated into Reet-Ai2.0.
 * Reuses Reet2.0's default Pet, AutomationAccessibilityService, and PetNotificationListener,
 * while exposing clean voice/text routing AND a JSON tool API for any connected AI agent.
 */
object AndeeHub {

    /**
     * Routes a natural voice/text utterance across Phases 1 -> 5.
     * Returns a concise Hinglish/English response if handled, or null to let the AI agent respond.
     */
    suspend fun tryHandle(context: Context, rawText: String): String? {
        Phase1CommandRouter.tryHandle(context, rawText)?.let { return it }
        Phase2CommandRouter.tryHandle(context, rawText)?.let { return it }
        Phase3CommandRouter.tryHandle(context, rawText)?.let { return it }
        Phase4CommandRouter.tryHandle(context, rawText)?.let { return it }
        Phase5CommandRouter.tryHandle(context, rawText)?.let { return it }
        return null
    }

    /** Full catalog of structured tool names available to Reet-Ai2.0 AI agents. */
    fun listTools(): JSONArray = JSONArray(
        listOf(
            // Phase 1
            "get_battery", "get_device_status", "get_permissions", "list_installed_apps",
            "get_location", "get_step_count", "read_sensors", "read_sms", "send_sms",
            "get_call_log", "search_contacts", "get_calendar", "add_calendar_event",
            "open_url", "launch_app",
            // Phase 2
            "notify_rule_list", "notify_rule_add", "notify_rule_delete", "get_notifications",
            "a11y_type", "flow_record_start", "flow_record_stop", "flow_list", "flow_run", "flow_delete",
            // Phase 3
            "wake_status", "wake_enroll", "wake_start", "wake_stop", "wake_clear",
            "meeting_start", "meeting_stop", "meeting_status", "meeting_list",
            // Phase 4
            "note_add", "note_list", "note_done", "note_delete",
            "wiki_put", "wiki_get", "wiki_search", "wiki_delete",
            "scene_list", "scene_enter", "scene_exit",
            "reminder_add", "reminder_list", "reminder_cancel",
            "stage_open", "stage_list", "stage_get",
            // Phase 5
            "scan_code", "scan_last", "camera_look_status",
            "dog_status", "dog_move", "dog_turn", "dog_pose", "dog_speed", "dog_calibrate", "dog_stop"
        )
    )

    /** Generic JSON dispatcher so any Reet-Ai2.0 AI agent (Jarvis, AGY, OpenCode, Pet) can invoke any capability. */
    suspend fun invokeTool(context: Context, name: String, args: JSONObject = JSONObject()): JSONObject {
        return when (name) {
            // Phase 1
            "get_battery" -> DeviceInfoTools.getBattery(context)
            "get_device_status" -> DeviceInfoTools.getDeviceStatus(context)
            "get_permissions" -> DeviceInfoTools.getPermissions(context)
            "list_installed_apps" -> DeviceInfoTools.listInstalledApps(context, args.optString("query"), args.optInt("limit", 80))
            "get_location" -> DeviceInfoTools.getLocation(context)
            "get_step_count" -> DeviceInfoTools.getStepCount(context)
            "read_sensors" -> DeviceInfoTools.readSensorsSummary(context)
            "read_sms" -> DeviceCommsTools.readSms(context, args.optInt("limit", 15), args.optString("filter"))
            "send_sms" -> DeviceCommsTools.sendSms(context, args.optString("to"), args.optString("body"), args.optBoolean("confirm_direct", false))
            "get_call_log" -> DeviceCommsTools.getCallLog(context, args.optInt("limit", 20))
            "search_contacts" -> DeviceCommsTools.searchContacts(context, args.optString("query"))
            "get_calendar" -> DeviceCommsTools.getCalendar(context, args.optInt("days_ahead", 7), args.optInt("limit", 30))
            "add_calendar_event" -> DeviceCommsTools.addCalendarEvent(
                context,
                args.optString("title"),
                args.optLong("begin_ms", System.currentTimeMillis() + 3_600_000L),
                args.optLong("end_ms", 0L),
                args.optString("description"),
                args.optString("location")
            )
            "open_url" -> DeviceCommsTools.openUrl(context, args.optString("url"))
            "launch_app" -> DeviceCommsTools.launchApp(context, args.optString("target"))

            // Phase 2
            "notify_rule_list" -> NotifyRules.listRulesJson(context)
            "notify_rule_add" -> NotifyRules.addRule(
                context,
                NotifyRule(
                    name = args.optString("name", "rule"),
                    appFilter = args.optString("app_filter"),
                    keywordRegex = args.optString("keyword_regex"),
                    priority = runCatching { NotifyPriority.valueOf(args.optString("priority", "URGENT")) }.getOrDefault(NotifyPriority.URGENT),
                    speakAloud = args.optBoolean("speak_aloud", false)
                )
            ).toJson().put("ok", true)
            "notify_rule_delete" -> JSONObject().put("ok", NotifyRules.deleteRule(context, args.optString("id_or_name")))
            "get_notifications" -> NotifyRules.getHistoryJson(args.optInt("limit", 20), args.optString("app_filter"))
            "a11y_type" -> JSONObject().put("ok", A11yImeHelper.typeText(context, args.optString("text"), args.optBoolean("submit", false)))
            "flow_record_start" -> FlowEngine.startRecording(args.optString("name"))
            "flow_record_stop" -> FlowEngine.stopRecording(context, args.optBoolean("save", true))
            "flow_list" -> JSONObject().put("flows", JSONArray().apply { FlowStore.list(context).forEach { put(it.toJson()) } })
            "flow_run" -> FlowEngine.runFlow(context, args.optString("name"))
            "flow_delete" -> JSONObject().put("ok", FlowStore.delete(context, args.optString("name")))

            // Phase 3
            "wake_status" -> WakeWordEngine.statusJson(context)
            "wake_enroll" -> WakeWordEngine.enrollOnce(context, args.optLong("duration_ms", 2200L))
            "wake_start" -> WakeWordEngine.startListening(context)
            "wake_stop" -> WakeWordEngine.stopListening()
            "wake_clear" -> { WakeWordEngine.clearTemplates(context); JSONObject().put("ok", true) }
            "meeting_start" -> MeetingRecorder.start(context, args.optString("title"))
            "meeting_stop" -> MeetingRecorder.stop(context, args.optString("note"))
            "meeting_status" -> MeetingRecorder.statusJson()
            "meeting_list" -> MeetingRecorder.listJson(context, args.optInt("limit", 20))

            // Phase 4
            "note_add" -> NotebookStore.add(context, args.optString("category", "note"), args.optString("title"), args.optString("content")).toJson().put("ok", true)
            "note_list" -> NotebookStore.listJson(context, args.optString("category").takeIf { it.isNotBlank() }, args.optString("query").takeIf { it.isNotBlank() })
            "note_done" -> JSONObject().put("ok", NotebookStore.markDone(context, args.optString("id_or_title"), args.optBoolean("done", true)))
            "note_delete" -> JSONObject().put("ok", NotebookStore.delete(context, args.optString("id_or_title")))
            "wiki_put" -> LocalWikiStore.put(context, args.optString("title"), args.optString("markdown"), args.optString("level", "note"))
            "wiki_get" -> LocalWikiStore.get(context, args.optString("title"))
            "wiki_search" -> LocalWikiStore.search(context, args.optString("query"), args.optInt("limit", 20))
            "wiki_delete" -> JSONObject().put("ok", LocalWikiStore.delete(context, args.optString("title")))
            "scene_list" -> SceneStore.listJson(context)
            "scene_enter" -> SceneStore.enter(context, args.optString("name"))
            "scene_exit" -> SceneStore.exit()
            "reminder_add" -> CronScheduler.scheduleInMinutes(context, args.optString("text"), args.optLong("delay_minutes", 5L), args.optLong("repeat_minutes", 0L)).toJson().put("ok", true)
            "reminder_list" -> CronScheduler.listJson(context)
            "reminder_cancel" -> JSONObject().put("ok", CronScheduler.cancel(context, args.optString("id")))
            "stage_open" -> StageCardStore.openCard(context, args.optString("title"), args.optString("html"))
            "stage_list" -> StageCardStore.listJson(context, args.optInt("limit", 20))
            "stage_get" -> StageCardStore.get(context, args.optString("id"))

            // Phase 5
            "scan_code" -> ScanResultStore.launch(context)
            "scan_last" -> JSONObject().put("ok", true).put("value", ScanResultStore.lastResult.value ?: JSONObject.NULL)
            "camera_look_status" -> CameraLookHelper.statusJson(context)
            "dog_status" -> DogLink.statusJson(context)
            "dog_move" -> DogLink.move(context, args.optString("direction", "forward"), args.optDouble("seconds", 1.0))
            "dog_turn" -> DogLink.turn(context, args.optInt("angle_deg", 90))
            "dog_pose" -> DogLink.pose(context, args.optString("pose", "stand"))
            "dog_speed" -> DogLink.setSpeed(args.optInt("speed", 50))
            "dog_calibrate" -> DogLink.calibrate(context)
            "dog_stop" -> DogLink.stop(context)

            else -> JSONObject().put("ok", false).put("error", "Unknown Andee tool: $name")
        }
    }
}
