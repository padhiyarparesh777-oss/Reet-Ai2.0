package ai.antigem.ui.components.pet

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.max

enum class PetCommandAction(val wireName: String) {
    OPEN_APP("open_app"),
    SEND_MESSAGE("send_message"),
    REPLY_LAST("reply_last"),
    CALL("call"),
    CALL_SPEAKER("call_speaker"),
    WHATSAPP_CALL("whatsapp_call"),
    WHATSAPP_VIDEO_CALL("whatsapp_video_call"),
    OPEN_DIALER("open_dialer"),
    CALL_LOG("call_log"),
    UNKNOWN("unknown")
}

object PetAppTargets {
    const val WHATSAPP = "whatsapp"
    const val SMS = "sms"
    const val TELEGRAM = "telegram"
    const val EMAIL = "email"
    const val GENERIC = "generic"

    val PACKAGES = mapOf(
        WHATSAPP to listOf("com.whatsapp", "com.whatsapp.w4b"),
        TELEGRAM to listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"),
        EMAIL to listOf("com.google.android.gm", "com.microsoft.office.outlook"),
        "youtube" to listOf("com.google.android.youtube", "app.revanced.android.youtube"),
        "instagram" to listOf("com.instagram.android"),
        "facebook" to listOf("com.facebook.katana", "com.facebook.lite"),
        "snapchat" to listOf("com.snapchat.android"),
        "chrome" to listOf("com.android.chrome"),
        "maps" to listOf("com.google.android.apps.maps"),
        "spotify" to listOf("com.spotify.music"),
        "settings" to listOf("com.android.settings"),
        "playstore" to listOf("com.android.vending"),
        "x" to listOf("com.twitter.android"),
        "paytm" to listOf("net.one97.paytm"),
        "phonepe" to listOf("com.phonepe.app"),
        "gpay" to listOf("com.google.android.apps.nbu.paisa.user")
    )

    val DEFAULT_ALIASES = mapOf(
        "wp" to WHATSAPP, "wa" to WHATSAPP, "watsapp" to WHATSAPP, "whats app" to WHATSAPP,
        "tg" to TELEGRAM, "tele" to TELEGRAM, "tgram" to TELEGRAM,
        "yt" to "youtube", "you tube" to "youtube",
        "insta" to "instagram", "ig" to "instagram",
        "fb" to "facebook", "mail" to EMAIL, "gmail" to EMAIL,
        "msg" to SMS, "message" to SMS, "messages" to SMS, "text" to SMS, "sms" to SMS,
        "play store" to "playstore", "google maps" to "maps", "google pay" to "gpay", "twitter" to "x"
    )
}

data class PetVoiceCommand(
    val action: PetCommandAction,
    val app: String? = null,
    val contact: String? = null,
    val message: String? = null,
    val confidence: Double = 0.0,
    val rawTranscript: String = ""
)

data class PetContactCandidate(
    val id: String,
    val displayName: String,
    val normalizedPhones: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
    val matchScore: Double = 0.0
) {
    val primaryPhoneE164: String? get() = normalizedPhones.firstOrNull()
    val primaryEmail: String? get() = emails.firstOrNull()
}

sealed class PetContactResult {
    data class Unique(val candidate: PetContactCandidate) : PetContactResult()
    data class Ambiguous(val candidates: List<PetContactCandidate>) : PetContactResult()
    data object NoMatch : PetContactResult()
}

