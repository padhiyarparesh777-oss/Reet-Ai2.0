package ai.antigem.data.teams.dev

import android.util.Log
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.remote.PromptExpansion
import ai.antigem.data.system.AgentAnalyticsCollector
import ai.antigem.data.teams.Access
import ai.antigem.data.teams.ChatLine
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamJson
import ai.antigem.data.teams.engine.EngineRunner
import ai.antigem.data.teams.engine.EngineSession
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.data.teams.mcp.TeamTools
import ai.antigem.data.teams.run.TurnRunner
import ai.antigem.data.teams.safety.TeamNeeds
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.MessageRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Autonomous AI Software Development Team orchestrator:
 * - **OpenCode** acts as Team Leader, Codebase Analyst, Prompt Engineer, Code Auditor & Debugger.
 * - **Antigravity** acts as the primary Code Executor.
 *
 * Reuses existing [TeamCore.engine], [TurnRunner], [DevModelRouter], [DevWorkspaceGuard],
 * [TeamNeeds], [DevVoiceReporter], and [TeamsDb] persistence. Never simulates progress.
 */
object DevTeamOrchestrator {
    private const val TAG = "DevTeamOrchestrator"
    private const val MAX_LOGS_PER_RUN = 300
    private const val MAX_HISTORY = 50

    private val c get() = TeamCore

    private val _config = MutableStateFlow(DevTeamConfig())
    val config: StateFlow<DevTeamConfig> = _config.asStateFlow()

    private val _currentRun = MutableStateFlow<DevTaskRecord?>(null)
    val currentRun: StateFlow<DevTaskRecord?> = _currentRun.asStateFlow()

    private val _history = MutableStateFlow<List<DevTaskRecord>>(emptyList())
    val history: StateFlow<List<DevTaskRecord>> = _history.asStateFlow()

    private val _activeConflicts = MutableStateFlow<List<DevFileConflict>>(emptyList())
    val activeConflicts: StateFlow<List<DevFileConflict>> = _activeConflicts.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val activeSessions = ConcurrentHashMap<String, EngineSession>()
    private val pauseGates = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val pausedStages = ConcurrentHashMap<String, DevStage>()
    private val approvalGates = ConcurrentHashMap<String, CompletableDeferred<Pair<Boolean, String>>>()
    private val logSeq = AtomicLong(1L)
    private val historyLock = Any()

    @Volatile private var initialized = false

    fun init() {
        if (!c.attached) return
        if (initialized) {
            reload()
            return
        }
        initialized = true
        reload()
    }

    fun reload() {
        if (!c.attached) return
        runCatching { _config.value = c.files.readDevTeamConfig() }
        runCatching {
            val saved = c.db.devRuns(MAX_HISTORY).map { rec ->
                // Recover orphaned active runs after an app restart so the dashboard never spins forever
                if (!rec.isTerminal && !jobs.containsKey(rec.runId)) {
                    val recovered = appendLog(
                        rec.copy(
                            stage = DevStage.FAILED,
                            endedAt = System.currentTimeMillis(),
                            errorMessage = "Interrupted because the app restarted while this task was running.",
                            activeAgent = "",
                            paused = false
                        ),
                        "WARN", "SYSTEM", "", "Recovered orphaned run as FAILED after app restart."
                    )
                    runCatching {
                        val json = TeamJson.encodeToString(DevTaskRecord.serializer(), recovered)
                        c.db.putDevRun(recovered.runId, recovered.taskNum, recovered.stage.name, recovered.startedAt, recovered.updatedAt, json)
                    }
                    recovered
                } else {
                    rec
                }
            }
            synchronized(historyLock) {
                _history.value = saved
                if (_currentRun.value == null) {
                    _currentRun.value = saved.firstOrNull { !it.isTerminal } ?: saved.firstOrNull()
                }
            }
        }.onFailure { Log.w(TAG, "Failed to reload dev runs: ${it.message}") }
    }

    fun updateConfig(newConfig: DevTeamConfig) {
        val clamped = newConfig.copy(
            maxCorrectionRetries = newConfig.maxCorrectionRetries.coerceIn(1, 6),
            updatedAt = System.currentTimeMillis()
        )
        _config.value = clamped
        if (c.attached) {
            c.files.writeDevTeamConfig(clamped)
            c.bump()
        }
    }

    fun leaderAgentKind(cfg: DevTeamConfig = _config.value): AgentKind =
        AgentKind.entries.firstOrNull { it != AgentKind.LOCAL && it.name.equals(cfg.leaderAgent, true) }
            ?: AgentKind.OPENCODE

    fun executorAgentKind(cfg: DevTeamConfig = _config.value): AgentKind =
        AgentKind.entries.firstOrNull { it != AgentKind.LOCAL && it.name.equals(cfg.executorAgent, true) }
            ?: AgentKind.AGY

    fun enabledAgentOptions(): List<AgentKind> =
        if (!c.attached) listOf(AgentKind.OPENCODE, AgentKind.AGY)
        else c.vm.enabledAgents.value.filter { it != AgentKind.LOCAL }.ifEmpty { listOf(AgentKind.OPENCODE, AgentKind.AGY) }

    fun setLeaderAgent(agent: AgentKind) {
        if (agent == AgentKind.LOCAL) return
        updateConfig(_config.value.copy(leaderAgent = agent.name))
    }

    fun setExecutorAgent(agent: AgentKind) {
        if (agent == AgentKind.LOCAL) return
        updateConfig(_config.value.copy(executorAgent = agent.name))
    }

    fun setRouteChatbox(enabled: Boolean) {
        updateConfig(_config.value.copy(routeChatboxToDevTeam = enabled))
    }

