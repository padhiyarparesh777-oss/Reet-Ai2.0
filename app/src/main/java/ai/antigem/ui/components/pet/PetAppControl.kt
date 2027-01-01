package ai.antigem.ui.components.pet

import android.content.Context
import android.util.Log
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisManagers
import ai.antigem.data.jarvis.JarvisMcp
import ai.antigem.data.jarvis.JarvisPreferences
import ai.antigem.data.jarvis.JarvisText
import ai.antigem.data.notes.NotesMcp
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.domain.model.MessageRole
import ai.antigem.theme.ThemeMcp
import ai.antigem.ui.components.pet.pack.PetMcp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Direct in-process background control bridge between the Unified Pet and the whole Reet2.0 app.
 *
 * Uses NO Accessibility service and NO UI tapping — calls the app's own MCP servers ([JarvisMcp.callDirect],
 * [ThemeMcp], [NotesMcp], [PetMcp]) and [AuthPreferences] / [ChatViewModel] directly in Kotlin.
 */
object PetAppControl {
    private const val TAG = "PetAppControl"
    private const val MAX_ACTIONS = 20

    data class ActionEntry(
        val time: String,
        val tool: String,
        val summary: String,
        val ok: Boolean
    )

    private val _recentActions = MutableStateFlow<List<ActionEntry>>(emptyList())
    val recentActions: StateFlow<List<ActionEntry>> = _recentActions.asStateFlow()

    private fun now(): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

    private fun record(tool: String, summary: String, ok: Boolean) {
        val entry = ActionEntry(now(), tool, summary.replace(Regex("\\s+"), " ").trim().take(120), ok)
        _recentActions.update { (listOf(entry) + it).take(MAX_ACTIONS) }
    }

    fun clearHistory() {
        _recentActions.value = emptyList()
    }

    /** Toggles Jarvis Autopilot across all chats and returns (newState, affectedCount). */
    fun toggleAutopilotAll(): Pair<Boolean, Int> {
        val turnOn = !JarvisManagers.isAnyAutopilotOn()
        if (turnOn) JarvisPreferences.enabled.set(true)
        val count = JarvisManagers.setAutopilotAll(turnOn)
        record("jarvis_autopilot_all", "${if (turnOn) "on" else "off"} count=$count", true)
        return turnOn to count
    }

