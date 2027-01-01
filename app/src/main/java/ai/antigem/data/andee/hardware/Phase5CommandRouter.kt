package ai.antigem.data.andee.hardware

import android.content.Context
import java.util.Locale

/**
 * Phase 5 voice/text command router: QR/Barcode scanner, Camera Look status, DogLink robot dog control.
 */
object Phase5CommandRouter {

    fun tryHandle(context: Context, raw: String): String? {
        val text = raw.trim()
        val t = text.lowercase(Locale.ROOT)
        if (t.isEmpty()) return null

        // QR / Barcode scan
        if (Regex("""\b(scan\s+qr|scan\s+barcode|qr\s+scan|barcode\s+scan|qr\s+scanner)\b""").containsMatchIn(t)) {
            val r = ScanResultStore.launch(context)
            return if (r.optBoolean("ok")) "QR / Barcode scanner khol diya!" else "Scanner fail: ${r.optString("error")}"
        }
        if (Regex("""\b(last\s+scan|scanned\s+result|last\s+qr)\b""").containsMatchIn(t)) {
            return ScanResultStore.lastResult.value?.let { "Last scan: $it" } ?: "Abhi kuch scan nahi hua hai."
        }

        // Camera Look
        if (Regex("""\b(camera\s+look\s+status|look\s+status)\b""").containsMatchIn(t)) {
            val s = CameraLookHelper.statusJson(context)
            return "Camera perm=${s.optBoolean("camera_permission")}, snapshot=${s.optBoolean("has_snapshot")}"
        }

        // DogLink commands
        if (t == "dog status") {
            val s = DogLink.statusJson(context)
            val n = s.optJSONArray("usb_devices")?.length() ?: 0
            return "DogLink: connected=${s.optBoolean("connected")}, speed=${s.optInt("speed")}, usb_devices=$n"
        }
        if (t == "dog stop") {
            val r = DogLink.stop(context)
            return if (r.optBoolean("ok")) "Dog stop bhej diya!" else "DogLink: ${r.optString("error")}"
        }
        if (t == "dog calibrate") {
            val r = DogLink.calibrate(context)
            return if (r.optBoolean("ok")) "Dog calibrate bhej diya!" else "DogLink: ${r.optString("error")}"
        }
        Regex("""^dog\s+move\s+(forward|backward|left|right)(?:\s+([0-9.]+))?$""").find(t)?.let { m ->
            val secs = m.groupValues[2].toDoubleOrNull() ?: 1.0
            val r = DogLink.move(context, m.groupValues[1], secs)
            return if (r.optBoolean("ok")) "Dog move ${m.groupValues[1]} (${secs}s)!" else "DogLink: ${r.optString("error")}"
        }
        Regex("""^dog\s+turn\s+(-?\d+)$""").find(t)?.let { m ->
            val r = DogLink.turn(context, m.groupValues[1].toIntOrNull() ?: 90)
            return if (r.optBoolean("ok")) "Dog turn ${m.groupValues[1]}°!" else "DogLink: ${r.optString("error")}"
        }
        Regex("""^dog\s+pose\s+([a-z]+)$""").find(t)?.let { m ->
            val r = DogLink.pose(context, m.groupValues[1])
            return if (r.optBoolean("ok")) "Dog pose '${m.groupValues[1]}'!" else "DogLink: ${r.optString("error")}"
        }
        Regex("""^dog\s+speed\s+(\d+)$""").find(t)?.let { m ->
            val r = DogLink.setSpeed(m.groupValues[1].toIntOrNull() ?: 50)
            return "Dog speed set: ${r.optInt("speed")}"
        }

        return null
    }
}
