package ai.antigem.ui.jarvis

import ai.antigem.data.audio.tinyasr.TinyAsrModelManager
import ai.antigem.data.audio.tinyasr.TinyAsrNative
import ai.antigem.data.jarvis.JarvisPreferences as P
import ai.antigem.i18n.L
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.components.*
import ai.antigem.ui.settings.search.SearchableSetting
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ai.antigem.ui.settings.home.DirectoryLinks
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import ai.antigem.ui.settings.search.searchDependency
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun PausePreview() {
    val auto by P.autoSend.state.collectAsState()
    val answers by P.answerSend.state.collectAsState()
    val silence by P.silenceMs.state.collectAsState()
    val mode by P.sendMode.state.collectAsState()
    val ms = silence.coerceIn(600, 4000)
    val duration = L.queue.seconds("%.1f".format(ms / 1000f))
    val pause = if (mode == "pause") L.settings.assistants.fixedExample(duration) else L.settings.assistants.smartExample(duration)
    val hint = when {
        auto -> pause
        answers == "auto" -> "${L.jarvis.settings.manualSend} · ${L.jarvis.settings.answersToJarvisQuestions} · $pause"
        else -> L.jarvis.settings.manualSend
    }
    ScreenPreview(hint, pauseFraction = if (auto || answers == "auto") ms / 4000f else null)
}

@Composable
internal fun WhenToSend() {
    PausePreview()
    val auto by P.autoSend.state.collectAsState()
    searchDependency(!auto, "jarvis.settings.sendAutomaticallyWhenIPause", L.jarvis.settings.sendAutomaticallyWhenIPause) {
        it == "settings.assistants.pauseType"
    }
    SettingsCardRow {
        SearchableSetting(SettingsSection.JARVIS_SEND, L.jarvis.settings.sendAutomaticallyWhenIPause, hint = L.jarvis.settings.offNothingIsSentWhileYou, keywords = "auto send silence", jarvis = "jarvis_auto_send") {
            SettingsSwitch(L.jarvis.settings.sendAutomaticallyWhenIPause, auto, P.autoSend::set, hint = L.jarvis.settings.offNothingIsSentWhileYou)
        }
        if (auto) {
            val fixed = P.sendMode.state.collectAsState().value == "pause"
            SettingsRule()
            SearchableSetting(SettingsSection.JARVIS_SEND, L.settings.assistants.pauseType, jarvis = "jarvis_auto_send_style") {
                SettingsChoice(L.settings.assistants.pauseType, if (fixed) "pause" else "smart",
                    listOf("smart" to L.jarvis.settings.smartPause, "pause" to L.jarvis.settings.fixedPause), P.sendMode::set)
            }
            JarvisHint(if (fixed) L.jarvis.settings.sentAfterAFixedPauseA else L.jarvis.settings.jarvisWaitsLongerWhenYouSound)
        }
        SettingsRule()
        SearchableSetting(SettingsSection.JARVIS_SEND, L.jarvis.settings.pauseBeforeSending, keywords = "silence delay seconds", jarvis = "jarvis_pause_seconds") {
            JarvisInset {
                SettingsSlider(L.jarvis.settings.pauseBeforeSending, P.silenceMs.state.collectAsState().value.toFloat(), 600f..4000f, 0,
                    format = { L.queue.seconds("%.1f".format(it / 1000f)) }, adjustment = 100f, onChange = { P.silenceMs.set(it.roundToInt()) })
            }
        }
        SettingsRule()
        val answers by P.answerSend.state.collectAsState()
        SearchableSetting(SettingsSection.JARVIS_SEND, L.jarvis.settings.answersToJarvisQuestions, keywords = "reply send pause", jarvis = "jarvis_answer_send") {
            SettingsChoice(L.jarvis.settings.answersToJarvisQuestions, answers,
                listOf("same" to L.jarvis.settings.likeEverythingElse, "auto" to L.jarvis.settings.sendOnPause), P.answerSend::set)
        }
        JarvisHint(if (answers == "auto") L.jarvis.settings.whenJarvisJustAskedYouSomething else L.jarvis.settings.answersAreSentExactlyLikeEverything)
    }
    SendPhrases()
}

