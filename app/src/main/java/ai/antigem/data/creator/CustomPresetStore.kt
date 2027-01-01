package ai.antigem.data.creator

import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ColorFilter
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.ExtraEffect
import ai.antigem.data.alightmotion.AlightMotionXmlStudio.TransitionPreset
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent JSON store (`filesDir/creator/am_presets.json`) for custom Alight Motion
 * 9:16 XML preset templates with full CRUD, tagging, mood filtering, and JSON/XML
 * import & export.
 */
object CustomPresetStore {

    private const val STORE_SUBPATH = "creator/am_presets.json"
    private val lock = Any()

    val MOODS = listOf("Devotional", "Cinematic", "Emotional", "Hype", "Aesthetic", "Romantic", "Vintage")

    data class CreatorPreset(
        val id: String = UUID.randomUUID().toString(),
        val name: String,
        val mood: String = "Cinematic",
        val tags: List<String> = emptyList(),
        val bpmHint: Int = 0,
        val presetId: String = TransitionPreset.ZOOM_PUNCH_BLUR.id,
        val filterId: String = ColorFilter.DIVINE_GOLD.id,
        val extraEffectIds: List<String> = ExtraEffect.defaultIds.toList(),
        val xmlTemplate: String,
        val createdAtMs: Long = System.currentTimeMillis(),
        val updatedAtMs: Long = System.currentTimeMillis()
    )

    private fun storeFile(context: Context): File =
        File(context.filesDir, STORE_SUBPATH).apply { parentFile?.mkdirs() }

    /** Returns all saved presets, seeding verified starter presets on first run. */
    fun list(context: Context): List<CreatorPreset> = synchronized(lock) {
        val file = storeFile(context)
        if (!file.exists()) {
            val seeded = starterPresets()
            writeUnlocked(file, seeded)
            return seeded
        }
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        if (raw.isBlank()) return emptyList()
        return parsePresetsArray(raw)
    }

    /** Creates or updates a preset (matched by [CreatorPreset.id]). */
    fun save(context: Context, preset: CreatorPreset): CreatorPreset = synchronized(lock) {
        val current = list(context).toMutableList()
        val now = System.currentTimeMillis()
        val clean = preset.copy(
            name = preset.name.trim().ifBlank { "Untitled Preset" },
            mood = preset.mood.trim().ifBlank { "Cinematic" },
            tags = preset.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            updatedAtMs = now
        )
        val idx = current.indexOfFirst { it.id == clean.id }
        if (idx >= 0) {
            current[idx] = clean.copy(createdAtMs = current[idx].createdAtMs)
        } else {
            current.add(0, clean.copy(createdAtMs = now))
        }
        writeUnlocked(storeFile(context), current)
        return clean
    }

    fun duplicate(context: Context, id: String): CreatorPreset? = synchronized(lock) {
        val current = list(context).toMutableList()
        val source = current.firstOrNull { it.id == id } ?: return null
        val now = System.currentTimeMillis()
        val copy = source.copy(
            id = UUID.randomUUID().toString(),
            name = "${source.name} (Copy)",
            createdAtMs = now,
            updatedAtMs = now
        )
        current.add(0, copy)
        writeUnlocked(storeFile(context), current)
        return copy
    }

