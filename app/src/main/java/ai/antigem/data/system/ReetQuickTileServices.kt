package ai.antigem.data.system

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import ai.antigem.R
import ai.antigem.data.jarvis.JarvisManagers
import ai.antigem.data.voice.VoiceCallLaunchActivity
import ai.antigem.data.voice.VoiceCallLauncher
import ai.antigem.ui.homescreen.QuickCapture

/**
 * Decoupled contract for the "24/7 Guardian" tile: [ReetGuardianTileService] never imports the guardian package,
 * it only flips this local preference and sends a package-scoped broadcast. The guardian module's receiver (wired
 * by the integrator) listens for [ACTION_TOGGLE] and reads [EXTRA_ENABLED]. To push the real state back, call
 * [setEnabled] and [ReetGuardianTileService.refresh] (or send [ACTION_STATE] to a wired receiver).
 */
object GuardianActions {
    /** Package-scoped broadcast sent when the user taps the Guardian tile. Extra: [EXTRA_ENABLED]. */
    const val ACTION_TOGGLE = "ai.antigem.action.REET_GUARDIAN_TOGGLE"
    /** Optional broadcast the guardian module can send to push its real state back to the tile. Extra: [EXTRA_ENABLED]. */
    const val ACTION_STATE = "ai.antigem.action.REET_GUARDIAN_STATE"
    const val EXTRA_ENABLED = "ai.antigem.extra.REET_GUARDIAN_ENABLED"

    private const val PREFS = "reet_system_hub"
    private const val KEY_ENABLED = "guardian_enabled"

    fun isEnabled(context: Context): Boolean = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    /**
     * Flips the saved state and announces it inside the app package. Returns the new state.
     * Starting the actual guardian work is entirely up to the guardian module's receiver/service.
     */
    fun toggle(context: Context): Boolean {
        val next = !isEnabled(context)
        setEnabled(context, next)
        runCatching {
            val intent = Intent(ACTION_TOGGLE)
                .setPackage(context.packageName)
                .putExtra(EXTRA_ENABLED, next)
            context.applicationContext.sendBroadcast(intent)
        }.onFailure { Log.w(TAG, "guardian broadcast: ${it.message}") }
        return next
    }
}

private const val TAG = "ReetQuickTiles"

/** Shared Quick Settings helpers: API 34+ PendingIntent collapse, lock-screen unlock, Android 13+ "add tile". */
internal object ReetTileSupport {

    @SuppressLint("StartActivityAndCollapseDeprecated")
    fun launch(service: TileService, intent: Intent, requestCode: Int) {
        val go = {
            if (Build.VERSION.SDK_INT >= 34) {
                val pending = PendingIntent.getActivity(
                    service,
                    requestCode,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                service.startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                service.startActivityAndCollapse(intent)
            }
        }
        if (service.isLocked) service.unlockAndRun(go) else go()
    }

    fun runUnlocked(service: TileService, action: () -> Unit) {
        if (service.isLocked) service.unlockAndRun(action) else action()
    }
}

/** "Call Reet": one tap starts the voice call flow from the lock screen or any app. */
class ReetCallTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = Intent(this, VoiceCallLaunchActivity::class.java)
            .setAction(VoiceCallLauncher.ACTION_CALL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ReetTileSupport.launch(this, intent, REQUEST_CODE)
    }

    private fun updateTile() {
        qsTile?.apply {
            label = "Call Reet"
            state = Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= 29) subtitle = "Tap to call Reet"
            updateTile()
        }
    }

    companion object {
        private const val REQUEST_CODE = 5101

        fun refresh(context: Context) {
            runCatching { requestListeningState(context, ComponentName(context, ReetCallTileService::class.java)) }
        }
    }
}

/** "Quick Ask": opens the quick actions panel (screen ask, presets, voice notes, new chat, mini apps). */
class ReetAskTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val intent = QuickCapture.intent(this, "menu")
        ReetTileSupport.launch(this, intent, REQUEST_CODE)
    }

    private fun updateTile() {
        qsTile?.apply {
            label = "Quick Ask"
            state = Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= 29) subtitle = "Tap to ask Reet"
            updateTile()
        }
    }

    companion object {
        private const val REQUEST_CODE = 5102

        fun refresh(context: Context) {
            runCatching { requestListeningState(context, ComponentName(context, ReetAskTileService::class.java)) }
        }
    }
}

