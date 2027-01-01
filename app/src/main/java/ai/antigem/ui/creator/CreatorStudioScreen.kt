package ai.antigem.ui.creator

import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ColorFilter
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ExtraEffect
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ShareOutcome
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.TransitionPreset
import ai.antigem.data.creator.AudioBeatDetector
import ai.antigem.data.creator.BatchReelXmlBuilder
import ai.antigem.data.creator.BatchReelXmlBuilder.BatchReelRequest
import ai.antigem.data.creator.BatchReelXmlBuilder.BatchReelResult
import ai.antigem.data.creator.BatchReelXmlBuilder.LyricsTimingMode
import ai.antigem.data.creator.CaptionStudioStore
import ai.antigem.data.creator.CaptionStudioStore.CaptionLanguage
import ai.antigem.data.creator.CaptionStudioStore.CaptionStudioState
import ai.antigem.data.creator.CustomPresetStore
import ai.antigem.data.creator.CustomPresetStore.CreatorPreset
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified Material 3 Creator Studio screen for Reet2.0 with 4 tabs:
 *   0. Beat Sync — Audio beat/BPM analysis with visual timeline bar & beat-synced 9:16 XML
 *   1. Batch Reel — Multi-photo batch reel builder with Hindi/English lyrics & verified effects
 *   2. Preset Library — Persistent custom XML preset CRUD + JSON/XML import & export
 *   3. Caption Studio — Sweet Hindi/Hinglish/English hooks, captions, hashtags & copy history
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatorStudioScreen(
    onBack: (() -> Unit)? = null,
    initialTab: Int = 0,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var selectedTab by remember { mutableIntStateOf(initialTab.coerceIn(0, 3)) }

    // Shared builder state across Beat Sync, Batch Reel, and Preset Library
    var beatAnalysis by remember { mutableStateOf<AudioBeatDetector.BeatAnalysis?>(null) }
    var selectedAudioUri by remember { mutableStateOf<Uri?>(null) }
    var selectedPhotos by remember { mutableStateOf<List<String>>(emptyList()) }
    var singlePhotoRepeat by remember { mutableStateOf(false) }
    var selectedPreset by remember { mutableStateOf(TransitionPreset.ZOOM_PUNCH_BLUR) }
    var selectedFilter by remember { mutableStateOf(ColorFilter.DIVINE_GOLD) }
    var selectedExtras by remember { mutableStateOf(ExtraEffect.defaultIds) }
    var durationSeconds by remember { mutableIntStateOf(15) }
    var autoDurationFromBeats by remember { mutableStateOf(false) }
    var includeText by remember { mutableStateOf(true) }
    var topText by remember { mutableStateOf("॥ जय श्री कृष्ण ॥") }
    var subText by remember { mutableStateOf("REET STUDIO") }
    var lyricsRaw by remember { mutableStateOf("") }
    var lyricsMode by remember { mutableStateOf(LyricsTimingMode.BEAT_SYNC) }
    var lastResult by remember { mutableStateOf<BatchReelResult?>(null) }
    var isBuilding by remember { mutableStateOf(false) }

    var presets by remember { mutableStateOf(emptyList<CreatorPreset>()) }
    var captionState by remember {
        mutableStateOf(
            CaptionStudioState(emptyList(), emptyList(), emptyList(), emptyList())
        )
    }

    // Load persisted stores off the main thread on entry
    LaunchedEffect(Unit) {
        val loadedPresets = withContext(Dispatchers.IO) { CustomPresetStore.list(context) }
        val loadedCaptions = withContext(Dispatchers.IO) { CaptionStudioStore.loadState(context) }
        presets = loadedPresets
        captionState = loadedCaptions
    }

    fun showMessage(msg: String) {
        scope.launch {
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
        }
    }

    fun currentRequest(title: String = "ReetAI Creator Reel"): BatchReelRequest = BatchReelRequest(
        photos = selectedPhotos,
        beatTimestampsMs = beatAnalysis?.beatsMs.orEmpty(),
        bpmHint = beatAnalysis?.bpm ?: 0,
        durationSeconds = durationSeconds,
        autoDurationFromBeats = autoDurationFromBeats && !beatAnalysis?.beatsMs.isNullOrEmpty(),
        lyricsLines = lyricsRaw.lines().map { it.trim() }.filter { it.isNotEmpty() },
        lyricsTimingMode = lyricsMode,
        topText = topText,
        subText = subText,
        includeTextOverlays = includeText,
        preset = selectedPreset,
        filter = selectedFilter,
        extraEffects = selectedExtras,
        singlePhotoRepeat = singlePhotoRepeat,
        title = title
    )

    fun buildAndAct(action: Int) {
        if (isBuilding) return
        scope.launch {
            isBuilding = true
            val result = withContext(Dispatchers.IO) {
                BatchReelXmlBuilder.buildAndSave(context, currentRequest())
            }
            isBuilding = false
            result.onSuccess { built ->
                lastResult = built
                when (action) {
                    0 -> {
                        val outcome = BatchReelXmlBuilder.shareToAlightMotion(
                            context, built.contentUri, built.file.nameWithoutExtension
                        )
                        val msg = when (outcome) {
                            ShareOutcome.OPENED_IN_AM, ShareOutcome.SENT_TO_AM -> "Opened in Alight Motion ✨"
                            ShareOutcome.OPENED_CHOOSER -> "Opened Share Sheet"
                            ShareOutcome.FAILED -> "Could not open share intent"
                        }
                        showMessage(msg)
                    }
                    1 -> {
                        val ok = BatchReelXmlBuilder.shareWithChooser(
                            context, built.contentUri, built.file.nameWithoutExtension
                        )
                        showMessage(if (ok) "Share sheet opened" else "Share failed")
                    }
                    else -> {
                        showMessage("Saved: ${built.file.name}")
                    }
                }
            }.onFailure { err ->
                showMessage("XML error: ${err.message ?: "Failed"}")
            }
        }
    }

    var savePresetDialogOpen by remember { mutableStateOf(false) }

    val amInstalled = remember(context) { BatchReelXmlBuilder.isAlightMotionInstalled(context) }

    val tabs = listOf(
        TabItem("Beat Sync", Icons.Outlined.GraphicEq),
        TabItem("Batch Reel", Icons.Outlined.Collections),
        TabItem("Presets", Icons.Outlined.Bookmarks),
        TabItem("Captions", Icons.Outlined.EditNote)
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Creator Studio", fontWeight = FontWeight.SemiBold)
                        Text(
                            if (amInstalled) "9:16 • 1080×1920 • 30 fps • AM Ready"
                            else "9:16 • 1080×1920 • 30 fps",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { index, tab ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = {
                            Text(
                                tab.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 12.sp
                            )
                        },
                        icon = { Icon(tab.icon, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    )
                }
            }

            when (selectedTab) {
                0 -> BeatSyncTab(
                    selectedAudioUri = selectedAudioUri,
                    onAudioSelected = { uri ->
                        selectedAudioUri = uri
                        beatAnalysis = null
                    },
                    beatAnalysis = beatAnalysis,
                    onBeatAnalyzed = { beatAnalysis = it },
                    selectedPreset = selectedPreset,
                    onPresetChange = { selectedPreset = it },
                    selectedFilter = selectedFilter,
                    onFilterChange = { selectedFilter = it },
                    autoDurationFromBeats = autoDurationFromBeats,
                    onAutoDurationChange = { autoDurationFromBeats = it },
                    isBuilding = isBuilding,
                    lastResult = lastResult,
                    onGenerateAndOpen = { buildAndAct(0) },
                    onShareXml = { buildAndAct(1) },
                    onSavePresetClick = { savePresetDialogOpen = true },
                    onMessage = ::showMessage
                )
                1 -> BatchReelTab(
                    selectedPhotos = selectedPhotos,
                    onPhotosChanged = { selectedPhotos = it },
                    singlePhotoRepeat = singlePhotoRepeat,
                    onSinglePhotoRepeatChange = { singlePhotoRepeat = it },
                    beatAnalysis = beatAnalysis,
                    durationSeconds = durationSeconds,
                    onDurationChange = { durationSeconds = it },
                    autoDurationFromBeats = autoDurationFromBeats,
                    onAutoDurationChange = { autoDurationFromBeats = it },
                    lyricsRaw = lyricsRaw,
                    onLyricsChange = { lyricsRaw = it },
                    lyricsMode = lyricsMode,
                    onLyricsModeChange = { lyricsMode = it },
                    includeText = includeText,
                    onIncludeTextChange = { includeText = it },
                    topText = topText,
                    onTopTextChange = { topText = it },
                    subText = subText,
                    onSubTextChange = { subText = it },
                    selectedPreset = selectedPreset,
                    onPresetChange = { selectedPreset = it },
                    selectedFilter = selectedFilter,
                    onFilterChange = { selectedFilter = it },
                    selectedExtras = selectedExtras,
                    onExtrasChange = { selectedExtras = it },
                    isBuilding = isBuilding,
                    lastResult = lastResult,
                    onBuildAction = ::buildAndAct,
                    onSavePresetClick = { savePresetDialogOpen = true },
                    onJumpToBeatSync = { selectedTab = 0 },
                    onMessage = ::showMessage
                )
                2 -> PresetLibraryTab(
                    presets = presets,
                    onPresetsChanged = { presets = it },
                    onApplyPreset = { preset ->
                        selectedPreset = TransitionPreset.fromId(preset.presetId)
                        selectedFilter = ColorFilter.fromId(preset.filterId)
                        selectedExtras = preset.extraEffectIds.toSet().ifEmpty { ExtraEffect.defaultIds }
                        selectedTab = 1
                        showMessage("Applied \"${preset.name}\" to Batch Reel")
                    },
                    onSaveCurrentClick = { savePresetDialogOpen = true },
                    onMessage = ::showMessage
                )
                3 -> CaptionStudioTab(
                    state = captionState,
                    onStateChanged = { captionState = it },
                    onMessage = ::showMessage
                )
            }
        }
    }

    if (savePresetDialogOpen) {
        SaveCurrentPresetDialog(
            defaultMood = if (selectedFilter == ColorFilter.BHAKTI_GOD_RAYS || selectedFilter == ColorFilter.DIVINE_GOLD) {
                "Devotional"
            } else {
                "Cinematic"
            },
            bpmHint = beatAnalysis?.bpm ?: 0,
            onDismiss = { savePresetDialogOpen = false },
            onSave = { name, mood, tagsText ->
                savePresetDialogOpen = false
                scope.launch {
                    val savedList = withContext(Dispatchers.IO) {
                        val built = BatchReelXmlBuilder.buildXml(
                            request = currentRequest(title = name),
                            resolvedPhotos = if (selectedPhotos.isNotEmpty()) {
                                selectedPhotos.map { if (it.startsWith("file://")) it else "file://$it" }
                            } else {
                                List(4) { "file:///storage/emulated/0/Pictures/Rea/rea-photo.jpg" }
                            }
                        )
                        val tags = tagsText.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        CustomPresetStore.save(
                            context,
                            CreatorPreset(
                                name = name,
                                mood = mood,
                                tags = tags,
                                bpmHint = beatAnalysis?.bpm ?: 0,
                                presetId = selectedPreset.id,
                                filterId = selectedFilter.id,
                                extraEffectIds = selectedExtras.toList(),
                                xmlTemplate = built.xml
                            )
                        )
                        CustomPresetStore.list(context)
                    }
                    presets = savedList
                    showMessage("Saved preset \"$name\"")
                }
            }
        )
    }
}