object PetDeepLinks {
    private fun enc(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20").replace("%7E", "~")

    fun whatsappWeb(e164: String, msg: String?): String {
        val digits = e164.filter { it.isDigit() }
        return if (!msg.isNullOrBlank()) "https://wa.me/$digits?text=${enc(msg)}" else "https://wa.me/$digits"
    }

    fun whatsappScheme(e164: String, msg: String?): String {
        val digits = e164.filter { it.isDigit() }
        val p = buildList {
            if (digits.isNotEmpty()) add("phone=$digits")
            if (!msg.isNullOrBlank()) add("text=${enc(msg)}")
        }
        return if (p.isEmpty()) "whatsapp://send" else "whatsapp://send?${p.joinToString("&")}"
    }

    fun telegramUser(username: String, msg: String?): String {
        val clean = username.trim().removePrefix("@").replace(Regex("[^A-Za-z0-9_]"), "")
        return if (!msg.isNullOrBlank()) "https://t.me/$clean?text=${enc(msg)}" else "https://t.me/$clean"
    }

    fun sms(phone: String, body: String?): String {
        val clean = phone.filter { it.isDigit() || it == '+' }
        return if (!body.isNullOrBlank()) "sms:$clean?body=${enc(body)}" else "sms:$clean"
    }

    fun mailto(email: String, subject: String?, body: String?): String {
        val p = buildList {
            if (!subject.isNullOrBlank()) add("subject=${enc(subject)}")
            if (!body.isNullOrBlank()) add("body=${enc(body)}")
        }
        return if (p.isEmpty()) "mailto:$email" else "mailto:$email?${p.joinToString("&")}"
    }

    fun tel(phone: String): String = "tel:${phone.filter { it.isDigit() || it == '+' }}"

    fun playStoreSearch(query: String): String =
        "https://play.google.com/store/search?q=${enc(query.trim())}&c=apps"

    fun playStoreDetails(pkg: String): String =
        "https://play.google.com/store/apps/details?id=${enc(pkg.trim())}"
}

/**
 * Deterministic Hinglish / Devanagari / English voice command parser merged from VoicePilot.
 */
object PetCommandParser {
    private val msgApps = setOf("whatsapp", "wa", "wp", "watsapp", "telegram", "tg", "tele", "sms", "text", "message", "msg", "email", "mail", "gmail")

