package ai.antigem.data.companion

import ai.antigem.data.andee.brain.NotebookEntry
import ai.antigem.data.andee.brain.NotebookStore
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/** Content type of a copied clipboard snippet. */
enum class ClipboardContentKind(val label: String) {
    URL("Link"),
    STACK_TRACE("Error log"),
    CODE("Code"),
    JSON("JSON"),
    EMAIL("Email"),
    PHONE("Phone number"),
    HINDI_TEXT("Hindi text"),
    ENGLISH_TEXT("English text")
}

/** Smart actions suggested for a clipboard snippet. */
enum class ClipboardAction(val label: String) {
    SUMMARIZE("Summarize"),
    FIX_ERROR("Fix Error"),
    TRANSLATE("Translate"),
    SAVE_TO_NOTE("Save to Note"),
    CREATE_TASK("Create Task"),
    OPEN_URL("Open URL"),
    CALL("Call")
}

/** Result of analyzing clipboard text. Sensitive items never produce a card. */
data class SmartClipboardCard(
    val kind: ClipboardContentKind,
    val preview: String,
    val suggestedActions: List<ClipboardAction>,
    val text: String = ""
)

/** One recent smart clipboard action, persisted for the Companion Tools history. */
data class ClipboardHistoryItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val action: String,
    val kind: String,
    val preview: String,
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("action", action)
        .put("kind", kind)
        .put("preview", preview)
        .put("timestamp_ms", timestampMs)

    companion object {
        fun fromJson(o: JSONObject): ClipboardHistoryItem = ClipboardHistoryItem(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
            action = o.optString("action"),
            kind = o.optString("kind"),
            preview = o.optString("preview"),
            timestampMs = o.optLong("timestamp_ms", System.currentTimeMillis())
        )
    }
}

/**
 * Classifies copied text safely into links, errors, code, JSON, contacts or plain text and
 * suggests useful actions. Password / OTP / PIN-like snippets are always detected and ignored.
 */
object ClipboardSmartHelper {
    private const val PREFS_NAME = "companion_tools"
    private const val KEY_SMART_ENABLED = "clipboard_smart_enabled"
    private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    private const val MAX_HISTORY = 50
    private const val PREVIEW_CHARS = 140

