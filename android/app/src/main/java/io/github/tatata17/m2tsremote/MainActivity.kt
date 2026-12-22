package io.github.tatata17.m2tsremote

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** PC の一覧の1行 */
class Row(json: JSONObject) {
    val id: String = json.optString("id")
    val file: String = json.optString("file")
    val program: String = json.optString("program")
    val channel: String = json.optString("channel")
    val date: String = json.optString("date")
    val converted: Boolean = json.optBoolean("converted")
    val preset: String = json.optString("preset")
    val status: String = json.optString("status")
    val diag: String = json.optString("diag")
    /** 変換済みで、元のファイル(m2ts など)を削除してよい行(PC の側の判定) */
    val deletable: Boolean = json.optBoolean("deletable")
}

/**
 * 画面は1つ。上に状態、まんなかに4つのページ(録画・ログ・フォルダ・設定)、下にタブ。
 * ページは横に並んでいて、指の動きに合わせて左右にずれる(下のタブを押しても切りかわる)。
 */
class MainActivity : Activity() {
    companion object {
        private const val STATE_INTERVAL_MS = 4000L
        private const val LOG_INTERVAL_MS = 3000L
        private const val LOG_MAX_CHARS = 120_000
        private const val FOLDERS_SHOWN = 300
        private const val REQUEST_SCAN = 1
        private const val RELEASES_API = "https://api.github.com/repos/tatata17/m2ts-encoder/releases?per_page=40"
        private const val TAG_PREFIX = "remote-v"
        private const val INSTALL_ACTION = "io.github.tatata17.m2tsremote.INSTALL_RESULT"
    }

    // ---- 色
    private val cPrimary = 0xFF0E7C6B.toInt()
    private val cBackground = 0xFFF2F5F4.toInt()
    private val cCard = 0xFFFFFFFF.toInt()
    private val cText = 0xFF1C2127.toInt()
    private val cSub = 0xFF5E6978.toInt()
    private val cLine = 0xFFDCE3E1.toInt()
    private val cGood = 0xFF2E7D32.toInt()
    private val cBad = 0xFFC62828.toInt()
    private val cWarn = 0xFF9A6200.toInt()
    private val cBusy = 0xFF1B5E9B.toInt()

    // ---- 画面の部品
    private val tabOrder = listOf("rec", "log", "folder", "settings")
    private val tabNames = mapOf("rec" to "録画", "log" to "ログ", "folder" to "フォルダ", "settings" to "設定")
    private var tab = "rec"
    private val tabViews = HashMap<String, TextView>()
    private lateinit var pager: ViewPager
    private lateinit var status: TextView
    private lateinit var stopButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var actionBar: LinearLayout

    private lateinit var recInfo: TextView
    private lateinit var recCount: TextView
    private lateinit var onlyNewButton: Button
    private lateinit var selectAllButton: Button
    private lateinit var recList: ListView
    private val adapter = RowAdapter()

    private lateinit var resultCard: LinearLayout
    private lateinit var resultText: TextView
    private lateinit var deleteButton: Button
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView

    private lateinit var folderBox: LinearLayout
    private lateinit var addressEdit: EditText
    private lateinit var codeEdit: EditText
    private lateinit var setupResult: TextView
    private lateinit var testButton: Button
    private lateinit var updateNote: TextView
    private var updating = false

    // ---- 状態
    private val handler = Handler(Looper.getMainLooper())
    private val stateTick = Runnable { loadState() }
    private val logTick = Runnable { loadLog() }
    private var resumed = false
    private var loadingState = false
    private var loadingLog = false
    private var busy = false                       // 頼みを送っている途中(ボタンを二度押しさせない)
    private var state: JSONObject? = null
    private var problem: String? = null             // つながらない理由(つながっていれば null)
    private var allRows: List<Row> = emptyList()
    private var shownRows: List<Row> = emptyList()
    private val selected = LinkedHashSet<String>()
    private var presets: List<String> = emptyList()
    private var onlyNew = true
    private var logAfter = 0
    private val logBuffer = StringBuilder()
    private var browsePath: String? = null          // フォルダのページで見ている場所(null = まだ見ていない)
    private var browseData: JSONObject? = null
    private var browseLoading = false
    private var browseRecursive = false

