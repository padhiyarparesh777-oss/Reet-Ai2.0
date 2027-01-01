package ai.antigem.ui.teams

import ai.antigem.data.teams.dev.DevLogEntry
import ai.antigem.data.teams.dev.DevModelRouter
import ai.antigem.data.teams.dev.DevStage
import ai.antigem.data.teams.dev.DevTaskRecord
import ai.antigem.data.teams.dev.DevTeamOrchestrator
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.theme.ChatType
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val PIPELINE_STAGES = listOf(
    DevStage.ANALYZING to "Analyze",
    DevStage.INSPECTING to "Inspect",
    DevStage.PLANNING to "Plan",
    DevStage.IMPROVING_PROMPT to "Spec",
    DevStage.IMPLEMENTING to "Code",
    DevStage.AUDITING to "Audit",
    DevStage.VERIFYING to "Verify",
    DevStage.COMPLETED to "Done"
)

/** Compact live strip shown across Teams tabs whenever an autonomous dev run is active. */
@Composable
internal fun DevTeamStatusBanner(onOpenDashboard: () -> Unit) {
    val run by DevTeamOrchestrator.currentRun.collectAsState()
    val active = run?.takeIf { !it.isTerminal } ?: return
    val isWaiting = active.stage == DevStage.WAITING_APPROVAL
    val bg = if (isWaiting) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer
    val fg = if (isWaiting) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(onClick = onOpenDashboard)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp), tint = fg)
        Column(Modifier.weight(1f)) {
            Text(
                "Dev Team #${active.taskNum} · ${active.stage.label}",
                style = MaterialTheme.typography.labelLarge,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                listOfNotNull(
                    active.activeAgent.takeIf { it.isNotBlank() },
                    active.currentModel.takeIf { it.isNotBlank() },
                    "Iter ${active.iteration}/${active.maxRetries}"
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = fg.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(L.teams.dev.view, style = MaterialTheme.typography.labelLarge, color = fg)
    }
}

/**
 * Live Autonomous AI Software Development Team Dashboard.
 * Displays real backend states from [DevTeamOrchestrator] and [DevModelRouter] — zero simulated progress.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DevTeamDashboard(
    vm: ChatViewModel,
    bars: PaddingValues,
    notices: @Composable () -> Unit
) {
    val current by DevTeamOrchestrator.currentRun.collectAsState()
    val history by DevTeamOrchestrator.history.collectAsState()
    val config by DevTeamOrchestrator.config.collectAsState()
    val conflicts by DevTeamOrchestrator.activeConflicts.collectAsState()
    val scope = rememberCoroutineScope()

    var requestText by rememberSaveable { mutableStateOf("") }
    var detailTab by rememberSaveable { mutableStateOf("logs") }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val running = current?.let { !it.isTerminal && !it.paused } == true
    LaunchedEffect(running) {
        while (running) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val enabledAgents by vm.enabledAgents.collectAsState()
    val ocState by vm.openCodeBackend.state.collectAsState()
    val ocModels by vm.openCodeBackend.availableModels.collectAsState()
    val hubState by vm.systemConnectionState.collectAsState()
    val agyModels by vm.agyBackend.enabledModels.collectAsState()
    val models = remember(enabledAgents, ocState, ocModels, hubState, agyModels, current?.updatedAt) {
        DevModelRouter.availableModels(vm)
    }
    val ocStatus = remember(enabledAgents, ocState) { DevModelRouter.agentStatusLabel(vm, AgentKind.OPENCODE) }
    val agyStatus = remember(enabledAgents, hubState) { DevModelRouter.agentStatusLabel(vm, AgentKind.AGY) }
    val workspace = remember(current?.workspacePath) { DevTeamOrchestrator.resolveWorkspace() }

    TeamsList(bars, notices) {
        // 1. Single-prompt autonomous launcher
        item("launcher") {
            TeamsRow {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(L.teams.dev.dashboardTitle, style = ChatType.title, modifier = Modifier.weight(1f))
                    }
                    Text(
                        "OpenCode (Lead · Plan · Audit) → Antigravity (Code Executor)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        StatusChip("OpenCode: $ocStatus", ok = ocStatus == "Ready")
                        StatusChip("AGY: $agyStatus", ok = agyStatus == "Ready")
                        StatusChip("Models: ${models.count { it.available }}/${models.size}", ok = models.any { it.available })
                    }
                    Text(
                        "Workspace: ${workspace.ifBlank { "default" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    OutlinedTextField(
                        value = requestText,
                        onValueChange = { requestText = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 5,
                        label = { Text(L.teams.dev.requestPrompt) },
                        placeholder = { Text(L.teams.dev.requestPlaceholder) }
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Retries: ${config.maxCorrectionRetries} · Voice: ${if (config.voiceReportEnabled) "On" else "Off"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            enabled = requestText.isNotBlank(),
                            onClick = {
                                val req = requestText.trim()
                                DevTeamOrchestrator.submitRequest(req, workspacePath = workspace)
                                    .onSuccess {
                                        requestText = ""
                                        AppToastHelper.showToast("Started Dev Team #${it.taskNum}", ChatToastType.SUCCESS)
                                    }
                                    .onFailure {
                                        AppToastHelper.showToast(it.message ?: "Failed to start", ChatToastType.ERROR)
                                    }
                            }
                        ) {
                            Icon(Icons.Outlined.Send, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(L.teams.dev.runTask)
                        }
                    }
                }
            }
        }

        // 2. Active / selected run card
        val run = current
        if (run != null) {
            item("active_run") {
                TeamsRow {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val elapsedSec = ((run.endedAt ?: nowMs) - run.startedAt).coerceAtLeast(0L) / 1000L
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "#${run.taskNum} · ${run.stage.label}",
                                    style = ChatType.title,
                                    color = when (run.stage) {
                                        DevStage.FAILED -> MaterialTheme.colorScheme.error
                                        DevStage.COMPLETED -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                Text(
                                    run.userRequest,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                formatDuration(elapsedSec),
                                style = MaterialTheme.typography.labelLarge,
                                fontFamily = FontFamily.Monospace
                            )
                        }

                        if (!run.isTerminal && !run.paused) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)))
                        }

                        // Pipeline stage strip
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val currentIdx = pipelineIndex(run.stage)
                            PIPELINE_STAGES.forEachIndexed { idx, (st, short) ->
                                val done = run.stage == DevStage.COMPLETED || (currentIdx > idx && run.stage != DevStage.FAILED)
                                val active = st == run.stage || (run.stage == DevStage.CORRECTING && st == DevStage.IMPLEMENTING)
                                StatusChip(
                                    label = short,
                                    ok = done,
                                    active = active,
                                    error = run.stage == DevStage.FAILED && idx == currentIdx
                                )
                            }
                        }

                        // Live metrics grid
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (run.activeAgent.isNotBlank()) StatusChip("Agent: ${run.activeAgent}", active = true)
                            if (run.currentModel.isNotBlank()) StatusChip("Model: ${run.currentModel}")
                            if (run.activeRole.isNotBlank()) StatusChip("Role: ${run.activeRole}")
                            StatusChip("Iteration: ${run.iteration}/${run.maxRetries}")
                            StatusChip(
                                "Build: ${run.verification.buildStatus}",
                                ok = run.verification.buildStatus == "PASSED",
                                error = run.verification.buildStatus == "FAILED"
                            )
                            StatusChip(
                                "Tests: ${run.verification.testStatus}",
                                ok = run.verification.testStatus == "PASSED",
                                error = run.verification.testStatus == "FAILED"
                            )
                            if (run.reviewVerdict.isNotBlank()) {
                                StatusChip(
                                    "Audit: ${run.reviewVerdict}",
                                    ok = run.reviewVerdict == "PASS",
                                    error = run.reviewVerdict == "ISSUES"
                                )
                            }
                        }

                        if (run.fallbackNote.isNotBlank()) {
                            Text(
                                run.fallbackNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }

                        if (conflicts.isNotEmpty()) {
                            Text(
                                "Active file locks: ${conflicts.joinToString { "${it.path} (${it.heldByAgent})" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        if (run.stage == DevStage.WAITING_APPROVAL && run.approvalReason != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Safety approval required", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                                    Text(run.approvalReason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { DevTeamOrchestrator.resolveApproval(run.runId, true) }) { Text("Approve") }
                                        OutlinedButton(onClick = { DevTeamOrchestrator.resolveApproval(run.runId, false, "Denied from dashboard") }) { Text("Deny") }
                                    }
                                }
                            }
                        }

                        // Real runtime controls
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (!run.isTerminal) {
                                if (run.paused) {
                                    OutlinedButton(onClick = { DevTeamOrchestrator.resume(run.runId) }) {
                                        Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(L.teams.dev.resume)
                                    }
                                } else {
                                    OutlinedButton(onClick = { DevTeamOrchestrator.pause(run.runId) }) {
                                        Icon(Icons.Outlined.Pause, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(L.teams.dev.pause)
                                    }
                                }
                                OutlinedButton(
                                    onClick = { DevTeamOrchestrator.cancel(run.runId) },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) {
                                    Icon(Icons.Outlined.Cancel, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(L.teams.dev.cancel)
                                }
                            }
                            OutlinedButton(onClick = { scope.launch { DevTeamOrchestrator.speakRunReport(run.runId, force = true) } }) {
                                Icon(Icons.Outlined.VolumeUp, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(L.teams.dev.speakReport)
                            }
                            if (run.isTerminal) {
                                TextButton(onClick = {
                                    DevTeamOrchestrator.submitRequest(run.userRequest, run.workspacePath)
                                        .onSuccess { AppToastHelper.showToast("Rerunning as #${it.taskNum}", ChatToastType.INFO) }
                                }) {
                                    Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(L.teams.dev.rerun)
                                }
                            }
                        }

                        run.errorMessage?.let { err ->
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            // 3. Detailed inspector tabs (Logs / Errors / Files / Findings / Report / Models)
            item("inspector_tabs") {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val tabs = listOf(
                        "logs" to "Logs (${run.logs.size})",
                        "errors" to "Errors (${run.errorLogs.size})",
                        "files" to "Files (${run.filesModified.size}/${run.filesAnalyzed.size})",
                        "findings" to "Audit (${run.reviewFindings.size})",
                        "report" to "Report",
                        "models" to "Models (${models.size})"
                    )
                    tabs.forEach { (id, label) ->
                        FilterChip(
                            selected = detailTab == id,
                            onClick = { detailTab = id },
                            label = { Text(label) },
                            shape = RoundedCornerShape(50)
                        )
                    }
                }
            }

            item("inspector_body") {
                TeamsRow {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (detailTab) {
                            "logs" -> LogList(run.logs.asReversed())
                            "errors" -> {
                                val errs = run.errorLogs.asReversed()
                                if (errs.isEmpty()) Text("No errors recorded for #${run.taskNum}.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                else LogList(errs)
                            }
                            "files" -> FilesInspector(run)
                            "findings" -> FindingsInspector(run)
                            "report" -> ReportInspector(run)
                            "models" -> ModelsInspector(models)
                        }
                    }
                }
            }
        } else {
            item("empty_run") {
                TeamsEmpty(L.teams.dev.emptyHint)
            }
        }

        // 4. Persistent execution history
        if (history.isNotEmpty()) {
            item("history_header") {
                Text(
                    "Task History (${history.size})",
                    style = ChatType.section,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 6.dp)
                )
            }
            items(history, key = { "hist:${it.runId}" }) { item ->
                val selected = item.runId == current?.runId
                TeamsRow {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { DevTeamOrchestrator.selectRun(item.runId) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            when (item.stage) {
                                DevStage.COMPLETED -> Icons.Outlined.CheckCircle
                                DevStage.FAILED -> Icons.Outlined.ErrorOutline
                                else -> Icons.Outlined.Code
                            },
                            null,
                            Modifier.size(20.dp),
                            tint = when {
                                item.stage == DevStage.COMPLETED -> MaterialTheme.colorScheme.primary
                                item.stage == DevStage.FAILED -> MaterialTheme.colorScheme.error
                                selected -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                "#${item.taskNum} · ${item.userRequest}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${item.stage.label} · ${item.filesModified.size} files · Build ${item.verification.buildStatus} · ${formatDuration(item.durationMs / 1000L)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (item.isTerminal) {
                            IconButton(onClick = { DevTeamOrchestrator.deleteHistoryEntry(item.runId) }) {
                                Icon(Icons.Outlined.DeleteOutline, "Delete run", Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogList(logs: List<DevLogEntry>) {
    if (logs.isEmpty()) {
        Text("No logs yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            logs.take(120).forEach { e ->
                val color = when (e.level) {
                    "ERROR" -> MaterialTheme.colorScheme.error
                    "WARN" -> MaterialTheme.colorScheme.tertiary
                    "OK" -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurface
                }
                Column {
                    Text(
                        "${fmt.format(Date(e.at))} · ${e.agent.ifBlank { "SYS" }}${if (e.model.isNotBlank()) "/${e.model}" else ""} · ${e.stage}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(e.message, style = MaterialTheme.typography.bodySmall, color = color)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            }
        }
    }
}

@Composable
private fun FilesInspector(run: DevTaskRecord) {
    Text("Modified files (${run.filesModified.size})", style = MaterialTheme.typography.titleSmall)
    if (run.filesModified.isEmpty()) {
        Text("No modified files detected yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        run.filesModified.forEach { path ->
            val owners = run.fileChanges.filter { it.path == path }.map { it.agent }.distinct().joinToString(", ")
            Text(
                "• $path${if (owners.isNotBlank()) "  [$owners]" else ""}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    Text("Analyzed files (${run.filesAnalyzed.size})", style = MaterialTheme.typography.titleSmall)
    if (run.filesAnalyzed.isEmpty()) {
        Text("Workspace scan has not completed yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        run.filesAnalyzed.take(60).forEach { path ->
            Text("· $path", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun FindingsInspector(run: DevTaskRecord) {
    Text("OpenCode Audit: ${run.reviewVerdict.ifBlank { "Pending" }}", style = MaterialTheme.typography.titleSmall)
    if (run.reviewFindings.isEmpty()) {
        Text("No audit findings recorded yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        run.reviewFindings.forEach { f ->
            Text("• $f", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (run.verification.steps.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text("Verification Steps", style = MaterialTheme.typography.titleSmall)
        run.verification.steps.forEach { step ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "${step.kind}: ${step.status} · ${step.command}${step.exitCode?.let { " (exit=$it)" } ?: ""}",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (step.status == "FAILED") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
                if (step.outputTail.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            step.outputTail.take(600),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportInspector(run: DevTaskRecord) {
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (run.finalReport.isNotBlank()) {
                Text("Final Report", style = MaterialTheme.typography.titleSmall)
                Text(run.finalReport, style = MaterialTheme.typography.bodySmall)
            }
            if (run.improvedPrompt.isNotBlank()) {
                Text("OpenCode Technical Spec", style = MaterialTheme.typography.titleSmall)
                Text(run.improvedPrompt.take(2_500), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (run.planSummary.isNotBlank()) {
                Text("Technical Plan", style = MaterialTheme.typography.titleSmall)
                Text(run.planSummary.take(2_000), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (run.finalReport.isBlank() && run.improvedPrompt.isBlank() && run.planSummary.isBlank()) {
                Text("Report will appear once OpenCode and Antigravity complete their stages.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ModelsInspector(models: List<ai.antigem.data.teams.dev.DevModelInfo>) {
    if (models.isEmpty()) {
        Text("No live models loaded from OpenCode or Antigravity yet. Configure them in Settings → Agents.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    models.forEach { m ->
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(8.dp).clip(CircleShape).background(
                    if (m.available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(m.displayName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${m.agent} · ${m.tier}${m.cooldownReason?.let { " · cooldown: $it" } ?: ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
    }
}

@Composable
private fun StatusChip(label: String, ok: Boolean = false, active: Boolean = false, error: Boolean = false) {
    val bg = when {
        error -> MaterialTheme.colorScheme.errorContainer
        active -> MaterialTheme.colorScheme.primaryContainer
        ok -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val fg = when {
        error -> MaterialTheme.colorScheme.onErrorContainer
        active -> MaterialTheme.colorScheme.onPrimaryContainer
        ok -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun pipelineIndex(stage: DevStage): Int = when (stage) {
    DevStage.ANALYZING -> 0
    DevStage.INSPECTING -> 1
    DevStage.PLANNING, DevStage.WAITING_APPROVAL -> 2
    DevStage.IMPROVING_PROMPT -> 3
    DevStage.IMPLEMENTING, DevStage.CORRECTING -> 4
    DevStage.AUDITING -> 5
    DevStage.VERIFYING -> 6
    DevStage.COMPLETED -> 7
    DevStage.FAILED, DevStage.CANCELLED, DevStage.PAUSED, DevStage.IDLE -> 0
}

private fun formatDuration(sec: Long): String {
    val m = sec / 60
    val s = sec % 60
    return if (m > 0) "${m}m ${s}s" else "${s}s"
}
