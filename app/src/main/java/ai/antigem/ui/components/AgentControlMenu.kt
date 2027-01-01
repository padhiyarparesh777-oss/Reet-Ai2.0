// AntiGem's agent controls use the anchor, press and selection patterns of
// Mangi-11/Eta 0fbbd4b, AgentChatInputBar.kt, 2026-12-15, GPL-3.0.
package ai.antigem.ui.components

import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.ui.navigation.LocalWindowNavigation
import ai.antigem.ui.settings.settingsSection
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.IconButton
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.glass.glassPress
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

internal data class ControlsButtonState(val agent: AgentKind, val indicator: Color?, val status: String?)

@Composable
internal fun Sliders(state: ControlsButtonState, modifier: Modifier = Modifier) {
    Box(modifier.size(24.dp)) {
        Icon(
            rememberSymbolPainter(MiuixIcons.Symbol.Tune), null, Modifier.fillMaxSize(),
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = .83f)
        )
        state.indicator?.let { tint ->
            val color by animateColorAsState(tint, tween(160), label = "Agent mode")
            Box(
                Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp).size(9.dp)
                    .background(color, CircleShape)
                    .border(1.5.dp, MaterialTheme.colorScheme.surfaceContainer, CircleShape)
            )
        }
    }
}

@Composable
internal fun AgentControlsButton(size: Dp) {
    val choices = LocalComposerChoices.current ?: return
    val state = choices.controlsButton ?: return
    val feedback = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val anchor = choices.controls
    val description = "${state.agent.label()} · ${L.common.options}"
    Box(
        Modifier.size(size).chatAnchor(anchor, size / 2).clip(CircleShape)
            .glassPress(interaction)
            .clickable(
                interactionSource = interaction, indication = null, role = Role.Button,
                onClick = {
                    feedback.performHapticFeedback(HapticFeedbackType.ContextClick)
                    choices.controlsOpen = true
                }
            )
            .semantics {
                contentDescription = description
                state.status?.let { stateDescription = it }
            },
        contentAlignment = Alignment.Center
    ) {
        Sliders(state, Modifier.chatAnchorContent(anchor))
    }
}

/**
 * The optional chip row and popup share the same declarations. Agent state, listeners, detailed
 * pickers and dialogs stay in the footer when the popup hands off to them.
 */
@Composable
internal fun AgentControlMenu(
    agent: AgentKind,
    indicator: Color? = null,
    status: String? = null,
    content: @Composable AgentMenuScope.() -> Unit
) {
    val choices = LocalComposerChoices.current ?: return
    val navigation = LocalWindowNavigation.current
    val button = ControlsButtonState(agent, indicator, status)
    SideEffect { choices.controlsButton = button }
    DisposableEffect(choices) {
        onDispose {
            choices.controlsOpen = false
            choices.controlsButton = null
        }
    }
    if (LocalShowControlChips.current) {
        val managers by ai.antigem.data.jarvis.JarvisManagers.managers.collectAsState()
        val autopilotOn = remember(managers) { managers.values.any { it.mission.autopilot } }
        key(choices, agent) {
            val chips = remember { AgentMenuScope(choices, null, agent) }
            ControlChipRow {
                chips.content()
                AgentControlChip(
                    order = ChipOrder.Extra,
                    icon = Icons.Filled.Autorenew,
                    text = if (autopilotOn) L.jarvis.commandCenter.autopilotOn else L.jarvis.commandCenter.autopilot,
                    checked = autopilotOn
                ) {
                    ai.antigem.ui.components.pet.PetAppControl.toggleAutopilotAll()
                }
            }
        }
    }
    ChatDropdownMenu(
        anchor = choices.controls,
        expanded = choices.controlsOpen,
        maxHeight = 620.dp,
        onDismissRequest = { choices.controlsOpen = false },
        visual = { Sliders(button) }
    ) {
        val entry = LocalMenuEntry.current
        val menu = remember(choices, entry) { AgentMenuScope(choices, entry) }
        val page = menu.page
        if (page == null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 9.dp)
                    .semantics(mergeDescendants = true) { heading() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                AgentLogo(agent, Modifier.size(19.dp))
                Text(agent.label(), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface)
            }
        } else {
            val back = { menu.page = null }
            BackHandler(onBack = back)
            DisposableEffect(entry) {
                entry?.backToParent = back
                onDispose { entry?.backToParent = null }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = back) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, L.common.back, Modifier.size(20.dp))
                }
                Text(
                    page, Modifier.weight(1f).padding(end = 16.dp).semantics { heading() },
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
        ChatMenuDivider()
        menu.content()
        if (page == null) {
            ChatMenuDivider()
            DevTeamChatboxSection(menu, choices, navigation)
        } else if (page == "Dev Team") {
            DevTeamChatboxSection(menu, choices, navigation)
        }
        if (page == null && choices.prompts.available) {
            ChatMenuDivider()
            menu.Action(
                L.chat.promptNav.prompts, Icons.Filled.FormatListNumbered,
                onLongClickLabel = L.chat.promptNav.showArrows,
                onLongClick = {
                    choices.prompts.arrowsOn = true
                }
            ) { choices.prompts.openList(fromCounter = false) }
        }
        if (page == null) {
            menu.Action(L.common.settings, Icons.Outlined.Settings) {
                navigation.settings(agent.settingsSection)
            }
        }
    }
}