    // ------------------------------------------------------------------
    // 起動
    // ------------------------------------------------------------------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onlyNew = Prefs.onlyNew(this)
        buildUi()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 601)
        }
        showTab(if (Prefs.isSet(this)) "rec" else "settings")
        useLink(intent?.dataString)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == INSTALL_ACTION) {
            installResult(intent)
            return
        }
        useLink(intent?.dataString)                // ほかの QR コードのアプリから、リンクで開かれたとき
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        loadState()
        if (tab == "log") loadLog()
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(stateTick)
        handler.removeCallbacks(logTick)
        super.onPause()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    // ------------------------------------------------------------------
    // 部品
    // ------------------------------------------------------------------
    private fun rounded(color: Int, radius: Int, stroke: Int = 0): GradientDrawable = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun styledButton(label: String, filled: Boolean, action: () -> Unit): Button = Button(this).apply {
        text = label; isAllCaps = false; textSize = 14f; stateListAnimator = null
        minHeight = dp(44); minimumHeight = dp(44); setPadding(dp(14), dp(8), dp(14), dp(8))
        setTextColor(if (filled) 0xFFFFFFFF.toInt() else cPrimary)
        val shape = if (filled) rounded(cPrimary, 8) else rounded(cCard, 8, cPrimary)
        background = RippleDrawable(ColorStateList.valueOf(0x33000000), shape, null)
        setOnClickListener { action() }
    }

    private fun primaryButton(label: String, action: () -> Unit) = styledButton(label, true, action)
    private fun secondaryButton(label: String, action: () -> Unit) = styledButton(label, false, action)

    private fun setEnabledLook(button: Button, enabled: Boolean) { button.isEnabled = enabled; button.alpha = if (enabled) 1f else 0.45f }

    private fun label(text: String, size: Float = 14f, color: Int = cText, bold: Boolean = false): TextView = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = rounded(cCard, 10, cLine)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun block(box: LinearLayout, view: View, top: Int = 10) {
        box.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
    }

    private fun heading(box: LinearLayout, text: String) { block(box, label(text, 17f, cText, true), 14) }

    private fun note(box: LinearLayout, text: String) { block(box, label(text, 13f, cSub), 6) }

    private fun chip(text: String, color: Int): TextView = TextView(this).apply {
        this.text = text; textSize = 12f; setTextColor(color); setTypeface(typeface, Typeface.BOLD)
        background = rounded((color and 0x00FFFFFF) or 0x1F000000, 12)
        setPadding(dp(10), dp(3), dp(10), dp(3))
    }

    private fun buttonRow(vararg buttons: Button): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        buttons.forEachIndexed { i, b ->
            addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(8) })
        }
    }

    private fun page(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(2), dp(14), dp(16))
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun alert(title: String, message: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("閉じる", null).show()
    }

    // ------------------------------------------------------------------
    // 画面の骨組み
    // ------------------------------------------------------------------
    private fun buildUi() {
        window.statusBarColor = cPrimary
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(cBackground) }

        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(cPrimary); setPadding(dp(16), dp(12), dp(16), dp(12)) }
        header.addView(label("m2ts リモコン", 20f, 0xFFFFFFFF.toInt(), true))
        root.addView(header)

        val statusCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(cCard); setPadding(dp(16), dp(10), dp(16), dp(10)) }
        val statusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        status = label("起動中…", 14f, cText)
        stopButton = secondaryButton("中止") { confirmStop() }.apply { visibility = View.GONE }
        statusRow.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        statusRow.addView(stopButton, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true; visibility = View.GONE; indeterminateTintList = ColorStateList.valueOf(cPrimary)
        }
        statusCard.addView(statusRow)
        statusCard.addView(progressBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        root.addView(statusCard)
        root.addView(View(this).apply { setBackgroundColor(cLine) }, LinearLayout.LayoutParams(-1, dp(1)))

        val pageViews = listOf(buildRecPage(), buildLogPage(), buildFolderPage(), buildSettingsPage())
        pager = ViewPager(this).apply {
            offscreenPageLimit = tabOrder.size      // 隣のページも作ったままにして、ずらしている途中でも中身が見えるようにする
            adapter = object : PagerAdapter() {
                override fun getCount(): Int = pageViews.size
                override fun isViewFromObject(view: View, obj: Any): Boolean = view === obj
                override fun instantiateItem(container: ViewGroup, position: Int): Any {
                    val v = pageViews[position]
                    (v.parent as? ViewGroup)?.removeView(v)
                    container.addView(v)
                    return v
                }
                override fun destroyItem(container: ViewGroup, position: Int, obj: Any) { container.removeView(obj as View) }
            }
            addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
                override fun onPageSelected(position: Int) {
                    val key = tabOrder[position]
                    if (key != tab) {               // 指でずらして切りかえたとき
                        hideKeyboard()
                        tab = key; enterTab()
                    }
                }
            })
        }
        root.addView(pager, LinearLayout.LayoutParams(-1, 0, 1f))

        actionBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(cCard); setPadding(dp(14), dp(8), dp(14), dp(8)); visibility = View.GONE }
        root.addView(actionBar)

        root.addView(View(this).apply { setBackgroundColor(cLine) }, LinearLayout.LayoutParams(-1, dp(1)))
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(cCard) }
        for (key in tabOrder) {
            val t = TextView(this).apply {
                text = tabNames[key]; textSize = 13f; gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(14))
                background = RippleDrawable(ColorStateList.valueOf(0x22000000), ColorDrawable(cCard), null)
                setOnClickListener { showTab(key) }
            }
            tabViews[key] = t
            tabs.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(tabs)
        setContentView(root)
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(pager.windowToken, 0)
    }

    private fun showTab(key: String) {
        tab = key
        val index = tabOrder.indexOf(key)
        if (pager.currentItem != index) pager.setCurrentItem(index, true)
        enterTab()
    }

    /** ページが切りかわったあと: タブの見た目と、下のボタンを合わせる。そのページに要るものを読みはじめる */
    private fun enterTab() {
        for ((key, view) in tabViews) {
            val on = key == tab
            view.setTextColor(if (on) cPrimary else cSub)
            view.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
        }
        updateAction()
        handler.removeCallbacks(logTick)
        if (tab == "log") loadLog()
        if (tab == "folder" && browsePath == null && state != null) browse(state?.optString("folder") ?: "")
    }

    private fun setAction(button: Button?) {
        actionBar.removeAllViews()
        if (button == null) { actionBar.visibility = View.GONE; return }
        actionBar.addView(button, LinearLayout.LayoutParams(-1, -2))
        actionBar.visibility = View.VISIBLE
    }

    /** 下のボタン(そのページの、いちばん大事な操作) */
    private fun updateAction() {
        val current = state
        val idle = current != null && !busy && !current.optBoolean("encoding") && !current.optBoolean("scanning")
        when (tab) {
            "rec" -> {
                val waiting = allRows.count { it.preset.isNotEmpty() && it.id !in selected }
                if (selected.isEmpty() && waiting == 0) { setAction(null); return }
                val text = if (selected.isNotEmpty()) "選んだ ${selected.size} 件をエンコードする" else "設定済みの $waiting 件をエンコードする"
                val button = primaryButton(text) { chooseAndStart() }
                setEnabledLook(button, idle)
                setAction(button)
            }
            "folder" -> {
                val here = browseData?.optString("path") ?: ""
                if (here.isEmpty()) { setAction(null); return }
                val button = primaryButton("このフォルダをスキャンする") {
                    send("/api/scan", JSONObject().put("folder", here).put("recursive", browseRecursive), "スキャンを始めました") {
                        selected.clear(); showTab("rec")
                    }
                }
                setEnabledLook(button, idle)
                setAction(button)
            }
            else -> setAction(null)
        }
    }

    // ------------------------------------------------------------------
    // ページ: 録画
    // ------------------------------------------------------------------
    private fun buildRecPage(): View {
        val top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(2), dp(14), dp(8)) }
        recInfo = label("", 13f, cSub)
        block(top, recInfo, 12)
        onlyNewButton = secondaryButton("") {
            onlyNew = !onlyNew
            Prefs.setOnlyNew(this, onlyNew)
            showRows()
        }
        selectAllButton = secondaryButton("") {
            val all = shownRows.isNotEmpty() && shownRows.all { it.id in selected }
            if (all) shownRows.forEach { selected.remove(it.id) } else shownRows.forEach { selected.add(it.id) }
            refreshRows()
        }
        block(top, buttonRow(onlyNewButton, selectAllButton), 8)
        deleteButton = secondaryButton("") { confirmDelete() }
        deleteButton.setTextColor(cBad)
        block(top, deleteButton, 8)
        recCount = label("", 13f, cSub)
        block(top, recCount, 8)
        recList = ListView(this).apply {
            adapter = this@MainActivity.adapter
            divider = ColorDrawable(0x00000000); dividerHeight = dp(8)
            setPadding(dp(14), 0, dp(14), dp(16)); clipToPadding = false
            selector = ColorDrawable(0x00000000)
            cacheColorHint = 0x00000000
        }
        refreshLabels()                             // PC とつなぐ前でも、ボタンの文字が出ているように
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(top)
            addView(recList, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun showRows() {
        shownRows = if (onlyNew) allRows.filter { !it.converted || it.preset.isNotEmpty() || it.id in selected } else allRows
        refreshRows()
    }

    private fun refreshRows() {
        adapter.notifyDataSetChanged()
        refreshLabels()
        updateAction()
    }

    /** 録画のページの、ボタンの文字と、件数の表示 */
    private fun refreshLabels() {
        onlyNewButton.text = if (onlyNew) "未変換だけ ✓" else "未変換だけ"
        val all = shownRows.isNotEmpty() && shownRows.all { it.id in selected }
        selectAllButton.text = if (all) "選択を解除" else "すべて選択(${shownRows.size} 件)"
        setEnabledLook(selectAllButton, shownRows.isNotEmpty())
        val targets = deleteTargets()
        deleteButton.text = if (selected.isNotEmpty()) "選んだうち変換済み ${targets.size} 件の元ファイルを削除" else "変換済み ${targets.size} 件の元ファイルを削除"
        deleteButton.visibility = if (state == null) View.GONE else View.VISIBLE
        deleteButton.alpha = if (targets.isEmpty()) 0.45f else 1f
        val waiting = allRows.count { it.preset.isNotEmpty() }
        val parts = ArrayList<String>()
        parts.add("${shownRows.size} 件")
        if (selected.isNotEmpty()) parts.add("選択 ${selected.size} 件")
        if (waiting > 0) parts.add("設定済み $waiting 件")
        recCount.text = when {
            state == null -> "PC とつなぐと、ここに録画の一覧が出ます。"
            allRows.isEmpty() -> "PC の一覧には、録画がありません。「フォルダ」で、録画のあるフォルダを選んでください。"
            shownRows.isEmpty() -> "未変換の録画は、ありません(「未変換だけ」を外すと、ぜんぶ出ます)。"
            else -> parts.joinToString(" ／ ")
        }
    }

    private inner class RowAdapter : BaseAdapter() {
        override fun getCount(): Int = shownRows.size
        override fun getItem(position: Int): Any = shownRows[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val holder: Holder
            val view: View
            if (convertView == null) {
                val box = CheckBox(this@MainActivity).apply {
                    buttonTintList = ColorStateList.valueOf(cPrimary); isClickable = false; isFocusable = false
                }
                val title = label("", 15f, cText, true)
                val sub = label("", 12f, cSub)
                val chips = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(5), 0, 0) }
                val texts = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(title); addView(sub); addView(chips)
                }
                view = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    background = RippleDrawable(ColorStateList.valueOf(0x22000000), rounded(cCard, 10, cLine), null)
                    setPadding(dp(6), dp(10), dp(14), dp(10))
                    addView(box)
                    addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
                }
                holder = Holder(box, title, sub, chips)
                view.tag = holder
            } else {
                view = convertView
                holder = convertView.tag as Holder
            }
            val row = shownRows[position]
            holder.box.isChecked = row.id in selected
            holder.title.text = row.program.ifBlank { row.file }
            holder.title.setTextColor(if (row.converted && row.preset.isEmpty()) cSub else cText)
            val parts = ArrayList<String>()
            if (row.date.isNotEmpty()) parts.add(row.date)
            if (row.channel.isNotEmpty()) parts.add(row.channel)
            if (row.program.isNotBlank()) parts.add(row.file)
            holder.sub.text = parts.joinToString("  ")
            holder.chips.removeAllViews()
            val marks = ArrayList<Pair<String, Int>>()
            when {
                row.status == "エンコード中" -> marks.add("エンコード中" to cBusy)
                row.status == "失敗" || row.status == "エラー" || row.status == "退避失敗" -> marks.add(row.status to cBad)
                row.status.isNotEmpty() && row.status != "待機中" -> marks.add(row.status to cSub)
            }
            if (row.diag.isNotEmpty() && row.diag != "-") marks.add(("診断: " + row.diag) to (if (row.diag == "OK") cGood else if (row.diag.startsWith("失敗")) cBad else cWarn))
            if (row.preset.isNotEmpty() && row.status != "エンコード中") marks.add("設定済み" to cWarn)
            if (row.converted) marks.add("変換済み" to cGood)
            holder.chips.visibility = if (marks.isEmpty()) View.GONE else View.VISIBLE
            marks.forEachIndexed { i, (text, color) ->
                holder.chips.addView(chip(text, color), LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) leftMargin = dp(6) })
            }
            view.setOnClickListener {
                if (!selected.remove(row.id)) selected.add(row.id)
                refreshRows()
            }
            return view
        }
    }

    private class Holder(val box: CheckBox, val title: TextView, val sub: TextView, val chips: LinearLayout)

    // ------------------------------------------------------------------
    // ページ: ログ
    // ------------------------------------------------------------------
    private fun buildLogPage(): View {
        val box = page()
        resultCard = card().apply { visibility = View.GONE }
        resultCard.addView(label("前回のエンコードの結果", 13f, cWarn, true))
        resultText = label("", 14f, cText).apply { setPadding(0, dp(6), 0, 0) }
        resultCard.addView(resultText)
        block(box, resultCard, 12)
        heading(box, "PC のログ")
        logText = TextView(this).apply {
            typeface = Typeface.MONOSPACE; textSize = 11f; setTextColor(cText); setTextIsSelectable(true)
            text = "(このページを開いている間、PC のログを読みこみます)"
        }
        block(box, card().apply { addView(logText) }, 8)
        logScroll = ScrollView(this).apply { addView(box) }
        return logScroll
    }

    /**
     * ログの文字を入れかえる。入れかえると、表示がいちばん上へ飛んでしまう(文字を選べる欄は、入れかえのたびに先頭へ戻るため)ので、
     * 見ていた位置へ戻す。いちばん下を見ていたときだけ、新しい行に合わせて下へ進める。文字を選んでいる間は、入れかえない(次の回にまとめて出す)。
     */
    private fun showLogText(atBottom: Boolean, keepY: Int) {
        if (logText.hasSelection()) return
        logText.text = logBuffer.toString()
        val place = Runnable {
            val bottom = maxOf(0, logScroll.getChildAt(0).height - logScroll.height)
            logScroll.scrollTo(0, if (atBottom) bottom else minOf(keepY, bottom))
        }
        logScroll.scrollTo(0, keepY)
        logScroll.post(place)
        logScroll.postDelayed(place, 60)        // 文字の並べなおしが遅れて終わったときのために、もう一度
    }

    private fun loadLog() {
        handler.removeCallbacks(logTick)
        if (!resumed || tab != "log" || loadingLog || !Prefs.isSet(this)) return
        loadingLog = true
        val from = logAfter
        Background.run({ Api.from(this).get("/api/log?after=$from") }, { json ->
            loadingLog = false
            val seq = json.optInt("seq")
            if (seq < logAfter) {                  // PC の側で、アプリが起動しなおされた: 最初から読みなおす
                logAfter = 0
                logBuffer.setLength(0)
            } else {
                val lines = json.optJSONArray("lines")
                val atBottom = logScroll.scrollY + logScroll.height >= logScroll.getChildAt(0).height - dp(60)
                val keepY = logScroll.scrollY
                if (lines != null && lines.length() > 0) {
                    for (i in 0 until lines.length()) logBuffer.append(lines.optString(i)).append('\n')
                    if (logBuffer.length > LOG_MAX_CHARS) logBuffer.delete(0, logBuffer.length - LOG_MAX_CHARS)
                    showLogText(atBottom, keepY)
                } else if (logBuffer.isEmpty()) {
                    logText.text = "(まだ、ログはありません)"
                }
                logAfter = seq
            }
            if (resumed && tab == "log") handler.postDelayed(logTick, LOG_INTERVAL_MS)
        }, { message ->
            loadingLog = false
            if (logBuffer.isEmpty()) logText.text = message
            if (resumed && tab == "log") handler.postDelayed(logTick, LOG_INTERVAL_MS * 2)
        })
    }

    // ------------------------------------------------------------------
    // ページ: フォルダ
    // ------------------------------------------------------------------
    private fun buildFolderPage(): View {
        folderBox = page()
        renderFolder()
        return ScrollView(this).apply { addView(folderBox) }
    }

    private fun browse(path: String) {
        if (browseLoading) return
        browseLoading = true
        browsePath = path
        renderFolder()
        Background.run({ Api.from(this).get("/api/folders?path=" + Api.encode(path)) }, { json ->
            browseLoading = false
            browseData = json
            browsePath = json.optString("path")
            renderFolder()
            updateAction()
        }, { message ->
            browseLoading = false
            toast(message)
            if (path.isNotEmpty() && browseData == null) browse("") else renderFolder()      // 開けなかったら、ドライブの一覧から
        })
    }

    private fun renderFolder() {
        val box = folderBox
        box.removeAllViews()
        val current = state
        heading(box, "いまの対象フォルダ")
        block(box, card().apply {
            addView(label(current?.optString("folder")?.ifBlank { "(まだ、分かりません)" } ?: "(PC につながっていません)", 14f, cText, true))
            if (current?.optBoolean("recursive") == true) addView(label("サブフォルダも検索する", 12f, cSub))
        }, 8)
        val rescan = secondaryButton("いまのフォルダを、スキャンしなおす") { send("/api/scan", JSONObject(), "スキャンを始めました") { showTab("rec") } }
        setEnabledLook(rescan, current != null && !busy && !current.optBoolean("encoding") && !current.optBoolean("scanning"))
        block(box, rescan, 8)

        heading(box, "別のフォルダを選ぶ")
        val data = browseData
        if (data == null) {
            note(box, if (browseLoading) "読みこんでいます…" else "PC につながると、ここに PC のフォルダが出ます。")
            return
        }
        val here = data.optString("path")
        note(box, if (here.isEmpty()) "ドライブを選んでください。" else here)
        block(box, CheckBox(this).apply {
            text = "サブフォルダも検索する"; isChecked = browseRecursive; buttonTintList = ColorStateList.valueOf(cPrimary); setTextColor(cText)
            setOnCheckedChangeListener { _, checked -> browseRecursive = checked }
        }, 6)
        if (here.isNotEmpty()) {
            block(box, secondaryButton("↑ 上のフォルダ") { browse(data.optString("parent")) }, 8)
        }
        if (browseLoading) { note(box, "読みこんでいます…"); return }
        val folders = data.optJSONArray("folders") ?: JSONArray()
        if (folders.length() == 0) note(box, "この中に、フォルダはありません。")
        for (i in 0 until minOf(folders.length(), FOLDERS_SHOWN)) {
            val item = folders.optJSONObject(i) ?: continue
            block(box, card().apply {
                addView(label("📁 " + item.optString("name"), 15f, cText, true))
                background = RippleDrawable(ColorStateList.valueOf(0x22000000), rounded(cCard, 10, cLine), null)
                setOnClickListener { browse(item.optString("path")) }
            }, 8)
        }
        if (folders.length() > FOLDERS_SHOWN) note(box, "フォルダが多いので、はじめの $FOLDERS_SHOWN 件だけ出しています。")
        if (here.isNotEmpty()) note(box, "スキャンするフォルダを開いて、下の「このフォルダをスキャンする」を押します。")
    }

    // ------------------------------------------------------------------
    // ページ: 設定
    // ------------------------------------------------------------------
    private fun buildSettingsPage(): View {
        val box = page()
        heading(box, "PC とつなぐ")
        note(box, "PC の m2ts-encoder で、「ツール」→「プラグイン」→「スマホから操作する...」を開くと、QR コードが出ます。スマホと PC の両方で、Tailscale をつないでおいてください。")
        block(box, primaryButton("QR コードを読み取る") { startActivityForResult(Intent(this, ScanActivity::class.java), REQUEST_SCAN) }, 10)

        val manual = card()
        manual.addView(label("手で入れる", 13f, cSub, true))
        fun field(hint: String, value: String, type: Int) = EditText(this).apply {
            this.hint = hint; setText(value); inputType = type; setSingleLine(); textSize = 15f
            backgroundTintList = ColorStateList.valueOf(cPrimary)
        }
        addressEdit = field("PC のアドレス(例: 100.101.102.103:8722)", Prefs.address(this), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        codeEdit = field("合言葉(例: ABCD-EFGH-JKLM)", Prefs.code(this),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        manual.addView(addressEdit, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        manual.addView(codeEdit, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        testButton = secondaryButton("つないでみて、保存する") { testConnection() }
        manual.addView(testButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        setupResult = label("", 13f, cSub).apply { visibility = View.GONE }
        manual.addView(setupResult, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        block(box, manual, 12)

        heading(box, "このアプリ")
        val mine = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "?" } catch (e: Exception) { "?" }
        block(box, card().apply {
            addView(label("m2ts リモコン $mine", 14f, cText, true))
            addView(label("PC の m2ts-encoder を、外から操作するアプリです。", 12f, cSub))
            updateNote = label("", 13f, cSub).apply { visibility = View.GONE }
            addView(updateNote, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            addView(secondaryButton("アプリの更新を確認") { checkUpdate(mine) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }, 8)
        return ScrollView(this).apply { addView(box) }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_SCAN && resultCode == RESULT_OK) useLink(data?.getStringExtra(ScanActivity.EXTRA_TEXT))
    }

    /** QR コードから読み取ったものを欄に入れて、そのままつないでみる */
    private fun useLink(text: String?) {
        val found = parseLink(text) ?: return
        showTab("settings")
        addressEdit.setText(found.first)
        codeEdit.setText(found.second)
        testConnection()
    }

    private fun testConnection() {
        val address = addressEdit.text.toString().trim()
        val code = codeEdit.text.toString().trim()
        setupResult.visibility = View.VISIBLE
        if (address.isEmpty() || code.isEmpty()) {
            setupResult.setTextColor(cBad)
            setupResult.text = "アドレスと合言葉を、両方入れてください。"
            return
        }
        hideKeyboard()
        setEnabledLook(testButton, false)
        setupResult.setTextColor(cSub)
        setupResult.text = "つないでいます…"
        Background.run({ Api(address, code).get("/api/state") }, { json ->
            Prefs.save(this, address, code)
            setEnabledLook(testButton, true)
            setupResult.setTextColor(cGood)
            setupResult.text = "つながりました。保存しました。\nPC: ${json.optString("pc")} ／ m2ts-encoder ${json.optString("app")}"
            logAfter = 0; logBuffer.setLength(0); browsePath = null; browseData = null; selected.clear()
            applyState(json)
            showTab("rec")
            // ここから、PC の状態を、くり返し読みにいく(これが無いと、つないだ直後は、アプリを開きなおすまで、PC の変化が出なかった)
            handler.removeCallbacks(stateTick)
            if (resumed) handler.postDelayed(stateTick, STATE_INTERVAL_MS)
        }, { message ->
            setEnabledLook(testButton, true)
            setupResult.setTextColor(cBad)
            setupResult.text = "つながりませんでした(保存していません)。\n$message"
        })
    }

    // ------------------------------------------------------------------
    // PC の状態
    // ------------------------------------------------------------------
    private fun loadState() {
        handler.removeCallbacks(stateTick)
        if (!resumed) return
        if (!Prefs.isSet(this)) {
            state = null; problem = null
            showStatus()
            return
        }
        if (loadingState) return
        loadingState = true
        Background.run({ Api.from(this).get("/api/state") }, { json ->
            loadingState = false
            applyState(json)
            if (resumed) handler.postDelayed(stateTick, STATE_INTERVAL_MS)
        }, { message ->
            loadingState = false
            state = null; problem = message
            showStatus()
            updateAction()
            if (resumed) handler.postDelayed(stateTick, STATE_INTERVAL_MS * 2)
        })
    }

    private fun applyState(json: JSONObject) {
        val first = state == null
        val folderChanged = state?.optString("folder") != json.optString("folder")
        state = json; problem = null
        val rows = ArrayList<Row>()
        val array = json.optJSONArray("rows") ?: JSONArray()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            rows.add(Row(item))
        }
        allRows = rows
        selected.retainAll(rows.map { it.id }.toSet())
        val names = ArrayList<String>()
        val presetArray = json.optJSONArray("presets") ?: JSONArray()
        for (i in 0 until presetArray.length()) names.add(presetArray.optString(i))
        presets = names

        val info = StringBuilder(json.optString("folder"))
        if (json.optBoolean("recursive")) info.append("(サブフォルダも)")
        recInfo.text = info
        showStatus()
        showRows()
        if (first || folderChanged) {
            if (folderChanged && !first) { browsePath = null; browseData = null }      // PC の側で対象フォルダが変わった: フォルダのページも、そこから見なおす
            renderFolder()
            if (tab == "folder" && browsePath == null) browse(json.optString("folder"))
            updateAction()
        }

        val result = json.optJSONObject("result")
        if (result != null) {
            val names2 = result.optJSONArray("failed_names")
            val text = StringBuilder(resultText(result))
            if (names2 != null && names2.length() > 0) {
                text.append("\n失敗: ")
                for (i in 0 until names2.length()) { if (i > 0) text.append("、"); text.append(names2.optString(i)) }
            }
            resultText.text = text
            resultCard.visibility = View.VISIBLE
        }
        if (json.optBoolean("encoding")) {
            WatchService.start(this)
        } else if (result != null && WatchService.notifyResult(this, json)) {
            Toast.makeText(this, "エンコードが" + resultText(result), Toast.LENGTH_LONG).show()
        }
    }

    /** 上の状態の欄 */
    private fun showStatus() {
        val current = state
        val encoding = current?.optBoolean("encoding") ?: false
        val scanning = current?.optBoolean("scanning") ?: false
        when {
            current != null -> {
                val pc = current.optString("pc")
                val text = current.optString("status")
                status.setTextColor(cText)
                status.text = when {
                    current.optBoolean("stopping") -> "$pc ／ 中止しています(いまのファイルが終わるまで)"
                    encoding -> "$pc ／ エンコード中: $text"
                    scanning -> "$pc ／ スキャン中: $text"
                    else -> "$pc ／ $text"
                }
            }
            problem != null -> { status.setTextColor(cBad); status.text = problem }
            else -> { status.setTextColor(cText); status.text = "まだ、PC とつないでいません。「設定」で、QR コードを読み取ってください。" }
        }
        stopButton.visibility = if (encoding) View.VISIBLE else View.GONE
        setEnabledLook(stopButton, encoding && !busy && current?.optBoolean("stopping") != true)
        progressBar.visibility = if (encoding || scanning) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------
    // 頼む
    // ------------------------------------------------------------------
    private fun send(path: String, body: JSONObject, doneMessage: String, after: (() -> Unit)? = null) {
        if (busy) return
        busy = true
        updateAction(); showStatus()
        Background.run({ Api.from(this).post(path, body) }, {
            busy = false
            toast(doneMessage)
            after?.invoke()
            loadState()
        }, { message ->
            busy = false
            updateAction(); showStatus()
            alert("できませんでした", message)
            loadState()
        })
    }

    /** エンコードの設定を選んで、始める */
    private fun chooseAndStart() {
        val ids = selected.toList()
        val already = allRows.count { it.preset.isNotEmpty() && it.id !in selected }
        if (ids.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("エンコードを始めますか")
                .setMessage("PC で、すでに設定を割り当ててある $already 件を、エンコードします。")
                .setNegativeButton("やめる", null)
                .setPositiveButton("始める") { _, _ -> send("/api/start", JSONObject(), "エンコードを始めました") }
                .show()
            return
        }
        if (presets.isEmpty()) { toast("PC に、エンコードの設定がありません"); return }
        val again = allRows.count { it.id in selected && it.converted }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val notes = ArrayList<String>()
        if (again > 0) notes.add("このうち $again 件は、変換済みです(もう一度エンコードします)。")
        if (already > 0) notes.add("PC で、すでに設定を割り当ててある $already 件も、いっしょに始まります。")
        if (notes.isNotEmpty()) box.addView(label(notes.joinToString("\n"), 13f, cWarn))
        box.addView(label("エンコードの設定", 13f, cSub, true).apply { setPadding(0, dp(10), 0, dp(2)) })
        val group = RadioGroup(this)
        val last = Prefs.lastPreset(this)
        presets.forEachIndexed { i, name ->
            group.addView(RadioButton(this).apply {
                id = i + 1; text = name; textSize = 14f; setTextColor(cText); buttonTintList = ColorStateList.valueOf(cPrimary)
                setPadding(dp(4), dp(8), 0, dp(8))
            })
        }
        group.check((presets.indexOf(last).takeIf { it >= 0 } ?: 0) + 1)
        box.addView(group)
        AlertDialog.Builder(this)
            .setTitle("選んだ ${ids.size} 件をエンコード")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("やめる", null)
            .setPositiveButton("始める") { _, _ ->
                val preset = presets.getOrNull(group.checkedRadioButtonId - 1) ?: return@setPositiveButton
                Prefs.setLastPreset(this, preset)
                send("/api/start", JSONObject().put("ids", JSONArray(ids)).put("preset", preset), "エンコードを始めました") { selected.clear() }
            }
            .show()
    }

    /** 元のファイルを削除する対象: 選んでいればその中の、選んでいなければ一覧に出ている中の、変換済みの行 */
    private fun deleteTargets(): List<Row> =
        (if (selected.isNotEmpty()) allRows.filter { it.id in selected } else shownRows).filter { it.deletable }

    /** 変換済みの録画の、元のファイル(m2ts など)を PC から削除する。確かめてから頼む */
    private fun confirmDelete() {
        val current = state ?: return
        if (busy) return
        if (!current.has("can_delete")) {
            alert("PC のプラグインが古いです", "PC の m2ts-encoder で、「ツール」→「プラグインを更新...」から、「スマホから操作する」を新しい版にしてください。")
            return
        }
        if (!current.optBoolean("can_delete")) {
            alert("PC の側で、許されていません",
                "まちがって消さないように、スマホからの削除は、最初はできないようにしてあります。\n\n" +
                "PC の m2ts-encoder で「ツール」→「プラグイン」→「スマホから操作する...」を開いて、" +
                "「スマホから、変換済みの元ファイル(m2ts など)を削除できるようにする」にチェックを入れてください。")
            return
        }
        if (current.optBoolean("encoding") || current.optBoolean("scanning")) { toast("エンコード中・スキャン中は、削除できません"); return }
        val targets = deleteTargets()
        if (targets.isEmpty()) {
            toast(if (selected.isNotEmpty()) "選んだ中に、変換済みの録画がありません"
                  else if (onlyNew) "変換済みの録画は、出ていません(「未変換だけ」を外すと出ます)" else "変換済みの録画が、ありません")
            return
        }
        val names = StringBuilder()
        targets.take(8).forEach { names.append("・").append(it.program.ifBlank { it.file }).append('\n') }
        if (targets.size > 8) names.append("…ほか ${targets.size - 8} 件\n")
        val skipped = if (selected.isNotEmpty()) selected.size - targets.size else 0
        // ごみ箱へ入れるかは、PC の設定で決まる。それを知らせてこない古いプラグインのときは、どちらとも言い切らない
        val where = when {
            !current.has("delete_to_bin") ->
                "PC の設定で「録画の削除は、ごみ箱へ入れる」をONにしていなければ、ごみ箱には入らず、元に戻せません。"
            current.optBoolean("delete_to_bin") ->
                "PC の設定のとおり、ごみ箱へ入れます(ごみ箱に入らないものは、消さずに知らせます)。"
            else -> "ごみ箱には入らず、元に戻せません(PC の設定で、ごみ箱へ入れるようにもできます)。"
        }
        AlertDialog.Builder(this)
            .setTitle("元ファイルを ${targets.size} 件、削除しますか")
            .setMessage("PC にある、変換済みの録画の元のファイル(m2ts / ts)を削除します。\n" +
                where + "\n変換後の mkv / mp4 は消しません。\n\n" + names +
                (if (skipped > 0) "\n選んだうち $skipped 件は、変換済みでないので、削除しません。" else ""))
            .setNegativeButton("やめる", null)
            .setPositiveButton("削除する") { _, _ -> sendDelete(targets.map { it.id }) }
            .show()
    }

    private fun sendDelete(ids: List<String>) {
        if (busy) return
        busy = true
        updateAction(); showStatus()
        Background.run({ Api.from(this).post("/api/delete", JSONObject().put("ids", JSONArray(ids))) }, { json ->
            busy = false
            selected.removeAll(ids.toSet())
            val deleted = json.optInt("deleted")
            val left = StringBuilder()
            for (key in listOf("skipped", "errors")) {
                val array = json.optJSONArray(key) ?: continue
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    left.append("・").append(item.optString("file")).append(": ").append(item.optString("reason")).append('\n')
                }
            }
            if (left.isEmpty()) toast("$deleted 件の元ファイルを削除しました")
            else alert("$deleted 件を削除しました", "次のものは、削除しませんでした。\n\n$left")
            loadState()
        }, { message ->
            busy = false
            updateAction(); showStatus()
            alert("削除できませんでした", message)
            loadState()
        })
    }

    private fun confirmStop() {
        AlertDialog.Builder(this)
            .setTitle("中止しますか")
            .setMessage("いまエンコードしているファイルを止めて、残りも取りやめます。")
            .setNegativeButton("続ける", null)
            .setPositiveButton("中止する") { _, _ -> send("/api/stop", JSONObject(), "中止を頼みました") }
            .show()
    }

    // ------------------------------------------------------------------
    // アプリの更新
    // ------------------------------------------------------------------
    private fun versionKey(text: String): List<Int> = text.split('.', '-').map { it.toIntOrNull() ?: 0 }

    private fun isNewer(remote: String, local: String): Boolean {
        val a = versionKey(remote)
        val b = versionKey(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun showUpdateNote(text: String, color: Int = cSub) {
        updateNote.text = text
        updateNote.setTextColor(color)
        updateNote.visibility = View.VISIBLE
    }

    private fun checkUpdate(mine: String) {
        if (updating) return
        showUpdateNote("確かめています…")
        Background.run({
            val connection = URL(RELEASES_API).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10000
                connection.readTimeout = 15000
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                connection.setRequestProperty("User-Agent", "m2ts-remote")
                if (connection.responseCode != 200) throw ApiException("更新を確かめられませんでした(GitHub の返事: ${connection.responseCode})")
                val releases = JSONArray(connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
                var found: JSONObject? = null
                for (i in 0 until releases.length()) {
                    val release = releases.optJSONObject(i) ?: continue
                    val tag = release.optString("tag_name")
                    if (!tag.startsWith(TAG_PREFIX) || release.optBoolean("draft") || release.optBoolean("prerelease")) continue
                    if (found == null || isNewer(tag.removePrefix(TAG_PREFIX), found.optString("tag_name").removePrefix(TAG_PREFIX))) found = release
                }
                found ?: JSONObject()
            } catch (e: ApiException) {
                throw e
            } catch (e: Exception) {
                throw ApiException("更新を確かめられませんでした(インターネットに、つながっていますか)")
            } finally {
                connection.disconnect()
            }
        }, { release ->
            val latest = release.optString("tag_name").removePrefix(TAG_PREFIX)
            var apkUrl = ""
            var apkSize = 0L
            val assets = release.optJSONArray("assets") ?: JSONArray()
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optString("name").endsWith(".apk")) { apkUrl = asset.optString("browser_download_url"); apkSize = asset.optLong("size") }
            }
            if (latest.isEmpty() || !isNewer(latest, mine)) {
                showUpdateNote("いまの版($mine)が、最新です。", cGood)
            } else if (apkUrl.isEmpty()) {
                showUpdateNote("新しい版 $latest がありますが、APK が見つかりません。")
            } else {
                showUpdateNote("新しい版 $latest があります。")
                AlertDialog.Builder(this)
                    .setTitle("新しい版があります")
                    .setMessage("いまの版: $mine\n新しい版: $latest\n\n${release.optString("body")}")
                    .setNegativeButton("あとで", null)
                    .setPositiveButton("更新する") { _, _ -> downloadUpdate(apkUrl, apkSize, release.optString("html_url")) }
                    .show()
            }
        }, { message -> showUpdateNote(message, cBad) })
    }

    /** 新しい版の APK を落として、インストールの確認の画面を出す */
    private fun downloadUpdate(url: String, size: Long, page: String) {
        if (updating) return
        updating = true
        showUpdateNote("更新をダウンロードしています…")
        Thread {
            try {
                val target = File(cacheDir, "update.apk")
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.setRequestProperty("User-Agent", "m2ts-remote")
                try {
                    if (connection.responseCode != 200) throw RuntimeException("ダウンロードできませんでした(返事: ${connection.responseCode})")
                    val total = if (connection.contentLengthLong > 0) connection.contentLengthLong else size
                    var done = 0L
                    var lastShown = 0L
                    connection.inputStream.use { input ->
                        target.outputStream().use { out ->
                            val buffer = ByteArray(128 * 1024)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (now - lastShown > 400) {
                                    lastShown = now
                                    val percent = if (total > 0) " ${done * 100 / total}%" else ""
                                    handler.post { showUpdateNote("更新をダウンロードしています…$percent") }
                                }
                            }
                        }
                    }
                } finally {
                    connection.disconnect()
                }
                handler.post { showUpdateNote("インストールの確認の画面を開きます…") }
                val installer = packageManager.packageInstaller
                val sessionId = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
                installer.openSession(sessionId).use { session ->
                    session.openWrite("base.apk", 0, target.length()).use { out ->
                        target.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val intent = Intent(this, MainActivity::class.java).setAction(INSTALL_ACTION).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    session.commit(PendingIntent.getActivity(this, 77, intent, flags).intentSender)
                }
                handler.post { updating = false }
            } catch (t: Throwable) {
                handler.post {
                    updating = false
                    showUpdateNote("更新に失敗しました: ${t.message ?: t.javaClass.simpleName}", cBad)
                    AlertDialog.Builder(this)
                        .setTitle("更新できませんでした")
                        .setMessage("ダウンロードのページから、APK を落として入れることもできます。")
                        .setNegativeButton("閉じる", null)
                        .setPositiveButton("ページを開く") { _, _ ->
                            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) } catch (e: Exception) { toast("ブラウザを開けませんでした") }
                        }
                        .show()
                }
            }
        }.start()
    }

    /** インストールの進み具合の知らせ(Android から届く) */
    private fun installResult(intent: Intent) {
        showTab("settings")
        when (val result = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                try {
                    if (confirm != null) startActivity(confirm)
                } catch (t: Throwable) {
                    showUpdateNote("インストールの画面を開けません: ${t.message}", cBad)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> showUpdateNote("更新しました。", cGood)
            PackageInstaller.STATUS_FAILURE_ABORTED -> showUpdateNote("更新を取りやめました。")
            else -> showUpdateNote("更新に失敗しました(${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: result})。", cBad)
        }
    }
}