/** "Autopilot": toggles Jarvis/Reet manager autopilot across all chats, with live on/off tile state. */
class ReetAutopilotTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        JarvisManagers.init(this)
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        ReetTileSupport.runUnlocked(this) {
            JarvisManagers.init(this)
            val next = !JarvisManagers.isAnyAutopilotOn()
            val count = JarvisManagers.setAutopilotAll(next)
            updateTile()
            Toast.makeText(
                this,
                if (next) "Autopilot ON${if (count > 0) " ($count)" else ""}" else "Autopilot OFF",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun updateTile() {
        val on = runCatching { JarvisManagers.isAnyAutopilotOn() }.getOrDefault(false)
        qsTile?.apply {
            label = "Autopilot"
            state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= 29) subtitle = if (on) "On · tap to pause" else "Off · tap to enable"
            updateTile()
        }
    }

    companion object {
        fun refresh(context: Context) {
            runCatching { requestListeningState(context, ComponentName(context, ReetAutopilotTileService::class.java)) }
        }
    }
}

/**
 * "24/7 Guardian": toggles the guardian mode through [GuardianActions] without importing the guardian package.
 * The guardian module can call [refresh] after handling [GuardianActions.ACTION_TOGGLE] to redraw the tile.
 */
class ReetGuardianTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        ReetTileSupport.runUnlocked(this) {
            val on = GuardianActions.toggle(this)
            updateTile()
            Toast.makeText(
                this,
                if (on) "24/7 Guardian ON" else "24/7 Guardian OFF",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun updateTile() {
        val on = GuardianActions.isEnabled(this)
        qsTile?.apply {
            label = "24/7 Guardian"
            state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= 29) subtitle = if (on) "Active · tap to pause" else "Off · tap to enable"
            updateTile()
        }
    }

    companion object {
        fun refresh(context: Context) {
            runCatching { requestListeningState(context, ComponentName(context, ReetGuardianTileService::class.java)) }
        }
    }
}

/** Helpers for the Widgets & Tiles hub: Android 13+ "add tile" requests and refreshing all Reet tiles. */
object ReetTiles {
    /** Android 13+ lets an app ask the system to add one of its tiles to Quick Settings. */
    fun canRequestTile(): Boolean = Build.VERSION.SDK_INT >= 33

    /** Asks Android to add the tile service to the Quick Settings shade (API 33+). False when unsupported. */
    fun requestAddTile(
        context: Context,
        service: Class<out TileService>,
        label: String,
        iconRes: Int
    ): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return runCatching {
            val sbm = context.getSystemService(StatusBarManager::class.java) ?: return false
            sbm.requestAddTileService(
                ComponentName(context, service),
                label,
                Icon.createWithResource(context, iconRes),
                context.mainExecutor
            ) { result -> Log.i(TAG, "add tile $label: $result") }
            true
        }.onFailure { Log.w(TAG, "requestAddTile $label: ${it.message}") }.getOrDefault(false)
    }

    fun requestCallTile(context: Context): Boolean =
        requestAddTile(context, ReetCallTileService::class.java, "Call Reet", R.drawable.ic_voice_call)

    fun requestAskTile(context: Context): Boolean =
        requestAddTile(context, ReetAskTileService::class.java, "Quick Ask", R.drawable.ic_jarvis_mic)

    fun requestAutopilotTile(context: Context): Boolean =
        requestAddTile(context, ReetAutopilotTileService::class.java, "Autopilot", R.drawable.ic_home_task)

    fun requestGuardianTile(context: Context): Boolean =
        requestAddTile(context, ReetGuardianTileService::class.java, "24/7 Guardian", R.drawable.ic_home_check)

    fun refreshAll(context: Context) {
        ReetCallTileService.refresh(context)
        ReetAskTileService.refresh(context)
        ReetAutopilotTileService.refresh(context)
        ReetGuardianTileService.refresh(context)
    }
}
