package ai.antigem.ui.components.pet

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.telecom.TelecomManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Unified Pet command router bringing all VoicePilot capabilities directly into Reet2.0:
 * - Hinglish / Devanagari / English parsing
 * - App launch by nickname (wp/wa, yt, insta, tg, fb) + Play Store fallback if not installed
 * - ContactsContract fuzzy lookup with ambiguity prompt (two Rahuls -> asks which one)
 * - Honest deep-link handoffs: WhatsApp (wa.me), SMS (sms:), Telegram (t.me), Email (mailto:), Call (tel:)
 * - Notification direct reply via RemoteInput (PetNotificationListener)
 */
object PetVoiceRouter {
    private const val TAG = "PetVoiceRouter"

    fun tryHandle(context: Context, rawText: String): String? {
        val cmd = PetCommandParser.parse(rawText)
        return when (cmd.action) {
            PetCommandAction.UNKNOWN -> null
            PetCommandAction.REPLY_LAST -> {
                val msg = cmd.message?.takeIf { it.isNotBlank() } ?: return "Kya reply bhejna hai Tittu?"
                PetNotificationListener.replyLatest(context, cmd.app, msg)
            }
            PetCommandAction.OPEN_APP -> {
                val appKey = cmd.app?.takeIf { it.isNotBlank() } ?: return null
                launchByNameOrAlias(context, appKey)
            }
            PetCommandAction.CALL -> {
                val query = cmd.contact?.takeIf { it.isNotBlank() } ?: return "Kisko call karna hai Tittu?"
                handleCall(context, query, speaker = false)
            }
            PetCommandAction.CALL_SPEAKER -> {
                val query = cmd.contact?.takeIf { it.isNotBlank() } ?: return "Kisko speaker pe call karna hai Tittu?"
                handleCall(context, query, speaker = true)
            }
            PetCommandAction.WHATSAPP_CALL -> {
                val query = cmd.contact?.takeIf { it.isNotBlank() } ?: return "Kisko WhatsApp call karna hai Tittu?"
                handleWhatsAppCall(context, query, video = false)
            }
            PetCommandAction.WHATSAPP_VIDEO_CALL -> {
                val query = cmd.contact?.takeIf { it.isNotBlank() } ?: return "Kisko video call karna hai Tittu?"
                handleWhatsAppCall(context, query, video = true)
            }
            PetCommandAction.OPEN_DIALER -> {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "Dialer khol diya Tittu!"
                }.getOrElse { "Dialer open nahi ho paya." }
            }
            PetCommandAction.CALL_LOG -> {
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, CallLog.Calls.CONTENT_URI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    "Call log khol diya Tittu!"
                }.getOrElse {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        "Call log seedha nahi khula — dialer khol diya Tittu!"
                    }.getOrElse { "Call log open nahi ho paya." }
                }
            }
            PetCommandAction.SEND_MESSAGE -> {
                val query = cmd.contact?.takeIf { it.isNotBlank() } ?: return "Kisko message bhejna hai Tittu?"
                val msg = cmd.message?.takeIf { it.isNotBlank() } ?: return "Message kya likhna hai?"
                handleSendMessage(context, cmd.app ?: PetAppTargets.SMS, query, msg)
            }
        }
    }

    private fun launchByNameOrAlias(context: Context, appKey: String): String? {
        val pm = context.packageManager
        val knownPkgs = PetAppTargets.PACKAGES[appKey.lowercase()].orEmpty()
        for (pkg in knownPkgs) {
            val intent = pm.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                return runCatching {
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "${appKey.replaceFirstChar(Char::uppercase)} khol diya!"
                }.getOrNull()
            }
        }
        // Only offer Play Store when user explicitly matched a known alias/package; otherwise let Accessibility/AI try.
        if (knownPkgs.isNotEmpty()) {
            val url = PetDeepLinks.playStoreDetails(knownPkgs.first())
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return "$appKey installed nahi hai — Play Store khol diya Tittu!"
        }
        return null
    }

    private val EMERGENCY_NUMBERS = setOf("100", "101", "102", "108", "112", "911", "999")

    fun hasCallPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    /** Places a direct call when CALL_PHONE is granted (never for emergency numbers), else opens the dialer safely. */
    fun dialOrCall(context: Context, phone: String, speaker: Boolean = false, label: String = phone): String {
        val clean = phone.filter { it.isDigit() || it == '+' }
        if (clean.isEmpty()) return "Valid phone number nahi mila."
        val isEmergency = clean.removePrefix("+") in EMERGENCY_NUMBERS
        val canDirect = hasCallPermission(context) && !isEmergency
        val action = if (canDirect) Intent.ACTION_CALL else Intent.ACTION_DIAL
        return runCatching {
            val intent = Intent(action, Uri.parse(PetDeepLinks.tel(clean))).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (speaker) putExtra(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true)
            }
            context.startActivity(intent)
            when {
                canDirect && speaker -> "$label ko speaker pe direct call laga rahi hoon!"
                canDirect -> "$label ko direct call laga rahi hoon!"
                isEmergency -> "$label emergency number hai — dialer khol diya, khud Call dabao!"
                else -> "$label ka dialer khol diya — direct call ke liye App Info mein Phone permission allow kar dena!"
            }
        }.getOrElse {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse(PetDeepLinks.tel(clean))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "$label ka dialer khol diya Tittu!"
            }.getOrElse { "Call open nahi ho paya." }
        }
    }

    private fun handleCall(context: Context, query: String, speaker: Boolean): String {
        return when (val r = PetContactResolver.resolve(context, query)) {
            is PetContactResult.Unique -> {
                val phone = r.candidate.primaryPhoneE164 ?: return "${r.candidate.displayName} ka number save nahi hai."
                dialOrCall(context, phone, speaker = speaker, label = r.candidate.displayName)
            }
            is PetContactResult.Ambiguous -> {
                val names = r.candidates.joinToString(", ") { it.displayName }
                "Multiple contacts mile: $names. Kaunsa wala?"
            }
            PetContactResult.NoMatch -> {
                if (!PetContactResolver.hasPermission(context)) {
                    "Contacts permission allow karo (Settings → Pets → Connection Hub) taaki $query dhundh sakun!"
                } else {
                    "$query contacts mein nahi mila Tittu."
                }
            }
        }
    }

    private fun handleWhatsAppCall(context: Context, query: String, video: Boolean): String {
        return when (val r = PetContactResolver.resolve(context, query)) {
            is PetContactResult.Unique -> {
                val phone = r.candidate.primaryPhoneE164 ?: return "${r.candidate.displayName} ka number save nahi hai."
                val pkg = PetAppTargets.PACKAGES[PetAppTargets.WHATSAPP]?.firstOrNull { isInstalled(context, it) }
                    ?: return "WhatsApp installed nahi hai Tittu!"
                val kind = if (video) "video call" else "voice call"
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(PetDeepLinks.whatsappWeb(phone, ""))).apply {
                        setPackage(pkg)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    "${r.candidate.displayName} ki WhatsApp chat khol di — upar $kind icon tap kar do!"
                }.getOrElse { "WhatsApp $kind open nahi ho paya." }
            }
            is PetContactResult.Ambiguous -> {
                val names = r.candidates.joinToString(", ") { it.displayName }
                "Multiple contacts mile: $names. Kaunsa wala?"
            }
            PetContactResult.NoMatch -> {
                if (!PetContactResolver.hasPermission(context)) {
                    "Contacts permission allow karo taaki $query ko WhatsApp call kar sakun!"
                } else {
                    "$query contacts mein nahi mila Tittu."
                }
            }
        }
    }

    private fun handleSendMessage(context: Context, app: String, contactQuery: String, message: String): String {
        val result = PetContactResolver.resolve(context, contactQuery)
        val candidate = when (result) {
            is PetContactResult.Unique -> result.candidate
            is PetContactResult.Ambiguous -> {
                val names = result.candidates.joinToString(", ") { it.displayName }
                return "Multiple contacts mile: $names. Poora naam bolo kaunsa wala?"
            }
            PetContactResult.NoMatch -> {
                if (!PetContactResolver.hasPermission(context)) {
                    return "Contacts permission allow karo (Settings → Pets → Connection Hub) taaki $contactQuery ko message bhej sakun!"
                }
                return "$contactQuery contacts mein nahi mila Tittu."
            }
        }

        return when (app) {
            PetAppTargets.WHATSAPP -> openWhatsApp(context, candidate, message)
            PetAppTargets.TELEGRAM -> shareFallback(context, message, PetAppTargets.PACKAGES[PetAppTargets.TELEGRAM]?.firstOrNull(), "Telegram")
            PetAppTargets.EMAIL -> openEmail(context, candidate, message)
            PetAppTargets.SMS -> openSms(context, candidate, message)
            else -> shareFallback(context, message, null, "Share sheet")
        }
    }

    private fun openWhatsApp(context: Context, contact: PetContactCandidate, message: String): String {
        val phone = contact.primaryPhoneE164 ?: return "${contact.displayName} ka phone number save nahi hai."
        val pkg = PetAppTargets.PACKAGES[PetAppTargets.WHATSAPP]?.firstOrNull { isInstalled(context, it) }
            ?: run {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PetDeepLinks.playStoreDetails("com.whatsapp"))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                return "WhatsApp installed nahi hai — Play Store khol diya!"
            }

        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(PetDeepLinks.whatsappWeb(phone, message))).apply {
            setPackage(pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(webIntent) }.isSuccess) {
            return "${contact.displayName} ki WhatsApp chat ready hai — bas Send tap kar do Tittu!"
        }
        val schemeIntent = Intent(Intent.ACTION_VIEW, Uri.parse(PetDeepLinks.whatsappScheme(phone, message))).apply {
            setPackage(pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(schemeIntent) }.isSuccess) {
            return "${contact.displayName} ki WhatsApp chat khol di — bas Send dabao!"
        }
        return shareFallback(context, message, pkg, "WhatsApp")
    }

    private fun openSms(context: Context, contact: PetContactCandidate, message: String): String {
        val phone = contact.primaryPhoneE164 ?: return "${contact.displayName} ka number save nahi hai."
        return runCatching {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse(PetDeepLinks.sms(phone, message))).apply {
                putExtra("sms_body", message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "${contact.displayName} ke liye SMS prefill kar diya — Send dabao!"
        }.getOrElse { e ->
            Log.w(TAG, "SMS open failed: ${e.message}")
            "SMS composer open nahi ho paya."
        }
    }

    private fun openEmail(context: Context, contact: PetContactCandidate, message: String): String {
        val email = contact.primaryEmail ?: return "${contact.displayName} ka email save nahi hai."
        return runCatching {
            context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(PetDeepLinks.mailto(email, "Message from Reet2.0", message))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "$email ka email draft ready hai — Send dabao!"
        }.getOrElse { "Email app open nahi ho paya." }
    }

    private fun shareFallback(context: Context, message: String, pkg: String?, label: String): String {
        return runCatching {
            val base = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, message)
                if (!pkg.isNullOrBlank() && isInstalled(context, pkg)) setPackage(pkg)
            }
            val finalIntent = if (base.`package` != null) base else Intent.createChooser(base, "Send with $label")
            context.startActivity(finalIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "$label khol diya — recipient choose karke Send dabao!"
        }.getOrElse { "Share sheet open nahi ho paya." }
    }

    private fun isInstalled(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
}
