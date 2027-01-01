package ai.antigem.data.creator

import ai.antigem.data.alightmotion.AlightMotionXmlStudio
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ColorFilter
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ExtraEffect
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ShareOutcome
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.TransitionPreset
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import org.w3c.dom.Element
import org.xml.sax.InputSource

/**
 * Builds complete 9:16 (1080×1920, 30 fps) Alight Motion 5.0.x XML projects from:
 *   - 1 or many photos (multi-scene batch reel, no 4-photo cap)
 *   - optional beat timestamps from [AudioBeatDetector]
 *   - optional Hindi/Devanagari/English lyrics lines (timed evenly or to beats)
 *   - verified [TransitionPreset], [ColorFilter], and [ExtraEffect] IDs from [AlightMotionXmlStudio]
 *
 * Every com.alightcreative.* effect ID, property name, type, and easing curve is reused
 * verbatim from [AlightMotionXmlStudio] (no invented effect IDs). All XML output is
 * validated with a real DOM parser before saving or sharing via the app's FileProvider.
 */
object BatchReelXmlBuilder {

    const val CANVAS_WIDTH = AlightMotionXmlStudio.CANVAS_WIDTH
    const val CANVAS_HEIGHT = AlightMotionXmlStudio.CANVAS_HEIGHT
    const val FPS = AlightMotionXmlStudio.FPS

    private const val AM_VERSION = "1028414"
    private const val AM_LABEL = "com.alightcreative.motion/5.0.273.1028414"

    // Exact easing curves verified in AlightMotionXmlStudio
    private const val EASE_SMOOTH = "cubicBezier 0.42 0.0 0.58 1.0"
    private const val EASE_OUT = "cubicBezier 0.0 0.71 0.18 1.0"
    private const val EASE_DECEL = "cubicBezier 0.0 0.62 0.2 1.0"
    private const val EASE_IN = "cubicBezier 0.82 0.0 1.0 0.29"
    private const val EASE_SNAP = "cubicBezier 0.0 0.78 0.17 1.0"
    private const val EASE_POP = "cubicBezier 0.0 1.0 0.18 1.0"

    enum class LyricsTimingMode(val id: String, val label: String) {
        BEAT_SYNC("beat_sync", "Beat Sync"),
        EVEN("even", "Even Split")
    }

    data class BatchReelRequest(
        val photos: List<String> = emptyList(),
        val beatTimestampsMs: List<Long> = emptyList(),
        val bpmHint: Int = 0,
        val durationSeconds: Int = 15,
        val autoDurationFromBeats: Boolean = false,
        val lyricsLines: List<String> = emptyList(),
        val lyricsTimingMode: LyricsTimingMode = LyricsTimingMode.BEAT_SYNC,
        val topText: String = "",
        val subText: String = "",
        val includeTextOverlays: Boolean = true,
        val preset: TransitionPreset = TransitionPreset.ZOOM_PUNCH_BLUR,
        val filter: ColorFilter = ColorFilter.DIVINE_GOLD,
        val extraEffects: Set<String> = ExtraEffect.defaultIds,
        val singlePhotoRepeat: Boolean = false,
        val title: String = "ReetAI Creator Reel",
        val minCutMs: Int = 1100,
        val maxSegments: Int = 16
    )

    data class BuiltXml(
        val xml: String,
        val sceneCount: Int,
        val effectCount: Int,
        val bookmarkCount: Int,
        val lyricCount: Int,
        val totalTimeMs: Int
    )

    data class BatchReelResult(
        val file: File,
        val backupFile: File,
        val contentUri: Uri,
        val xml: String,
        val sceneCount: Int,
        val effectCount: Int,
        val bookmarkCount: Int,
        val lyricCount: Int,
        val totalTimeMs: Int,
        val bytes: Int,
        val validated: Boolean
    )

