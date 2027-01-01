package ai.antigem.data.andee.device

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * Phase 1: Device telemetry, battery, storage, RAM, location, sensors/steps, installed apps,
 * and runtime permission status — pure Android SDK, zero root required.
 */
object DeviceInfoTools {

    fun getBattery(context: Context): JSONObject {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pluggedLabel = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            else -> "none"
        }
        return JSONObject()
            .put("percent", pct)
            .put("charging", charging)
            .put("plugged", pluggedLabel)
            .put("temperature_c", tempTenths / 10.0)
            .put("voltage_mv", voltageMv)
            .put("summary", if (pct >= 0) "Battery $pct%${if (charging) " (charging via $pluggedLabel)" else ""}, ${tempTenths / 10.0}°C" else "Battery unavailable")
    }

    fun getDeviceStatus(context: Context): JSONObject {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val musicVol = am?.let {
            val max = it.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            (it.getStreamVolume(AudioManager.STREAM_MUSIC) * 100) / max
        } ?: -1
        val ringVol = am?.let {
            val max = it.getStreamMaxVolume(AudioManager.STREAM_RING).coerceAtLeast(1)
            (it.getStreamVolume(AudioManager.STREAM_RING) * 100) / max
        } ?: -1
        val brightness = runCatching {
            val raw = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            (raw * 100) / 255
        }.getOrDefault(-1)

        val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val freeMb = stat?.let { it.availableBytes / (1024L * 1024L) } ?: -1L
        val totalMb = stat?.let { it.totalBytes / (1024L * 1024L) } ?: -1L

        val actMgr = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        actMgr?.getMemoryInfo(memInfo)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val network = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }

        val battery = getBattery(context)
        return JSONObject()
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("android_version", Build.VERSION.RELEASE)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("network", network)
            .put("battery", battery)
            .put("media_volume_pct", musicVol)
            .put("ring_volume_pct", ringVol)
            .put("brightness_pct", brightness)
            .put("storage_free_mb", freeMb)
            .put("storage_total_mb", totalMb)
            .put("ram_free_mb", memInfo.availMem / (1024L * 1024L))
            .put("ram_total_mb", memInfo.totalMem / (1024L * 1024L))
            .put("foreground_app", getRecentForegroundApp(context) ?: JSONObject.NULL)
    }

    fun getRecentForegroundApp(context: Context): String? = runCatching {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val end = System.currentTimeMillis()
        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, end - 10 * 60_000L, end)
        stats?.maxByOrNull { it.lastTimeUsed }?.packageName
    }.getOrNull()

    fun getPermissions(context: Context): JSONObject {
        val checks = listOf(
            "camera" to Manifest.permission.CAMERA,
            "microphone" to Manifest.permission.RECORD_AUDIO,
            "contacts" to Manifest.permission.READ_CONTACTS,
            "call_phone" to Manifest.permission.CALL_PHONE,
            "call_log" to Manifest.permission.READ_CALL_LOG,
            "read_sms" to Manifest.permission.READ_SMS,
            "send_sms" to Manifest.permission.SEND_SMS,
            "read_calendar" to Manifest.permission.READ_CALENDAR,
            "write_calendar" to Manifest.permission.WRITE_CALENDAR,
            "fine_location" to Manifest.permission.ACCESS_FINE_LOCATION,
            "coarse_location" to Manifest.permission.ACCESS_COARSE_LOCATION,
            "notifications" to if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null,
            "activity_recognition" to if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACTIVITY_RECOGNITION else null
        )
        val obj = JSONObject()
        checks.forEach { (key, perm) ->
            val granted = perm == null || ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
            obj.put(key, granted)
        }
        obj.put("write_settings", runCatching { Settings.System.canWrite(context) }.getOrDefault(false))
        obj.put("overlay", runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false))
        return obj
    }

    fun listInstalledApps(context: Context, query: String? = null, limit: Int = 80): JSONObject {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(launcherIntent, 0)
        val q = query?.trim()?.lowercase().orEmpty()
        val items = resolved.mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
            val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
            if (q.isNotEmpty() && !label.lowercase().contains(q) && !pkg.lowercase().contains(q)) return@mapNotNull null
            label to pkg
        }.distinctBy { it.second }.sortedBy { it.first.lowercase() }.take(limit.coerceIn(1, 250))

        val arr = JSONArray()
        items.forEach { (label, pkg) ->
            arr.put(JSONObject().put("label", label).put("package", pkg))
        }
        return JSONObject().put("count", arr.length()).put("apps", arr)
    }

    @SuppressLint("MissingPermission")
    fun getLocation(context: Context): JSONObject {
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            return JSONObject().put("ok", false).put("error", "Location permission not granted")
        }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return JSONObject().put("ok", false).put("error", "LocationManager unavailable")
        val providers = buildList {
            if (hasFine) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        var best: Location? = null
        for (p in providers) {
            val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
            if (best == null || loc.time > best.time) best = loc
        }
        return if (best != null) {
            JSONObject()
                .put("ok", true)
                .put("latitude", best.latitude)
                .put("longitude", best.longitude)
                .put("accuracy_m", best.accuracy)
                .put("provider", best.provider ?: "unknown")
                .put("timestamp_ms", best.time)
        } else {
            JSONObject().put("ok", false).put("error", "No cached location available yet")
        }
    }

    suspend fun readSensor(context: Context, sensorType: Int, timeoutMs: Long = 1500L): JSONObject =
        withContext(Dispatchers.Main.immediate) {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
                ?: return@withContext JSONObject().put("ok", false).put("error", "SensorManager unavailable")
            val sensor = sm.getDefaultSensor(sensorType)
                ?: return@withContext JSONObject().put("ok", false).put("error", "Sensor not present on this device")

            val result = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<FloatArray> { cont ->
                    val listener = object : SensorEventListener {
                        override fun onSensorChanged(event: SensorEvent) {
                            sm.unregisterListener(this)
                            if (cont.isActive) cont.resume(event.values.copyOf())
                        }
                        override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
                    }
                    val ok = sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                    if (!ok && cont.isActive) {
                        sm.unregisterListener(listener)
                        cont.resume(FloatArray(0))
                    }
                    cont.invokeOnCancellation { sm.unregisterListener(listener) }
                }
            } ?: return@withContext JSONObject().put("ok", false).put("error", "Sensor timed out")

            val vals = JSONArray()
            result.forEach { vals.put(it.toDouble()) }
            JSONObject()
                .put("ok", result.isNotEmpty())
                .put("sensor", sensor.name)
                .put("type", sensorType)
                .put("values", vals)
        }

    suspend fun getStepCount(context: Context): JSONObject {
        if (Build.VERSION.SDK_INT >= 29 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
        ) {
            return JSONObject().put("ok", false).put("error", "ACTIVITY_RECOGNITION permission not granted")
        }
        val r = readSensor(context, Sensor.TYPE_STEP_COUNTER, 1800L)
        if (!r.optBoolean("ok")) return r
        val steps = r.optJSONArray("values")?.optDouble(0, 0.0)?.toLong() ?: 0L
        return JSONObject().put("ok", true).put("steps_since_boot", steps)
    }

    suspend fun readSensorsSummary(context: Context): JSONObject {
        val out = JSONObject()
        val types = listOf(
            "accelerometer" to Sensor.TYPE_ACCELEROMETER,
            "light_lux" to Sensor.TYPE_LIGHT,
            "proximity_cm" to Sensor.TYPE_PROXIMITY,
            "gyroscope" to Sensor.TYPE_GYROSCOPE
        )
        for ((name, type) in types) {
            out.put(name, readSensor(context, type, 700L))
        }
        return out
    }
}
