package ai.antigem.data.creator

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent Instagram/Reels Caption Studio store (`filesDir/creator/captions.json`).
 * Manages sweet Hindi, Hinglish, and English hooks, caption templates, hashtag sets,
 * copy helper, and draft/copy history.
 */
object CaptionStudioStore {

    private const val STORE_SUBPATH = "creator/captions.json"
    private const val MAX_HISTORY = 60
    private val lock = Any()

    enum class CaptionLanguage(val id: String, val label: String) {
        HINDI("hi", "हिंदी"),
        HINGLISH("hinglish", "Hinglish"),
        ENGLISH("en", "English");

        companion object {
            fun fromId(id: String?): CaptionLanguage =
                entries.firstOrNull { it.id == id } ?: HINGLISH
        }
    }

    data class HookTemplate(
        val id: String = UUID.randomUUID().toString(),
        val text: String,
        val language: CaptionLanguage = CaptionLanguage.HINGLISH,
        val mood: String = "Aesthetic"
    )

    data class CaptionTemplate(
        val id: String = UUID.randomUUID().toString(),
        val title: String,
        val body: String,
        val language: CaptionLanguage = CaptionLanguage.HINGLISH,
        val mood: String = "Aesthetic"
    )

    data class HashtagSet(
        val id: String = UUID.randomUUID().toString(),
        val name: String,
        val tags: List<String>,
        val mood: String = "General"
    )

    data class SavedCaptionEntry(
        val id: String = UUID.randomUUID().toString(),
        val hook: String,
        val caption: String,
        val hashtags: String,
        val language: String,
        val mood: String,
        val createdAtMs: Long = System.currentTimeMillis()
    )

    data class CaptionStudioState(
        val hooks: List<HookTemplate>,
        val captions: List<CaptionTemplate>,
        val hashtagSets: List<HashtagSet>,
        val history: List<SavedCaptionEntry>
    )

    private fun storeFile(context: Context): File =
        File(context.filesDir, STORE_SUBPATH).apply { parentFile?.mkdirs() }

    fun loadState(context: Context): CaptionStudioState = synchronized(lock) {
        val file = storeFile(context)
        if (!file.exists()) {
            val seeded = defaultState()
            writeUnlocked(file, seeded)
            return seeded
        }
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        if (raw.isBlank()) {
            val seeded = defaultState()
            writeUnlocked(file, seeded)
            return seeded
        }
        return parseState(raw) ?: defaultState()
    }

    fun saveToHistory(
        context: Context,
        hook: String,
        caption: String,
        hashtags: String,
        language: CaptionLanguage,
        mood: String
    ): SavedCaptionEntry = synchronized(lock) {
        val current = loadState(context)
        val entry = SavedCaptionEntry(
            hook = hook.trim(),
            caption = caption.trim(),
            hashtags = hashtags.trim(),
            language = language.id,
            mood = mood.trim().ifBlank { "Aesthetic" },
            createdAtMs = System.currentTimeMillis()
        )
        val nextHistory = (listOf(entry) + current.history).take(MAX_HISTORY)
        writeUnlocked(storeFile(context), current.copy(history = nextHistory))
        return entry
    }

    fun deleteHistory(context: Context, id: String) = synchronized(lock) {
        val current = loadState(context)
        writeUnlocked(storeFile(context), current.copy(history = current.history.filterNot { it.id == id }))
    }

    fun clearHistory(context: Context) = synchronized(lock) {
        val current = loadState(context)
        writeUnlocked(storeFile(context), current.copy(history = emptyList()))
    }

    fun addHook(context: Context, text: String, language: CaptionLanguage, mood: String): HookTemplate =
        synchronized(lock) {
            val current = loadState(context)
            val hook = HookTemplate(text = text.trim(), language = language, mood = mood.trim().ifBlank { "Aesthetic" })
            writeUnlocked(storeFile(context), current.copy(hooks = listOf(hook) + current.hooks))
            hook
        }

    fun deleteHook(context: Context, id: String) = synchronized(lock) {
        val current = loadState(context)
        writeUnlocked(storeFile(context), current.copy(hooks = current.hooks.filterNot { it.id == id }))
    }

    fun addCaption(
        context: Context,
        title: String,
        body: String,
        language: CaptionLanguage,
        mood: String
    ): CaptionTemplate = synchronized(lock) {
        val current = loadState(context)
        val tpl = CaptionTemplate(
            title = title.trim().ifBlank { "Custom Caption" },
            body = body.trim(),
            language = language,
            mood = mood.trim().ifBlank { "Aesthetic" }
        )
        writeUnlocked(storeFile(context), current.copy(captions = listOf(tpl) + current.captions))
        tpl
    }

    fun deleteCaption(context: Context, id: String) = synchronized(lock) {
        val current = loadState(context)
        writeUnlocked(storeFile(context), current.copy(captions = current.captions.filterNot { it.id == id }))
    }

