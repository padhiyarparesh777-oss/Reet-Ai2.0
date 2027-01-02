package ai.antigem.data.teams.dev

import ai.antigem.data.jarvis.JarvisPreferences
import ai.antigem.data.jarvis.JarvisVoice
import ai.antigem.data.teams.TeamCore

/**
 * Concise Hinglish voice reporting for Autonomous Dev Team runs, reusing the existing
 * [JarvisVoice] TTS pipeline (configured assistant voice, rate, pitch, and device fallback).
 */
object DevVoiceReporter {

    fun buildCompletionMessage(run: DevTaskRecord): String {
        val shortTask = run.userRequest
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(70)
        val fileCount = run.filesModified.size
        val filePart = when (fileCount) {
            0 -> "Koi file change nahi hui."
            1 -> "1 file update hui hai."
            else -> "$fileCount files update hui hain."
        }
        val verifyPart = when {
            run.verification.buildStatus == "FAILED" || run.verification.testStatus == "FAILED" ->
                "Verification mein errors mile hain, please dashboard check karo."
            run.verification.buildStatus == "PASSED" && run.verification.testStatus == "PASSED" ->
                "Build aur tests dono successful rahe."
            run.verification.buildStatus == "PASSED" ->
                "Build verification successful raha."
            run.verification.testStatus == "PASSED" ->
                "Tests pass ho gaye hain."
            else ->
                "Is device par build toolchain available nahi tha, isliye local verification skip hui."
        }
        return when (run.stage) {
            DevStage.COMPLETED -> {
                val verified = run.verification.buildStatus == "PASSED" || run.verification.testStatus == "PASSED"
                if (verified) "Task complete! Maine \"$shortTask\" complete kar diya hai. $filePart $verifyPart"
                else "Task finish hua Tittu, lekin verification abhi baaki hai. $filePart $verifyPart"
            }
            DevStage.CANCELLED ->
                "Task cancel kar diya gaya hai Tittu."
            DevStage.FAILED -> {
                val err = run.errorMessage?.take(80)?.ifBlank { "unexpected error" } ?: "unexpected error"
                "Task fail ho gaya Tittu. Reason: $err. Dashboard mein error logs dekh lo."
            }
            else ->
                "Task update: ${run.stage.label}. $filePart"
        }
    }

    suspend fun speakCompletion(run: DevTaskRecord, config: DevTeamConfig, force: Boolean = false) {
        if (!force && (!config.voiceReportEnabled || JarvisPreferences.quietMode.value)) return
        val app = runCatching { TeamCore.app }.getOrNull() ?: return
        runCatching {
            // The active assistant's voice is the Jarvis/Reet voice profile in JarvisVoice (online provider or
            // configured device voice + rate/pitch). Initialise its store explicitly for background team runs.
            JarvisPreferences.init(app)
            JarvisVoice.init(app)
            val text = run.spokenReport.ifBlank { buildCompletionMessage(run) }
            JarvisVoice.speak(text, wait = false)
        }
    }

    suspend fun speakProgress(message: String, config: DevTeamConfig) {
        if (!config.voiceReportEnabled || !config.voiceSpeakProgress || JarvisPreferences.quietMode.value) return
        val app = runCatching { TeamCore.app }.getOrNull() ?: return
        runCatching {
            JarvisPreferences.init(app)
            JarvisVoice.init(app)
            JarvisVoice.speak(message, wait = false)
        }
    }

    suspend fun speakTest() {
        val app = runCatching { TeamCore.app }.getOrNull() ?: return
        runCatching {
            JarvisPreferences.init(app)
            JarvisVoice.init(app)
            JarvisVoice.speak(
                "Task complete! Maine floating orb ka YouTube integration fix kar diya hai. Continuous listening ka issue bhi resolve kiya hai. 4 files update hui hain aur build verification successful raha.",
                wait = false
            )
        }
    }
}
