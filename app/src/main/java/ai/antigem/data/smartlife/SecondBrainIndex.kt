package ai.antigem.data.smartlife

import ai.antigem.data.andee.brain.LocalWikiStore
import ai.antigem.data.andee.brain.NotebookEntry
import ai.antigem.data.andee.brain.NotebookStore
import ai.antigem.data.local.LocalEnvironmentManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class BrainCategory(val label: String) {
    NOTE("Note"),
    TODO("Todo"),
    WIKI("Wiki"),
    LEARNING_LOG("Learning Log"),
    MEMORY("Memory")
}

data class SavedMemory(
    val id: String = UUID.randomUUID().toString().take(8),
    val text: String,
    val tag: String = "general",
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("text", text)
        .put("tag", tag)
        .put("created_at_ms", createdAtMs)

    companion object {
        fun fromJson(o: JSONObject): SavedMemory = SavedMemory(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
            text = o.optString("text"),
            tag = o.optString("tag", "general"),
            createdAtMs = o.optLong("created_at_ms", System.currentTimeMillis())
        )
    }
}

data class BrainHit(
    val id: String,
    val category: BrainCategory,
    val title: String,
    val snippet: String,
    val score: Int,
    val updatedAtMs: Long = 0L
)

/**
 * Smart Life Module 2: Second Brain unified offline index.
 * Searches across NotebookStore, LocalWikiStore, ~/.antigem/reet_learning_log.md and custom saved
 * memories in filesDir/smartlife/memories.json. Everything stays on device.
 */
object SecondBrainIndex {
    private const val MEMORIES_FILE = "smartlife/memories.json"
    private const val MAX_MEMORIES = 300

    private fun memoriesFile(context: Context): File =
        File(context.filesDir, MEMORIES_FILE).apply { parentFile?.mkdirs() }

    fun learningLogFile(context: Context): File =
        File(LocalEnvironmentManager.getHomeDir(context), ".antigem/reet_learning_log.md")

