package ai.antigem.data.andee.automation

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Phase 2: Saved UI automation flow model and JSON persistence store.
 * Supported step types: launch, tap_text, tap_xy, swipe, type, back, home, recents, wait, notify.
 */
data class FlowStep(
    val type: String,
    val target: String = "",
    val value: String = "",
    val x: Float = 0f,
    val y: Float = 0f,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val durationMs: Long = 350L
) {
    fun toJson(): JSONObject = JSONObject()
        .put("type", type)
        .put("target", target)
        .put("value", value)
        .put("x", x.toDouble())
        .put("y", y.toDouble())
        .put("x2", x2.toDouble())
        .put("y2", y2.toDouble())
        .put("duration_ms", durationMs)

    companion object {
        fun fromJson(o: JSONObject): FlowStep = FlowStep(
            type = o.optString("type"),
            target = o.optString("target"),
            value = o.optString("value"),
            x = o.optDouble("x", 0.0).toFloat(),
            y = o.optDouble("y", 0.0).toFloat(),
            x2 = o.optDouble("x2", 0.0).toFloat(),
            y2 = o.optDouble("y2", 0.0).toFloat(),
            durationMs = o.optLong("duration_ms", 350L)
        )
    }
}

data class SavedFlow(
    val name: String,
    val description: String = "",
    val steps: List<FlowStep>,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject {
        val arr = JSONArray()
        steps.forEach { arr.put(it.toJson()) }
        return JSONObject()
            .put("name", name)
            .put("description", description)
            .put("steps", arr)
            .put("updated_at_ms", updatedAtMs)
    }

    companion object {
        fun fromJson(o: JSONObject): SavedFlow {
            val arr = o.optJSONArray("steps") ?: JSONArray()
            return SavedFlow(
                name = o.optString("name"),
                description = o.optString("description"),
                steps = (0 until arr.length()).map { FlowStep.fromJson(arr.getJSONObject(it)) },
                updatedAtMs = o.optLong("updated_at_ms", System.currentTimeMillis())
            )
        }
    }
}

object FlowStore {
    private fun flowDir(context: Context): File = File(context.filesDir, "andee/flows").apply { mkdirs() }
    private fun slug(name: String): String = name.trim().lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_').ifEmpty { "flow" }

    fun save(context: Context, flow: SavedFlow): SavedFlow {
        val f = File(flowDir(context), "${slug(flow.name)}.json")
        f.writeText(flow.toJson().toString(2))
        return flow
    }

    fun get(context: Context, name: String): SavedFlow? {
        val f = File(flowDir(context), "${slug(name)}.json")
        if (!f.exists()) return null
        return runCatching { SavedFlow.fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    fun list(context: Context): List<SavedFlow> =
        flowDir(context).listFiles { f -> f.extension == "json" }
            ?.mapNotNull { f -> runCatching { SavedFlow.fromJson(JSONObject(f.readText())) }.getOrNull() }
            ?.sortedByDescending { it.updatedAtMs }
            .orEmpty()

    fun delete(context: Context, name: String): Boolean =
        File(flowDir(context), "${slug(name)}.json").delete()
}
