package ai.antigem.data.guardian

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@Serializable
enum class ProtectedSection(val label: String, val description: String) {
    PRIVATE_SPACE("Private Space", "Vault notes, files, and private chats"),
    SMS_CALL_LOGS("SMS & Call Logs", "Device messages and call history"),
    API_KEYS("API Keys & Secrets", "Provider keys, tokens, and credentials"),
    GUARDIAN_SETTINGS("Guardian Controls", "24/7 toggle and automation rules")
}

@Serializable
data class AppLockConfig(
    val enabled: Boolean = false,
    val lockedSections: Set<String> = setOf(
        ProtectedSection.PRIVATE_SPACE.name,
        ProtectedSection.SMS_CALL_LOGS.name,
        ProtectedSection.API_KEYS.name
    ),
    val relockTimeoutMinutes: Int = 5,
    val allowDeviceCredential: Boolean = true
)

enum class AuthCapability(val label: String) {
    BIOMETRIC_AND_CREDENTIAL("Biometric + PIN/Pattern"),
    BIOMETRIC_ONLY("Biometric only"),
    DEVICE_CREDENTIAL_ONLY("Device PIN/Pattern/Password"),
    UNAVAILABLE("No screen lock enrolled")
}

/**
 * Official Android App Lock helper backed by framework [BiometricPrompt] (API 28+) and
 * [KeyguardManager] (API 24+). Zero extra dependencies (`androidx.biometric` is not used)
 * and never bypasses OS authentication.
 */
object AppLockManager {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val lock = Any()
    private val unlockedAtMs = ConcurrentHashMap<ProtectedSection, Long>()

    @Volatile private var loaded = false

    private val _config = MutableStateFlow(AppLockConfig())
    val config: StateFlow<AppLockConfig> = _config.asStateFlow()