    fun addHashtagSet(context: Context, name: String, tags: List<String>, mood: String): HashtagSet =
        synchronized(lock) {
            val current = loadState(context)
            val normalized = tags
                .map { it.trim().removePrefix("#") }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { "#$it" }
            val set = HashtagSet(
                name = name.trim().ifBlank { "Custom Tags" },
                tags = normalized,
                mood = mood.trim().ifBlank { "General" }
            )
            writeUnlocked(storeFile(context), current.copy(hashtagSets = listOf(set) + current.hashtagSets))
            set
        }

    fun deleteHashtagSet(context: Context, id: String) = synchronized(lock) {
        val current = loadState(context)
        writeUnlocked(storeFile(context), current.copy(hashtagSets = current.hashtagSets.filterNot { it.id == id }))
    }

    /** Formats hook, caption body, and hashtags into a clean Instagram/Reels post string. */
    fun formatPost(hook: String, caption: String, hashtags: String): String = buildString {
        val h = hook.trim()
        val c = caption.trim()
        val t = hashtags.trim()
        if (h.isNotEmpty()) append(h)
        if (c.isNotEmpty()) {
            if (isNotEmpty()) append("\n\n")
            append(c)
        }
        if (t.isNotEmpty()) {
            if (isNotEmpty()) append("\n\n.\n.\n")
            append(t)
        }
    }

    fun copyToClipboard(context: Context, text: String, label: String = "Reel Caption"): Boolean =
        runCatching {
            val mgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return false
            mgr.setPrimaryClip(ClipData.newPlainText(label, text))
            true
        }.getOrDefault(false)

    // ---------- JSON Serialization ----------

