package ai.antigem.ui.components.pet

import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * Text utilities shared by Reet2.0's unified Pet voice router:
 * - Devanagari -> Latin transliteration (Hinglish-friendly)
 * - Punctuation/case normalization
 * - Phonetic folding & Levenshtein similarity
 * - Phone number E.164 normalization (default +91)
 */
object PetTextNormalizer {

    private val DEVANAGARI_VOWELS = mapOf(
        'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee",
        'उ' to "u", 'ऊ' to "oo", 'ऋ' to "ri", 'ए' to "e",
        'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o", 'ऍ' to "e"
    )

    private val DEVANAGARI_MATRAS = mapOf(
        'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u",
        'ू' to "u", 'ृ' to "ri", 'े' to "e", 'ै' to "ai",
        'ो' to "o", 'ौ' to "au", 'ॉ' to "o", 'ॅ' to "e"
    )

    private val DEVANAGARI_CONSONANTS = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "ny",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
        'ळ' to "l"
    )

    private val DEVANAGARI_DIGITS = mapOf(
        '०' to '0', '१' to '1', '२' to '2', '३' to '3', '४' to '4',
        '५' to '5', '६' to '6', '७' to '7', '८' to '8', '९' to '9'
    )

    private const val VIRAMA = '्'
    private const val NUKTA = '़'
    private const val ANUSVARA = 'ं'
    private const val CHANDRABINDU = 'ँ'
    private const val VISARGA = 'ः'

    private val HINGLISH_WORD_REPLACEMENTS = mapOf(
        "vhatsapa" to "whatsapp", "vhatsaipa" to "whatsapp", "vhatsaip" to "whatsapp",
        "vhatsap" to "whatsapp", "watsap" to "whatsapp", "vhatsapp" to "whatsapp",
        "instagarama" to "instagram", "instagaram" to "instagram", "instagrama" to "instagram",
        "yutyuba" to "youtube", "yutyub" to "youtube", "yootyub" to "youtube",
        "teligrama" to "telegram", "teligram" to "telegram", "telegraam" to "telegram",
        "khola" to "khol", "kholao" to "kholo", "kholna" to "kholo",
        "bheja" to "bhej", "bhejao" to "bhejo", "bola" to "bol", "bolao" to "bolo",
        "maisaeja" to "message", "maisej" to "message", "meseja" to "message", "mesej" to "message",
        "kaula" to "call", "kaul" to "call", "kol" to "call",
        "phona" to "phone", "phon" to "phone",
        "imela" to "email", "imel" to "email",
        "riplai" to "reply", "riplay" to "reply",
        "esemaesa" to "sms", "esemes" to "sms"
    )

    private val CLEAN_DEVA_WORDS = mapOf(
        "खोलो" to "kholo", "खोल" to "khol", "खोलना" to "kholo", "चलाओ" to "chalao",
        "बोलो" to "bolo", "कहो" to "kaho", "भेजो" to "bhejo",
        "को" to "ko", "पर" to "pe", "पे" to "pe", "में" to "mein", "मैं" to "main", "कि" to "ki",
        "करो" to "karo", "कर" to "kar", "कॉल" to "call", "फोन" to "phone",
        "मैसेज" to "message", "टेक्स्ट" to "text", "रिप्लाई" to "reply", "जवाब" to "reply",
        "व्हाट्सएप" to "whatsapp", "व्हाट्सऐप" to "whatsapp", "इंस्टाग्राम" to "instagram",
        "यूट्यूब" to "youtube", "टेलीग्राम" to "telegram", "एसएमएस" to "sms", "ईमेल" to "email",
        "राहुल" to "rahul", "माँ" to "mom", "मां" to "mom", "मम्मी" to "mummy", "पापा" to "papa",
        "आ" to "aa", "रहा" to "raha", "रही" to "rahi", "हूँ" to "hoon", "हूं" to "hoon", "लेट" to "late"
    )

    fun containsDevanagari(text: String): Boolean = text.any { it in '\u0900'..'\u097F' }

    fun transliterateDevanagari(input: String): String {
        if (!containsDevanagari(input)) return input
        return input.split(Regex("\\s+")).joinToString(" ") { rawWord ->
            val leading = rawWord.takeWhile { !it.isLetterOrDigit() && it !in '\u0900'..'\u097F' }
            val trailing = rawWord.takeLastWhile { !it.isLetterOrDigit() && it !in '\u0900'..'\u097F' }
            val core = rawWord.removePrefix(leading).removeSuffix(trailing)
            val mapped = CLEAN_DEVA_WORDS[core] ?: transliterateToken(core)
            val fixed = HINGLISH_WORD_REPLACEMENTS[mapped.lowercase()] ?: mapped
            leading + fixed + trailing
        }
    }

    private fun transliterateToken(token: String): String {
        if (token.isEmpty()) return token
        val out = StringBuilder()
        var i = 0
        while (i < token.length) {
            val ch = token[i]
            val next = token.getOrNull(i + 1)
            if (next == NUKTA) {
                val combined = when (ch) {
                    'क' -> "q"; 'ख' -> "kh"; 'ग' -> "gh"; 'ज' -> "z"
                    'ड' -> "r"; 'ढ' -> "rh"; 'फ' -> "f"
                    else -> DEVANAGARI_CONSONANTS[ch] ?: ch.toString()
                }
                i += 2
                val after = token.getOrNull(i)
                out.append(combined)
                when {
                    after == VIRAMA -> i++
                    after != null && after in DEVANAGARI_MATRAS -> { out.append(DEVANAGARI_MATRAS[after]); i++ }
                    after != null && after in DEVANAGARI_CONSONANTS -> out.append('a')
                }
                continue
            }
            when {
                ch in DEVANAGARI_DIGITS -> out.append(DEVANAGARI_DIGITS[ch])
                ch in DEVANAGARI_VOWELS -> out.append(DEVANAGARI_VOWELS[ch])
                ch in DEVANAGARI_CONSONANTS -> {
                    out.append(DEVANAGARI_CONSONANTS[ch])
                    when {
                        next == VIRAMA -> i++
                        next != null && next in DEVANAGARI_MATRAS -> { out.append(DEVANAGARI_MATRAS[next]); i++ }
                        next != null && (next in DEVANAGARI_CONSONANTS || next == ANUSVARA || next == CHANDRABINDU) -> out.append('a')
                    }
                }
                ch in DEVANAGARI_MATRAS -> out.append(DEVANAGARI_MATRAS[ch])
                ch == ANUSVARA || ch == CHANDRABINDU -> out.append('n')
                ch == VISARGA -> out.append('h')
                ch == VIRAMA -> Unit
                else -> out.append(ch)
            }
            i++
        }
        return out.toString()
    }

    fun normalizeForMatch(input: String): String {
        val latin = transliterateDevanagari(input)
        val noDiacritics = Normalizer.normalize(latin, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return noDiacritics.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun normalizeTranscript(input: String): String = input
        .replace('\u0964', '.')
        .replace('\u2019', '\'')
        .replace('\u2018', '\'')
        .replace(Regex("\\s+"), " ")
        .trim()

    fun phoneticKey(input: String): String {
        var s = normalizeForMatch(input).replace(" ", "")
        s = s.replace("ph", "f").replace("bh", "b").replace("kh", "k")
            .replace("gh", "g").replace("th", "t").replace("dh", "d")
            .replace("sh", "s").replace("ee", "i").replace("oo", "u")
            .replace("aa", "a").replace("w", "v").replace("z", "j")
        return buildString { for (ch in s) if (isEmpty() || last() != ch) append(ch) }
    }

    fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = min(min(curr[j] + 1, prev[j + 1] + 1), prev[j] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }

    fun similarity(a: String, b: String): Double {
        val na = normalizeForMatch(a)
        val nb = normalizeForMatch(b)
        if (na.isEmpty() && nb.isEmpty()) return 1.0
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        return (1.0 - levenshteinDistance(na, nb).toDouble() / max(na.length, nb.length)).coerceIn(0.0, 1.0)
    }

    fun normalizePhoneToE164(raw: String, defaultCountryCode: String = "+91"): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val ccDigits = defaultCountryCode.filter { it.isDigit() }.ifEmpty { "91" }
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        if (digits.length < 7 || digits.length > 15) return null
        return when {
            hasPlus -> "+$digits"
            digits.startsWith("00") && digits.length > 9 -> "+${digits.drop(2)}"
            digits.length == 11 && digits.startsWith("0") -> "+$ccDigits${digits.drop(1)}"
            digits.length == 10 -> "+$ccDigits$digits"
            digits.length in 11..15 && digits.startsWith(ccDigits) -> "+$digits"
            else -> "+$digits"
        }
    }

    fun looksLikePhoneNumber(input: String): Boolean {
        val digits = input.filter { it.isDigit() }
        val extra = input.count { !it.isDigit() && it !in listOf('+', '-', ' ', '(', ')') }
        return digits.length in 7..15 && extra == 0
    }
}