    fun resolveWorkspace(explicit: String? = null): String {
        val cfg = _config.value
        val active = runCatching { IdeDaemonManager.activeProject.value?.path }.getOrNull()
        // Never silently fall back to the whole home directory: the executor gets write access to the workspace.
        return explicit?.takeIf { it.isNotBlank() }
            ?: active?.takeIf { it.isNotBlank() }
            ?: cfg.defaultWorkspace.takeIf { it.isNotBlank() }
            ?: ""
    }

    // ------------------------------------------------------------------ public controls

    /** Starts a real autonomous OpenCode + Antigravity run for [userRequest]. Returns the created run ID. */
    fun submitRequest(userRequest: String, workspacePath: String? = null, chatId: String? = null): Result<DevTaskRecord> = runCatching {
        check(c.attached) { "Teams is not ready yet" }
        val clean = userRequest.trim()
        require(clean.isNotEmpty()) { "Development request cannot be empty" }
        val cfg = _config.value
        val ws = resolveWorkspace(workspacePath)
        require(ws.isNotBlank()) { "No project workspace selected. Open a project or set the Dev Team workspace in Settings → Teams → Autonomous Dev Team." }
        require(File(ws).isDirectory) { "Workspace does not exist or is not a folder: $ws" }
        // One active writer per workspace. Two runs editing the same tree concurrently would corrupt each other's
        // work; the dashboard offers Pause/Resume or Cancel, or wait for task #N to finish first.
        val wsKey = runCatching { File(ws).canonicalPath }.getOrDefault(ws).trimEnd('/')
        if (cfg.autoProvisionMembers) {
            val hasConflict = synchronized(historyLock) { findActiveWorkspaceRunLocked(wsKey) != null }
            if (!hasConflict) runCatching { ensureDevTeamMembers() }
        }
        val leaderAgent = leaderAgentKind(cfg)
        val run = synchronized(historyLock) {
            findActiveWorkspaceRunLocked(wsKey)
                ?.let { active -> error("Task #${active.taskNum} is already running in this workspace. Wait for it, or pause/cancel it first.") }
            val runId = "dev_" + UUID.randomUUID().toString().replace("-", "").take(10)
            val taskNum = (_history.value.maxOfOrNull { it.taskNum } ?: 0) + 1
            val created = appendLog(
                DevTaskRecord(
                    runId = runId,
                    taskNum = taskNum,
                    userRequest = clean,
                    workspacePath = ws,
                    chatId = chatId,
                    stage = DevStage.ANALYZING,
                    activeAgent = leaderAgent.name,
                    activeRole = DevRole.ANALYSIS.name,
                    maxRetries = cfg.maxCorrectionRetries,
                    startedAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                ),
                "INFO", "SYSTEM", "", "Started Autonomous Dev Team task #$taskNum in $ws"
            )
            persistLocked(created)
            _currentRun.value = created
            created
        }
        if (c.attached) c.bump()
        val runId = run.runId
        val taskNum = run.taskNum
        postChatLine(chatId, "Dev Team #$taskNum started: ${clean.take(120)}\nWorkspace: $ws", level = 1)

        val job = c.scope.launch {
            executePipeline(runId, clean, ws, chatId)
        }
        jobs[runId] = job
        run
    }

    fun pause(runId: String) {
        val run = findRun(runId) ?: return
        if (run.isTerminal || run.paused) return
        pausedStages[runId] = run.stage
        pauseGates[runId] = CompletableDeferred()
        val updated = appendLog(run.copy(paused = true, stage = DevStage.PAUSED), "WARN", "SYSTEM", "", "Execution paused by user.")
        persist(updated)
    }

    fun resume(runId: String) {
        val run = findRun(runId) ?: return
        if (!run.paused) return
        val prevStage = pausedStages.remove(runId) ?: DevStage.ANALYZING
        val updated = appendLog(run.copy(paused = false, stage = prevStage), "INFO", "SYSTEM", "", "Execution resumed by user.")
        persist(updated)
        pauseGates.remove(runId)?.complete(Unit)
    }

    fun cancel(runId: String) {
        val run = findRun(runId) ?: return
        if (run.isTerminal) return
        val marked = appendLog(run.copy(cancelRequested = true, paused = false), "WARN", "SYSTEM", "", "Cancellation requested by user.")
        persist(marked)
        pauseGates.remove(runId)?.complete(Unit)
        approvalGates.remove(runId)?.complete(false to "Cancelled by user")
        TeamNeeds.drop("dev-$runId")
        activeSessions[runId]?.let { s -> c.scope.launch { runCatching { s.stop() } } }
        jobs[runId]?.cancel()
    }

    fun resolveApproval(runId: String, approved: Boolean, note: String? = null) {
        approvalGates.remove(runId)?.complete(approved to note.orEmpty())
        TeamNeeds.drop("dev-$runId")
    }

    fun selectRun(runId: String) {
        findRun(runId)?.let { _currentRun.value = it }
    }

    fun deleteHistoryEntry(runId: String) {
        if (jobs.containsKey(runId)) return
        if (c.attached) runCatching { c.db.deleteDevRun(runId) }
        synchronized(historyLock) {
            val updated = _history.value.filterNot { it.runId == runId }
            _history.value = updated
            if (_currentRun.value?.runId == runId) _currentRun.value = updated.firstOrNull()
        }
    }

    suspend fun speakRunReport(runId: String, force: Boolean = true) {
        val run = findRun(runId) ?: return
        DevVoiceReporter.speakCompletion(run, _config.value, force = force)
    }

