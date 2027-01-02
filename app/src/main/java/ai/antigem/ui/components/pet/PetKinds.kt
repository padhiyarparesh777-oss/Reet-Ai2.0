package ai.antigem.ui.components.pet

import ai.antigem.i18n.L
import org.json.JSONObject

/**
 * Settings → Pets (saved as one JSON text). On/off stays the old "Gemmy enabled" switch, so existing choices carry over.
 * [restAfterS] / [sleepAfterS] 0 = never; [moveFps] 0 = every screen frame; [activity] 0 off … 3 often.
 * [outside]: also over the home screen and other apps (PetFloating), [outsideWhen] [OUTSIDE_ALWAYS] or [OUTSIDE_WORKING].
 * [outsideDoubleTap]: what a double-tap on it does there: [TAP_NOTHING] (it spins), [TAP_FLOAT] / [TAP_APP] (the chat
 * that needs the user, in the floating window / in AntiGem), or [TAP_JARVIS] (talk to Jarvis).
 */
data class PetSettings(
    val kind: PetKind = PetKind.GEMMY,
    val size: Float = 1f,
    val opacity: Float = 1f,
    val activity: Int = 2,
    val wander: Boolean = true,
    val sleepAfterS: Int = 50,
    val speech: Boolean = true,
    val bubbleTime: Float = 1f,
    val agentReact: Boolean = true,
    val haptics: Boolean = true,
    val effects: Boolean = true,
    val hideWithKeyboard: Boolean = false,
    val restAfterS: Int = 5,
    val idleFps: Int = 30,
    val moveFps: Int = 0,
    val outside: Boolean = true,
    val outsideWhen: Int = OUTSIDE_ALWAYS,
    val outsideDoubleTap: Int = TAP_FLOAT,
    /** Long-press on the pet directly toggles Jarvis Autopilot ON/OFF across all chats (legacy; overridden by [longPressGesture]). */
    val longPressAutopilot: Boolean = false,
    /** Long-press opens the full Reet2.0 app (legacy; overridden by [longPressGesture]). */
    val longPressOpenApp: Boolean = false,
    /** Configurable gesture action for single-tap (default: Antigravity Live Voice Call). */
    val singleTapGesture: Int = GESTURE_LIVE_CALL,
    /** Configurable gesture action for double-tap (default: Floating Mini Chat). */
    val doubleTapGesture: Int = GESTURE_FLOAT_CHAT,
    /** Configurable gesture action for triple-tap (default: Open Full App). */
    val tripleTapGesture: Int = GESTURE_OPEN_APP,
    /** Configurable gesture action for long-press (default: Show All Pet Options Menu). */
    val longPressGesture: Int = GESTURE_MENU,
    /** Cute spoken replies from the pet (uses secondary/free TTS engine; Antigravity live call stays untouched). */
    val voiceEnabled: Boolean = true,
    /** Voice pitch (0.8..1.8; default 1.32 gives a cute playful voice). */
    val voicePitch: Float = 1.32f,
    /** Voice speed (0.7..1.6). */
    val voiceRate: Float = 1.08f,
    /** Single-tap action on the pet (both inside the app and floating outside). */
    val tapAction: Int = TAP_ACTION_LIVE_CALL,
    /** Merge Live Call into the Pet: 1 tap = Call ON (or Mute in call), 2 taps = Drop call, 3 taps = Open app. */
    val liveCallPetControls: Boolean = true,
    /** TTS engine: "read_aloud" (Fish Audio S3 Pro / active Read Aloud profile), "hi", "en-IN", "jarvis", "openai_custom", or "device". */
    val voiceEngine: String = PetVoiceChat.VOICE_READ_ALOUD,
    /** Custom OpenAI-compatible TTS base URL (e.g. https://api.openai.com/v1). */
    val customTtsUrl: String = "",
    /** Custom OpenAI-compatible TTS model (e.g. tts-1 or gpt-4o-mini-tts). */
    val customTtsModel: String = "tts-1",
    /** Custom OpenAI-compatible TTS voice name (e.g. nova, alloy, shimmer). */
    val customTtsVoice: String = "nova",
    /** Allow pet to see, tap, scroll & open apps using Android Accessibility Service. */
    val voiceControl: Boolean = true,
    /** Single-tap on the floating pet outside the app starts mic listening & replies with AI voice. */
    val voiceTapTalk: Boolean = true,
    /** Connect all Jarvis tools/brain directly to the pet when Jarvis is enabled. */
    val useJarvisBrain: Boolean = true,
    /** Direct in-process app control via MCP (no Accessibility): read chat logs, diagnose errors, change settings & navigate in background. */
    val directAppControl: Boolean = true,
    /** Show a text bubble + speak with Pet TTS (Fish Audio S3 Pro / Read Aloud) when a main chat task finishes. */
    val autoAnnounceDone: Boolean = true,
    /** Disabled: Live Voice Calls only start when the user explicitly taps or invokes voice. */
    val autoCallOnDone: Boolean = false,
    /** Saved Antigravity account email assigned to the Floating Pet (blank = keep active). */
    val petAgyAccount: String = "",
    /** Saved Antigravity account email assigned to the Default App (blank = keep active). */
    val defaultAgyAccount: String = "",
    /** Execute tap/scroll/open/back/home voice commands LIVE during an active Live Call. */
    val liveCallControl: Boolean = true,
    /** Let Reet read current foreground app & screen context so she knows what Tittu is doing. */
    val liveScreenWatch: Boolean = true,
    /** Auto-start live screen share whenever a Live Voice Call starts (stops when the call ends). */
    val autoShareOnCall: Boolean = true,
    /** Interval in ms between live screen-share frames (1000, 2000, 3000, 5000). */
    val screenShareIntervalMs: Int = 2000,
    /** Max width in px for live screen-share preview & JPEG frames (540, 720, 1080). */
    val screenShareMaxWidth: Int = 720,
    /** JPEG compression quality (30..95) for live screen-share frames. */
    val screenShareQuality: Int = 65,
    /** Proactive "Tittu! Kya kar rahe ho?" check-in interval in hours (0 = off; default 3). */
    val checkInHours: Int = 3,
    /** Skip check-ins during quiet night hours (23:00 - 07:00). */
    val checkInQuietHours: Boolean = true,
    /** Automatically start a Live Voice Call on each scheduled check-in. */
    val autoCallOnCheckIn: Boolean = false,
    /** Safe daily background reflection & habit log (~/.antigem/reet_learning_log.md). */
    val dailyLearnEnabled: Boolean = true,
    /** Personal notes/facts about Tittu that Reet always remembers. */
    val tittuProfile: String = "",
    /** Live Call engine for the Pet: [LIVE_GEMINI] (default, replaces Antigravity inside Pet) or [LIVE_AGY]. */
    val petLiveProvider: String = LIVE_GEMINI,
    /** Model ID used by [PetGeminiLive] (e.g. gemini-2.5-flash-native-audio-preview-12-2025). */
    val geminiLiveModel: String = PetGeminiLive.DEFAULT_MODEL,
    /** Prebuilt Gemini Live voice name (Aoede, Kore, Leda, Zephyr, Puck, Charon, Fenrir, Orus). */
    val geminiLiveVoice: String = PetGeminiLive.DEFAULT_VOICE,
    /** Forward throttled JPEG frames from [PetLiveScreenShare] while a Gemini Live call is active. */
    val geminiLiveShareFrames: Boolean = true,
    /** AI backend for Pet replies: auto, agy, claude, opencode, codex, dsh, or openai_custom. */
    val petAiBackend: String = PetVoiceChat.AI_AUTO,
    /** Custom OpenAI-compatible chat base URL (e.g. https://api.groq.com/openai/v1). */
    val customAiUrl: String = "",
    /** Custom OpenAI-compatible chat model name. */
    val customAiModel: String = "",
    /** Optional extra instructions appended to the Pet's persona when using Custom AI. */
    val customAiSystemPrompt: String = "",
    /** Automatically audit a chat when it finishes or errors (Safe mode: always asks before sending fix prompts). */
    val autoAuditOnFinish: Boolean = true,
    /** When true, full chat audit also asks the Pet AI backend to analyze flagged chats and draft smarter fix prompts. */
    val aiDeepAudit: Boolean = true,
    /** Automatically switch to another saved Antigravity account when the active model's quota hits threshold. */
    val autoSwitchAccountOnQuota: Boolean = false,
    /** Quota percent threshold (0, 5, 10, 15) at or below which auto account switching triggers. */
    val autoSwitchThresholdPct: Int = 5,
    val looks: Map<PetKind, PetLook> = emptyMap(),
    /** The picture pet shown when [kind] is [PetKind.PACK]. */
    val packId: String = "",
    /** Each picture pet's own look (colours, speed, mirror, size, name). */
    val packLooks: Map<String, ai.antigem.ui.components.pet.pack.PackLook> = emptyMap(),
    /** Picture pets while an agent works: 0 full, 1 calm (short bursts), 2 still. */
    val workAnim: Int = 1
) {
    fun look(k: PetKind = kind): PetLook = looks[k] ?: PetLook()
    fun withLook(k: PetKind, look: PetLook) = copy(looks = looks + (k to look))
    fun packLook(id: String = packId): ai.antigem.ui.components.pet.pack.PackLook = packLooks[id] ?: ai.antigem.ui.components.pet.pack.PackLook()
    fun withPackLook(id: String, l: ai.antigem.ui.components.pet.pack.PackLook) = copy(packLooks = packLooks + (id to l))
    /** Shows the picture pet [id]. */
    fun withPack(id: String) = copy(kind = PetKind.PACK, packId = id)
    val usesPack: Boolean get() = kind == PetKind.PACK && packId.isNotEmpty()

    /** The pet's name as shown (nickname, the pack's name, or the pet's own). */
    fun displayName(): String = if (kind == PetKind.PACK) {
        packLook().nickname.trim().ifEmpty { ai.antigem.ui.components.pet.pack.PetPacks.info(packId)?.name ?: L.pets.packs.kindName }
    } else look().name(kind)

    /** The preset these values match, or null (custom). */
    val power: PetPower? get() = PetPower.entries.firstOrNull { it.restAfter == restAfterS && it.idleFps == idleFps && it.moveFps == moveFps }
    fun withPower(p: PetPower) = copy(restAfterS = p.restAfter, idleFps = p.idleFps, moveFps = p.moveFps)

    internal fun tuning() = PetTuning(
        restAfterS = if (restAfterS <= 0) NEVER_S else restAfterS.toFloat(),
        sleepAfterS = if (sleepAfterS <= 0) NEVER_S else sleepAfterS.toFloat(),
        trickEvery = when (activity) {
            0 -> 0f
            1 -> 2f
            3 -> 0.5f
            else -> 1f
        },
        wander = wander,
        speech = speech,
        bubbleTime = bubbleTime,
        agentReact = agentReact,
        haptics = haptics,
        effects = effects,
        idleFps = idleFps,
        moveFps = moveFps
    )

    fun toJson(): String = JSONObject().apply {
        put("kind", kind.id)
        put("size", size.toDouble())
        put("opacity", opacity.toDouble())
        put("activity", activity)
        put("wander", wander)
        put("sleepAfter", sleepAfterS)
        put("speech", speech)
        put("bubble", bubbleTime.toDouble())
        put("agent", agentReact)
        put("haptics", haptics)
        put("effects", effects)
        put("hideKb", hideWithKeyboard)
        put("restAfter", restAfterS)
        put("idleFps", idleFps)
        put("moveFps", moveFps)
        put("outside", outside)
        put("outsideWhen", outsideWhen)
        put("outsideTap", outsideDoubleTap)
        put("longAutopilot", longPressAutopilot)
        put("longOpenApp", longPressOpenApp)
        put("singleTapG", singleTapGesture)
        put("doubleTapG", doubleTapGesture)
        put("tripleTapG", tripleTapGesture)
        put("longPressG", longPressGesture)
        put("voiceOn", voiceEnabled)
        put("voicePitch", voicePitch.toDouble())
        put("voiceRate", voiceRate.toDouble())
        put("voiceEngine", voiceEngine)
        put("customTtsUrl", customTtsUrl)
        put("customTtsModel", customTtsModel)
        put("customTtsVoice", customTtsVoice)
        put("voiceControl", voiceControl)
        put("voiceTap", voiceTapTalk)
        put("tapAction", tapAction)
        put("liveCallPetCtrl", liveCallPetControls)
        put("useJarvis", useJarvisBrain)
        put("directAppCtrl", directAppControl)
        put("autoAnnounce", autoAnnounceDone)
        put("autoCallDone", autoCallOnDone)
        put("petAcc", petAgyAccount)
        put("defAcc", defaultAgyAccount)
        put("liveCallCtrl", liveCallControl)
        put("liveScreenWatch", liveScreenWatch)
        put("autoShareOnCall", autoShareOnCall)
        put("ssIntervalMs", screenShareIntervalMs)
        put("ssMaxWidth", screenShareMaxWidth)
        put("ssQuality", screenShareQuality)
        put("checkInHrs", checkInHours)
        put("checkInQuiet", checkInQuietHours)
        put("autoCallCheckIn", autoCallOnCheckIn)
        put("dailyLearn", dailyLearnEnabled)
        put("tittuProfile", tittuProfile)
        put("petLiveProvider", petLiveProvider)
        put("geminiLiveModel", geminiLiveModel)
        put("geminiLiveVoice", geminiLiveVoice)
        put("geminiLiveShareFrames", geminiLiveShareFrames)
        put("petAiBackend", petAiBackend)
        put("customAiUrl", customAiUrl)
        put("customAiModel", customAiModel)
        put("customAiSys", customAiSystemPrompt)
        put("autoAudit", autoAuditOnFinish)
        put("aiDeepAudit", aiDeepAudit)
        put("autoSwitchAcc", autoSwitchAccountOnQuota)
        put("autoSwitchPct", autoSwitchThresholdPct)
        put("looks", JSONObject().apply {
            looks.forEach { (k, l) -> put(k.id, JSONObject().put("p", l.palette).put("o", l.option).put("n", l.nickname)) }
        })
        put("pack", packId)
        put("workAnim", workAnim)
        put("packLooks", JSONObject().apply {
            packLooks.forEach { (id, l) ->
                put(id, JSONObject().put("l", l.look).put("h", l.hue.toDouble()).put("s", l.sat.toDouble()).put("b", l.bright.toDouble())
                    .put("sp", l.speed.toDouble()).put("m", l.mirror).put("z", l.size.toDouble()).put("n", l.nickname).put("sources", JSONObject(l.stateSources)))
            }
        })
    }.toString()

    companion object {
        val SIZES = 0.6f..1.6f
        val OPACITIES = 0.35f..1f
        val REST_AFTER = listOf(2, 5, 10, 15, 30, 60, 0)
        val SLEEP_AFTER = listOf(30, 50, 120, 300, 0)
        val IDLE_FPS = listOf(15, 20, 30, 60)
        val MOVE_FPS = listOf(30, 60, 0)
        /** Outside AntiGem: always, or only while an agent works. */
        const val OUTSIDE_ALWAYS = 0
        const val OUTSIDE_WORKING = 1
        /** Double-tap over other apps: nothing new (it spins), the chat in the floating window, in AntiGem, or talk to Jarvis. */
        const val TAP_NOTHING = 0
        const val TAP_FLOAT = 1
        const val TAP_APP = 2
        const val TAP_JARVIS = 3

        /** Single-tap actions (inside app & floating outside). */
        const val TAP_ACTION_REACT = 0
        const val TAP_ACTION_LIVE_CALL = 1
        const val TAP_ACTION_VOICE_CHAT = 2
        const val TAP_ACTION_TYPE_CHAT = 3
        const val TAP_ACTION_OPEN_CHAT = 4
        const val TAP_ACTION_JARVIS = 5

        /** Unified gesture actions for single-tap, double-tap, triple-tap, and long-press. */
        const val GESTURE_MENU = 0
        const val GESTURE_LIVE_CALL = 1
        const val GESTURE_END_CALL = 2
        const val GESTURE_VOICE_CHAT = 3
        const val GESTURE_TYPE_CHAT = 4
        const val GESTURE_OPEN_APP = 5
        const val GESTURE_OPEN_CHAT = 6
        const val GESTURE_FLOAT_CHAT = 7
        const val GESTURE_JARVIS = 8
        const val GESTURE_AUTOPILOT = 9
        const val GESTURE_SCREEN_SHARE = 10
        const val GESTURE_SCAN_QR = 11
        const val GESTURE_REACT = 12

        const val LIVE_GEMINI = "gemini"
        const val LIVE_AGY = "agy"

        val GESTURE_CHOICES: List<Pair<Int, String>> = listOf(
            GESTURE_MENU to "Show All Options Menu",
            GESTURE_LIVE_CALL to "Live Call (Gemini Live)",
            GESTURE_VOICE_CHAT to "Pet Voice Chat (Mic + Hinglish)",
            GESTURE_TYPE_CHAT to "Quick Type Chat (Ask Box)",
            GESTURE_FLOAT_CHAT to "Floating Mini Chat Window",
            GESTURE_OPEN_CHAT to "Open Active AI Chat",
            GESTURE_OPEN_APP to "Open Full App",
            GESTURE_JARVIS to "Jarvis Voice Assistant",
            GESTURE_AUTOPILOT to "Toggle Jarvis Autopilot",
            GESTURE_SCREEN_SHARE to "Toggle Live Screen Share",
            GESTURE_SCAN_QR to "Scan QR / Barcode",
            GESTURE_END_CALL to "End Active Call (or Menu)",
            GESTURE_REACT to "Cute Reaction / Spin Only"
        )

        fun gestureLabel(action: Int): String =
            GESTURE_CHOICES.firstOrNull { it.first == action }?.second ?: "Show All Options Menu"

        fun fromLegacyTapAction(tapAction: Int): Int = when (tapAction) {
            TAP_ACTION_LIVE_CALL -> GESTURE_LIVE_CALL
            TAP_ACTION_VOICE_CHAT -> GESTURE_VOICE_CHAT
            TAP_ACTION_TYPE_CHAT -> GESTURE_TYPE_CHAT
            TAP_ACTION_OPEN_CHAT -> GESTURE_OPEN_CHAT
            TAP_ACTION_JARVIS -> GESTURE_JARVIS
            else -> GESTURE_REACT
        }

        fun fromLegacyDoubleTap(outsideDoubleTap: Int): Int = when (outsideDoubleTap) {
            TAP_FLOAT -> GESTURE_FLOAT_CHAT
            TAP_APP -> GESTURE_OPEN_CHAT
            TAP_JARVIS -> GESTURE_JARVIS
            else -> GESTURE_REACT
        }

        fun fromJson(json: String?): PetSettings {
            if (json.isNullOrBlank()) return PetSettings()
            return runCatching {
                val o = JSONObject(json)
                val looks = HashMap<PetKind, PetLook>()
                o.optJSONObject("looks")?.let { lo ->
                    lo.keys().forEach { id ->
                        val k = PetKind.entries.firstOrNull { it.id == id } ?: return@forEach
                        val l = lo.optJSONObject(id) ?: return@forEach
                        looks[k] = PetLook(
                            palette = l.optInt("p", 0).coerceIn(0, 3),
                            option = l.optInt("o", -1),
                            nickname = l.optString("n", "").take(24)
                        )
                    }
                }
                val packLooks = HashMap<String, ai.antigem.ui.components.pet.pack.PackLook>()
                o.optJSONObject("packLooks")?.let { pl ->
                    pl.keys().forEach { id ->
                        val l = pl.optJSONObject(id) ?: return@forEach
                        packLooks[id] = ai.antigem.ui.components.pet.pack.PackLook(
                            look = l.optInt("l", 0).coerceIn(0, 8),
                            hue = l.optDouble("h", 0.0).toFloat().coerceIn(-180f, 180f),
                            sat = l.optDouble("s", 1.0).toFloat().coerceIn(0f, 2f),
                            bright = l.optDouble("b", 0.0).toFloat().coerceIn(-0.5f, 0.5f),
                            stateSources = buildMap {
                                val sources = l.optJSONObject("sources")
                                val states = ai.antigem.ui.components.pet.pack.PackStates.ALL
                                for (state in states) {
                                    val source = sources?.optString(state) ?: continue
                                    if (source in states && source != state) put(state, source)
                                }
                            },
                            speed = l.optDouble("sp", 1.0).toFloat().coerceIn(0.25f, 3f),
                            mirror = l.optBoolean("m", false),
                            size = l.optDouble("z", 1.0).toFloat().coerceIn(0.5f, 2f),
                            nickname = l.optString("n", "").take(24)
                        )
                    }
                }
                val packId = o.optString("pack", "")
                val kind0 = PetKind.of(o.optString("kind"))
                PetSettings(
                    kind = if (kind0 == PetKind.PACK && packId.isEmpty()) PetKind.GEMMY else kind0,
                    size = o.optDouble("size", 1.0).toFloat().coerceIn(SIZES.start, SIZES.endInclusive),
                    opacity = o.optDouble("opacity", 1.0).toFloat().coerceIn(OPACITIES.start, OPACITIES.endInclusive),
                    activity = o.optInt("activity", 2).coerceIn(0, 3),
                    wander = o.optBoolean("wander", true),
                    sleepAfterS = o.optInt("sleepAfter", 50).coerceAtLeast(0),
                    speech = o.optBoolean("speech", true),
                    bubbleTime = o.optDouble("bubble", 1.0).toFloat().coerceIn(0.5f, 2.5f),
                    agentReact = o.optBoolean("agent", true),
                    haptics = o.optBoolean("haptics", true),
                    effects = o.optBoolean("effects", true),
                    hideWithKeyboard = o.optBoolean("hideKb", false),
                    restAfterS = o.optInt("restAfter", 5).coerceAtLeast(0),
                    idleFps = o.optInt("idleFps", 30).coerceIn(10, 120),
                    moveFps = o.optInt("moveFps", 0).coerceIn(0, 120),
                    outside = o.optBoolean("outside", true),
                    outsideWhen = o.optInt("outsideWhen", OUTSIDE_ALWAYS).coerceIn(OUTSIDE_ALWAYS, OUTSIDE_WORKING),
                    // Default double-tap opens the mini floating window.
                    outsideDoubleTap = (o.opt("outsideTap") as? Int)
                        ?.takeIf { it in TAP_NOTHING..TAP_JARVIS } ?: TAP_NOTHING,
                    longPressAutopilot = o.optBoolean("longAutopilot", false),
                    longPressOpenApp = o.optBoolean("longOpenApp", false),
                    singleTapGesture = (o.opt("singleTapG") as? Int)
                        ?.takeIf { it in GESTURE_MENU..GESTURE_REACT }
                        ?: if (o.has("tapAction")) fromLegacyTapAction(o.optInt("tapAction", TAP_ACTION_LIVE_CALL)) else GESTURE_LIVE_CALL,
                    doubleTapGesture = (o.opt("doubleTapG") as? Int)
                        ?.takeIf { it in GESTURE_MENU..GESTURE_REACT }
                        ?: if (o.has("outsideTap")) fromLegacyDoubleTap((o.opt("outsideTap") as? Int) ?: TAP_FLOAT) else GESTURE_FLOAT_CHAT,
                    tripleTapGesture = (o.opt("tripleTapG") as? Int)
                        ?.takeIf { it in GESTURE_MENU..GESTURE_REACT } ?: GESTURE_OPEN_APP,
                    longPressGesture = (o.opt("longPressG") as? Int)
                        ?.takeIf { it in GESTURE_MENU..GESTURE_REACT } ?: GESTURE_MENU,
                    voiceEnabled = o.optBoolean("voiceOn", true),
                    voicePitch = o.optDouble("voicePitch", 1.32).toFloat().coerceIn(0.8f, 1.8f),
                    voiceRate = o.optDouble("voiceRate", 1.08).toFloat().coerceIn(0.7f, 1.6f),
                    voiceEngine = o.optString("voiceEngine", PetVoiceChat.VOICE_READ_ALOUD).takeIf {
                        it in setOf(
                            PetVoiceChat.VOICE_READ_ALOUD,
                            PetVoiceChat.VOICE_HINDI,
                            PetVoiceChat.VOICE_EN_IN,
                            PetVoiceChat.VOICE_JARVIS,
                            PetVoiceChat.VOICE_CUSTOM_OPENAI,
                            PetVoiceChat.VOICE_DEVICE
                        )
                    } ?: PetVoiceChat.VOICE_READ_ALOUD,
                    customTtsUrl = o.optString("customTtsUrl", "").take(200),
                    customTtsModel = o.optString("customTtsModel", "tts-1").ifBlank { "tts-1" }.take(64),
                    customTtsVoice = o.optString("customTtsVoice", "nova").ifBlank { "nova" }.take(64),
                    voiceControl = o.optBoolean("voiceControl", true),
                    voiceTapTalk = o.optBoolean("voiceTap", true),
                    tapAction = o.optInt("tapAction", TAP_ACTION_LIVE_CALL).coerceIn(TAP_ACTION_REACT, TAP_ACTION_JARVIS),
                    liveCallPetControls = o.optBoolean("liveCallPetCtrl", true),
                    useJarvisBrain = o.optBoolean("useJarvis", true),
                    directAppControl = o.optBoolean("directAppCtrl", true),
                    autoAnnounceDone = o.optBoolean("autoAnnounce", true),
                    autoCallOnDone = false,
                    petAgyAccount = o.optString("petAcc", "").take(120),
                    defaultAgyAccount = o.optString("defAcc", "").take(120),
                    liveCallControl = o.optBoolean("liveCallCtrl", true),
                    liveScreenWatch = o.optBoolean("liveScreenWatch", true),
                    autoShareOnCall = o.optBoolean("autoShareOnCall", true),
                    screenShareIntervalMs = o.optInt("ssIntervalMs", 2000).coerceIn(1000, 10000),
                    screenShareMaxWidth = o.optInt("ssMaxWidth", 720).coerceIn(360, 1440),
                    screenShareQuality = o.optInt("ssQuality", 65).coerceIn(30, 95),
                    checkInHours = o.optInt("checkInHrs", 3).coerceIn(0, 24),
                    checkInQuietHours = o.optBoolean("checkInQuiet", true),
                    autoCallOnCheckIn = false,
                    dailyLearnEnabled = o.optBoolean("dailyLearn", true),
                    tittuProfile = o.optString("tittuProfile", "").take(1000),
                    petLiveProvider = o.optString("petLiveProvider", LIVE_GEMINI).takeIf {
                        it == LIVE_GEMINI || it == LIVE_AGY
                    } ?: LIVE_GEMINI,
                    geminiLiveModel = o.optString("geminiLiveModel", PetGeminiLive.DEFAULT_MODEL)
                        .ifBlank { PetGeminiLive.DEFAULT_MODEL }.take(120),
                    geminiLiveVoice = o.optString("geminiLiveVoice", PetGeminiLive.DEFAULT_VOICE)
                        .ifBlank { PetGeminiLive.DEFAULT_VOICE }.take(40),
                    geminiLiveShareFrames = o.optBoolean("geminiLiveShareFrames", true),
                    petAiBackend = o.optString("petAiBackend", PetVoiceChat.AI_AUTO).takeIf {
                        it in setOf(
                            PetVoiceChat.AI_AUTO,
                            PetVoiceChat.AI_AGY,
                            PetVoiceChat.AI_CLAUDE,
                            PetVoiceChat.AI_OPENCODE,
                            PetVoiceChat.AI_CODEX,
                            PetVoiceChat.AI_DSH,
                            PetVoiceChat.AI_CUSTOM_OPENAI
                        )
                    } ?: PetVoiceChat.AI_AUTO,
                    customAiUrl = o.optString("customAiUrl", "").take(240),
                    customAiModel = o.optString("customAiModel", "").take(120),
                    customAiSystemPrompt = o.optString("customAiSys", "").take(800),
                    autoAuditOnFinish = o.optBoolean("autoAudit", true),
                    aiDeepAudit = o.optBoolean("aiDeepAudit", true),
                    autoSwitchAccountOnQuota = o.optBoolean("autoSwitchAcc", false),
                    autoSwitchThresholdPct = o.optInt("autoSwitchPct", 5).coerceIn(0, 25),
                    looks = looks,
                    packId = packId,
                    packLooks = packLooks,
                    workAnim = o.optInt("workAnim", 1).coerceIn(0, 2)
                )
            }.getOrDefault(PetSettings())
        }
    }
}

