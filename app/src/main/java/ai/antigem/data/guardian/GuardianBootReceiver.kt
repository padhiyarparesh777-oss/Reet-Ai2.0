package ai.antigem.data.guardian

import ai.antigem.ui.components.PermissionUtils
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Restarts [ReetGuardianService] after device reboot ONLY when the user explicitly
 * enabled "Run 24/7" in Guardian settings.
 */
class GuardianBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        if (!GuardianHub.isRun247Enabled(context)) {
            return
        }
        if (!PermissionUtils.hasNotificationPermission(context)) {
            Log.w(TAG, "Skipping Guardian boot restart: notification permission not granted")
            return
        }
        runCatching {
            ReetGuardianService.start(context)
        }.onFailure {
            Log.w(TAG, "Failed to restart ReetGuardianService after boot: ${it.message}")
        }
    }

    companion object {
        private const val TAG = "GuardianBootReceiver"
    }
}