private data class TabItem(val label: String, val icon: ImageVector)

// =====================================================================
// TAB 1: BEAT SYNC
// =====================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BeatSyncTab(
    selectedAudioUri: Uri?,
    onAudioSelected: (Uri) -> Unit,
    beatAnalysis: AudioBeatDetector.BeatAnalysis?,
    onBeatAnalyzed: (AudioBeatDetector.BeatAnalysis) -> Unit,
    selectedPreset: TransitionPreset,
    onPresetChange: (TransitionPreset) -> Unit,
    selectedFilter: ColorFilter,
    onFilterChange: (ColorFilter) -> Unit,
    autoDurationFromBeats: Boolean,
    onAutoDurationChange: (Boolean) -> Unit,
    isBuilding: Boolean,
    lastResult: BatchReelResult?,
    onGenerateAndOpen: () -> Unit,
    onShareXml: () -> Unit,
    onSavePresetClick: () -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var sensitivity by remember { mutableFloatStateOf(1.35f) }
    var minSpacingMs by remember { mutableLongStateOf(300L) }
    var analyzing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var analyzeJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose { analyzeJob?.cancel() }
    }

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            onAudioSelected(uri)
            errorText = null
        }
    }

    fun startAnalysis() {
        val uri = selectedAudioUri ?: return
        analyzeJob?.cancel()
        errorText = null
        progress = 0f
        analyzing = true
        analyzeJob = scope.launch {
            try {
                val res = AudioBeatDetector.analyze(
                    context = context,
                    uri = uri,
                    options = AudioBeatDetector.Options(
                        sensitivity = sensitivity,
                        minSpacingMs = minSpacingMs
                    ),
                    onProgress = { p -> progress = p }
                )
                analyzing = false
                res.onSuccess { result ->
                    onBeatAnalyzed(result)
                    val bpmLabel = if (result.bpm > 0) "${result.bpm} BPM" else "no steady BPM"
                    onMessage("Detected ${result.beatsMs.size} beats ($bpmLabel)")
                }.onFailure { err ->
                    errorText = err.message ?: "Could not analyze audio file."
                }
            } catch (_: CancellationException) {
                analyzing = false
                onMessage("Beat analysis cancelled")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Audio Picker Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.Outlined.AudioFile,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(Modifier.weight(1f)) {
                        Text("Audio Track", style = MaterialTheme.typography.titleMedium)
                        Text(
                            beatAnalysis?.sourceName?.takeIf { it.isNotBlank() }
                                ?: selectedAudioUri?.lastPathSegment?.substringAfterLast('/')
                                ?: "Pick MP3, M4A, WAV, or AAC audio",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(onClick = { audioPicker.launch("audio/*") }, enabled = !analyzing) {
                        Text(if (selectedAudioUri == null) "Pick" else "Change")
                    }
                }

                // Sensitivity slider
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Peak Sensitivity", style = MaterialTheme.typography.labelMedium)
                        Text(
                            String.format(Locale.US, "%.2f", sensitivity),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = sensitivity,
                        onValueChange = { sensitivity = it },
                        valueRange = 0.8f..2.2f,
                        enabled = !analyzing
                    )
                }

                // Min beat spacing chips
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Min Beat Spacing", style = MaterialTheme.typography.labelMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(260L to "Fast (260ms)", 380L to "Balanced", 500L to "Chill", 650L to "Slow")
                            .forEach { (ms, label) ->
                                FilterChip(
                                    selected = minSpacingMs == ms,
                                    onClick = { minSpacingMs = ms },
                                    enabled = !analyzing,
                                    label = { Text(label, fontSize = 12.sp) }
                                )
                            }
                    }
                }

                if (analyzing) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Decoding & detecting spectral flux… ${(progress * 100).toInt()}%",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(onClick = { analyzeJob?.cancel() }) {
                                Text("Cancel")
                            }
                        }
                    }
                } else {
                    Button(
                        onClick = { startAnalysis() },
                        enabled = selectedAudioUri != null,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Analyze Beats & BPM")
                    }
                }

                if (errorText != null) {
                    Text(
                        errorText!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // Visual Beat Timeline Card
        if (beatAnalysis != null) {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Beat Timeline", style = MaterialTheme.typography.titleMedium)
                        AssistChip(
                            onClick = {},
                            label = {
                                Text(
                                    if (beatAnalysis.bpm > 0) "${beatAnalysis.bpm} BPM" else "Free Tempo",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        )
                    }

                    BeatTimelineBar(
                        analysis = beatAnalysis,
                        modifier = Modifier.fillMaxWidth().height(92.dp)
                    )

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("0:00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            formatDurationMs(beatAnalysis.durationMs / 2),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            formatDurationMs(beatAnalysis.durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatBadge("${beatAnalysis.beatsMs.size} beats")
                        StatBadge(formatDurationMs(beatAnalysis.durationMs))
                        if (beatAnalysis.bpm > 0) {
                            StatBadge("~${(60_000 / beatAnalysis.bpm)}ms interval")
                        }
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Auto-match reel duration to beats", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Uses last detected beat + 1.2s tail (capped at 180s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = autoDurationFromBeats,
                            onCheckedChange = onAutoDurationChange
                        )
                    }
                }
            }
        }

        // Quick Style Card
        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Transition & Color Grade", style = MaterialTheme.typography.titleSmall)
                PresetDropdown(selectedPreset, onPresetChange)
                Text("Filter", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ColorFilter.entries.forEach { filter ->
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { onFilterChange(filter) },
                            label = { Text(filter.shortSlug, fontSize = 12.sp) }
                        )
                    }
                }
            }
        }

        // Actions
        Button(
            onClick = onGenerateAndOpen,
            enabled = !isBuilding,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
        ) {
            if (isBuilding) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Outlined.Movie, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (beatAnalysis != null) "Build Beat-Synced XML & Open AM"
                    else "Build 9:16 XML & Open AM"
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onShareXml, enabled = !isBuilding, modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share XML")
            }
            OutlinedButton(onClick = onSavePresetClick, modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Save Preset")
            }
        }

        if (lastResult != null) {
            ValidationSummaryCard(lastResult)
        }
    }
}