/**
 * The art for the pet in [s]: a picture pet from its pack, or a code-drawn one. A pack that is missing (deleted) or
 * still being prepared shows Gemmy meanwhile. [live]: the pet on screen (not a Settings preview): it may ask for the
 * pack to be prepared again at the size it is shown.
 */
internal fun createArtFor(s: PetSettings, d: Float, live: Boolean = true): PetArt {
    if (s.kind == PetKind.PACK) {
        val lp = ai.antigem.ui.components.pet.pack.PetPacks.load(s.packId)
        if (lp != null) return ai.antigem.ui.components.pet.pack.SpritePetArt(d, lp, s.packLook(), s.workAnim, live)
        return createPetArt(PetKind.GEMMY, PetLook(), d)
    }
    return createPetArt(s.kind, s.look(), d)
}

/** Picture pet [packId] in [look] (Settings previews). */
internal fun createPackArt(packId: String, look: ai.antigem.ui.components.pet.pack.PackLook, workAnim: Int, d: Float): PetArt? =
    ai.antigem.ui.components.pet.pack.PetPacks.load(packId)?.let { ai.antigem.ui.components.pet.pack.SpritePetArt(d, it, look, workAnim, live = false) }

/** What the pet in [s] says (a picture pet: its pack's lines, AntiGem's own where it has none). */
internal fun linesFor(s: PetSettings): PetLines = if (s.kind == PetKind.PACK) packLines(s.packId, s.displayName())
else PetLines(s.kind, s.look().name(s.kind), axe = s.look().option(s.kind) == 0)

internal fun packLines(packId: String, name: String): PetLines {
    val m = ai.antigem.ui.components.pet.pack.PetPacks.load(packId)?.manifest
    return PetLines(PetKind.PACK, name, custom = m?.ext?.lines.orEmpty(), emoji = m?.ext?.emoji ?: PetKind.PACK.emoji,
        special = m?.ext?.specialLine.orEmpty())
}

/** The menu's signature-move and treat chips. */
internal class PetMenuLabels(val specialEmoji: String, val specialLabel: String, val treatEmoji: String)

internal fun menuLabelsFor(s: PetSettings): PetMenuLabels {
    if (s.kind == PetKind.PACK) {
        val ext = ai.antigem.ui.components.pet.pack.PetPacks.load(s.packId)?.manifest?.ext
        return PetMenuLabels(ext?.specialEmoji ?: PetKind.PACK.specialEmoji, ext?.specialName?.ifEmpty { null } ?: L.pets.packs.special, ext?.treat ?: PetKind.PACK.treatEmoji)
    }
    return PetMenuLabels(s.kind.specialEmoji, s.kind.specialLabel(s.look()), s.kind.treatEmoji)
}
