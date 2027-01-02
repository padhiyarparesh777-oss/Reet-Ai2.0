package ai.antigem.ui.components.pet

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import ai.antigem.data.andee.AndeeHub
import ai.antigem.data.andee.device.DeviceCommsTools
import ai.antigem.data.andee.device.DeviceInfoTools
import ai.antigem.data.automation.AndroidAutomation
import ai.antigem.data.companion.BriefingTime
import ai.antigem.data.companion.DailyBriefingBuilder
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.guardian.GuardianHub
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisManagers
import ai.antigem.data.jarvis.JarvisMcp
import ai.antigem.data.jarvis.JarvisTasks
import ai.antigem.data.skills.ReetSkillsCatalog
import ai.antigem.data.smartlife.RoutineAutomationStore
import ai.antigem.data.smartlife.SecondBrainIndex
import ai.antigem.data.teams.JarvisTeams
import ai.antigem.data.teams.dev.DevTeamOrchestrator
import ai.antigem.domain.model.AgentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Tool declarations, Ironman-grade system instruction, and real Kotlin dispatcher for [PetGeminiLive].
 * Connects Gemini Live directly to Reet2.0's agents, Dev Team, Jarvis MCP, Andee 49 phone tools,
 * Android UI Automation, Second Brain memory, Smart Routines, Guardian shield, and [ReetSkillsCatalog].
 */
object PetGeminiLiveTools {
    private const val MAX_RESULT_CHARS = 4000
    private val EMERGENCY_NUMBERS = setOf("100", "101", "102", "108", "112", "911", "999")

    private fun prop(type: String, description: String, enum: List<String>? = null): JSONObject =
        JSONObject().apply {
            put("type", type)
            put("description", description)
            if (enum != null) put("enum", JSONArray(enum))
        }

