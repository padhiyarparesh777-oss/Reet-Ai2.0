package ai.antigem.ui.companion

import ai.antigem.data.andee.brain.LocalWikiStore
import ai.antigem.data.andee.brain.NotebookStore
import ai.antigem.data.andee.brain.SceneStore
import ai.antigem.data.companion.MacroActionType
import ai.antigem.data.companion.VoiceMacroStore
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** Categories shown as filter chips in the global command palette. */
enum class CommandCategory(val label: String) {
    ALL("All"),
    COMMAND("Commands"),
    MACRO("Macros"),
    SCENE("Scenes"),
    NOTE("Notes"),
    WIKI("Wiki"),
    QUICK("Quick Actions")
}

/**
 * One launchable row in the palette. [value] carries the payload for the selected category:
 * - [CommandCategory.MACRO]: [actionType] + action value (Scene name, URL, app, prompt, note text or toast)
 * - [CommandCategory.SCENE]: scene name for `SceneStore.enter`
 * - [CommandCategory.NOTE]: NotebookEntry id
 * - [CommandCategory.WIKI]: wiki slug for `LocalWikiStore.get`
 * - [CommandCategory.COMMAND]: Hinglish command phrase for `AndeeHub.tryHandle` (or `SceneStore.exit` for `scene_exit`)
 * - [CommandCategory.QUICK]: keys `quick:briefing_morning`, `quick:briefing_night`, `quick:companion_tools`,
 *   `quick:scan`, `quick:new_note`, `quick:new_task`
 */
data class CommandItem(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val category: CommandCategory = CommandCategory.COMMAND,
    val value: String = "",
    val actionType: MacroActionType? = null
)

/** Loads all palette entries from local stores. Safe to call from a background thread. */
fun loadCommandPaletteItems(context: Context): List<CommandItem> {
    val items = mutableListOf<CommandItem>()
    items += builtInCommands()

    runCatching { VoiceMacroStore.list(context) }.getOrDefault(emptyList()).forEach { macro ->
        val subtitle = buildString {
            append(macro.actionType.label)
            if (macro.actionValue.isNotBlank()) append(" · ${macro.actionValue}")
            if (!macro.enabled) append(" · off")
        }
        items += CommandItem(
            id = "macro:${macro.id}",
            title = macro.phrase,
            subtitle = subtitle,
            category = CommandCategory.MACRO,
            value = macro.actionValue,
            actionType = macro.actionType
        )
    }

    runCatching { SceneStore.list(context) }.getOrDefault(emptyList()).forEach { scene ->
        items += CommandItem(
            id = "scene:${scene.name}",
            title = scene.name.replaceFirstChar { it.uppercase() },
            subtitle = scene.description.ifBlank { "Scene preset" },
            category = CommandCategory.SCENE,
            value = scene.name
        )
    }

    runCatching { NotebookStore.list(context, limit = 40) }.getOrDefault(emptyList()).forEach { entry ->
        val subtitle = buildString {
            append(entry.category)
            if (entry.category == "todo") append(if (entry.done) " · done" else " · pending")
            if (entry.content.isNotBlank()) {
                append(" · ")
                append(entry.content.replace('\n', ' ').take(60))
            }
        }
        items += CommandItem(
            id = "note:${entry.id}",
            title = entry.title.ifBlank { "Untitled ${entry.category}" },
            subtitle = subtitle,
            category = CommandCategory.NOTE,
            value = entry.id
        )
    }

    val wiki = runCatching { LocalWikiStore.search(context, "", 25) }.getOrNull()
    val articles = wiki?.optJSONArray("articles")
    if (articles != null) {
        for (i in 0 until articles.length()) {
            val article = articles.optJSONObject(i) ?: continue
            val slug = article.optString("slug")
            if (slug.isBlank()) continue
            items += CommandItem(
                id = "wiki:$slug",
                title = slug.replace('_', ' ').replaceFirstChar { it.uppercase() },
                subtitle = article.optString("snippet").take(100),
                category = CommandCategory.WIKI,
                value = slug
            )
        }
    }
    return items
}

