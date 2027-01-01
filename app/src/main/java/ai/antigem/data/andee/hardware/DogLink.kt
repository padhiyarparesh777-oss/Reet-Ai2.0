package ai.antigem.data.andee.hardware

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Phase 5: USB Serial Dongle controller for robot dogs (CH340, CP210x, FTDI, CDC-ACM).
 * Exposes safe motion primitives: status, move, turn, pose, speed, calibrate, stop, sequence.
 */
object DogLink {
    // Common USB-UART bridge vendor IDs
    private val KNOWN_VIDS = setOf(
        0x1A86, // CH340 / CH341 / CH9102
        0x10C4, // Silicon Labs CP210x
        0x0403, // FTDI
        0x2341, // Arduino
        0x303A  // Espressif ESP32 USB-CDC
    )

    private var connection: UsbDeviceConnection? = null
    private var usbInterface: UsbInterface? = null
    private var epOut: UsbEndpoint? = null
    private var epIn: UsbEndpoint? = null
    @Volatile private var connectedDeviceName: String = ""
    @Volatile private var speedLevel: Int = 50

    fun findDongle(context: Context): UsbDevice? {
        val mgr = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return null
        return mgr.deviceList.values.firstOrNull { dev ->
            dev.vendorId in KNOWN_VIDS ||
                (0 until dev.interfaceCount).any { dev.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }
        }
    }

    fun statusJson(context: Context): JSONObject {
        val mgr = context.getSystemService(Context.USB_SERVICE) as? UsbManager
        val list = JSONArray()
        mgr?.deviceList?.values?.forEach { d ->
            list.put(
                JSONObject()
                    .put("name", d.deviceName)
                    .put("vendor_id", "0x${d.vendorId.toString(16)}")
                    .put("product_id", "0x${d.productId.toString(16)}")
                    .put("has_permission", mgr.hasPermission(d))
            )
        }
        return JSONObject()
            .put("connected", connection != null)
            .put("device", connectedDeviceName)
            .put("speed", speedLevel)
            .put("usb_devices", list)
    }

    fun ensureOpen(context: Context): JSONObject {
        if (connection != null && epOut != null) return JSONObject().put("ok", true).put("device", connectedDeviceName)
        val mgr = context.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return JSONObject().put("ok", false).put("error", "UsbManager unavailable")
        val dev = findDongle(context)
            ?: return JSONObject().put("ok", false).put("error", "No USB robot-dog dongle attached")
        if (!mgr.hasPermission(dev)) {
            return JSONObject().put("ok", false).put("error", "USB permission required for ${dev.deviceName}")
        }
        for (i in 0 until dev.interfaceCount) {
            val intf = dev.getInterface(i)
            var out: UsbEndpoint? = null
            var inp: UsbEndpoint? = null
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_OUT) out = ep else inp = ep
                }
            }
            if (out != null) {
                val conn = mgr.openDevice(dev) ?: return JSONObject().put("ok", false).put("error", "Failed to open USB device")
                if (!conn.claimInterface(intf, true)) {
                    conn.close()
                    return JSONObject().put("ok", false).put("error", "Failed to claim USB interface")
                }
                connection = conn
                usbInterface = intf
                epOut = out
                epIn = inp
                connectedDeviceName = dev.deviceName
                return JSONObject().put("ok", true).put("device", connectedDeviceName)
            }
        }
        return JSONObject().put("ok", false).put("error", "No bulk USB serial endpoint found")
    }

    fun send(context: Context, command: String): JSONObject {
        val open = ensureOpen(context)
        if (!open.optBoolean("ok")) return open
        val conn = connection ?: return JSONObject().put("ok", false).put("error", "Not connected")
        val out = epOut ?: return JSONObject().put("ok", false).put("error", "No TX endpoint")
        val bytes = (command.trim() + "\n").toByteArray(StandardCharsets.US_ASCII)
        val written = conn.bulkTransfer(out, bytes, bytes.size, 800)
        if (written < 0) return JSONObject().put("ok", false).put("error", "USB bulkTransfer failed")

        val ack = epIn?.let { inp ->
            val buf = ByteArray(256)
            val n = conn.bulkTransfer(inp, buf, buf.size, 300)
            if (n > 0) String(buf, 0, n, StandardCharsets.US_ASCII).trim() else ""
        }.orEmpty()
        return JSONObject().put("ok", true).put("sent", command.trim()).put("bytes", written).put("ack", ack)
    }

    fun move(context: Context, direction: String, seconds: Double = 1.0): JSONObject {
        val d = direction.trim().lowercase()
        if (d !in setOf("forward", "backward", "left", "right")) {
            return JSONObject().put("ok", false).put("error", "direction must be forward/backward/left/right")
        }
        return send(context, "MOVE $d ${"%.1f".format(seconds.coerceIn(0.1, 10.0))} $speedLevel")
    }

    fun turn(context: Context, angleDeg: Int): JSONObject =
        send(context, "TURN ${angleDeg.coerceIn(-180, 180)} $speedLevel")

    fun pose(context: Context, name: String): JSONObject =
        send(context, "POSE ${name.trim().lowercase()}")

    fun setSpeed(value: Int): JSONObject {
        speedLevel = value.coerceIn(10, 100)
        return JSONObject().put("ok", true).put("speed", speedLevel)
    }

    fun calibrate(context: Context): JSONObject = send(context, "CALIBRATE")
    fun stop(context: Context): JSONObject = send(context, "STOP")

    fun close() {
        runCatching { usbInterface?.let { connection?.releaseInterface(it) } }
        runCatching { connection?.close() }
        connection = null
        usbInterface = null
        epOut = null
        epIn = null
        connectedDeviceName = ""
    }
}
