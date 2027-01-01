package ai.antigem.data.system

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.content.ContextCompat
import ai.antigem.MainActivity
import ai.antigem.R
import ai.antigem.data.andee.hardware.AndeeScanActivity
import ai.antigem.data.andee.voice.MeetingRecorder
import ai.antigem.data.homescreen.HomeLinks
import ai.antigem.data.security.AppIntentKey
import ai.antigem.data.voice.VoiceCallLaunchActivity
import ai.antigem.data.voice.VoiceCallLauncher
import ai.antigem.ui.homescreen.QuickCapture

/**
 * Reet Hub home-screen widget (4x2, resizable): six one-tap actions — Call Reet, Quick Ask, Scan QR, Meet,
 * Open App and Settings. Layout [R.layout.widget_reet_hub] uses only framework views and inline colors/drawables,
 * so it never depends on missing string or color resources.
 */
class ReetHomeWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { id -> updateWidget(context, appWidgetManager, id) }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        super.onReceive(context, intent)
        if (intent?.action == ACTION_MEET && AppIntentKey.isTrusted(context, intent, PURPOSE_MEET)) {
            toggleMeeting(context.applicationContext)
        }
    }

    private fun toggleMeeting(app: Context) {
        val message = runCatching {
            if (MeetingRecorder.isRecording) {
                val r = MeetingRecorder.stop(app)
                val meeting = r.optJSONObject("meeting")
                if (r.optBoolean("ok") && meeting != null) {
                    "Meeting saved (${meeting.optLong("duration_sec")}s)"
                } else {
                    r.optString("error", "Meeting stop failed")
                }
            } else {
                val r = MeetingRecorder.start(app)
                if (r.optBoolean("ok")) "Meeting recording started" else r.optString("error", "Meeting start failed")
            }
        }.getOrElse { it.message ?: "Meeting failed" }
        Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "ReetHomeWidget"
        const val ACTION_MEET = "ai.antigem.action.WIDGET_REET_MEET"
        private const val PURPOSE_MEET = "reet-widget-meet"

        private const val RC_CALL = 5201
        private const val RC_ASK = 5202
        private const val RC_SCAN = 5203
        private const val RC_MEET = 5204
        private const val RC_OPEN = 5205
        private const val RC_SETTINGS = 5206

        private const val PI_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        /** Redraws every placed Reet Hub widget. */
        fun updateAll(context: Context) {
            val app = context.applicationContext
            runCatching {
                val manager = AppWidgetManager.getInstance(app)
                val ids = manager.getAppWidgetIds(ComponentName(app, ReetHomeWidgetProvider::class.java))
                ids.forEach { id -> updateWidget(app, manager, id) }
            }.onFailure { Log.w(TAG, "updateAll: ${it.message}") }
        }

        fun updateWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            val app = context.applicationContext
            val views = RemoteViews(app.packageName, R.layout.widget_reet_hub)

            views.setOnClickPendingIntent(R.id.btn_call, pendingActivity(app, RC_CALL, callIntent(app)))
            views.setOnClickPendingIntent(R.id.btn_ask, pendingActivity(app, RC_ASK, QuickCapture.intent(app, "menu")))
            views.setOnClickPendingIntent(R.id.btn_scan, pendingActivity(app, RC_SCAN, scanIntent(app)))
            views.setOnClickPendingIntent(R.id.btn_meet, pendingBroadcast(app, RC_MEET, meetIntent(app)))
            views.setOnClickPendingIntent(R.id.btn_open, pendingActivity(app, RC_OPEN, openAppIntent(app)))
            views.setOnClickPendingIntent(
                R.id.btn_settings,
                pendingActivity(app, RC_SETTINGS, HomeLinks.intent(app, HomeLinks.Target.Settings()))
            )

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        private fun callIntent(app: Context): Intent =
            Intent(app, VoiceCallLaunchActivity::class.java)
                .setAction(VoiceCallLauncher.ACTION_CALL)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        private fun scanIntent(app: Context): Intent {
            val cameraGranted = ContextCompat.checkSelfPermission(
                app, Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            // Without camera permission the scanner has nothing to show, so open the app instead.
            return if (cameraGranted) {
                Intent(app, AndeeScanActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } else {
                openAppIntent(app)
            }
        }

        private fun openAppIntent(app: Context): Intent =
            app.packageManager.getLaunchIntentForPackage(app.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            } ?: Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        private fun meetIntent(app: Context): Intent {
            val intent = Intent(app, ReetHomeWidgetProvider::class.java).setAction(ACTION_MEET)
            return AppIntentKey.sign(app, intent, PURPOSE_MEET)
        }

        private fun pendingActivity(app: Context, requestCode: Int, intent: Intent): PendingIntent =
            PendingIntent.getActivity(app, requestCode, intent, PI_FLAGS)

        private fun pendingBroadcast(app: Context, requestCode: Int, intent: Intent): PendingIntent =
            PendingIntent.getBroadcast(app, requestCode, intent, PI_FLAGS)

        /** How many Reet Hub widgets are placed on the launcher. */
        fun installedCount(context: Context): Int = runCatching {
            AppWidgetManager.getInstance(context.applicationContext)
                .getAppWidgetIds(ComponentName(context.applicationContext, ReetHomeWidgetProvider::class.java))
                .size
        }.getOrDefault(0)

        /** Launcher supports pinning a widget on request (Android 8+). */
        fun isPinSupported(context: Context): Boolean = Build.VERSION.SDK_INT >= 26 && runCatching {
            AppWidgetManager.getInstance(context.applicationContext).isRequestPinAppWidgetSupported
        }.getOrDefault(false)

        /** Asks the launcher to place a Reet Hub widget (Android 8+). False when it can't. */
        fun requestPin(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 26) return false
            val app = context.applicationContext
            return runCatching {
                val manager = AppWidgetManager.getInstance(app)
                if (!manager.isRequestPinAppWidgetSupported) return false
                val component = ComponentName(app, ReetHomeWidgetProvider::class.java)
                manager.requestPinAppWidget(component, null, null)
            }.onFailure { Log.w(TAG, "requestPin: ${it.message}") }.getOrDefault(false)
        }
    }
}
