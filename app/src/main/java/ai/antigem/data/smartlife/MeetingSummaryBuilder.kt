package ai.antigem.data.smartlife

import ai.antigem.data.andee.brain.NotebookEntry
import ai.antigem.data.andee.brain.NotebookStore
import ai.antigem.data.andee.voice.MeetingRecorder
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Metadata for one saved meeting recording from MeetingRecorder. */
data class MeetingRecording(
    val title: String,
    val file: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val durationSec: Long,
    val sizeBytes: Long,
    val note: String
) {
    fun durationLabel(): String = MeetingSummaryBuilder.formatDuration(durationSec)

    fun dateLabel(): String = if (startedAtMs > 0L) {
        SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(startedAtMs))
    } else ""
}

data class ActionItem(
    val text: String,
    val dueHint: String = "",
    val owner: String = ""
)

data class MeetingSummary(
    val recording: MeetingRecording,
    val transcript: String,
    val summary: String,
    val keyPoints: List<String>,
    val actionItems: List<ActionItem>,
    val participants: List<String>,
    val generatedAtMs: Long = System.currentTimeMillis()
) {
    fun toMarkdown(): String = buildString {
        appendLine("# Meeting: ${recording.title}")
        if (recording.startedAtMs > 0L) appendLine("- Date: ${recording.dateLabel()}")
        appendLine("- Duration: ${recording.durationLabel()}")
        if (recording.file.isNotBlank()) appendLine("- File: ${recording.file}")
        if (participants.isNotEmpty()) appendLine("- Participants: ${participants.joinToString(", ")}")
        appendLine()
        appendLine("## Summary")
        appendLine(summary)
        appendLine()
        appendLine("## Key Points")
        if (keyPoints.isEmpty()) appendLine("- (none)")
        keyPoints.forEach { appendLine("- $it") }
        appendLine()
        appendLine("## Action Items")
        if (actionItems.isEmpty()) {
            appendLine("- (none detected)")
        } else {
            actionItems.forEach { item ->
                val meta = buildList {
                    if (item.owner.isNotBlank()) add("owner: ${item.owner}")
                    if (item.dueHint.isNotBlank()) add("due: ${item.dueHint}")
                }.joinToString(", ")
                appendLine("- [ ] ${item.text}${if (meta.isBlank()) "" else " ($meta)"}")
            }
        }
        if (transcript.isNotBlank()) {
            appendLine()
            appendLine("## Transcript")
            appendLine(transcript.trim())
        }
    }
}

/**
 * Smart Life Module 2: Meeting Summary Builder.
 * Reads MeetingRecorder metadata, accepts optional transcript text, and builds structured summaries,
 * key bullets and heuristic action items (TODO / deadline regex). Can 1-tap save to NotebookStore
 * or hand off an action item to the Calendar app through a safe intent helper.
 */
object MeetingSummaryBuilder {
    private val actionCue = Regex(
        """\b(todo|to-do|action item|action:|follow[- ]?up|need to|needs to|have to|must|should|will|going to|plan to|remember to|don'?t forget|assign(?:ed)? to|take care of|send|share|prepare|finish|complete|review|schedule|book a|call|email|reply|submit|update|fix)\b""",
        RegexOption.IGNORE_CASE
    )

    private val explicitTodoPrefix = Regex(
        """^\s*(?:[-*•]\s*)?(?:todo|to-do|action item|action|task)\s*[:\-]\s*""",
        RegexOption.IGNORE_CASE
    )

    private val duePattern = Regex(
        """\b(?:by\s+)?(today|tonight|tomorrow|day after tomorrow|next week|this week|this weekend|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b|\b(?:by\s+)?(\d{1,2}[/-]\d{1,2}(?:[/-]\d{2,4})?)\b|\b(?:at\s+)?(\d{1,2}(?::\d{2})?\s?(?:am|pm))\b|\b(?:by\s+)?(\d{1,2}:\d{2})\b""",
        RegexOption.IGNORE_CASE
    )

    private val ownerPattern = Regex(
        """(?:\bassign(?:ed)?\s+to\s+|\bowner\s*[:\-]\s*)([A-Z][a-zA-Z]{1,20})\b"""
    )

    private val speakerPattern = Regex("""^\s*([A-Z][a-zA-Z .]{1,28}):\s+(.+)$""")

    private val greetingOnly = Regex(
        """^(hi|hello|hey|namaste|good morning|good afternoon|good evening|thanks|thank you|okay|ok|bye)[\s!,.?]*$""",
        RegexOption.IGNORE_CASE
    )

