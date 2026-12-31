package ai.antigem.ui.components.pet

import android.content.Context
import android.util.Log
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisPreferences
import ai.antigem.data.jarvis.JarvisTasks
import ai.antigem.data.jarvis.JarvisText
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Audits conversations across all enabled agents, flags errors/stuck turns, drafts fix prompts,
 * and safely delegates approved prompts to agents (Safe mode: NEVER sends without user approval).
 */
object PetChatAuditor {
    private const val TAG = "PetChatAuditor"
    private const val MAX_CHATS_PER_AUDIT = 14
    private const val TAIL_MSG_LIMIT = 12
    private const val MAX_FINDINGS = 40

    enum class Severity { ERROR, WARN, INFO }
    enum class Status { PENDING, SENT, DISMISSED, FAILED }

    data class AuditFinding(
        val id: String = UUID.randomUUID().toString(),
        val chatId: String,
        val chatTitle: String,
        val agent: AgentKind,
        val severity: Severity,
        val problem: String,
        val suggestedPrompt: String,
        val targetAgent: AgentKind = agent,
        val status: Status = Status.PENDING,
        val resultNote: String = "",
        val createdAt: Long = System.currentTimeMillis()
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _findings = MutableStateFlow<List<AuditFinding>>(emptyList())
    val findings: StateFlow<List<AuditFinding>> = _findings.asStateFlow()

    private val _auditing = MutableStateFlow(false)
    val auditing: StateFlow<Boolean> = _auditing.asStateFlow()

    private val _statusText = MutableStateFlow("Ready — Safe confirm mode")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _lastAuditTime = MutableStateFlow("")
    val lastAuditTime: StateFlow<String> = _lastAuditTime.asStateFlow()

    private val errorRegex = Regex(
        """\b(exception|traceback|compilation failed|build failed|unresolved reference|syntax error|nullpointerexception|badparcelableexception|outofmemoryerror|fatal|crash(?:ed)?|timed?\s*out|timeout|permission denied|http\s*(?:4\d\d|5\d\d)|failed to|could not|cannot find|exit code\s*[1-9]\d*|command failed|not found)\b""",
        RegexOption.IGNORE_CASE
    )
    private val incompleteRegex = Regex(
        """\b(todo|not yet implemented|remaining issue|still failing|couldn't finish|blocked|please retry|try again later|rate limit)\b""",
        RegexOption.IGNORE_CASE
    )

    private fun timeLabel(): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

    /** Audits all recent non-Jarvis, non-archived conversations and updates [findings]. */
    fun auditAll(
        context: Context,
        vm: ChatViewModel?,
        settings: PetSettings,
        onSummary: ((String) -> Unit)? = null
    ) {
        if (_auditing.value) {
            onSummary?.invoke("Audit already running...")
            return
        }
        if (vm == null) {
            val msg = "Open a chat screen once so Reet can scan chats."
            _statusText.value = msg
            onSummary?.invoke(msg)
            return
        }
        scope.launch {
            _auditing.value = true
            _statusText.value = "Scanning recent chats..."
            try {
                val convs = vm.allConversations.value
                    .filter { !it.archived && !it.readOnly && !JarvisPreferences.isJarvisChat(it.id) }
                    .sortedByDescending { it.updatedAt }
                    .take(MAX_CHATS_PER_AUDIT)

                val found = mutableListOf<AuditFinding>()
                for (c in convs) {
                    val msgs = readConversationTail(vm, c)
                    if (msgs.isEmpty()) continue
                    heuristicFinding(c, msgs)?.let { found.add(it) }
                }

                // Optional AI deep audit for sharper problem diagnosis & fix prompts
                val finalFindings = if (settings.aiDeepAudit && found.isNotEmpty()) {
                    _statusText.value = "Asking Pet AI to refine ${found.size} fix prompt(s)..."
                    refineWithAi(context, settings, found)
                } else {
                    found
                }

                mergeFindings(finalFindings)
                _lastAuditTime.value = timeLabel()
                val errCount = finalFindings.count { it.severity == Severity.ERROR }
                val warnCount = finalFindings.count { it.severity == Severity.WARN }
                val summary = if (finalFindings.isEmpty()) {
                    "Saari ${convs.size} chats clean hain! Koi error nahi mila."
                } else {
                    "${convs.size} chats audited: $errCount error, $warnCount warning. Approve karke fix bhej sakte ho."
                }
                _statusText.value = summary
                onSummary?.invoke(summary)
            } catch (e: Exception) {
                Log.w(TAG, "Audit failed: ${e.message}")
                val msg = "Audit failed: ${e.message ?: "unknown error"}"
                _statusText.value = msg
                onSummary?.invoke(msg)
            } finally {
                _auditing.value = false
            }
        }
    }

    /** Fast single-chat audit called automatically when a chat finishes or stops. */
    fun auditSingle(
        context: Context,
        vm: ChatViewModel?,
        conv: Conversation,
        settings: PetSettings,
        onIssueFound: ((AuditFinding) -> Unit)? = null
    ) {
        if (!settings.autoAuditOnFinish || vm == null) return
        if (conv.archived || conv.readOnly || JarvisPreferences.isJarvisChat(conv.id)) return
        scope.launch {
            runCatching {
                val msgs = readConversationTail(vm, conv)
                val finding = heuristicFinding(conv, msgs) ?: return@launch
                // Avoid spamming identical pending findings for the same chat
                val duplicate = _findings.value.any {
                    it.chatId == conv.id && it.status == Status.PENDING && it.problem == finding.problem
                }
                if (duplicate) return@launch
                val refined = if (settings.aiDeepAudit && finding.severity == Severity.ERROR) {
                    refineWithAi(context, settings, listOf(finding)).firstOrNull() ?: finding
                } else finding
                mergeFindings(listOf(refined))
                _lastAuditTime.value = timeLabel()
                _statusText.value = "Auto-audit flagged: ${conv.title.ifBlank { "Chat" }}"
                onIssueFound?.invoke(refined)
            }.onFailure { Log.w(TAG, "Single audit failed: ${it.message}") }
        }
    }

    /** Updates the editable fix prompt before Tittu approves it. */
    fun updatePrompt(findingId: String, newPrompt: String) {
        _findings.update { list ->
            list.map { if (it.id == findingId && it.status == Status.PENDING) it.copy(suggestedPrompt = newPrompt) else it }
        }
    }

    /** Updates the target agent for a pending finding. */
    fun updateTargetAgent(findingId: String, target: AgentKind) {
        _findings.update { list ->
            list.map { if (it.id == findingId && it.status == Status.PENDING) it.copy(targetAgent = target) else it }
        }
    }

    /** Dismisses a pending finding without sending anything. */
    fun dismiss(findingId: String) {
        _findings.update { list ->
            list.map { if (it.id == findingId) it.copy(status = Status.DISMISSED) else it }
        }
    }

    fun clearResolved() {
        _findings.update { list -> list.filter { it.status == Status.PENDING } }
    }

    /**
     * Explicitly approved by Tittu: sends the finding's prompt to the target chat/agent.
     * Uses JarvisController.sendToChat for the same chat, or JarvisTasks.start when delegating to a different agent.
     */
    fun approveAndSend(
        findingId: String,
        onDone: (String) -> Unit = {}
    ) {
        val item = _findings.value.firstOrNull { it.id == findingId } ?: run {
            onDone("Finding not found")
            return
        }
        val prompt = item.suggestedPrompt.trim()
        if (prompt.isEmpty()) {
            onDone("Prompt cannot be empty")
            return
        }
        scope.launch {
            val result = runCatching {
                if (!JarvisController.isAttached) {
                    error("Jarvis controller is not attached yet — open Reet2.0 main chat once.")
                }
                if (item.targetAgent == item.agent) {
                    JarvisController.sendToChat(item.chatId, prompt)
                } else {
                    val task = JarvisTasks.start(
                        agent = item.targetAgent,
                        goal = "Follow-up fix for chat \"${item.chatTitle}\" (originally ${item.agent.name}):\n\n$prompt",
                        title = "Fix: ${item.chatTitle.take(32)}",
                        modelId = null,
                        projectPath = null
                    )
                    "Started ${item.targetAgent.name} task: ${task.title}"
                }
            }
            val msg = result.getOrElse { it.message ?: "Send failed" }
            val failed = result.isFailure ||
                msg.contains("busy working", ignoreCase = true) ||
                msg.contains("not attached", ignoreCase = true) ||
                msg.contains("failed", ignoreCase = true)
            _findings.update { list ->
                list.map {
                    if (it.id == findingId) it.copy(
                        status = if (failed) Status.FAILED else Status.SENT,
                        resultNote = msg.take(220)
                    ) else it
                }
            }
            _statusText.value = if (failed) "Send failed: ${msg.take(100)}" else "Approved prompt sent!"
            withContext(Dispatchers.Main) { onDone(msg) }
        }
    }

    /** Safe explicit delegation: starts a brand-new task on the selected agent after Tittu taps Send Task. */
    fun delegateNewTask(
        agent: AgentKind,
        goal: String,
        title: String? = null,
        onDone: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) {
            onDone(false, "Write a task goal first")
            return
        }
        if (agent == AgentKind.LOCAL) {
            onDone(false, "Local agent cannot run delegated tasks")
            return
        }
        scope.launch {
            val res = runCatching {
                if (!JarvisController.isAttached) {
                    error("Open the main chat screen once so Reet can connect to agents.")
                }
                val task = JarvisTasks.start(
                    agent = agent,
                    goal = cleanGoal,
                    title = title?.trim()?.takeIf { it.isNotEmpty() } ?: cleanGoal.take(36),
                    modelId = null,
                    projectPath = null
                )
                "Task started on ${agent.name}: ${task.title}"
            }
            val ok = res.isSuccess
            val msg = res.getOrElse { it.message ?: "Could not start task" }
            _statusText.value = msg.take(120)
            withContext(Dispatchers.Main) { onDone(ok, msg) }
        }
    }

