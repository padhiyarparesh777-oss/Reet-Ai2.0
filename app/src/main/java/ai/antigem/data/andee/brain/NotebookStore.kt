package ai.antigem.data.andee.brain

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Phase 4: Persistent structured notebook / todos / self-notes / people memory.
 */
data class NotebookEntry(
    val id: String = UUID.randomUUID().toString().take(8),
    val category: String = "note", // note | todo | person | self
    val title: String,
    val content: String = "",
    val tags: List<String> = emptyList(),
    val done: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("category", category)
        .put("title", title)
        .put("content", content)
        .put("tags", JSONArray(tags))
        .put("done", done)
        .put("updated_at_ms", updatedAtMs)

    companion object {
        fun fromJson(o: JSONObject): NotebookEntry {
            val tArr = o.optJSONArray("tags") ?: JSONArray()
            return NotebookEntry(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
                category = o.optString("category", "note"),
                title = o.optString("title"),
                content = o.optString("content"),
                tags = (0 until tArr.length()).map { tArr.optString(it) },
                done = o.optBoolean("done", false),
                updatedAtMs = o.optLong("updated_at_ms", System.currentTimeMillis())
            )
        }
    }
}

object NotebookStore {
    private fun file(context: Context): File = File(context.filesDir, "andee/notebook.json").apply {
        parentFile?.mkdirs()
    }

    @Synchronized
    private fun loadAll(context: Context): MutableList<NotebookEntry> {
        val f = file(context)
        if (!f.exists()) return mutableListOf()
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { NotebookEntry.fromJson(arr.getJSONObject(it)) }.toMutableList()
        }.getOrDefault(mutableListOf())
    }

    @Synchronized
    private fun saveAll(context: Context, list: List<NotebookEntry>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        file(context).writeText(arr.toString(2))
    }

    fun add(context: Context, category: String, title: String, content: String = "", tags: List<String> = emptyList()): NotebookEntry {
        val entry = NotebookEntry(category = category.lowercase(), title = title.trim(), content = content.trim(), tags = tags)
        val all = loadAll(context)
        all.add(0, entry)
        saveAll(context, all.take(500))
        return entry
    }

    fun list(context: Context, category: String? = null, query: String? = null, limit: Int = 30): List<NotebookEntry> {
        val cat = category?.trim()?.lowercase().orEmpty()
        val q = query?.trim()?.lowercase().orEmpty()
        return loadAll(context).filter {
            (cat.isEmpty() || it.category == cat) &&
                (q.isEmpty() || it.title.lowercase().contains(q) || it.content.lowercase().contains(q) || it.tags.any { t -> t.lowercase().contains(q) })
        }.take(limit.coerceIn(1, 200))
    }

    fun markDone(context: Context, idOrTitle: String, done: Boolean = true): Boolean {
        val q = idOrTitle.trim().lowercase()
        val all = loadAll(context)
        val idx = all.indexOfFirst { it.id.equals(q, true) || it.title.lowercase().contains(q) }
        if (idx < 0) return false
        all[idx] = all[idx].copy(done = done, updatedAtMs = System.currentTimeMillis())
        saveAll(context, all)
        return true
    }

    fun delete(context: Context, idOrTitle: String): Boolean {
        val q = idOrTitle.trim().lowercase()
        val all = loadAll(context)
        val next = all.filterNot { it.id.equals(q, true) || it.title.equals(q, true) }
        if (next.size == all.size) return false
        saveAll(context, next)
        return true
    }

    fun listJson(context: Context, category: String? = null, query: String? = null): JSONObject {
        val arr = JSONArray()
        list(context, category, query).forEach { arr.put(it.toJson()) }
        return JSONObject().put("count", arr.length()).put("entries", arr)
    }
}