    /** Optional helper: provisions visible Lead (OpenCode) + Executor (Antigravity) members in Teams. */
    fun ensureDevTeamMembers(): Result<String> = runCatching {
        check(c.attached) { "Teams is not ready yet" }
        val members = c.members.value
        val lead = members.firstOrNull { it.name.equals("LeadOpenCode", true) }
            ?: c.createMember(
                TeamCore.NewMember(
                    name = "LeadOpenCode",
                    agent = AgentKind.OPENCODE,
                    role = "Team Leader, Prompt Engineer & Auditor",
                    about = "Analyzes requests, plans changes, writes specs for Antigravity, audits diffs, and drives verification loops.",
                    access = Access.READ
                )
            ).getOrThrow()
        val executor = members.firstOrNull { it.name.equals("ExecAGY", true) }
            ?: c.createMember(
                TeamCore.NewMember(
                    name = "ExecAGY",
                    agent = AgentKind.AGY,
                    role = "Primary Code Executor",
                    about = "Implements approved technical specifications in the workspace and reports modified files and results.",
                    access = Access.EDIT
                )
            ).getOrThrow()
        val existingTeam = c.teams.value.firstOrNull { it.name.equals("Dev Team", true) }
        if (existingTeam == null) {
            c.createTeam(
                name = "Dev Team",
                purpose = "Autonomous AI software development team (OpenCode Leader + Antigravity Executor).",
                leadId = lead.id,
                memberIds = listOf(lead.id, executor.id)
            ).getOrThrow()
        }
        "Dev Team ready: ${lead.name} (OpenCode Lead) + ${executor.name} (Antigravity Executor)."
    }

    // ------------------------------------------------------------------ autonomous pipeline

