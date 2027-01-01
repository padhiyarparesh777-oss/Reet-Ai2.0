package ai.antigem.data.andee.brain

import android.content.Context
import java.util.Locale

/**
 * Phase 4 voice/text command router: Notebook/Todo, Local Wiki, Scenes, Cron Reminders, Stage Cards.
 */
object Phase4CommandRouter {

    fun tryHandle(context: Context, raw: String): String? {
        val text = raw.trim()
        val t = text.lowercase(Locale.ROOT)
        if (t.isEmpty()) return null

        // Notebook / Todo
        Regex("""^(?:add\s+note|note\s+add|note\s+likho)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val e = NotebookStore.add(context, "note", m.groupValues[1])
            return "Note save kar diya [${e.id}]: ${e.title}"
        }
        Regex("""^(?:add\s+todo|todo\s+add|task\s+add)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val e = NotebookStore.add(context, "todo", m.groupValues[1])
            return "Todo add kar diya [${e.id}]: ${e.title}"
        }
        if (Regex("""^(?:list\s+notes?|my\s+notes?|notes?\s+dikhao)$""").matches(t)) {
            val list = NotebookStore.list(context, "note", limit = 8)
            return if (list.isEmpty()) "Abhi koi note save nahi hai."
            else "Notes:\n" + list.joinToString("\n") { "[${it.id}] ${it.title}" }
        }
        if (Regex("""^(?:list\s+todos?|my\s+todos?|todos?\s+dikhao)$""").matches(t)) {
            val list = NotebookStore.list(context, "todo", limit = 8)
            return if (list.isEmpty()) "Abhi koi todo nahi hai."
            else "Todos:\n" + list.joinToString("\n") { "${if (it.done) "✓" else "○"} [${it.id}] ${it.title}" }
        }
        Regex("""^(?:done\s+todo|complete\s+todo)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            return if (NotebookStore.markDone(context, m.groupValues[1])) "Todo complete mark kar diya!"
            else "Wo todo nahi mila."
        }

        // Wiki
        Regex("""^wiki\s+search\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val arr = LocalWikiStore.search(context, m.groupValues[1], 5).optJSONArray("articles")
            if (arr == null || arr.length() == 0) return "Wiki mein koi match nahi mila."
            val lines = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                "${o.optString("slug")}: ${o.optString("snippet")}"
            }
            return "Wiki results:\n" + lines.joinToString("\n")
        }

        // Scenes
        Regex("""^(?:enter\s+scene|scene\s+on|mode\s+on)\s+([a-zA-Z0-9_-]+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val r = SceneStore.enter(context, m.groupValues[1])
            return if (r.optBoolean("ok")) "Scene '${r.optString("active_scene")}' activate kar diya!"
            else "Scene error: ${r.optString("error")}"
        }
        if (Regex("""^(?:exit\s+scene|scene\s+off)$""").matches(t)) {
            val r = SceneStore.exit()
            return "Scene '${r.optString("exited", "none")}' exit kar diya."
        }
        if (Regex("""^(?:list\s+scenes?|scene\s+list)$""").matches(t)) {
            val scenes = SceneStore.list(context)
            return "Scenes (active=${SceneStore.activeScene.value ?: "none"}): " + scenes.joinToString(", ") { it.name }
        }

        // Reminders (CronScheduler): "remind me in 15 min to drink water"
        Regex("""^remind\s+(?:me\s+)?in\s+(\d+)\s*(min|mins|minute|minutes|hr|hrs|hour|hours)\s+(?:to\s+)?(.+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val num = m.groupValues[1].toLongOrNull() ?: 5L
            val unit = m.groupValues[2].lowercase()
            val mins = if (unit.startsWith("h")) num * 60L else num
            val rem = CronScheduler.scheduleInMinutes(context, m.groupValues[3], mins)
            return "Reminder set [${rem.id}] ($mins min baad): ${rem.text}"
        }
        if (Regex("""^(?:list\s+reminders?|my\s+reminders?)$""").matches(t)) {
            val list = CronScheduler.list(context)
            return if (list.isEmpty()) "Koi scheduled reminder nahi hai."
            else "Reminders:\n" + list.joinToString("\n") { "[${it.id}] ${it.text}" }
        }

        // Stage cards
        if (Regex("""^(?:list\s+cards?|stage\s+cards?)$""").matches(t)) {
            val arr = StageCardStore.listJson(context, 8).optJSONArray("cards")
            if (arr == null || arr.length() == 0) return "Abhi koi saved stage card nahi hai."
            return "Stage cards: " + (0 until arr.length()).joinToString(", ") { arr.getJSONObject(it).optString("title") }
        }

        return null
    }
}