@Composable
private fun BeatTimelineBar(
    analysis: AudioBeatDetector.BeatAnalysis,
    modifier: Modifier = Modifier
) {
    val barColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    val peakColor = MaterialTheme.colorScheme.primary
    val beatLineColor = MaterialTheme.colorScheme.tertiary
    val trackBg = MaterialTheme.colorScheme.surfaceContainerHighest

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(trackBg)
            .padding(horizontal = 8.dp, vertical = 10.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val centerY = h / 2f

            // Center baseline
            drawLine(
                color = peakColor.copy(alpha = 0.18f),
                start = Offset(0f, centerY),
                end = Offset(w, centerY),
                strokeWidth = 1.dp.toPx()
            )

            // Waveform energy bars
            val peaks = analysis.energyPeaks
            if (peaks.isNotEmpty()) {
                val step = w / peaks.size.toFloat()
                val barW = (step * 0.62f).coerceAtLeast(1.5f)
                peaks.forEachIndexed { idx, amp ->
                    val barH = (amp.coerceIn(0.05f, 1f) * h * 0.78f).coerceAtLeast(4f)
                    val x = idx * step + (step - barW) / 2f
                    drawRoundRect(
                        color = if (amp > 0.72f) peakColor else barColor,
                        topLeft = Offset(x, centerY - barH / 2f),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                    )
                }
            }

            // Beat marker ticks
            val dur = analysis.durationMs.coerceAtLeast(1L).toFloat()
            analysis.beatsMs.forEach { beatMs ->
                val x = ((beatMs / dur).coerceIn(0f, 1f)) * w
                drawLine(
                    color = beatLineColor,
                    start = Offset(x, 0f),
                    end = Offset(x, h),
                    strokeWidth = 2.dp.toPx()
                )
                drawCircle(
                    color = beatLineColor,
                    radius = 3.dp.toPx(),
                    center = Offset(x, 3.dp.toPx())
                )
            }
        }
    }
}

