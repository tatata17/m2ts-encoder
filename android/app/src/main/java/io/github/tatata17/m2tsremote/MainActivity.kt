package io.github.tatata17.m2tsremote

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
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
}

/** 一覧を見て、選んで、エンコードを始める画面 */
class MainActivity : Activity() {
    companion object {
        private const val INTERVAL_MS = 4000L
        private const val MENU_RELOAD = 1
        private const val MENU_SCAN = 2
        private const val MENU_LOG = 3
        private const val MENU_SETUP = 4
        private const val MENU_UPDATE = 5
        private const val RELEASES_API = "https://api.github.com/repos/tatata17/m2ts-encoder/releases?per_page=40"
        private const val TAG_PREFIX = "remote-v"
    }

    private lateinit var header: TextView
    private lateinit var onlyNew: CheckBox
    private lateinit var countText: TextView
    private lateinit var list: ListView
    private lateinit var presetSpinner: Spinner
    private lateinit var startButton: Button
    private lateinit var stopButton: Button

    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { load() }
    private var resumed = false
    private var loading = false
    private var busy = false                    // 頼みを送っている途中(ボタンを二度押しさせない)
    private var state: JSONObject? = null
    private var allRows: List<Row> = emptyList()
    private var shownRows: List<Row> = emptyList()
    private val selected = LinkedHashSet<String>()
    private var presets: List<String> = emptyList()
    private val adapter = RowAdapter()