    private suspend fun executePipeline(runId: String, userRequest: String, workspacePath: String, chatId: String?) {
        val cfg = _config.value
        val leader = leaderAgentKind(cfg)
        val executor = executorAgentKind(cfg)
        var run = findRun(runId) ?: return
        try {
            // Check availability upfront before wasting turns
            val leaderReachable = DevModelRouter.isAgentReachable(c.vm, leader)
            val execReachable = DevModelRouter.isAgentReachable(c.vm, executor)
            if (!leaderReachable) {
                run = appendLog(run, "WARN", leader.name, "", "${MemberHealth.agentName(leader)} is ${DevModelRouter.agentStatusLabel(c.vm, leader)}. Will try available fallback where possible.")
            }
            if (!execReachable) {
                error("${MemberHealth.agentName(executor)} executor is ${DevModelRouter.agentStatusLabel(c.vm, executor)}. Ensure it is enabled and online.")
            }
            persist(run)

            // 1. ANALYZING (Leader)
            run = awaitIfPaused(runId, run)
            run = setStage(run, DevStage.ANALYZING, leader.name, DevRole.ANALYSIS)
            DevVoiceReporter.speakProgress("Analyzing request started.", cfg)
            val analysisPrompt = buildString {
                appendLine("You are the AI Team Leader (${MemberHealth.agentName(leader)}) for Reet AI 2.0 Autonomous Development Team.")
                appendLine("Analyze this user development request thoroughly. Do NOT modify files.")
                appendLine("Return concise sections: SUMMARY, SCOPE, RISKS, KEY_QUESTIONS_OR_ASSUMPTIONS.")
                appendLine()
                appendLine("Workspace: $workspacePath")
                appendLine("User request:")
                appendLine(userRequest)
            }
            val analysisRes = runRoleTurn(runId, leader, DevRole.ANALYSIS, workspacePath, Access.READ, analysisPrompt, cfg)
            run = findRun(runId) ?: run
            run = run.copy(
                analysisSummary = analysisRes.text.take(4_000),
                currentModel = analysisRes.model,
                fallbackNote = analysisRes.fallbackNote
            )
            run = appendLog(run, "OK", analysisRes.agent.name, analysisRes.model, "Analysis complete (${analysisRes.durationMs / 1000}s).")
            persist(run)

            // 2. INSPECTING (Real workspace scan + git snapshot)
            run = awaitIfPaused(runId, run)
            run = setStage(run, DevStage.INSPECTING, "SYSTEM", DevRole.ANALYSIS)
            val snapshot = DevWorkspaceGuard.inspect(workspacePath)
            val baselineGitFiles = DevWorkspaceGuard.gitStatusFiles(workspacePath)
            run = run.copy(filesAnalyzed = snapshot.topFiles)
            run = appendLog(
                run, "INFO", "SYSTEM", "",
                "Scanned ${snapshot.fileCount} files (${snapshot.projectKind}${if (snapshot.gitBranch.isNotBlank()) ", branch ${snapshot.gitBranch}" else ""})."
            )
            persist(run)

            // 3. PLANNING (Leader)
            run = awaitIfPaused(runId, run)
            run = setStage(run, DevStage.PLANNING, leader.name, DevRole.PLANNING)
            val planPrompt = buildString {
                appendLine("You are the AI Team Leader & Architect (${MemberHealth.agentName(leader)}). Do NOT modify files.")
                appendLine("Create a minimal, safe technical plan that preserves existing working code and follows repository conventions.")
                appendLine("Return sections: APPROACH, FILES_TO_CHANGE, DEPENDENCIES, EDGE_CASES, VERIFICATION_PLAN.")
                appendLine()
                appendLine("User request: $userRequest")
                appendLine("Analysis: ${run.analysisSummary.take(2_500)}")
                appendLine("Project kind: ${snapshot.projectKind}, files (${snapshot.fileCount}):")
                appendLine(snapshot.topFiles.take(80).joinToString("\n"))
                if (snapshot.gitStatusShort.isNotBlank()) appendLine("Current git status:\n${snapshot.gitStatusShort}")
                if (snapshot.suggestedTestCommand != null) appendLine("Detected test cmd: ${snapshot.suggestedTestCommand}")
                if (snapshot.suggestedBuildCommand != null) appendLine("Detected build cmd: ${snapshot.suggestedBuildCommand}")
            }
            val planRes = runRoleTurn(runId, leader, DevRole.PLANNING, workspacePath, Access.READ, planPrompt, cfg)
            run = findRun(runId) ?: run
            run = run.copy(planSummary = planRes.text.take(5_000), currentModel = planRes.model, fallbackNote = planRes.fallbackNote)
            run = appendLog(run, "OK", planRes.agent.name, planRes.model, "Technical plan ready.")
            persist(run)

            // Safety gate: explicit user approval for destructive / deploy / credential-touching work
            if (cfg.requireApprovalForDestructive) {
                val risk = DevWorkspaceGuard.safetyRiskReason(userRequest)
                    ?: DevWorkspaceGuard.safetyRiskReason(planRes.text)
                if (risk != null) {
                    run = requestApproval(run, risk)
                    val (approved, note) = approvalGates.getOrPut(runId) { CompletableDeferred() }.await()
                    if (!approved) {
                        throw CancellationException("Denied by user: ${note.ifBlank { risk }}")
                    }
                    run = appendLog(run.copy(approvalReason = null), "OK", "SYSTEM", "", "User approved risky operation: ${note.ifBlank { risk }}")
                    persist(run)
                }
            }

            // 4. IMPROVING_PROMPT (Leader as Prompt Engineer)
            run = awaitIfPaused(runId, run)
            run = setStage(run, DevStage.IMPROVING_PROMPT, leader.name, DevRole.PROMPT_ENGINEERING)
            val specPrompt = buildString {
                appendLine("You are a senior Prompt Engineer (${MemberHealth.agentName(leader)}). Do NOT edit files.")
                appendLine("Rewrite the user's request into a crystal-clear, executable technical specification for ${MemberHealth.agentName(executor)} (the Code Executor).")
                appendLine("Preserve existing working behavior. Be concrete: exact file paths, function/class changes, edge cases, safety constraints, and acceptance checks.")
                appendLine()
                appendLine("Original request:\n$userRequest")
                appendLine()
                appendLine("Technical plan:\n${run.planSummary.take(4_000)}")
            }
            val specRes = runRoleTurn(runId, leader, DevRole.PROMPT_ENGINEERING, workspacePath, Access.READ, specPrompt, cfg)
            run = findRun(runId) ?: run
            run = run.copy(improvedPrompt = specRes.text.take(6_000), currentModel = specRes.model, fallbackNote = specRes.fallbackNote)
            run = appendLog(run, "OK", specRes.agent.name, specRes.model, "Improved implementation specification ready for Antigravity.")
            persist(run)

            // Re-check improved spec for any risky instructions introduced during prompt engineering
            if (cfg.requireApprovalForDestructive) {
                val specRisk = DevWorkspaceGuard.safetyRiskReason(specRes.text)
                if (specRisk != null && run.approvalReason == null) {
                    run = requestApproval(run, specRisk)
                    val (approved, note) = approvalGates.getOrPut(runId) { CompletableDeferred() }.await()
                    if (!approved) {
                        throw CancellationException("Denied by user: ${note.ifBlank { specRisk }}")
                    }
                    run = appendLog(run.copy(approvalReason = null), "OK", "SYSTEM", "", "User approved risky spec step: ${note.ifBlank { specRisk }}")
                    persist(run)
                }
            }

            // 5–8. IMPLEMENT → AUDIT → VERIFY → CORRECT LOOP (bounded by maxCorrectionRetries)
            var currentSpec = run.improvedPrompt.ifBlank { userRequest }
            val maxIter = cfg.maxCorrectionRetries.coerceIn(1, 6)
            var iteration = 1
            var finalPassed = false
            var lastAuditPass = false

            while (iteration <= maxIter) {
                run = awaitIfPaused(runId, run)
                run = run.copy(iteration = iteration)

                // Check & claim planned file locks to detect concurrent edits
                val targetHints = extractMentionedPaths(currentSpec, snapshot.topFiles)
                val conflicts = DevWorkspaceGuard.claimFiles(runId, executor.name, targetHints)
                _activeConflicts.value = DevWorkspaceGuard.activeConflicts()
                if (conflicts.isNotEmpty()) {
                    val desc = conflicts.joinToString { "${it.path} (${it.heldByAgent} on ${it.heldByRunId.take(8)})" }
                    run = appendLog(run, "WARN", "SYSTEM", "", "Concurrent file conflict detected: $desc")
                    persist(run)
                }

                // 5. IMPLEMENTING (Executor)
                run = setStage(run, DevStage.IMPLEMENTING, executor.name, DevRole.IMPLEMENTATION)
                DevVoiceReporter.speakProgress("${MemberHealth.agentName(executor)} implementation iteration $iteration started.", cfg)
                val implPrompt = buildString {
                    appendLine("You are ${MemberHealth.agentName(executor)}, the primary Code Executor in Reet AI 2.0 Autonomous Development Team.")
                    appendLine("Workspace: $workspacePath")
                    appendLine("Follow existing architecture and conventions. Do NOT blindly rewrite working code.")
                    appendLine("NEVER perform destructive commands, production deploys, or expose credentials without explicit approval.")
                    if (conflicts.isNotEmpty()) {
                        appendLine("WARNING: Avoid overwriting unrelated edits on locked files: ${conflicts.joinToString { it.path }}")
                    }
                    appendLine("After making changes, list every modified/created file path clearly and report any errors.")
                    appendLine()
                    appendLine("IMPLEMENTATION SPECIFICATION (Iteration $iteration/$maxIter):")
                    appendLine(currentSpec)
                }
                val implRes = runRoleTurn(runId, executor, DevRole.IMPLEMENTATION, workspacePath, Access.EDIT, implPrompt, cfg)
                val afterGitFiles = DevWorkspaceGuard.gitStatusFiles(workspacePath)
                val newlyChanged = (afterGitFiles - baselineGitFiles + implRes.editedFiles).filter { it.isNotBlank() }.distinct()
                val diffSnippet = DevWorkspaceGuard.gitDiffSnippet(workspacePath)
                run = findRun(runId) ?: run
                val mergedModified = (run.filesModified + newlyChanged).distinct()
                val newChangeRecords = newlyChanged.map {
                    DevFileChange(it, implRes.agent.name, DevStage.IMPLEMENTING.name, iteration, System.currentTimeMillis())
                }
                run = run.copy(
                    implementationSummary = implRes.text.take(5_000),
                    filesModified = mergedModified,
                    fileChanges = (run.fileChanges + newChangeRecords).takeLast(120),
                    diffSummary = diffSnippet.take(3_000),
                    currentModel = implRes.model,
                    fallbackNote = implRes.fallbackNote
                )
                run = appendLog(
                    run, "OK", implRes.agent.name, implRes.model,
                    "Implementation iteration $iteration finished (${newlyChanged.size} files touched)."
                )
                persist(run)

                // 6. AUDITING (Leader)
                run = awaitIfPaused(runId, run)
                run = setStage(run, DevStage.AUDITING, leader.name, DevRole.CODE_REVIEW)
                val auditPrompt = buildString {
                    appendLine("You are the Code Auditor & Reviewer (${MemberHealth.agentName(leader)}). Do NOT modify files.")
                    appendLine("Audit ${MemberHealth.agentName(executor)}'s changes against the user's request and specification.")
                    appendLine("Check for: bugs, regressions, missing imports/wiring, security flaws, credential leaks, and broken existing behavior.")
                    appendLine("Start your reply strictly with either:")
                    appendLine("VERDICT: PASS")
                    appendLine("or")
                    appendLine("VERDICT: ISSUES")
                    appendLine("Then list concrete findings prefixed with '- '.")
                    appendLine()
                    appendLine("User request: $userRequest")
                    appendLine("Modified files: ${run.filesModified.joinToString().ifBlank { "none detected" }}")
                    appendLine("Executor summary:\n${implRes.text.take(3_000)}")
                    if (diffSnippet.isNotBlank()) {
                        appendLine()
                        appendLine("Actual git diff:\n${diffSnippet.take(5_500)}")
                    }
                }
                val auditRes = runRoleTurn(runId, leader, DevRole.CODE_REVIEW, workspacePath, Access.READ, auditPrompt, cfg)
                val parsedVerdict = parseAuditVerdict(auditRes.text)
                lastAuditPass = parsedVerdict.first
                run = findRun(runId) ?: run
                run = run.copy(
                    reviewVerdict = if (lastAuditPass) "PASS" else "ISSUES",
                    reviewFindings = parsedVerdict.second,
                    currentModel = auditRes.model,
                    fallbackNote = auditRes.fallbackNote
                )
                run = appendLog(
                    run, if (lastAuditPass) "OK" else "WARN", auditRes.agent.name, auditRes.model,
                    "Audit verdict: ${run.reviewVerdict} (${parsedVerdict.second.size} findings)."
                )
                persist(run)

                // 7. VERIFYING (Real test & build commands)
                run = awaitIfPaused(runId, run)
                run = setStage(run, DevStage.VERIFYING, "SYSTEM", DevRole.TESTING)
                val verify = DevWorkspaceGuard.verify(workspacePath, cfg)
                val verifyFailed = verify.buildStatus == "FAILED" || verify.testStatus == "FAILED"
                run = run.copy(verification = verify)
                run = appendLog(
                    run,
                    if (verifyFailed) "ERROR" else "OK",
                    "SYSTEM",
                    "",
                    "Verification complete: test=${verify.testStatus}, build=${verify.buildStatus} (${verify.projectKind})."
                )
                persist(run)

                // Decide: done or correction loop
                if (lastAuditPass && !verifyFailed) {
                    finalPassed = true
                    break
                }
                if (iteration >= maxIter) {
                    run = appendLog(
                        run, "ERROR", "SYSTEM", "",
                        "Reached retry limit ($maxIter). Stopping automatic corrections to prevent an infinite loop."
                    )
                    persist(run)
                    break
                }

                // 8. CORRECTING (Leader generates targeted fix instructions)
                run = awaitIfPaused(runId, run)
                run = setStage(run, DevStage.CORRECTING, leader.name, DevRole.DEBUGGING)
                val fixPrompt = buildString {
                    appendLine("You are the Lead Debugger (${MemberHealth.agentName(leader)}). Do NOT edit files.")
                    appendLine("Generate focused, exact correction instructions for ${MemberHealth.agentName(executor)} to fix ONLY the issues and/or failing verification checks below.")
                    appendLine()
                    appendLine("Original request: $userRequest")
                    appendLine("Audit verdict: ${run.reviewVerdict}")
                    if (run.reviewFindings.isNotEmpty()) appendLine("Findings:\n${run.reviewFindings.joinToString("\n") { "- $it" }}")
                    verify.steps.filter { it.status == "FAILED" }.forEach { step ->
                        appendLine()
                        appendLine("Failed ${step.kind} command: ${step.command} (exit=${step.exitCode})")
                        appendLine(step.outputTail.take(2_000))
                    }
                }
                val fixRes = runRoleTurn(runId, leader, DevRole.DEBUGGING, workspacePath, Access.READ, fixPrompt, cfg)
                currentSpec = fixRes.text.take(6_000).ifBlank { currentSpec }
                run = findRun(runId) ?: run
                run = appendLog(run, "INFO", fixRes.agent.name, fixRes.model, "Correction instructions prepared for iteration ${iteration + 1}.")
                persist(run)
                if (cfg.requireApprovalForDestructive) {
                    val fixRisk = DevWorkspaceGuard.safetyRiskReason(currentSpec)
                    if (fixRisk != null) {
                        run = requestApproval(run, fixRisk)
                        val (approved, note) = approvalGates.getOrPut(runId) { CompletableDeferred() }.await()
                        if (!approved) {
                            throw CancellationException("Denied by user: ${note.ifBlank { fixRisk }}")
                        }
                        run = appendLog(run.copy(approvalReason = null), "OK", "SYSTEM", "", "User approved risky correction step: ${note.ifBlank { fixRisk }}")
                        persist(run)
                    }
                }
                iteration++
            }

            val finalStage = if (finalPassed) DevStage.COMPLETED else DevStage.FAILED
            checkCancelled(runId)
            val errMsg = when {
                finalPassed -> null
                run.verification.buildStatus == "FAILED" || run.verification.testStatus == "FAILED" ->
                    "Build/test verification failed after $iteration iteration(s)."
                !lastAuditPass ->
                    "Code audit reported unresolved issues after $iteration iteration(s)."
                else -> "Run did not pass verification."
            }
            val lastAgent = run.activeAgent.takeIf { it.isNotBlank() && it != "SYSTEM" } ?: executor.name
            val finalReport = buildFinalReport(run.copy(stage = finalStage, errorMessage = errMsg))
            val spoken = DevVoiceReporter.buildCompletionMessage(run.copy(stage = finalStage, errorMessage = errMsg))
            run = run.copy(
                stage = finalStage,
                endedAt = System.currentTimeMillis(),
                errorMessage = errMsg,
                finalReport = finalReport,
                spokenReport = spoken,
                activeAgent = "",
                activeRole = "",
                paused = false
            )
            run = appendLog(
                run,
                if (finalPassed) "OK" else "ERROR",
                "SYSTEM",
                "",
                if (finalPassed) "Autonomous Dev Team completed task #${run.taskNum}." else "Autonomous Dev Team failed: $errMsg"
            )
            persist(run)
            recordRunAnalytics(run, success = finalPassed, fallbackAgent = lastAgent)
            postChatLine(chatId, finalReport, level = 2)
            DevVoiceReporter.speakCompletion(run, cfg)
        } catch (ce: CancellationException) {
            var cur = findRun(runId) ?: run
            cur = cur.copy(
                stage = DevStage.CANCELLED,
                endedAt = System.currentTimeMillis(),
                errorMessage = ce.message ?: "Cancelled",
                activeAgent = "",
                paused = false
            )
            cur = cur.copy(spokenReport = DevVoiceReporter.buildCompletionMessage(cur))
            cur = appendLog(cur, "WARN", "SYSTEM", "", "Run cancelled: ${ce.message ?: "user request"}")
            persist(cur)
            postChatLine(chatId, "Dev Team #${cur.taskNum} cancelled: ${ce.message ?: "by user"}", level = 1)
            DevVoiceReporter.speakCompletion(cur, cfg)
        } catch (t: Throwable) {
            val msg = t.message ?: t.javaClass.simpleName
            Log.w(TAG, "Pipeline failed for $runId: $msg", t)
            var cur = findRun(runId) ?: run
            val lastAgent = cur.activeAgent.takeIf { it.isNotBlank() && it != "SYSTEM" } ?: executor.name
            cur = cur.copy(
                stage = DevStage.FAILED,
                endedAt = System.currentTimeMillis(),
                errorMessage = msg,
                activeAgent = "",
                paused = false
            )
            cur = cur.copy(finalReport = buildFinalReport(cur), spokenReport = DevVoiceReporter.buildCompletionMessage(cur))
            cur = appendLog(cur, "ERROR", "SYSTEM", "", "Fatal error: $msg")
            persist(cur)
            recordRunAnalytics(cur, success = false, fallbackAgent = lastAgent)
            postChatLine(chatId, "Dev Team #${cur.taskNum} failed: $msg", level = 2)
            DevVoiceReporter.speakCompletion(cur, cfg)
        } finally {
            DevWorkspaceGuard.releaseRunFiles(runId)
            _activeConflicts.value = DevWorkspaceGuard.activeConflicts()
            activeSessions.remove(runId)?.let { runCatching { it.release() } }
            pauseGates.remove(runId)
            pausedStages.remove(runId)
            approvalGates.remove(runId)
            TeamNeeds.drop("dev-$runId")
            jobs.remove(runId)
        }
    }