private fun builtInCommands(): List<CommandItem> = listOf(
    CommandItem(
        id = "quick:briefing_morning",
        title = "Morning Briefing",
        subtitle = "Tittu ka subah ka update suno",
        category = CommandCategory.QUICK,
        value = "quick:briefing_morning"
    ),
    CommandItem(
        id = "quick:briefing_night",
        title = "Night Briefing",
        subtitle = "Din ka summary suno",
        category = CommandCategory.QUICK,
        value = "quick:briefing_night"
    ),
    CommandItem(
        id = "quick:companion_tools",
        title = "Companion Tools",
        subtitle = "Briefing, clipboard aur macros kholo",
        category = CommandCategory.QUICK,
        value = "quick:companion_tools"
    ),
    CommandItem(
        id = "quick:scan",
        title = "Scan QR / Barcode",
        subtitle = "Camera se code scan karo",
        category = CommandCategory.QUICK,
        value = "quick:scan"
    ),
    CommandItem(
        id = "quick:new_note",
        title = "New Note",
        subtitle = "Jaldi note save karo",
        category = CommandCategory.QUICK,
        value = "quick:new_note"
    ),
    CommandItem(
        id = "quick:new_task",
        title = "New Task",
        subtitle = "Naya todo add karo",
        category = CommandCategory.QUICK,
        value = "quick:new_task"
    ),
    CommandItem(
        id = "cmd:scene_exit",
        title = "Exit Active Scene",
        subtitle = "Chalu scene band karo",
        category = CommandCategory.COMMAND,
        value = "scene_exit"
    ),
    CommandItem(
        id = "cmd:list_notes",
        title = "List Notes",
        subtitle = "Saved notes dikhao",
        category = CommandCategory.COMMAND,
        value = "list notes"
    ),
    CommandItem(
        id = "cmd:list_todos",
        title = "List Todos",
        subtitle = "Pending todos dikhao",
        category = CommandCategory.COMMAND,
        value = "list todos"
    ),
    CommandItem(
        id = "cmd:list_reminders",
        title = "List Reminders",
        subtitle = "Scheduled reminders dikhao",
        category = CommandCategory.COMMAND,
        value = "list reminders"
    ),
    CommandItem(
        id = "cmd:battery",
        title = "Battery Status",
        subtitle = "Battery kitni hai",
        category = CommandCategory.COMMAND,
        value = "battery status"
    )
)

/**
 * Searchable Material 3 command palette overlay covering commands, voice macros, scenes,
 * notebook notes, wiki entries and app quick actions. [onRunAction] receives the chosen item.
 */
@Composable
fun GlobalCommandPaletteDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onRunAction: (CommandItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    if (!visible) return

    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(CommandCategory.ALL) }
    var allItems by remember { mutableStateOf<List<CommandItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(visible) {
        if (visible) {
            query = ""
            category = CommandCategory.ALL
            loading = true
            allItems = withContext(Dispatchers.IO) { loadCommandPaletteItems(context) }
            loading = false
        }
    }

    val lowerQuery = query.trim().lowercase(Locale.ROOT)
    val filtered = allItems.filter { item ->
        (category == CommandCategory.ALL || item.category == category) &&
            (lowerQuery.isEmpty() ||
                item.title.lowercase(Locale.ROOT).contains(lowerQuery) ||
                item.subtitle.lowercase(Locale.ROOT).contains(lowerQuery) ||
                item.category.label.lowercase(Locale.ROOT).contains(lowerQuery))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .heightIn(max = 640.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            shadowElevation = 12.dp
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search commands, macros, scenes, notes…") },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        filtered.firstOrNull()?.let(onRunAction)
                    })
                )
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(CommandCategory.entries.toList(), key = { it.name }) { option ->
                        FilterChip(
                            selected = category == option,
                            onClick = { category = option },
                            label = { Text(option.label) }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                when {
                    loading -> {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(160.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    filtered.isEmpty() -> {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(120.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "Kuch match nahi hua, Tittu",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                            contentPadding = PaddingValues(vertical = 6.dp)
                        ) {
                            items(filtered) { item ->
                                CommandRow(
                                    item = item,
                                    onClick = { onRunAction(item) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandRow(item: CommandItem, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.size(36.dp),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.secondaryContainer
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = iconForCategory(item.category),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (item.subtitle.isNotBlank()) {
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = item.category.label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

private fun iconForCategory(category: CommandCategory): ImageVector = when (category) {
    CommandCategory.ALL, CommandCategory.COMMAND -> Icons.Outlined.Bolt
    CommandCategory.MACRO -> Icons.Outlined.Mic
    CommandCategory.SCENE -> Icons.Outlined.AutoAwesome
    CommandCategory.NOTE -> Icons.Outlined.Description
    CommandCategory.WIKI -> Icons.Outlined.TravelExplore
    CommandCategory.QUICK -> Icons.Outlined.Apps
}
