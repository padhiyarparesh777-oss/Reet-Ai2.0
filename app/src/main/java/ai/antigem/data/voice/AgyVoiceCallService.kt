package ai.antigem.data.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import ai.antigem.MainActivity
import ai.antigem.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ai.antigem.i18n.L

/**
 * Keeps an Antigravity voice call going while the screen is off or another app is in front (Android only lets a
 * foreground service of the microphone type use the mic there), with a call notification: Mute / Unmute and End.
 */
class AgyVoiceCallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private val wakeLock = ai.antigem.data.power.CpuLock("Reet2.0:voice-call")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always first: a service started with startForegroundService() must call startForeground(), even when the
        // call already ended or failed meanwhile (Android ends the app otherwise). It stops itself below once the
        // call is over; nothing else may stop it before this ran.
        val isGemini = intent?.action == ACTION_GEMINI ||
            (!AgyVoiceCall.state.value.inCall && ai.antigem.ui.components.pet.PetGeminiLive.state.value.inCall)
        val started = runCatching {
            val initial = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_NOTIFICATION, Notification::class.java) }
            val n = initial ?: if (isGemini) {
                geminiNotification(this, ai.antigem.ui.components.pet.PetGeminiLive.state.value)
            } else {
                notification(this, AgyVoiceCall.state.value)
            }
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIF_ID, n)
        }
        if (started.isFailure) android.util.Log.w("AgyVoiceCall", "call service could not go foreground: ${started.exceptionOrNull()}")
        when (intent?.action) {
            ACTION_MUTE -> {
                if (ai.antigem.ui.components.pet.PetGeminiLive.state.value.active) {
                    ai.antigem.ui.components.pet.PetGeminiLive.toggleMute()
                } else {
                    AgyVoiceCall.toggleMute()
                }
            }
            ACTION_END -> {
                if (ai.antigem.ui.components.pet.PetGeminiLive.state.value.active) {
                    ai.antigem.ui.components.pet.PetGeminiLive.end()
                } else {
                    AgyVoiceCall.end()
                }
            }
        }
        if (started.isFailure) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        wakeLock.acquire(this, 4 * 60 * 60 * 1000L)
        job?.cancel()
        job = scope.launch {
            kotlinx.coroutines.flow.combine(
                AgyVoiceCall.state,
                ai.antigem.ui.components.pet.PetGeminiLive.state
            ) { agy, gem -> agy to gem }
                .distinctUntilChanged { a, b ->
                    a.first.phase == b.first.phase && a.first.muted == b.first.muted &&
                        a.first.agentSpeaking == b.first.agentSpeaking &&
                        a.second.phase == b.second.phase && a.second.muted == b.second.muted &&
                        a.second.agentSpeaking == b.second.agentSpeaking
                }
                .collect { (agy, gem) ->
                    val gemActive = gem.inCall
                    val agyActive = agy.active && agy.phase != AgyVoiceCall.Phase.FAILED
                    if (!gemActive && !agyActive) {
                        stopSelf(startId)
                        return@collect
                    }
                    val notif = if (gemActive) geminiNotification(this@AgyVoiceCallService, gem)
                    else notification(this@AgyVoiceCallService, agy)
                    runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notif) }
                }
        }
        // the Voice call tile shows the call; the floating call window (Settings → Antigravity → Voice calls) follows it
        VoiceCallTileService.refresh(this)
        if (!isGemini && !ai.antigem.ui.components.pet.PetGeminiLive.state.value.inCall) {
            ai.antigem.ui.voice.AgyVoiceBubble.attach(this)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        job?.cancel()
        VoiceCallTileService.refresh(this)
        scope.cancel()
        wakeLock.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "agy_voice_call"
        private const val NOTIF_ID = 7731
        private const val EXTRA_NOTIFICATION = "notification"
        const val ACTION_MUTE = "ai.antigem.agyvoice.MUTE"
        const val ACTION_END = "ai.antigem.agyvoice.END"
        const val ACTION_GEMINI = "ai.antigem.agyvoice.GEMINI"

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Antigravity voice calls", NotificationManager.IMPORTANCE_LOW).apply {
                    description = L.voice.agyVoiceCallService.shownWhileYouAreOnA
                    setShowBadge(false)
                })
            }
        }

        private fun notification(context: Context, st: AgyVoiceCall.State): Notification {
            ensureChannel(context)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            fun action(a: String, code: Int) =
                PendingIntent.getService(context, code, Intent(context, AgyVoiceCallService::class.java).setAction(a), flags)
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
            val text = when (st.phase) {
                AgyVoiceCall.Phase.CONNECTING -> L.voice.agyVoiceCallService.connecting
                AgyVoiceCall.Phase.RECONNECTING -> L.voice.agyVoiceCallService.reconnecting
                AgyVoiceCall.Phase.ENDING -> L.voice.agyVoiceCallService.ending
                else -> when {
                    st.muted -> L.voice.agyVoiceCallService.muted
                    st.agentSpeaking -> L.voice.agyVoiceCallService.voiceIsSpeaking(st.voice)
                    else -> L.voice.agyVoiceCallService.listening
                }
            }
            val b = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif_jarvis)
                .setContentTitle(L.voice.agyVoiceCallService.titleVoiceCall(st.title.ifBlank { "Antigravity" }))
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setContentIntent(open)
            if (st.connectedAt > 0) {
                b.setUsesChronometer(true)
                b.setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - st.connectedAt))
            } else b.setShowWhen(false)
            b.addAction(0, if (st.muted) L.common.unmute else L.common.mute, action(ACTION_MUTE, 1))
            b.addAction(0, L.voice.agyVoiceCallService.end, action(ACTION_END, 2))
            return b.build()
        }

        /**
         * Starts the call service (needs the microphone permission: a microphone foreground service cannot start
         * without it). There is no stop(): the service stops itself when the call is over, so it is never stopped
         * before it went foreground.
         */
        private fun geminiNotification(context: Context, st: ai.antigem.ui.components.pet.PetGeminiLive.State): Notification {
            ensureChannel(context)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            fun action(a: String, code: Int) =
                PendingIntent.getService(context, code, Intent(context, AgyVoiceCallService::class.java).setAction(a), flags)
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
            val text = when (st.phase) {
                ai.antigem.ui.components.pet.PetGeminiLive.Phase.CONNECTING -> "Connecting Gemini Live…"
                else -> when {
                    st.muted -> L.voice.agyVoiceCallService.muted
                    st.agentSpeaking -> "Reet is speaking"
                    else -> "Listening…"
                }
            }
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif_jarvis)
                .setContentTitle("Gemini Live · Reet")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setContentIntent(open)
                .setShowWhen(false)
                .addAction(0, if (st.muted) L.common.unmute else L.common.mute, action(ACTION_MUTE, 1))
                .addAction(0, L.voice.agyVoiceCallService.end, action(ACTION_END, 2))
                .build()
        }

        fun start(context: Context) {
            val granted = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) return
            val initial = notification(context, AgyVoiceCall.state.value)
            val intent = Intent(context, AgyVoiceCallService::class.java)
                .putExtra(EXTRA_NOTIFICATION, initial)
            ContextCompat.startForegroundService(context, intent)
        }

        fun startForGemini(context: Context) {
            val granted = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) return
            val initial = geminiNotification(context, ai.antigem.ui.components.pet.PetGeminiLive.state.value)
            val intent = Intent(context, AgyVoiceCallService::class.java)
                .setAction(ACTION_GEMINI)
                .putExtra(EXTRA_NOTIFICATION, initial)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