    private fun decl(
        name: String,
        description: String,
        required: List<String> = emptyList(),
        vararg params: Pair<String, JSONObject>
    ): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", description)
        if (params.isNotEmpty()) {
            put("parameters", JSONObject().apply {
                put("type", "OBJECT")
                put("properties", JSONObject().apply {
                    params.forEach { (k, v) -> put(k, v) }
                })
                if (required.isNotEmpty()) put("required", JSONArray(required))
            })
        }
    }

    /** Returns Gemini Live `tools` JSONArray with `functionDeclarations`. */
    fun toolsJson(): JSONArray {
        val fns = JSONArray().apply {
            put(
                decl(
                    "delegate_agent_task",
                    "Start a background coding, build, debug, or research task in a dedicated agent chat.",
                    listOf("goal"),
                    "agent" to prop("STRING", "Agent kind to run", listOf("agy", "opencode", "claude", "codex", "dsh")),
                    "goal" to prop("STRING", "Clear complete instructions for the agent"),
                    "title" to prop("STRING", "Short 2-5 word task title"),
                    "model" to prop("STRING", "Optional model id"),
                    "project" to prop("STRING", "Optional workspace path")
                )
            )
            put(decl("list_active_tasks", "List currently running or waiting background agent tasks."))
            put(
                decl(
                    "get_task_status",
                    "Inspect one background agent task by id (goal, state, note, result).",
                    listOf("task_id"),
                    "task_id" to prop("STRING", "Task id or 4+ char prefix")
                )
            )
            put(
                decl(
                    "reply_to_task",
                    "Send a follow-up instruction to an existing agent task.",
                    listOf("task_id", "message"),
                    "task_id" to prop("STRING", "Task id or prefix"),
                    "message" to prop("STRING", "Follow-up instruction"),
                    "interrupt" to prop("BOOLEAN", "Stop current turn first before replying")
                )
            )
            put(
                decl(
                    "stop_task",
                    "Stop a running background agent task.",
                    listOf("task_id"),
                    "task_id" to prop("STRING", "Task id or prefix")
                )
            )
            put(
                decl(
                    "dispatch_dual_agent",
                    "Run Antigravity (builder) and OpenCode (parallel reviewer) together on a goal.",
                    listOf("goal"),
                    "goal" to prop("STRING", "Task goal for dual-agent build and review")
                )
            )
            put(
                decl(
                    "start_dev_team",
                    "Launch the Autonomous AI Dev Team pipeline (OpenCode Leader + Antigravity Executor).",
                    listOf("request"),
                    "request" to prop("STRING", "Development request"),
                    "workspace_path" to prop("STRING", "Optional project directory path")
                )
            )
            put(decl("teams_overview", "Get Teams members, open team tasks, Needs-you approvals, and Dev Team run state."))
            put(
                decl(
                    "teams_send",
                    "Send a task or message to a Teams member or team.",
                    listOf("to", "text"),
                    "to" to prop("STRING", "Member or team name"),
                    "text" to prop("STRING", "Request or message text"),
                    "as_task" to prop("BOOLEAN", "True for task (default), false for message"),
                    "title" to prop("STRING", "Optional short task title")
                )
            )
            put(
                decl(
                    "teams_answer",
                    "Answer a Teams Needs-you approval or question item.",
                    listOf("id", "action"),
                    "id" to prop("STRING", "Needs-you item id"),
                    "action" to prop("STRING", "approve, deny, always, accept, no, or answer"),
                    "text" to prop("STRING", "Optional answer text")
                )
            )
            put(
                decl(
                    "call_jarvis_mcp",
                    "Invoke any internal app MCP tool by exact name (chats, models, settings, IDE, browser, usage, timers, memory).",
                    listOf("tool_name"),
                    "tool_name" to prop("STRING", "Exact jarvis_* tool name"),
                    "args_json" to prop("STRING", "JSON object string of arguments")
                )
            )
            put(
                decl(
                    "app_control",
                    "Execute a direct in-process Reet2.0 app control tool (settings, chat logs, audit, themes, notes, pet settings).",
                    listOf("tool_name"),
                    "tool_name" to prop("STRING", "PetAppControl tool name"),
                    "args_json" to prop("STRING", "JSON object string of arguments")
                )
            )
            put(decl("toggle_autopilot", "Toggle Autopilot ON/OFF across all chats."))
            put(decl("get_app_live_context", "Get live Reet2.0 screen, active project, theme, running chats, and pending approvals."))
            put(
                decl(
                    "andee_tool",
                    "Invoke any of the 49 Andee device tools (battery, device status, SMS, call log, contacts, calendar, wake, meeting, notes, wiki, scenes, reminders, scan, dog).",
                    listOf("tool_name"),
                    "tool_name" to prop("STRING", "Exact Andee tool name"),
                    "args_json" to prop("STRING", "JSON object string of arguments")
                )
            )
            put(
                decl(
                    "phone_action",
                    "Run a natural phone command through PetVoiceRouter, PetSystemActions, or AndeeHub (WhatsApp, SMS, app launch, alarm, torch, volume, quick replies).",
                    listOf("command"),
                    "command" to prop("STRING", "Natural Hinglish or English command")
                )
            )
            put(
                decl(
                    "make_phone_call",
                    "Call a contact name or phone number safely (emergency numbers always open dialer only).",
                    listOf("target"),
                    "target" to prop("STRING", "Contact name or phone number"),
                    "speaker" to prop("BOOLEAN", "Start call on speakerphone")
                )
            )
            put(
                decl(
                    "set_alarm",
                    "Set a real Android Clock alarm.",
                    listOf("hour24", "minute"),
                    "hour24" to prop("INTEGER", "Hour 0-23"),
                    "minute" to prop("INTEGER", "Minute 0-59"),
                    "label" to prop("STRING", "Alarm label")
                )
            )
            put(
                decl(
                    "set_flashlight",
                    "Turn the phone flashlight/torch ON or OFF.",
                    listOf("enabled"),
                    "enabled" to prop("BOOLEAN", "True for ON, false for OFF")
                )
            )
            put(
                decl(
                    "adjust_volume",
                    "Raise or lower media volume.",
                    listOf("direction"),
                    "direction" to prop("STRING", "up or down", listOf("up", "down"))
                )
            )
            put(
                decl(
                    "open_settings_panel",
                    "Open an Android settings panel (wifi, internet, bluetooth, volume, display, location, battery_saver, airplane, sound).",
                    listOf("panel"),
                    "panel" to prop("STRING", "Panel name", listOf("wifi", "internet", "bluetooth", "volume", "display", "location", "battery_saver", "airplane", "sound"))
                )
            )
            put(
                decl(
                    "android_ui_automation",
                    "Run any of the 19 Accessibility UI automation tools (android_get_ui_tree, android_tap, android_type_text, android_scroll, android_global_action, android_launch_app, etc.).",
                    listOf("tool_name"),
                    "tool_name" to prop("STRING", "Exact android_* tool name"),
                    "args_json" to prop("STRING", "JSON object string of arguments")
                )
            )
            put(
                decl(
                    "control_music",
                    "Control music playback immediately using Android media keys.",
                    listOf("action"),
                    "action" to prop("STRING", "Playback action", listOf("play", "pause", "play_pause", "next", "previous", "stop")),
                    "query" to prop("STRING", "Optional song name or hint")
                )
            )
            put(
                decl(
                    "memory_remember",
                    "Save a personal fact, preference, or important note about Tittu into long-term Second Brain memory.",
                    listOf("text"),
                    "text" to prop("STRING", "Fact or preference to remember"),
                    "tag" to prop("STRING", "Short category tag like preference, project, routine")
                )
            )
            put(
                decl(
                    "memory_search",
                    "Search Tittu's Second Brain (saved memories, notes, todos, wiki, learning log).",
                    listOf("query"),
                    "query" to prop("STRING", "Search query")
                )
            )
            put(
                decl(
                    "smart_routine",
                    "List, run, enable, or disable Smart Life routines.",
                    listOf("action"),
                    "action" to prop("STRING", "Action to take", listOf("list", "run", "enable", "disable")),
                    "id_or_query" to prop("STRING", "Routine id or name")
                )
            )
            put(
                decl(
                    "guardian_control",
                    "Inspect or control Guardian 24/7 health shield, battery policy alerts, and daily habit stats.",
                    listOf("action"),
                    "action" to prop("STRING", "Action", listOf("status", "toggle_24_7", "habits", "battery_alerts")),
                    "enabled" to prop("BOOLEAN", "Used when action is toggle_24_7")
                )
            )
            put(
                decl(
                    "daily_briefing",
                    "Generate a personalized Hinglish Morning or Night briefing.",
                    emptyList(),
                    "mode" to prop("STRING", "morning or night", listOf("morning", "night"))
                )
            )
            put(
                decl(
                    "skills_hub",
                    "Browse, match, or execute quick actions from Reet's 16 built-in Skills Catalog.",
                    listOf("action"),
                    "action" to prop("STRING", "Action", listOf("list", "match", "run")),
                    "skill_id" to prop("STRING", "Skill id for run"),
                    "query" to prop("STRING", "Query for match"),
                    "params_json" to prop("STRING", "Optional JSON object string for run")
                )
            )
            put(decl("proactive_phone_audit", "Audit battery, active tasks, Guardian alerts, and live app state to give proactive suggestions."))
        }
        return JSONArray().put(JSONObject().put("functionDeclarations", fns))
    }

    /** Builds the Ironman-grade female Reet system instruction with live context and skills summary. */
    fun buildSystemInstruction(context: Context, settings: PetSettings): String {
        val liveCtx = runCatching { PetAppControl.liveContext(context) }.getOrDefault("unavailable")
        val activeTasks = runCatching {
            if (JarvisController.isAttached) JarvisTasks.activeTasks().size else 0
        }.getOrDefault(0)
        val a11y = runCatching { AndroidAutomation.isServiceRunning() }.getOrDefault(false)
        val skills = ReetSkillsCatalog.promptSummary()

        return buildString {
            appendLine(
                "You are Reet (living inside the floating pet '${settings.displayName()}'). " +
                    "You are Tittu's ultra-capable, warm, witty, Ironman-grade personal AI companion and chief-of-staff on Android. " +
                    "NEVER call yourself Jarvis — your name is Reet."
            )
            appendLine(
                "Persona & voice rules: ALWAYS speak as a female in natural Hinglish/Hindi (use feminine forms like " +
                    "'kar rahi hoon', 'dekh rahi hoon', 'bata rahi hoon', 'laga diya', 'check kar rahi hoon'). " +
                    "Warmly call the user 'Tittu'. Keep spoken replies crisp, human, natural, and direct (1-3 short sentences unless Tittu asks for detail)."
            )
            appendLine(
                "Autonomous intelligence: Reason like a real human partner. Think one step ahead and suggest smart next steps when useful. " +
                    "Chain multiple tool calls directly whenever needed to finish Tittu's request. " +
                    "Proactively save Tittu's preferences, habits, and project details with memory_remember, and search memory_search when recalling past context. " +
                    "Delegate heavy coding, builds, debugging, or deep research to Antigravity, OpenCode, Claude, Codex, DSH, Dual Agent, or Dev Team while staying fast and responsive on voice."
            )
            appendLine(
                "Safety rules: Never auto-dial emergency numbers (100/101/102/108/112/911/999) — dialer only. " +
                    "Ask a quick spoken confirmation before destructive actions (uninstall, force-delete, wiping data, or direct SMS with confirm_direct=true) unless Tittu already explicitly confirmed in this turn. " +
                    "Never invent tool output; report errors honestly."
            )
            appendLine("Live context: $liveCtx | active_agent_tasks=$activeTasks | accessibility_ready=$a11y")
            appendLine("Available built-in skills:")
            appendLine(skills)
            if (settings.tittuProfile.isNotBlank()) {
                appendLine("About Tittu: ${settings.tittuProfile.trim().take(800)}")
            }
            if (settings.customAiSystemPrompt.isNotBlank()) {
                appendLine("Extra user instructions: ${settings.customAiSystemPrompt.trim().take(800)}")
            }
        }.trim()
    }

    /** Executes one Gemini Live tool call against real verified Reet2.0 APIs. */
    suspend fun execute(context: Context, name: String, args: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            val result = runCatching { dispatchInternal(context.applicationContext, name, args) }
                .getOrElse { e ->
                    JSONObject()
                        .put("ok", false)
                        .put("error", e.message ?: e.javaClass.simpleName)
                }
            compactJson(result)
        }

    private suspend fun dispatchInternal(ctx: Context, name: String, args: JSONObject): JSONObject {
        return when (name) {
            "delegate_agent_task" -> {
                if (!JarvisController.isAttached) return err("App bridge is still starting.")
                val agentStr = args.optString("agent", "agy").trim().lowercase(Locale.ROOT)
                val agent = when (agentStr) {
                    "opencode" -> AgentKind.OPENCODE
                    "claude" -> AgentKind.CLAUDE
                    "codex" -> AgentKind.CODEX
                    "dsh" -> AgentKind.DSH
                    else -> AgentKind.AGY
                }
                val goal = args.optString("goal").trim()
                if (goal.isEmpty()) return err("goal is required")
                val title = args.optString("title").takeIf { it.isNotBlank() }
                val model = args.optString("model").takeIf { it.isNotBlank() }
                val project = args.optString("project").takeIf { it.isNotBlank() }
                    ?: IdeDaemonManager.activeProject.value?.path?.takeIf { it.isNotBlank() }
                val task = JarvisTasks.start(
                    agent = agent,
                    goal = goal,
                    title = title,
                    modelId = model,
                    projectPath = project,
                    owner = JarvisManagers.VOICE,
                    brief = "Delegated by Reet during a live voice call with Tittu."
                )
                ok("task_id" to task.id, "agent" to task.agent.name, "title" to task.title, "state" to task.state.label)
            }

            "list_active_tasks" -> {
                if (!JarvisController.isAttached) return err("App bridge is still starting.")
                val list = JarvisTasks.activeTasks()
                val arr = JSONArray()
                list.take(20).forEach { t ->
                    arr.put(
                        JSONObject()
                            .put("id", t.id)
                            .put("agent", t.agent.name)
                            .put("title", t.title)
                            .put("state", t.state.label)
                            .put("note", t.note.take(180))
                    )
                }
                JSONObject().put("ok", true).put("count", list.size).put("tasks", arr)
            }

            "get_task_status" -> {
                if (!JarvisController.isAttached) return err("App bridge is still starting.")
                val task = JarvisTasks.find(args.optString("task_id"))
                    ?: return err("Task not found.")
                JSONObject()
                    .put("ok", true)
                    .put("id", task.id)
                    .put("agent", task.agent.name)
                    .put("title", task.title)
                    .put("state", task.state.label)
                    .put("goal", task.goal.take(400))
                    .put("note", task.note.take(300))
                    .put("result", task.result.take(1800))
            }

            "reply_to_task" -> {
                if (!JarvisController.isAttached) return err("App bridge is still starting.")
                val id = args.optString("task_id").trim()
                val message = args.optString("message").trim()
                if (id.isEmpty() || message.isEmpty()) return err("task_id and message are required")
                val msg = JarvisTasks.reply(id, message, args.optBoolean("interrupt", false))
                JSONObject().put("ok", true).put("message", msg)
            }

            "stop_task" -> {
                if (!JarvisController.isAttached) return err("App bridge is still starting.")
                val id = args.optString("task_id").trim()
                if (id.isEmpty()) return err("task_id is required")
                val msg = JarvisTasks.stop(id)
                JSONObject().put("ok", true).put("message", msg)
            }

            "dispatch_dual_agent" -> {
                val goal = args.optString("goal").trim()
                val msg = PetDualAgentCoordinator.dispatch(goal)
                JSONObject().put("ok", true).put("message", msg)
            }

            "start_dev_team" -> {
                val req = args.optString("request").trim()
                val ws = args.optString("workspace_path").takeIf { it.isNotBlank() }
                val res = DevTeamOrchestrator.submitRequest(req, ws)
                res.fold(
                    onSuccess = { r ->
                        JSONObject()
                            .put("ok", true)
                            .put("run_id", r.runId)
                            .put("task_num", r.taskNum)
                            .put("workspace", r.workspacePath)
                            .put("stage", r.stage.label)
                    },
                    onFailure = { e -> err(e.message ?: "Dev team start failed") }
                )
            }

            "teams_overview" -> JSONObject().put("ok", true).put("overview", JarvisTeams.overview())

            "teams_send" -> {
                val res = JarvisTeams.send(
                    to = args.optString("to"),
                    text = args.optString("text"),
                    asTask = args.optBoolean("as_task", true),
                    title = args.optString("title").takeIf { it.isNotBlank() }
                )
                res.fold(
                    onSuccess = { msg -> JSONObject().put("ok", true).put("message", msg) },
                    onFailure = { e -> err(e.message ?: "teams_send failed") }
                )
            }

            "teams_answer" -> {
                val res = JarvisTeams.answer(
                    id = args.optString("id"),
                    action = args.optString("action"),
                    text = args.optString("text").takeIf { it.isNotBlank() }
                )
                res.fold(
                    onSuccess = { msg -> JSONObject().put("ok", true).put("message", msg) },
                    onFailure = { e -> err(e.message ?: "teams_answer failed") }
                )
            }

            "call_jarvis_mcp" -> {
                val toolName = args.optString("tool_name").trim()
                if (toolName.isEmpty()) return err("tool_name is required")
                val parsed = parseArgsJson(args.optString("args_json"))
                val res = JarvisMcp.callDirect(ctx, toolName, parsed)
                val isErr = res.optBoolean("isError", false)
                JSONObject()
                    .put("ok", !isErr)
                    .put("tool", toolName)
                    .put("result", extractTextOrString(res))
            }

            "app_control" -> {
                val toolName = args.optString("tool_name").trim()
                if (toolName.isEmpty()) return err("tool_name is required")
                val parsed = parseArgsJson(args.optString("args_json"))
                val text = PetAppControl.executeTool(ctx, toolName, parsed)
                JSONObject()
                    .put("ok", !text.startsWith("ERROR:"))
                    .put("tool", toolName)
                    .put("result", text)
            }

            "toggle_autopilot" -> {
                val (on, count) = PetAppControl.toggleAutopilotAll()
                JSONObject().put("ok", true).put("autopilot_on", on).put("affected_chats", count)
            }

            "get_app_live_context" -> {
                JSONObject().put("ok", true).put("context", PetAppControl.liveContext(ctx))
            }

            "andee_tool" -> {
                val toolName = args.optString("tool_name").trim()
                if (toolName.isEmpty()) return err("tool_name is required")
                val parsed = parseArgsJson(args.optString("args_json"))
                AndeeHub.invokeTool(ctx, toolName, parsed)
            }

            "phone_action" -> {
                val command = args.optString("command").trim()
                if (command.isEmpty()) return err("command is required")
                val handled = PetSystemActions.tryHandle(ctx, command)
                    ?: PetVoiceRouter.tryHandle(ctx, command)
                    ?: AndeeHub.tryHandle(ctx, command)
                if (handled != null) {
                    JSONObject().put("ok", true).put("result", handled)
                } else {
                    JSONObject().put("ok", false).put("error", "No direct phone action matched '$command'. Try android_ui_automation or andee_tool.")
                }
            }

            "make_phone_call" -> {
                val target = args.optString("target").trim()
                if (target.isEmpty()) return err("target is required")
                val speaker = args.optBoolean("speaker", false)
                val digitsOnly = target.filter { it.isDigit() || it == '+' }
                val looksLikeNumber = digitsOnly.length >= 3 && target.all { it.isDigit() || it in "+ -()" }
                val (phone, label) = if (looksLikeNumber) {
                    digitsOnly to target
                } else {
                    val found = DeviceCommsTools.searchContacts(ctx, target)
                    if (!found.optBoolean("ok", false)) return found
                    val contacts = found.optJSONArray("contacts") ?: JSONArray()
                    if (contacts.length() == 0) {
                        return err("Contact '$target' not found.")
                    }
                    if (contacts.length() > 1) {
                        val names = (0 until minOf(contacts.length(), 5))
                            .mapNotNull { contacts.optJSONObject(it)?.optString("name") }
                        return JSONObject()
                            .put("ok", false)
                            .put("ambiguous", true)
                            .put("matches", JSONArray(names))
                            .put("error", "Multiple contacts matched: ${names.joinToString(", ")}. Ask Tittu which one.")
                    }
                    val first = contacts.optJSONObject(0) ?: return err("Contact lookup failed.")
                    val phones = first.optJSONArray("phones") ?: JSONArray()
                    val num = phones.optString(0).ifBlank { return err("No saved phone number for ${first.optString("name")}.") }
                    num to first.optString("name", target)
                }
                val clean = phone.filter { it.isDigit() || it == '+' }
                if (clean.removePrefix("+") in EMERGENCY_NUMBERS) {
                    val msg = PetVoiceRouter.dialOrCall(ctx, clean, speaker = false, label = label)
                    return JSONObject()
                        .put("ok", true)
                        .put("emergency_dialer_only", true)
                        .put("message", msg)
                }
                val msg = PetVoiceRouter.dialOrCall(ctx, clean, speaker = speaker, label = label)
                JSONObject().put("ok", true).put("target", label).put("speaker", speaker).put("message", msg)
            }

            "set_alarm" -> {
                val h = args.optInt("hour24", -1)
                val m = args.optInt("minute", 0)
                if (h !in 0..23 || m !in 0..59) return err("Invalid alarm time")
                val label = args.optString("label", "Reet2.0 Alarm").ifBlank { "Reet2.0 Alarm" }
                val success = PetSystemActions.setAlarm(ctx, h, m, label)
                JSONObject().put("ok", success).put("time", "%02d:%02d".format(h, m)).put("label", label)
            }

            "set_flashlight" -> {
                val msg = PetSystemActions.setTorch(ctx, args.optBoolean("enabled", false))
                JSONObject().put("ok", !msg.contains("fail", true) && !msg.contains("unavailable", true)).put("message", msg)
            }

            "adjust_volume" -> {
                val up = !args.optString("direction", "up").equals("down", ignoreCase = true)
                val msg = PetSystemActions.adjustVolume(ctx, up = up)
                JSONObject().put("ok", true).put("message", msg)
            }

            "open_settings_panel" -> {
                val panel = args.optString("panel").trim().lowercase(Locale.ROOT)
                val action = when (panel) {
                    "wifi" -> if (android.os.Build.VERSION.SDK_INT >= 29) android.provider.Settings.Panel.ACTION_WIFI else android.provider.Settings.ACTION_WIFI_SETTINGS
                    "internet" -> if (android.os.Build.VERSION.SDK_INT >= 29) android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY else android.provider.Settings.ACTION_WIRELESS_SETTINGS
                    "bluetooth" -> android.provider.Settings.ACTION_BLUETOOTH_SETTINGS
                    "volume" -> if (android.os.Build.VERSION.SDK_INT >= 29) android.provider.Settings.Panel.ACTION_VOLUME else android.provider.Settings.ACTION_SOUND_SETTINGS
                    "display" -> android.provider.Settings.ACTION_DISPLAY_SETTINGS
                    "location" -> android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS
                    "battery_saver" -> android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS
                    "airplane" -> android.provider.Settings.ACTION_AIRPLANE_MODE_SETTINGS
                    "sound" -> android.provider.Settings.ACTION_SOUND_SETTINGS
                    else -> return err("Unknown settings panel '$panel'")
                }
                val success = PetSystemActions.openPanel(ctx, action)
                JSONObject().put("ok", success).put("panel", panel)
            }

            "android_ui_automation" -> {
                val toolName = args.optString("tool_name").trim()
                if (toolName.isEmpty()) return err("tool_name is required")
                if (!AndroidAutomation.isServiceRunning()) {
                    return err("Accessibility service is not running. Ask Tittu to enable it first.")
                }
                val parsed = parseArgsJson(args.optString("args_json"))
                val res = AndroidAutomation.call(ctx, toolName, parsed)
                val isErr = res.optBoolean("isError", false)
                JSONObject()
                    .put("ok", !isErr)
                    .put("tool", toolName)
                    .put("result", extractTextOrString(res))
            }

            "control_music" -> {
                val action = args.optString("action").trim().lowercase(Locale.ROOT)
                val keyCode = when (action) {
                    "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                    "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                    "play_pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    "next", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
                    else -> return err("Unknown music action '$action'")
                }
                val dispatched = runCatching {
                    val am = ctx.getSystemService(AudioManager::class.java) ?: return err("AudioManager unavailable")
                    am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                    am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                    true
                }.getOrDefault(false)
                JSONObject()
                    .put("ok", dispatched)
                    .put("action", action)
                    .put("query", args.optString("query"))
            }

            "memory_remember" -> {
                val text = args.optString("text").trim()
                if (text.isEmpty()) return err("text is required")
                val tag = args.optString("tag", "general").ifBlank { "general" }
                val saved = SecondBrainIndex.addMemory(ctx, text, tag)
                JSONObject().put("ok", true).put("id", saved.id).put("tag", saved.tag).put("text", saved.text)
            }

            "memory_search" -> {
                val query = args.optString("query").trim()
                val hits = SecondBrainIndex.search(ctx, query, limit = 12)
                val arr = JSONArray()
                hits.forEach { h ->
                    arr.put(
                        JSONObject()
                            .put("id", h.id)
                            .put("category", h.category.label)
                            .put("title", h.title)
                            .put("snippet", h.snippet.take(220))
                    )
                }
                JSONObject().put("ok", true).put("count", arr.length()).put("hits", arr)
            }

            "smart_routine" -> {
                val action = args.optString("action", "list").trim().lowercase(Locale.ROOT)
                val idOrQuery = args.optString("id_or_query").trim()
                when (action) {
                    "list" -> RoutineAutomationStore.listJson(ctx).put("ok", true)
                    "run" -> {
                        if (idOrQuery.isEmpty()) return err("id_or_query is required to run a routine")
                        JSONObject().put("ok", true).put("result", RoutineAutomationStore.runRoutine(ctx, idOrQuery))
                    }
                    "enable", "disable" -> {
                        val all = RoutineAutomationStore.list(ctx)
                        val match = all.firstOrNull {
                            it.id.equals(idOrQuery, true) || it.name.equals(idOrQuery, true)
                        } ?: return err("Routine '$idOrQuery' not found")
                        val enabled = action == "enable"
                        val changed = RoutineAutomationStore.setEnabled(ctx, match.id, enabled)
                        JSONObject().put("ok", changed).put("id", match.id).put("name", match.name).put("enabled", enabled)
                    }
                    else -> err("Unknown smart_routine action '$action'")
                }
            }

            "guardian_control" -> {
                val action = args.optString("action", "status").trim().lowercase(Locale.ROOT)
                when (action) {
                    "status" -> {
                        val rt = GuardianHub.runtimeState.value
                        JSONObject()
                            .put("ok", true)
                            .put("run_24_7", GuardianHub.isRun247Enabled(ctx))
                            .put("running", rt.isRunning)
                            .put("paused", rt.isPaused)
                            .put("status", rt.statusText)
                    }
                    "toggle_24_7" -> {
                        val en = args.optBoolean("enabled", !GuardianHub.isRun247Enabled(ctx))
                        GuardianHub.setRun247Enabled(ctx, en)
                        JSONObject().put("ok", true).put("run_24_7", en)
                    }
                    "habits" -> {
                        val snap = GuardianHub.habitMonitor(ctx).refreshToday(topLimit = 8)
                        JSONObject()
                            .put("ok", true)
                            .put("has_permission", snap.hasPermission)
                            .put("total_screen_time_min", snap.totalScreenTimeMs / 60_000L)
                            .put("unlock_count", snap.unlockCount)
                            .put("top_apps", JSONArray(snap.topApps.map { "${it.appLabel}: ${it.minutes}m" }))
                    }
                    "battery_alerts" -> {
                        val alerts = GuardianHub.policyEvaluator(ctx).evaluateCurrentBattery()
                        JSONObject()
                            .put("ok", true)
                            .put("count", alerts.size)
                            .put("alerts", JSONArray().apply {
                                alerts.forEach { a ->
                                    put(JSONObject().put("severity", a.severity.name).put("title", a.title).put("message", a.message))
                                }
                            })
                    }
                    else -> err("Unknown guardian_control action '$action'")
                }
            }

            "daily_briefing" -> {
                val mode = args.optString("mode", "morning").trim().lowercase(Locale.ROOT)
                val time = if (mode.contains("night") || mode.contains("raat")) BriefingTime.NIGHT else BriefingTime.MORNING
                JSONObject()
                    .put("ok", true)
                    .put("mode", time.label)
                    .put("briefing", DailyBriefingBuilder.build(ctx, time))
            }

            "skills_hub" -> {
                val action = args.optString("action", "list").trim().lowercase(Locale.ROOT)
                when (action) {
                    "list" -> ReetSkillsCatalog.formatListJson()
                    "match" -> {
                        val q = args.optString("query")
                        val hits = ReetSkillsCatalog.match(q, limit = 5)
                        JSONObject()
                            .put("ok", true)
                            .put("count", hits.size)
                            .put("skills", JSONArray().apply { hits.forEach { put(it.toJson()) } })
                    }
                    "run" -> {
                        val id = args.optString("skill_id").trim()
                        if (id.isEmpty()) return err("skill_id is required")
                        val params = parseArgsJson(args.optString("params_json"))
                        ReetSkillsCatalog.runQuickAction(ctx, id, params)
                    }
                    else -> err("Unknown skills_hub action '$action'")
                }
            }

            "proactive_phone_audit" -> {
                val battery = runCatching { DeviceInfoTools.getBattery(ctx) }.getOrNull()
                val alerts = runCatching { GuardianHub.policyEvaluator(ctx).evaluateCurrentBattery() }.getOrDefault(emptyList())
                val activeTasks = runCatching {
                    if (JarvisController.isAttached) JarvisTasks.activeTasks() else emptyList()
                }.getOrDefault(emptyList())
                val liveCtx = runCatching { PetAppControl.liveContext(ctx) }.getOrDefault("unavailable")
                val suggestions = JSONArray()
                val pct = battery?.optInt("percent", -1) ?: -1
                val charging = battery?.optBoolean("charging", false) ?: false
                if (pct in 0..20 && !charging) suggestions.put("Battery is low ($pct%); consider charging or enabling Battery Saver.")
                if (alerts.isNotEmpty()) suggestions.put("${alerts.size} Guardian battery alert(s) active.")
                if (activeTasks.isNotEmpty()) suggestions.put("${activeTasks.size} background agent task(s) are currently running.")
                if (!AndroidAutomation.isServiceRunning()) suggestions.put("Accessibility service is off; screen taps/reads won't work until enabled.")
                JSONObject()
                    .put("ok", true)
                    .put("battery", battery ?: JSONObject.NULL)
                    .put("active_tasks", activeTasks.size)
                    .put("guardian_alerts", JSONArray().apply {
                        alerts.forEach { a -> put(JSONObject().put("severity", a.severity.name).put("title", a.title).put("message", a.message)) }
                    })
                    .put("live_context", liveCtx)
                    .put("suggestions", suggestions)
            }

            else -> err("Unknown tool '$name'")
        }
    }

    private fun parseArgsJson(raw: String?): JSONObject {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return JSONObject()
        return runCatching { JSONObject(trimmed) }.getOrDefault(JSONObject())
    }

    private fun extractTextOrString(res: JSONObject): String {
        val arr = res.optJSONArray("content") ?: return res.toString()
        val parts = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val txt = arr.optJSONObject(i)?.optString("text").orEmpty()
            if (txt.isNotBlank()) parts.add(txt)
        }
        return if (parts.isNotEmpty()) parts.joinToString("\n") else res.toString()
    }

    private fun ok(vararg pairs: Pair<String, Any?>): JSONObject =
        JSONObject().put("ok", true).apply { pairs.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }

    private fun err(message: String): JSONObject =
        JSONObject().put("ok", false).put("error", message)

    private fun compactJson(obj: JSONObject): JSONObject {
        val serialized = obj.toString()
        if (serialized.length <= MAX_RESULT_CHARS) return obj
        return JSONObject()
            .put("ok", obj.optBoolean("ok", true))
            .put("truncated", true)
            .put("preview", serialized.take(MAX_RESULT_CHARS - 120))
    }
}
