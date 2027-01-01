package ai.antigem.data.andee.brain

import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Phase 4: Scene presets (Focus, Driving, Sleep, Coding, Meeting + custom user scenes).
 * Applying a scene adjusts media volume & brightness (when permitted) and sets active scene state.
 */
data class ScenePreset(
    val name: String,
    val description: String = "",
    val mediaVolumePct: Int? = null,
    val brightnessPct: Int? = null,
    val autoReplyHint: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("description", description)
        .put("media_volume_pct", mediaVolumePct ?: JSONObject.NULL)
        .put("brightness_pct", brightnessPct ?: JSONObject.NULL)
        .put("auto_reply_hint", autoReplyHint)

    companion object {
        fun fromJson(o: JSONObject): ScenePreset = ScenePreset(
            name = o.optString("name"),
            description = o.optString("description"),
            mediaVolumePct = if (o.isNull("media_volume_pct")) null else o.optInt("media_volume_pct"),
            brightnessPct = if (o.isNull("brightness_pct")) null else o.optInt("brightness_pct"),
            autoReplyHint = o.optString("auto_reply_hint")
        )
    }
}

object SceneStore {
    private val _activeScene = MutableStateFlow<String?>(null)
    val activeScene: StateFlow<String?> = _activeScene.asStateFlow()

    private val defaults = listOf(
        ScenePreset("focus", "Low distraction deep work", mediaVolumePct = 20, brightnessPct = 60, autoReplyHint = "In focus mode, will reply soon"),
        ScenePreset("coding", "Balanced dev session", mediaVolumePct = 35, brightnessPct = 70, autoReplyHint = "Coding right now"),
        ScenePreset("driving", "Safe driving preset", mediaVolumePct = 75, brightnessPct = 85, autoReplyHint = "Driving right now, will reply later"),
        ScenePreset("meeting", "Quiet meeting preset", mediaVolumePct = 0, brightnessPct = 50, autoReplyHint = "In a meeting"),
        ScenePreset("sleep", "Dim & silent night preset", mediaVolumePct = 0, brightnessPct = 10, autoReplyHint = "Sleeping, call if urgent")
    )

    private fun storeFile(context: Context): File = File(context.filesDir, "andee/scenes.json").apply {
        parentFile?.mkdirs()
    }

    fun list(context: Context): List<ScenePreset> {
        val f = storeFile(context)
        val custom = if (f.exists()) {
            runCatching {
                val arr = JSONArray(f.readText())
                (0 until arr.length()).map { ScenePreset.fromJson(arr.getJSONObject(it)) }
            }.getOrDefault(emptyList())
        } else emptyList()
        val byName = linkedMapOf<String, ScenePreset>()
        defaults.forEach { byName[it.name.lowercase()] = it }
        custom.forEach { byName[it.name.lowercase()] = it }
        return byName.values.toList()
    }

    fun save(context: Context, preset: ScenePreset): ScenePreset {
        val existing = list(context).filterNot { it.name.equals(preset.name, true) } + preset
        val arr = JSONArray()
        existing.forEach { arr.put(it.toJson()) }
        storeFile(context).writeText(arr.toString(2))
        return preset
    }

    fun delete(context: Context, name: String): Boolean {
        val f = storeFile(context)
        if (!f.exists()) return false
        val current = runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { ScenePreset.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        val next = current.filterNot { it.name.equals(name, true) }
        if (next.size == current.size) return false
        val arr = JSONArray()
        next.forEach { arr.put(it.toJson()) }
        f.writeText(arr.toString(2))
        return true
    }

    fun enter(context: Context, name: String): JSONObject {
        val preset = list(context).firstOrNull { it.name.equals(name.trim(), true) }
            ?: return JSONObject().put("ok", false).put("error", "Scene '$name' not found")
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        preset.mediaVolumePct?.let { pct ->
            am?.let {
                val max = it.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                it.setStreamVolume(AudioManager.STREAM_MUSIC, (pct.coerceIn(0, 100) * max) / 100, 0)
            }
        }
        preset.brightnessPct?.let { pct ->
            if (runCatching { Settings.System.canWrite(context) }.getOrDefault(false)) {
                runCatching {
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, ((pct.coerceIn(5, 100) * 255) / 100))
                }
            }
        }
        _activeScene.value = preset.name
        return JSONObject().put("ok", true).put("active_scene", preset.name).put("preset", preset.toJson())
    }

    fun exit(): JSONObject {
        val prev = _activeScene.value
        _activeScene.value = null
        return JSONObject().put("ok", true).put("exited", prev ?: JSONObject.NULL)
    }

    fun listJson(context: Context): JSONObject {
        val arr = JSONArray()
        list(context).forEach { arr.put(it.toJson()) }
        return JSONObject().put("active_scene", _activeScene.value ?: JSONObject.NULL).put("scenes", arr)
    }
}
