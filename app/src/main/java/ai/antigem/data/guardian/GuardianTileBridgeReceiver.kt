package ai.antigem.data.guardian

import ai.antigem.data.system.GuardianActions
import ai.antigem.data.system.ReetGuardianTileService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Connects Quick Settings tile broadcasts ([GuardianActions.ACTION_TOGGLE] and [GuardianActions.ACTION_STATE])
 * to [GuardianHub] and refreshes [ReetGuardianTileService].
 */
class GuardianTileBridgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext
        when (action) {
            GuardianActions.ACTION_TOGGLE -> {
                val enabled = intent.getBooleanExtra(
                    GuardianActions.EXTRA_ENABLED,
                    !GuardianHub.isRun247Enabled(app)
                )
                runCatching { GuardianHub.setRun247Enabled(app, enabled) }
                ReetGuardianTileService.refresh(app)
            }
            GuardianActions.ACTION_STATE -> {
                val enabled = intent.getBooleanExtra(
                    GuardianActions.EXTRA_ENABLED,
                    GuardianHub.isRun247Enabled(app)
                )
                runCatching { GuardianActions.setEnabled(app, enabled) }
                ReetGuardianTileService.refresh(app)
            }
        }
    }
}