    fun init(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val file = configFile(context)
            _config.value = runCatching {
                if (file.isFile) {
                    json.decodeFromString<AppLockConfig>(file.readText(Charsets.UTF_8))
                } else {
                    AppLockConfig()
                }
            }.getOrDefault(AppLockConfig())
            loaded = true
        }
    }

    fun updateConfig(context: Context, transform: (AppLockConfig) -> AppLockConfig) {
        init(context)
        synchronized(lock) {
            val raw = transform(_config.value)
            val normalized = raw.copy(
                relockTimeoutMinutes = raw.relockTimeoutMinutes.coerceIn(0, 60)
            )
            _config.value = normalized
            saveConfigLocked(context, normalized)
            if (!normalized.enabled) {
                unlockedAtMs.clear()
            }
        }
    }

    fun setSectionLocked(context: Context, section: ProtectedSection, locked: Boolean) {
        updateConfig(context) { cfg ->
            val next = if (locked) cfg.lockedSections + section.name else cfg.lockedSections - section.name
            cfg.copy(lockedSections = next)
        }
        if (locked) lockSection(section)
    }

    fun isDeviceSecure(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return km.isDeviceSecure
    }

    fun capability(context: Context): AuthCapability {
        val deviceSecure = isDeviceSecure(context)
        val hasBiometric = hasUsableBiometric(context)
        return when {
            hasBiometric && deviceSecure -> AuthCapability.BIOMETRIC_AND_CREDENTIAL
            hasBiometric -> AuthCapability.BIOMETRIC_ONLY
            deviceSecure -> AuthCapability.DEVICE_CREDENTIAL_ONLY
            else -> AuthCapability.UNAVAILABLE
        }
    }

    fun isSectionLocked(context: Context, section: ProtectedSection): Boolean {
        init(context)
        val cfg = _config.value
        if (!cfg.enabled || section.name !in cfg.lockedSections) return false
        val timeoutMs = cfg.relockTimeoutMinutes.coerceAtLeast(0) * 60_000L
        if (timeoutMs == 0L) return true
        val unlockedAt = unlockedAtMs[section] ?: return true
        return (System.currentTimeMillis() - unlockedAt) >= timeoutMs
    }

    fun lockSection(section: ProtectedSection) {
        unlockedAtMs.remove(section)
    }

    fun lockAll() {
        unlockedAtMs.clear()
    }

    /**
     * Marks [section] as unlocked strictly after receiving a genuine OS authentication success
     * callback (for example from [createDeviceCredentialIntent] on API 24–27).
     */
    fun handleDeviceCredentialResult(section: ProtectedSection, succeeded: Boolean) {
        if (succeeded) unlockedAtMs[section] = System.currentTimeMillis()
    }

    /**
     * Launches the official system biometric / device credential prompt.
     *
     * On API 24–27 (where framework [BiometricPrompt] does not exist), this method invokes
     * [onNeedsLegacyCredential] with a [KeyguardManager.createConfirmDeviceCredentialIntent]
     * intent so the caller's ActivityResultLauncher can present the OS lock screen securely.
     *
     * Never bypasses authentication when no screen lock or biometric is enrolled.
     */
    fun authenticate(
        activity: Activity,
        section: ProtectedSection,
        title: String = "Unlock ${section.label}",
        subtitle: String = section.description,
        requirePrompt: Boolean = false,
        onNeedsLegacyCredential: ((Intent) -> Unit)? = null,
        onSuccess: () -> Unit,
        onFailure: (String?) -> Unit
    ) {
        init(activity)
        if (!requirePrompt && !isSectionLocked(activity, section)) {
            onSuccess()
            return
        }

        val cap = capability(activity)
        if (cap == AuthCapability.UNAVAILABLE) {
            onFailure("No screen lock or biometric enrolled. Enable one in Android Security settings first.")
            return
        }

        val cfg = _config.value
        val allowCredential = cfg.allowDeviceCredential && isDeviceSecure(activity)

        // API 24–27 or credential-only devices on API 28–29 use KeyguardManager securely.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || cap == AuthCapability.DEVICE_CREDENTIAL_ONLY) {
            val legacyIntent = createDeviceCredentialIntent(activity, title, subtitle)
            if (legacyIntent != null && onNeedsLegacyCredential != null) {
                onNeedsLegacyCredential(legacyIntent)
            } else if (legacyIntent == null) {
                onFailure("Device credential confirmation is unavailable on this device.")
            } else {
                onFailure("Device lock screen prompt required; update caller to handle legacy credential intent.")
            }
            return
        }

        val executor = activity.mainExecutor
        val builder = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setConfirmationRequired(false)
        }

        var hasAllowedCredential = false
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                val flags = if (allowCredential) {
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                } else {
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK
                }
                builder.setAllowedAuthenticators(flags)
                hasAllowedCredential = allowCredential
            }
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && allowCredential -> {
                @Suppress("DEPRECATION")
                builder.setDeviceCredentialAllowed(true)
                hasAllowedCredential = true
            }
        }

        // Android throws IllegalArgumentException if setNegativeButton is combined with DEVICE_CREDENTIAL.
        if (!hasAllowedCredential) {
            builder.setNegativeButton("Cancel", executor) { _, _ -> onFailure(null) }
        }

        val prompt = try {
            builder.build()
        } catch (e: Exception) {
            onFailure(e.message ?: "Could not start biometric prompt")
            return
        }

        try {
            prompt.authenticate(
                CancellationSignal(),
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        unlockedAtMs[section] = System.currentTimeMillis()
                        onSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        val cancelled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                            errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                        onFailure(if (cancelled) null else errString?.toString())
                    }
                }
            )
        } catch (e: Exception) {
            onFailure(e.message ?: "Authentication failed")
        }
    }

    @Suppress("DEPRECATION")
    fun createDeviceCredentialIntent(
        context: Context,
        title: String,
        description: String
    ): Intent? {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return null
        if (!km.isDeviceSecure) return null
        return km.createConfirmDeviceCredentialIntent(title, description)
    }

    fun openSecuritySettingsIntent(): Intent =
        Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    private fun hasUsableBiometric(context: Context): Boolean {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                val bm = context.getSystemService(BiometricManager::class.java) ?: return false
                val res = bm.canAuthenticate(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK
                )
                res == BiometricManager.BIOMETRIC_SUCCESS
            }
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
                val bm = context.getSystemService(BiometricManager::class.java) ?: return false
                @Suppress("DEPRECATION")
                bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
            }
            Build.VERSION.SDK_INT == Build.VERSION_CODES.P -> {
                val pm = context.packageManager
                pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT) ||
                    pm.hasSystemFeature(PackageManager.FEATURE_FACE) ||
                    pm.hasSystemFeature(PackageManager.FEATURE_IRIS)
            }
            else -> false
        }
    }

    private fun configFile(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "guardian").apply { mkdirs() }
        return File(dir, "applock.json")
    }

    private fun saveConfigLocked(context: Context, cfg: AppLockConfig) {
        runCatching {
            val target = configFile(context)
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(json.encodeToString(cfg), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