    /** Copies any number of gallery-picked image URIs into a clean no-space folder for reliable AM imports. */
    fun importPhotos(context: Context, uris: List<Uri>): List<String> {
        if (uris.isEmpty()) return emptyList()
        val dir = exportMediaDir(context)
        val saved = mutableListOf<String>()
        val stamp = System.currentTimeMillis()
        uris.forEachIndexed { index, uri ->
            val target = File(dir, "batch-${stamp}-${index + 1}.jpg")
            val ok = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                } != null
            }.getOrDefault(false)
            if (ok && target.exists() && target.length() > 0L) {
                saved.add(target.absolutePath)
            }
        }
        return saved
    }

    /** Generates, DOM-validates, saves (Downloads + internal backup), and wraps in FileProvider URI. */
    fun buildAndSave(context: Context, request: BatchReelRequest): Result<BatchReelResult> = runCatching {
        val photos = resolvePhotoUris(context, request.photos, request.singlePhotoRepeat)
        val built = buildXml(request, photos)
        val validationError = validateXml(built.xml, built.totalTimeMs)
        if (validationError != null) error(validationError)

        val safePreset = sanitizeSlug(request.preset.shortSlug)
        val safeFilter = sanitizeSlug(request.filter.shortSlug)
        val beatTag = if (request.beatTimestampsMs.isNotEmpty()) "-BeatSync" else ""
        val secs = max(1, (built.totalTimeMs + 500) / 1000)
        val fileName = "ReetAI-Creator${beatTag}-${safePreset}-${safeFilter}-${secs}s-9x16.xml"

        val backupDir = File(context.filesDir, "creator/xml").apply { mkdirs() }
        val backupFile = File(backupDir, fileName)
        backupFile.writeText(built.xml, Charsets.UTF_8)

        val shareFile = trySaveToDownloads(fileName, built.xml)
            ?: File(context.cacheDir, "creator_xml").apply { mkdirs() }.let { dir ->
                File(dir, fileName).apply { writeText(built.xml, Charsets.UTF_8) }
            }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", shareFile)

        BatchReelResult(
            file = shareFile,
            backupFile = backupFile,
            contentUri = uri,
            xml = built.xml,
            sceneCount = built.sceneCount,
            effectCount = built.effectCount,
            bookmarkCount = built.bookmarkCount,
            lyricCount = built.lyricCount,
            totalTimeMs = built.totalTimeMs,
            bytes = built.xml.toByteArray(Charsets.UTF_8).size,
            validated = true
        )
    }

    /** Validates an arbitrary Alight Motion XML template, saves it, and returns a shareable FileProvider URI. */
    fun saveAndPrepareRawXml(
        context: Context,
        name: String,
        xml: String
    ): Result<Pair<File, Uri>> = runCatching {
        val error = validateXml(xml, expectedMs = null)
        if (error != null) error(error)
        val fileName = "ReetAI-${sanitizeSlug(name)}-9x16.xml"
        val shareFile = trySaveToDownloads(fileName, xml)
            ?: File(context.cacheDir, "creator_xml").apply { mkdirs() }.let { dir ->
                File(dir, fileName).apply { writeText(xml, Charsets.UTF_8) }
            }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", shareFile)
        shareFile to uri
    }

    /** Convenience wrapper delegating to [AlightMotionXmlStudio.shareToAlightMotion]. */
    fun shareToAlightMotion(
        context: Context,
        uri: Uri,
        title: String = "ReetAI Creator XML"
    ): ShareOutcome = AlightMotionXmlStudio.shareToAlightMotion(context, uri, title)

    /** Convenience wrapper delegating to [AlightMotionXmlStudio.shareWithChooser]. */
    fun shareWithChooser(
        context: Context,
        uri: Uri,
        title: String = "Share Alight Motion XML"
    ): Boolean = AlightMotionXmlStudio.shareWithChooser(context, uri, title)

    fun isAlightMotionInstalled(context: Context): Boolean =
        AlightMotionXmlStudio.isAlightMotionInstalled(context)

    /** Builds the raw 9:16 Alight Motion XML string with resolved photo URIs. */
    fun buildXml(request: BatchReelRequest, resolvedPhotos: List<String>): BuiltXml {
        val totalMs = resolveTotalDurationMs(request)
        val cleanBeats = request.beatTimestampsMs
            .map { it.toInt() }
            .filter { it in 200 until totalMs - 200 }
            .distinct()
            .sorted()

        val photoPool = if (resolvedPhotos.isNotEmpty()) {
            resolvedPhotos
        } else {
            listOf("file:///storage/emulated/0/Pictures/Rea/rea-photo.jpg")
        }

        val cutPoints = computeCutPoints(
            totalMs = totalMs,
            beats = cleanBeats,
            photoCount = if (request.singlePhotoRepeat) 1 else photoPool.size,
            minCutMs = request.minCutMs.coerceAtLeast(650),
            maxSegments = request.maxSegments.coerceIn(1, 32)
        )

        val segCount = cutPoints.size + 1
        val boundaries = buildList {
            add(0)
            addAll(cutPoints)
            add(totalMs)
        }
        val segs = (0 until segCount).map { idx ->
            val rawStart = boundaries[idx]
            val rawEnd = boundaries[idx + 1]
            val segLen = max(1, rawEnd - rawStart)
            val halfOv = min(325, segLen / 4)
            val s = if (idx == 0) 0 else max(0, rawStart - halfOv)
            val e = if (idx == segCount - 1) totalMs else min(totalMs, rawEnd + halfOv)
            Seg(id = 10 + idx, s = s, e = max(s + 200, e))
        }

        val scenePhotos = if (request.singlePhotoRepeat) {
            List(segCount) { photoPool.first() }
        } else {
            List(segCount) { idx -> photoPool[idx % photoPool.size] }
        }

        val extras = request.extraEffects
        val hasTile = ExtraEffect.TILE_MIRROR.id in extras
        val hasMblur = ExtraEffect.MOTION_BLUR.id in extras
        val hasSharpen = ExtraEffect.SHARPEN.id in extras
        val hasShake = ExtraEffect.SHAKE_KICK.id in extras
        val hasRgb = ExtraEffect.RGB_SPLIT.id in extras
        val hasGlow = ExtraEffect.SOFT_GLOW.id in extras
        val hasWave = ExtraEffect.WAVE_WARP.id in extras
        val hasFloat = ExtraEffect.CAMERA_FLOAT.id in extras
        val hasSwing = ExtraEffect.SWING_BOUNCE.id in extras
        val hasRays = ExtraEffect.GOD_RAYS.id in extras
        val hasStreaks = ExtraEffect.LIGHT_STREAKS.id in extras
        val hasStars = ExtraEffect.SPARKLE_STARS.id in extras
        val hasGrain = ExtraEffect.FILM_GRAIN.id in extras

        var effectTotal = 0
        val layers = mutableListOf<String>()

        // Base black background shape
        layers += """    <shape id="1" label="Black BG" startTime="0" endTime="$totalMs" fillType="color" s=".rect">
      <transform>
        <location value="${xyz(540.0, 960.0)}" />
        <scale value="${sc(1.0)}" />
      </transform>
      <fillColor value="#ff000000" />
      <property name="size" type="vec2" value="${f6(CANVAS_WIDTH.toDouble())},${f6(CANVAS_HEIGHT.toDouble())}" />
    </shape>"""

        segs.forEachIndexed { idx, seg ->
            val transforms = mutableListOf<String>()
            val fx = mutableListOf<String>()
            val isFirst = idx == 0
            val isLast = idx == segs.lastIndex
            val segLen = seg.e - seg.s
            val enterMs = min(420, max(120, segLen / 3))
            val exitMs = min(340, max(120, segLen / 3))

            if (hasTile) fx += tileEffect()
            if (hasMblur) fx += motionBlurEffect(2.8)

            when (request.preset) {
                TransitionPreset.ZOOM_PUNCH_BLUR -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(if (isFirst) 1.02 else 1.42), null),
                        Triple(seg.s + enterMs, sc(if (isFirst) 1.05 else 1.06), EASE_SNAP),
                        Triple(seg.e - exitMs, sc(1.10), EASE_SMOOTH),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.46), EASE_IN)
                    ))
                    fx += blurPulseEffect(seg, !isFirst, !isLast, 0.30, enterMs, exitMs)
                    fx += exposureFlashEffect(seg, !isFirst, !isLast, 0.68, enterMs, exitMs)
                }
                TransitionPreset.WHIP_SHAKE_SLIDE -> {
                    val enterX = if (isFirst) 540.0 else 1620.0
                    val exitX = if (isLast) 540.0 else -540.0
                    transforms += tAnim("location", seg, listOf(
                        Triple(seg.s, xyz(enterX, 960.0), null),
                        Triple(seg.s + enterMs, xyz(540.0, 960.0), EASE_SNAP),
                        Triple(seg.e - exitMs, xyz(540.0, 960.0), null),
                        Triple(seg.e, xyz(exitX, 960.0), EASE_IN)
                    ))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(1.10), null),
                        Triple(seg.s + enterMs, sc(1.04), EASE_SMOOTH),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.12), EASE_IN)
                    ))
                    transforms += tAnim("rotation", seg, listOf(
                        Triple(seg.s, if (isFirst) "0.000000" else "6.500000", null),
                        Triple(seg.s + enterMs, "0.000000", EASE_SNAP),
                        Triple(seg.e - exitMs, "0.000000", null),
                        Triple(seg.e, if (isLast) "0.000000" else "-6.500000", EASE_IN)
                    ))
                    fx += dirBlurEffect(seg, !isFirst, !isLast, 0.0, 0.85, enterMs, exitMs)
                    fx += shakeKickEffect(seg, !isFirst, !isLast, 78.0, enterMs, exitMs)
                }
                TransitionPreset.GOLDEN_WIPE_ZOOM -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(if (isFirst) 1.02 else 1.18), null),
                        Triple(seg.s + enterMs, sc(1.05), EASE_SNAP),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.22), EASE_SMOOTH)
                    ))
                    if (!isFirst) fx += wipeRevealEffect(seg, if (idx % 2 == 0) 45.0 else -45.0, enterMs)
                    fx += zoomBlurEffect(seg, !isFirst, !isLast, 0.50, enterMs, exitMs)
                    fx += godRaysEffect(seg, "#ffffd27a", 1.15)
                    fx += exposureFlashEffect(seg, !isFirst, !isLast, 0.64, enterMs, exitMs)
                }
                TransitionPreset.SPIN_RGB_GLITCH -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(if (isFirst) 1.02 else 1.40), null),
                        Triple(seg.s + enterMs, sc(1.04), EASE_SNAP),
                        Triple(seg.e - exitMs, sc(1.08), EASE_SMOOTH),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.42), EASE_IN)
                    ))
                    transforms += tAnim("rotation", seg, listOf(
                        Triple(seg.s, if (isFirst) "0.000000" else "-18.000000", null),
                        Triple(seg.s + enterMs, "0.000000", EASE_SNAP),
                        Triple(seg.e - exitMs, "0.000000", null),
                        Triple(seg.e, if (isLast) "0.000000" else "18.000000", EASE_IN)
                    ))
                    fx += zoomBlurEffect(seg, !isFirst, !isLast, 0.60, enterMs, exitMs)
                    fx += rgbSplitEffect(seg, !isFirst, !isLast, 0.24, enterMs, exitMs)
                    fx += streaksEffect(seg, !isFirst, !isLast, 0.16, enterMs, exitMs)
                }
                TransitionPreset.FLIP_3D_LIGHT -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(1.06), null),
                        Triple(seg.e, sc(1.02), EASE_SMOOTH)
                    ))
                    fx += flip3Effect(seg, !isFirst, !isLast, enterMs, exitMs)
                    fx += exposureFlashEffect(seg, !isFirst, !isLast, 0.52, enterMs, exitMs)
                }
                TransitionPreset.SWIRL_VORTEX_BLOOM -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(if (isFirst) 1.02 else 1.24), null),
                        Triple(seg.s + enterMs, sc(1.04), EASE_DECEL),
                        Triple(seg.e - exitMs, sc(1.06), EASE_SMOOTH),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.26), EASE_IN)
                    ))
                    fx += swirlEffect(seg, !isFirst, !isLast, enterMs, exitMs)
                    fx += pinchBulgeEffect(seg, !isFirst, !isLast, 0.65, enterMs, exitMs)
                }
                TransitionPreset.RIPPLE_WAVE_DREAM -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(1.08), null),
                        Triple(seg.s + enterMs, sc(1.03), EASE_SNAP),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.12), EASE_SMOOTH)
                    ))
                    fx += circularRippleEffect(seg, !isFirst, !isLast, enterMs, exitMs)
                    fx += waveWarpSubtleEffect(seg)
                    fx += blurPulseEffect(seg, !isFirst, !isLast, 0.24, enterMs, exitMs)
                }
                TransitionPreset.ELASTIC_SQUEEZE_POP -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(if (isFirst) 1.02 else 1.20), null),
                        Triple(seg.s + enterMs, sc(1.04), EASE_SNAP),
                        Triple(seg.e - exitMs, sc(1.07), EASE_SMOOTH),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.18), EASE_IN)
                    ))
                    fx += squeezeEffect(seg, !isFirst, !isLast, enterMs, exitMs)
                    fx += swingEffect(seg, !isFirst, !isLast, -2.5, 2.0, enterMs, exitMs)
                }
                TransitionPreset.TURBULENT_HEAT_GLOW -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(1.08), null),
                        Triple(seg.e, sc(1.03), EASE_SMOOTH)
                    ))
                    fx += turbulentDisplaceEffect(seg, !isFirst, !isLast, enterMs, exitMs)
                    fx += fractalWarpEffect(seg)
                    fx += exposureFlashEffect(seg, !isFirst, !isLast, 0.62, enterMs, exitMs)
                }
                TransitionPreset.PIXEL_MOSAIC_GLITCH -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(if (isFirst) 1.02 else 1.16), null),
                        Triple(seg.s + enterMs, sc(1.04), EASE_POP),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.14), EASE_IN)
                    ))
                    fx += pixelateEffect(seg, !isFirst, !isLast, enterMs, exitMs)
                    fx += rgbSplitEffect(seg, !isFirst, !isLast, 0.24, enterMs, exitMs)
                    fx += shakeKickEffect(seg, !isFirst, !isLast, 64.0, enterMs, exitMs)
                    fx += filmGrainEffect(0.08)
                }
            }

            transforms += tAnim("opacity", seg, listOf(
                Triple(seg.s, if (isFirst) "0.000000" else "0.150000", null),
                Triple(seg.s + min(340, enterMs), "1.000000", EASE_OUT),
                Triple(seg.e - min(360, exitMs), "1.000000", null),
                Triple(seg.e, "0.000000", EASE_SMOOTH)
            ))

            // Stackable optional extras (avoid duplicates with built-in preset effects)
            if (hasShake && request.preset != TransitionPreset.WHIP_SHAKE_SLIDE && request.preset != TransitionPreset.PIXEL_MOSAIC_GLITCH) {
                fx += shakeKickEffect(seg, !isFirst, !isLast, 46.0, enterMs, exitMs)
            }
            if (hasRgb && request.preset != TransitionPreset.SPIN_RGB_GLITCH && request.preset != TransitionPreset.PIXEL_MOSAIC_GLITCH) {
                fx += rgbSplitEffect(seg, !isFirst, !isLast, 0.16, enterMs, exitMs)
            }
            if (hasWave && request.preset != TransitionPreset.RIPPLE_WAVE_DREAM) {
                fx += waveWarpSubtleEffect(seg)
            }
            if (hasSwing && request.preset != TransitionPreset.ELASTIC_SQUEEZE_POP) {
                fx += swingEffect(seg, !isFirst, !isLast, -1.8, 1.5, enterMs, exitMs)
            }
            if (hasRays && request.preset != TransitionPreset.GOLDEN_WIPE_ZOOM && request.filter != ColorFilter.BHAKTI_GOD_RAYS) {
                fx += godRaysEffect(seg, "#ffffd27a", 1.05)
            }
            if (hasStreaks && request.preset != TransitionPreset.SPIN_RGB_GLITCH) {
                fx += streaksEffect(seg, !isFirst, !isLast, 0.14, enterMs, exitMs)
            }
            if (hasFloat) fx += oscillateEffect()
            if (hasStars) fx += starsEffect(seg)

            val skipDuplicateGrain = request.preset == TransitionPreset.PIXEL_MOSAIC_GLITCH
            val skipDuplicateRays = request.preset == TransitionPreset.GOLDEN_WIPE_ZOOM
            fx += filterEffects(request.filter, hasGlow, hasSharpen, hasGrain, skipDuplicateRays, skipDuplicateGrain, seg)
            effectTotal += fx.size

            layers += """    <shape id="${seg.id}" label="Scene ${idx + 1} - ${esc(request.preset.shortSlug)}" startTime="${seg.s}" endTime="${seg.e}" fillType="media" fillImage="${esc(scenePhotos[idx])}" mediaFillMode="fill" s=".rect">
      <transform>
${transforms.joinToString("\n")}
      </transform>
      <property name="size" type="vec2" value="${f6(CANVAS_WIDTH.toDouble())},${f6(CANVAS_HEIGHT.toDouble())}" />
${fx.joinToString("\n")}
    </shape>"""
        }

        var lyricCount = 0
        if (request.includeTextOverlays) {
            if (request.topText.isNotBlank()) {
                layers += textLayer(
                    id = 60, label = "Top Heading", s = 0, e = totalMs,
                    x = 540.0, y = 235.0, slideFromY = 185.0, size = 26.0, scale = 1.75, wrapWidth = 520,
                    color = "#fffff3d1", text = request.topText.trim(), letterSpacing = 0.08,
                    fadeIn = 0.60, fadeOut = 0.65, glowColor = "#ffffc857", glowAlpha = 0.42
                )
                effectTotal += 3
            }
            if (request.subText.isNotBlank()) {
                layers += textLayer(
                    id = 61, label = "Sub Heading", s = min(150, totalMs / 8), e = totalMs,
                    x = 540.0, y = 325.0, slideFromY = 300.0, size = 16.0, scale = 1.25, wrapWidth = 560,
                    color = "#ffe6d5b8", text = request.subText.trim(), letterSpacing = 0.22,
                    fadeIn = 0.70, fadeOut = 0.65, glowColor = "#ffffd27a", glowAlpha = 0.22
                )
                effectTotal += 3
            }

            val cleanLyrics = request.lyricsLines.map { it.trim() }.filter { it.isNotEmpty() }
            if (cleanLyrics.isNotEmpty()) {
                val lyricSlots = computeLyricSlots(
                    lyricCount = cleanLyrics.size,
                    totalMs = totalMs,
                    beats = cleanBeats,
                    cutPoints = cutPoints,
                    mode = request.lyricsTimingMode
                )
                cleanLyrics.forEachIndexed { idx, line ->
                    val (start, end) = lyricSlots[idx]
                    if (end > start + 220) {
                        val spanSec = (end - start) / 1000.0
                        val fadeIn = min(0.42, spanSec * 0.25)
                        val fadeOut = min(0.38, spanSec * 0.22)
                        layers += textLayer(
                            id = 100 + idx, label = "Lyric ${idx + 1}", s = start, e = end,
                            x = 540.0, y = 1650.0, slideFromY = 1705.0, size = 22.0, scale = 1.60, wrapWidth = 560,
                            color = "#ffffffff", text = line, letterSpacing = 0.05,
                            fadeIn = fadeIn, fadeOut = fadeOut, glowColor = "#ffffd27a", glowAlpha = 0.35
                        )
                        effectTotal += 3
                        lyricCount++
                    }
                }
            }
        }

        // Keep all real beat bookmarks (capped at 120 so XML stays tidy)
        val bookmarks = if (cleanBeats.isNotEmpty()) {
            cleanBeats.take(120)
        } else {
            cutPoints
        }

        val safeTitle = request.title.ifBlank { "ReetAI 9x16 ${request.preset.shortSlug}" }
        val bpmNote = if (request.bpmHint > 0) " | ${request.bpmHint} BPM" else ""
        val xml = buildString {
            append("<?xml version='1.0' encoding='UTF-8' ?>\n")
            append("<!-- Created by Reet2.0 Creator Studio | 9:16 | ${esc(request.preset.label)} | ${esc(request.filter.label)}$bpmNote -->\n")
            append("<scene title=\"").append(esc(safeTitle)).append("\" ")
            append("width=\"").append(CANVAS_WIDTH).append("\" ")
            append("height=\"").append(CANVAS_HEIGHT).append("\" ")
            append("exportWidth=\"").append(CANVAS_WIDTH).append("\" ")
            append("exportHeight=\"").append(CANVAS_HEIGHT).append("\" ")
            append("precompose=\"dynamicResolution\" bgcolor=\"#ff000000\" ")
            append("totalTime=\"").append(totalMs).append("\" fps=\"").append(FPS).append("\" ")
            append("modifiedTime=\"").append(System.currentTimeMillis()).append("\" ")
            append("amver=\"").append(AM_VERSION).append("\" ffver=\"106\" ")
            append("am=\"").append(AM_LABEL).append("\" amplatform=\"android\" ")
            append("retime=\"freeze\" retimeAdaptFPS=\"false\">\n")
            bookmarks.forEach { append("  <bookmark t=\"").append(it).append("\" />\n") }
            layers.forEach { append(it).append("\n") }
            append("</scene>\n")
        }

        return BuiltXml(
            xml = xml,
            sceneCount = segCount,
            effectCount = effectTotal,
            bookmarkCount = bookmarks.size,
            lyricCount = lyricCount,
            totalTimeMs = totalMs
        )
    }

    /** Validates XML structure, 9:16 canvas dimensions, fps, duration, and strictly increasing keyframe times. */
    fun validateXml(xml: String, expectedMs: Int? = null): String? {
        val doc = runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
            }
            factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        }.getOrElse { err ->
            return "Malformed XML: ${err.message ?: err.javaClass.simpleName}"
        }

        val root = doc.documentElement ?: return "Missing <scene> root element."
        if (root.tagName != "scene") return "Unexpected root tag: ${root.tagName}"
        if (root.getAttribute("width") != CANVAS_WIDTH.toString() ||
            root.getAttribute("height") != CANVAS_HEIGHT.toString()
        ) {
            return "Canvas dimensions are not 9:16 (${CANVAS_WIDTH}x${CANVAS_HEIGHT})."
        }
        val fpsAttr = root.getAttribute("fps")
        if (fpsAttr.isNotBlank() && fpsAttr != FPS.toString()) {
            return "Unexpected fps: $fpsAttr (expected $FPS)."
        }
        val totalTime = root.getAttribute("totalTime").toIntOrNull()
            ?: return "Missing or invalid totalTime attribute."
        if (totalTime <= 0) return "totalTime must be positive."
        if (expectedMs != null && totalTime != expectedMs) {
            return "Duration mismatch: got $totalTime ms, expected $expectedMs ms."
        }

        val kfParents = listOf("location", "scale", "rotation", "opacity", "property")
        for (tag in kfParents) {
            val nodes = root.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                val parent = nodes.item(i) as? Element ?: continue
                var prev = -1.0
                val children = parent.childNodes
                for (j in 0 until children.length) {
                    val child = children.item(j) as? Element ?: continue
                    if (child.tagName != "kf") continue
                    val t = child.getAttribute("t").toDoubleOrNull()
                        ?: return "Invalid keyframe timestamp in <$tag>."
                    if (t < 0.0 || t > 1.0) return "Keyframe out of range in <$tag>: $t"
                    if (t <= prev) return "Non-increasing keyframe order in <$tag>: $prev -> $t"
                    prev = t
                }
            }
        }
        return null
    }

    // ---------- Timing Helpers ----------

    private fun resolveTotalDurationMs(request: BatchReelRequest): Int {
        val baseSec = request.durationSeconds.coerceIn(5, 180)
        if (request.autoDurationFromBeats && request.beatTimestampsMs.isNotEmpty()) {
            val lastBeat = request.beatTimestampsMs.maxOrNull() ?: 0L
            if (lastBeat >= 3_000L) {
                return (lastBeat + 1_200L).coerceIn(5_000L, 180_000L).toInt()
            }
        }
        return baseSec * 1000
    }

    private fun computeCutPoints(
        totalMs: Int,
        beats: List<Int>,
        photoCount: Int,
        minCutMs: Int,
        maxSegments: Int
    ): List<Int> {
        val targetSegments = when {
            beats.isNotEmpty() -> min(maxSegments, max(max(1, photoCount), min(beats.size + 1, maxSegments)))
            photoCount > 1 -> min(maxSegments, photoCount)
            else -> 4 // Single photo still gets dynamic 4-part beat-style motion cuts
        }
        if (targetSegments <= 1) return emptyList()

        if (beats.isNotEmpty()) {
            val desiredCuts = targetSegments - 1
            val candidates = mutableListOf<Int>()
            var last = 0
            for (b in beats) {
                if (b - last >= minCutMs && totalMs - b >= minCutMs / 2) {
                    candidates.add(b)
                    last = b
                }
            }
            if (candidates.size > desiredCuts && desiredCuts > 0) {
                val stride = candidates.size.toDouble() / desiredCuts.toDouble()
                return (0 until desiredCuts).map { i ->
                    candidates[min(candidates.lastIndex, (i * stride).toInt())]
                }.distinct().sorted()
            }
            if (candidates.isNotEmpty()) return candidates
        }

        // Even split fallback
        return (1 until targetSegments).map { i -> (totalMs * i) / targetSegments }
    }

    private fun computeLyricSlots(
        lyricCount: Int,
        totalMs: Int,
        beats: List<Int>,
        cutPoints: List<Int>,
        mode: LyricsTimingMode
    ): List<Pair<Int, Int>> {
        if (lyricCount <= 0) return emptyList()
        val padStart = min(150, totalMs / 16)
        val padEnd = min(200, totalMs / 16)
        val usableStart = padStart
        val usableEnd = max(usableStart + 400, totalMs - padEnd)

        if (mode == LyricsTimingMode.BEAT_SYNC) {
            val anchors = if (beats.size >= lyricCount) beats else cutPoints
            if (anchors.isNotEmpty()) {
                val selectedStarts = mutableListOf(usableStart)
                val neededInternal = lyricCount - 1
                if (neededInternal > 0) {
                    val stride = anchors.size.toDouble() / neededInternal.toDouble()
                    for (i in 0 until neededInternal) {
                        val b = anchors[min(anchors.lastIndex, (i * stride).toInt())]
                        if (b > selectedStarts.last() + 300 && b < usableEnd - 250) {
                            selectedStarts.add(b)
                        }
                    }
                }
                if (selectedStarts.size == lyricCount) {
                    return (0 until lyricCount).map { idx ->
                        val s = selectedStarts[idx]
                        val e = if (idx == lyricCount - 1) usableEnd else max(s + 260, selectedStarts[idx + 1] - 80)
                        s to e
                    }
                }
            }
        }

        // Even timing
        val slot = (usableEnd - usableStart) / lyricCount
        return (0 until lyricCount).map { idx ->
            val s = usableStart + idx * slot + if (idx == 0) 0 else 40
            val e = if (idx == lyricCount - 1) usableEnd else max(s + 240, usableStart + (idx + 1) * slot - 60)
            s to e
        }
    }

    // ---------- File & Photo Helpers ----------

    private fun sanitizeSlug(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9_-]+"), "").take(28).ifBlank { "Custom" }

    private fun trySaveToDownloads(fileName: String, xml: String): File? = runCatching {
        @Suppress("DEPRECATION")
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dl.exists()) dl.mkdirs()
        File(dl, fileName).apply { writeText(xml, Charsets.UTF_8) }
    }.getOrNull()

    private fun exportMediaDir(context: Context): File {
        @Suppress("DEPRECATION")
        val picDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Rea/creator-export")
        return if (runCatching { picDir.mkdirs(); picDir.exists() && picDir.canWrite() }.getOrDefault(false)) {
            picDir
        } else {
            File(context.filesDir, "creator/media").apply { mkdirs() }
        }
    }

    private fun resolvePhotoUris(
        context: Context,
        customPaths: List<String>,
        singleRepeat: Boolean
    ): List<String> {
        val validCustom = customPaths.mapNotNull { raw ->
            val cleaned = raw.removePrefix("file://")
            File(cleaned).takeIf { it.exists() && it.length() > 0L }?.let { "file://${it.absolutePath}" }
        }
        if (validCustom.isNotEmpty()) {
            return if (singleRepeat) listOf(validCustom.first()) else validCustom
        }

        // Reuse the same graceful local fallback order as AlightMotionXmlStudio
        @Suppress("DEPRECATION")
        val ext = Environment.getExternalStorageDirectory()
        val krishnaDir = File(ext, "Pictures/Rea/krishna")
        val krishnaFiles = (1..4).map { File(krishnaDir, "krishna-$it.jpg") }.filter { it.exists() && it.length() > 0L }
        if (krishnaFiles.isNotEmpty()) {
            return krishnaFiles.map { "file://${it.absolutePath}" }
        }

        val single = File(ext, "Pictures/Rea/rea-photo.jpg")
        val fallbackUri = if (single.exists()) "file://${single.absolutePath}"
        else "file:///storage/emulated/0/Pictures/Rea/rea-photo.jpg"
        return listOf(fallbackUri)
    }

    // ---------- Verified XML Primitives ----------

    private data class Seg(val id: Int, val s: Int, val e: Int)

    private fun f6(value: Double): String {
        val rounded = (value * 1_000_000.0).roundToLong() / 1_000_000.0
        return String.format(Locale.US, "%.6f", rounded)
    }

    private fun normDouble(globalMs: Int, seg: Seg): Double {
        val span = max(1, seg.e - seg.s).toDouble()
        return min(1.0, max(0.0, (globalMs - seg.s) / span))
    }

    private fun xyz(x: Double, y: Double, z: Double = 0.0): String = "${f6(x)},${f6(y)},${f6(z)}"
    private fun sc(z: Double): String = "${f6(z)},${f6(z)}"

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    /** Guarantees strictly increasing normalized `t` values in [0.0, 1.0] even on very short beat cuts. */
    private fun buildKeyframeLines(
        seg: Seg,
        points: List<Triple<Int, String, String?>>,
        indent: String
    ): String {
        val normalized = points
            .map { (g, v, ease) -> Triple(normDouble(g, seg), v, ease) }
            .sortedBy { it.first }

        val strict = mutableListOf<Triple<Double, String, String?>>()
        for ((t, v, ease) in normalized) {
            if (strict.isEmpty()) {
                strict.add(Triple(t, v, ease))
            } else {
                val prevT = strict.last().first
                if (t > prevT + 0.0001) {
                    strict.add(Triple(t, v, ease))
                } else {
                    val bumped = prevT + 0.001
                    if (bumped <= 1.0) {
                        strict.add(Triple(bumped, v, ease))
                    } else {
                        // Replace last value if we are already pinned at 1.0
                        strict[strict.lastIndex] = Triple(1.0, v, ease)
                    }
                }
            }
        }

        val sb = StringBuilder()
        for ((t, v, ease) in strict) {
            sb.append(indent).append("<kf t=\"").append(f6(t)).append("\" v=\"").append(v).append("\"")
            if (!ease.isNullOrEmpty()) sb.append(" e=\"").append(ease).append("\"")
            sb.append(" />\n")
        }
        return sb.toString()
    }

    private fun tStat(tag: String, value: String): String = "      <$tag value=\"$value\" />"

    private fun tAnim(tag: String, seg: Seg, points: List<Triple<Int, String, String?>>): String =
        "      <$tag>\n${buildKeyframeLines(seg, points, "        ")}      </$tag>"

    private fun propStat(name: String, type: String, value: String): String =
        "        <property name=\"$name\" type=\"$type\" value=\"$value\" />"

    private fun propAnim(name: String, type: String, seg: Seg, points: List<Triple<Int, String, String?>>): String =
        "        <property name=\"$name\" type=\"$type\">\n${buildKeyframeLines(seg, points, "          ")}        </property>"

    private fun effectBlock(id: String, props: List<String>, locallyApplied: Boolean = true): String =
        "      <effect id=\"$id\" locallyApplied=\"$locallyApplied\">\n${props.joinToString("\n")}\n      </effect>"

    private fun pulsePoints(
        seg: Seg,
        atStart: Boolean,
        atEnd: Boolean,
        startVal: String,
        restVal: String,
        endVal: String,
        enterMs: Int = 380,
        exitMs: Int = 320,
        enterEase: String = EASE_OUT,
        exitEase: String = EASE_IN
    ): List<Triple<Int, String, String?>> {
        val pts = mutableListOf<Triple<Int, String, String?>>()
        if (atStart) {
            pts += Triple(seg.s, startVal, null)
            pts += Triple(min(seg.e - 20, seg.s + enterMs), restVal, enterEase)
        } else {
            pts += Triple(seg.s, restVal, null)
        }
        if (atEnd) {
            val kick = max(seg.s + min(enterMs, (seg.e - seg.s) / 2) + 20, seg.e - exitMs)
            if (kick < seg.e - 10) {
                pts += Triple(kick, restVal, null)
                pts += Triple(seg.e, endVal, exitEase)
            }
        }
        return pts
    }

    // ---------- Verified com.alightcreative.* Effects ----------

    private fun filterEffects(
        filter: ColorFilter,
        includeSoftGlow: Boolean,
        includeSharpen: Boolean,
        includeGrain: Boolean,
        skipGodRays: Boolean,
        skipFilmGrain: Boolean,
        seg: Seg
    ): List<String> {
        val list = mutableListOf<String>()
        when (filter) {
            ColorFilter.DIVINE_GOLD -> {
                list += colorTempEffect(12.0, 0.50)
                list += brightContEffect(0.04, 0.14)
                list += satVibEffect(0.18, 1.22)
                if (includeSoftGlow) list += softGlowEffect("#ffffdf9a", 0.09, 1.85, 0.60)
                if (includeSharpen) list += sharpenEffect(0.40)
                list += vignetteEffect(0.80, 0.56, "#ff140900")
            }
            ColorFilter.PEACOCK_TEAL -> {
                list += colorTempEffect(-8.5, 0.42)
                list += brightContEffect(0.02, 0.18)
                list += satVibEffect(0.22, 1.28)
                if (includeSoftGlow) list += softGlowEffect("#ff99e5ff", 0.10, 1.90, 0.55)
                if (includeSharpen) list += sharpenEffect(0.45)
                list += vignetteEffect(0.79, 0.62, "#ff000e18")
            }
            ColorFilter.VRINDAVAN_SUNSET -> {
                list += colorTempEffect(18.0, 0.58)
                list += brightContEffect(0.03, 0.16)
                list += satVibEffect(0.24, 1.18)
                if (includeSoftGlow) list += softGlowEffect("#ffffb866", 0.11, 1.75, 0.65)
                if (includeSharpen) list += sharpenEffect(0.32)
                list += vignetteEffect(0.82, 0.54, "#ff1f0900")
            }
            ColorFilter.ROYAL_MOODY -> {
                list += exposureStatic(-0.12, 1.02)
                list += colorTuneEffect("0.000000,0.000000,-0.045000", "0.020000,0.000000,-0.065000")
                list += brightContEffect(0.0, 0.24)
                list += satVibEffect(0.12, 1.20)
                if (includeSoftGlow) list += softGlowEffect("#ffffcf86", 0.08, 1.95, 0.50)
                if (includeSharpen) list += sharpenEffect(0.50)
                list += vignetteEffect(0.76, 0.72, "#ff0b0600")
            }
            ColorFilter.DREAMY_GLOW -> {
                list += colorTempEffect(6.5, 0.35)
                list += brightContEffect(0.06, 0.06)
                list += satVibEffect(0.10, 1.15)
                list += softGlowEffect("#fffff0c8", 0.14, 1.70, 0.72)
                if (includeSharpen) list += sharpenEffect(0.25)
                list += vignetteEffect(0.84, 0.42, "#ff1a1106")
            }
            ColorFilter.BHAKTI_GOD_RAYS -> {
                list += colorTempEffect(14.0, 0.52)
                list += brightContEffect(0.03, 0.15)
                list += satVibEffect(0.18, 1.24)
                if (!skipGodRays) list += godRaysEffect(seg, "#ffffd27a", 1.15)
                if (includeSoftGlow) list += softGlowEffect("#ffffe0a0", 0.09, 1.85, 0.58)
                list += vignetteEffect(0.80, 0.55, "#ff1a0c00")
            }
            ColorFilter.VINTAGE_FILM_GRAIN -> {
                list += exposureStatic(-0.05, 1.00)
                list += colorTuneEffect("0.015000,0.005000,-0.035000", "0.025000,0.010000,-0.045000")
                list += brightContEffect(0.02, 0.18)
                list += satVibEffect(-0.08, 1.08)
                if (!skipFilmGrain) list += filmGrainEffect(0.09)
                list += vignetteEffect(0.77, 0.68, "#ff120b05")
            }
        }
        if (includeGrain && !skipFilmGrain && filter != ColorFilter.VINTAGE_FILM_GRAIN) {
            list += filmGrainEffect(0.07)
        }
        return list
    }

    private fun colorTempEffect(temp: Double, strength: Double) =
        effectBlock("com.alightcreative.effects.colortemperature", listOf(
            propStat("temperature", "float", f6(temp)),
            propStat("strength", "float", f6(strength))
        ))

    private fun brightContEffect(b: Double, c: Double) =
        effectBlock("com.alightcreative.effects.brightcont2", listOf(
            propStat("brightness", "float", f6(b)),
            propStat("contrast", "float", f6(c))
        ))

    private fun satVibEffect(sat: Double, vib: Double) =
        effectBlock("com.alightcreative.effects.satvib", listOf(
            propStat("saturation", "float", f6(sat)),
            propStat("vib", "float", f6(vib))
        ))

    private fun colorTuneEffect(lift: String, gain: String) =
        effectBlock("com.alightcreative.effects.colortune2", listOf(
            propStat("lift", "vec3", lift),
            propStat("gain", "vec3", gain)
        ))

    private fun exposureStatic(exposure: Double, gamma: Double) =
        effectBlock("com.alightcreative.effects.exposure", listOf(
            propStat("exposure", "float", f6(exposure)),
            propStat("gamma", "float", f6(gamma)),
            propStat("offset", "float", "0.000000")
        ))

    private fun tileEffect() = effectBlock("com.alightcreative.effects.tile", listOf(
        propStat("scale", "float", "1.000000"),
        propStat("phase", "float", "0.000000"),
        propStat("mirror", "bool", "true"),
        propStat("vertoffs", "bool", "false"),
        propStat("angle", "float", "0.000000")
    ))

    private fun motionBlurEffect(tune: Double = 2.7) = effectBlock("com.alightcreative.effects.motionblur4", listOf(
        propStat("tune", "float", f6(tune)),
        propStat("usePos", "bool", "true"),
        propStat("useScale", "bool", "true"),
        propStat("useAngle", "bool", "true")
    ))

    private fun dirBlurEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, angle: Double, peak: Double, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.dblur", listOf(
            propAnim("strength", "float", seg, pulsePoints(seg, atStart, atEnd, f6(peak), "0.000000", f6(peak), enterMs, exitMs, EASE_SNAP, EASE_IN)),
            propStat("angle", "float", f6(angle))
        ), locallyApplied = false)

    private fun sharpenEffect(strength: Double) = effectBlock("com.alightcreative.effects.sharpen", listOf(
        propStat("strength", "float", f6(strength)),
        propStat("radius", "float", "1.000000")
    ))

    private fun softGlowEffect(color: String, strength: Double, brightness: Double, alpha: Double) =
        effectBlock("com.alightcreative.effects.softglow", listOf(
            propStat("strength", "float", f6(strength)),
            propStat("brightness", "float", f6(brightness)),
            propStat("contrast", "float", "0.050000"),
            propStat("highlights", "float", "1.000000"),
            propStat("color", "color", color),
            propStat("blend", "float", "0.250000"),
            propStat("alpha", "float", f6(alpha)),
            propStat("outsideAlpha", "float", "0.350000")
        ))

    private fun vignetteEffect(scale: Double, strength: Double, color: String) =
        effectBlock("com.alightcreative.effects.vignette", listOf(
            propStat("scale", "float", f6(scale)),
            propStat("roundness", "float", "1.500000"),
            propStat("feather", "float", "0.580000"),
            propStat("strength", "float", f6(strength)),
            propStat("tint", "float", "0.150000"),
            propStat("overlaycolor", "color", color),
            propStat("punchout", "bool", "false")
        ))

    private fun oscillateEffect() = effectBlock("com.alightcreative.effects.oscillate3", listOf(
        propStat("angle", "float", "45.000000"),
        propStat("freq", "float", "0.420000"),
        propStat("mag", "float", "14.000000"),
        propStat("type", "int", "0"),
        propStat("phase", "float", "0.000000"),
        propStat("direction", "int", "0")
    ))

    private fun swingEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, a1: Double, a2: Double, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.swing2", listOf(
            propStat("freq", "float", "1.550000"),
            propAnim("a1", "float", seg, pulsePoints(seg, atStart, atEnd, f6(a1), "0.000000", f6(a1), enterMs, exitMs)),
            propAnim("a2", "float", seg, pulsePoints(seg, atStart, atEnd, f6(a2), "0.000000", f6(a2), enterMs, exitMs)),
            propStat("phase", "float", "0.000000"),
            propStat("type", "int", "0")
        ), locallyApplied = false)

    private fun godRaysEffect(seg: Seg, color: String, intensity: Double) =
        effectBlock("com.alightcreative.effects.rays", listOf(
            propAnim("centerPoint", "vec2", seg, listOf(
                Triple(seg.s, "-120.000000,0.000000", null),
                Triple(seg.e, "120.000000,0.000000", EASE_SMOOTH)
            )),
            propStat("strength", "float", "1.000000"),
            propStat("intensity", "float", f6(intensity)),
            propStat("threshold", "float", "0.620000"),
            propStat("thresholdColor", "color", "#ff000000"),
            propStat("fillColor", "color", color),
            propStat("blend", "float", "0.000000"),
            propStat("quality", "float", "150.000000")
        ), locallyApplied = false)

    private fun streaksEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, peak: Double, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.streaks", listOf(
            propAnim("strength", "float", seg, pulsePoints(seg, atStart, atEnd, f6(peak), "0.000000", f6(peak), enterMs, exitMs)),
            propStat("angle", "float", "45.000000"),
            propStat("alpha", "float", "1.000000"),
            propStat("bias", "float", "0.000000"),
            propStat("rmode", "int", "1"),
            propStat("gmode", "int", "1"),
            propStat("bmode", "int", "1"),
            propStat("amode", "int", "1")
        ))

    private fun filmGrainEffect(amount: Double) =
        effectBlock("com.alightcreative.effects.noise3", listOf(
            propStat("amount", "float", f6(amount)),
            propStat("mono", "bool", "true"),
            propStat("freeze", "bool", "false"),
            propStat("extremes", "bool", "false"),
            propStat("overshoot", "float", "2.000000")
        ))

    private fun waveWarpSubtleEffect(seg: Seg) = effectBlock("com.alightcreative.effects.wavewarp2", listOf(
        propAnim("phase", "float", seg, listOf(
            Triple(seg.s, "0.000000", null),
            Triple(seg.e, "2.500000", EASE_SMOOTH)
        )),
        propStat("a1d", "float", "0.000000"),
        propStat("m1", "float", "16.000000"),
        propStat("m2", "float", "0.850000"),
        propStat("a2d", "float", "90.000000"),
        propStat("damping", "float", "0.000000"),
        propStat("dampingSpace", "float", "0.000000"),
        propStat("dampingOrigin", "float", "0.500000"),
        propStat("screenSpace", "bool", "false")
    ))

    private fun starsEffect(seg: Seg) = effectBlock("com.alightcreative.effects.simplestars2", listOf(
        propAnim("starParallax", "vec3", seg, listOf(
            Triple(seg.s, "0.000000,0.000000,0.000000", null),
            Triple(seg.e, "0.000000,-120.000000,0.000000", EASE_SMOOTH)
        )),
        propStat("scale", "float", "1.000000"),
        propStat("starSize", "float", "0.080000"),
        propStat("starFeather", "float", "1.000000"),
        propStat("color", "color", "#ffffebb3"),
        propStat("alpha", "float", "0.750000"),
        propStat("starCount", "float", "24.000000"),
        propStat("brightness", "float", "1.200000"),
        propStat("blendMode", "int", "2")
    ))

    private fun flip3Effect(seg: Seg, atStart: Boolean, atEnd: Boolean, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.flip3", listOf(
            propAnim("angle", "float", seg, pulsePoints(seg, atStart, atEnd, "88.000000", "0.000000", "-88.000000", enterMs, exitMs, EASE_SNAP, EASE_IN)),
            propStat("axis", "float", "384.000000"),
            propStat("crop", "float", "1.000000"),
            propStat("zdist", "float", "0.400000"),
            propStat("solid", "bool", "false"),
            propStat("enableLight", "bool", "true"),
            propStat("lightIntensity", "float", "1.000000"),
            propStat("lightColor", "color", "#ffffffff"),
            propStat("shine", "float", "0.800000"),
            propStat("spec", "float", "30.000000"),
            propStat("ambient", "float", "0.100000"),
            propStat("lightDir", "vec2", "75.000000,-75.000000"),
            propStat("lightDepth", "float", "-100.000000")
        ))

    private fun swirlEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.swirl4", listOf(
            propStat("radius", "float", "0.350000"),
            propAnim("strength", "float", seg, pulsePoints(seg, atStart, atEnd, "-0.550000", "0.000000", "0.550000", enterMs, exitMs, EASE_DECEL, EASE_IN))
        ))

    private fun pinchBulgeEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, peak: Double, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.pinchbulge2", listOf(
            propStat("radius", "float", "2.200000"),
            propAnim("strength", "float", seg, pulsePoints(seg, atStart, atEnd, f6(peak), "0.000000", f6(peak), enterMs, exitMs, EASE_POP, EASE_IN))
        ), locallyApplied = false)

    private fun circularRippleEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.circularripple2", listOf(
            propStat("frequency", "float", "10.000000"),
            propAnim("strength", "float", seg, pulsePoints(seg, atStart, atEnd, "0.030000", "0.000000", "0.030000", enterMs, exitMs)),
            propAnim("phase", "float", seg, pulsePoints(seg, atStart, atEnd, "2.000000", "0.000000", "2.000000", enterMs, exitMs)),
            propStat("radius", "float", "0.300000"),
            propStat("feather", "float", "0.120000")
        ), locallyApplied = false)

    private fun squeezeEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.squeeze", listOf(
            propAnim("strength", "float", seg, pulsePoints(seg, atStart, atEnd, "-0.450000", "0.000000", "-0.450000", enterMs, exitMs, EASE_SNAP, EASE_IN))
        ), locallyApplied = false)

    private fun turbulentDisplaceEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.turbulentdisplace3", listOf(
            propStat("direction", "int", "2"),
            propStat("evolution", "float", "4.670000"),
            propAnim("intensity", "float", seg, pulsePoints(seg, atStart, atEnd, "0.220000", "0.000000", "0.220000", enterMs, exitMs, EASE_OUT, EASE_IN)),
            propStat("octaves", "float", "1.000000"),
            propStat("parr", "vec2", "21.000000,0.000000"),
            propStat("position", "vec2", "11.000000,0.000000"),
            propStat("scale", "float", "0.050000"),
            propStat("stretch", "vec2", "0.010000,0.490000"),
            propStat("seed", "float", "0.000000"),
            propStat("singleAxis", "bool", "true"),
            propStat("screenSpace", "bool", "false"),
            propStat("offs", "float", "0.000000")
        ), locallyApplied = false)

    private fun fractalWarpEffect(seg: Seg) =
        effectBlock("com.alightcreative.effects.fractalwarp4", listOf(
            propStat("mag", "float", "0.015000"),
            propAnim("scale", "float", seg, listOf(
                Triple(seg.s, "1.800000", null),
                Triple(seg.e, "1.000000", EASE_SMOOTH)
            )),
            propStat("screenSpace", "bool", "true")
        ), locallyApplied = false)

    private fun pixelateEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.pixelate2", listOf(
            propAnim("size", "float", seg, pulsePoints(seg, atStart, atEnd, "24.000000", "1.000000", "24.000000", enterMs, exitMs, EASE_POP, EASE_IN)),
            propAnim("stretch", "vec2", seg, pulsePoints(seg, atStart, atEnd, "1.000000,1.000000", "0.010000,0.010000", "1.000000,1.000000", enterMs, exitMs)),
            propStat("angle", "float", "0.000000"),
            propStat("screenSpace", "bool", "true"),
            propStat("threshold", "float", "0.000000"),
            propStat("saturation", "float", "0.060000")
        ), locallyApplied = false)

    private fun shakeKickEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, peak: Double, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.shake2", listOf(
            propAnim("mag", "float", seg, pulsePoints(seg, atStart, atEnd, f6(peak), "0.000000", f6(peak * 0.92), enterMs, exitMs, EASE_OUT, EASE_IN)),
            propAnim("freq", "float", seg, pulsePoints(seg, atStart, atEnd, "5.000000", "0.000000", "4.800000", enterMs, exitMs, EASE_OUT, EASE_IN)),
            propStat("evolution", "float", "0.000000"),
            propStat("seed", "float", "0.060000"),
            propStat("angle", "float", "0.000000"),
            propStat("slack", "float", "1.000000"),
            propStat("zshake", "float", "0.000000"),
            propStat("speed", "float", "4.000000")
        ))

    private fun rgbSplitEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, strength: Double, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.rgbsep", listOf(
            propAnim("strength", "float", seg, pulsePoints(seg, atStart, atEnd, f6(strength), "0.000000", f6(strength), enterMs, exitMs, EASE_OUT, EASE_IN)),
            propStat("angle", "float", "0.000000"),
            propStat("centerChannel", "int", "1"),
            propStat("mode", "int", "2")
        ))

    private fun exposureFlashEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, peak: Double, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.exposure", listOf(
            propAnim("exposure", "float", seg, pulsePoints(seg, atStart, atEnd, f6(peak * 0.85), "0.000000", f6(peak), enterMs, exitMs, EASE_OUT, EASE_IN)),
            propStat("gamma", "float", "1.000000"),
            propStat("offset", "float", "0.000000")
        ))

    private fun blurPulseEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, peak: Double, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.gaussianblur", listOf(
            propAnim("strength", "float", seg, pulsePoints(seg, atStart, atEnd, f6(peak), "0.000000", f6(peak), enterMs, exitMs, EASE_OUT, EASE_IN))
        ))

    private fun zoomBlurEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, peak: Double, enterMs: Int, exitMs: Int) =
        effectBlock("com.alightcreative.effects.zoomblur3", listOf(
            propStat("centerPoint", "vec2", "0.000000,0.000000"),
            propAnim("strength", "float", seg, pulsePoints(seg, atStart, atEnd, f6(peak), "0.000000", f6(peak), enterMs, exitMs, EASE_OUT, EASE_IN)),
            propStat("adaptive", "bool", "true")
        ))

    private fun wipeRevealEffect(seg: Seg, angle: Double, enterMs: Int) = effectBlock("com.alightcreative.effects.wipe2", listOf(
        propAnim("start", "float", seg, listOf(
            Triple(seg.s, "1.050000", null),
            Triple(min(seg.e - 20, seg.s + enterMs), "-0.050000", EASE_SNAP)
        )),
        propStat("end", "float", "1.100000"),
        propStat("angle", "float", f6(angle)),
        propStat("feather", "float", "24.000000")
    ))

    private fun textLayer(
        id: Int,
        label: String,
        s: Int,
        e: Int,
        x: Double,
        y: Double,
        slideFromY: Double,
        size: Double,
        scale: Double,
        wrapWidth: Int,
        color: String,
        text: String,
        letterSpacing: Double,
        fadeIn: Double,
        fadeOut: Double,
        glowColor: String,
        glowAlpha: Double
    ): String {
        val seg = Seg(id, s, e)
        val loc = tAnim("location", seg, listOf(
            Triple(s, xyz(x, slideFromY), null),
            Triple(min(e - 60, s + 480), xyz(x, y), EASE_SNAP)
        ))
        return """    <text id="$id" label="${esc(label)}" startTime="$s" endTime="$e" fillType="color" mediaFillMode="fill" size="${f6(size)}" font="googlefonts?name=Roboto&amp;weight=700" wrapWidth="$wrapWidth" align="center">
      <transform>
$loc
        <scale value="${sc(scale)}" />
      </transform>
      <fillColor value="$color" />
      <shadow direction="outside">
        <size value="18.000000" />
      </shadow>
${effectBlock("com.alightcreative.effects.textspacing", listOf(
    propStat("letterspacing", "float", f6(letterSpacing)),
    propStat("linespacing", "float", "1.150000")
))}
${effectBlock("com.alightcreative.effects.fade", listOf(
    propStat("inTime", "float", f6(fadeIn)),
    propStat("outTime", "float", f6(fadeOut))
))}
${effectBlock("com.alightcreative.glow", listOf(
    propStat("radius", "float", "28.000000"),
    propStat("alpha", "float", f6(glowAlpha)),
    propStat("hardness", "float", "0.500000"),
    propStat("color", "color", glowColor),
    propStat("blendMode", "int", "2")
))}
      <content>${esc(text)}</content>
    </text>"""
    }
}