    private fun writeUnlocked(file: File, state: CaptionStudioState) {
        file.parentFile?.mkdirs()
        val root = JSONObject().apply {
            put("version", 1)
            put("hooks", JSONArray().apply {
                state.hooks.forEach { h ->
                    put(JSONObject().apply {
                        put("id", h.id)
                        put("text", h.text)
                        put("language", h.language.id)
                        put("mood", h.mood)
                    })
                }
            })
            put("captions", JSONArray().apply {
                state.captions.forEach { c ->
                    put(JSONObject().apply {
                        put("id", c.id)
                        put("title", c.title)
                        put("body", c.body)
                        put("language", c.language.id)
                        put("mood", c.mood)
                    })
                }
            })
            put("hashtagSets", JSONArray().apply {
                state.hashtagSets.forEach { s ->
                    put(JSONObject().apply {
                        put("id", s.id)
                        put("name", s.name)
                        put("tags", JSONArray(s.tags))
                        put("mood", s.mood)
                    })
                }
            })
            put("history", JSONArray().apply {
                state.history.forEach { e ->
                    put(JSONObject().apply {
                        put("id", e.id)
                        put("hook", e.hook)
                        put("caption", e.caption)
                        put("hashtags", e.hashtags)
                        put("language", e.language)
                        put("mood", e.mood)
                        put("createdAtMs", e.createdAtMs)
                    })
                }
            })
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(root.toString(2), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(root.toString(2), Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun parseState(raw: String): CaptionStudioState? = runCatching {
        val root = JSONObject(raw)
        val hooks = buildList {
            val arr = root.optJSONArray("hooks") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    HookTemplate(
                        id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                        text = o.optString("text"),
                        language = CaptionLanguage.fromId(o.optString("language")),
                        mood = o.optString("mood").ifBlank { "Aesthetic" }
                    )
                )
            }
        }
        val captions = buildList {
            val arr = root.optJSONArray("captions") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    CaptionTemplate(
                        id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                        title = o.optString("title"),
                        body = o.optString("body"),
                        language = CaptionLanguage.fromId(o.optString("language")),
                        mood = o.optString("mood").ifBlank { "Aesthetic" }
                    )
                )
            }
        }
        val hashtagSets = buildList {
            val arr = root.optJSONArray("hashtagSets") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val tagsArr = o.optJSONArray("tags") ?: JSONArray()
                val tags = buildList {
                    for (j in 0 until tagsArr.length()) {
                        val t = tagsArr.optString(j).trim()
                        if (t.isNotEmpty()) add(t)
                    }
                }
                add(
                    HashtagSet(
                        id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                        name = o.optString("name"),
                        tags = tags,
                        mood = o.optString("mood").ifBlank { "General" }
                    )
                )
            }
        }
        val history = buildList {
            val arr = root.optJSONArray("history") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    SavedCaptionEntry(
                        id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                        hook = o.optString("hook"),
                        caption = o.optString("caption"),
                        hashtags = o.optString("hashtags"),
                        language = o.optString("language").ifBlank { CaptionLanguage.HINGLISH.id },
                        mood = o.optString("mood").ifBlank { "Aesthetic" },
                        createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis())
                    )
                )
            }
        }
        CaptionStudioState(
            hooks = if (hooks.isNotEmpty()) hooks else defaultHooks(),
            captions = if (captions.isNotEmpty()) captions else defaultCaptions(),
            hashtagSets = if (hashtagSets.isNotEmpty()) hashtagSets else defaultHashtagSets(),
            history = history
        )
    }.getOrNull()

    private fun defaultState() = CaptionStudioState(
        hooks = defaultHooks(),
        captions = defaultCaptions(),
        hashtagSets = defaultHashtagSets(),
        history = emptyList()
    )

    private fun defaultHooks(): List<HookTemplate> = listOf(
        HookTemplate("h-hi-1", "जब सब कुछ शांत हो जाता है, तब बस राधे नाम सुकून देता है ✨", CaptionLanguage.HINDI, "Devotional"),
        HookTemplate("h-hi-2", "आखिरी वाला पल दिल को छू जाएगा… पूरा देखो 🥹", CaptionLanguage.HINDI, "Emotional"),
        HookTemplate("h-hi-3", "एक छोटी सी मुस्कान और पूरा दिन खूबसूरत 💛", CaptionLanguage.HINDI, "Aesthetic"),
        HookTemplate("h-hg-1", "Wait for the beat drop… full goosebumps vibe 🔥", CaptionLanguage.HINGLISH, "Hype"),
        HookTemplate("h-hg-2", "Dil se banaya hai yeh edit, ek baar headphones laga ke dekho 🎧✨", CaptionLanguage.HINGLISH, "Cinematic"),
        HookTemplate("h-hg-3", "Bas ek hi sukoon — Radhe Radhe aur yeh shaam 🌅", CaptionLanguage.HINGLISH, "Devotional"),
        HookTemplate("h-en-1", "Stop scrolling for 10 seconds and just feel this edit ✨", CaptionLanguage.ENGLISH, "Aesthetic"),
        HookTemplate("h-en-2", "Synced every single frame to the heartbeat of this song 🎬", CaptionLanguage.ENGLISH, "Cinematic"),
        HookTemplate("h-en-3", "POV: Golden hour hit just right 🌅💛", CaptionLanguage.ENGLISH, "Romantic")
    )

    private fun defaultCaptions(): List<CaptionTemplate> = listOf(
        CaptionTemplate(
            "c-hi-1",
            "राधे कृष्ण सुकून",
            "हर मुश्किल का बस एक ही जवाब — विश्वास और प्रेम।\nअगर यह रील आपके दिल को छू गई हो तो कमेंट में 'राधे राधे' लिखें 🙏💛",
            CaptionLanguage.HINDI,
            "Devotional"
        ),
        CaptionTemplate(
            "c-hi-2",
            "सपने और सफर",
            "छोटे कदम, बड़ा हौसला और खूबसूरत सफर।\nआज का यह एडिट उस हर पल के नाम जो मुस्कुराने की वजह बना ✨",
            CaptionLanguage.HINDI,
            "Emotional"
        ),
        CaptionTemplate(
            "c-hg-1",
            "Sweet Vibe Reel",
            "Kabhi kabhi words kam pad jaate hain, aur ek chhota sa edit sab keh jaata hai ✨\nSave kar lo agar vibe pasand aayi ho, aur comment mein apna favourite frame batao 💛",
            CaptionLanguage.HINGLISH,
            "Aesthetic"
        ),
        CaptionTemplate(
            "c-hg-2",
            "Beat Sync Drop",
            "Har beat pe transition lock kiya hai — Alight Motion 9:16 edit 🎬🔥\nFull HD mein dekho aur apne reel lover dost ko tag karo!",
            CaptionLanguage.HINGLISH,
            "Hype"
        ),
        CaptionTemplate(
            "c-en-1",
            "Cinematic Moment",
            "Crafted frame by frame with golden tones and smooth transitions.\nDrop a 💛 if this brought a calm moment to your feed.",
            CaptionLanguage.ENGLISH,
            "Cinematic"
        ),
        CaptionTemplate(
            "c-en-2",
            "Soft Aesthetic",
            "Slowing down to notice the little glows that make life feel lighter.\nSave this for your next quiet evening ✨",
            CaptionLanguage.ENGLISH,
            "Romantic"
        )
    )

    private fun defaultHashtagSets(): List<HashtagSet> = listOf(
        HashtagSet(
            "t-devotional",
            "Bhakti & Krishna",
            listOf("#RadheRadhe", "#JaiShriKrishna", "#Vrindavan", "#KrishnaStatus", "#BhaktiReels", "#DevotionalVibes", "#SanatanDharma", "#ReelsIndia"),
            "Devotional"
        ),
        HashtagSet(
            "t-am-edits",
            "Alight Motion Edits",
            listOf("#AlightMotion", "#AlightMotionEdit", "#AMXML", "#BeatSyncEdit", "#VelocityEdit", "#9x16Reels", "#TransitionReels", "#EditCommunity"),
            "Hype"
        ),
        HashtagSet(
            "t-aesthetic",
            "Aesthetic & Vibe",
            listOf("#AestheticReels", "#GoldenHour", "#CinematicReels", "#MoodyEdits", "#VisualStorytelling", "#ExplorePage", "#TrendingReels", "#ViralReels"),
            "Aesthetic"
        ),
        HashtagSet(
            "t-emotional",
            "Heart & Poetry",
            listOf("#HindiPoetry", "#DilKiBaat", "#EmotionalReels", "#HinglishQuotes", "#Sukoon", "#ShayariReels", "#HeartTouching", "#ForYou"),
            "Emotional"
        )
    )
}
