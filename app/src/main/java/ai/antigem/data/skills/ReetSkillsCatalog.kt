package ai.antigem.data.skills

import android.content.Context
import ai.antigem.data.alightmotion.AlightMotionXmlStudio
import ai.antigem.data.andee.device.DeviceCommsTools
import ai.antigem.data.andee.device.DeviceInfoTools
import ai.antigem.data.automation.AndroidAutomation
import ai.antigem.data.companion.BriefingTime
import ai.antigem.data.companion.DailyBriefingBuilder
import ai.antigem.data.guardian.GuardianHub
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisTasks
import ai.antigem.data.smartlife.MeetingSummaryBuilder
import ai.antigem.data.smartlife.NotificationInboxAnalyzer
import ai.antigem.data.smartlife.RoutineAutomationStore
import ai.antigem.data.smartlife.SecondBrainIndex
import ai.antigem.data.teams.dev.DevTeamOrchestrator
import ai.antigem.ui.components.pet.PetDualAgentCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Built-in Ironman-grade Skills Registry for Reet (used by Gemini Live tools, Pet AI, and Voice Control).
 * Every skill pairs concise routing metadata with real verified app APIs in [runQuickAction].
 */
data class ReetSkill(
    val id: String,
    val title: String,
    val category: String,
    val description: String,
    val keywords: List<String>,
    val systemGuidance: String,
    val toolHint: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("category", category)
        .put("description", description)
        .put("keywords", JSONArray(keywords))
        .put("guidance", systemGuidance)
        .put("tool_hint", toolHint)
}

object ReetSkillsCatalog {

