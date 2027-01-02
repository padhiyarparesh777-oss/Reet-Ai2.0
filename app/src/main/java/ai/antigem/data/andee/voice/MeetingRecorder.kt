package ai.antigem.data.andee.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Phase 3: On-device Meeting Recorder (.m4a AAC) with metadata index & note attachment.
 */
object MeetingRecorder {
    private val lock = Any()
    @Volatile private var recorder: MediaRecorder? = null
    @Volatile private var activeFile: File? = null
    @Volatile private var activeTitle: String = ""
    @Volatile private var startedAtMs: Long = 0L

    val isRecording: Boolean get() = recorder != null

    private fun meetingsDir(context: Context): File = File(context.filesDir, "andee/meetings").apply { mkdirs() }
    private fun indexFile(context: Context): File = File(meetingsDir(context), "index.json")

    private fun loadIndex(context: Context): JSONArray {
        val f = indexFile(context)
        if (!f.exists()) return JSONArray()
        return runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
    }

    private fun saveIndex(context: Context, arr: JSONArray) {
        indexFile(context).writeText(arr.toString(2))
    }

    fun start(context: Context, title: String = ""): JSONObject = synchronized(lock) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return@synchronized JSONObject().put("ok", false).put("error", "RECORD_AUDIO permission missing")
        }
        if (isRecording) {
            return@synchronized JSONObject().put("ok", true).put("already_recording", true).put("title", activeTitle)
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val cleanTitle = title.trim().ifEmpty { "Meeting $stamp" }
        val outFile = File(meetingsDir(context), "meeting_$stamp.m4a")

        runCatching {
            val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(64_000)
            rec.setAudioSamplingRate(16_000)
            rec.setOutputFile(outFile.absolutePath)
            rec.prepare()
            rec.start()
            recorder = rec
            activeFile = outFile
            activeTitle = cleanTitle
            startedAtMs = System.currentTimeMillis()
            JSONObject()
                .put("ok", true)
                .put("recording", true)
                .put("title", cleanTitle)
                .put("file", outFile.absolutePath)
        }.getOrElse { e ->
            runCatching { recorder?.release() }
            recorder = null
            JSONObject().put("ok", false).put("error", e.message ?: "Recorder start failed")
        }
    }

    fun stop(context: Context, note: String = ""): JSONObject = synchronized(lock) {
        val rec = recorder ?: return@synchronized JSONObject().put("ok", false).put("error", "No active meeting recording")
        val f = activeFile
        val title = activeTitle
        val started = startedAtMs
        val ended = System.currentTimeMillis()
        val durationSec = ((ended - started) / 1000L).coerceAtLeast(0L)

        recorder = null
        activeFile = null
        activeTitle = ""
        startedAtMs = 0L

        runCatching { rec.stop() }
        runCatching { rec.release() }

        val entry = JSONObject()
            .put("title", title)
            .put("file", f?.absolutePath.orEmpty())
            .put("started_at_ms", started)
            .put("ended_at_ms", ended)
            .put("duration_sec", durationSec)
            .put("size_bytes", f?.length() ?: 0L)
            .put("note", note)

        val arr = loadIndex(context)
        val next = JSONArray().put(entry)
        for (i in 0 until arr.length().coerceAtMost(99)) next.put(arr.getJSONObject(i))
        saveIndex(context, next)

        JSONObject().put("ok", true).put("recording", false).put("meeting", entry)
    }

    fun statusJson(): JSONObject = JSONObject()
        .put("recording", isRecording)
        .put("title", activeTitle)
        .put("elapsed_sec", if (isRecording) (System.currentTimeMillis() - startedAtMs) / 1000L else 0L)

    fun listJson(context: Context, limit: Int = 20): JSONObject {
        val arr = loadIndex(context)
        val out = JSONArray()
        for (i in 0 until arr.length().coerceAtMost(limit.coerceIn(1, 100))) {
            out.put(arr.getJSONObject(i))
        }
        return JSONObject().put("count", out.length()).put("meetings", out)
    }
}
