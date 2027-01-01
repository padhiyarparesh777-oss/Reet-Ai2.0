package ai.antigem.data.companion

import ai.antigem.data.andee.brain.NotebookStore
import ai.antigem.data.andee.brain.SceneStore
import ai.antigem.data.andee.device.DeviceCommsTools
import android.content.Context
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/** Action a voice macro performs. */
enum class MacroActionType(val label: String) {
    RUN_SCENE("Run Scene"),
    OPEN_URL("Open URL"),
    LAUNCH_APP("Launch App"),
    SPEAK_BRIEFING("Speak Briefing"),
    SAVE_NOTE("Save Note"),
    CUSTOM_PROMPT("Custom Prompt"),
    SHOW_TOAST("Show Toast")
}

/** A custom voice shortcut mapping a spoken phrase (and aliases) to an action. */
data class VoiceMacro(
    val id: String = UUID.randomUUID().toString().take(8),
    val phrase: String,
    val aliases: List<String> = emptyList(),
    val actionType: MacroActionType = MacroActionType.SHOW_TOAST,
    val actionValue: String = "",
    val description: String = "",
    val enabled: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("phrase", phrase)
        .put("aliases", JSONArray(aliases))
        .put("action_type", actionType.name)
        .put("action_value", actionValue)
        .put("description", description)
        .put("enabled", enabled)

    companion object {
        fun fromJson(o: JSONObject): VoiceMacro {
            val aliasArr = o.optJSONArray("aliases") ?: JSONArray()
            val typeName = o.optString("action_type", MacroActionType.SHOW_TOAST.name)
            val type = runCatching { MacroActionType.valueOf(typeName) }
                .getOrDefault(MacroActionType.SHOW_TOAST)
            return VoiceMacro(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
                phrase = o.optString("phrase"),
                aliases = (0 until aliasArr.length()).mapNotNull { i ->
                    aliasArr.optString(i).takeIf { it.isNotBlank() }
                },
                actionType = type,
                actionValue = o.optString("action_value"),
                description = o.optString("description"),
                enabled = o.optBoolean("enabled", true)
            )
        }
    }
}

/** Result of running a macro; the integrator can speak [speakText] or forward [prompt] to the AI. */
data class MacroRunResult(
    val ok: Boolean,
    val message: String,
    val speakText: String? = null,
    val prompt: String? = null
)

/**
 * Persistent store for custom Hinglish voice macros in `companion/macros.json`.
 * Ships with defaults ("editing shuru", "raat mode", "subah ka plan", "battery batao",
 * "scan karo", "meeting shuru") and matches spoken utterances against phrases + aliases.
 */
object VoiceMacroStore {

    private val whitespaceRegex = Regex("""\s+""")
    private val punctuationRegex = Regex("""[^\p{L}\p{N}\s]+""")

    private fun macrosFile(context: Context): File =
        File(context.filesDir, "companion/macros.json").apply { parentFile?.mkdirs() }

    fun defaultMacros(): List<VoiceMacro> = listOf(
        VoiceMacro(
            id = "editing_shuru",
            phrase = "editing shuru",
            aliases = listOf("edit shuru", "editing start", "editing mode"),
            actionType = MacroActionType.RUN_SCENE,
            actionValue = "coding",
            description = "Coding scene on karta hai"
        ),
        VoiceMacro(
            id = "raat_mode",
            phrase = "raat mode",
            aliases = listOf("sleep mode", "raat ho gayi", "good night"),
            actionType = MacroActionType.RUN_SCENE,
            actionValue = "sleep",
            description = "Dim aur silent night scene"
        ),
        VoiceMacro(
            id = "subah_plan",
            phrase = "subah ka plan",
            aliases = listOf("morning plan", "aaj ka plan", "subah briefing"),
            actionType = MacroActionType.SPEAK_BRIEFING,
            actionValue = "morning",
            description = "Morning briefing sunata hai"
        ),
        VoiceMacro(
            id = "battery_batao",
            phrase = "battery batao",
            aliases = listOf("battery status", "battery kitni hai"),
            actionType = MacroActionType.CUSTOM_PROMPT,
            actionValue = "Meri battery kitni hai aur charging chal rahi hai? Short mein batao.",
            description = "Battery status ka short jawab"
        ),
        VoiceMacro(
            id = "scan_karo",
            phrase = "scan karo",
            aliases = listOf("qr scan", "code scan", "scanner kholo"),
            actionType = MacroActionType.CUSTOM_PROMPT,
            actionValue = "QR ya barcode scan karo.",
            description = "QR / barcode scanner chalata hai"
        ),
        VoiceMacro(
            id = "meeting_shuru",
            phrase = "meeting shuru",
            aliases = listOf("meeting start", "meeting mode"),
            actionType = MacroActionType.RUN_SCENE,
            actionValue = "meeting",
            description = "Quiet meeting scene on karta hai"
        )
    )