    private val sensitiveRegex = Regex(
        """(?i)\b(?:password|passwd|pwd|passcode|pass\s*code|otp|one[\s-]?time(?:\s+password)?|verification\s+code|auth(?:entication)?\s+code|security\s+code|login\s+code|pin(?:\s+code)?|cvv|cvc|cvc2|card\s+number|credit\s+card|debit\s+card|net\s+banking|private\s+key|secret\s+key|api\s+key|access\s+token)\b"""
    )
    private val secretCodeRegex = Regex(
        """(?i)\b(?:otp|code|pin)\b[^\n]{0,24}\b\d{4,8}\b"""
    )
    private val whitespaceRegex = Regex("""\s+""")
    private val errorLineRegex = Regex(
        """(?im)^\s*(?:[A-Za-z_$][\w.$]*(?:Exception|Error)\b.*|.*\b(?:Exception|Error)\s*:.*|Traceback \(most recent call last\).*|Caused by:.*|FATAL EXCEPTION.*|at\s+[\w.$<>]+\([\w.$]+:\d+\).*)$"""
    )
    private val urlRegex = Regex("""^(?:https?://|ftp://|www\.)[^\s]+$""", RegexOption.IGNORE_CASE)
    private val bareDomainRegex = Regex(
        """^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+(?:com|in|org|net|io|ai|dev|app|co|me|tv|edu|gov|info|xyz|tech)(?:/[^\s]*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val emailRegex = Regex("""^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$""")
    private val phoneRegex = Regex("""^\+?[0-9][0-9\s\-().]{5,18}$""")
    private val codeLineRegex = Regex(
        """^\s*(?:import\s+[\w.*]+;?|package\s+[\w.]+;?|fun\s+\w+\s*\(|def\s+\w+\s*\(|function\s+\w*\s*\(|class\s+\w+|interface\s+\w+|enum\s+\w+|public\s+|private\s+|#include\s*[<"]|from\s+[\w.]+\s+import\b|using\s+[\w.]+\s*;|const\s+\w+\s*=|let\s+\w+\s*=|val\s+\w+\s*[:=]|var\s+\w+\s*[:=]|(?:if|for|while)\s*\(.*\)\s*\{)"""
    )
    private val htmlTagRegex = Regex("""</?[a-zA-Z][\w:-]*(?:\s+[^>]*)?>""")

    fun isSmartEnabled(context: Context): Boolean = context
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getBoolean(KEY_SMART_ENABLED, true)

    fun setSmartEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SMART_ENABLED, enabled)
            .apply()
    }

    /** True when the text looks like a password, OTP, PIN, card or key. Never surface such text. */
    fun isSensitive(raw: String?): Boolean {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return false
        if (sensitiveRegex.containsMatchIn(text)) return true
        if (secretCodeRegex.containsMatchIn(text)) return true
        if (text.contains("-----BEGIN") && text.contains("PRIVATE KEY")) return true
        return false
    }

    /** True when Android 13+ marked the current clip as sensitive. */
    fun clipboardFlaggedSensitive(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip
            val desc = clip?.description
            desc?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
        }.getOrDefault(false)
    }

    /**
     * Reads the current clipboard text, returning null for empty, OS-flagged sensitive or
     * password/OTP-like clips. Safe to display or store without an extra check.
     */
    fun readClipboardText(context: Context): String? {
        val raw = readRawClipboardText(context) ?: return null
        return raw.takeUnless { isSensitive(it) }
    }

    /** True when the current clipboard is flagged sensitive or looks like a password/OTP. */
    fun currentClipboardSensitive(context: Context): Boolean {
        if (clipboardFlaggedSensitive(context)) return true
        val raw = readRawClipboardText(context) ?: return false
        return isSensitive(raw)
    }

    private fun readRawClipboardText(context: Context): String? {
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip
            if (clip == null || clip.itemCount <= 0) {
                null
            } else {
                val desc = clip.description
                val flagged = desc?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
                if (flagged) null
                else clip.getItemAt(0).coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    /** Analyzes the current clipboard; returns null when empty or sensitive. */
    fun analyze(context: Context): SmartClipboardCard? {
        val text = readClipboardText(context) ?: return null
        return analyzeText(text)
    }

    /** Classifies raw text; returns null for empty or sensitive content. */
    fun analyzeText(raw: String?): SmartClipboardCard? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (isSensitive(text)) return null
        val kind = classify(text)
        return SmartClipboardCard(
            kind = kind,
            preview = buildPreview(text, kind),
            suggestedActions = actionsFor(kind),
            text = text
        )
    }

    fun saveToNote(context: Context, card: SmartClipboardCard): NotebookEntry {
        val title = noteTitle(card)
        return NotebookStore.add(
            context,
            "note",
            title,
            card.text.ifBlank { card.preview },
            listOf("clipboard", card.kind.name.lowercase(Locale.ROOT))
        )
    }

    fun createTask(context: Context, card: SmartClipboardCard): NotebookEntry {
        val title = noteTitle(card)
        return NotebookStore.add(
            context,
            "todo",
            title,
            card.text.ifBlank { card.preview },
            listOf("clipboard", "task")
        )
    }

    /** Opens the dialer with the number prefilled (no CALL_PHONE permission needed). */
    fun dial(context: Context, rawNumber: String): Boolean {
        val cleaned = rawNumber.trim()
        if (cleaned.isEmpty()) return false
        return runCatching {
            val number = cleaned.replace(" ", "").replace("-", "").replace("(", "").replace(")", "")
            val uri = Uri.fromParts("tel", number, null)
            val intent = Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun recordAction(context: Context, card: SmartClipboardCard, action: ClipboardAction) {
        recordAction(context, card.kind.label, card.preview, action.label)
    }

    @Synchronized
    fun recordAction(context: Context, kindLabel: String, preview: String, actionLabel: String) {
        val item = ClipboardHistoryItem(
            action = actionLabel,
            kind = kindLabel,
            preview = preview.take(120)
        )
        val next = (listOf(item) + loadHistory(context)).take(MAX_HISTORY)
        saveHistory(context, next)
    }

    @Synchronized
    fun history(context: Context, limit: Int = 30): List<ClipboardHistoryItem> =
        loadHistory(context).take(limit.coerceIn(1, MAX_HISTORY))

    @Synchronized
    fun clearHistory(context: Context) {
        runCatching { historyFile(context).delete() }
    }

    private fun classify(text: String): ClipboardContentKind {
        if (isJson(text)) return ClipboardContentKind.JSON
        if (isStacktrace(text)) return ClipboardContentKind.STACK_TRACE
        if (isUrl(text)) return ClipboardContentKind.URL
        if (emailRegex.matches(text)) return ClipboardContentKind.EMAIL
        if (isPhone(text)) return ClipboardContentKind.PHONE
        if (isCode(text)) return ClipboardContentKind.CODE
        if (text.any { it in '\u0900'..'\u097F' }) return ClipboardContentKind.HINDI_TEXT
        return ClipboardContentKind.ENGLISH_TEXT
    }

    private fun isJson(text: String): Boolean {
        if (text.length < 2) return false
        return when (text.first()) {
            '{' -> runCatching { JSONObject(text) }.isSuccess
            '[' -> runCatching { JSONArray(text) }.isSuccess
            else -> false
        }
    }

    private fun isStacktrace(text: String): Boolean = errorLineRegex.containsMatchIn(text)

    private fun isUrl(text: String): Boolean =
        urlRegex.matches(text) || bareDomainRegex.matches(text)

    private fun isPhone(text: String): Boolean {
        if (!phoneRegex.matches(text)) return false
        val digits = text.count { it.isDigit() }
        return digits in 7..15
    }

    private fun isCode(text: String): Boolean {
        if (text.contains("```")) return true
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return false
        if (lines.any { codeLineRegex.containsMatchIn(it) }) return true
        val hasBraces = text.contains('{') && text.contains('}')
        val hasSemi = text.contains(';')
        val hasArrow = text.contains("=>") || text.contains("->")
        val hasParen = text.contains('(') && text.contains(')')
        if (hasBraces && (hasSemi || hasArrow || hasParen || lines.size >= 2)) return true
        if (hasSemi && lines.size >= 2) return true
        if (htmlTagRegex.containsMatchIn(text) && (text.contains("</") || text.contains("/>"))) return true
        return false
    }

    private fun actionsFor(kind: ClipboardContentKind): List<ClipboardAction> = when (kind) {
        ClipboardContentKind.URL -> listOf(
            ClipboardAction.SUMMARIZE,
            ClipboardAction.SAVE_TO_NOTE,
            ClipboardAction.OPEN_URL,
            ClipboardAction.CREATE_TASK
        )
        ClipboardContentKind.STACK_TRACE -> listOf(
            ClipboardAction.FIX_ERROR,
            ClipboardAction.SUMMARIZE,
            ClipboardAction.SAVE_TO_NOTE,
            ClipboardAction.CREATE_TASK
        )
        ClipboardContentKind.CODE -> listOf(
            ClipboardAction.SUMMARIZE,
            ClipboardAction.SAVE_TO_NOTE,
            ClipboardAction.CREATE_TASK
        )
        ClipboardContentKind.JSON -> listOf(
            ClipboardAction.SUMMARIZE,
            ClipboardAction.SAVE_TO_NOTE
        )
        ClipboardContentKind.EMAIL -> listOf(
            ClipboardAction.SAVE_TO_NOTE,
            ClipboardAction.CREATE_TASK
        )
        ClipboardContentKind.PHONE -> listOf(
            ClipboardAction.CALL,
            ClipboardAction.SAVE_TO_NOTE,
            ClipboardAction.CREATE_TASK
        )
        ClipboardContentKind.HINDI_TEXT -> listOf(
            ClipboardAction.SUMMARIZE,
            ClipboardAction.TRANSLATE,
            ClipboardAction.SAVE_TO_NOTE,
            ClipboardAction.CREATE_TASK
        )
        ClipboardContentKind.ENGLISH_TEXT -> listOf(
            ClipboardAction.SUMMARIZE,
            ClipboardAction.TRANSLATE,
            ClipboardAction.SAVE_TO_NOTE,
            ClipboardAction.CREATE_TASK
        )
    }

    private fun buildPreview(text: String, kind: ClipboardContentKind): String {
        val source = if (kind == ClipboardContentKind.STACK_TRACE) {
            text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        } else {
            text.replace(whitespaceRegex, " ").trim()
        }
        return if (source.length <= PREVIEW_CHARS) source
        else source.take(PREVIEW_CHARS - 1).trimEnd() + "…"
    }

    private fun noteTitle(card: SmartClipboardCard): String {
        val line = card.text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
            ?: card.preview.ifBlank { "Clipboard item" }
        val short = if (line.length <= 60) line else line.take(59).trimEnd() + "…"
        return short.ifBlank { "Clipboard ${card.kind.label}" }
    }

    private fun historyFile(context: Context): File =
        File(context.filesDir, "companion/clipboard_history.json").apply { parentFile?.mkdirs() }

    private fun loadHistory(context: Context): List<ClipboardHistoryItem> {
        val file = historyFile(context)
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { ClipboardHistoryItem.fromJson(it) }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveHistory(context: Context, items: List<ClipboardHistoryItem>) {
        runCatching {
            val arr = JSONArray()
            items.forEach { arr.put(it.toJson()) }
            historyFile(context).writeText(arr.toString(2))
        }
    }
}