    // ------------------------------------------------------------------
    // 画面を作る
    // ------------------------------------------------------------------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(10)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        header = TextView(this).apply {
            textSize = 13f
            setPadding(pad, pad, pad, dp(6))
            text = "つないでいます..."
        }
        column.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
        }
        onlyNew = CheckBox(this).apply {
            text = "未変換だけ"
            isChecked = Prefs.onlyNew(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setOnlyNew(this@MainActivity, checked)
                showRows()
            }
        }
        tools.addView(onlyNew)
        countText = TextView(this).apply { textSize = 12f }
        tools.addView(countText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        tools.addView(Button(this, null, android.R.attr.buttonStyleSmall).apply {
            text = "ぜんぶ選ぶ"
            setOnClickListener {
                for (row in shownRows) selected.add(row.id)
                refreshList()
            }
        })
        tools.addView(Button(this, null, android.R.attr.buttonStyleSmall).apply {
            text = "外す"
            setOnClickListener {
                selected.clear()
                refreshList()
            }
        })
        column.addView(tools, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
                val row = shownRows.getOrNull(position) ?: return@OnItemClickListener
                if (!selected.remove(row.id)) selected.add(row.id)
                refreshList()
            }
        }
        column.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(6), pad, pad)
        }
        bottom.addView(TextView(this).apply {
            text = "エンコードの設定"
            textSize = 12f
        })
        presetSpinner = Spinner(this)
        bottom.addView(presetSpinner, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startButton = Button(this).apply {
            text = "エンコード開始"
            setOnClickListener { confirmStart() }
        }
        stopButton = Button(this).apply {
            text = "中止"
            setOnClickListener { confirmStop() }
        }
        buttons.addView(startButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
        buttons.addView(stopButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bottom.addView(buttons, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(bottom, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        setContentView(column)
        updateButtons()
        askNotificationPermission()
        if (!Prefs.isSet(this)) startActivity(Intent(this, SetupActivity::class.java))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_RELOAD, 0, "読みなおす").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, MENU_LOG, 1, "ログ").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, MENU_SCAN, 2, "フォルダ・スキャン")
        menu.add(0, MENU_SETUP, 3, "接続の設定")
        menu.add(0, MENU_UPDATE, 4, "アプリの更新を確認")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            MENU_RELOAD -> load()
            MENU_LOG -> startActivity(Intent(this, LogActivity::class.java))
            MENU_SCAN -> scanMenu()
            MENU_SETUP -> startActivity(Intent(this, SetupActivity::class.java))
            MENU_UPDATE -> checkUpdate()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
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

    // ------------------------------------------------------------------
    // PC の状態を読む
    // ------------------------------------------------------------------
    private fun load() {
        handler.removeCallbacks(tick)
        if (!resumed) return
        if (!Prefs.isSet(this)) {
            header.text = "まだ、PC のアドレスと合言葉が入っていません。\n右上の ︙ →「接続の設定」から入れてください。"
            return
        }
        if (loading) return
        loading = true
        Background.run({ Api.from(this).get("/api/state") }, { json ->
            loading = false
            apply(json)
            if (resumed) handler.postDelayed(tick, INTERVAL_MS)
        }, { message ->
            loading = false
            state = null
            header.text = message
            header.setTextColor(Color.rgb(0xB0, 0x30, 0x20))
            updateButtons()
            if (resumed) handler.postDelayed(tick, INTERVAL_MS * 2)
        })
    }

    private fun apply(json: JSONObject) {
        state = json
        val rows = ArrayList<Row>()
        val array: JSONArray = json.optJSONArray("rows") ?: JSONArray()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            rows.add(Row(item))
        }
        allRows = rows
        val known = rows.map { it.id }.toSet()
        selected.retainAll(known)

        val names = ArrayList<String>()
        val presetArray = json.optJSONArray("presets") ?: JSONArray()
        for (i in 0 until presetArray.length()) names.add(presetArray.optString(i))
        if (names != presets) {
            val before = (presetSpinner.selectedItem as? String) ?: Prefs.lastPreset(this)
            presets = names
            presetSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            val index = names.indexOf(before)
            if (index >= 0) presetSpinner.setSelection(index)
        }

        val lines = StringBuilder()
        lines.append(json.optString("pc")).append(" / m2ts-encoder ").append(json.optString("app")).append('\n')
        lines.append("フォルダ: ").append(json.optString("folder"))
        if (json.optBoolean("recursive")) lines.append("(サブフォルダも)")
        lines.append('\n')
        when {
            json.optBoolean("stopping") -> lines.append("中止しています(いまのファイルが終わるまで)")
            json.optBoolean("encoding") -> lines.append("▶ ").append(json.optString("status"))
            json.optBoolean("scanning") -> lines.append("スキャン中: ").append(json.optString("status"))
            else -> lines.append(json.optString("status"))
        }
        header.text = lines
        header.setTextColor(if (json.optBoolean("encoding")) Color.rgb(0x00, 0x50, 0xC8) else Color.DKGRAY)

        showRows()
        updateButtons()
        if (json.optBoolean("encoding")) {
            WatchService.start(this)
        } else if (WatchService.notifyResult(this, json)) {
            val result = json.optJSONObject("result")
            if (result != null) Toast.makeText(this, "エンコードが" + resultText(result), Toast.LENGTH_LONG).show()
        }
    }

    private fun showRows() {
        shownRows = if (onlyNew.isChecked) allRows.filter { !it.converted || it.preset.isNotEmpty() || it.id in selected } else allRows
        refreshList()
    }

    private fun refreshList() {
        adapter.notifyDataSetChanged()
        val waiting = allRows.count { it.preset.isNotEmpty() }
        countText.text = "${shownRows.size} 件(選択 ${selected.size}" + (if (waiting > 0) " / 設定済み $waiting" else "") + ")"
        updateButtons()
    }

    private fun updateButtons() {
        val current = state
        val encoding = current?.optBoolean("encoding") ?: false
        val scanning = current?.optBoolean("scanning") ?: false
        val waiting = allRows.any { it.preset.isNotEmpty() }
        startButton.isEnabled = current != null && !busy && !encoding && !scanning && (selected.isNotEmpty() || waiting)
        stopButton.isEnabled = current != null && !busy && encoding && !(current.optBoolean("stopping"))
        startButton.text = if (selected.isNotEmpty()) "選んだ ${selected.size} 件をエンコード開始" else "エンコード開始"
    }

    // ------------------------------------------------------------------
    // 頼む
    // ------------------------------------------------------------------
    private fun send(path: String, body: JSONObject, doneMessage: String, after: (() -> Unit)? = null) {
        if (busy) return
        busy = true
        updateButtons()
        Background.run({ Api.from(this).post(path, body) }, {
            busy = false
            Toast.makeText(this, doneMessage, Toast.LENGTH_SHORT).show()
            after?.invoke()
            load()
        }, { message ->
            busy = false
            updateButtons()
            AlertDialog.Builder(this).setTitle("できませんでした").setMessage(message).setPositiveButton("閉じる", null).show()
            load()
        })
    }

    private fun confirmStart() {
        val preset = presetSpinner.selectedItem as? String
        val ids = selected.toList()
        val already = allRows.count { it.preset.isNotEmpty() && it.id !in selected }
        val message = StringBuilder()
        val body = JSONObject()
        if (ids.isNotEmpty()) {
            if (preset.isNullOrEmpty()) {
                Toast.makeText(this, "エンコードの設定を選んでください", Toast.LENGTH_SHORT).show()
                return
            }
            val again = allRows.count { it.id in selected && it.converted }
            message.append("選んだ ${ids.size} 件を、\n「$preset」\nでエンコードします。")
            if (again > 0) message.append("\n\n※ このうち $again 件は、変換済みです(もう一度エンコードします)。")
            if (already > 0) message.append("\n\nPC で、すでに設定を割り当ててある $already 件も、いっしょに始まります。")
            body.put("ids", JSONArray(ids)).put("preset", preset)
        } else {
            message.append("PC で、すでに設定を割り当ててある $already 件を、エンコードします。")
        }
        AlertDialog.Builder(this)
            .setTitle("エンコードを始めますか")
            .setMessage(message)
            .setNegativeButton("やめる", null)
            .setPositiveButton("始める") { _, _ ->
                if (!preset.isNullOrEmpty()) Prefs.setLastPreset(this, preset)
                send("/api/start", body, "エンコードを始めました") { selected.clear() }
            }
            .show()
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
    // フォルダ・スキャン
    // ------------------------------------------------------------------
    private fun scanMenu() {
        val current = state
        if (current == null) {
            Toast.makeText(this, "PC につながっていません", Toast.LENGTH_SHORT).show()
            return
        }
        val folder = current.optString("folder")
        AlertDialog.Builder(this)
            .setTitle("フォルダ・スキャン")
            .setItems(arrayOf("いまのフォルダを、スキャンしなおす", "別のフォルダを選ぶ...")) { _, which ->
                if (which == 0) {
                    send("/api/scan", JSONObject(), "スキャンを始めました")
                } else {
                    pickFolder(folder)
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun pickFolder(path: String) {
        Background.run({ Api.from(this).get("/api/folders?path=" + Api.encode(path)) }, { json ->
            showFolder(json)
        }, { message ->
            if (path.isNotEmpty()) {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                pickFolder("")                       // 開けなかったら、ドライブの一覧から
            } else {
                AlertDialog.Builder(this).setTitle("できませんでした").setMessage(message).setPositiveButton("閉じる", null).show()
            }
        })
    }

    private fun showFolder(json: JSONObject) {
        val here = json.optString("path")
        val parent = json.optString("parent")
        val folders = json.optJSONArray("folders") ?: JSONArray()
        val labels = ArrayList<String>()
        val targets = ArrayList<String>()
        if (here.isNotEmpty()) {
            labels.add("↑ 1つ上へ")
            targets.add(parent)                      // 空 = ドライブの一覧
        }
        for (i in 0 until folders.length()) {
            val item = folders.optJSONObject(i) ?: continue
            labels.add("📁 " + item.optString("name"))
            targets.add(item.optString("path"))
        }
        val recursive = CheckBox(this).apply {
            text = "サブフォルダも検索する"
            isChecked = state?.optBoolean("recursive") ?: false
        }
        val listView = ListView(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1, labels)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), 0)
            addView(recursive)
            addView(listView, LinearLayout.LayoutParams(MATCH_PARENT, dp(320)))
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(if (here.isEmpty()) "ドライブを選ぶ" else here)
            .setView(column)
            .setNegativeButton("やめる", null)
        if (here.isNotEmpty()) {
            builder.setPositiveButton("ここをスキャン") { _, _ ->
                val body = JSONObject().put("folder", here).put("recursive", recursive.isChecked)
                send("/api/scan", body, "スキャンを始めました") { selected.clear() }
            }
        }
        val dialog = builder.create()
        listView.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
            dialog.dismiss()
            pickFolder(targets[position])
        }
        dialog.show()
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

    private fun checkUpdate() {
        val mine = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "0"
        } catch (e: Exception) {
            "0"
        }
        Toast.makeText(this, "確かめています...", Toast.LENGTH_SHORT).show()
        Background.run({
            val connection = URL(RELEASES_API).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10000
                connection.readTimeout = 15000
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                if (connection.responseCode != 200) throw ApiException("更新を確かめられませんでした(${connection.responseCode})")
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
            if (latest.isEmpty() || !isNewer(latest, mine)) {
                AlertDialog.Builder(this).setMessage("いまの版($mine)が、最新です。").setPositiveButton("閉じる", null).show()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("新しい版があります")
                    .setMessage("いまの版: $mine\n新しい版: $latest\n\n${release.optString("body")}\n\nダウンロードのページを開きます。APK を落として、入れてください。")
                    .setNegativeButton("あとで", null)
                    .setPositiveButton("ページを開く") { _, _ ->
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.optString("html_url"))))
                        } catch (e: Exception) {
                            Toast.makeText(this, "ブラウザを開けませんでした", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .show()
            }
        }, { message ->
            AlertDialog.Builder(this).setMessage(message).setPositiveButton("閉じる", null).show()
        })
    }

    // ------------------------------------------------------------------
    // 一覧の1行
    // ------------------------------------------------------------------
    private inner class RowAdapter : BaseAdapter() {
        override fun getCount(): Int = shownRows.size
        override fun getItem(position: Int): Any = shownRows[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val holder: Holder
            val view: View
            if (convertView == null) {
                val check = CheckBox(this@MainActivity).apply {
                    isClickable = false
                    isFocusable = false
                }
                val title = TextView(this@MainActivity).apply { textSize = 15f }
                val sub = TextView(this@MainActivity).apply { textSize = 12f }
                val texts = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(title)
                    addView(sub)
                }
                view = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(6), dp(7), dp(10), dp(7))
                    addView(check)
                    addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                }
                holder = Holder(check, title, sub)
                view.tag = holder
            } else {
                view = convertView
                holder = convertView.tag as Holder
            }
            val row = shownRows[position]
            holder.check.isChecked = row.id in selected
            holder.title.text = (if (row.converted) "〇 " else "") + row.program.ifBlank { row.file }
            val parts = ArrayList<String>()
            if (row.channel.isNotEmpty()) parts.add(row.channel)
            if (row.date.isNotEmpty()) parts.add(row.date)
            if (row.program.isNotBlank()) parts.add(row.file)
            val second = ArrayList<String>()
            if (row.status.isNotEmpty() && row.status != "待機中") second.add(row.status)
            if (row.diag.isNotEmpty() && row.diag != "-") second.add("診断: " + row.diag)
            if (row.preset.isNotEmpty()) second.add("設定済み")
            holder.sub.text = parts.joinToString(" / ") + (if (second.isNotEmpty()) "\n" + second.joinToString(" / ") else "")
            holder.title.setTextColor(
                when {
                    row.status == "エンコード中" -> Color.rgb(0x00, 0x50, 0xC8)
                    row.status == "失敗" || row.status == "エラー" || row.diag.startsWith("失敗") -> Color.rgb(0xB0, 0x30, 0x20)
                    row.converted -> Color.GRAY
                    else -> Color.BLACK
                }
            )
            return view
        }
    }

    private class Holder(val check: CheckBox, val title: TextView, val sub: TextView)
}