    fun rename(context: Context, id: String, newName: String): CreatorPreset? = synchronized(lock) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return null
        val current = list(context).toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val updated = current[idx].copy(name = trimmed, updatedAtMs = System.currentTimeMillis())
        current[idx] = updated
        writeUnlocked(storeFile(context), current)
        return updated
    }

    fun updateTags(context: Context, id: String, tags: List<String>): CreatorPreset? = synchronized(lock) {
        val current = list(context).toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val cleaned = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val updated = current[idx].copy(tags = cleaned, updatedAtMs = System.currentTimeMillis())
        current[idx] = updated
        writeUnlocked(storeFile(context), current)
        return updated
    }

    fun updateMood(context: Context, id: String, mood: String): CreatorPreset? = synchronized(lock) {
        val current = list(context).toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val updated = current[idx].copy(
            mood = mood.trim().ifBlank { "Cinematic" },
            updatedAtMs = System.currentTimeMillis()
        )
        current[idx] = updated
        writeUnlocked(storeFile(context), current)
        return updated
    }

    fun delete(context: Context, id: String): Boolean = synchronized(lock) {
        val current = list(context).toMutableList()
        val removed = current.removeAll { it.id == id }
        if (removed) {
            writeUnlocked(storeFile(context), current)
        }
        return removed
    }

    /** Exports selected (or all) presets to formatted JSON. */
    fun exportJson(context: Context, ids: Set<String>? = null): String = synchronized(lock) {
        val items = list(context).let { all ->
            if (ids.isNullOrEmpty()) all else all.filter { it.id in ids }
        }
        val arr = JSONArray()
        items.forEach { arr.put(toJson(it)) }
        JSONObject()
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("presets", arr)
            .toString(2)
    }

    /**
     * Imports presets from:
     *   - JSON wrapper `{"presets": [...]}`
     *   - JSON array `[...]`
     *   - Single JSON object `{...}`
     *   - Raw Alight Motion `<scene ...>...</scene>` XML (DOM-validated & wrapped into a preset)
     *
     * Returns the count of imported presets.
     */
    fun importJson(context: Context, rawInput: String, merge: Boolean = true): Result<Int> = runCatching {
        val trimmed = rawInput.trim()
        require(trimmed.isNotEmpty()) { "Nothing to import." }

        val incoming = when {
            trimmed.startsWith("<") -> {
                val err = BatchReelXmlBuilder.validateXml(trimmed)
                if (err != null) error(err)
                listOf(
                    CreatorPreset(
                        id = UUID.randomUUID().toString(),
                        name = extractXmlTitle(trimmed) ?: "Imported AM Template",
                        mood = "Cinematic",
                        tags = listOf("imported", "xml"),
                        xmlTemplate = trimmed
                    )
                )
            }
            trimmed.startsWith("[") -> parsePresetsArray(trimmed)
            else -> {
                val obj = JSONObject(trimmed)
                if (obj.has("presets")) {
                    parsePresetsArray(obj.getJSONArray("presets").toString())
                } else {
                    listOf(fromJson(obj))
                }
            }
        }

        require(incoming.isNotEmpty()) { "No valid presets found in input." }

        synchronized(lock) {
            val existing = if (merge) list(context).toMutableList() else mutableListOf()
            val existingIds = existing.map { it.id }.toMutableSet()
            val now = System.currentTimeMillis()
            incoming.forEach { item ->
                val finalId = if (item.id in existingIds) UUID.randomUUID().toString() else item.id
                existingIds.add(finalId)
                existing.add(0, item.copy(id = finalId, updatedAtMs = now))
            }
            writeUnlocked(storeFile(context), existing)
        }
        incoming.size
    }

    /** Saves either a single preset XML or the full library JSON and returns a FileProvider URI. */
    fun exportToFile(context: Context, preset: CreatorPreset? = null): Result<Pair<File, Uri>> = runCatching {
        val content: String
        val fileName: String
        if (preset != null) {
            val err = BatchReelXmlBuilder.validateXml(preset.xmlTemplate)
            if (err != null) error(err)
            content = preset.xmlTemplate
            val slug = preset.name.replace(Regex("[^A-Za-z0-9_-]+"), "").take(28).ifBlank { "Preset" }
            fileName = "ReetAI-Preset-$slug-9x16.xml"
        } else {
            content = exportJson(context)
            fileName = "ReetAI-AM-Presets.json"
        }

        val target = runCatching {
            @Suppress("DEPRECATION")
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dl.exists()) dl.mkdirs()
            File(dl, fileName).apply { writeText(content, Charsets.UTF_8) }
        }.getOrElse {
            val cache = File(context.cacheDir, "creator_exports").apply { mkdirs() }
            File(cache, fileName).apply { writeText(content, Charsets.UTF_8) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
        target to uri
    }

    fun search(
        presets: List<CreatorPreset>,
        query: String,
        moodFilter: String? = null
    ): List<CreatorPreset> {
        val q = query.trim().lowercase()
        return presets.filter { p ->
            val moodOk = moodFilter.isNullOrBlank() || p.mood.equals(moodFilter, ignoreCase = true)
            if (!moodOk) return@filter false
            if (q.isEmpty()) return@filter true
            p.name.lowercase().contains(q) ||
                p.mood.lowercase().contains(q) ||
                p.tags.any { it.lowercase().contains(q) } ||
                (p.bpmHint > 0 && "${p.bpmHint}".contains(q))
        }
    }

    // ---------- Internal Persistence ----------

    private fun writeUnlocked(file: File, presets: List<CreatorPreset>) {
        file.parentFile?.mkdirs()
        val arr = JSONArray()
        presets.forEach { arr.put(toJson(it)) }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(arr.toString(2), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(arr.toString(2), Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun toJson(p: CreatorPreset): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("name", p.name)
        put("mood", p.mood)
        put("tags", JSONArray(p.tags))
        put("bpmHint", p.bpmHint)
        put("presetId", p.presetId)
        put("filterId", p.filterId)
        put("extraEffectIds", JSONArray(p.extraEffectIds))
        put("xmlTemplate", p.xmlTemplate)
        put("createdAtMs", p.createdAtMs)
        put("updatedAtMs", p.updatedAtMs)
    }

    private fun fromJson(obj: JSONObject): CreatorPreset {
        val tags = mutableListOf<String>()
        val tagArr = obj.optJSONArray("tags")
        if (tagArr != null) {
            for (i in 0 until tagArr.length()) {
                val t = tagArr.optString(i).trim()
                if (t.isNotEmpty()) tags.add(t)
            }
        }
        val extraIds = mutableListOf<String>()
        val extraArr = obj.optJSONArray("extraEffectIds")
        if (extraArr != null) {
            for (i in 0 until extraArr.length()) {
                val e = extraArr.optString(i).trim()
                if (e.isNotEmpty()) extraIds.add(e)
            }
        }
        val now = System.currentTimeMillis()
        return CreatorPreset(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            name = obj.optString("name").ifBlank { "Untitled Preset" },
            mood = obj.optString("mood").ifBlank { "Cinematic" },
            tags = tags,
            bpmHint = obj.optInt("bpmHint", 0),
            presetId = obj.optString("presetId").ifBlank { TransitionPreset.ZOOM_PUNCH_BLUR.id },
            filterId = obj.optString("filterId").ifBlank { ColorFilter.DIVINE_GOLD.id },
            extraEffectIds = if (extraIds.isNotEmpty()) extraIds else ExtraEffect.defaultIds.toList(),
            xmlTemplate = obj.optString("xmlTemplate"),
            createdAtMs = obj.optLong("createdAtMs", now),
            updatedAtMs = obj.optLong("updatedAtMs", now)
        )
    }

    private fun parsePresetsArray(raw: String): List<CreatorPreset> = runCatching {
        val trimmed = raw.trim()
        val arr = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            JSONObject(trimmed).optJSONArray("presets") ?: JSONArray()
        }
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(fromJson(obj))
            }
        }
    }.getOrDefault(emptyList())

    private fun extractXmlTitle(xml: String): String? =
        Regex("title=\"([^\"]+)\"").find(xml)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

    private fun starterPresets(): List<CreatorPreset> {
        val now = System.currentTimeMillis()
        fun buildStarter(
            id: String,
            name: String,
            mood: String,
            tags: List<String>,
            bpm: Int,
            preset: TransitionPreset,
            filter: ColorFilter,
            extras: Set<String>
        ): CreatorPreset {
            val built = BatchReelXmlBuilder.buildXml(
                BatchReelXmlBuilder.BatchReelRequest(
                    durationSeconds = 15,
                    preset = preset,
                    filter = filter,
                    extraEffects = extras,
                    includeTextOverlays = true,
                    topText = "॥ जय श्री कृष्ण ॥",
                    subText = name.uppercase(),
                    lyricsLines = listOf("राधे राधे", "मुरली मनोहर", "प्रेम और शांति", "हरे कृष्ण"),
                    title = name
                ),
                resolvedPhotos = List(4) { "file:///storage/emulated/0/Pictures/Rea/rea-photo.jpg" }
            )
            return CreatorPreset(
                id = id,
                name = name,
                mood = mood,
                tags = tags,
                bpmHint = bpm,
                presetId = preset.id,
                filterId = filter.id,
                extraEffectIds = extras.toList(),
                xmlTemplate = built.xml,
                createdAtMs = now,
                updatedAtMs = now
            )
        }

        return listOf(
            buildStarter(
                id = "starter-divine-gold",
                name = "Divine Bhakti Gold",
                mood = "Devotional",
                tags = listOf("krishna", "bhakti", "gold", "rays"),
                bpm = 96,
                preset = TransitionPreset.GOLDEN_WIPE_ZOOM,
                filter = ColorFilter.BHAKTI_GOD_RAYS,
                extras = setOf(
                    ExtraEffect.TILE_MIRROR.id,
                    ExtraEffect.MOTION_BLUR.id,
                    ExtraEffect.SHARPEN.id,
                    ExtraEffect.SOFT_GLOW.id,
                    ExtraEffect.SPARKLE_STARS.id
                )
            ),
            buildStarter(
                id = "starter-hype-beat",
                name = "Hype Beat Punch",
                mood = "Hype",
                tags = listOf("beat-sync", "shake", "rgb", "drop"),
                bpm = 128,
                preset = TransitionPreset.WHIP_SHAKE_SLIDE,
                filter = ColorFilter.ROYAL_MOODY,
                extras = setOf(
                    ExtraEffect.TILE_MIRROR.id,
                    ExtraEffect.MOTION_BLUR.id,
                    ExtraEffect.SHARPEN.id,
                    ExtraEffect.SHAKE_KICK.id,
                    ExtraEffect.RGB_SPLIT.id
                )
            ),
            buildStarter(
                id = "starter-sunset-dream",
                name = "Vrindavan Sunset Dream",
                mood = "Aesthetic",
                tags = listOf("sunset", "soft", "glow", "slow"),
                bpm = 84,
                preset = TransitionPreset.RIPPLE_WAVE_DREAM,
                filter = ColorFilter.VRINDAVAN_SUNSET,
                extras = setOf(
                    ExtraEffect.TILE_MIRROR.id,
                    ExtraEffect.MOTION_BLUR.id,
                    ExtraEffect.SOFT_GLOW.id,
                    ExtraEffect.CAMERA_FLOAT.id,
                    ExtraEffect.SPARKLE_STARS.id
                )
            ),
            buildStarter(
                id = "starter-vintage-glitch",
                name = "Retro Film Glitch",
                mood = "Vintage",
                tags = listOf("grain", "pixel", "glitch", "retro"),
                bpm = 115,
                preset = TransitionPreset.PIXEL_MOSAIC_GLITCH,
                filter = ColorFilter.VINTAGE_FILM_GRAIN,
                extras = setOf(
                    ExtraEffect.TILE_MIRROR.id,
                    ExtraEffect.SHARPEN.id,
                    ExtraEffect.FILM_GRAIN.id,
                    ExtraEffect.LIGHT_STREAKS.id
                )
            )
        )
    }
}