// =====================================================================
// TAB 2: BATCH REEL
// =====================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchReelTab(
    selectedPhotos: List<String>,
    onPhotosChanged: (List<String>) -> Unit,
    singlePhotoRepeat: Boolean,
    onSinglePhotoRepeatChange: (Boolean) -> Unit,
    beatAnalysis: AudioBeatDetector.BeatAnalysis?,
    durationSeconds: Int,
    onDurationChange: (Int) -> Unit,
    autoDurationFromBeats: Boolean,
    onAutoDurationChange: (Boolean) -> Unit,
    lyricsRaw: String,
    onLyricsChange: (String) -> Unit,
    lyricsMode: LyricsTimingMode,
    onLyricsModeChange: (LyricsTimingMode) -> Unit,
    includeText: Boolean,
    onIncludeTextChange: (Boolean) -> Unit,
    topText: String,
    onTopTextChange: (String) -> Unit,
    subText: String,
    onSubTextChange: (String) -> Unit,
    selectedPreset: TransitionPreset,
    onPresetChange: (TransitionPreset) -> Unit,
    selectedFilter: ColorFilter,
    onFilterChange: (ColorFilter) -> Unit,
    selectedExtras: Set<String>,
    onExtrasChange: (Set<String>) -> Unit,
    isBuilding: Boolean,
    lastResult: BatchReelResult?,
    onBuildAction: (Int) -> Unit,
    onSavePresetClick: () -> Unit,
    onJumpToBeatSync: () -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            val imported = withContext(Dispatchers.IO) {
                BatchReelXmlBuilder.importPhotos(context, uris)
            }
            importing = false
            if (imported.isNotEmpty()) {
                onPhotosChanged(selectedPhotos + imported)
                onMessage("Added ${imported.size} photo(s)")
            } else {
                onMessage("Could not import selected photos")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Photos Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Batch Photos (${selectedPhotos.size})", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (selectedPhotos.isEmpty()) "Optional — defaults to local sample photos"
                            else "Order defines scene sequence",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(onClick = { photoPicker.launch("image/*") }, enabled = !importing) {
                        if (importing) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Add")
                        }
                    }
                }

                if (selectedPhotos.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        itemsIndexed(selectedPhotos) { index, path ->
                            PhotoThumbCard(
                                path = path,
                                index = index,
                                total = selectedPhotos.size,
                                onMoveLeft = {
                                    if (index > 0) {
                                        val next = selectedPhotos.toMutableList()
                                        val tmp = next[index - 1]
                                        next[index - 1] = next[index]
                                        next[index] = tmp
                                        onPhotosChanged(next)
                                    }
                                },
                                onMoveRight = {
                                    if (index < selectedPhotos.lastIndex) {
                                        val next = selectedPhotos.toMutableList()
                                        val tmp = next[index + 1]
                                        next[index + 1] = next[index]
                                        next[index] = tmp
                                        onPhotosChanged(next)
                                    }
                                },
                                onRemove = {
                                    onPhotosChanged(selectedPhotos.filterIndexed { i, _ -> i != index })
                                }
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = singlePhotoRepeat, onCheckedChange = onSinglePhotoRepeatChange)
                            Text("Repeat 1st photo across cuts", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { onPhotosChanged(emptyList()) }) {
                            Text("Clear")
                        }
                    }
                }
            }
        }

        // Beat Link Banner
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (beatAnalysis != null) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().clickable { onJumpToBeatSync() }
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    Icons.Outlined.GraphicEq,
                    contentDescription = null,
                    tint = if (beatAnalysis != null) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    if (beatAnalysis != null) {
                        "Beat Sync linked: ${beatAnalysis.beatsMs.size} beats • ${beatAnalysis.bpm} BPM"
                    } else {
                        "No audio linked — tap to analyze beats in Beat Sync"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (beatAnalysis != null) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
            }
        }

        // Lyrics & Text Overlay Card
        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Text & Lyrics Overlays", style = MaterialTheme.typography.titleSmall)
                    Switch(checked = includeText, onCheckedChange = onIncludeTextChange)
                }

                if (includeText) {
                    OutlinedTextField(
                        value = topText,
                        onValueChange = onTopTextChange,
                        label = { Text("Top Heading (Hindi / English)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = subText,
                        onValueChange = onSubTextChange,
                        label = { Text("Sub Heading") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = lyricsRaw,
                        onValueChange = onLyricsChange,
                        label = { Text("Lyrics Lines (one line per cut)") },
                        placeholder = { Text("राधे राधे\nमुरली मनोहर\nप्रेम और शांति\nहरे कृष्ण") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Timing:", style = MaterialTheme.typography.labelMedium)
                        LyricsTimingMode.entries.forEach { mode ->
                            FilterChip(
                                selected = lyricsMode == mode,
                                onClick = { onLyricsModeChange(mode) },
                                label = { Text(mode.label, fontSize = 12.sp) }
                            )
                        }
                    }
                }
            }
        }

        // Style, Duration & Extra Effects Card
        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Preset, Filter & Duration", style = MaterialTheme.typography.titleSmall)
                PresetDropdown(selectedPreset, onPresetChange)

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ColorFilter.entries.forEach { filter ->
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { onFilterChange(filter) },
                            label = { Text(filter.shortSlug, fontSize = 12.sp) }
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(10, 15, 20, 30).forEach { sec ->
                        FilterChip(
                            selected = !autoDurationFromBeats && durationSeconds == sec,
                            onClick = {
                                onAutoDurationChange(false)
                                onDurationChange(sec)
                            },
                            label = { Text("${sec}s") }
                        )
                    }
                    if (beatAnalysis != null) {
                        FilterChip(
                            selected = autoDurationFromBeats,
                            onClick = { onAutoDurationChange(!autoDurationFromBeats) },
                            label = { Text("Auto Beat") }
                        )
                    }
                }

                Text("Extra Effects (${selectedExtras.size})", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ExtraEffect.entries.forEach { effect ->
                        val active = effect.id in selectedExtras
                        FilterChip(
                            selected = active,
                            onClick = {
                                val next = selectedExtras.toMutableSet()
                                if (active) next.remove(effect.id) else next.add(effect.id)
                                onExtrasChange(next)
                            },
                            label = { Text(effect.label.substringBefore(" ("), fontSize = 11.sp) }
                        )
                    }
                }
            }
        }

        // Actions
        Button(
            onClick = { onBuildAction(0) },
            enabled = !isBuilding,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
        ) {
            if (isBuilding) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Outlined.Movie, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Build Batch XML & Open in AM")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onBuildAction(1) }, enabled = !isBuilding, modifier = Modifier.weight(1f)) {
                Text("Share")
            }
            OutlinedButton(onClick = { onBuildAction(2) }, enabled = !isBuilding, modifier = Modifier.weight(1f)) {
                Text("Save")
            }
            OutlinedButton(onClick = onSavePresetClick, modifier = Modifier.weight(1f)) {
                Text("Preset")
            }
        }

        if (lastResult != null) {
            ValidationSummaryCard(lastResult)
        }
    }
}