    fun parse(transcript: String, userAliases: Map<String, String> = emptyMap()): PetVoiceCommand {
        val raw = PetTextNormalizer.normalizeTranscript(transcript)
        if (raw.isEmpty()) return PetVoiceCommand(PetCommandAction.UNKNOWN, rawTranscript = transcript)
        val aliases = PetAppTargets.DEFAULT_ALIASES + userAliases.mapKeys { it.key.trim().lowercase() }
        val latin = PetTextNormalizer.transliterateDevanagari(raw)
            .replace(Regex("[.,!?;:]+"), " ").replace(Regex("\\s+"), " ").trim()
        val lower = latin.lowercase()

        // 1. Reply to last notification
        Regex("""^(?:please\s+)?reply\s+(?:to\s+)?(?:(?:the|my)\s+)?(?:(?:last|latest|recent|new)\s+)?([a-z0-9\s]{0,20}?)?(?:\s*(?:message|msg|chat|notification|text))?(?:\s+(?:saying|that|with|ki)\s+(.+))$""")
            .matchEntire(lower)?.let { m ->
                val app = resolveMsgApp(m.groupValues[1], aliases) ?: PetAppTargets.GENERIC
                val msg = tail(raw, latin, m.groups[2]!!.range.first)
                return PetVoiceCommand(PetCommandAction.REPLY_LAST, app, null, msg, 0.94, raw)
            }
        if (lower.contains("reply") || lower.contains("jawab")) {
            Regex("""^(?:(?:last|latest|aakhri|pichle)\s+)?([a-z0-9]{2,20})?\s*(?:message|msg|chat)?\s*(?:pe|par|mein|me|ko)?\s*(?:reply|jawab)\s*(?:karo|kar|do|bhejo|de)?\s*(?:saying|that|ki)?\s+(.+)$""")
                .matchEntire(lower)?.let { m ->
                    val app = resolveMsgApp(m.groupValues[1], aliases) ?: PetAppTargets.GENERIC
                    val msg = tail(raw, latin, m.groups[2]!!.range.first)
                    return PetVoiceCommand(PetCommandAction.REPLY_LAST, app, null, msg, 0.90, raw)
                }
        }

        // 2. Send message (Hinglish contact-first: "Rahul ko WhatsApp pe bolo main late hoon")
        Regex("""^(.+?)\s+ko\s+([a-z0-9\s]{2,20}?)\s*(?:pe|par|mein|me)?\s*(?:message|msg|text)?\s*(?:bolo|bol|kaho|bhejo|bhej|likho|send\s+karo|karo)\s*(?:ki|that|saying)?\s+(.+)$""")
            .matchEntire(lower)?.let { m ->
                val app = resolveMsgApp(m.groupValues[2], aliases)
                if (app != null) {
                    return PetVoiceCommand(PetCommandAction.SEND_MESSAGE, app, cleanName(m.groupValues[1]), tail(raw, latin, m.groups[3]!!.range.first), 0.94, raw)
                }
            }
        // Hinglish app-first: "WhatsApp Rahul ko bolo main aa raha hoon"
        Regex("""^([a-z0-9]+)\s+(?:pe|par|mein|me)?\s*(.+?)\s+ko\s*(?:message|msg|text)?\s*(?:bolo|bol|kaho|bhejo|bhej|likho|send\s+karo|karo)\s*(?:ki|that|saying)?\s+(.+)$""")
            .matchEntire(lower)?.let { m ->
                val app = resolveMsgApp(m.groupValues[1], aliases)
                if (app != null) {
                    return PetVoiceCommand(PetCommandAction.SEND_MESSAGE, app, cleanName(m.groupValues[2]), tail(raw, latin, m.groups[3]!!.range.first), 0.94, raw)
                }
            }
        // English "send <app> to <contact> saying <msg>"
        Regex("""^(?:please\s+)?(?:send|write)\s+(?:a\s+|an\s+)?([a-z0-9]+)(?:\s+(?:message|msg|text))?\s+to\s+(.+?)\s+(?:saying|that|with)\s+(.+)$""")
            .matchEntire(lower)?.let { m ->
                val app = resolveMsgApp(m.groupValues[1], aliases)
                if (app != null) {
                    return PetVoiceCommand(PetCommandAction.SEND_MESSAGE, app, cleanName(m.groupValues[2]), tail(raw, latin, m.groups[3]!!.range.first), 0.94, raw)
                }
            }
        // English "<app> <contact> (saying|that) <msg>"
        Regex("""^(?:please\s+)?(whatsapp|wa|wp|telegram|tg|sms|text|message|msg|email|mail|gmail)\s+(?:to\s+)?(.+?)\s+(?:saying|that)\s+(.+)$""")
            .matchEntire(lower)?.let { m ->
                val app = resolveMsgApp(m.groupValues[1], aliases) ?: PetAppTargets.SMS
                return PetVoiceCommand(PetCommandAction.SEND_MESSAGE, app, cleanName(m.groupValues[2]), tail(raw, latin, m.groups[3]!!.range.first), 0.92, raw)
            }
        // English short form: "Text mom I reached"
        Regex("""^(?:please\s+)?(whatsapp|wa|wp|telegram|tg|sms|text|message|msg|email|mail|gmail)\s+(?:to\s+)?([a-z0-9+]{2,20})\s+(.+)$""")
            .matchEntire(lower)?.let { m ->
                val rest = m.groupValues[3].trim()
                if (rest !in setOf("kholo", "khol", "open", "chalao", "app", "settings")) {
                    val app = resolveMsgApp(m.groupValues[1], aliases) ?: PetAppTargets.SMS
                    return PetVoiceCommand(PetCommandAction.SEND_MESSAGE, app, cleanName(m.groupValues[2]), tail(raw, latin, m.groups[3]!!.range.first), 0.84, raw)
                }
            }

        // 3. Calling options (call log, dialer, WhatsApp voice/video call, speaker call, direct call)
        if (Regex("""\b(?:call\s+log|missed\s+calls?|recent\s+calls?|call\s+history)\b""").containsMatchIn(lower)) {
            return PetVoiceCommand(PetCommandAction.CALL_LOG, "phone", null, null, 0.95, raw)
        }
        if (Regex("""^(?:please\s+)?(?:open\s+)?(?:the\s+)?(?:dialer|keypad|phone\s+app)$|^(?:dialer|keypad)\s+(?:kholo|khol|open\s+karo)$""").matches(lower)) {
            return PetVoiceCommand(PetCommandAction.OPEN_DIALER, "phone", null, null, 0.94, raw)
        }
        Regex("""^(.+?)\s+ko\s+(?:whatsapp|wa|wp)\s+video\s+call\s*(?:karo|kar|lagao|laga)?$""").matchEntire(lower)?.let { m ->
            return PetVoiceCommand(PetCommandAction.WHATSAPP_VIDEO_CALL, PetAppTargets.WHATSAPP, cleanName(m.groupValues[1]), null, 0.95, raw)
        }
        Regex("""^(?:please\s+)?(?:whatsapp|wa|wp)?\s*video\s+call\s+(.+?)(?:\s+on\s+(?:whatsapp|wa|wp))?$""").matchEntire(lower)?.let { m ->
            return PetVoiceCommand(PetCommandAction.WHATSAPP_VIDEO_CALL, PetAppTargets.WHATSAPP, cleanName(m.groupValues[1]), null, 0.93, raw)
        }
        Regex("""^(.+?)\s+ko\s+(?:whatsapp|wa|wp)\s+(?:voice\s+)?call\s*(?:karo|kar|lagao|laga)?$""").matchEntire(lower)?.let { m ->
            return PetVoiceCommand(PetCommandAction.WHATSAPP_CALL, PetAppTargets.WHATSAPP, cleanName(m.groupValues[1]), null, 0.95, raw)
        }
        Regex("""^(?:please\s+)?(?:whatsapp|wa|wp)\s+(?:voice\s+)?call\s+(.+?)$""").matchEntire(lower)?.let { m ->
            return PetVoiceCommand(PetCommandAction.WHATSAPP_CALL, PetAppTargets.WHATSAPP, cleanName(m.groupValues[1]), null, 0.93, raw)
        }
        Regex("""^(.+?)\s+ko\s+(?:speaker|loudspeaker)\s*(?:pe|par|mein|me)?\s*(?:call|phone|dial)\s*(?:karo|kar|lagao|laga)?$""").matchEntire(lower)?.let { m ->
            return PetVoiceCommand(PetCommandAction.CALL_SPEAKER, "phone", cleanName(m.groupValues[1]), null, 0.95, raw)
        }
        Regex("""^(?:please\s+)?(?:call|dial|phone|ring)\s+(.+?)\s+(?:on\s+|with\s+)?(?:speaker|loudspeaker)(?:\s+please)?$""").matchEntire(lower)?.let { m ->
            return PetVoiceCommand(PetCommandAction.CALL_SPEAKER, "phone", cleanName(m.groupValues[1]), null, 0.94, raw)
        }
        Regex("""^(.+?)\s+ko\s+(?:direct\s+)?(?:call|phone|dial)\s*(?:karo|kar|lagao|laga)?$""").matchEntire(lower)?.let { m ->
            return PetVoiceCommand(PetCommandAction.CALL, "phone", cleanName(m.groupValues[1]), null, 0.93, raw)
        }
        Regex("""^(?:please\s+)?(?:direct\s+)?(?:call|dial|phone|ring)\s+(.+?)(?:\s+please)?$""").matchEntire(lower)?.let { m ->
            val target = cleanName(m.groupValues[1])
            if (target.isNotBlank() && !target.equals("back", true)) {
                return PetVoiceCommand(PetCommandAction.CALL, "phone", target, null, 0.90, raw)
            }
        }

        // 4. Open app (only alias/short forms — general app opening also runs in AndroidAutomation)
        Regex("""^(?:please\s+)?(?:open|launch|start)\s+(?:the\s+)?(.+?)(?:\s+app)?(?:\s+please)?$""").matchEntire(lower)?.let { m ->
            val key = m.groupValues[1].trim()
            if (key.isNotBlank()) return PetVoiceCommand(PetCommandAction.OPEN_APP, aliases[key] ?: key, confidence = 0.93, rawTranscript = raw)
        }
        Regex("""^(.+?)(?:\s+app)?\s+(?:kholo|khol|chalao|open\s+karo)$""").matchEntire(lower)?.let { m ->
            val key = m.groupValues[1].trim()
            if (key.isNotBlank()) return PetVoiceCommand(PetCommandAction.OPEN_APP, aliases[key] ?: key, confidence = 0.92, rawTranscript = raw)
        }

        return PetVoiceCommand(PetCommandAction.UNKNOWN, rawTranscript = raw)
    }