    private val registry: List<ReetSkill> = listOf(
        ReetSkill(
            id = "multi_agent_build",
            title = "Dual-Agent Build & Review",
            category = "coding",
            description = "Run Antigravity for implementation and OpenCode in parallel for read-only code review.",
            keywords = listOf("dual", "agent", "build", "review", "antigravity", "opencode", "code", "feature", "fix"),
            systemGuidance = "Dispatch heavy feature edits or bug fixes with dispatch_dual_agent so Antigravity builds while OpenCode reviews concurrently.",
            toolHint = "dispatch_dual_agent(goal)"
        ),
        ReetSkill(
            id = "dev_team_autopilot",
            title = "Autonomous Dev Team Pipeline",
            category = "coding",
            description = "Launch the multi-stage OpenCode Leader + Antigravity Executor pipeline for end-to-end tasks.",
            keywords = listOf("devteam", "team", "autopilot", "pipeline", "refactor", "architecture", "project", "autonomous"),
            systemGuidance = "Use start_dev_team for large multi-file engineering work in the active workspace and report the task number back warmly.",
            toolHint = "start_dev_team(request, workspace_path)"
        ),
        ReetSkill(
            id = "phone_call_assistant",
            title = "Smart Phone Call Assistant",
            category = "comms",
            description = "Fuzzy contact lookup with safe dialing (speaker option, emergency numbers always dialer-only).",
            keywords = listOf("call", "phone", "dial", "ring", "speaker", "contact", "baat", "lagao"),
            systemGuidance = "Resolve names with make_phone_call. Never auto-dial emergency numbers. Clarify if multiple contacts match.",
            toolHint = "make_phone_call(target, speaker)"
        ),
        ReetSkill(
            id = "sms_comms",
            title = "SMS Reader & Composer",
            category = "comms",
            description = "Read recent SMS messages or draft/send SMS with explicit confirmation before direct sending.",
            keywords = listOf("sms", "text", "message", "otp", "inbox", "padho", "bhejo"),
            systemGuidance = "Read SMS via andee_tool(read_sms). Before direct SMS sending (confirm_direct=true), confirm recipient and exact message with Tittu.",
            toolHint = "andee_tool(tool_name='read_sms'|'send_sms', args_json)"
        ),
        ReetSkill(
            id = "whatsapp_social_reply",
            title = "WhatsApp & Social Reply Helper",
            category = "comms",
            description = "Launch messaging apps, deep-link messages, or reply via notification direct reply and UI automation.",
            keywords = listOf("whatsapp", "wp", "wa", "telegram", "instagram", "insta", "reply", "chat", "dm"),
            systemGuidance = "Use phone_action for quick deep links/notification replies, or android_ui_automation when reading/tapping inside an open chat app.",
            toolHint = "phone_action(command) / android_ui_automation(tool_name, args_json)"
        ),
        ReetSkill(
            id = "music_controller",
            title = "Music & Media Controller",
            category = "media",
            description = "Instant play, pause, toggle, next, previous, and stop control via Android media keys and Reet Music.",
            keywords = listOf("music", "song", "gaana", "play", "pause", "stop", "next", "previous", "skip", "band", "chalu"),
            systemGuidance = "Call control_music immediately with action (play, pause, play_pause, next, previous, stop). Keep reply ultra-crisp when controlling playback.",
            toolHint = "control_music(action, query)"
        ),
        ReetSkill(
            id = "screen_vision_copilot",
            title = "Screen Vision & UI Copilot",
            category = "automation",
            description = "Inspect live screen frames and Accessibility UI tree, then tap, type, scroll, or navigate.",
            keywords = listOf("screen", "see", "look", "tap", "click", "scroll", "type", "back", "home", "ui", "dekho"),
            systemGuidance = "Always inspect android_get_ui_tree before tapping unfamiliar elements, and verify element IDs from the latest tree.",
            toolHint = "android_ui_automation(tool_name='android_get_ui_tree'|'android_tap'|'android_scroll', args_json)"
        ),
        ReetSkill(
            id = "morning_night_briefing",
            title = "Morning & Night Briefing",
            category = "daily",
            description = "Generate a sweet Hinglish summary of battery, storage, network, calendar, missed calls, SMS, and pending tasks.",
            keywords = listOf("briefing", "morning", "night", "subah", "raat", "update", "summary", "today", "aaj", "din"),
            systemGuidance = "Use daily_briefing(mode='morning'|'night') and read the key highlights smoothly in 2-4 warm spoken sentences.",
            toolHint = "daily_briefing(mode)"
        ),
        ReetSkill(
            id = "smart_routine_runner",
            title = "Smart Routine Runner",
            category = "automation",
            description = "List, enable/disable, or trigger IFTTT-style Smart Life routines (Morning Boost, Editing Mode, Sleep, Focus).",
            keywords = listOf("routine", "scene", "focus", "sleep", "editing", "mode", "automation", "dnd"),
            systemGuidance = "Use smart_routine(action='list'|'run'|'enable'|'disable', id_or_query) to run or inspect Tittu's routines.",
            toolHint = "smart_routine(action, id_or_query)"
        ),
        ReetSkill(
            id = "second_brain_memory",
            title = "Second Brain & Long-Term Memory",
            category = "memory",
            description = "Remember Tittu's preferences/facts and search across notes, todos, wiki articles, learning log, and memories.",
            keywords = listOf("remember", "yaad", "memory", "note", "wiki", "todo", "brain", "search", "save"),
            systemGuidance = "Proactively call memory_remember when Tittu shares preferences or important facts; check memory_search before asking repeated questions.",
            toolHint = "memory_remember(text, tag) / memory_search(query)"
        ),
        ReetSkill(
            id = "notification_triage",
            title = "Notification Triage & VIP Inbox",
            category = "daily",
            description = "Analyze notifications, highlight VIP/important alerts, flag spam, and suggest read-only quick replies.",
            keywords = listOf("notification", "alert", "vip", "spam", "triage", "unread", "missed"),
            systemGuidance = "Pull NotificationInboxAnalyzer summary via skills_hub(run, 'notification_triage') and report VIP items first without auto-sending replies.",
            toolHint = "skills_hub(action='run', skill_id='notification_triage')"
        ),
        ReetSkill(
            id = "meeting_notes_summary",
            title = "Meeting Notes & Action Items",
            category = "productivity",
            description = "Summarize saved meeting recordings, extract key bullets and action items, and optionally save them to NotebookStore.",
            keywords = listOf("meeting", "minutes", "transcript", "action", "recording", "summary", "notes"),
            systemGuidance = "Run skills_hub(run, 'meeting_notes_summary') with optional transcript/index and save action items only when helpful or requested.",
            toolHint = "skills_hub(action='run', skill_id='meeting_notes_summary', params_json)"
        ),
        ReetSkill(
            id = "alight_motion_creator",
            title = "Alight Motion XML Creator Studio",
            category = "creative",
            description = "Check Alight Motion installation/preset config and guide 9:16 vertical XML project creation & sharing.",
            keywords = listOf("alight", "motion", "xml", "edit", "video", "reel", "preset", "transition", "filter", "shake"),
            systemGuidance = "Check studio status with skills_hub(run, 'alight_motion_creator'), and delegate custom XML generation to an agent task when needed.",
            toolHint = "skills_hub(action='run', skill_id='alight_motion_creator')"
        ),
        ReetSkill(
            id = "guardian_health_shield",
            title = "Guardian 24/7 Health Shield",
            category = "system",
            description = "Monitor battery health, drain/overheat alerts, daily screen-time habits, and toggle the 24/7 Guardian service.",
            keywords = listOf("guardian", "shield", "battery", "heat", "overheat", "habit", "screentime", "protect", "24/7"),
            systemGuidance = "Use guardian_control for live status, habit refresh, battery policy check, or toggling 24/7 monitoring.",
            toolHint = "guardian_control(action, enabled)"
        ),
        ReetSkill(
            id = "system_diagnostics",
            title = "System Diagnostics & Audit",
            category = "system",
            description = "Inspect device RAM, storage, battery, network, volume, brightness, active agent tasks, and live app state.",
            keywords = listOf("status", "diagnostic", "ram", "storage", "battery", "health", "audit", "debug", "device", "info"),
            systemGuidance = "Run proactive_phone_audit or skills_hub(run, 'system_diagnostics') for real live telemetry before suggesting fixes.",
            toolHint = "proactive_phone_audit() / andee_tool(tool_name='get_device_status')"
        ),
        ReetSkill(
            id = "deep_research_mentor",
            title = "Deep Research & Proactive Mentor",
            category = "research",
            description = "Break complex goals into multi-step plans, delegate research tasks, and proactively suggest smarter next steps.",
            keywords = listOf("research", "plan", "brainstorm", "idea", "explain", "mentor", "help", "learn", "strategy"),
            systemGuidance = "Think one step ahead for Tittu. Delegate long web/code research with delegate_agent_task while keeping live voice conversation crisp.",
            toolHint = "delegate_agent_task(agent, goal, title)"
        )
    )

