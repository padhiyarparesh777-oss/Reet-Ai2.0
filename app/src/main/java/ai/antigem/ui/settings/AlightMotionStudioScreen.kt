package ai.antigem.ui.settings

import ai.antigem.data.alightmotion.AlightMotionXmlStudio
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ColorFilter
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ExtraEffect
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ShareOutcome
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.TransitionPreset
import ai.antigem.i18n.L
import ai.antigem.theme.QuotaGreen
import ai.antigem.ui.settings.components.*
import ai.antigem.ui.settings.search.SearchableSetting
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Alight Motion subpages.
 * Every page keeps the exact SettingsHome card style and search tags.
 */
@Composable
internal fun AlightMotionSectionScreen(
    section: SettingsSection,
    onOpenCreatorStudio: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var config by remember { mutableStateOf(AlightMotionXmlStudio.loadConfig(context)) }

    fun update(next: AlightMotionXmlStudio.Config) {
        config = next
        AlightMotionXmlStudio.saveConfig(context, next)
    }

    when (section) {
        SettingsSection.ALIGHT_MOTION_EXPORT -> AlightMotionExportPage(config, onOpenCreatorStudio) { config = it }
        SettingsSection.ALIGHT_MOTION_STYLE -> AlightMotionStylePage(config, ::update)
        SettingsSection.ALIGHT_MOTION_EFFECTS -> AlightMotionEffectsPage(config, ::update) {
            config = AlightMotionXmlStudio.resetDefaultEffects(context)
        }
        SettingsSection.ALIGHT_MOTION_MEDIA_TEXT -> AlightMotionMediaTextPage(config, ::update) {
            config = AlightMotionXmlStudio.resetDefaultTexts(context)
        }
        else -> AlightMotionExportPage(config, onOpenCreatorStudio) { config = it }
    }
}