    @Synchronized
    fun list(context: Context): List<VoiceMacro> {
        val file = macrosFile(context)
        if (!file.exists()) return defaultMacros()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { VoiceMacro.fromJson(it) }
            }
        }.getOrElse { defaultMacros() }
    }

    @Synchronized
    fun save(context: Context, macro: VoiceMacro): VoiceMacro {
        val clean = macro.copy(
            phrase = macro.phrase.trim(),
            aliases = macro.aliases
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase(Locale.ROOT) },
            actionValue = macro.actionValue.trim(),
            description = macro.description.trim()
        )
        val current = list(context).toMutableList()
        val index = current.indexOfFirst { it.id == clean.id }
        if (index >= 0) current[index] = clean else current.add(clean)
        writeAll(context, current)
        return clean
    }

    @Synchronized
    fun delete(context: Context, idOrPhrase: String): Boolean {
        val query = idOrPhrase.trim()
        if (query.isEmpty()) return false
        val current = list(context)
        val next = current.filterNot { it.id == query || it.phrase.equals(query, ignoreCase = true) }
        if (next.size == current.size) return false
        writeAll(context, next)
        return true
    }

    @Synchronized
    fun resetDefaults(context: Context) {
        writeAll(context, defaultMacros())
    }

    private fun writeAll(context: Context, macros: List<VoiceMacro>) {
        runCatching {
            val arr = JSONArray()
            macros.forEach { arr.put(it.toJson()) }
            macrosFile(context).writeText(arr.toString(2))
        }
    }

    fun matchMacro(context: Context, utterance: String): VoiceMacro? =
        matchMacro(utterance, list(context))

    fun matchMacro(utterance: String, macros: List<VoiceMacro>): VoiceMacro? {
        val normalized = normalize(utterance)
        if (normalized.isEmpty()) return null
        var best: VoiceMacro? = null
        var bestScore = 0
        for (macro in macros) {
            if (!macro.enabled) continue
            val phrases = listOf(macro.phrase) + macro.aliases
            for (raw in phrases) {
                val phrase = normalize(raw)
                if (phrase.isEmpty()) continue
                val exact = normalized == phrase
                val contained = phrase.length >= 3 && containsPhrase(normalized, phrase)
                if (!exact && !contained) continue
                val score = (if (exact) 10_000 else 0) + phrase.length
                if (score > bestScore) {
                    bestScore = score
                    best = macro
                }
            }
        }
        return best
    }

    /** Runs a matched macro using the local Andee tools. */
    fun executeMacro(context: Context, macro: VoiceMacro): MacroRunResult {
        if (!macro.enabled) return MacroRunResult(false, "Macro '${macro.phrase}' off hai.")
        return when (macro.actionType) {
            MacroActionType.RUN_SCENE -> {
                val result = SceneStore.enter(context, macro.actionValue)
                if (result.optBoolean("ok")) {
                    MacroRunResult(true, "Scene '${result.optString("active_scene")}' on kar diya, Tittu!")
                } else {
                    MacroRunResult(false, result.optString("error", "Scene change nahi hua."))
                }
            }
            MacroActionType.OPEN_URL -> {
                val result = DeviceCommsTools.openUrl(context, macro.actionValue)
                if (result.optBoolean("ok")) {
                    MacroRunResult(true, "Link khol rahi hoon: ${result.optString("url")}")
                } else {
                    MacroRunResult(false, result.optString("error", "URL open nahi hua."))
                }
            }
            MacroActionType.LAUNCH_APP -> {
                val result = DeviceCommsTools.launchApp(context, macro.actionValue)
                if (result.optBoolean("ok")) {
                    MacroRunResult(true, "${result.optString("label", macro.actionValue)} khol rahi hoon.")
                } else {
                    MacroRunResult(false, result.optString("error", "App open nahi hua."))
                }
            }
            MacroActionType.SPEAK_BRIEFING -> {
                val isNight = macro.actionValue.contains("night", ignoreCase = true) ||
                    macro.actionValue.contains("raat", ignoreCase = true)
                val text = if (isNight) {
                    DailyBriefingBuilder.buildNight(context)
                } else {
                    DailyBriefingBuilder.buildMorning(context)
                }
                MacroRunResult(true, "Briefing ready hai, suno Tittu.", speakText = text)
            }
            MacroActionType.SAVE_NOTE -> {
                val content = macro.actionValue.trim().ifBlank { macro.phrase }
                val entry = NotebookStore.add(
                    context,
                    "note",
                    content.take(60),
                    content,
                    listOf("macro", macro.phrase)
                )
                MacroRunResult(true, "Note save kar diya [${entry.id}]: ${entry.title}")
            }
            MacroActionType.CUSTOM_PROMPT -> {
                val prompt = macro.actionValue.trim().ifBlank { macro.phrase }
                MacroRunResult(true, "Prompt taiyar hai: $prompt", prompt = prompt)
            }
            MacroActionType.SHOW_TOAST -> {
                val message = macro.actionValue.trim().ifBlank { macro.phrase }
                runCatching { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
                MacroRunResult(true, message)
            }
        }
    }

    private fun normalize(raw: String): String = raw
        .lowercase(Locale.ROOT)
        .replace(punctuationRegex, " ")
        .replace(whitespaceRegex, " ")
        .trim()

    private fun containsPhrase(text: String, phrase: String): Boolean =
        text == phrase ||
            text.startsWith("$phrase ") ||
            text.endsWith(" $phrase") ||
            text.contains(" $phrase ")
}