@Composable
internal fun FollowUp() {
    val listenAfter by P.listenAfter.state.collectAsState()
    searchDependency(listenAfter == "never", "jarvis.settings.afterJarvisSpeaksListenForYour",
        L.jarvis.settings.afterJarvisSpeaksListenForYour) { it == "jarvis.settings.waitForAReply" }
    SettingsCardRow {
        SearchableSetting(SettingsSection.JARVIS_FOLLOW_UP, L.jarvis.settings.afterJarvisSpeaksListenForYour, keywords = "follow up microphone reply", jarvis = "jarvis_listen_after") {
            SettingsChoice(L.jarvis.settings.afterJarvisSpeaksListenForYour, listenAfter,
                listOf("auto" to L.jarvis.settings.whenItExpectsAnAnswer, "always" to L.common.always, "never" to L.common.never), P.listenAfter::set)
        }
        JarvisHint(when (listenAfter) {
            "always" -> L.jarvis.settings.theMicrophoneOpensAfterEveryAnswer
            "never" -> L.jarvis.settings.theMicrophoneOnlyOpensWhenYou
            else -> L.jarvis.settings.jarvisDecidesAfterDoneWantMe
        })
        if (listenAfter != "never") {
            SettingsRule()
            SearchableSetting(SettingsSection.JARVIS_FOLLOW_UP, L.jarvis.settings.waitForAReply, hint = L.jarvis.settings.ifYouSayNothingAtAll, keywords = "follow up seconds timeout", jarvis = "jarvis_follow_up_seconds") {
                JarvisInset {
                    SettingsSlider(L.jarvis.settings.waitForAReply, P.followUpSeconds.state.collectAsState().value.toFloat(), 2f..30f, 0,
                        format = { L.queue.seconds(it.roundToInt()) }, adjustment = 1f, onChange = { P.followUpSeconds.set(it.roundToInt()) })
                }
            }
        }
        SettingsRule()
        SearchableSetting(SettingsSection.JARVIS_FOLLOW_UP, L.jarvis.settings.longestSingleMessage, keywords = "max capture length seconds", jarvis = "jarvis_max_listen_seconds") {
            JarvisInset {
                SettingsSlider(L.jarvis.settings.longestSingleMessage, P.maxListenSeconds.state.collectAsState().value.toFloat(), 15f..300f, 0,
                    format = { L.queue.seconds(it.roundToInt()) }, adjustment = 1f, onChange = { P.maxListenSeconds.set(it.roundToInt()) })
            }
        }
    }
    SettingsCardRow {
        val sideTalk by P.sideTalk.state.collectAsState()
        SearchableSetting(SettingsSection.JARVIS_FOLLOW_UP, L.jarvis.settings.talkingToOtherPeopleNearby, keywords = "side talk ignore conversation", jarvis = "jarvis_side_talk") {
            SettingsChoice(L.jarvis.settings.talkingToOtherPeopleNearby, sideTalk,
                listOf("off" to L.common.off, "smart" to L.jarvis.settings.smart, "strict" to L.jarvis.settings.strict), P.sideTalk::set)
        }
        JarvisHint(when (sideTalk) {
            "off" -> L.jarvis.settings.everythingHeardIsForJarvis
            "strict" -> L.jarvis.settings.duringFollowUpListeningJarvisOnly
            else -> L.jarvis.settings.duringFollowUpListeningJarvisIgnores
        })
        SettingsRule()
        SearchableSetting(SettingsSection.JARVIS_FOLLOW_UP, L.jarvis.settings.tonesWhenTheMicrophoneOpensAnd, keywords = "sound beep earcons", jarvis = "jarvis_earcons") {
            SettingsSwitch(L.jarvis.settings.tonesWhenTheMicrophoneOpensAnd, P.earcons.state.collectAsState().value, P.earcons::set)
        }
    }
}

@Composable
internal fun Interruptions(open: (SettingsSection) -> Unit) {
    SettingsCardRow {
        val busy by P.busyBehavior.state.collectAsState()
        SearchableSetting(SettingsSection.JARVIS_INTERRUPTIONS, L.jarvis.settings.speakingWhileJarvisIsStillWorking, keywords = "interrupt queue busy", jarvis = "jarvis_busy_behavior") {
            SettingsChoice(L.jarvis.settings.speakingWhileJarvisIsStillWorking, busy,
                listOf("queue" to L.jarvis.settings.waitForIt, "interrupt" to L.jarvis.settings.alwaysInterrupt, "smart" to L.jarvis.settings.myInterruptPhrases), P.busyBehavior::set)
        }
        if (busy == "smart") JarvisHint(L.jarvis.settings.onlyAMessageThatStartsWith)
    }
    DirectoryLinks(SettingsSection.JARVIS_SHORTCUTS to Icons.Outlined.KeyboardVoice, open = open)
}