    private fun resolveMsgApp(raw: String, aliases: Map<String, String>): String? {
        val c = raw.trim().lowercase()
        if (c.isEmpty()) return null
        val mapped = aliases[c] ?: c
        return when (mapped) {
            PetAppTargets.WHATSAPP, PetAppTargets.SMS, PetAppTargets.TELEGRAM, PetAppTargets.EMAIL -> mapped
            else -> if (c in msgApps) mapped else null
        }
    }

    private fun cleanName(raw: String): String = raw
        .replace(Regex("^(?:my|the)\\s+", RegexOption.IGNORE_CASE), "")
        .trim()
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }

    private fun tail(raw: String, latin: String, startIdx: Int): String {
        val lt = latin.substring(startIdx).trim()
        if (PetTextNormalizer.containsDevanagari(raw)) return lt
        val tw = lt.split(" ").filter { it.isNotEmpty() }
        val rw = raw.split(Regex("\\s+"))
        return if (rw.size >= tw.size && tw.isNotEmpty()) {
            rw.subList(rw.size - tw.size, rw.size).joinToString(" ").trimEnd('.', '!', '?', ',')
        } else lt
    }
}

/**
 * ContactsContract lookup + fuzzy matcher with ambiguity detection (two Rahuls -> asks which one).
 */
