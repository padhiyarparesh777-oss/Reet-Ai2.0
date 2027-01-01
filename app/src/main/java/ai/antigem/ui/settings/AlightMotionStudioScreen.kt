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
 * Settings → Device tools → Alight Motion XML Studio.
 * Always produces 9:16 (1080×1920, 30 fps) XMLs with verified filters, effects and transitions,
 * and shares them straight into Alight Motion via FileProvider.
 */
@Composable
internal fun AlightMotionStudioScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(AlightMotionXmlStudio.loadConfig(context)) }
    val amInstalled = remember(context) { AlightMotionXmlStudio.isAlightMotionInstalled(context) }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }

    fun update(next: AlightMotionXmlStudio.Config) {
        config = next
        AlightMotionXmlStudio.saveConfig(context, next)
    }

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
                statusIsError = false
                statusText = L.settings.alightMotion.photosSaved
            } else {
                statusIsError = true
                statusText = L.settings.alightMotion.photoError
            }
        }
    }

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
                config = config.copy(lastFilePath = generated.file.absolutePath)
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
                SettingsActions(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { runExport(1) }, enabled = !busy) {
                        Icon(Icons.Outlined.Share, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(L.settings.alightMotion.shareXml)
                    }
                    TextButton(onClick = { runExport(2) }, enabled = !busy) {
                        Text(L.settings.alightMotion.saveDownloads)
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
                    SettingsDetailRow(
                        L.settings.alightMotion.activeEffects,
                        config.extraEffects.size.toString()
                    )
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

        part("style", "choices", "settings.alightMotion.transitionPreset", "settings.alightMotion.colorFilter", "settings.alightMotion.duration") {
            SettingsGroupLabel(L.settings.alightMotion.styleGroup)
            SettingsCardRow(0, 3) {
                SearchableSetting(
                    SettingsSection.ALIGHT_MOTION,
                    L.settings.alightMotion.transitionPreset,
                    hint = L.settings.alightMotion.transitionPresetHint,
                    keywords = "alight motion xml transition preset effects"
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
                    SettingsSection.ALIGHT_MOTION,
                    L.settings.alightMotion.colorFilter,
                    hint = L.settings.alightMotion.colorFilterHint,
                    keywords = "color grading filter gold teal sunset moody"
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
                    SettingsSection.ALIGHT_MOTION,
                    L.settings.alightMotion.duration,
                    keywords = "seconds length 15s reel"
                ) {
                    SettingsChoice(
                        title = L.settings.alightMotion.duration,
                        value = config.durationSeconds,
                        options = AlightMotionXmlStudio.durationOptions.map { it to "${it}s" }
                    ) { update(config.copy(durationSeconds = it)) }
                }
            }
        }

        part("effects", "toggles", "settings.alightMotion.extraEffects") {
            SettingsGroupLabel(L.settings.alightMotion.extraEffects)
            val entries = ExtraEffect.entries
            SearchableSetting(
                SettingsSection.ALIGHT_MOTION,
                L.settings.alightMotion.extraEffects,
                hint = L.settings.alightMotion.extraEffectsHint,
                keywords = "blur glow shake rgb wave stars tile sharpen oscillate"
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

        part("media", "media", "settings.alightMotion.photos", "settings.alightMotion.singlePhotoMode") {
            SettingsGroupLabel(L.settings.alightMotion.photosGroup)
            SettingsCardRow(0, 2) {
                SearchableSetting(
                    SettingsSection.ALIGHT_MOTION,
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
                        SettingsSection.ALIGHT_MOTION,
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
                    SettingsActions(Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { photoPicker.launch("image/*") }, enabled = !busy) {
                            Text(L.settings.alightMotion.pickPhotos)
                        }
                        if (config.customPhotos.isNotEmpty()) {
                            TextButton(onClick = {
                                AlightMotionXmlStudio.clearCustomPhotos(context)
                                config = config.copy(customPhotos = emptyList())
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
                    SettingsSection.ALIGHT_MOTION,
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
                            SettingsSection.ALIGHT_MOTION,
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
                    }
                }
            }
        }
    }
}
