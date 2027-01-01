package ai.antigem.data.alightmotion

import android.content.Context
import android.content.Intent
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
 * Generates ready-to-import 9:16 (1080×1920, 30 fps) Alight Motion 5.0.x XML projects
 * combining transitions, visual effects, and color grading filters — all using verified
 * Alight Motion effect IDs — and shares them directly into Alight Motion via FileProvider.
 */
object AlightMotionXmlStudio {
    const val ALIGHT_MOTION_PACKAGE = "com.alightcreative.motion"
    const val CANVAS_WIDTH = 1080
    const val CANVAS_HEIGHT = 1920
    const val FPS = 30
    private const val AM_VERSION = "1028414"
    private const val AM_LABEL = "com.alightcreative.motion/5.0.273.1028414"
    private const val PREFS_NAME = "alight_motion_studio"

    private const val KEY_PRESET = "preset"
    private const val KEY_FILTER = "filter"
    private const val KEY_DURATION = "duration_sec"
    private const val KEY_EXTRAS = "extra_effects"
    private const val KEY_TOP_TEXT = "top_text"
    private const val KEY_SUB_TEXT = "sub_text"
    private const val KEY_CAPTIONS = "captions"
    private const val KEY_INCLUDE_TEXT = "include_text"
    private const val KEY_SINGLE_PHOTO = "single_photo"
    private const val KEY_LAST_FILE = "last_file"
    private const val KEY_CUSTOM_PHOTOS = "custom_photos"

    private const val EASE_SMOOTH = "cubicBezier 0.42 0.0 0.58 1.0"
    private const val EASE_OUT = "cubicBezier 0.0 0.0 0.2 1.0"
    private const val EASE_IN = "cubicBezier 0.7 0.0 1.0 0.4"
    private const val EASE_SNAP = "cubicBezier 0.16 1.0 0.3 1.0"

    enum class TransitionPreset(val id: String, val label: String, val shortSlug: String) {
        ZOOM_PUNCH_BLUR("zoom_punch_blur", "Zoom Punch + Blur + Flash", "ZoomPunchBlur"),
        WHIP_SHAKE_SLIDE("whip_shake_slide", "Whip Pan + Tilt + Shake", "WhipShake"),
        GOLDEN_WIPE_ZOOM("golden_wipe_zoom", "Diagonal Wipe + Zoom Blur", "WipeZoom"),
        SPIN_RGB_GLITCH("spin_rgb_glitch", "Spin Zoom + RGB Glitch", "SpinRgb"),
        WAVE_RIPPLE_FLASH("wave_ripple_flash", "Wave Warp + Exposure Pulse", "WaveFlash"),
        DREAMY_FLOAT_FADE("dreamy_float_fade", "Floating Glow + Soft Blur", "DreamyGlow");

        companion object {
            fun fromId(id: String?): TransitionPreset = entries.firstOrNull { it.id == id } ?: ZOOM_PUNCH_BLUR
        }
    }

    enum class ColorFilter(val id: String, val label: String, val shortSlug: String) {
        DIVINE_GOLD("divine_gold", "Divine Gold", "DivineGold"),
        PEACOCK_TEAL("peacock_teal", "Peacock Teal", "PeacockTeal"),
        VRINDAVAN_SUNSET("vrindavan_sunset", "Vrindavan Sunset", "Sunset"),
        ROYAL_MOODY("royal_moody", "Royal Moody Cinema", "RoyalMoody"),
        DREAMY_GLOW("dreamy_glow", "Dreamy Pastel Glow", "DreamyPastel");

        companion object {
            fun fromId(id: String?): ColorFilter = entries.firstOrNull { it.id == id } ?: DIVINE_GOLD
        }
    }

    enum class ExtraEffect(val id: String, val label: String, val defaultEnabled: Boolean) {
        TILE_MIRROR("tile", "Tile Mirror (no black edges)", true),
        MOTION_BLUR("motionblur4", "Smooth Motion Blur", true),
        SHARPEN("sharpen", "Sharpen HD", true),
        SHAKE_KICK("shake2", "Beat Shake Kick", true),
        RGB_SPLIT("rgbsep", "RGB Chromatic Split", false),
        SOFT_GLOW("softglow", "Soft Glow Aura", true),
        WAVE_WARP("wavewarp2", "Wave Warp Shimmer", false),
        CAMERA_FLOAT("oscillate3", "Floating Camera Drift", true),
        SPARKLE_STARS("simplestars2", "Golden Sparkle Stars", false);

        companion object {
            val defaultIds: Set<String> get() = entries.filter { it.defaultEnabled }.map { it.id }.toSet()
        }
    }

    data class Config(
        val preset: TransitionPreset = TransitionPreset.ZOOM_PUNCH_BLUR,
        val filter: ColorFilter = ColorFilter.DIVINE_GOLD,
        val durationSeconds: Int = 15,
        val extraEffects: Set<String> = ExtraEffect.defaultIds,
        val singlePhotoMode: Boolean = false,
        val includeTextOverlays: Boolean = true,
        val topText: String = "॥ जय श्री कृष्ण ॥",
        val subText: String = "JAI SHRI KRISHNA",
        val captions: List<String> = defaultCaptions,
        val customPhotos: List<String> = emptyList(),
        val lastFilePath: String = ""
    )

