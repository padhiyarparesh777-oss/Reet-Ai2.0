package ai.antigem.data.andee.brain

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Phase 4: Versioned HTML/SVG/JS Stage Card store (capped at 100 artifacts) + sandboxed WebView viewer.
 */
object StageCardStore {
    private const val MAX_CARDS = 100

    private fun dir(context: Context): File = File(context.filesDir, "andee/stage_cards").apply { mkdirs() }
    private fun indexFile(context: Context): File = File(dir(context), "index.json")

    private fun loadIndex(context: Context): JSONArray {
        val f = indexFile(context)
        if (!f.exists()) return JSONArray()
        return runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
    }

    fun save(context: Context, title: String, html: String): JSONObject {
        val id = UUID.randomUUID().toString().take(8)
        val file = File(dir(context), "$id.html")
        file.writeText(html)
        val entry = JSONObject()
            .put("id", id)
            .put("title", title.trim().ifEmpty { "Stage Card" })
            .put("path", file.absolutePath)
            .put("created_at_ms", System.currentTimeMillis())

        val old = loadIndex(context)
        val next = JSONArray().put(entry)
        for (i in 0 until old.length().coerceAtMost(MAX_CARDS - 1)) next.put(old.getJSONObject(i))
        indexFile(context).writeText(next.toString(2))
        return JSONObject().put("ok", true).put("card", entry)
    }

    fun get(context: Context, id: String): JSONObject {
        val f = File(dir(context), "$id.html")
        if (!f.exists()) return JSONObject().put("ok", false).put("error", "Card '$id' not found")
        return JSONObject().put("ok", true).put("id", id).put("html", f.readText())
    }

    fun listJson(context: Context, limit: Int = 20): JSONObject {
        val arr = loadIndex(context)
        val out = JSONArray()
        for (i in 0 until arr.length().coerceAtMost(limit.coerceIn(1, MAX_CARDS))) out.put(arr.getJSONObject(i))
        return JSONObject().put("count", out.length()).put("cards", out)
    }

    fun openCard(context: Context, title: String, html: String): JSONObject {
        val saved = save(context, title, html)
        val card = saved.optJSONObject("card") ?: return saved
        val intent = Intent(context, AndeeStageActivity::class.java).apply {
            putExtra(AndeeStageActivity.EXTRA_TITLE, card.optString("title"))
            putExtra(AndeeStageActivity.EXTRA_PATH, card.optString("path"))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return saved
    }
}

class AndeeStageActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TITLE = "stage_title"
        const val EXTRA_PATH = "stage_path"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Stage Card" }
        val path = intent.getStringExtra(EXTRA_PATH).orEmpty()
        val html = runCatching { File(path).readText() }.getOrElse { "<html><body><h3>Card not found</h3></body></html>" }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111318"))
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(32, 48, 24, 24)
            setBackgroundColor(Color.parseColor("#1A1D24"))
        }
        val titleView = TextView(this).apply {
            text = title
            textSize = 18f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { finish() }
        }
        bar.addView(titleView)
        bar.addView(closeBtn)

        val webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            loadDataWithBaseURL("https://stage.local/", html, "text/html", "UTF-8", null)
        }
        root.addView(bar)
        root.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }
}