    private fun extractMcpText(res: JSONObject): String {
        val arr = res.optJSONArray("content") ?: return res.toString()
        val parts = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val t = o.optString("text")
            if (t.isNotBlank()) parts.add(t)
        }
        return if (parts.isNotEmpty()) parts.joinToString("\n") else res.toString()
    }

    // ------------------------------------------------------------------ live context & tool prompt

    /** Compact in-process snapshot of the whole app so Pet knows live state without Accessibility. */
    fun liveContext(ctx: Context): String {
        if (!JarvisController.isAttached) return "App bridge starting."
        val vm = JarvisController.vm
        val screen = JarvisController.screen.value
        val activeProj = IdeDaemonManager.activeProject.value?.name ?: "none"
        val cur = vm.currentConversation.value
        val convs = vm.allConversations.value.filter { !it.archived && !JarvisPreferences.isJarvisChat(it.id) }
        val running = convs.filter { it.isRunning || it.notFullyIdle }
        val pendingPerms = JarvisController.pendingFor("voice").size
        val auditPending = PetChatAuditor.pendingCount()
        return buildString {
            append("screen=$screen")
            append(", project=$activeProj")
            append(", theme=${vm.themeMode.value}")
            append(", floating_bubble=${vm.isFloatingBubbleEnabled.value}")
            append(", new_chat_agent=${vm.newChatAgent.value.name.lowercase()}")
            append(", running_chats=${running.size}")
            if (running.isNotEmpty()) {
                append(" [").append(running.take(4).joinToString("; ") { "${it.id.take(8)}:${it.title.ifBlank { "Untitled" }.take(24)}(${it.agent.name})" }).append("]")
            }
            if (cur != null) {
                append(", active_chat=${cur.id.take(8)}:${cur.title.ifBlank { "New" }.take(28)}(${cur.agent.name},running=${cur.isRunning})")
            }
            append(", pending_approvals=$pendingPerms")
            append(", pending_audit_issues=$auditPending")
        }
    }

    /** Short tool guide injected into Pet AI prompts when [PetSettings.directAppControl] is enabled. */
    fun toolPrompt(): String = """
You have DIRECT BACKGROUND CONTROL of the entire Reet2.0 app via in-process MCP (NO Accessibility needed).
To read chat logs, inspect/change ANY setting, check errors, navigate screens, manage chats/notes/themes, or control Pet settings, emit one or more tags:
[[APP_TOOL:{"name":"TOOL_NAME","args":{...}}]]
After tool results return, use them to diagnose problems accurately and give Tittu a real solution.

Key tools:
- app_read_last_chat_logs: {"chat_id"?:string, "limit"?:int(default 10)} — read latest chat messages, errors & failed tool calls
- app_audit_chats: {} — scan recent chats for errors/unfinished turns & get findings
- jarvis_list_chats: {"agent"?:all|claude|agy|opencode|codex|dsh, "running"?:bool, "query"?:string, "limit"?:int}
- jarvis_read_chat: {"id"?:string, "limit"?:int, "from_end"?:bool, "include_tools"?:bool, "max_chars"?:int}
- jarvis_search_chats: {"query":string, "deep"?:bool}
- jarvis_get_state: {} | jarvis_get_health: {} | jarvis_get_usage: {"agent"?:all|claude|agy|codex}
- jarvis_get_config: {"area"?:overview|agents|claude|antigravity|mcp|jarvis|appearance|projects}
- jarvis_get_setting: {"key"?:string}
- jarvis_set_setting: {"key":string, "value":string} (theme_mode, theme, app_language, chat_font_scale, group_chats_by_workspace, group_agent_steps, group_steps_min, show_message_stats, floating_bubble, vibrate_when_chat_done, new_chat_agent, and all jarvis_* settings)
- jarvis_open_screen: {"screen":chat|ide|terminal|browser|notes|files}
- jarvis_open_settings: {"section":string} (jarvis, appearance, mcp, agents, claude, opencode, codex, dsh, terminal, github, gitlab, servers, pets)
- jarvis_open_chat: {"id":string} | jarvis_stop_chat: {"id"?:string} | jarvis_new_chat: {"agent"?:string, "message"?:string}
- jarvis_send_to_chat: {"id":string, "message":string, "reason":"user_named_this_chat"}
- jarvis_list_models: {"agent"?:string} | jarvis_set_model: {"model":string, "id"?:string} | jarvis_set_effort: {"level":string, "id"?:string}
- jarvis_list_permissions: {} | jarvis_resolve_permission: {"approve":bool, "key"?:string, "all"?:bool}
- jarvis_ide_list_projects: {} | jarvis_ide_open_project: {"project":string} | jarvis_ide_open_file: {"file":string} | jarvis_ide_search_code: {"query":string}
- theme_list: {} | theme_set_mode: {"mode":system|light|dark} | theme_apply: {"id"?:string, "monet"?:bool, "palette"?:string, "accent"?:string, "pure_black"?:bool}
- notes_list: {} | notes_get: {"id"?:string, "latest"?:bool} | notes_create: {"title":string, "text"?:string, "items"?:[string]}
- pet_get_settings: {} | pet_set_setting: {"key":string, "value":string} (voiceEnabled, voicePitch, voiceRate, voiceEngine, petAiBackend, autoAnnounceDone, autoAuditOnFinish, aiDeepAudit, autoSwitchAccountOnQuota, autoSwitchThresholdPct, liveScreenWatch, autoShareOnCall, checkInHours, checkInQuietHours, dailyLearnEnabled, tittuProfile, singleTapGesture, doubleTapGesture, tripleTapGesture, longPressGesture, tapAction, longPressAutopilot, longPressOpenApp, outside, wander, size, opacity, directAppControl)

Rules:
- When Tittu asks about a chat error/log/problem, ALWAYS call app_read_last_chat_logs or jarvis_read_chat(include_tools=true) first before answering.
- When Tittu asks to change a setting, call jarvis_set_setting / theme_set_mode / pet_set_setting directly.
- NEVER delete chats without explicit confirmation (confirm=true).
- Only emit [[APP_TOOL:...]] when you need data or must perform an action. When done, reply in 1-2 short sweet Hinglish sentences with NO tool tags and NO markdown.
""".trimIndent()

    // ------------------------------------------------------------------ instant direct commands (0 LLM latency)

    /**
     * Handles instant background app commands directly via MCP/Kotlin (NO Accessibility, works offline & fast).
     * Returns a short Hinglish reply if handled, or null so the AI agent handles it with the full tool loop.
     */
    suspend fun tryHandle(ctx: Context, raw: String, settings: PetSettings): String? {
        if (!settings.directAppControl) return null
        if (!JarvisController.isAttached) return null
        val t = raw.lowercase(Locale.ROOT).trim()

        // 1) Theme mode
        when {
            Regex("""\b(dark\s+mode|dark\s+theme|theme\s+dark|theme\s+kala|dark\s+kar\s*do)\b""").containsMatchIn(t) -> {
                val res = executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "theme_mode").put("value", "DARK"))
                return if (res.startsWith("ERROR:")) res else "Theme dark mode pe kar diya Tittu!"
            }
            Regex("""\b(light\s+mode|light\s+theme|theme\s+light|theme\s+safed|light\s+kar\s*do)\b""").containsMatchIn(t) -> {
                val res = executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "theme_mode").put("value", "LIGHT"))
                return if (res.startsWith("ERROR:")) res else "Theme light mode pe kar diya Tittu!"
            }
            Regex("""\b(system\s+theme|auto\s+theme|theme\s+system)\b""").containsMatchIn(t) -> {
                val res = executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "theme_mode").put("value", "SYSTEM"))
                return if (res.startsWith("ERROR:")) res else "Theme system default pe set kar diya!"
            }
        }

        // 2) Font scale
        val fontNum = Regex("""\bfont\s*(?:size\s*)?(?:set\s*|kar\s*do\s*)?(\d(?:\.\d+)?)\b""").find(t)
        if (fontNum != null) {
            val scale = fontNum.groupValues[1].toFloatOrNull()
            if (scale != null && scale in 0.7f..1.8f) {
                val clamped = scale.coerceIn(0.8f, 1.6f)
                executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "chat_font_scale").put("value", clamped.toString()))
                return "Chat font size $clamped kar diya!"
            }
        }
        if (Regex("""\bfont\s+(?:bada|badhao|bigger|larger|increase)\b""").containsMatchIn(t)) {
            val cur = runCatching { JarvisController.vm.chatFontScale.first() }.getOrDefault(1f)
            val next = (cur + 0.1f).coerceAtMost(1.6f)
            val rounded = Math.round(next * 10f) / 10f
            executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "chat_font_scale").put("value", rounded.toString()))
            return "Chat font bada karke $rounded kar diya!"
        }
        if (Regex("""\bfont\s+(?:chhota|chota|kam|smaller|decrease)\b""").containsMatchIn(t)) {
            val cur = runCatching { JarvisController.vm.chatFontScale.first() }.getOrDefault(1f)
            val next = (cur - 0.1f).coerceAtLeast(0.8f)
            val rounded = Math.round(next * 10f) / 10f
            executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "chat_font_scale").put("value", rounded.toString()))
            return "Chat font chhota karke $rounded kar diya!"
        }
        if (Regex("""\bfont\s+(?:normal|default|reset)\b""").containsMatchIn(t)) {
            executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "chat_font_scale").put("value", "1.0"))
            return "Chat font normal 1.0 kar diya!"
        }

        // 3) Toggleable app & pet settings (direct background mutation)
        val wantOn = Regex("""\b(on|enable|chalu|start|dikhao|show|lagao)\b""").containsMatchIn(t)
        val wantOff = Regex("""\b(off|disable|band|stop|chhupao|chupao|hide|hatao)\b""").containsMatchIn(t)
        if (wantOn != wantOff) {
            val v = wantOn.toString()
            when {
                t.contains("floating bubble") || t.contains("chat bubble") -> {
                    executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "floating_bubble").put("value", v))
                    return "Floating chat bubble ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
                t.contains("message stats") || t.contains("token stats") -> {
                    executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "show_message_stats").put("value", v))
                    return "Message stats ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
                t.contains("group step") || t.contains("agent step") -> {
                    executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "group_agent_steps").put("value", v))
                    return "Group agent steps ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
                t.contains("vibrate") && (t.contains("done") || t.contains("chat")) -> {
                    executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "vibrate_when_chat_done").put("value", v))
                    return "Chat-done vibrate ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
                t.contains("quiet mode") -> {
                    executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "jarvis_quiet_mode").put("value", v))
                    return "Quiet mode ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
                t.contains("auto audit") -> {
                    executeTool(ctx, "pet_set_setting", JSONObject().put("key", "autoAuditOnFinish").put("value", v))
                    return "Auto chat audit ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
                t.contains("auto announce") -> {
                    executeTool(ctx, "pet_set_setting", JSONObject().put("key", "autoAnnounceDone").put("value", v))
                    return "Auto announce ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
                t.contains("auto switch") && t.contains("quota") -> {
                    executeTool(ctx, "pet_set_setting", JSONObject().put("key", "autoSwitchAccountOnQuota").put("value", v))
                    return "Low-quota auto switch ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
                t.contains("pet voice") || t.contains("reet voice") -> {
                    executeTool(ctx, "pet_set_setting", JSONObject().put("key", "voiceEnabled").put("value", v))
                    return "Pet voice ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
                t.contains("wander") || (t.contains("pet") && t.contains("ghoom")) -> {
                    executeTool(ctx, "pet_set_setting", JSONObject().put("key", "wander").put("value", v))
                    return "Pet wandering ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
                t.contains("speech bubble") -> {
                    executeTool(ctx, "pet_set_setting", JSONObject().put("key", "speech").put("value", v))
                    return "Speech bubbles ${if (wantOn) "ON" else "OFF"} kar diya!"
                }
            }
        }

        // 4) Switch new-chat agent
        val agentSwitch = Regex("""\b(?:new\s+chat\s+(?:agent\s+)?|agent\s+)(claude|agy|antigravity|opencode|codex|dsh|deepseek)\b""").find(t)
        if (agentSwitch != null && Regex("""\b(karo|kar\s*do|set|switch|change|use|rakh|rakho)\b""").containsMatchIn(t)) {
            val a = when (agentSwitch.groupValues[1]) {
                "antigravity" -> "agy"
                "deepseek" -> "dsh"
                else -> agentSwitch.groupValues[1]
            }
            val res = executeTool(ctx, "jarvis_set_setting", JSONObject().put("key", "new_chat_agent").put("value", a))
            return if (res.startsWith("ERROR:")) res.removePrefix("ERROR:") else "New chat agent $a pe set kar diya Tittu!"
        }

        // 5) Direct app screens (without Accessibility)
        val screenMap = listOf(
            Regex("""\b(?:ide|editor|code)\s+(?:kholo|khol\s*do|open\s*karo|dikhao|par\s*jao)\b|\bopen\s+(?:ide|editor)\b""") to "ide",
            Regex("""\b(?:terminal|shell)\s+(?:kholo|khol\s*do|open\s*karo|dikhao|par\s*jao)\b|\bopen\s+terminal\b""") to "terminal",
            Regex("""\b(?:browser)\s+(?:kholo|khol\s*do|open\s*karo|dikhao|par\s*jao)\b|\bopen\s+browser\b""") to "browser",
            Regex("""\b(?:notes?)\s+(?:kholo|khol\s*do|open\s*karo|dikhao|par\s*jao)\b|\bopen\s+notes?\b""") to "notes",
            Regex("""\b(?:files?)\s+(?:kholo|khol\s*do|open\s*karo|dikhao|par\s*jao)\b|\bopen\s+files?\b""") to "files",
            Regex("""\b(?:main\s+)?chat\s+(?:screen\s+)?(?:kholo|khol\s*do|open\s*karo|par\s*jao)\b|\bopen\s+chat\b""") to "chat"
        )
        for ((rx, screen) in screenMap) {
            if (rx.containsMatchIn(t)) {
                executeTool(ctx, "jarvis_open_screen", JSONObject().put("screen", screen))
                return "${screen.uppercase()} screen khol diya Tittu!"
            }
        }

        // 6) Direct Settings page navigation
        val settingsMatch = Regex("""\b(jarvis|appearance|theme|themes|mcp|agents|claude|opencode|codex|dsh|terminal|github|gitlab|servers|pets?)\s+settings?\s*(?:kholo|khol\s*do|open\s*karo|open)?\b""").find(t)
        if (settingsMatch != null) {
            val sec = when (val rawSec = settingsMatch.groupValues[1]) {
                "theme", "themes" -> "themes"
                "pet" -> "pets"
                else -> rawSec
            }
            val res = executeTool(ctx, "jarvis_open_settings", JSONObject().put("section", sec))
            return if (res.startsWith("ERROR:")) res.removePrefix("ERROR:") else "$sec settings khol di Tittu!"
        }

        // 7) Live app status / health / usage / approvals
        // 6.5) Jarvis Autopilot mode across ALL chats (right inside Pet)
        if (Regex("""\b(autopilot|auto\s*pilot)\b""").containsMatchIn(t)) {
            when {
                Regex("""\b(status|check|kitne|kitni|state)\b""").containsMatchIn(t) -> {
                    val active = JarvisManagers.autopilotActiveCount()
                    return "Jarvis autopilot abhi $active chats pe ON hai Tittu!"
                }
                Regex("""\b(off|disable|band|stop|hatao)\b""").containsMatchIn(t) -> {
                    val n = JarvisManagers.setAutopilotAll(false)
                    record("jarvis_autopilot_all", "off count=$n", true)
                    return "Saari chats ($n) pe Jarvis autopilot OFF kar diya Tittu!"
                }
                else -> {
                    JarvisPreferences.enabled.set(true)
                    val n = JarvisManagers.setAutopilotAll(true)
                    record("jarvis_autopilot_all", "on count=$n", true)
                    return "Jarvis autopilot mode ON! Ab saari $n chats autopilot pe chalengi Tittu!"
                }
            }
        }

        // 6.6) Dual-agent mode: Antigravity + OpenCode parallel code review inside Pet
        if (Regex("""\b(dual\s+(?:agent\s+)?mode|do\s+agents?\s+saath|two\s+agents?|antigravity\s+(?:and|aur|plus|\+)\s+opencode)\b""").containsMatchIn(t)) {
            return when {
                Regex("""\b(status|check|state)\b""").containsMatchIn(t) -> PetDualAgentCoordinator.statusSummary()
                Regex("""\b(off|disable|band|stop|hatao)\b""").containsMatchIn(t) -> {
                    record("pet_dual_agent", "off", true)
                    PetDualAgentCoordinator.setEnabled(false)
                }
                else -> {
                    record("pet_dual_agent", "on", true)
                    PetDualAgentCoordinator.setEnabled(true)
                }
            }
        }
        if (Regex("""\bopencode\s+(?:se\s+)?(?:code\s+)?review\b|\bcode\s+review\s+(?:with|using|by|from)\s+opencode\b""").containsMatchIn(t)) {
            record("pet_opencode_review", "dispatch", true)
            return PetDualAgentCoordinator.dispatchOpenCodeReview(raw)
        }

        if (Regex("""\b(app\s+status|kya\s+chal\s+raha\s+hai|running\s+chats?|active\s+status)\b""").containsMatchIn(t)) {
            val vm = JarvisController.vm
            val running = vm.allConversations.value.count { !it.archived && (it.isRunning || it.notFullyIdle) }
            val perms = JarvisController.pendingFor("voice").size
            val audit = PetChatAuditor.pendingCount()
            val proj = IdeDaemonManager.activeProject.value?.name ?: "none"
            record("app_status", "running=$running perms=$perms audit=$audit proj=$proj", true)
            return "Abhi $running chat running hai, $perms approval pending, $audit audit issue, project $proj active hai!"
        }
        if (Regex("""\b(pending\s+approvals?|list\s+permissions?|koi\s+approval)\b""").containsMatchIn(t)) {
            val list = JarvisController.pendingFor("voice")
            record("jarvis_list_permissions", "count=${list.size}", true)
            return if (list.isEmpty()) "Koi approval pending nahi hai Tittu!"
            else "${list.size} approval pending hai: ${list.first().tool} — ${list.first().summary.take(70)}"
        }
        if (Regex("""\b(stop\s+(?:current\s+|active\s+)?chat|chat\s+band\s+karo|chat\s+roko)\b""").containsMatchIn(t)) {
            val res = executeTool(ctx, "jarvis_stop_chat", JSONObject())
            return if (res.startsWith("ERROR:")) res.removePrefix("ERROR:") else "Current chat rok diya Tittu!"
        }

        return null
    }

    // ------------------------------------------------------------------ direct in-process tool executor

    /** Executes one in-process MCP/app tool directly (NO Accessibility, NO HTTP). */
    suspend fun executeTool(ctx: Context, name: String, args: JSONObject = JSONObject()): String {
        return try {
            val out = when {
                name == "app_read_last_chat_logs" -> readLastChatLogs(args)
                name == "app_audit_chats" -> auditChatsNow(ctx)
                name == "pet_get_settings" -> readPetSettings(ctx)
                name == "pet_set_setting" -> writePetSetting(ctx, args)
                name.startsWith("jarvis_") -> {
                    val res = JarvisMcp.callDirect(ctx, name, args)
                    val txt = extractMcpText(res)
                    if (res.optBoolean("isError", false)) "ERROR: $txt" else txt
                }
                name.startsWith("theme_") -> {
                    val res = ThemeMcp.call(name, args)
                    val txt = extractMcpText(res)
                    if (res.optBoolean("isError", false)) "ERROR: $txt" else txt
                }
                name.startsWith("notes_") -> {
                    val res = NotesMcp.call(ctx, name, args)
                    val txt = extractMcpText(res)
                    if (res.optBoolean("isError", false)) "ERROR: $txt" else txt
                }
                name.startsWith("pet_") -> {
                    val res = PetMcp.call(ctx, name, args)
                    val txt = extractMcpText(res)
                    if (res.optBoolean("isError", false)) "ERROR: $txt" else txt
                }
                else -> "ERROR: Unknown direct app tool: $name"
            }
            val ok = !out.startsWith("ERROR:")
            record(name, out.take(120), ok)
            out
        } catch (e: Exception) {
            val msg = "ERROR: ${e.message ?: e.javaClass.simpleName}"
            Log.w(TAG, "executeTool($name) failed: $msg")
            record(name, msg, false)
            msg
        }
    }

    private suspend fun readLastChatLogs(args: JSONObject): String {
        if (!JarvisController.isAttached) return "ERROR: App controller not attached yet."
        val vm = JarvisController.vm
        val requestedId = args.optString("chat_id").ifBlank { args.optString("id") }.trim()
        val limit = args.optInt("limit", 10).coerceIn(1, 25)
        val conv = if (requestedId.isNotEmpty()) {
            vm.allConversations.value.firstOrNull { it.id == requestedId || it.id.startsWith(requestedId) }
        } else {
            vm.currentConversation.value
                ?: vm.allConversations.value
                    .filter { !it.archived && !JarvisPreferences.isJarvisChat(it.id) }
                    .maxByOrNull { it.updatedAt }
        } ?: return "ERROR: No chat found."

        val all = if (vm.currentConversation.value?.id == conv.id && !vm.hasOlderMessages(conv.id)) {
            vm.messages.value
        } else {
            runCatching { JarvisController.readChat(conv.id) }.getOrDefault(emptyList())
        }
        val tail = all.takeLast(limit)
        if (tail.isEmpty()) return "Chat ${conv.title} (${conv.agent.name}) has no readable messages yet."
        val msgs = JSONArray().apply {
            tail.forEach { m ->
                val role = if (m.role == MessageRole.USER) "user" else "assistant"
                val text = (JarvisText.readable(m) ?: m.content).replace(Regex("\\s+"), " ").trim().take(500)
                val failedTools = m.toolCalls.filter {
                    it.status.contains("fail", true) || it.status.contains("error", true) || it.status.contains("denied", true)
                }
                put(JSONObject().apply {
                    put("role", role)
                    put("text", text)
                    if (failedTools.isNotEmpty()) {
                        put("failed_tools", JSONArray().apply {
                            failedTools.take(5).forEach {
                                put(JSONObject().put("name", it.name).put("status", it.status).put("cmd", it.command.take(120)))
                            }
                        })
                    }
                })
            }
        }
        return JSONObject()
            .put("chat_id", conv.id)
            .put("title", conv.title.ifBlank { "Untitled" })
            .put("agent", conv.agent.name)
            .put("running", conv.isRunning)
            .put("messages", msgs)
            .toString()
    }

    private suspend fun auditChatsNow(ctx: Context): String {
        val findings = PetChatAuditor.findings.value.filter { it.status == PetChatAuditor.Status.PENDING }
        if (findings.isEmpty()) {
            val raw = runCatching { AuthPreferences(ctx).petSettingsJson.first() }.getOrDefault("")
            PetChatAuditor.auditAll(ctx, PetVoiceChat.currentVm(), PetSettings.fromJson(raw))
            return "Audit started in background. Pending issues before scan: 0."
        }
        val arr = JSONArray().apply {
            findings.take(8).forEach { f ->
                put(JSONObject()
                    .put("chat_id", f.chatId)
                    .put("title", f.chatTitle)
                    .put("agent", f.agent.name)
                    .put("severity", f.severity.name)
                    .put("problem", f.problem)
                    .put("suggested_prompt", f.suggestedPrompt))
            }
        }
        return JSONObject().put("pending_count", findings.size).put("findings", arr).toString()
    }

    private suspend fun readPetSettings(ctx: Context): String {
        val raw = runCatching { AuthPreferences(ctx).petSettingsJson.first() }.getOrDefault("")
        val s = PetSettings.fromJson(raw)
        return JSONObject()
            .put("directAppControl", s.directAppControl)
            .put("voiceEnabled", s.voiceEnabled)
            .put("voicePitch", s.voicePitch.toDouble())
            .put("voiceRate", s.voiceRate.toDouble())
            .put("voiceEngine", s.voiceEngine)
            .put("petAiBackend", s.petAiBackend)
            .put("useJarvisBrain", s.useJarvisBrain)
            .put("autoAnnounceDone", s.autoAnnounceDone)
            .put("autoAuditOnFinish", s.autoAuditOnFinish)
            .put("aiDeepAudit", s.aiDeepAudit)
            .put("autoSwitchAccountOnQuota", s.autoSwitchAccountOnQuota)
            .put("autoSwitchThresholdPct", s.autoSwitchThresholdPct)
            .put("liveScreenWatch", s.liveScreenWatch)
            .put("autoShareOnCall", s.autoShareOnCall)
            .put("checkInHours", s.checkInHours)
            .put("checkInQuietHours", s.checkInQuietHours)
            .put("dailyLearnEnabled", s.dailyLearnEnabled)
            .put("longPressAutopilot", s.longPressAutopilot)
            .put("longPressOpenApp", s.longPressOpenApp)
            .put("singleTapGesture", s.singleTapGesture)
            .put("doubleTapGesture", s.doubleTapGesture)
            .put("tripleTapGesture", s.tripleTapGesture)
            .put("longPressGesture", s.longPressGesture)
            .put("outside", s.outside)
            .put("wander", s.wander)
            .put("speech", s.speech)
            .put("size", s.size.toDouble())
            .put("opacity", s.opacity.toDouble())
            .put("tapAction", s.tapAction)
            .put("tittuProfile", s.tittuProfile)
            .toString()
    }

    private suspend fun writePetSetting(ctx: Context, args: JSONObject): String {
        val key = args.optString("key").trim()
        val value = args.optString("value").trim()
        if (key.isEmpty()) return "ERROR: key is required"
        val boolVal = when (value.lowercase(Locale.ROOT)) {
            "true", "on", "yes", "1", "enable", "enabled" -> true
            "false", "off", "no", "0", "disable", "disabled" -> false
            else -> null
        }
        var err: String? = null
        var rescheduleCheckIn: Int? = null
        var rescheduleDailyLearn: Boolean? = null
        AuthPreferences(ctx).updatePetSettingsJson { raw ->
            val s = PetSettings.fromJson(raw)
            val updated = when (key) {
                "directAppControl" -> boolVal?.let { s.copy(directAppControl = it) } ?: run { err = "Use true/false"; s }
                "voiceEnabled" -> boolVal?.let { s.copy(voiceEnabled = it) } ?: run { err = "Use true/false"; s }
                "voicePitch" -> value.toFloatOrNull()?.let { s.copy(voicePitch = it.coerceIn(0.8f, 1.8f)) } ?: run { err = "Use 0.8-1.8"; s }
                "voiceRate" -> value.toFloatOrNull()?.let { s.copy(voiceRate = it.coerceIn(0.7f, 1.6f)) } ?: run { err = "Use 0.7-1.6"; s }
                "voiceEngine" -> s.copy(voiceEngine = value)
                "petAiBackend" -> s.copy(petAiBackend = value.lowercase(Locale.ROOT))
                "useJarvisBrain" -> boolVal?.let { s.copy(useJarvisBrain = it) } ?: run { err = "Use true/false"; s }
                "autoAnnounceDone" -> boolVal?.let { s.copy(autoAnnounceDone = it) } ?: run { err = "Use true/false"; s }
                "autoAuditOnFinish" -> boolVal?.let { s.copy(autoAuditOnFinish = it) } ?: run { err = "Use true/false"; s }
                "aiDeepAudit" -> boolVal?.let { s.copy(aiDeepAudit = it) } ?: run { err = "Use true/false"; s }
                "autoSwitchAccountOnQuota" -> boolVal?.let { s.copy(autoSwitchAccountOnQuota = it) } ?: run { err = "Use true/false"; s }
                "autoSwitchThresholdPct" -> value.toIntOrNull()?.let { s.copy(autoSwitchThresholdPct = it.coerceIn(0, 25)) } ?: run { err = "Use 0-25"; s }
                "liveScreenWatch" -> boolVal?.let { s.copy(liveScreenWatch = it) } ?: run { err = "Use true/false"; s }
                "autoShareOnCall" -> boolVal?.let { s.copy(autoShareOnCall = it) } ?: run { err = "Use true/false"; s }
                "checkInHours" -> value.toIntOrNull()?.let { v -> val c = v.coerceIn(0, 24); rescheduleCheckIn = c; s.copy(checkInHours = c) } ?: run { err = "Use 0-24"; s }
                "checkInQuietHours" -> boolVal?.let { s.copy(checkInQuietHours = it) } ?: run { err = "Use true/false"; s }
                "dailyLearnEnabled" -> boolVal?.let { rescheduleDailyLearn = it; s.copy(dailyLearnEnabled = it) } ?: run { err = "Use true/false"; s }
                "longPressAutopilot" -> boolVal?.let { s.copy(longPressAutopilot = it, longPressGesture = if (it) PetSettings.GESTURE_AUTOPILOT else PetSettings.GESTURE_MENU) } ?: run { err = "Use true/false"; s }
                "longPressOpenApp" -> boolVal?.let { s.copy(longPressOpenApp = it, longPressGesture = if (it) PetSettings.GESTURE_OPEN_APP else PetSettings.GESTURE_MENU) } ?: run { err = "Use true/false"; s }
                "singleTapGesture" -> value.toIntOrNull()?.let { s.copy(singleTapGesture = it.coerceIn(PetSettings.GESTURE_MENU, PetSettings.GESTURE_REACT)) } ?: run { err = "Use 0-12"; s }
                "doubleTapGesture" -> value.toIntOrNull()?.let { s.copy(doubleTapGesture = it.coerceIn(PetSettings.GESTURE_MENU, PetSettings.GESTURE_REACT)) } ?: run { err = "Use 0-12"; s }
                "tripleTapGesture" -> value.toIntOrNull()?.let { s.copy(tripleTapGesture = it.coerceIn(PetSettings.GESTURE_MENU, PetSettings.GESTURE_REACT)) } ?: run { err = "Use 0-12"; s }
                "longPressGesture" -> value.toIntOrNull()?.let { s.copy(longPressGesture = it.coerceIn(PetSettings.GESTURE_MENU, PetSettings.GESTURE_REACT)) } ?: run { err = "Use 0-12"; s }
                "outside" -> boolVal?.let { s.copy(outside = it) } ?: run { err = "Use true/false"; s }
                "wander" -> boolVal?.let { s.copy(wander = it) } ?: run { err = "Use true/false"; s }
                "speech" -> boolVal?.let { s.copy(speech = it) } ?: run { err = "Use true/false"; s }
                "size" -> value.toFloatOrNull()?.let { s.copy(size = it.coerceIn(0.6f, 1.6f)) } ?: run { err = "Use 0.6-1.6"; s }
                "opacity" -> value.toFloatOrNull()?.let { s.copy(opacity = it.coerceIn(0.35f, 1.0f)) } ?: run { err = "Use 0.35-1.0"; s }
                "tapAction" -> value.toIntOrNull()?.let { s.copy(tapAction = it.coerceIn(0, 5)) } ?: run { err = "Use 0-5"; s }
                "tittuProfile" -> s.copy(tittuProfile = value.take(1000))
                else -> { err = "Unknown pet setting key: $key"; s }
            }
            updated.toJson()
        }
        rescheduleCheckIn?.let { PetCheckInWorker.schedule(ctx, it) }
        rescheduleDailyLearn?.let { PetDailyLearnWorker.schedule(ctx, it) }
        return err?.let { "ERROR: $it" } ?: "Pet setting $key set to $value."
    }
}