object PetContactResolver {
    private val FAMILY = listOf(
        setOf("mom", "maa", "ma", "mummy", "ammi", "mother", "aai"),
        setOf("dad", "papa", "appa", "abba", "father", "daddy"),
        setOf("bro", "bhai", "bhaiya", "brother"),
        setOf("sis", "didi", "sister", "di")
    )

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun resolve(context: Context, query: String): PetContactResult {
        val clean = query.trim()
        if (clean.isEmpty()) return PetContactResult.NoMatch
        if (PetTextNormalizer.looksLikePhoneNumber(clean)) {
            val e164 = PetTextNormalizer.normalizePhoneToE164(clean)
            if (e164 != null) return PetContactResult.Unique(PetContactCandidate("direct:$e164", e164, listOf(e164), matchScore = 1.0))
        }
        if (!hasPermission(context)) return PetContactResult.NoMatch

        val contacts = loadContacts(context)
        val nq = PetTextNormalizer.normalizeForMatch(clean)
        val pq = PetTextNormalizer.phoneticKey(nq)
        val ranked = contacts.mapNotNull { c ->
            val nn = PetTextNormalizer.normalizeForMatch(c.displayName)
            if (nn.isEmpty()) return@mapNotNull null
            val tokens = nn.split(" ").filter { it.isNotEmpty() }
            val score = when {
                nn == nq -> 1.0
                tokens.firstOrNull() == nq -> 0.93
                nq in tokens -> 0.90
                FAMILY.any { g -> nq in g && tokens.any { it in g } } -> 0.91
                nn.startsWith(nq) -> 0.86
                nq.length >= 3 && nn.contains(nq) -> 0.78
                else -> max(
                    PetTextNormalizer.similarity(nq, nn) * 0.94,
                    PetTextNormalizer.similarity(pq, PetTextNormalizer.phoneticKey(tokens.firstOrNull() ?: "")) * 0.86
                )
            }
            if (score >= 0.58) c.copy(matchScore = score) else null
        }.sortedByDescending { it.matchScore }.take(4)

        if (ranked.isEmpty()) return PetContactResult.NoMatch
        if (ranked.size == 1) return PetContactResult.Unique(ranked[0])
        return if (ranked[0].matchScore - ranked[1].matchScore < 0.14 || (ranked[0].matchScore >= 0.90 && ranked[1].matchScore >= 0.85)) {
            PetContactResult.Ambiguous(ranked)
        } else {
            PetContactResult.Unique(ranked[0])
        }
    }

    private fun loadContacts(context: Context): List<PetContactCandidate> {
        data class M(val id: String, val name: String, val phones: MutableList<String> = mutableListOf(), val emails: MutableList<String> = mutableListOf())
        val map = linkedMapOf<String, M>()
        val cr = context.contentResolver
        runCatching {
            cr.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, null
            )?.use { cur ->
                val iId = cur.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val iName = cur.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val iNum = cur.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cur.moveToNext()) {
                    val id = cur.getString(iId) ?: continue
                    val name = cur.getString(iName)?.trim().orEmpty()
                    val num = cur.getString(iNum)?.trim().orEmpty()
                    if (name.isEmpty()) continue
                    val m = map.getOrPut(id) { M(id, name) }
                    PetTextNormalizer.normalizePhoneToE164(num)?.let { if (it !in m.phones) m.phones.add(it) }
                }
            }
        }
        runCatching {
            cr.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Email.CONTACT_ID, ContactsContract.CommonDataKinds.Email.DISPLAY_NAME, ContactsContract.CommonDataKinds.Email.ADDRESS),
                null, null, null
            )?.use { cur ->
                val iId = cur.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.CONTACT_ID)
                val iName = cur.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME)
                val iMail = cur.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS)
                while (cur.moveToNext()) {
                    val id = cur.getString(iId) ?: continue
                    val name = cur.getString(iName)?.trim().orEmpty()
                    val email = cur.getString(iMail)?.trim().orEmpty()
                    if (email.isEmpty()) continue
                    val m = map.getOrPut(id) { M(id, name.ifEmpty { email }) }
                    if (email !in m.emails) m.emails.add(email)
                }
            }
        }
        return map.values.map { PetContactCandidate(it.id, it.name, it.phones, it.emails) }
    }
}