    fun all(): List<ReetSkill> = registry

    fun findById(id: String): ReetSkill? {
        val clean = id.trim().lowercase(Locale.ROOT)
        return registry.firstOrNull { it.id.equals(clean, ignoreCase = true) }
    }

    fun match(query: String, limit: Int = 5): List<ReetSkill> {
        val tokens = query.trim().lowercase(Locale.ROOT)
            .split(Regex("""[^a-z0-9\u0900-\u097F]+"""))
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return registry.take(limit.coerceIn(1, registry.size))

        return registry.mapNotNull { skill ->
            val idL = skill.id.lowercase(Locale.ROOT)
            val titleL = skill.title.lowercase(Locale.ROOT)
            val catL = skill.category.lowercase(Locale.ROOT)
            val descL = skill.description.lowercase(Locale.ROOT)
            val kwSet = skill.keywords.map { it.lowercase(Locale.ROOT) }
            var score = 0
            for (tok in tokens) {
                if (idL.contains(tok)) score += 6
                if (titleL.contains(tok)) score += 5
                if (kwSet.any { it == tok }) score += 6
                else if (kwSet.any { it.contains(tok) || tok.contains(it) }) score += 3
                if (catL.contains(tok)) score += 2
                if (descL.contains(tok)) score += 1
            }
            if (score > 0) skill to score else null
        }
            .sortedByDescending { it.second }
            .take(limit.coerceIn(1, registry.size))
            .map { it.first }
    }

    fun promptSummary(): String = registry.joinToString("\n") { s ->
        "- ${s.id}: ${s.title} (${s.category}) -> ${s.toolHint}"
    }

    fun formatListJson(): JSONObject = JSONObject()
        .put("ok", true)
        .put("count", registry.size)
        .put("skills", JSONArray().apply { registry.forEach { put(it.toJson()) } })