@Composable
private fun AlightMotionExportPage(
    config: AlightMotionXmlStudio.Config,
    onOpenCreatorStudio: (() -> Unit)? = null,
    onConfigChanged: (AlightMotionXmlStudio.Config) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val amInstalled = remember(context) { AlightMotionXmlStudio.isAlightMotionInstalled(context) }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }

    fun runExport(mode: Int) {
        if (busy) return
        scope.launch {
            busy = true
            statusIsError = false
            val res = withContext(Dispatchers.IO) {
                AlightMotionXmlStudio.generate(context, config)
            }
            busy = false
            res.onSuccess { generated ->
                onConfigChanged(config.copy(lastFilePath = generated.file.absolutePath))
                when (mode) {
                    0 -> {
                        val outcome = AlightMotionXmlStudio.shareToAlightMotion(
                            context, generated.contentUri, generated.file.nameWithoutExtension
                        )
                        statusIsError = outcome == ShareOutcome.FAILED
                        statusText = when (outcome) {
                            ShareOutcome.OPENED_IN_AM, ShareOutcome.SENT_TO_AM -> L.settings.alightMotion.openedInAm
                            ShareOutcome.OPENED_CHOOSER -> L.settings.alightMotion.openedShareSheet
                            ShareOutcome.FAILED -> L.settings.alightMotion.shareFailed
                        }
                    }
                    1 -> {
                        val ok = AlightMotionXmlStudio.shareWithChooser(
                            context, generated.contentUri, generated.file.nameWithoutExtension
                        )
                        statusIsError = !ok
                        statusText = if (ok) L.settings.alightMotion.openedShareSheet else L.settings.alightMotion.shareFailed
                    }
                    else -> {
                        statusText = generated.file.absolutePath
                        Toast.makeText(context, L.settings.alightMotion.savedToDownloads, Toast.LENGTH_SHORT).show()
                    }
                }
            }.onFailure { err ->
                statusIsError = true
                statusText = err.message ?: L.settings.alightMotion.generateFailed
            }
        }
    }

    SettingsForm(
        actions = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchableSetting(
                    SettingsSection.ALIGHT_MOTION_EXPORT,
                    L.settings.alightMotion.openInAm,
                    keywords = "generate export direct share open alight motion xml"
                ) {
                    Button(
                        onClick = { runExport(0) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Outlined.Movie, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(L.settings.alightMotion.openInAm)
                        }
                    }
                }
                SettingsActions(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    SearchableSetting(
                        SettingsSection.ALIGHT_MOTION_EXPORT,
                        L.settings.alightMotion.shareXml,
                        keywords = "share sheet send xml"
                    ) {
                        OutlinedButton(onClick = { runExport(1) }, enabled = !busy) {
                            Icon(Icons.Outlined.Share, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(L.settings.alightMotion.shareXml)
                        }
                    }
                    SearchableSetting(
                        SettingsSection.ALIGHT_MOTION_EXPORT,
                        L.settings.alightMotion.saveDownloads,
                        keywords = "save downloads export xml"
                    ) {
                        TextButton(onClick = { runExport(2) }, enabled = !busy) {
                            Text(L.settings.alightMotion.saveDownloads)
                        }
                    }
                }
                if (onOpenCreatorStudio != null) {
                    SearchableSetting(
                        SettingsSection.ALIGHT_MOTION_EXPORT,
                        L.settings.alightMotion.openCreatorStudio,
                        keywords = "creator studio beat sync batch reel presets captions"
                    ) {
                        OutlinedButton(
                            onClick = onOpenCreatorStudio,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                        ) {
                            Icon(Icons.Outlined.Movie, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(L.settings.alightMotion.openCreatorStudio)
                        }
                    }
                }
            }
        }
    ) {
        part("status", "status") {
            SettingsCardRow {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(
                            Icons.Outlined.Movie,
                            null,
                            tint = if (amInstalled) QuotaGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            if (amInstalled) L.settings.alightMotion.amReady else L.settings.alightMotion.amMissing,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    SettingsDetailRow(L.settings.alightMotion.aspectRatio, "9:16 (1080×1920 · 30 fps)")
                    SettingsDetailRow(L.settings.alightMotion.transitionPreset, config.preset.label, monospace = false)
                    SettingsDetailRow(L.settings.alightMotion.colorFilter, config.filter.label, monospace = false)
                    SettingsDetailRow(L.settings.alightMotion.duration, "${config.durationSeconds}s")
                    SettingsDetailRow(L.settings.alightMotion.activeEffects, config.extraEffects.size.toString())
                    if (statusText != null) {
                        Text(
                            statusText!!,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (config.lastFilePath.isNotBlank()) {
                        SettingsDetailRow(L.settings.alightMotion.lastFile, config.lastFilePath)
                    }
                }
            }
        }
    }
}

@Composable
private fun AlightMotionStylePage(
    config: AlightMotionXmlStudio.Config,
    update: (AlightMotionXmlStudio.Config) -> Unit
) {
    SettingsForm {
        part("style", "choices", "settings.alightMotion.transitionPreset", "settings.alightMotion.colorFilter", "settings.alightMotion.duration") {
            SettingsGroupLabel(L.settings.alightMotion.styleGroup)
            SettingsCardRow(0, 3) {
                SearchableSetting(
                    SettingsSection.ALIGHT_MOTION_STYLE,
                    L.settings.alightMotion.transitionPreset,
                    hint = L.settings.alightMotion.transitionPresetHint,
                    keywords = "alight motion xml transition preset effects 3d flip swirl ripple glitch"
                ) {
                    SettingsChoice(
                        title = L.settings.alightMotion.transitionPreset,
                        value = config.preset,
                        options = TransitionPreset.entries.map { it to it.label }
                    ) { update(config.copy(preset = it)) }
                }
            }
            SettingsCardRow(1, 3) {
                SearchableSetting(
                    SettingsSection.ALIGHT_MOTION_STYLE,
                    L.settings.alightMotion.colorFilter,
                    hint = L.settings.alightMotion.colorFilterHint,
                    keywords = "color grading filter gold teal sunset moody rays grain"
                ) {
                    SettingsChoice(
                        title = L.settings.alightMotion.colorFilter,
                        value = config.filter,
                        options = ColorFilter.entries.map { it to it.label }
                    ) { update(config.copy(filter = it)) }
                }
            }
            SettingsCardRow(2, 3) {
                SearchableSetting(
                    SettingsSection.ALIGHT_MOTION_STYLE,
                    L.settings.alightMotion.duration,
                    keywords = "seconds length 10s 15s 20s 30s reel"
                ) {
                    SettingsChoice(
                        title = L.settings.alightMotion.duration,
                        value = config.durationSeconds,
                        options = AlightMotionXmlStudio.durationOptions.map { it to "${it}s" }
                    ) { update(config.copy(durationSeconds = it)) }
                }
            }
        }
    }
}

@Composable
private fun AlightMotionEffectsPage(
    config: AlightMotionXmlStudio.Config,
    update: (AlightMotionXmlStudio.Config) -> Unit,
    onResetEffects: () -> Unit
) {
    SettingsForm(
        actions = {
            SettingsActions(Modifier.fillMaxWidth()) {
                TextButton(onClick = onResetEffects) {
                    Text(L.settings.alightMotion.resetEffects)
                }
            }
        }
    ) {
        part("effects", "toggles", "settings.alightMotion.extraEffects") {
            SettingsGroupLabel(L.settings.alightMotion.extraEffects)
            val entries = ExtraEffect.entries
            SearchableSetting(
                SettingsSection.ALIGHT_MOTION_EFFECTS,
                L.settings.alightMotion.extraEffects,
                hint = L.settings.alightMotion.extraEffectsHint,
                keywords = "blur glow shake rgb wave stars tile sharpen oscillate rays streaks grain swing"
            ) {
                Column {
                    entries.forEachIndexed { idx, effect ->
                        val enabled = effect.id in config.extraEffects
                        SettingsCardRow(idx, entries.size) {
                            SettingsCheckbox(
                                title = effect.label,
                                checked = enabled,
                                onChange = { checked ->
                                    val next = config.extraEffects.toMutableSet().apply {
                                        if (checked) add(effect.id) else remove(effect.id)
                                    }
                                    update(config.copy(extraEffects = next))
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlightMotionMediaTextPage(
    config: AlightMotionXmlStudio.Config,
    update: (AlightMotionXmlStudio.Config) -> Unit,
    onResetTexts: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var photoStatus by remember { mutableStateOf<String?>(null) }
    var photoError by remember { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val imported = withContext(Dispatchers.IO) {
                AlightMotionXmlStudio.importPickedPhotos(context, uris)
            }
            busy = false
            if (imported.isNotEmpty()) {
                update(config.copy(customPhotos = imported))
                photoError = false
                photoStatus = L.settings.alightMotion.photosSaved
            } else {
                photoError = true
                photoStatus = L.settings.alightMotion.photoError
            }
        }
    }

    SettingsForm {
        part("media", "media", "settings.alightMotion.photos", "settings.alightMotion.singlePhotoMode") {
            SettingsGroupLabel(L.settings.alightMotion.photosGroup)
            SettingsCardRow(0, 2) {
                SearchableSetting(
                    SettingsSection.ALIGHT_MOTION_MEDIA_TEXT,
                    L.settings.alightMotion.singlePhotoMode,
                    hint = L.settings.alightMotion.singlePhotoModeHint,
                    keywords = "single one photo repeat same image"
                ) {
                    SettingsSwitch(
                        title = L.settings.alightMotion.singlePhotoMode,
                        checked = config.singlePhotoMode,
                        onChange = { update(config.copy(singlePhotoMode = it)) },
                        hint = L.settings.alightMotion.singlePhotoModeHint
                    )
                }
            }
            SettingsCardRow(1, 2) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchableSetting(
                        SettingsSection.ALIGHT_MOTION_MEDIA_TEXT,
                        L.settings.alightMotion.photos,
                        hint = L.settings.alightMotion.photosHint,
                        keywords = "pick images krishna gallery photos"
                    ) {
                        SettingsDetailRow(
                            L.settings.alightMotion.photos,
                            if (config.customPhotos.isEmpty()) L.settings.alightMotion.autoPhotos
                            else "${config.customPhotos.size} selected",
                            monospace = false
                        )
                    }
                    if (photoStatus != null) {
                        Text(
                            photoStatus!!,
                            fontSize = 13.sp,
                            color = if (photoError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SettingsActions(Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { photoPicker.launch("image/*") }, enabled = !busy) {
                            Text(L.settings.alightMotion.pickPhotos)
                        }
                        if (config.customPhotos.isNotEmpty()) {
                            TextButton(onClick = {
                                AlightMotionXmlStudio.clearCustomPhotos(context)
                                update(config.copy(customPhotos = emptyList()))
                            }) {
                                Text(L.settings.alightMotion.useAutoPhotos)
                            }
                        }
                    }
                }
            }
        }

        part("text", "text", "settings.alightMotion.includeText", "settings.alightMotion.topText") {
            SettingsGroupLabel(L.settings.alightMotion.textGroup)
            val cardCount = if (config.includeTextOverlays) 2 else 1
            SettingsCardRow(0, cardCount) {
                SearchableSetting(
                    SettingsSection.ALIGHT_MOTION_MEDIA_TEXT,
                    L.settings.alightMotion.includeText,
                    hint = L.settings.alightMotion.includeTextHint,
                    keywords = "text overlay captions clean no text"
                ) {
                    SettingsSwitch(
                        title = L.settings.alightMotion.includeText,
                        checked = config.includeTextOverlays,
                        onChange = { update(config.copy(includeTextOverlays = it)) },
                        hint = L.settings.alightMotion.includeTextHint
                    )
                }
            }
            if (config.includeTextOverlays) {
                SettingsCardRow(1, 2) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SearchableSetting(
                            SettingsSection.ALIGHT_MOTION_MEDIA_TEXT,
                            L.settings.alightMotion.topText,
                            keywords = "heading title krishna text overlay"
                        ) {
                            SettingsField(
                                label = L.settings.alightMotion.topText,
                                value = config.topText,
                                modifier = Modifier.fillMaxWidth()
                            ) { update(config.copy(topText = it)) }
                        }
                        SettingsField(
                            label = L.settings.alightMotion.subText,
                            value = config.subText,
                            modifier = Modifier.fillMaxWidth()
                        ) { update(config.copy(subText = it)) }
                        SettingsRule(start = 0.dp)
                        (0 until 4).forEach { idx ->
                            SettingsField(
                                label = "${L.settings.alightMotion.sceneCaption} ${idx + 1}",
                                value = config.captions.getOrNull(idx).orEmpty(),
                                modifier = Modifier.fillMaxWidth()
                            ) { newText ->
                                val next = (0 until 4).map { i ->
                                    if (i == idx) newText else config.captions.getOrNull(i).orEmpty()
                                }
                                update(config.copy(captions = next))
                            }
                        }
                        SettingsActions(Modifier.fillMaxWidth()) {
                            SearchableSetting(
                                SettingsSection.ALIGHT_MOTION_MEDIA_TEXT,
                                L.settings.alightMotion.resetTexts,
                                keywords = "reset default captions hindi krishna text"
                            ) {
                                TextButton(onClick = onResetTexts) {
                                    Text(L.settings.alightMotion.resetTexts)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
