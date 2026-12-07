package io.github.tatata17.m2tsremote

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MenuItem
import android.widget.ScrollView
import android.widget.TextView

/** PC のログを、流れるままに見る画面 */
class LogActivity : Activity() {
    companion object {
        private const val INTERVAL_MS = 3000L
        private const val MAX_CHARS = 150_000
    }

    private lateinit var scroll: ScrollView
    private lateinit var text: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { load() }
    private var after = 0
    private var resumed = false
    private var loading = false
    private val buffer = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        val pad = (8 * resources.displayMetrics.density).toInt()
        text = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(pad, pad, pad, pad)
            text = "読みこんでいます..."
        }
        scroll = ScrollView(this).apply { addView(text) }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        load()
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun load() {
        handler.removeCallbacks(tick)
        if (!resumed || loading) return
        loading = true
        val from = after
        Background.run({ Api.from(this).get("/api/log?after=$from") }, { json ->
            loading = false
            val seq = json.optInt("seq")
            if (seq < after) {            // PC の側で、アプリが起動しなおされた: 最初から読みなおす
                after = 0
                buffer.setLength(0)
            } else {
                val lines = json.optJSONArray("lines")
                val atBottom = scroll.scrollY + scroll.height >= text.height - 80
                if (lines != null && lines.length() > 0) {
                    for (i in 0 until lines.length()) buffer.append(lines.optString(i)).append('\n')
                    if (buffer.length > MAX_CHARS) buffer.delete(0, buffer.length - MAX_CHARS)
                    text.text = buffer
                    if (atBottom) scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
                } else if (buffer.isEmpty()) {
                    text.text = "(まだ、ログはありません)"
                }
                after = seq
            }
            if (resumed) handler.postDelayed(tick, INTERVAL_MS)
        }, { message ->
            loading = false
            if (buffer.isEmpty()) text.text = message
            if (resumed) handler.postDelayed(tick, INTERVAL_MS * 2)
        })
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