    fun pendingCount(): Int = _findings.value.count { it.status == Status.PENDING }

    fun compactVoiceSummary(): String {
        val pending = _findings.value.filter { it.status == Status.PENDING }
        if (pending.isEmpty()) return "Koi pending audit issue nahi hai Tittu!"
        val top = pending.first()
        return "${pending.size} pending issue hai. Top: ${top.chatTitle} — ${top.problem.take(70)}. Pets settings se approve karke fix bhej do!"
    }

    // ------------------------------------------------------------------ internals

    private suspend fun readConversationTail(vm: ChatViewModel, c: Conversation): List<ChatMessage> = runCatching {
        val all = if (vm.currentConversation.value?.id == c.id && !vm.hasOlderMessages(c.id)) {
            vm.messages.value
        } else {
            JarvisController.readChat(c.id)
        }
        all.takeLast(TAIL_MSG_LIMIT)
    }.getOrDefault(emptyList())

    private fun heuristicFinding(c: Conversation, msgs: List<ChatMessage>): AuditFinding? {
        val title = c.title.takeIf { it.isNotBlank() && it != "New Chat" } ?: "Untitled Chat"
        val last = msgs.lastOrNull() ?: return null
        val lastReadable = msgs.asReversed().firstNotNullOfOrNull { m ->
            JarvisText.readable(m)?.takeIf { it.isNotBlank() }?.let { m to it }
        }

        // 1) Failed tool calls in the latest assistant turn
        val failedTools = msgs.takeLast(4)
            .flatMap { it.toolCalls }
            .filter {
                it.status.contains("fail", ignoreCase = true) ||
                    it.status.contains("error", ignoreCase = true) ||
                    it.status.contains("denied", ignoreCase = true)
            }
        if (failedTools.isNotEmpty()) {
            val sample = failedTools.last()
            val detail = listOf(sample.name, sample.command.take(90)).filter { it.isNotBlank() }.joinToString(": ")
            return AuditFinding(
                chatId = c.id,
                chatTitle = title,
                agent = c.agent,
                severity = Severity.ERROR,
                problem = "Tool failed ($detail)",
                suggestedPrompt = "The last tool call failed ($detail). Inspect the error output, fix the root cause with the minimal change needed, and report back clearly."
            )
        }

        // 2) Error text in the latest assistant message
        if (lastReadable != null && lastReadable.first.role == MessageRole.ASSISTANT) {
            val text = lastReadable.second
            val errMatch = errorRegex.find(text)
            if (errMatch != null) {
                val snippet = extractSnippet(text, errMatch.range.first)
                return AuditFinding(
                    chatId = c.id,
                    chatTitle = title,
                    agent = c.agent,
                    severity = Severity.ERROR,
                    problem = snippet.take(140),
                    suggestedPrompt = "Audit the error seen in your last reply (\"${snippet.take(180)}\"). Find the root cause, apply a clean targeted fix, and verify what changed."
                )
            }
            val warnMatch = incompleteRegex.find(text)
            if (warnMatch != null) {
                val snippet = extractSnippet(text, warnMatch.range.first)
                return AuditFinding(
                    chatId = c.id,
                    chatTitle = title,
                    agent = c.agent,
                    severity = Severity.WARN,
                    problem = "Unfinished / blocked: ${snippet.take(120)}",
                    suggestedPrompt = "Review the unfinished item from your previous reply (\"${snippet.take(160)}\") and complete the next concrete step safely."
                )
            }
        }

        // 3) User message left unanswered when chat is not running
        if (!c.isRunning && !c.notFullyIdle && last.role == MessageRole.USER) {
            val ageMs = System.currentTimeMillis() - last.createdAt
            if (ageMs > 60_000L) {
                val req = last.content.trim().take(120)
                return AuditFinding(
                    chatId = c.id,
                    chatTitle = title,
                    agent = c.agent,
                    severity = Severity.WARN,
                    problem = "Unanswered prompt: ${req.ifBlank { "(empty)" }}",
                    suggestedPrompt = "You did not complete the previous user request: \"$req\". Please resume and finish it concisely."
                )
            }
        }

        return null
    }