internal class AgentMenuScope(
    private val choices: ComposerChoices,
    private val entry: ChatMenuEntry?,
    private val chipAgent: AgentKind? = null
) {
    val showingChips get() = chipAgent != null
    var page by mutableStateOf<String?>(null)

    fun choose(action: () -> Unit) {
        if (!choices.controlsOpen || entry?.accepted == true || entry?.shown == false) return
        entry?.accepted = true
        choices.controlsOpen = false
        action()
    }

    @Composable
    fun Action(
        title: String,
        icon: ImageVector,
        value: String? = null,
        tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
        enabled: Boolean = true,
        chip: ChipOrder? = null,
        onLongClickLabel: String? = null,
        onLongClick: (() -> Unit)? = null,
        onClick: (() -> Unit)? = null
    ) {
        if (page != null) return
        if (chipAgent != null) {
            if (chip == null || onClick == null || !enabled) return
            val anchor = rememberChatAnchor(title)
            DisposableEffect(anchor) {
                onDispose { if (choices.contextChip === anchor) choices.contextChip = null }
            }
            val feedback = LocalHapticFeedback.current
            val text = if (value.isNullOrBlank()) title else "$title $value"
            AgentControlChip(chip, icon, text, anchor = anchor) {
                feedback.performHapticFeedback(HapticFeedbackType.ContextClick)
                if (chip == ChipOrder.Context) choices.contextChip = anchor
                onClick()
            }
            return
        }
        val modifier = if (onClick == null) Modifier.semantics(mergeDescendants = true) {} else
            Modifier.combinedClickable(
                enabled = enabled, role = Role.Button, onLongClickLabel = onLongClickLabel,
                onLongClick = onLongClick?.let { action -> { choose(action) } },
                onClick = { choose(onClick) }
            )
        ControlRow(title, icon, value, tint, modifier, enabled) {
            if (onClick != null) Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(17.dp),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) .45f else .2f)
            )
        }
    }

    @Composable
    fun Toggle(title: String, icon: ImageVector, checked: Boolean, onChange: (Boolean) -> Unit) {
        if (page != null) return
        val feedback = LocalHapticFeedback.current
        if (chipAgent != null) {
            val label = if (checked) title else "$title · ${L.common.off}"
            AgentControlChip(ChipOrder.Toggle, icon, label, description = title, checked = checked, accent = chipAgent.accent()) {
                onChange(!checked)
                feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            return
        }
        val colors = MaterialTheme.colorScheme
        val track by animateColorAsState(
            if (checked) colors.primary else colors.onSurface.copy(alpha = .23f), tween(160), label = "Switch track"
        )
        val position by animateDpAsState(if (checked) 16.dp else 3.dp, tween(160), label = "Switch thumb")
        ControlRow(
            title, icon, null, if (checked) colors.primary else colors.onSurfaceVariant,
            Modifier.toggleable(checked, role = Role.Switch) {
                if (choices.controlsOpen) {
                    onChange(it)
                    feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            }
        ) {
            Box(Modifier.size(35.dp, 22.dp).background(track, CircleShape)) {
                Box(Modifier.offset(x = position, y = 3.dp).size(16.dp).background(Color.White, CircleShape))
            }
        }
    }

    @Composable
    fun Section(
        title: String,
        icon: ImageVector,
        value: String,
        tint: Color,
        content: @Composable () -> Unit
    ) {
        if (chipAgent != null) return
        // Keep the declarations composed so changes in model capabilities
        // also update the open page. Only one list is ever measured or drawn.
        DisposableEffect(title) {
            onDispose { if (page == title) page = null }
        }
        if (page == title) {
            content()
        } else if (page == null) {
            val feedback = LocalHapticFeedback.current
            ControlRow(title, icon, value, tint, Modifier.clickable(role = Role.Button) {
                if (choices.controlsOpen && page == null) {
                    feedback.performHapticFeedback(HapticFeedbackType.ContextClick)
                    page = title
                }
            }) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(17.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = .45f))
            }
        }
    }

    @Composable
    fun <T> Choice(
        title: String, icon: ImageVector, value: String, tint: Color,
        options: List<T>, selected: T, label: (T) -> String,
        enabled: Boolean = true, off: ((T) -> Boolean)? = null,
        effortChip: Boolean = false, select: (T) -> Unit
    ) {
        if (enabled && off != null && options.size == 2 && options.count(off) == 1 && selected in options) {
            Toggle(title, icon, !off(selected)) { checked ->
                select(options.first { off(it) != checked })
            }
            return
        }
        val feedback = LocalHapticFeedback.current
        val rows: @Composable (() -> Unit) -> Unit = { close ->
            if (!enabled) {
                Text(
                    L.models.modelSelectorBottom.waitForReply, Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            options.forEach { option ->
                ChatMenuRow(label(option), active = option == selected, enabled = enabled) {
                    close()
                    select(option)
                    feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                }
            }
        }
        if (chipAgent != null) {
            ChipChoice(title, icon, value, if (effortChip) ChipOrder.Effort else ChipOrder.Mode, rows)
        } else {
            Section(title, icon, value, tint) { rows { choices.controlsOpen = false } }
        }
    }
}

@Composable
private fun DevTeamChatboxSection(
    menu: AgentMenuScope,
    choices: ComposerChoices,
    navigation: ai.antigem.ui.navigation.WindowNavigation
) {
    val devCfg by ai.antigem.data.teams.dev.DevTeamOrchestrator.config.collectAsState()
    val currentRun by ai.antigem.data.teams.dev.DevTeamOrchestrator.currentRun.collectAsState()
    val leader = ai.antigem.data.teams.dev.DevTeamOrchestrator.leaderAgentKind(devCfg)
    val executor = ai.antigem.data.teams.dev.DevTeamOrchestrator.executorAgentKind(devCfg)
    val options = remember { ai.antigem.data.teams.dev.DevTeamOrchestrator.enabledAgentOptions() }
    val summary = if (devCfg.routeChatboxToDevTeam) "ON · ${leader.shortLabel()}→${executor.shortLabel()}"
        else "${leader.shortLabel()}→${executor.shortLabel()}"
    val tint = if (devCfg.routeChatboxToDevTeam || currentRun?.isTerminal == false)
        MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant

    menu.Section("Dev Team", Icons.Outlined.AutoAwesome, summary, tint) {
        val scope = rememberCoroutineScope()
        var taskInput by remember { mutableStateOf("") }
        var statusNote by remember { mutableStateOf<String?>(null) }
        var pickingLeader by remember { mutableStateOf(false) }
        var pickingExecutor by remember { mutableStateOf(false) }

        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Toggle normal chatbox send → Autonomous Dev Team
            val track by animateColorAsState(
                if (devCfg.routeChatboxToDevTeam) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface.copy(alpha = .23f), tween(160), label = "DevModeTrack"
            )
            val thumbPos by animateDpAsState(if (devCfg.routeChatboxToDevTeam) 16.dp else 3.dp, tween(160), label = "DevModeThumb")
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .toggleable(devCfg.routeChatboxToDevTeam, role = Role.Switch) {
                        ai.antigem.data.teams.dev.DevTeamOrchestrator.setRouteChatbox(it)
                    }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Use chatbox for Dev Team", fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    Text("Send runs Leader → Executor", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box(Modifier.size(35.dp, 22.dp).background(track, CircleShape)) {
                    Box(Modifier.offset(x = thumbPos, y = 3.dp).size(16.dp).background(Color.White, CircleShape))
                }
            }

            // 2. Leader & Executor agent pickers (direct inline cycle / expand)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { pickingLeader = !pickingLeader; pickingExecutor = false },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text("Lead: ${leader.shortLabel()}", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { pickingExecutor = !pickingExecutor; pickingLeader = false },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text("Exec: ${executor.shortLabel()}", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            if (pickingLeader) {
                options.forEach { a ->
                    val selected = a == leader
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .clickable {
                                ai.antigem.data.teams.dev.DevTeamOrchestrator.setLeaderAgent(a)
                                pickingLeader = false
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Leader: ${a.label()}",
                            Modifier.weight(1f),
                            fontSize = 13.sp,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                        if (selected) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            if (pickingExecutor) {
                options.forEach { a ->
                    val selected = a == executor
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .clickable {
                                ai.antigem.data.teams.dev.DevTeamOrchestrator.setExecutorAgent(a)
                                pickingExecutor = false
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Executor: ${a.label()}",
                            Modifier.weight(1f),
                            fontSize = 13.sp,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                        if (selected) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            // 3. Direct task input & Run right inside chatbox settings popup
            OutlinedTextField(
                value = taskInput,
                onValueChange = { taskInput = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
                label = { Text("Task for Dev Team", fontSize = 12.sp) },
                placeholder = { Text("Fix bug, add feature...", fontSize = 12.sp) }
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    enabled = taskInput.isNotBlank(),
                    onClick = {
                        val req = taskInput.trim()
                        ai.antigem.data.teams.dev.DevTeamOrchestrator.submitRequest(req)
                            .onSuccess { r ->
                                taskInput = ""
                                statusNote = "Started #${r.taskNum} (${leader.shortLabel()}→${executor.shortLabel()})"
                                AppToastHelper.showToast(statusNote!!, ChatToastType.SUCCESS)
                            }
                            .onFailure { e ->
                                statusNote = e.message ?: "Failed to start"
                                AppToastHelper.showToast(statusNote!!, ChatToastType.ERROR)
                            }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Run task", fontSize = 13.sp)
                }
                TextButton(onClick = {
                    choices.controlsOpen = false
                    navigation.settings(ai.antigem.ui.settings.SettingsSection.TEAMS_DEV)
                }) {
                    Text("Settings", fontSize = 12.sp)
                }
            }

            statusNote?.let { note ->
                Text(note, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // 4. Compact live run status & controls
            currentRun?.let { run ->
                ChatMenuDivider()
                Text(
                    "#${run.taskNum} · ${run.stage.label}",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (run.stage == ai.antigem.data.teams.dev.DevStage.FAILED)
                        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
                Text(
                    "Build: ${run.verification.buildStatus} · Test: ${run.verification.testStatus} · ${run.filesModified.size} files",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!run.isTerminal) {
                        TextButton(onClick = {
                            if (run.paused) ai.antigem.data.teams.dev.DevTeamOrchestrator.resume(run.runId)
                            else ai.antigem.data.teams.dev.DevTeamOrchestrator.pause(run.runId)
                        }) { Text(if (run.paused) "Resume" else "Pause", fontSize = 12.sp) }
                        TextButton(onClick = { ai.antigem.data.teams.dev.DevTeamOrchestrator.cancel(run.runId) }) {
                            Text("Cancel", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onClick = {
                        scope.launch { ai.antigem.data.teams.dev.DevTeamOrchestrator.speakRunReport(run.runId, force = true) }
                    }) { Text("Speak", fontSize = 12.sp) }
                }
            }
        }
    }
}

private fun AgentKind.shortLabel(): String = when (this) {
    AgentKind.OPENCODE -> "OC"
    AgentKind.AGY -> "AGY"
    AgentKind.CLAUDE -> "Claude"
    AgentKind.CODEX -> "Codex"
    AgentKind.DSH -> "DSH"
    AgentKind.LOCAL -> "Local"
}

@Composable
private fun ControlRow(
    title: String,
    icon: ImageVector,
    value: String?,
    tint: Color,
    modifier: Modifier,
    enabled: Boolean = true,
    trailing: @Composable () -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp).clip(RoundedCornerShape(14.dp))
            .then(modifier).heightIn(min = if (LocalTalkBackOn.current) 48.dp else 44.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint = if (enabled) tint else ink.copy(alpha = .35f))
        Text(title, Modifier.weight(1f), fontSize = 14.sp, lineHeight = 18.sp,
            color = ink.copy(alpha = if (enabled) .94f else .4f))
        if (value != null) {
            Text(
                value, Modifier.weight(1f), textAlign = TextAlign.End,
                fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium,
                color = tint, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
        trailing()
    }
}