@Composable
private fun PhotoThumbCard(
    path: String,
    index: Int,
    total: Int,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onRemove: () -> Unit
) {
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = path) {
        value = withContext(Dispatchers.IO) { decodeThumbnail(path, 180) }
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(88.dp)
    ) {
        Box(
            modifier = Modifier
                .size(width = 84.dp, height = 118.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
        ) {
            val bmp = bitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Scene ${index + 1}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    Icons.Outlined.Image,
                    contentDescription = null,
                    modifier = Modifier.align(Alignment.Center),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp)
            ) {
                Text(
                    "${index + 1}",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.9f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(22.dp)
                    .clickable(onClick = onRemove)
            ) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "Remove",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(3.dp)
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onMoveLeft,
                enabled = index > 0,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Move left", modifier = Modifier.size(16.dp))
            }
            IconButton(
                onClick = onMoveRight,
                enabled = index < total - 1,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Move right", modifier = Modifier.size(16.dp))
            }
        }
    }
}

// =====================================================================
// TAB 3: PRESET LIBRARY
// =====================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetLibraryTab(
    presets: List<CreatorPreset>,
    onPresetsChanged: (List<CreatorPreset>) -> Unit,
    onApplyPreset: (CreatorPreset) -> Unit,
    onSaveCurrentClick: () -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var moodFilter by remember { mutableStateOf<String?>(null) }
    var importDialogOpen by remember { mutableStateOf(false) }
    var exportDialogText by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<CreatorPreset?>(null) }
    var tagTarget by remember { mutableStateOf<CreatorPreset?>(null) }
    var deleteTarget by remember { mutableStateOf<CreatorPreset?>(null) }

    val filtered = remember(presets, query, moodFilter) {
        CustomPresetStore.search(presets, query, moodFilter)
    }

    fun reload() {
        scope.launch {
            onPresetsChanged(withContext(Dispatchers.IO) { CustomPresetStore.list(context) })
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search presets, tags, or BPM") },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Outlined.Close, contentDescription = "Clear")
                    }
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = moodFilter == null,
                onClick = { moodFilter = null },
                label = { Text("All", fontSize = 12.sp) }
            )
            CustomPresetStore.MOODS.forEach { mood ->
                FilterChip(
                    selected = moodFilter == mood,
                    onClick = { moodFilter = if (moodFilter == mood) null else mood },
                    label = { Text(mood, fontSize = 12.sp) }
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = onSaveCurrentClick, modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("New", fontSize = 13.sp)
            }
            OutlinedButton(onClick = { importDialogOpen = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Import", fontSize = 13.sp)
            }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val json = withContext(Dispatchers.IO) { CustomPresetStore.exportJson(context) }
                        exportDialogText = json
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Export", fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(10.dp))

        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "No presets match your filter.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(filtered, key = { it.id }) { preset ->
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        preset.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val presetMeta = TransitionPreset.fromId(preset.presetId).shortSlug
                                    val filterMeta = ColorFilter.fromId(preset.filterId).shortSlug
                                    Text(
                                        "$presetMeta • $filterMeta",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                StatBadge(preset.mood)
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (preset.bpmHint > 0) StatBadge("${preset.bpmHint} BPM")
                                preset.tags.forEach { tag ->
                                    AssistChip(
                                        onClick = { query = tag },
                                        label = { Text("#$tag", fontSize = 11.sp) }
                                    )
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                FilledTonalButton(onClick = { onApplyPreset(preset) }) {
                                    Text("Apply", fontSize = 12.sp)
                                }
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            CustomPresetStore.exportToFile(context, preset)
                                        }
                                        res.onSuccess { (file, uri) ->
                                            val outcome = BatchReelXmlBuilder.shareToAlightMotion(
                                                context, uri, file.nameWithoutExtension
                                            )
                                            onMessage(
                                                if (outcome == ShareOutcome.FAILED) "Share failed"
                                                else "Sent ${preset.name} XML"
                                            )
                                        }.onFailure { err ->
                                            onMessage("Invalid XML: ${err.message}")
                                        }
                                    }
                                }) {
                                    Text("AM XML", fontSize = 12.sp)
                                }
                                IconButton(onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { CustomPresetStore.duplicate(context, preset.id) }
                                        reload()
                                        onMessage("Duplicated \"${preset.name}\"")
                                    }
                                }) {
                                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Duplicate", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { renameTarget = preset }) {
                                    Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = "Rename", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { tagTarget = preset }) {
                                    Icon(Icons.Outlined.Label, contentDescription = "Tags", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { deleteTarget = preset }) {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = "Delete",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (importDialogOpen) {
        var rawInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { importDialogOpen = false },
            title = { Text("Import Preset JSON or XML") },
            text = {
                OutlinedTextField(
                    value = rawInput,
                    onValueChange = { rawInput = it },
                    label = { Text("Paste JSON array/object or AM <scene> XML") },
                    minLines = 5,
                    maxLines = 9,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            CustomPresetStore.importJson(context, rawInput, merge = true)
                        }
                        res.onSuccess { count ->
                            importDialogOpen = false
                            reload()
                            onMessage("Imported $count preset(s)")
                        }.onFailure { err ->
                            onMessage("Import failed: ${err.message}")
                        }
                    }
                }) { Text("Import") }
            },
            dismissButton = {
                TextButton(onClick = { importDialogOpen = false }) { Text("Cancel") }
            }
        )
    }

    if (exportDialogText != null) {
        val json = exportDialogText!!
        AlertDialog(
            onDismissRequest = { exportDialogText = null },
            title = { Text("Export Preset Library") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${presets.size} presets ready as JSON (${json.length} chars).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp)
                    ) {
                        Text(
                            json.take(900) + if (json.length > 900) "\n…" else "",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            modifier = Modifier.padding(8.dp).verticalScroll(rememberScrollState())
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = withContext(Dispatchers.IO) { CustomPresetStore.exportToFile(context, null) }
                        res.onSuccess { (file, uri) ->
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_TITLE, file.name)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            val chooser = Intent.createChooser(intent, "Share Presets JSON").apply {
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(chooser) }
                            onMessage("Saved ${file.name}")
                        }.onFailure { err ->
                            onMessage("Export failed: ${err.message}")
                        }
                        exportDialogText = null
                    }
                }) { Text("Save & Share File") }
            },
            dismissButton = {
                TextButton(onClick = {
                    val copied = CaptionStudioStore.copyToClipboard(context, json, "AM Presets JSON")
                    onMessage(if (copied) "Copied JSON to clipboard" else "Copy failed")
                    exportDialogText = null
                }) { Text("Copy JSON") }
            }
        )
    }

    renameTarget?.let { target ->
        var nextName by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Preset") },
            text = {
                OutlinedTextField(
                    value = nextName,
                    onValueChange = { nextName = it },
                    label = { Text("Preset Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { CustomPresetStore.rename(context, target.id, nextName) }
                        reload()
                        renameTarget = null
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }

    tagTarget?.let { target ->
        var nextTags by remember(target.id) { mutableStateOf(target.tags.joinToString(", ")) }
        var nextMood by remember(target.id) { mutableStateOf(target.mood) }
        AlertDialog(
            onDismissRequest = { tagTarget = null },
            title = { Text("Edit Tags & Mood") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = nextTags,
                        onValueChange = { nextTags = it },
                        label = { Text("Tags (comma separated)") },
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CustomPresetStore.MOODS.forEach { mood ->
                            FilterChip(
                                selected = nextMood == mood,
                                onClick = { nextMood = mood },
                                label = { Text(mood, fontSize = 11.sp) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            val tags = nextTags.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                            CustomPresetStore.updateTags(context, target.id, tags)
                            CustomPresetStore.updateMood(context, target.id, nextMood)
                        }
                        reload()
                        tagTarget = null
                    }
                }) { Text("Update") }
            },
            dismissButton = { TextButton(onClick = { tagTarget = null }) { Text("Cancel") } }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Preset?") },
            text = { Text("Remove \"${target.name}\" from your saved library?") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { CustomPresetStore.delete(context, target.id) }
                            reload()
                            deleteTarget = null
                            onMessage("Deleted \"${target.name}\"")
                        }
                    }
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } }
        )
    }
}

