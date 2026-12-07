package io.github.tatata17.m2tsremote

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.MenuItem
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** PC のアドレスと合言葉を入れる画面 */
class SetupActivity : Activity() {
    companion object {
        private const val REQUEST_SCAN = 1

        /**
         * QR コードの中身(m2tsremote://connect?a=アドレス&c=合言葉)から、アドレスと合言葉を取り出す。
         * 形がちがえば、null。
         */
        fun parseLink(text: String?): Pair<String, String>? {
            if (text.isNullOrBlank()) return null
            return try {
                val uri = Uri.parse(text.trim())
                if (uri.scheme != "m2tsremote" || uri.host != "connect") return null
                val address = uri.getQueryParameter("a")?.trim().orEmpty()
                val code = uri.getQueryParameter("c")?.trim().orEmpty()
                if (address.isEmpty() || code.isEmpty()) null else Pair(address, code)
            } catch (e: Exception) {
                null
            }
        }
    }

    private lateinit var addressEdit: EditText
    private lateinit var codeEdit: EditText
    private lateinit var resultText: TextView
    private lateinit var testButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        val pad = dp(16)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        column.addView(TextView(this).apply {
            text = "PC の m2ts-encoder で、「ツール」→「プラグイン」→「スマホから操作する...」を開くと、" +
                "QR コードと、アドレス・合言葉が出ます。\nスマホと PC の両方で、Tailscale をつないでおいてください。"
            textSize = 14f
        })
        column.addView(Button(this).apply {
            text = "QR コードを読み取る(かんたん)"
            setOnClickListener { startActivityForResult(Intent(this@SetupActivity, ScanActivity::class.java), REQUEST_SCAN) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        column.addView(TextView(this).apply {
            text = "または、手で入れます"
            textSize = 13f
            setPadding(0, dp(14), 0, 0)
        })
        column.addView(label("PC のアドレス(例: 100.101.102.103:8722)"))
        addressEdit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setText(Prefs.address(this@SetupActivity))
        }
        column.addView(addressEdit, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(label("合言葉(例: ABCD-EFGH-JKLM。- は、入れなくても大丈夫です)"))
        codeEdit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine()
            setText(Prefs.code(this@SetupActivity))
        }
        column.addView(codeEdit, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        testButton = Button(this).apply {
            text = "つないでみて、保存する"
            setOnClickListener { test() }
        }
        column.addView(testButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })
        resultText = TextView(this).apply { textSize = 15f }
        column.addView(resultText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        setContentView(ScrollView(this).apply { addView(column) })
        useLink(intent?.dataString)             // ほかの QR コードのアプリから、リンクで開かれたとき
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        useLink(intent?.dataString)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_SCAN && resultCode == RESULT_OK) useLink(data?.getStringExtra(ScanActivity.EXTRA_TEXT))
    }

    /** 読み取ったものを欄に入れて、そのままつないでみる */
    private fun useLink(text: String?) {
        val found = parseLink(text) ?: return
        addressEdit.setText(found.first)
        codeEdit.setText(found.second)
        test()
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setPadding(0, dp(16), 0, 0)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun test() {
        val address = addressEdit.text.toString().trim()
        val code = codeEdit.text.toString().trim()
        if (address.isEmpty() || code.isEmpty()) {
            resultText.text = "アドレスと合言葉を、両方入れてください。"
            return
        }
        testButton.isEnabled = false
        resultText.text = "つないでいます..."
        Background.run({ Api(address, code).get("/api/state") }, { state ->
            Prefs.save(this, address, code)
            testButton.isEnabled = true
            resultText.text = "つながりました。保存しました。\nPC: ${state.optString("pc")}\n" +
                "m2ts-encoder: ${state.optString("app")}\n録画: ${state.optJSONArray("rows")?.length() ?: 0} 件\n\n左上の ← で、一覧に戻ります。"
        }, { message ->
            testButton.isEnabled = true
            resultText.text = "つながりませんでした(保存していません)。\n$message"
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