    private fun extractSnippet(text: String, hitIdx: Int): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        val safeIdx = hitIdx.coerceIn(0, (clean.length - 1).coerceAtLeast(0))
        val start = (safeIdx - 45).coerceAtLeast(0)
        val end = (safeIdx + 115).coerceAtMost(clean.length)
        return clean.substring(start, end).trim()
    }

    private suspend fun refineWithAi(
        context: Context,
        settings: PetSettings,
        initial: List<AuditFinding>
    ): List<AuditFinding> {
        val payload = JSONArray().apply {
            initial.take(6).forEach { f ->
                put(
                    JSONObject()
                        .put("chatId", f.chatId)
                        .put("title", f.chatTitle)
                        .put("agent", f.agent.name)
                        .put("problem", f.problem)
                        .put("draftPrompt", f.suggestedPrompt)
                )
            }
        }
        val prompt = """
You are Reet, a careful engineering supervisor auditing chat issues.
Given this JSON array of detected chat issues:
$payload

Return ONLY a valid JSON array (no markdown fences) where each object has:
{"chatId":"...","problem":"short crisp issue in English/Hinglish (max 110 chars)","suggestedPrompt":"clear actionable fix prompt for the coding agent"}
        """.trimIndent()

        val raw = runCatching { PetVoiceChat.askRawText(context, prompt, settings) }.getOrNull() ?: return initial
        val jsonText = raw
            .replace(Regex("```(?:json)?"), "")
            .replace("```", "")
            .trim()
        val start = jsonText.indexOf('[')
        val end = jsonText.lastIndexOf(']')
        if (start < 0 || end <= start) return initial
        return runCatching {
            val arr = JSONArray(jsonText.substring(start, end + 1))
            val byId = HashMap<String, Pair<String, String>>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("chatId").trim()
                val p = o.optString("problem").trim()
                val sp = o.optString("suggestedPrompt").trim()
                if (id.isNotEmpty() && sp.isNotEmpty()) {
                    byId[id] = p to sp
                }
            }
            initial.map { f ->
                val upd = byId[f.chatId] ?: return@map f
                f.copy(
                    problem = upd.first.ifBlank { f.problem }.take(140),
                    suggestedPrompt = upd.second.take(600)
                )
            }
        }.getOrDefault(initial)
    }

    private fun mergeFindings(incoming: List<AuditFinding>) {
        if (incoming.isEmpty()) return
        _findings.update { cur ->
            val out = cur.toMutableList()
            for (item in incoming) {
                val idx = out.indexOfFirst { it.chatId == item.chatId && it.status == Status.PENDING }
                if (idx >= 0) out[idx] = item else out.add(0, item)
            }
            out.take(MAX_FINDINGS)
        }
    }
}
