package ai.antigem.ui.components.pet

import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisManagers
import ai.antigem.data.jarvis.JarvisTasks
import ai.antigem.domain.model.AgentKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates two AI agents working together from the Unified Pet:
 * - Primary builder: Antigravity (AGY)
 * - Parallel code reviewer: OpenCode
 *
 * Activated by voice ("dual mode on" / "do agents saath chalao" / "antigravity aur opencode se ...")
 * and runs both tasks concurrently through [JarvisTasks] so progress shows up live across chats.
 */
object PetDualAgentCoordinator {
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    @Volatile private var lastSummary: String = "Dual agent mode abhi off hai."

    fun setEnabled(on: Boolean): String {
        _enabled.value = on
        lastSummary = if (on) {
            "Dual agent mode ON: Antigravity build karega aur OpenCode saath mein code review karega!"
        } else {
            "Dual agent mode OFF kar diya Tittu."
        }
        return lastSummary
    }

    fun statusSummary(): String {
        val state = if (_enabled.value) "ON" else "OFF"
        return "Dual agent mode $state hai. $lastSummary"
    }

    /**
     * Dispatches [goal] to Antigravity for implementation/answering AND to OpenCode in parallel for code review.
     */
    suspend fun dispatch(goal: String): String {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return "Kya kaam karwana hai Antigravity aur OpenCode se, Tittu?"
        if (!JarvisController.isAttached) return "App bridge abhi start ho raha hai — ek second mein dobara bolo Tittu!"

        val vm = JarvisController.vm
        val enabledAgents = runCatching { vm.enabledAgents.value }.getOrDefault(emptySet())
        val projectPath = IdeDaemonManager.activeProject.value?.path?.takeIf { it.isNotBlank() }

        val hasAgy = enabledAgents.isEmpty() || AgentKind.AGY in enabledAgents
        val hasOpenCode = enabledAgents.isEmpty() || AgentKind.OPENCODE in enabledAgents
        if (!hasAgy && !hasOpenCode) {
            return "Antigravity aur OpenCode dono disabled hain — Settings → Agents mein enable karo!"
        }

        val started = mutableListOf<String>()
        val errors = mutableListOf<String>()

        if (hasAgy) {
            runCatching {
                val task = JarvisTasks.start(
                    agent = AgentKind.AGY,
                    goal = cleanGoal,
                    title = "AGY · ${cleanGoal.take(36)}",
                    modelId = null,
                    projectPath = projectPath,
                    owner = JarvisManagers.VOICE,
                    team = "pet-dual",
                    brief = "You are the primary Antigravity agent invoked from Reet Pet dual-agent mode. Execute the user's request cleanly and concisely. Note that OpenCode is running a parallel code review in the same workspace."
                )
                started += "Antigravity (${task.id.take(6)})"
            }.onFailure { errors += "AGY: ${it.message}" }
        }

        if (hasOpenCode) {
            val reviewGoal = buildString {
                append("Parallel code review requested via Reet Pet while Antigravity works on:\n")
                append(cleanGoal)
                append("\n\nDo NOT make conflicting edits. Inspect the workspace/git diff, check for bugs, edge cases, missing imports, or regressions, and return a concise review report with concrete fixes if any.")
            }
            runCatching {
                val task = JarvisTasks.start(
                    agent = AgentKind.OPENCODE,
                    goal = reviewGoal,
                    title = "OpenCode Review · ${cleanGoal.take(26)}",
                    modelId = null,
                    projectPath = projectPath,
                    owner = JarvisManagers.VOICE,
                    team = "pet-dual",
                    brief = "You are the OpenCode parallel reviewer invoked from Reet Pet dual-agent mode. Perform a read-only, focused code review while Antigravity implements the request."
                )
                started += "OpenCode review (${task.id.take(6)})"
            }.onFailure { errors += "OpenCode: ${it.message}" }
        }

        lastSummary = when {
            started.isNotEmpty() && errors.isEmpty() -> "Dono start ho gaye: ${started.joinToString(" + ")}!"
            started.isNotEmpty() -> "Start hua: ${started.joinToString(" + ")} (warning: ${errors.joinToString("; ")})"
            else -> "Dual agent launch fail hua: ${errors.joinToString("; ")}"
        }
        return lastSummary
    }

    /** Dispatches a focused OpenCode code review task for the active workspace right now. */
    suspend fun dispatchOpenCodeReview(note: String = ""): String {
        if (!JarvisController.isAttached) return "App bridge abhi ready nahi hai Tittu!"
        val projectPath = IdeDaemonManager.activeProject.value?.path?.takeIf { it.isNotBlank() }
        val focus = note.trim().ifBlank { "recent changes and git diff" }
        return runCatching {
            val task = JarvisTasks.start(
                agent = AgentKind.OPENCODE,
                goal = "Review $focus carefully without modifying files. Highlight bugs, edge cases, missing imports/permissions, and suggest exact fixes.",
                title = "OpenCode Review",
                modelId = null,
                projectPath = projectPath,
                owner = JarvisManagers.VOICE,
                team = "pet-dual",
                brief = "Read-only code review triggered via Reet Pet voice command."
            )
            lastSummary = "OpenCode code review start kar diya (${task.id.take(6)})!"
            lastSummary
        }.getOrElse { e ->
            "OpenCode review start nahi ho paya: ${e.message}"
        }
    }
}