    data class GeneratedResult(
        val file: File,
        val backupFile: File,
        val contentUri: Uri,
        val preset: TransitionPreset,
        val filter: ColorFilter,
        val effectCount: Int,
        val photoCount: Int,
        val bytes: Int
    )

    enum class ShareOutcome {
        OPENED_IN_AM,
        SENT_TO_AM,
        OPENED_CHOOSER,
        FAILED
    }

    val durationOptions = listOf(10, 15, 20, 30)
    val defaultCaptions = listOf("मुरली मनोहर", "राधे राधे", "प्रेम और शांति", "हरे कृष्ण हरे राम")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadConfig(context: Context): Config {
        val p = prefs(context)
        val rawCaptions = p.getString(KEY_CAPTIONS, null)
            ?.split("\n")
            ?.map { it.trim() }
            ?.takeIf { it.size == 4 }
            ?: defaultCaptions
        val rawExtras = p.getStringSet(KEY_EXTRAS, null)?.toSet() ?: ExtraEffect.defaultIds
        val rawPhotos = p.getString(KEY_CUSTOM_PHOTOS, null)
            ?.split("\n")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()
        val duration = p.getInt(KEY_DURATION, 15).let { if (it in durationOptions) it else 15 }
        return Config(
            preset = TransitionPreset.fromId(p.getString(KEY_PRESET, null)),
            filter = ColorFilter.fromId(p.getString(KEY_FILTER, null)),
            durationSeconds = duration,
            extraEffects = rawExtras,
            singlePhotoMode = p.getBoolean(KEY_SINGLE_PHOTO, false),
            includeTextOverlays = p.getBoolean(KEY_INCLUDE_TEXT, true),
            topText = p.getString(KEY_TOP_TEXT, "॥ जय श्री कृष्ण ॥") ?: "॥ जय श्री कृष्ण ॥",
            subText = p.getString(KEY_SUB_TEXT, "JAI SHRI KRISHNA") ?: "JAI SHRI KRISHNA",
            captions = rawCaptions,
            customPhotos = rawPhotos,
            lastFilePath = p.getString(KEY_LAST_FILE, "") ?: ""
        )
    }

    fun saveConfig(context: Context, config: Config) {
        val normalizedCaptions = (0 until 4).map { idx ->
            config.captions.getOrNull(idx)?.trim().orEmpty()
        }
        prefs(context).edit()
            .putString(KEY_PRESET, config.preset.id)
            .putString(KEY_FILTER, config.filter.id)
            .putInt(KEY_DURATION, if (config.durationSeconds in durationOptions) config.durationSeconds else 15)
            .putStringSet(KEY_EXTRAS, config.extraEffects)
            .putBoolean(KEY_SINGLE_PHOTO, config.singlePhotoMode)
            .putBoolean(KEY_INCLUDE_TEXT, config.includeTextOverlays)
            .putString(KEY_TOP_TEXT, config.topText)
            .putString(KEY_SUB_TEXT, config.subText)
            .putString(KEY_CAPTIONS, normalizedCaptions.joinToString("\n"))
            .putString(KEY_CUSTOM_PHOTOS, config.customPhotos.joinToString("\n"))
            .putString(KEY_LAST_FILE, config.lastFilePath)
            .apply()
    }

