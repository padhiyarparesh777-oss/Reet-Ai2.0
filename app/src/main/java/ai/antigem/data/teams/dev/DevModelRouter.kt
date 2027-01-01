package ai.antigem.data.teams.dev

import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.ui.chat.ChatViewModel
import java.util.concurrent.ConcurrentHashMap

/**
 * Selects the best model per [DevRole] using ONLY the user's already-configured
 * OpenCode and Antigravity models from [ChatViewModel]. Zero duplicate model configs.
 * Tracks short cooldowns on model failures so retries fall back cleanly.
 */
object DevModelRouter {
    private const val COOLDOWN_MS = 10 * 60_000L

    private data class FailureRecord(val reason: String, val until: Long)

    private val cooldowns = ConcurrentHashMap<String, FailureRecord>()

    private fun key(agent: AgentKind, modelId: String) = "${agent.name}:$modelId"

    fun recordFailure(agent: AgentKind, modelId: String, reason: String) {
        if (modelId.isBlank()) return
        cooldowns[key(agent, modelId)] = FailureRecord(reason.take(120), System.currentTimeMillis() + COOLDOWN_MS)
    }

    fun recordSuccess(agent: AgentKind, modelId: String) {
        if (modelId.isBlank()) return
        cooldowns.remove(key(agent, modelId))
    }

    fun cooldownReason(agent: AgentKind, modelId: String): String? {
        val rec = cooldowns[key(agent, modelId)] ?: return null
        if (System.currentTimeMillis() > rec.until) {
            cooldowns.remove(key(agent, modelId))
            return null
        }
        return rec.reason
    }

    fun clearCooldowns() {
        cooldowns.clear()
    }

    /** Returns live configured models for all non-local enabled agents with health & capability tier. */
    fun availableModels(vm: ChatViewModel): List<DevModelInfo> =
        AgentKind.entries
            .filter { it != AgentKind.LOCAL && it in vm.enabledAgents.value }
            .flatMap { agent ->
                val online = isAgentReachable(vm, agent)
                MemberHealth.modelsOf(vm, agent).map { m ->
                    val cd = cooldownReason(agent, m.id)
                    DevModelInfo(
                        id = m.id,
                        displayName = m.displayName.ifBlank { m.id },
                        agent = agent.name,
                        tier = classifyTier(m),
                        available = online && cd == null,
                        cooldownReason = cd
                    )
                }
            }

    /**
     * Ordered fallback list of model IDs for [agent] and [role]:
     * 1. Explicit user override in [config.roleModels] (if still configured)
     * 2. Best capability-matched configured model (avoiding cooled-down models)
     * 3. Agent's current default model
     * 4. Remaining configured models (healthy first, then cooled-down last)
     */
    fun pickChain(vm: ChatViewModel, agent: AgentKind, role: DevRole, config: DevTeamConfig): List<String> {
        val models = MemberHealth.modelsOf(vm, agent)
        val defaultId = when (agent) {
            AgentKind.OPENCODE -> vm.openCodeBackend.resolvedDefaultModel().ifBlank { vm.openCodeBackend.selectedModelId.value }
            AgentKind.AGY -> vm.agyBackend.selectedModelId.value
            AgentKind.CLAUDE -> vm.claudeBackend.selectedModelId.value
            AgentKind.CODEX -> vm.codexPrefs.model.value
            AgentKind.DSH -> vm.dshBackend.selectedModelId.value
            AgentKind.LOCAL -> ""
        }
        val override = config.roleModels[role.name].orEmpty().trim()
        val wantedTier = when (role) {
            DevRole.PLANNING, DevRole.PROMPT_ENGINEERING, DevRole.CODE_REVIEW, DevRole.DEBUGGING -> "reasoning"
            DevRole.IMPLEMENTATION -> "balanced"
            DevRole.ANALYSIS, DevRole.TESTING -> "fast"
        }

        val scored = models.sortedWith(
            compareByDescending<AiModel> { cooldownReason(agent, it.id) == null }
                .thenByDescending { tierScore(classifyTier(it), wantedTier) }
                .thenByDescending { it.id == defaultId || it.isDefault }
                .thenByDescending { it.contextLimit }
        ).map { it.id }

        val chain = LinkedHashSet<String>()
        if (override.isNotBlank() && (models.isEmpty() || models.any { it.id == override })) {
            chain += override
        }
        // Prefer healthy models matching the role first
        scored.filter { cooldownReason(agent, it) == null }.forEach { chain += it }
        if (defaultId.isNotBlank()) chain += defaultId
        // Append cooled-down models as absolute last resort so a run isn't stuck if all cooled down
        scored.forEach { chain += it }
        // Empty string lets the agent backend fall back to its own configured default
        if (chain.isEmpty()) chain += ""
        return chain.toList()
    }

    fun isAgentReachable(vm: ChatViewModel, agent: AgentKind): Boolean {
        if (agent == AgentKind.LOCAL || agent !in vm.enabledAgents.value) return false
        return when (agent) {
            AgentKind.OPENCODE -> !vm.openCodeBackend.state.value.isBlocking
            AgentKind.AGY -> vm.systemConnectionState.value.isHubOnline
            AgentKind.CLAUDE -> !vm.claudeAccount.state.value.isBlocking
            AgentKind.CODEX -> !vm.codexBackend.state.value.isBlocking
            AgentKind.DSH -> !vm.dshBackend.state.value.isBlocking
            AgentKind.LOCAL -> false
        }
    }

    fun agentStatusLabel(vm: ChatViewModel, agent: AgentKind): String {
        if (agent == AgentKind.LOCAL) return "Unsupported"
        if (agent !in vm.enabledAgents.value) return "Disabled"
        return when (agent) {
            AgentKind.OPENCODE -> {
                val st = vm.openCodeBackend.state.value
                if (st.isBlocking) "Offline (${st.label})" else "Ready"
            }
            AgentKind.AGY -> if (vm.systemConnectionState.value.isHubOnline) "Ready" else "Offline"
            AgentKind.CLAUDE -> {
                val st = vm.claudeAccount.state.value
                if (st.isBlocking) "Offline (${st.label})" else "Ready"
            }
            AgentKind.CODEX -> {
                val st = vm.codexBackend.state.value
                if (st.isBlocking) "Offline (${st.label})" else "Ready"
            }
            AgentKind.DSH -> {
                val st = vm.dshBackend.state.value
                if (st.isBlocking) "Offline (${st.label})" else "Ready"
            }
            AgentKind.LOCAL -> "Unsupported"
        }
    }

    /** Heuristic capability classification for live model IDs (no hardcoded list of model names). */
    private fun classifyTier(model: AiModel): String {
        val id = "${model.id} ${model.displayName} ${model.levelKey}".lowercase()
        return when {
            id.contains("opus") || id.contains("o3") || id.contains("o1") ||
                id.contains("r1") || id.contains("reasoning") || id.contains("thinking") ||
                id.contains("pro") || id.contains("xhigh") || id.contains("high") ||
                id.contains("sonnet") || id.contains("gpt-5") || id.contains("codex") ||
                id.contains("helium") -> "reasoning"
            id.contains("flash") || id.contains("mini") || id.contains("haiku") ||
                id.contains("nano") || id.contains("lite") || id.contains("fast") ||
                id.contains("small") -> "fast"
            else -> "balanced"
        }
    }

    private fun tierScore(actual: String, wanted: String): Int = when {
        actual == wanted -> 3
        wanted == "reasoning" && actual == "balanced" -> 2
        wanted == "balanced" && actual == "reasoning" -> 2
        wanted == "fast" && actual == "balanced" -> 2
        else -> 1
    }
}