    private data class RoleTurnResult(
        val agent: AgentKind,
        val model: String,
        val text: String,
        val durationMs: Long,
        val editedFiles: List<String>,
        val fallbackNote: String
    )

    private suspend fun runRoleTurn(
        runId: String,
        preferredAgent: AgentKind,
        role: DevRole,
        workspacePath: String,
        access: String,
        prompt: String,
        config: DevTeamConfig
    ): RoleTurnResult {
        val agents = buildList {
            if (DevModelRouter.isAgentReachable(c.vm, preferredAgent)) add(preferredAgent)
            val leader = leaderAgentKind(config)
            val executor = executorAgentKind(config)
            val fallbackAgent = if (preferredAgent == leader) executor else leader
            if (fallbackAgent != preferredAgent && DevModelRouter.isAgentReachable(c.vm, fallbackAgent)) {
                add(fallbackAgent)
            }
        }
        if (agents.isEmpty()) error("Selected Dev Team agents are not currently reachable.")

        val errors = mutableListOf<String>()
        for ((agentIdx, agent) in agents.withIndex()) {
            val models = DevModelRouter.pickChain(c.vm, agent, role, config)
            for ((modelIdx, modelId) in models.withIndex()) {
                checkCancelled(runId)
                val fallbackNote = when {
                    agentIdx > 0 -> "Fallback agent ${agent.name} (${modelId.ifBlank { "default" }})"
                    modelIdx > 0 -> "Fallback model ${modelId.ifBlank { "default" }}"
                    else -> ""
                }
                findRun(runId)?.let { cur ->
                    val updated = cur.copy(
                        activeAgent = agent.name,
                        currentModel = modelId.ifBlank { "default" },
                        activeRole = role.name,
                        fallbackNote = fallbackNote
                    )
                    persist(if (fallbackNote.isNotBlank()) appendLog(updated, "WARN", agent.name, modelId, fallbackNote) else updated)
                }

                val sessionId = "dev_${role.name.lowercase()}_${UUID.randomUUID().toString().take(8)}"
                val setup = EngineRunner.Setup(
                    key = "$sessionId:$modelId:$access",
                    sessionId = sessionId,
                    persona = "You are acting as ${role.label} inside Reet AI 2.0 Autonomous Development Team. Keep output structured, concise, and factual. Never expose secrets.",
                    token = "",
                    access = access,
                    folder = workspacePath.takeIf { it.isNotBlank() },
                    model = modelId,
                    effort = "",
                    title = "DevTeam · ${role.label}"
                )

                val session: EngineSession = try {
                    c.engine.start(agent, setup, allowGlobal = c.globalAllowed(agent))
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    val err = "${agent.name}/${modelId.ifBlank { "default" }} start failed: ${t.message}"
                    errors += err
                    DevModelRouter.recordFailure(agent, modelId, t.message ?: "start failed")
                    continue
                }

                activeSessions[runId] = session
                var edited: List<String> = emptyList()
                val outcome = try {
                    val fullPrompt = if (c.engine.personaInMessage(agent)) PromptExpansion.hidden(setup.persona) + prompt else prompt
                    TurnRunner.run(session, fullPrompt)
                } finally {
                    edited = extractEditedFiles(session)
                    activeSessions.remove(runId)
                    runCatching { session.release() }
                }

                if (outcome.status == "done" && outcome.text.isNotBlank()) {
                    DevModelRouter.recordSuccess(agent, modelId)
                    return RoleTurnResult(
                        agent = agent,
                        model = modelId.ifBlank { "default" },
                        text = TeamTools.redact(outcome.text.trim()),
                        durationMs = outcome.endedAt - outcome.startedAt,
                        editedFiles = edited,
                        fallbackNote = fallbackNote
                    )
                }
                val err = "${agent.name}/${modelId.ifBlank { "default" }} ${outcome.status}: ${outcome.error ?: "empty response"}"
                errors += err
                DevModelRouter.recordFailure(agent, modelId, outcome.error ?: outcome.status)
                findRun(runId)?.let { cur ->
                    persist(appendLog(cur, "WARN", agent.name, modelId, "Model attempt failed, trying fallback: ${outcome.error ?: outcome.status}"))
                }
            }
        }
        error("All configured models failed for ${role.label}: ${errors.joinToString(" | ").take(400)}")
    }