    fun isAlightMotionInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(ALIGHT_MOTION_PACKAGE, 0)
        true
    }.getOrDefault(false)

    /** Copies user-picked gallery URIs into a clean no-space folder so AM resolves them reliably. */
    fun importPickedPhotos(context: Context, uris: List<Uri>): List<String> {
        if (uris.isEmpty()) return emptyList()
        val dir = exportMediaDir(context)
        val saved = mutableListOf<String>()
        uris.take(4).forEachIndexed { index, uri ->
            val target = File(dir, "scene-${index + 1}.jpg")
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

    fun clearCustomPhotos(context: Context) {
        val current = loadConfig(context)
        saveConfig(context, current.copy(customPhotos = emptyList()))
    }

    /** Generates the 9:16 XML file, validates it, saves to Downloads + internal backup, and returns FileProvider URI. */
    fun generate(context: Context, config: Config): Result<GeneratedResult> = runCatching {
        val resolved = resolvePhotoUris(context, config.customPhotos)
        val photos = if (config.singlePhotoMode) List(4) { resolved.first() } else resolved
        val (xml, effectCount) = buildXml(config, photos)
        val error = validateXml(xml, config.durationSeconds * 1000)
        if (error != null) error(error)

        val modeSlug = if (config.singlePhotoMode) "-Single" else ""
        val fileName = "ReetAI-AM${modeSlug}-${config.preset.shortSlug}-${config.filter.shortSlug}-${config.durationSeconds}s-9x16.xml"
        val backupDir = File(context.filesDir, "alightmotion").apply { mkdirs() }
        val backupFile = File(backupDir, fileName)
        backupFile.writeText(xml, Charsets.UTF_8)

        val downloadsFile = trySaveToDownloads(fileName, xml)
        val shareFile = downloadsFile ?: backupFile
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", shareFile)

        saveConfig(context, config.copy(lastFilePath = shareFile.absolutePath))

        GeneratedResult(
            file = shareFile,
            backupFile = backupFile,
            contentUri = uri,
            preset = config.preset,
            filter = config.filter,
            effectCount = effectCount,
            photoCount = photos.size,
            bytes = xml.toByteArray(Charsets.UTF_8).size
        )
    }

    /** Directly opens/sends the generated XML into Alight Motion, falling back to system Share Sheet. */
    fun shareToAlightMotion(context: Context, uri: Uri, title: String = "ReetAI Alight Motion XML"): ShareOutcome {
        val hasAm = isAlightMotionInstalled(context)
        if (hasAm) {
            for (mime in listOf("application/xml", "text/xml")) {
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    setPackage(ALIGHT_MOTION_PACKAGE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { context.startActivity(viewIntent); true }.getOrDefault(false)) {
                    return ShareOutcome.OPENED_IN_AM
                }
            }
            for (mime in listOf("application/xml", "text/xml")) {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TITLE, title)
                    setPackage(ALIGHT_MOTION_PACKAGE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { context.startActivity(sendIntent); true }.getOrDefault(false)) {
                    return ShareOutcome.SENT_TO_AM
                }
            }
        }
        return if (shareWithChooser(context, uri, title)) ShareOutcome.OPENED_CHOOSER else ShareOutcome.FAILED
    }

    /** Opens Android's share sheet with the XML file URI. */
    fun shareWithChooser(context: Context, uri: Uri, title: String = "Share Alight Motion XML"): Boolean {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, title).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(chooser); true }.getOrDefault(false)
    }

    private fun trySaveToDownloads(fileName: String, xml: String): File? = runCatching {
        @Suppress("DEPRECATION")
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dl.exists()) dl.mkdirs()
        File(dl, fileName).apply { writeText(xml, Charsets.UTF_8) }
    }.getOrNull()

    private fun exportMediaDir(context: Context): File {
        @Suppress("DEPRECATION")
        val picDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Rea/am-export")
        return if (runCatching { picDir.mkdirs(); picDir.exists() && picDir.canWrite() }.getOrDefault(false)) {
            picDir
        } else {
            File(context.filesDir, "alightmotion/media").apply { mkdirs() }
        }
    }

    private fun resolvePhotoUris(context: Context, customPaths: List<String>): List<String> {
        val existingCustom = customPaths.mapNotNull { path ->
            File(path).takeIf { it.exists() && it.length() > 0L }?.let { "file://${it.absolutePath}" }
        }
        if (existingCustom.isNotEmpty()) {
            return List(4) { i -> existingCustom[i % existingCustom.size] }
        }

        // Known Krishna media directory on user's phone
        @Suppress("DEPRECATION")
        val ext = Environment.getExternalStorageDirectory()
        val krishnaDir = File(ext, "Pictures/Rea/krishna")
        val krishnaFiles = (1..4).map { File(krishnaDir, "krishna-$it.jpg") }.filter { it.exists() && it.length() > 0L }
        if (krishnaFiles.isNotEmpty()) {
            return List(4) { i -> "file://${krishnaFiles[i % krishnaFiles.size].absolutePath}" }
        }

        val fallbackSource = File(ext, "Download/Insta Post/radhekeshyamsundar")
        if (fallbackSource.isDirectory) {
            val found = fallbackSource.listFiles { f ->
                f.isFile && (f.name.endsWith(".jpg", true) || f.name.endsWith(".jpeg", true) || f.name.endsWith(".png", true))
            }?.sortedBy { it.name }?.take(4).orEmpty()
            if (found.isNotEmpty()) {
                val outDir = exportMediaDir(context)
                val copied = found.mapIndexedNotNull { idx, src ->
                    val dst = File(outDir, "auto-${idx + 1}.jpg")
                    runCatching { src.copyTo(dst, overwrite = true); "file://${dst.absolutePath}" }.getOrNull()
                }
                if (copied.isNotEmpty()) {
                    return List(4) { i -> copied[i % copied.size] }
                }
            }
        }

        val single = File(ext, "Pictures/Rea/rea-photo.jpg")
        val fallbackUri = if (single.exists()) "file://${single.absolutePath}"
        else "file:///storage/emulated/0/Pictures/Rea/rea-photo.jpg"
        return List(4) { fallbackUri }
    }

    // ---------- XML Builder ----------

    private data class Seg(val id: Int, val s: Int, val e: Int)

    private fun f6(value: Double): String {
        val rounded = (value * 1_000_000.0).roundToLong() / 1_000_000.0
        return String.format(Locale.US, "%.6f", rounded)
    }

    private fun norm(globalMs: Int, seg: Seg): String {
        val span = max(1, seg.e - seg.s).toDouble()
        return f6(min(1.0, max(0.0, (globalMs - seg.s) / span)))
    }

    private fun xyz(x: Double, y: Double, z: Double = 0.0): String = "${f6(x)},${f6(y)},${f6(z)}"
    private fun sc(z: Double): String = "${f6(z)},${f6(z)}"

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun tStat(tag: String, value: String): String =
        "      <$tag value=\"$value\" />"

    private fun tAnim(tag: String, seg: Seg, points: List<Triple<Int, String, String?>>): String {
        val sb = StringBuilder()
        sb.append("      <").append(tag).append(">\n")
        for ((g, v, ease) in points) {
            sb.append("        <kf t=\"").append(norm(g, seg)).append("\" v=\"").append(v).append("\"")
            if (!ease.isNullOrEmpty()) sb.append(" e=\"").append(ease).append("\"")
            sb.append(" />\n")
        }
        sb.append("      </").append(tag).append(">")
        return sb.toString()
    }

    private fun propStat(name: String, type: String, value: String): String =
        "        <property name=\"$name\" type=\"$type\" value=\"$value\" />"

    private fun propAnim(name: String, type: String, seg: Seg, points: List<Triple<Int, String, String?>>): String {
        val sb = StringBuilder()
        sb.append("        <property name=\"").append(name).append("\" type=\"").append(type).append("\">\n")
        for ((g, v, ease) in points) {
            sb.append("          <kf t=\"").append(norm(g, seg)).append("\" v=\"").append(v).append("\"")
            if (!ease.isNullOrEmpty()) sb.append(" e=\"").append(ease).append("\"")
            sb.append(" />\n")
        }
        sb.append("        </property>")
        return sb.toString()
    }

    private fun effectBlock(id: String, props: List<String>, locallyApplied: Boolean = true): String =
        "      <effect id=\"$id\" locallyApplied=\"$locallyApplied\">\n${props.joinToString("\n")}\n      </effect>"

    private fun filterEffects(filter: ColorFilter, includeSoftGlow: Boolean, includeSharpen: Boolean): List<String> {
        val list = mutableListOf<String>()
        when (filter) {
            ColorFilter.DIVINE_GOLD -> {
                list += effectBlock("com.alightcreative.effects.colortemperature", listOf(
                    propStat("temperature", "float", "12.000000"),
                    propStat("strength", "float", "0.500000")
                ))
                list += effectBlock("com.alightcreative.effects.brightcont2", listOf(
                    propStat("brightness", "float", "0.040000"),
                    propStat("contrast", "float", "0.140000")
                ))
                list += effectBlock("com.alightcreative.effects.satvib", listOf(
                    propStat("saturation", "float", "0.180000"),
                    propStat("vib", "float", "1.220000")
                ))
                if (includeSoftGlow) list += softGlowEffect("#ffffdf9a", 0.09, 1.85, 0.60)
                if (includeSharpen) list += sharpenEffect(0.40)
                list += vignetteEffect(0.80, 0.56, "#ff140900")
            }
            ColorFilter.PEACOCK_TEAL -> {
                list += effectBlock("com.alightcreative.effects.colortemperature", listOf(
                    propStat("temperature", "float", "-8.500000"),
                    propStat("strength", "float", "0.420000")
                ))
                list += effectBlock("com.alightcreative.effects.brightcont2", listOf(
                    propStat("brightness", "float", "0.020000"),
                    propStat("contrast", "float", "0.180000")
                ))
                list += effectBlock("com.alightcreative.effects.satvib", listOf(
                    propStat("saturation", "float", "0.220000"),
                    propStat("vib", "float", "1.280000")
                ))
                if (includeSoftGlow) list += softGlowEffect("#ff99e5ff", 0.10, 1.90, 0.55)
                if (includeSharpen) list += sharpenEffect(0.45)
                list += vignetteEffect(0.79, 0.62, "#ff000e18")
            }
            ColorFilter.VRINDAVAN_SUNSET -> {
                list += effectBlock("com.alightcreative.effects.colortemperature", listOf(
                    propStat("temperature", "float", "18.000000"),
                    propStat("strength", "float", "0.580000")
                ))
                list += effectBlock("com.alightcreative.effects.brightcont2", listOf(
                    propStat("brightness", "float", "0.030000"),
                    propStat("contrast", "float", "0.160000")
                ))
                list += effectBlock("com.alightcreative.effects.satvib", listOf(
                    propStat("saturation", "float", "0.240000"),
                    propStat("vib", "float", "1.180000")
                ))
                if (includeSoftGlow) list += softGlowEffect("#ffffb866", 0.11, 1.75, 0.65)
                if (includeSharpen) list += sharpenEffect(0.32)
                list += vignetteEffect(0.82, 0.54, "#ff1f0900")
            }
            ColorFilter.ROYAL_MOODY -> {
                list += effectBlock("com.alightcreative.effects.exposure", listOf(
                    propStat("exposure", "float", "-0.120000"),
                    propStat("gamma", "float", "1.020000"),
                    propStat("offset", "float", "0.000000")
                ))
                list += effectBlock("com.alightcreative.effects.colortune2", listOf(
                    propStat("lift", "vec3", "0.000000,0.000000,-0.045000"),
                    propStat("gain", "vec3", "0.020000,0.000000,-0.065000")
                ))
                list += effectBlock("com.alightcreative.effects.brightcont2", listOf(
                    propStat("brightness", "float", "0.000000"),
                    propStat("contrast", "float", "0.240000")
                ))
                list += effectBlock("com.alightcreative.effects.satvib", listOf(
                    propStat("saturation", "float", "0.120000"),
                    propStat("vib", "float", "1.200000")
                ))
                if (includeSoftGlow) list += softGlowEffect("#ffffcf86", 0.08, 1.95, 0.50)
                if (includeSharpen) list += sharpenEffect(0.50)
                list += vignetteEffect(0.76, 0.72, "#ff0b0600")
            }
            ColorFilter.DREAMY_GLOW -> {
                list += effectBlock("com.alightcreative.effects.colortemperature", listOf(
                    propStat("temperature", "float", "6.500000"),
                    propStat("strength", "float", "0.350000")
                ))
                list += effectBlock("com.alightcreative.effects.brightcont2", listOf(
                    propStat("brightness", "float", "0.060000"),
                    propStat("contrast", "float", "0.060000")
                ))
                list += effectBlock("com.alightcreative.effects.satvib", listOf(
                    propStat("saturation", "float", "0.100000"),
                    propStat("vib", "float", "1.150000")
                ))
                list += softGlowEffect("#fffff0c8", 0.14, 1.70, 0.72)
                if (includeSharpen) list += sharpenEffect(0.25)
                list += vignetteEffect(0.84, 0.42, "#ff1a1106")
            }
        }
        return list
    }

    private fun tileEffect() = effectBlock("com.alightcreative.effects.tile", listOf(
        propStat("scale", "float", "1.000000"),
        propStat("phase", "float", "0.000000"),
        propStat("mirror", "bool", "true"),
        propStat("vertoffs", "bool", "false"),
        propStat("angle", "float", "0.000000")
    ))

    private fun motionBlurEffect(tune: Double = 2.6) = effectBlock("com.alightcreative.effects.motionblur4", listOf(
        propStat("tune", "float", f6(tune)),
        propStat("usePos", "bool", "true"),
        propStat("useScale", "bool", "true"),
        propStat("useAngle", "bool", "true")
    ))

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

    private fun waveWarpSubtleEffect(seg: Seg) = effectBlock("com.alightcreative.effects.wavewarp2", listOf(
        propAnim("phase", "float", seg, listOf(
            Triple(seg.s, "0.000000", null),
            Triple(seg.e, "2.500000", EASE_SMOOTH)
        )),
        propStat("a1d", "float", "0.000000"),
        propStat("m1", "float", "16.000000"),
        propStat("m2", "float", "0.900000"),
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

    private fun shakeKickEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, peak: Double = 72.0): String {
        val pts = mutableListOf<Triple<Int, String, String?>>()
        val freqPts = mutableListOf<Triple<Int, String, String?>>()
        if (atStart) {
            pts += Triple(seg.s, f6(peak), null)
            pts += Triple(min(seg.e - 10, seg.s + 380), "0.000000", EASE_OUT)
            freqPts += Triple(seg.s, "5.000000", null)
            freqPts += Triple(min(seg.e - 10, seg.s + 380), "0.000000", EASE_OUT)
        } else {
            pts += Triple(seg.s, "0.000000", null)
            freqPts += Triple(seg.s, "0.000000", null)
        }
        if (atEnd) {
            val startKick = max(seg.s + 420, seg.e - 300)
            if (startKick < seg.e) {
                pts += Triple(startKick, "0.000000", null)
                pts += Triple(seg.e, f6(peak * 0.9), EASE_IN)
                freqPts += Triple(startKick, "0.000000", null)
                freqPts += Triple(seg.e, "4.800000", EASE_IN)
            }
        }
        return effectBlock("com.alightcreative.effects.shake2", listOf(
            propAnim("mag", "float", seg, pts),
            propAnim("freq", "float", seg, freqPts),
            propStat("evolution", "float", "0.000000"),
            propStat("seed", "float", "0.060000"),
            propStat("angle", "float", "0.000000"),
            propStat("slack", "float", "1.000000"),
            propStat("zshake", "float", "0.000000"),
            propStat("speed", "float", "4.000000")
        ))
    }

    private fun rgbSplitEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, strength: Double = 0.22): String {
        val pts = mutableListOf<Triple<Int, String, String?>>()
        if (atStart) {
            pts += Triple(seg.s, f6(strength), null)
            pts += Triple(min(seg.e - 10, seg.s + 360), "0.000000", EASE_OUT)
        } else {
            pts += Triple(seg.s, "0.000000", null)
        }
        if (atEnd) {
            val kick = max(seg.s + 400, seg.e - 300)
            if (kick < seg.e) {
                pts += Triple(kick, "0.000000", null)
                pts += Triple(seg.e, f6(strength), EASE_IN)
            }
        }
        return effectBlock("com.alightcreative.effects.rgbsep", listOf(
            propAnim("strength", "float", seg, pts),
            propStat("angle", "float", "0.000000"),
            propStat("centerChannel", "int", "1"),
            propStat("mode", "int", "2")
        ))
    }

    private fun exposureFlashEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, peak: Double = 0.72): String {
        val pts = mutableListOf<Triple<Int, String, String?>>()
        if (atStart) {
            pts += Triple(seg.s, f6(peak * 0.85), null)
            pts += Triple(min(seg.e - 10, seg.s + 360), "0.000000", EASE_OUT)
        } else {
            pts += Triple(seg.s, "0.000000", null)
        }
        if (atEnd) {
            val kick = max(seg.s + 400, seg.e - 320)
            if (kick < seg.e) {
                pts += Triple(kick, "0.000000", null)
                pts += Triple(seg.e, f6(peak), EASE_IN)
            }
        }
        return effectBlock("com.alightcreative.effects.exposure", listOf(
            propAnim("exposure", "float", seg, pts),
            propStat("gamma", "float", "1.000000"),
            propStat("offset", "float", "0.000000")
        ))
    }

    private fun blurPulseEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, peak: Double = 0.30): String {
        val pts = mutableListOf<Triple<Int, String, String?>>()
        if (atStart) {
            pts += Triple(seg.s, f6(peak), null)
            pts += Triple(min(seg.e - 10, seg.s + 360), "0.000000", EASE_OUT)
        } else {
            pts += Triple(seg.s, "0.000000", null)
        }
        if (atEnd) {
            val kick = max(seg.s + 400, seg.e - 300)
            if (kick < seg.e) {
                pts += Triple(kick, "0.000000", null)
                pts += Triple(seg.e, f6(peak), EASE_IN)
            }
        }
        return effectBlock("com.alightcreative.effects.gaussianblur", listOf(
            propAnim("strength", "float", seg, pts)
        ))
    }

    private fun zoomBlurEffect(seg: Seg, atStart: Boolean, atEnd: Boolean, peak: Double = 0.55): String {
        val pts = mutableListOf<Triple<Int, String, String?>>()
        if (atStart) {
            pts += Triple(seg.s, f6(peak), null)
            pts += Triple(min(seg.e - 10, seg.s + 420), "0.000000", EASE_OUT)
        } else {
            pts += Triple(seg.s, "0.000000", null)
        }
        if (atEnd) {
            val kick = max(seg.s + 460, seg.e - 320)
            if (kick < seg.e) {
                pts += Triple(kick, "0.000000", null)
                pts += Triple(seg.e, f6(peak), EASE_IN)
            }
        }
        return effectBlock("com.alightcreative.effects.zoomblur3", listOf(
            propStat("centerPoint", "vec2", "0.000000,0.000000"),
            propAnim("strength", "float", seg, pts),
            propStat("adaptive", "bool", "true")
        ))
    }

    private fun wipeRevealEffect(seg: Seg, angle: Double = 45.0) = effectBlock("com.alightcreative.effects.wipe2", listOf(
        propAnim("start", "float", seg, listOf(
            Triple(seg.s, "1.050000", null),
            Triple(min(seg.e - 10, seg.s + 420), "-0.050000", EASE_SNAP)
        )),
        propStat("end", "float", "1.100000"),
        propStat("angle", "float", f6(angle)),
        propStat("feather", "float", "24.000000")
    ))

    private fun buildXml(config: Config, photos: List<String>): Pair<String, Int> {
        val total = config.durationSeconds * 1000
        val b1 = total / 4
        val b2 = total / 2
        val b3 = (total * 3) / 4
        val halfOv = 325
        val segs = listOf(
            Seg(10, 0, b1 + halfOv),
            Seg(11, b1 - halfOv, b2 + halfOv),
            Seg(12, b2 - halfOv, b3 + halfOv),
            Seg(13, b3 - halfOv, total)
        )
        val beats = listOf(b1, b2, b3)
        val extras = config.extraEffects
        val hasTile = ExtraEffect.TILE_MIRROR.id in extras
        val hasMblur = ExtraEffect.MOTION_BLUR.id in extras
        val hasSharpen = ExtraEffect.SHARPEN.id in extras
        val hasShake = ExtraEffect.SHAKE_KICK.id in extras
        val hasRgb = ExtraEffect.RGB_SPLIT.id in extras
        val hasGlow = ExtraEffect.SOFT_GLOW.id in extras
        val hasWave = ExtraEffect.WAVE_WARP.id in extras
        val hasFloat = ExtraEffect.CAMERA_FLOAT.id in extras
        val hasStars = ExtraEffect.SPARKLE_STARS.id in extras

        var effectTotal = 0
        val layers = mutableListOf<String>()

        // Background layer
        layers += """    <shape id="1" label="Black BG" startTime="0" endTime="$total" fillType="color" s=".rect">
      <transform>
        <location value="${xyz(540.0, 960.0)}" />
        <scale value="${sc(1.0)}" />
      </transform>
      <fillColor value="#ff000000" />
      <property name="size" type="vec2" value="${f6(CANVAS_WIDTH.toDouble())},${f6(CANVAS_HEIGHT.toDouble())}" />
    </shape>"""

        val gradeBlocks = filterEffects(config.filter, hasGlow, hasSharpen)

        segs.forEachIndexed { idx, seg ->
            val transforms = mutableListOf<String>()
            val fx = mutableListOf<String>()
            val isFirst = idx == 0
            val isLast = idx == 3

            if (hasTile) fx += tileEffect()
            if (hasMblur) fx += motionBlurEffect(2.7)

            when (config.preset) {
                TransitionPreset.ZOOM_PUNCH_BLUR -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(if (isFirst) 1.02 else 1.42), null),
                        Triple(seg.s + 420, sc(if (isFirst) 1.05 else 1.06), EASE_SNAP),
                        Triple(seg.e - 320, sc(1.10), EASE_SMOOTH),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.46), EASE_IN)
                    ))
                    fx += blurPulseEffect(seg, !isFirst, !isLast, 0.30)
                    fx += exposureFlashEffect(seg, !isFirst, !isLast, 0.68)
                }
                TransitionPreset.WHIP_SHAKE_SLIDE -> {
                    val enterX = if (isFirst) 540.0 else 1620.0
                    val exitX = if (isLast) 540.0 else -540.0
                    transforms += tAnim("location", seg, listOf(
                        Triple(seg.s, xyz(enterX, 960.0), null),
                        Triple(seg.s + 380, xyz(540.0, 960.0), EASE_SNAP),
                        Triple(seg.e - 340, xyz(540.0, 960.0), null),
                        Triple(seg.e, xyz(exitX, 960.0), EASE_IN)
                    ))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(1.10), null),
                        Triple(seg.s + 420, sc(1.04), EASE_SMOOTH),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.12), EASE_IN)
                    ))
                    transforms += tAnim("rotation", seg, listOf(
                        Triple(seg.s, if (isFirst) "0.000000" else "6.500000", null),
                        Triple(seg.s + 380, "0.000000", EASE_SNAP),
                        Triple(seg.e - 340, "0.000000", null),
                        Triple(seg.e, if (isLast) "0.000000" else "-6.500000", EASE_IN)
                    ))
                    fx += shakeKickEffect(seg, !isFirst, !isLast, 78.0)
                }
                TransitionPreset.GOLDEN_WIPE_ZOOM -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(if (isFirst) 1.02 else 1.18), null),
                        Triple(seg.s + 440, sc(1.05), EASE_SNAP),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.22), EASE_SMOOTH)
                    ))
                    if (!isFirst) fx += wipeRevealEffect(seg, if (idx % 2 == 0) 45.0 else -45.0)
                    fx += zoomBlurEffect(seg, !isFirst, !isLast, 0.50)
                    fx += exposureFlashEffect(seg, !isFirst, !isLast, 0.64)
                }
                TransitionPreset.SPIN_RGB_GLITCH -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(if (isFirst) 1.02 else 1.40), null),
                        Triple(seg.s + 420, sc(1.04), EASE_SNAP),
                        Triple(seg.e - 320, sc(1.08), EASE_SMOOTH),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.42), EASE_IN)
                    ))
                    transforms += tAnim("rotation", seg, listOf(
                        Triple(seg.s, if (isFirst) "0.000000" else "-18.000000", null),
                        Triple(seg.s + 420, "0.000000", EASE_SNAP),
                        Triple(seg.e - 320, "0.000000", null),
                        Triple(seg.e, if (isLast) "0.000000" else "18.000000", EASE_IN)
                    ))
                    fx += zoomBlurEffect(seg, !isFirst, !isLast, 0.60)
                    fx += rgbSplitEffect(seg, !isFirst, !isLast, 0.24)
                }
                TransitionPreset.WAVE_RIPPLE_FLASH -> {
                    transforms += tStat("location", xyz(540.0, 960.0))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(1.08), null),
                        Triple(seg.s + 420, sc(1.03), EASE_SNAP),
                        Triple(seg.e, sc(if (isLast) 1.01 else 1.14), EASE_SMOOTH)
                    ))
                    fx += waveWarpSubtleEffect(seg)
                    fx += exposureFlashEffect(seg, !isFirst, !isLast, 0.72)
                    fx += blurPulseEffect(seg, !isFirst, !isLast, 0.22)
                }
                TransitionPreset.DREAMY_FLOAT_FADE -> {
                    transforms += tAnim("location", seg, listOf(
                        Triple(seg.s, xyz(540.0, if (isFirst) 1000.0 else 930.0), null),
                        Triple(seg.e, xyz(540.0, if (isLast) 960.0 else 995.0), EASE_SMOOTH)
                    ))
                    transforms += tAnim("scale", seg, listOf(
                        Triple(seg.s, sc(1.08), null),
                        Triple(seg.e, sc(1.02), EASE_SMOOTH)
                    ))
                    fx += blurPulseEffect(seg, !isFirst, !isLast, 0.28)
                    fx += exposureFlashEffect(seg, !isFirst, !isLast, 0.38)
                }
            }

            // Opacity fade envelope
            transforms += tAnim("opacity", seg, listOf(
                Triple(seg.s, if (isFirst) "0.000000" else "0.150000", null),
                Triple(seg.s + 340, "1.000000", EASE_OUT),
                Triple(seg.e - 360, "1.000000", null),
                Triple(seg.e, "0.000000", EASE_SMOOTH)
            ))

            // Optional stackable extras (avoid duplicate IDs on the same layer)
            if (hasShake && config.preset != TransitionPreset.WHIP_SHAKE_SLIDE) {
                fx += shakeKickEffect(seg, !isFirst, !isLast, 46.0)
            }
            if (hasRgb && config.preset != TransitionPreset.SPIN_RGB_GLITCH) {
                fx += rgbSplitEffect(seg, !isFirst, !isLast, 0.16)
            }
            if (hasWave && config.preset != TransitionPreset.WAVE_RIPPLE_FLASH) {
                fx += waveWarpSubtleEffect(seg)
            }
            if (hasFloat) {
                fx += oscillateEffect()
            }
            if (hasStars) {
                fx += starsEffect(seg)
            }

            fx += gradeBlocks
            effectTotal += fx.size

            layers += """    <shape id="${seg.id}" label="Scene ${idx + 1} - ${esc(config.preset.shortSlug)}" startTime="${seg.s}" endTime="${seg.e}" fillType="media" fillImage="${esc(photos[idx])}" mediaFillMode="fill" s=".rect">
      <transform>
${transforms.joinToString("\n")}
      </transform>
      <property name="size" type="vec2" value="${f6(CANVAS_WIDTH.toDouble())},${f6(CANVAS_HEIGHT.toDouble())}" />
${fx.joinToString("\n")}
    </shape>"""
        }

        // Optional text overlays (OFF = clean photo-only XML)
        if (config.includeTextOverlays) {
            // Top heading text layer (persistent)
            if (config.topText.isNotBlank()) {
                layers += textLayer(
                    id = 30,
                    label = "Top Heading",
                    s = 0,
                    e = total,
                    x = 540.0,
                    y = 235.0,
                    slideFromY = 185.0,
                    size = 26.0,
                    scale = 1.75,
                    wrapWidth = 520,
                    color = "#fffff3d1",
                    text = config.topText,
                    letterSpacing = 0.08,
                    fadeIn = 0.65,
                    fadeOut = 0.70,
                    glowColor = "#ffffc857",
                    glowAlpha = 0.42
                )
                effectTotal += 3
            }
            if (config.subText.isNotBlank()) {
                layers += textLayer(
                    id = 31,
                    label = "Sub Heading",
                    s = 150,
                    e = total,
                    x = 540.0,
                    y = 325.0,
                    slideFromY = 300.0,
                    size = 16.0,
                    scale = 1.25,
                    wrapWidth = 560,
                    color = "#ffe6d5b8",
                    text = config.subText,
                    letterSpacing = 0.24,
                    fadeIn = 0.75,
                    fadeOut = 0.70,
                    glowColor = "#ffffd27a",
                    glowAlpha = 0.22
                )
                effectTotal += 3
            }

            // Scene captions synced to each beat (blank stays blank!)
            val captions = (0 until 4).map { config.captions.getOrNull(it)?.trim().orEmpty() }
            captions.forEachIndexed { idx, cap ->
                val start = if (idx == 0) 150 else beats[idx - 1] + 150
                val end = if (idx == 3) total - 200 else beats[idx] - 120
                if (cap.isNotBlank() && end > start + 200) {
                    layers += textLayer(
                        id = 40 + idx,
                        label = "Caption ${idx + 1}",
                        s = start,
                        e = end,
                        x = 540.0,
                        y = 1665.0,
                        slideFromY = 1715.0,
                        size = 22.0,
                        scale = 1.65,
                        wrapWidth = 560,
                        color = "#ffffffff",
                        text = cap,
                        letterSpacing = 0.06,
                        fadeIn = 0.42,
                        fadeOut = 0.38,
                        glowColor = "#ffffd27a",
                        glowAlpha = 0.35
                    )
                    effectTotal += 3
                }
            }
        }

        val title = "ReetAI 9x16 ${config.preset.shortSlug} ${config.filter.shortSlug}"
        val xml = buildString {
            append("<?xml version='1.0' encoding='UTF-8' ?>\n")
            append("<!-- Created by Reet2.0 Alight Motion Studio | 9:16 | ${config.preset.label} | ${config.filter.label} -->\n")
            append("<scene title=\"").append(esc(title)).append("\" ")
            append("width=\"").append(CANVAS_WIDTH).append("\" ")
            append("height=\"").append(CANVAS_HEIGHT).append("\" ")
            append("exportWidth=\"").append(CANVAS_WIDTH).append("\" ")
            append("exportHeight=\"").append(CANVAS_HEIGHT).append("\" ")
            append("precompose=\"dynamicResolution\" bgcolor=\"#ff000000\" ")
            append("totalTime=\"").append(total).append("\" fps=\"").append(FPS).append("\" ")
            append("modifiedTime=\"").append(System.currentTimeMillis()).append("\" ")
            append("amver=\"").append(AM_VERSION).append("\" ffver=\"106\" ")
            append("am=\"").append(AM_LABEL).append("\" amplatform=\"android\" ")
            append("retime=\"freeze\" retimeAdaptFPS=\"false\">\n")
            beats.forEach { append("  <bookmark t=\"").append(it).append("\" />\n") }
            layers.forEach { append(it).append("\n") }
            append("</scene>\n")
        }
        return xml to effectTotal
    }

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
            Triple(min(e - 100, s + 550), xyz(x, y), EASE_SNAP)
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

    /** Validates generated XML with a real DOM parser so self-closing tags never break keyframe checks. */
    private fun validateXml(xml: String, expectedMs: Int): String? {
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
            return "Canvas dimensions are not 9:16."
        }
        if (root.getAttribute("totalTime") != expectedMs.toString()) {
            return "Duration mismatch."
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
}
