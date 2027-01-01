package ai.antigem.ui.components.pet

import ai.antigem.data.andee.automation.NotifyRules
import ai.antigem.data.smartlife.NotificationInboxAnalyzer
import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PetReplyableNotification(
    val key: String,
    val packageName: String,
    val appTag: String,
    val sender: String,
    val preview: String,
    val postedAtMs: Long,
    val replyAction: Notification.Action,
    val remoteInputs: List<RemoteInput>
)

/**
 * Official Android NotificationListenerService merged into Reet2.0's Pet + Jarvis hub.
 * Tracks incoming messaging notifications exposing RemoteInput so the Pet can reply hands-free
 * (e.g. "Reply to last WhatsApp saying I'm driving"). Requires user opt-in in system Notification access.
 */
class PetNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching {
            _replyable.value = activeNotifications
                ?.mapNotNull { extract(it) }
                ?.sortedByDescending { it.postedAtMs }
                ?.take(20)
                .orEmpty()
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val extras = sbn.notification?.extras
        val sender = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (sender.isNotEmpty() || text.isNotEmpty()) {
            NotifyRules.evaluate(applicationContext, sbn.packageName, sender, text, sbn.postTime)
            runCatching {
                NotificationInboxAnalyzer.onNotificationPosted(
                    applicationContext,
                    sbn.packageName,
                    sender,
                    text,
                    sbn.postTime
                )
            }
        }
        extract(sbn)?.let { entry ->
            val list = _replyable.value.toMutableList()
            list.removeAll { it.key == entry.key }
            list.add(0, entry)
            _replyable.value = list.take(20)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        val next = _replyable.value.filterNot { it.key == sbn.key }
        if (next.size != _replyable.value.size) _replyable.value = next
    }

    private fun extract(sbn: StatusBarNotification): PetReplyableNotification? {
        val n = sbn.notification ?: return null
        val action = n.actions?.firstOrNull { a ->
            a.remoteInputs?.any { it.allowFreeFormInput } == true && a.actionIntent != null
        } ?: return null
        val inputs = action.remoteInputs?.toList().orEmpty()
        if (inputs.isEmpty()) return null
        val extras = n.extras
        val sender = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?: extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
            ?: "Unknown"
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val pkg = sbn.packageName
        return PetReplyableNotification(
            key = sbn.key,
            packageName = pkg,
            appTag = when {
                pkg.contains("whatsapp", true) -> "whatsapp"
                pkg.contains("telegram", true) -> "telegram"
                pkg.contains("instagram", true) -> "instagram"
                pkg.contains("sms", true) || pkg.contains("messaging", true) -> "sms"
                else -> pkg
            },
            sender = sender,
            preview = text,
            postedAtMs = sbn.postTime,
            replyAction = action,
            remoteInputs = inputs
        )
    }

    companion object {
        private val _replyable = MutableStateFlow<List<PetReplyableNotification>>(emptyList())
        val replyable: StateFlow<List<PetReplyableNotification>> = _replyable.asStateFlow()

        fun isAccessEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            val expected = ComponentName(context, PetNotificationListener::class.java).flattenToString()
            return flat.split(":").any { it.equals(expected, ignoreCase = true) }
        }

        fun openSettings(context: Context) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        fun replyLatest(context: Context, appFilter: String?, message: String): String {
            if (!isAccessEnabled(context)) {
                openSettings(context)
                return "Notification access OFF hai — direct reply ke liye Reet2.0 allow karo Tittu!"
            }
            val filter = appFilter?.trim()?.lowercase()
            val target = _replyable.value.firstOrNull {
                filter.isNullOrEmpty() || filter == PetAppTargets.GENERIC ||
                    it.appTag.equals(filter, true) || it.packageName.contains(filter, true)
            } ?: return "Abhi koi replyable ${filter ?: "message"} notification nahi mila."

            return runCatching {
                val intent = Intent()
                val bundle = Bundle()
                target.remoteInputs.forEach { bundle.putCharSequence(it.resultKey, message) }
                RemoteInput.addResultsToIntent(target.remoteInputs.toTypedArray(), intent, bundle)
                target.replyAction.actionIntent.send(context, 0, intent)
                "${target.sender} ko direct reply bhej diya: \"$message\""
            }.getOrElse { e ->
                "Direct reply fail hua: ${e.message ?: "expired"}"
            }
        }
    }
}