    private suspend fun extractEditedFiles(session: EngineSession): List<String> = runCatching {
        session.messages()
            .filter { it.role == MessageRole.ASSISTANT }
            .flatMap { it.toolCalls }
            .filter { it.toolType.name.contains("EDIT") || it.toolType.name.contains("WRITE") }
            .map { it.command.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }.getOrDefault(emptyList())

    private suspend fun awaitIfPaused(runId: String, current: DevTaskRecord): DevTaskRecord {
        checkCancelled(runId)
        val gate = pauseGates[runId] ?: return current
        gate.await()
        checkCancelled(runId)
        return findRun(runId) ?: current
    }

    private fun checkCancelled(runId: String) {
        if (findRun(runId)?.cancelRequested == true) {
            throw CancellationException("Cancelled by user")
        }
    }

    private fun findActiveWorkspaceRunLocked(wsKey: String): DevTaskRecord? =
        _history.value.firstOrNull {
            !it.isTerminal &&
                runCatching { File(it.workspacePath).canonicalPath }.getOrDefault(it.workspacePath).trimEnd('/') == wsKey
        }

    private fun recordRunAnalytics(run: DevTaskRecord, success: Boolean, fallbackAgent: String) {
        runCatching {
            val app = c.app
            val agent = run.activeAgent.ifBlank { fallbackAgent }
            val tokens = AgentAnalyticsCollector.estimateTokens(
                buildString {
                    append(run.userRequest)
                    append(run.analysisSummary)
                    append(run.planSummary)
                    append(run.improvedPrompt)
                    append(run.implementationSummary)
                    append(run.finalReport)
                }
            )
            AgentAnalyticsCollector.recordTurn(
                context = app,
                agent = agent,
                latencyMs = run.durationMs,
                success = success,
                tokens = tokens,
                error = if (success) null else run.errorMessage
            )
        }
    }

    private fun requestApproval(run: DevTaskRecord, reason: String): DevTaskRecord {
        val updated = appendLog(
            run.copy(stage = DevStage.WAITING_APPROVAL, approvalReason = reason),
            "WARN", "SYSTEM", "", "Approval required: $reason"
        )
        persist(updated)
        TeamNeeds.add(
            id = "dev-${run.runId}",
            kind = "dev_approval",
            memberId = null,
            taskId = null,
            chatId = null,
            itemId = run.runId,
            text = "Autonomous Dev Team #${run.taskNum} paused for safety approval:\n$reason\n\nRequest: ${run.userRequest.take(240)}",
            tool = "dev_team",
            why = "Safety gate in Autonomous Dev Team"
        )
        return updated
    }

    private fun setStage(run: DevTaskRecord, stage: DevStage, agent: String, role: DevRole): DevTaskRecord {
        val updated = appendLog(
            run.copy(stage = stage, activeAgent = agent, activeRole = role.name),
            "INFO", agent, run.currentModel, "Stage → ${stage.label}"
        )
        persist(updated)
        return updated
    }

    private fun appendLog(run: DevTaskRecord, level: String, agent: String, model: String, message: String): DevTaskRecord {
        val entry = DevLogEntry(
            seq = logSeq.getAndIncrement(),
            at = System.currentTimeMillis(),
            stage = run.stage.name,
            agent = agent,
            model = model,
            level = level,
            message = TeamTools.redact(message.take(600))
        )
        val trimmed = (run.logs + entry).takeLast(MAX_LOGS_PER_RUN)
        return run.copy(logs = trimmed, updatedAt = entry.at)
    }

    private fun persist(run: DevTaskRecord) {
        synchronized(historyLock) {
            persistLocked(run)
        }
        if (c.attached) c.bump()
    }

    private fun persistLocked(run: DevTaskRecord) {
        val stamped = run.copy(updatedAt = System.currentTimeMillis())
        if (_currentRun.value?.runId == stamped.runId || _currentRun.value == null) {
            _currentRun.value = stamped
        }
        val list = _history.value.toMutableList()
        val idx = list.indexOfFirst { it.runId == stamped.runId }
        if (idx >= 0) list[idx] = stamped else list.add(0, stamped)
        _history.value = list.sortedByDescending { it.startedAt }.take(MAX_HISTORY)
        if (c.attached) {
            runCatching {
                val json = TeamJson.encodeToString(DevTaskRecord.serializer(), stamped)
                c.db.putDevRun(stamped.runId, stamped.taskNum, stamped.stage.name, stamped.startedAt, stamped.updatedAt, json)
            }.onFailure { Log.w(TAG, "Failed to persist dev run ${stamped.runId}: ${it.message}") }
        }
    }

    private fun findRun(runId: String): DevTaskRecord? =
        _currentRun.value?.takeIf { it.runId == runId } ?: _history.value.firstOrNull { it.runId == runId }

    private fun postChatLine(chatId: String?, text: String, level: Int) {
        if (chatId.isNullOrBlank() || !c.attached) return
        runCatching {
            c.db.addLine(ChatLine(chatId = chatId, speaker = "core", text = text, level = level))
            c.bump()
        }
    }

    private fun parseAuditVerdict(text: String): Pair<Boolean, List<String>> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() }
        val firstLine = lines.firstOrNull()?.uppercase().orEmpty()
        val pass = firstLine.contains("VERDICT: PASS") || (firstLine.startsWith("PASS") && !firstLine.contains("ISSUES"))
        val findings = lines
            .dropWhile { it.uppercase().startsWith("VERDICT:") || it.uppercase() == "PASS" || it.uppercase() == "ISSUES" }
            .map { it.removePrefix("- ").removePrefix("* ").trim() }
            .filter { it.isNotBlank() }
            .take(15)
        return pass to findings
    }

    private fun extractMentionedPaths(spec: String, knownFiles: List<String>): List<String> =
        knownFiles.filter { path -> path.length > 4 && spec.contains(path) }.take(20)

    private fun buildFinalReport(run: DevTaskRecord): String = buildString {
        appendLine("Autonomous Dev Team Report · Task #${run.taskNum} · ${run.stage.label}")
        appendLine("Request: ${run.userRequest}")
        appendLine("Workspace: ${run.workspacePath}")
        appendLine("Iterations: ${run.iteration}/${run.maxRetries} · Duration: ${run.durationMs / 1000}s")
        appendLine()
        appendLine("Verification: Build=${run.verification.buildStatus} · Tests=${run.verification.testStatus} (${run.verification.projectKind})")
        if (run.verification.buildStatus == "SKIPPED" && run.verification.testStatus == "SKIPPED") {
            appendLine("Note: Local build/test toolchain was unavailable on this device; verification was SKIPPED, not passed.")
        }
        appendLine("OpenCode Audit: ${run.reviewVerdict.ifBlank { "not run" }}")
        if (run.reviewFindings.isNotEmpty()) {
            appendLine("Findings:")
            run.reviewFindings.take(8).forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("Modified files (${run.filesModified.size}):")
        if (run.filesModified.isEmpty()) appendLine("- None detected via git/tool diff")
        else run.filesModified.forEach { f ->
            val owners = run.fileChanges.filter { it.path == f }.map { it.agent }.distinct().joinToString("/")
            appendLine("- $f${if (owners.isNotBlank()) " ($owners)" else ""}")
        }
        if (run.errorMessage != null) {
            appendLine()
            appendLine("Error: ${run.errorMessage}")
        }
    }.trim()
}