// =====================================================================
// TAB 4: CAPTION STUDIO
// =====================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CaptionStudioTab(
    state: CaptionStudioState,
    onStateChanged: (CaptionStudioState) -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var languageFilter by remember { mutableStateOf<CaptionLanguage?>(null) }
    var activeLanguage by remember { mutableStateOf(CaptionLanguage.HINGLISH) }
    var hookText by remember { mutableStateOf("") }
    var captionText by remember { mutableStateOf("") }
    var hashtagsText by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(true) }

    val filteredHooks = remember(state.hooks, languageFilter) {
        if (languageFilter == null) state.hooks else state.hooks.filter { it.language == languageFilter }
    }
    val filteredCaptions = remember(state.captions, languageFilter) {
        if (languageFilter == null) state.captions else state.captions.filter { it.language == languageFilter }
    }
    val formattedPost = remember(hookText, captionText, hashtagsText) {
        CaptionStudioStore.formatPost(hookText, captionText, hashtagsText)
    }
    val hashtagCount = remember(hashtagsText) {
        hashtagsText.split(Regex("\\s+")).count { it.startsWith("#") && it.length > 1 }
    }

    fun reload() {
        scope.launch {
            onStateChanged(withContext(Dispatchers.IO) { CaptionStudioStore.loadState(context) })
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Language filter
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = languageFilter == null,
                onClick = { languageFilter = null },
                label = { Text("All") }
            )
            CaptionLanguage.entries.forEach { lang ->
                FilterChip(
                    selected = languageFilter == lang,
                    onClick = {
                        languageFilter = lang
                        activeLanguage = lang
                    },
                    label = { Text(lang.label) }
                )
            }
        }

        // Hook Section
        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Hook (Scroll-Stopper)", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filteredHooks, key = { it.id }) { hook ->
                        SuggestionChip(
                            onClick = {
                                hookText = hook.text
                                activeLanguage = hook.language
                            },
                            label = {
                                Text(
                                    hook.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 220.dp),
                                    fontSize = 12.sp
                                )
                            }
                        )
                    }
                }
                OutlinedTextField(
                    value = hookText,
                    onValueChange = { hookText = it },
                    label = { Text("Opening hook line") },
                    singleLine = false,
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Caption Body Section
        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. Caption Body", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filteredCaptions, key = { it.id }) { tpl ->
                        AssistChip(
                            onClick = {
                                captionText = tpl.body
                                activeLanguage = tpl.language
                            },
                            label = { Text(tpl.title, fontSize = 12.sp) }
                        )
                    }
                }
                OutlinedTextField(
                    value = captionText,
                    onValueChange = { captionText = it },
                    label = { Text("Hindi / Hinglish / English caption") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Hashtags Section
        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("3. Hashtag Sets", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "$hashtagCount tags",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.hashtagSets.forEach { set ->
                        AssistChip(
                            onClick = {
                                val joined = set.tags.joinToString(" ")
                                hashtagsText = if (hashtagsText.isBlank()) joined
                                else "$hashtagsText $joined"
                            },
                            label = { Text("+ ${set.name}", fontSize = 12.sp) }
                        )
                    }
                }
                OutlinedTextField(
                    value = hashtagsText,
                    onValueChange = { hashtagsText = it },
                    label = { Text("Hashtags") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                if (hashtagsText.isNotBlank()) {
                    TextButton(onClick = { hashtagsText = "" }, modifier = Modifier.align(Alignment.End)) {
                        Text("Clear tags")
                    }
                }
            }
        }

        // Preview & Copy Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Post Preview", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "${formattedPost.length} chars",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    formattedPost.ifBlank { "Pick a hook, caption, and hashtags above to preview your Instagram Reel post." },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (formattedPost.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (formattedPost.isBlank()) {
                                onMessage("Write or pick a caption first")
                                return@Button
                            }
                            val copied = CaptionStudioStore.copyToClipboard(context, formattedPost)
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    CaptionStudioStore.saveToHistory(
                                        context, hookText, captionText, hashtagsText, activeLanguage, "Reel"
                                    )
                                }
                                reload()
                            }
                            if (copied) {
                                Toast.makeText(context, "Caption copied & saved!", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Full Post")
                    }
                    OutlinedButton(
                        onClick = {
                            if (formattedPost.isBlank()) return@OutlinedButton
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    CaptionStudioStore.saveToHistory(
                                        context, hookText, captionText, hashtagsText, activeLanguage, "Draft"
                                    )
                                }
                                reload()
                                onMessage("Saved to caption history")
                            }
                        }
                    ) {
                        Text("Save Draft")
                    }
                }
            }
        }

        // History Section
        Row(
            Modifier.fillMaxWidth().clickable { showHistory = !showHistory },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("History (${state.history.size})", style = MaterialTheme.typography.titleSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.history.isNotEmpty() && showHistory) {
                    TextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { CaptionStudioStore.clearHistory(context) }
                            reload()
                            onMessage("History cleared")
                        }
                    }) { Text("Clear all") }
                }
                Icon(
                    if (showHistory) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null
                )
            }
        }

        if (showHistory) {
            if (state.history.isEmpty()) {
                Text(
                    "Copied and saved captions will appear here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                state.history.forEach { entry ->
                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    formatTimestamp(entry.createdAtMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                StatBadge(CaptionLanguage.fromId(entry.language).label)
                            }
                            Text(
                                CaptionStudioStore.formatPost(entry.hook, entry.caption, entry.hashtags),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = {
                                    hookText = entry.hook
                                    captionText = entry.caption
                                    hashtagsText = entry.hashtags
                                    activeLanguage = CaptionLanguage.fromId(entry.language)
                                    onMessage("Loaded draft")
                                }) { Text("Load") }
                                TextButton(onClick = {
                                    val full = CaptionStudioStore.formatPost(entry.hook, entry.caption, entry.hashtags)
                                    CaptionStudioStore.copyToClipboard(context, full)
                                    onMessage("Copied!")
                                }) { Text("Copy") }
                                TextButton(onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { CaptionStudioStore.deleteHistory(context, entry.id) }
                                        reload()
                                    }
                                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================
// SHARED COMPOSABLES & HELPERS
// =====================================================================

@Composable
private fun PresetDropdown(
    selected: TransitionPreset,
    onSelect: (TransitionPreset) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = selected.label,
            onValueChange = {},
            readOnly = true,
            label = { Text("Transition Preset (Verified AM Effects)") },
            trailingIcon = {
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable { expanded = true }
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            TransitionPreset.entries.forEach { preset ->
                DropdownMenuItem(
                    text = { Text(preset.label, fontSize = 13.sp) },
                    onClick = {
                        onSelect(preset)
                        expanded = false
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SaveCurrentPresetDialog(
    defaultMood: String,
    bpmHint: Int,
    onDismiss: () -> Unit,
    onSave: (name: String, mood: String, tags: String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var mood by remember { mutableStateOf(defaultMood) }
    var tags by remember { mutableStateOf("9x16, reel") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save as Custom Preset") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Preset Name") },
                    placeholder = { Text("e.g. Golden Beat Drop") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (bpmHint > 0) {
                    Text(
                        "BPM hint attached: $bpmHint BPM",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text("Tags (comma separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CustomPresetStore.MOODS.forEach { m ->
                        FilterChip(
                            selected = mood == m,
                            onClick = { mood = m },
                            label = { Text(m, fontSize = 11.sp) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name.ifBlank { "My Custom Reel" }, mood, tags) }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ValidationSummaryCard(result: BatchReelResult) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    Icons.Outlined.Verified,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    if (result.validated) "DOM Validated • Ready for Alight Motion" else "Generated",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StatBadge("${result.sceneCount} scenes")
                StatBadge("${result.effectCount} effects")
                StatBadge("${result.bookmarkCount} beats")
                if (result.lyricCount > 0) StatBadge("${result.lyricCount} lyrics")
                StatBadge("${(result.bytes / 1024).coerceAtLeast(1)} KB")
            }
            Text(
                result.file.name,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StatBadge(label: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

private fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}

private fun formatTimestamp(ms: Long): String =
    runCatching { SimpleDateFormat("dd MMM, hh:mm a", Locale.US).format(Date(ms)) }.getOrDefault("")

private fun decodeThumbnail(path: String, reqSize: Int): Bitmap? = runCatching {
    val file = File(path.removePrefix("file://"))
    if (!file.exists()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    var inSample = 1
    while (bounds.outWidth / inSample > reqSize * 2 && bounds.outHeight / inSample > reqSize * 2) {
        inSample *= 2
    }
    BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = inSample })
}.getOrNull()