    suspend fun runQuickAction(
        context: Context,
        id: String,
        params: JSONObject = JSONObject()
    ): JSONObject = withContext(Dispatchers.IO) {
        val skill = findById(id)
            ?: return@withContext JSONObject()
                .put("ok", false)
                .put("error", "Unknown skill '$id'. Call skills_hub(action='list') to see all ${registry.size} skills.")

        val base = JSONObject()
            .put("ok", true)
            .put("skill", skill.toJson())

        runCatching {
            when (skill.id) {
                "multi_agent_build" -> {
                    val goal = params.optString("goal").trim()
                    if (goal.isNotEmpty()) {
                        base.put("result", PetDualAgentCoordinator.dispatch(goal))
                    } else {
                        base.put("status", PetDualAgentCoordinator.statusSummary())
                        base.put("next_step", "Pass params.goal or call dispatch_dual_agent(goal).")
                    }
                }
                "dev_team_autopilot" -> {
                    val req = params.optString("request").trim()
                    if (req.isNotEmpty()) {
                        val ws = params.optString("workspace_path").takeIf { it.isNotBlank() }
                        val res = DevTeamOrchestrator.submitRequest(req, ws)
                        base.put("ok", res.isSuccess)
                        res.onSuccess { r ->
                            base.put("run_id", r.runId).put("task_num", r.taskNum).put("workspace", r.workspacePath)
                        }.onFailure { e ->
                            base.put("error", e.message ?: "Dev team start failed")
                        }
                    } else {
                        val cur = DevTeamOrchestrator.currentRun.value
                        base.put(
                            "current_run",
                            if (cur != null) "${cur.taskNum}: ${cur.stage.label} (${cur.activeAgent})" else "idle"
                        )
                    }
                }
                "phone_call_assistant" -> {
                    val q = params.optString("query").trim()
                    if (q.isNotEmpty()) {
                        base.put("contacts", DeviceCommsTools.searchContacts(context, q))
                    } else {
                        base.put("next_step", "Use make_phone_call(target, speaker) with a contact name or number.")
                    }
                }
                "sms_comms" -> {
                    val limit = params.optInt("limit", 10).coerceIn(1, 25)
                    val filter = params.optString("filter").takeIf { it.isNotBlank() }
                    base.put("sms", DeviceCommsTools.readSms(context, limit, filter))
                }
                "whatsapp_social_reply" -> {
                    base.put("accessibility_ready", AndroidAutomation.isServiceRunning())
                    base.put("next_step", "Use phone_action('whatsapp <name> ko <msg> bhejo') or android_ui_automation.")
                }
                "music_controller" -> {
                    base.put("next_step", "Use control_music(action='play'|'pause'|'play_pause'|'next'|'previous'|'stop').")
                }
                "screen_vision_copilot" -> {
                    val a11yReady = AndroidAutomation.isServiceRunning()
                    base.put("accessibility_ready", a11yReady)
                    if (a11yReady) {
                        val tree = AndroidAutomation.call(
                            context,
                            "android_get_ui_tree",
                            JSONObject().put("max_elements", params.optInt("max_elements", 25))
                        )
                        base.put("ui_tree_preview", tree.toString().take(1800))
                    } else {
                        base.put("next_step", "Accessibility service is off; ask Tittu to enable it for live screen taps/reads.")
                    }
                }
                "morning_night_briefing" -> {
                    val mode = params.optString("mode", "morning").lowercase(Locale.ROOT)
                    val time = if (mode.contains("night") || mode.contains("raat")) BriefingTime.NIGHT else BriefingTime.MORNING
                    base.put("mode", time.label)
                    base.put("briefing", DailyBriefingBuilder.build(context, time))
                }
                "smart_routine_runner" -> {
                    val runId = params.optString("id_or_query").trim()
                    if (runId.isNotEmpty()) {
                        base.put("result", RoutineAutomationStore.runRoutine(context, runId))
                    } else {
                        base.put("routines", RoutineAutomationStore.listJson(context))
                    }
                }
                "second_brain_memory" -> {
                    val q = params.optString("query").trim()
                    val hits = SecondBrainIndex.search(context, q, limit = params.optInt("limit", 10))
                    val arr = JSONArray()
                    hits.forEach { h ->
                        arr.put(
                            JSONObject()
                                .put("id", h.id)
                                .put("category", h.category.label)
                                .put("title", h.title)
                                .put("snippet", h.snippet.take(200))
                        )
                    }
                    base.put("count", arr.length()).put("hits", arr)
                }
                "notification_triage" -> {
                    val ingested = runCatching { NotificationInboxAnalyzer.ingestFromNotifyRules(context) }.getOrDefault(0)
                    val groups = NotificationInboxAnalyzer.grouped(context)
                    val arr = JSONArray()
                    groups.take(12).forEach { g ->
                        arr.put(
                            JSONObject()
                                .put("app", g.appLabel)
                                .put("sender", g.sender)
                                .put("priority", g.priority.label)
                                .put("is_spam", g.isSpam)
                                .put("count", g.count)
                                .put("latest", g.latest.text.take(140))
                                .put("suggested_replies", JSONArray(g.quickReplies))
                        )
                    }
                    base.put("ingested_new", ingested)
                        .put("summary", NotificationInboxAnalyzer.summaryLine(context))
                        .put("groups", arr)
                }
                "meeting_notes_summary" -> {
                    val idx = params.optInt("meeting_index", 0)
                    val transcript = params.optString("transcript")
                    val summary = MeetingSummaryBuilder.buildSummary(context, idx, transcript)
                    if (summary == null) {
                        base.put("summary", "No saved meeting recordings found yet.")
                    } else {
                        val save = params.optBoolean("save_to_notebook", false)
                        if (save) {
                            val entry = MeetingSummaryBuilder.saveToNotebook(context, summary, saveActionItems = true)
                            base.put("saved_note_id", entry.id)
                        }
                        base.put("meeting_summary", summary.summary)
                            .put("key_points", JSONArray(summary.keyPoints))
                            .put("action_items", JSONArray(summary.actionItems.map { it.text }))
                    }
                }
                "alight_motion_creator" -> {
                    val installed = AlightMotionXmlStudio.isAlightMotionInstalled(context)
                    val cfg = AlightMotionXmlStudio.loadConfig(context)
                    base.put("alight_motion_installed", installed)
                        .put("config_loaded", true)
                        .put("guidance", "Use Reet2.0 Settings -> Device tools -> Alight Motion XML Studio or delegate XML creation via delegate_agent_task.")
                        .put("config_preview", cfg.toString().take(400))
                }
                "guardian_health_shield" -> {
                    val runtime = GuardianHub.runtimeState.value
                    val alerts = GuardianHub.policyEvaluator(context).evaluateCurrentBattery()
                    val habit = runCatching { GuardianHub.habitMonitor(context).refreshToday(topLimit = 5) }.getOrNull()
                    base.put("run_24_7", GuardianHub.isRun247Enabled(context))
                        .put("status", runtime.statusText)
                        .put("battery_alerts", JSONArray().apply {
                            alerts.forEach { a ->
                                put(JSONObject().put("severity", a.severity.name).put("title", a.title).put("message", a.message))
                            }
                        })
                    if (habit != null) {
                        base.put("screen_time_min", habit.totalScreenTimeMs / 60_000L)
                            .put("top_apps", JSONArray(habit.topApps.map { "${it.appLabel} (${it.minutes}m)" }))
                    }
                }
                "system_diagnostics" -> {
                    val status = DeviceInfoTools.getDeviceStatus(context)
                    val activeTasks = if (JarvisController.isAttached) JarvisTasks.activeTasks().size else 0
                    base.put("device", status)
                        .put("active_agent_tasks", activeTasks)
                        .put("accessibility_ready", AndroidAutomation.isServiceRunning())
                }
                "deep_research_mentor" -> {
                    val tasks = if (JarvisController.isAttached) JarvisTasks.activeTasks().size else 0
                    base.put("active_agent_tasks", tasks)
                        .put("next_step", "Use delegate_agent_task(agent='agy'|'opencode'|'claude'|'codex'|'dsh', goal=...) for deep multi-step research.")
                }
            }
        }.onFailure { e ->
            base.put("ok", false).put("error", e.message ?: e.javaClass.simpleName)
        }
        base
    }
}
