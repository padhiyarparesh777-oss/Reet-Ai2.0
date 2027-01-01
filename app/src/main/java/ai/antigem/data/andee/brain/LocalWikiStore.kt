package ai.antigem.data.andee.brain

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Phase 4: Local Markdown knowledge wiki store for persistent facts, guides, and project memory.
 */
object LocalWikiStore {
    private fun wikiDir(context: Context): File = File(context.filesDir, "andee/wiki").apply { mkdirs() }
    private fun slug(title: String): String =
        title.trim().lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_').ifEmpty { "article" }

    fun put(context: Context, title: String, markdown: String, level: String = "note"): JSONObject {
        val key = slug(title)
        val body = "---\ntitle: ${title.trim()}\nlevel: $level\nupdated_ms: ${System.currentTimeMillis()}\n---\n\n${markdown.trim()}\n"
        val f = File(wikiDir(context), "$key.md")
        f.writeText(body)
        return JSONObject().put("ok", true).put("slug", key).put("title", title.trim()).put("path", f.absolutePath)
    }

    fun get(context: Context, titleOrSlug: String): JSONObject {
        val f = File(wikiDir(context), "${slug(titleOrSlug)}.md")
        if (!f.exists()) return JSONObject().put("ok", false).put("error", "Wiki article '$titleOrSlug' not found")
        return JSONObject().put("ok", true).put("slug", f.nameWithoutExtension).put("markdown", f.readText())
    }

    fun search(context: Context, query: String = "", limit: Int = 20): JSONObject {
        val q = query.trim().lowercase()
        val arr = JSONArray()
        wikiDir(context).listFiles { f -> f.extension == "md" }
            ?.sortedByDescending { it.lastModified() }
            ?.forEach { f ->
                if (arr.length() >= limit.coerceIn(1, 100)) return@forEach
                val text = runCatching { f.readText() }.getOrDefault("")
                if (q.isEmpty() || f.nameWithoutExtension.contains(q) || text.lowercase().contains(q)) {
                    val snippet = text.lineSequence().filter { !it.startsWith("---") && !it.startsWith("updated_ms:") }
                        .take(3).joinToString(" ").take(140)
                    arr.put(JSONObject().put("slug", f.nameWithoutExtension).put("snippet", snippet).put("updated_ms", f.lastModified()))
                }
            }
        return JSONObject().put("ok", true).put("count", arr.length()).put("articles", arr)
    }

    fun delete(context: Context, titleOrSlug: String): Boolean =
        File(wikiDir(context), "${slug(titleOrSlug)}.md").delete()
}