    @Synchronized
    fun listMemories(context: Context, limit: Int = 100): List<SavedMemory> {
        val f = memoriesFile(context)
        if (!f.exists()) return emptyList()
        val list = runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { SavedMemory.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        return list.sortedByDescending { it.createdAtMs }.take(limit.coerceIn(1, MAX_MEMORIES))
    }

    @Synchronized
    private fun writeMemories(context: Context, list: List<SavedMemory>) {
        val arr = JSONArray()
        list.take(MAX_MEMORIES).forEach { arr.put(it.toJson()) }
        memoriesFile(context).writeText(arr.toString(2))
    }

    @Synchronized
    fun addMemory(context: Context, text: String, tag: String = "general"): SavedMemory {
        val memory = SavedMemory(text = text.trim(), tag = tag.trim().ifBlank { "general" })
        val next = listOf(memory) + listMemories(context)
        writeMemories(context, next)
        return memory
    }

    @Synchronized
    fun deleteMemory(context: Context, id: String): Boolean {
        val all = listMemories(context)
        val next = all.filterNot { it.id == id }
        if (next.size == all.size) return false
        writeMemories(context, next)
        return true
    }

    /** Quick-add helper: saves a normal note into NotebookStore with smartlife tag. */
    fun quickAddNote(
        context: Context,
        title: String,
        content: String = "",
        category: String = "note",
        tags: List<String> = emptyList()
    ): NotebookEntry = NotebookStore.add(
        context = context,
        category = category,
        title = title.trim().ifBlank { "Quick note" },
        content = content.trim(),
        tags = (tags + "smartlife").distinct()
    )

    /** Quick-add helper: saves/updates a wiki article through LocalWikiStore. */
    fun quickAddWiki(
        context: Context,
        title: String,
        markdown: String,
        level: String = "note"
    ): JSONObject = LocalWikiStore.put(context, title.trim().ifBlank { "Untitled" }, markdown.trim(), level)

    private data class Doc(
        val id: String,
        val category: BrainCategory,
        val title: String,
        val body: String,
        val tags: String,
        val updatedAtMs: Long
    )

    private fun collectDocs(context: Context): List<Doc> {
        val docs = ArrayList<Doc>()

        // 1. Notebook entries (notes + todos)
        runCatching {
            NotebookStore.list(context, limit = 200).forEach { entry ->
                docs.add(
                    Doc(
                        id = "note_${entry.id}",
                        category = if (entry.category.equals("todo", true)) BrainCategory.TODO else BrainCategory.NOTE,
                        title = entry.title.ifBlank { "(untitled note)" },
                        body = entry.content,
                        tags = entry.category + " " + entry.tags.joinToString(" "),
                        updatedAtMs = entry.updatedAtMs
                    )
                )
            }
        }

        // 2. Local wiki articles
        runCatching {
            val res = LocalWikiStore.search(context, "", 100)
            val arr = res.optJSONArray("articles") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val slug = a.optString("slug")
                val updated = a.optLong("updated_ms", 0L)
                val raw = LocalWikiStore.get(context, slug).optString("markdown")
                val (title, body) = parseWikiMarkdown(slug, raw)
                docs.add(
                    Doc(
                        id = "wiki_$slug",
                        category = BrainCategory.WIKI,
                        title = title,
                        body = body,
                        tags = "wiki article $slug",
                        updatedAtMs = updated
                    )
                )
            }
        }

        // 3. ~/.antigem/reet_learning_log.md
        runCatching {
            val f = learningLogFile(context)
            if (f.exists()) {
                val lines = f.readText().lines()
                var idx = 0
                lines.forEach { raw ->
                    val line = raw.trim()
                    if (line.isEmpty()) return@forEach
                    val cleaned = line.removePrefix("- ").trim()
                    if (cleaned.isEmpty()) return@forEach
                    val stamp = Regex("""^\[([^\]]+)]\s*""").find(cleaned)
                    val stampText = stamp?.groupValues?.getOrNull(1).orEmpty()
                    val title = if (stampText.isNotBlank()) "Learning Log · $stampText" else "Learning Log entry"
                    val body = cleaned.removePrefix(stamp?.value.orEmpty()).trim().ifBlank { cleaned }
                    docs.add(
                        Doc(
                            id = "log_${idx++}",
                            category = BrainCategory.LEARNING_LOG,
                            title = title,
                            body = body,
                            tags = "learning log habit reflection reet",
                            updatedAtMs = f.lastModified()
                        )
                    )
                }
            }
        }

        // 4. Custom saved memories
        runCatching {
            listMemories(context, MAX_MEMORIES).forEach { mem ->
                val title = mem.text.lineSequence().firstOrNull()?.trim().orEmpty().take(64)
                docs.add(
                    Doc(
                        id = "mem_${mem.id}",
                        category = BrainCategory.MEMORY,
                        title = title.ifBlank { "Memory" },
                        body = mem.text,
                        tags = "memory saved ${mem.tag}",
                        updatedAtMs = mem.createdAtMs
                    )
                )
            }
        }

        return docs
    }

    private fun parseWikiMarkdown(slug: String, raw: String): Pair<String, String> {
        val lines = raw.lines()
        val titleLine = lines.firstOrNull { it.trim().startsWith("title:") }?.substringAfter("title:")?.trim()
        val title = titleLine?.takeIf { it.isNotBlank() }
            ?: slug.replace('_', ' ').replaceFirstChar { it.uppercase() }
        val bodyLines = lines.filterNot { line ->
            line.trim() == "---" ||
                line.trim().startsWith("title:") ||
                line.trim().startsWith("level:") ||
                line.trim().startsWith("updated_ms:")
        }
        return title to bodyLines.joinToString("\n").trim()
    }

