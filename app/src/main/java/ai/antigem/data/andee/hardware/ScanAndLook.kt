package ai.antigem.data.andee.hardware

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

/**
 * Phase 5: Interactive QR / Barcode scanner using Camera2 + ZXing core (already bundled in Reet2.0).
 * Stores the latest scan in [lastResult] so the Pet / AI agents can immediately read it.
 */
object ScanResultStore {
    private val _lastResult = MutableStateFlow<String?>(null)
    val lastResult: StateFlow<String?> = _lastResult.asStateFlow()

    @Volatile var onScanned: ((String) -> Unit)? = null

    fun record(value: String) {
        _lastResult.value = value
        onScanned?.invoke(value)
    }

    fun launch(context: Context): JSONObject {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return JSONObject().put("ok", false).put("error", "CAMERA permission not granted")
        }
        return runCatching {
            val intent = Intent(context, AndeeScanActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            JSONObject().put("ok", true).put("opened", true)
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("error", e.message ?: "Scan launch failed")
        }
    }
}

class AndeeScanActivity : ComponentActivity() {
    private lateinit var textureView: TextureView
    private lateinit var statusView: TextView
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private val reader = MultiFormatReader()
    @Volatile private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        textureView = TextureView(this)
        statusView = TextView(this).apply {
            text = "Point camera at QR / Barcode..."
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#88000000"))
            setPadding(32, 32, 32, 32)
            textSize = 16f
        }
        root.addView(textureView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(statusView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        setContentView(root)

        bgThread = HandlerThread("andee_scan").also { it.start() }
        bgHandler = Handler(bgThread!!.looper)

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = openCamera()
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            statusView.text = "Camera permission required"
            return
        }
        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: cm.cameraIdList.firstOrNull() ?: return

        imageReader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ r ->
                val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    if (done) return@setOnImageAvailableListener
                    val yBuf = img.planes[0].buffer
                    val data = ByteArray(yBuf.remaining())
                    yBuf.get(data)
                    val src = PlanarYUVLuminanceSource(data, img.width, img.height, 0, 0, img.width, img.height, false)
                    val bmp = BinaryBitmap(HybridBinarizer(src))
                    val text = runCatching { reader.decode(bmp).text }.getOrNull()
                    if (!text.isNullOrBlank()) {
                        done = true
                        ScanResultStore.record(text)
                        runOnUiThread {
                            statusView.text = "Scanned: $text"
                            finish()
                        }
                    }
                    reader.reset()
                } finally {
                    img.close()
                }
            }, bgHandler)
        }

        cm.openCamera(camId, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                cameraDevice = camera
                val st = textureView.surfaceTexture ?: return
                st.setDefaultBufferSize(640, 480)
                val previewSurface = Surface(st)
                val analyzeSurface = imageReader!!.surface
                val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(previewSurface)
                    addTarget(analyzeSurface)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                }
                @Suppress("DEPRECATION")
                camera.createCaptureSession(listOf(previewSurface, analyzeSurface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        runCatching { session.setRepeatingRequest(req.build(), null, bgHandler) }
                    }
                    override fun onConfigureFailed(session: CameraCaptureSession) {}
                }, bgHandler)
            }
            override fun onDisconnected(camera: CameraDevice) { camera.close() }
            override fun onError(camera: CameraDevice, error: Int) { camera.close() }
        }, bgHandler)
    }

    override fun onDestroy() {
        runCatching { captureSession?.close() }
        runCatching { cameraDevice?.close() }
        runCatching { imageReader?.close() }
        runCatching { bgThread?.quitSafely() }
        super.onDestroy()
    }
}

/**
 * Phase 5: Hands-free single-frame Camera2 JPEG capture helper for AI vision ("Look" feature).
 */
object CameraLookHelper {
    fun latestSnapshotFile(context: Context): File = File(context.cacheDir, "andee_look_latest.jpg")

    fun statusJson(context: Context): JSONObject {
        val f = latestSnapshotFile(context)
        return JSONObject()
            .put("camera_permission", ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            .put("has_snapshot", f.exists())
            .put("snapshot_path", f.absolutePath)
            .put("snapshot_bytes", if (f.exists()) f.length() else 0L)
    }
}
