package io.github.tatata17.m2tsremote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * エンコードが終わるのを、アプリを閉じていても見はる。
 * エンコード中だけ動き(通知欄に「エンコード中」と出る)、終わったら結果を通知して、自分で止まる。
 */
class WatchService : Service() {
    companion object {
        private const val CHANNEL_WATCH = "watch"
        private const val CHANNEL_RESULT = "result"
        private const val ID_WATCH = 1
        private const val ID_RESULT = 2
        private const val INTERVAL_MS = 20_000L
        private const val GIVE_UP_MS = 12 * 60 * 60 * 1000L      // つながらないまま、これだけたったら、見はるのをやめる

        fun start(context: Context) {
            val intent = Intent(context, WatchService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
            } catch (e: Exception) {
                // 裏にいるときなどは、始められないことがある(そのときは、通知はあきらめる)
            }
        }

        /** 結果の通知を出す(同じ結果は、1回だけ)。画面を開いているときに気づいた結果にも使う */
        fun notifyResult(context: Context, state: JSONObject): Boolean {
            val result = state.optJSONObject("result") ?: return false
            val key = state.optString("pc") + "#" + result.optInt("serial") + "#" + result.optLong("time")
            if (Prefs.lastResult(context) == key) return false
            Prefs.setLastResult(context, key)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            createChannels(manager)
            val names = result.optJSONArray("failed_names")
            val lines = StringBuilder(resultText(result))
            if (names != null && names.length() > 0) {
                lines.append("\n失敗: ")
                for (i in 0 until names.length()) {
                    if (i > 0) lines.append("、")
                    lines.append(names.optString(i))
                }
            }
            val notification = Notification.Builder(context, CHANNEL_RESULT)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("エンコードが" + if (result.optBoolean("stopped")) "止まりました" else "終わりました")
                .setContentText(resultText(result))
                .setStyle(Notification.BigTextStyle().bigText(lines.toString()))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .build()
            try {
                manager.notify(ID_RESULT, notification)
            } catch (e: Exception) {
                // 通知が許可されていない
            }
            return true
        }

        private fun openApp(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        private fun createChannels(manager: NotificationManager) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_WATCH, "エンコード中の表示", NotificationManager.IMPORTANCE_LOW)
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_RESULT, "エンコードが終わったお知らせ", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var lastOk = 0L
    private val tick = Runnable { check() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannels(manager)
        val notification = ongoing("エンコード中です")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(ID_WATCH, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(ID_WATCH, notification)
            }
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            lastOk = System.currentTimeMillis()
            handler.postDelayed(tick, 3000)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tick)
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun ongoing(text: String): Notification =
        Notification.Builder(this, CHANNEL_WATCH)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("m2ts リモコン")
            .setContentText(text)
            .setContentIntent(openApp(this))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun update(text: String) {
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID_WATCH, ongoing(text))
        } catch (e: Exception) {
            // 通知が許可されていない
        }
    }

    private fun check() {
        if (!running) return
        val api = Api.from(this)
        try {
            executor.execute {
                var state: JSONObject? = null
                try {
                    state = api.get("/api/state")
                } catch (e: Exception) {
                    // つながらない: 下で、もう一度ためす
                }
                handler.post { handle(state) }
            }
        } catch (e: Exception) {
            stopNow()
        }
    }

    private fun handle(state: JSONObject?) {
        if (!running) return
        val now = System.currentTimeMillis()
        if (state == null) {
            if (now - lastOk > GIVE_UP_MS) {
                stopNow()
                return
            }
            update("PC につながりません(つながるのを待っています)")
        } else {
            lastOk = now
            if (!state.optBoolean("encoding")) {
                notifyResult(this, state)
                stopNow()
                return
            }
            val status = state.optString("status")
            update(if (state.optBoolean("stopping")) "中止しています(いまのファイルが終わるまで)" else status.ifBlank { "エンコード中です" })
        }
        handler.postDelayed(tick, INTERVAL_MS)
    }

    private fun stopNow() {
        running = false
        handler.removeCallbacks(tick)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }
}