    fun listRecordings(context: Context, limit: Int = 20): List<MeetingRecording> {
        val json = runCatching { MeetingRecorder.listJson(context, limit) }.getOrNull() ?: return emptyList()
        val arr = json.optJSONArray("meetings") ?: return emptyList()
        val out = ArrayList<MeetingRecording>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                MeetingRecording(
                    title = o.optString("title").ifBlank { "Meeting" },
                    file = o.optString("file"),
                    startedAtMs = o.optLong("started_at_ms", 0L),
                    endedAtMs = o.optLong("ended_at_ms", 0L),
                    durationSec = o.optLong("duration_sec", 0L),
                    sizeBytes = o.optLong("size_bytes", 0L),
                    note = o.optString("note")
                )
            )
        }
        return out
    }

    /** Builds a structured summary for the newest (or given index) recording + optional transcript. */
    fun buildSummary(
        context: Context,
        meetingIndex: Int = 0,
        transcriptOverride: String = ""
    ): MeetingSummary? {
        val rec = listRecordings(context).getOrNull(meetingIndex) ?: return null
        return buildSummary(rec, transcriptOverride)
    }

    fun buildSummary(recording: MeetingRecording, transcriptOverride: String = ""): MeetingSummary {
        val transcript = transcriptOverride.trim().ifBlank { recording.note.trim() }
        val participants = extractParticipants(transcript)
        val clauses = splitClauses(transcript)
        val actionItems = extractActionItems(clauses)
        val actionTexts = actionItems.map { it.text.lowercase() }.toSet()

        val keyPoints = clauses
            .map { it.text.trim() }
            .filter { it.length >= 12 && !greetingOnly.matches(it) }
            .filter { c -> actionTexts.none { a -> c.lowercase().contains(a.take(24)) && a.length > 18 } }
            .distinctBy { it.lowercase().take(80) }
            .take(6)

        val summary = buildString {
            append("${recording.title} · ${recording.durationLabel()}")
            if (recording.startedAtMs > 0L) append(" · ${recording.dateLabel()}")
            append(". ")
            when {
                transcript.isBlank() -> {
                    append("No transcript provided yet — summary built from recording metadata")
                    if (recording.note.isNotBlank()) append(" and the attached note")
                    append(". Add or paste a transcript to extract key points and action items.")
                }
                else -> {
                    val lead = clauses.map { it.text.trim() }
                        .firstOrNull { it.length >= 16 && !greetingOnly.matches(it) }
                        ?: clauses.firstOrNull()?.text?.trim().orEmpty()
                    if (lead.isNotBlank()) append("Overview: ${lead.take(220)}. ")
                    append("${keyPoints.size} key point${if (keyPoints.size == 1) "" else "s"}, ")
                    append("${actionItems.size} action item${if (actionItems.size == 1) "" else "s"} detected")
                    if (participants.isNotEmpty()) append(" · participants: ${participants.joinToString(", ")}")
                    append(".")
                }
            }
        }

        return MeetingSummary(
            recording = recording,
            transcript = transcript,
            summary = summary,
            keyPoints = keyPoints,
            actionItems = actionItems,
            participants = participants
        )
    }

    private data class Clause(val text: String, val speaker: String)

    private fun splitClauses(transcript: String): List<Clause> {
        if (transcript.isBlank()) return emptyList()
        val out = mutableListOf<Clause>()
        transcript.lines().forEach { rawLine ->
            val line = rawLine.trim().trimStart('-', '*', '•', ' ').trim()
            if (line.isEmpty()) return@forEach
            var speaker = ""
            var content = line
            speakerPattern.matchEntire(line)?.let { m ->
                speaker = m.groupValues[1].trim()
                content = m.groupValues[2].trim()
            }
            // Split long lines into sentences, but keep short bullet lines intact.
            val parts = if (content.length > 140) {
                content.split(Regex("""(?<=[.!?])\s+(?=[A-Z0-9"])"""))
            } else listOf(content)
            parts.forEach { part ->
                val clean = part.trim().trim('-', '•', '*').trim()
                if (clean.isNotEmpty()) out.add(Clause(clean, speaker))
            }
        }
        return out
    }

    private fun extractParticipants(transcript: String): List<String> {
        if (transcript.isBlank()) return emptyList()
        val names = linkedSetOf<String>()
        transcript.lines().forEach { line ->
            speakerPattern.matchEntire(line.trim())?.let { m ->
                val name = m.groupValues[1].trim()
                if (name.length in 2..24) names.add(name)
            }
        }
        return names.take(8)
    }

    private fun extractActionItems(clauses: List<Clause>): List<ActionItem> {
        if (clauses.isEmpty()) return emptyList()
        val items = mutableListOf<ActionItem>()
        clauses.forEach { clause ->
            val raw = clause.text.trim()
            if (greetingOnly.matches(raw)) return@forEach
            val explicit = explicitTodoPrefix.containsMatchIn(raw)
            val hasCue = actionCue.containsMatchIn(raw)
            if (!explicit && !hasCue) return@forEach
            val cleaned = raw.replace(explicitTodoPrefix, "").trim().trim('-', '•', '*').trim()
            if (cleaned.length < 4) return@forEach
            val due = duePattern.findAll(cleaned).map { it.value.trim() }.distinct().joinToString(", ")
            val owner = ownerPattern.find(cleaned)?.groupValues?.getOrNull(1)
                ?: clause.speaker.takeIf { explicit && it.isNotBlank() }
                ?: ""
            items.add(
                ActionItem(
                    text = cleaned.take(180),
                    dueHint = due.take(60),
                    owner = owner.take(24)
                )
            )
        }
        return items
            .distinctBy { it.text.lowercase().take(70) }
            .take(10)
    }

    /**
     * 1-tap save: stores the full summary as a Notebook note and (optionally) each action item as a
     * Notebook todo. Returns the created summary note entry.
     */
    fun saveToNotebook(
        context: Context,
        summary: MeetingSummary,
        saveActionItems: Boolean = true
    ): NotebookEntry {
        val title = "Meeting: ${summary.recording.title}"
        val markdown = summary.toMarkdown()
        val note = NotebookStore.add(
            context = context,
            category = "note",
            title = title,
            content = markdown,
            tags = listOf("meeting", "summary", "smartlife")
        )
        if (saveActionItems) {
            summary.actionItems.forEach { item ->
                val meta = buildList {
                    if (item.owner.isNotBlank()) add("Owner: ${item.owner}")
                    if (item.dueHint.isNotBlank()) add("Due: ${item.dueHint}")
                }.joinToString(" · ")
                NotebookStore.add(
                    context = context,
                    category = "todo",
                    title = item.text.take(120),
                    content = "From meeting: ${summary.recording.title}${if (meta.isBlank()) "" else "\n$meta"}",
                    tags = listOf("meeting", "action")
                )
            }
        }
        return note
    }

    /** 1-tap save of a single action item into NotebookStore as a todo. */
    fun saveActionItemToNotebook(
        context: Context,
        meetingTitle: String,
        item: ActionItem
    ): NotebookEntry {
        val meta = buildList {
            if (item.owner.isNotBlank()) add("Owner: ${item.owner}")
            if (item.dueHint.isNotBlank()) add("Due: ${item.dueHint}")
        }.joinToString(" · ")
        return NotebookStore.add(
            context = context,
            category = "todo",
            title = item.text.take(120),
            content = "From meeting: $meetingTitle${if (meta.isBlank()) "" else "\n$meta"}",
            tags = listOf("meeting", "action")
        )
    }

    /**
     * Safe calendar hand-off: builds an ACTION_INSERT intent prefilled with this action item.
     * Uses the due hint when parseable; otherwise schedules tomorrow 10:00–10:30 local time.
     */
    fun calendarIntent(
        context: Context,
        item: ActionItem,
        meetingTitle: String = ""
    ): Intent {
        val begin = parseDueMillis(item.dueHint)
        val end = begin + 30 * 60_000L
        val description = buildString {
            append(item.text)
            if (item.owner.isNotBlank()) append("\nOwner: ${item.owner}")
            if (item.dueHint.isNotBlank()) append("\nDue hint: ${item.dueHint}")
            if (meetingTitle.isNotBlank()) append("\nFrom meeting: $meetingTitle")
            append("\n\nAdded from Reet Smart Life")
        }
        return Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
            putExtra(CalendarContract.Events.TITLE, item.text.take(100))
            putExtra(CalendarContract.Events.DESCRIPTION, description)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /** Launches the Calendar app's pre-filled insert screen. Returns false if no Calendar app handled it. */
    fun openCalendarForAction(
        context: Context,
        item: ActionItem,
        meetingTitle: String = ""
    ): Boolean = runCatching {
        context.startActivity(calendarIntent(context, item, meetingTitle))
        true
    }.getOrDefault(false)

    internal fun parseDueMillis(dueHint: String): Long {
        val hint = dueHint.trim().lowercase()
        val base = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 10)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val cal = Calendar.getInstance().apply { timeInMillis = base.timeInMillis }

        // 1. Explicit date like dd/MM or dd-MM or dd/MM/yyyy.
        val dateMatch = Regex("""\b(\d{1,2})[/-](\d{1,2})(?:[/-](\d{2,4}))?\b""").find(hint)
        var hasDate = false
        if (dateMatch != null) {
            val day = dateMatch.groupValues[1].toIntOrNull()
            val month = dateMatch.groupValues[2].toIntOrNull()
            val yearRaw = dateMatch.groupValues.getOrNull(3).orEmpty()
            val year = yearRaw.toIntOrNull()?.let { if (it < 100) 2000 + it else it }
                ?: Calendar.getInstance().get(Calendar.YEAR)
            if (day != null && month != null && month in 1..12 && day in 1..31) {
                cal.set(Calendar.YEAR, year)
                cal.set(Calendar.MONTH, month - 1)
                cal.set(Calendar.DAY_OF_MONTH, day)
                if (cal.timeInMillis < System.currentTimeMillis() - 12 * 3600_000L) cal.add(Calendar.YEAR, 1)
                hasDate = true
            }
        }

        // 2. Relative day words / weekday names.
        val weekdayDays = mapOf(
            "monday" to Calendar.MONDAY, "tuesday" to Calendar.TUESDAY, "wednesday" to Calendar.WEDNESDAY,
            "thursday" to Calendar.THURSDAY, "friday" to Calendar.FRIDAY,
            "saturday" to Calendar.SATURDAY, "sunday" to Calendar.SUNDAY
        )
        if (!hasDate) {
            when {
                hint.contains("day after tomorrow") -> cal.add(Calendar.DAY_OF_YEAR, 2)
                hint.contains("tomorrow") -> cal.add(Calendar.DAY_OF_YEAR, 1)
                hint.contains("next week") -> cal.add(Calendar.DAY_OF_YEAR, 7)
                hint.contains("weekend") -> {
                    val delta = (Calendar.SATURDAY - cal.get(Calendar.DAY_OF_WEEK) + 7) % 7
                    cal.add(Calendar.DAY_OF_YEAR, if (delta == 0) 0 else delta)
                }
                hint.contains("today") || hint.contains("tonight") -> Unit
                else -> {
                    val weekday = weekdayDays.entries.firstOrNull { hint.contains(it.key) }
                    if (weekday != null) {
                        var delta = (weekday.value - cal.get(Calendar.DAY_OF_WEEK) + 7) % 7
                        if (delta == 0) delta = 7
                        cal.add(Calendar.DAY_OF_YEAR, delta)
                    } else {
                        // No day hint at all -> default tomorrow 10:00.
                        cal.add(Calendar.DAY_OF_YEAR, 1)
                    }
                }
            }
        }

        // 3. Optional time (3pm / 3:30 pm / 15:00). Default 10:00.
        val amPm = Regex("""\b(\d{1,2})(?::(\d{2}))?\s?(am|pm)\b""").find(hint)
        val h24 = if (amPm == null) Regex("""\b(\d{1,2}):(\d{2})\b""").find(hint) else null
        if (amPm != null) {
            var hour = amPm.groupValues[1].toIntOrNull() ?: 10
            val min = amPm.groupValues[2].toIntOrNull() ?: 0
            val isPm = amPm.groupValues[3] == "pm"
            if (isPm && hour < 12) hour += 12
            if (!isPm && hour == 12) hour = 0
            cal.set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            cal.set(Calendar.MINUTE, min.coerceIn(0, 59))
        } else if (h24 != null) {
            cal.set(Calendar.HOUR_OF_DAY, (h24.groupValues[1].toIntOrNull() ?: 10).coerceIn(0, 23))
            cal.set(Calendar.MINUTE, (h24.groupValues[2].toIntOrNull() ?: 0).coerceIn(0, 59))
        } else if (hint.contains("tonight")) {
            cal.set(Calendar.HOUR_OF_DAY, 20)
            cal.set(Calendar.MINUTE, 0)
        }

        if (cal.timeInMillis < System.currentTimeMillis()) {
            if (hasDate && dateMatch?.groupValues?.getOrNull(3).isNullOrBlank()) {
                cal.add(Calendar.YEAR, 1)
            } else if (!hint.contains("today") && !hint.contains("tonight")) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        return cal.timeInMillis
    }

    fun formatDuration(durationSec: Long): String {
        val sec = durationSec.coerceAtLeast(0L)
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m ${s}s"
            else -> "${s}s"
        }
    }
}