@Composable
internal fun Recognition() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine by P.sttEngine.state.collectAsState()
    val tinyLang by P.tinyAsrLang.state.collectAsState()
    val dlState by TinyAsrModelManager.state.collectAsState()
    val modelTick by TinyAsrModelManager.versionTick.collectAsState()
    val nativeReady = remember { TinyAsrNative.isLoaded }
    val nativeVer = remember { TinyAsrNative.safeVersion() }
    val packReady = remember(tinyLang, modelTick) { TinyAsrModelManager.isPackReady(context, tinyLang) }
    val packSpec = remember(tinyLang, nativeVer) { TinyAsrModelManager.packSpec(tinyLang, nativeVer) }

    SettingsCardRow {
        SearchableSetting(SettingsSection.JARVIS_RECOGNITION, L.jarvis.settings.speechRecognition, hint = L.jarvis.settings.thisDeviceUsesAndroidsRecognizerAnd, keywords = "stt transcription dictation tinyasr offline") {
            SettingsChoice(
                L.jarvis.settings.speechRecognition,
                engine,
                listOf(
                    "auto" to L.jarvis.settings.sameAsAgent,
                    "tinyasr" to "TinyASR (Offline)",
                    "claude" to L.common.claude,
                    "agy" to L.common.antigravity,
                    "android" to L.jarvis.settings.thisDevice
                ),
                P.sttEngine::set
            )
        }
        JarvisHint(L.jarvis.settings.thisDeviceUsesAndroidsRecognizerAnd)
        SettingsRule()
        SearchableSetting(SettingsSection.JARVIS_RECOGNITION, L.jarvis.settings.languageEGEnHiEs, keywords = "speech recognition locale") {
            JarvisInset {
                SettingsField(L.jarvis.settings.languageEGEnHiEs, P.sttLanguage.state.collectAsState().value, Modifier.fillMaxWidth(),
                    secret = false, changed = P.sttLanguage::set)
            }
        }
    }

    if (engine == "tinyasr") {
        SettingsCardRow {
            SearchableSetting(
                SettingsSection.JARVIS_RECOGNITION,
                "TinyASR Language Pack",
                hint = "Offline speech-to-text (16 kHz mono, ~120 MB RAM). Downloads once from Hugging Face.",
                keywords = "tinyasr offline model hindi english vad"
            ) {
                SettingsChoice(
                    "TinyASR Language Pack",
                    tinyLang,
                    listOf(
                        "hi" to "Hindi / Hinglish (~30 MB)",
                        "en" to "English (~34 MB)"
                    ),
                    P.tinyAsrLang::set
                )
            }
            JarvisHint(
                when {
                    !nativeReady -> "Native lib libtinyasr_jni.so is not packaged in this build (${TinyAsrNative.loadError ?: "arm64 CI build required"}). Android recognizer fallback will be used automatically."
                    packReady -> "Ready offline (lib v$nativeVer · ${packSpec.displayName} + silero-vad). No audio leaves your device."
                    else -> "Download ${packSpec.displayName} (~${packSpec.approxMb} MB) + silero-vad (~2 MB) to enable offline STT. Until downloaded, Android recognizer is used."
                }
            )
            JarvisInset {
                when (val s = dlState) {
                    is TinyAsrModelManager.DownloadState.Downloading -> {
                        Text(s.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        LinearProgressIndicator(
                            progress = { s.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    is TinyAsrModelManager.DownloadState.Error -> {
                        Text(s.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { scope.launch { TinyAsrModelManager.downloadPack(context, tinyLang) } }) {
                                Text("Retry Download")
                            }
                            OutlinedButton(onClick = { TinyAsrModelManager.clearError() }) {
                                Text("Dismiss")
                            }
                        }
                    }
                    TinyAsrModelManager.DownloadState.Idle -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (packReady) {
                                OutlinedButton(onClick = { TinyAsrModelManager.deletePack(context, tinyLang) }) {
                                    Text("Delete ${packSpec.displayName}")
                                }
                            } else {
                                Button(onClick = { scope.launch { TinyAsrModelManager.downloadPack(context, tinyLang) } }) {
                                    Text("Download ${packSpec.displayName}")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
