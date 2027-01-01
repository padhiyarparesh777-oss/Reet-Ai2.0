package ai.antigem.data.teams.dev

import kotlinx.serialization.Serializable

/**
 * Execution stages of the Autonomous AI Software Development Team workflow:
 * OpenCode (Team Leader, Prompt Engineer, Auditor) + Antigravity (Code Executor).
 */
@Serializable
enum class DevStage(val label: String, val isTerminal: Boolean = false) {
    IDLE("Idle"),
    ANALYZING("Analyzing Request"),
    INSPECTING("Inspecting Codebase"),
    PLANNING("Technical Planning"),
    IMPROVING_PROMPT("Prompt Engineering"),
    WAITING_APPROVAL("Awaiting Approval"),
    IMPLEMENTING("Antigravity Implementing"),
    AUDITING("OpenCode Auditing"),
    VERIFYING("Testing & Build Verification"),
    CORRECTING("Generating Corrections"),
    PAUSED("Paused"),
    COMPLETED("Completed", isTerminal = true),
    FAILED("Failed", isTerminal = true),
    CANCELLED("Cancelled", isTerminal = true);

    val isActive: Boolean get() = this != IDLE && !isTerminal && this != PAUSED
}

/** Task specialization used by [DevModelRouter] to select from already-configured models. */
@Serializable
enum class DevRole(val label: String, val preferredAgent: String) {
    ANALYSIS("Code Analysis", "OPENCODE"),
    PLANNING("Planning", "OPENCODE"),
    PROMPT_ENGINEERING("Prompt Engineering", "OPENCODE"),
    IMPLEMENTATION("Code Execution", "AGY"),
    CODE_REVIEW("Code Review", "OPENCODE"),
    DEBUGGING("Debugging", "OPENCODE"),
    TESTING("Testing & Verification", "OPENCODE")
}

@Serializable
data class DevLogEntry(
    val seq: Long,
    val at: Long,
    val stage: String,
    val agent: String,
    val model: String,
    /** "INFO" | "WARN" | "ERROR" | "OK" */
    val level: String = "INFO",
    val message: String
)

@Serializable
data class DevFileChange(
    val path: String,
    val agent: String,
    val stage: String,
    val iteration: Int,
    val at: Long
)

@Serializable
data class DevVerificationStep(
    val kind: String, // "TEST" | "BUILD"
    val command: String,
    /** "PASSED" | "FAILED" | "SKIPPED" */
    val status: String,
    val exitCode: Int? = null,
    val durationMs: Long = 0L,
    val outputTail: String = ""
)

@Serializable
data class DevVerificationSummary(
    /** "PASSED" | "FAILED" | "SKIPPED" | "PENDING" */
    val buildStatus: String = "PENDING",
    /** "PASSED" | "FAILED" | "SKIPPED" | "PENDING" */
    val testStatus: String = "PENDING",
    val steps: List<DevVerificationStep> = emptyList(),
    val projectKind: String = "unknown"
)

@Serializable
data class DevTaskRecord(
    val runId: String,
    val taskNum: Int,
    val userRequest: String,
    val workspacePath: String,
    val chatId: String? = null,
    val stage: DevStage = DevStage.IDLE,
    /** "OPENCODE" | "AGY" | "SYSTEM" | "" */
    val activeAgent: String = "",
    val currentModel: String = "",
    val activeRole: String = "",
    val fallbackNote: String = "",
    val iteration: Int = 1,
    val maxRetries: Int = 3,
    val paused: Boolean = false,
    val cancelRequested: Boolean = false,
    val startedAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val endedAt: Long? = null,
    val errorMessage: String? = null,
    val approvalReason: String? = null,
    val analysisSummary: String = "",
    val planSummary: String = "",
    val improvedPrompt: String = "",
    val implementationSummary: String = "",
    val reviewVerdict: String = "",
    val reviewFindings: List<String> = emptyList(),
    val verification: DevVerificationSummary = DevVerificationSummary(),
    val filesAnalyzed: List<String> = emptyList(),
    val filesModified: List<String> = emptyList(),
    val fileChanges: List<DevFileChange> = emptyList(),
    val diffSummary: String = "",
    val finalReport: String = "",
    val spokenReport: String = "",
    val logs: List<DevLogEntry> = emptyList()
) {
    val isTerminal: Boolean get() = stage.isTerminal
    val durationMs: Long get() = (endedAt ?: System.currentTimeMillis()) - startedAt
    val errorLogs: List<DevLogEntry> get() = logs.filter { it.level == "ERROR" }
}

/** Persistent user settings for the Autonomous Dev Team (`~/.antigem/teams/dev_team.json`). */
@Serializable
data class DevTeamConfig(
    val enabled: Boolean = true,
    val leaderAgent: String = "OPENCODE",
    val executorAgent: String = "AGY",
    val routeChatboxToDevTeam: Boolean = false,
    val voiceReportEnabled: Boolean = true,
    val voiceSpeakProgress: Boolean = false,
    val maxCorrectionRetries: Int = 3,
    val autoVerifyBuild: Boolean = true,
    val autoVerifyTests: Boolean = true,
    val requireApprovalForDestructive: Boolean = true,
    /**
     * Optional user overrides mapping [DevRole.name] -> configured model id.
     * Blank/missing = automatic selection from the live configured OpenCode & Antigravity models.
     */
    val roleModels: Map<String, String> = emptyMap(),
    val defaultWorkspace: String = "",
    val autoProvisionMembers: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
)

/** Live model snapshot for dashboard & role model picker (derived strictly from existing backends). */
data class DevModelInfo(
    val id: String,
    val displayName: String,
    val agent: String, // "OPENCODE" | "AGY"
    val tier: String,  // "reasoning" | "balanced" | "fast"
    val available: Boolean,
    val cooldownReason: String? = null
)

/** Workspace inspection output produced before OpenCode plans changes. */
data class DevWorkspaceSnapshot(
    val rootPath: String,
    val projectKind: String,
    val fileCount: Int,
    val topFiles: List<String>,
    val gitBranch: String,
    val gitStatusShort: String,
    val gitDiffStat: String,
    val suggestedTestCommand: String?,
    val suggestedBuildCommand: String?
)

/** Active claim held on a file path while an agent writes to it. */
data class DevFileConflict(
    val path: String,
    val heldByRunId: String,
    val heldByAgent: String,
    val since: Long
)
