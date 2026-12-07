package io.github.tatata17.m2tsremote

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** PC から返ってきた「できなかった理由」や、つながらなかった理由(そのまま画面に出す文) */
class ApiException(message: String, val code: Int = 0) : Exception(message)

/** 覚えておくもの(PC のアドレス・合言葉・最後に知らせた結果の番号) */
object Prefs {
    private const val FILE = "remote"
    const val DEFAULT_PORT = 8722

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun address(context: Context): String = prefs(context).getString("address", "") ?: ""
    fun code(context: Context): String = prefs(context).getString("code", "") ?: ""
    fun isSet(context: Context): Boolean = address(context).isNotBlank() && code(context).isNotBlank()

    fun save(context: Context, address: String, code: String) {
        prefs(context).edit().putString("address", address.trim()).putString("code", code.trim()).apply()
    }

    /** 最後に知らせたエンコード結果(PC の名前と通し番号)。同じ結果を、2回知らせないため */
    fun lastResult(context: Context): String = prefs(context).getString("last_result", "") ?: ""
    fun setLastResult(context: Context, key: String) {
        prefs(context).edit().putString("last_result", key).apply()
    }

    fun lastPreset(context: Context): String = prefs(context).getString("last_preset", "") ?: ""
    fun setLastPreset(context: Context, name: String) {
        prefs(context).edit().putString("last_preset", name).apply()
    }

    fun onlyNew(context: Context): Boolean = prefs(context).getBoolean("only_new", true)
    fun setOnlyNew(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("only_new", value).apply()
    }
}

/** PC のプラグイン(スマホから操作する)とのやりとり */
class Api(address: String, private val code: String) {
    private val base: String = baseUrl(address)

    companion object {
        /** 入力されたアドレス(「100.x.x.x」「100.x.x.x:8722」「名前.ts.net」など)から、つなぐ先を作る */
        fun baseUrl(address: String): String {
            var text = address.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
            if (text.isEmpty()) return ""
            if (!text.substringAfterLast(']', text).contains(':')) text += ":" + Prefs.DEFAULT_PORT
            return "http://$text"
        }

        fun from(context: Context) = Api(Prefs.address(context), Prefs.code(context))

        fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")
    }

    fun get(path: String): JSONObject = request("GET", path, null)

    fun post(path: String, body: JSONObject): JSONObject = request("POST", path, body)

    private fun request(method: String, path: String, body: JSONObject?): JSONObject {
        if (base.isEmpty()) throw ApiException("PC のアドレスが、まだ入っていません")
        val connection: HttpURLConnection
        try {
            connection = URL(base + path).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw ApiException("PC のアドレスの形が、正しくありません")
        }
        try {
            connection.requestMethod = method
            connection.connectTimeout = 8000
            connection.readTimeout = 25000
            connection.setRequestProperty("X-Code", code)
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            val json = try {
                JSONObject(text)
            } catch (e: Exception) {
                throw ApiException("PC からの返事を、読めません(アドレスとポートは、合っていますか)", status)
            }
            if (status !in 200..299 || !json.optBoolean("ok", false)) {
                throw ApiException(json.optString("error", "PC が、頼みを受けられませんでした($status)"), status)
            }
            return json
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException("PC につながりません。スマホと PC の Tailscale は、つながっていますか。PC で m2ts-encoder は、起動していますか。")
        } catch (e: Exception) {
            throw ApiException("PC とのやりとりで、エラーになりました: ${e.javaClass.simpleName}")
        } finally {
            connection.disconnect()
        }
    }
}

/** 通信は画面とは別のところで行い、結果だけを画面に戻す */
object Background {
    private val executor: ExecutorService = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun <T> run(work: () -> T, done: (T) -> Unit, failed: (String) -> Unit) {
        executor.execute {
            try {
                val result = work()
                main.post { done(result) }
            } catch (e: ApiException) {
                main.post { failed(e.message ?: "エラーになりました") }
            } catch (e: Exception) {
                main.post { failed("エラーになりました: ${e.javaClass.simpleName}") }
            }
        }
    }
}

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

/** エンコードが終わったときの結果を、1つの文にする */
fun resultText(result: JSONObject): String {
    val parts = ArrayList<String>()
    val done = result.optInt("done")
    val failed = result.optInt("failed")
    val check = result.optInt("check")
    val left = result.optInt("left")
    parts.add("できた $done 件")
    if (check > 0) parts.add("うち要確認 $check 件")
    if (failed > 0) parts.add("失敗 $failed 件")
    if (left > 0) parts.add("手つかず $left 件")
    val head = if (result.optBoolean("stopped")) "中止しました" else "終わりました"
    return head + "(" + parts.joinToString(" / ") + ")"
}