    private fun tokenize(query: String): List<String> =
        query.trim().lowercase().split(Regex("""[^a-z0-9\u0900-\u097F]+""")).filter { it.isNotBlank() }

    private fun scoreDoc(doc: Doc, tokens: List<String>, phrase: String): Int {
        if (tokens.isEmpty()) return 1
        val titleLower = doc.title.lowercase()
        val bodyLower = doc.body.lowercase()
        val tagsLower = doc.tags.lowercase()
        var score = 0
        var matchedTokens = 0
        for (token in tokens) {
            var tokenScore = 0
            if (titleLower.contains(token)) tokenScore += 6
            if (tagsLower.contains(token)) tokenScore += 3
            if (bodyLower.contains(token)) tokenScore += 2
            if (tokenScore > 0) matchedTokens++
            score += tokenScore
        }
        if (matchedTokens == 0) return 0
        // Strongly prefer docs matching all query tokens.
        if (matchedTokens == tokens.size) score += 6
        if (phrase.isNotBlank()) {
            if (titleLower.contains(phrase)) score += 8
            if (bodyLower.contains(phrase)) score += 4
        }
        return score
    }

    private fun snippetFor(doc: Doc, tokens: List<String>, phrase: String): String {
        val source = doc.body.trim().ifBlank { doc.title }.replace(Regex("""\s+"""), " ")
        if (source.length <= 160) return source
        val lower = source.lowercase()
        var at = if (phrase.isNotBlank()) lower.indexOf(phrase) else -1
        if (at < 0) {
            at = tokens.map { lower.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: -1
        }
        if (at < 0) return source.take(160).trimEnd() + "…"
        val start = (at - 55).coerceAtLeast(0)
        val end = (at + 110).coerceAtMost(source.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < source.length) "…" else ""
        return prefix + source.substring(start, end).trim() + suffix
    }

    /**
     * Live ranked search across all second-brain sources.
     * Empty query returns the most recently updated items across every category.
     */
    fun search(
        context: Context,
        query: String,
        limit: Int = 40,
        categories: Set<BrainCategory>? = null
    ): List<BrainHit> {
        val tokens = tokenize(query)
        val phrase = query.trim().lowercase()
        val docs = collectDocs(context).filter { categories == null || it.category in categories }
        val scored = docs.mapNotNull { doc ->
            val score = scoreDoc(doc, tokens, phrase)
            if (score <= 0) null
            else BrainHit(
                id = doc.id,
                category = doc.category,
                title = doc.title,
                snippet = snippetFor(doc, tokens, phrase),
                score = score,
                updatedAtMs = doc.updatedAtMs
            )
        }
        val ordered = if (tokens.isEmpty()) {
            scored.sortedWith(compareByDescending<BrainHit> { it.updatedAtMs }.thenBy { it.category.ordinal })
        } else {
            scored.sortedWith(
                compareByDescending<BrainHit> { it.score }
                    .thenByDescending { it.updatedAtMs }
            )
        }
        return ordered.take(limit.coerceIn(1, 200))
    }

    fun counts(context: Context): Map<BrainCategory, Int> {
        val map = BrainCategory.values().associateWith { 0 }.toMutableMap()
        runCatching {
            NotebookStore.list(context, limit = 200).forEach { e ->
                val cat = if (e.category.equals("todo", true)) BrainCategory.TODO else BrainCategory.NOTE
                map[cat] = (map[cat] ?: 0) + 1
            }
        }
        runCatching {
            val arr = LocalWikiStore.search(context, "", 100).optJSONArray("articles") ?: JSONArray()
            map[BrainCategory.WIKI] = arr.length()
        }
        runCatching {
            val f = learningLogFile(context)
            if (f.exists()) {
                map[BrainCategory.LEARNING_LOG] = f.readText().lines().count { it.trim().isNotEmpty() }
            }
        }
        runCatching {
            map[BrainCategory.MEMORY] = listMemories(context, MAX_MEMORIES).size
        }
        return map
    }
}
