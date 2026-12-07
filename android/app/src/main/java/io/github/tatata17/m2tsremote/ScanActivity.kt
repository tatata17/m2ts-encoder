package io.github.tatata17.m2tsremote

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Camera
import android.os.Bundle
import android.view.Gravity
import android.view.MenuItem
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * PC の画面に出ている QR コードを、カメラで読み取る。
 * 読み取れたら、その中身(文字)を、呼び出した画面に返す。写真は、どこにも保存しない。
 */
@Suppress("DEPRECATION")
class ScanActivity : Activity(), SurfaceHolder.Callback, Camera.PreviewCallback {
    companion object {
        const val EXTRA_TEXT = "text"
        private const val REQUEST_CAMERA = 1
    }

    private lateinit var surface: SurfaceView
    private lateinit var message: TextView
    private var camera: Camera? = null
    private var hasSurface = false
    private val decoder: ExecutorService = Executors.newSingleThreadExecutor()
    private val decoding = AtomicBoolean(false)
    private val reader = QRCodeReader()
    @Volatile private var finished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "QR コードを読み取る"
        actionBar?.setDisplayHomeAsUpEnabled(true)
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        surface = SurfaceView(this)
        root.addView(surface, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val pad = (16 * resources.displayMetrics.density).toInt()
        message = TextView(this).apply {
            text = "PC の「スマホから操作する」の画面に出ている QR コードを、写してください"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(160, 0, 0, 0))
            setPadding(pad, pad, pad, pad)
            textSize = 15f
            gravity = Gravity.CENTER
        }
        root.addView(message, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        surface.holder.addCallback(this)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CAMERA) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            message.text = "カメラを使う許可が、ありません。\n許可するか、前の画面で、アドレスと合言葉を手で入れてください。"
        }
    }

    override fun onResume() {
        super.onResume()
        startCamera()
    }

    override fun onPause() {
        stopCamera()
        super.onPause()
    }

    override fun onDestroy() {
        decoder.shutdownNow()
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        hasSurface = true
        startCamera()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        hasSurface = false
        stopCamera()
    }

    private fun startCamera() {
        if (camera != null || !hasSurface || finished) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val opened = Camera.open() ?: throw RuntimeException("no camera")       // 背面のカメラ
            camera = opened
            val parameters = opened.parameters
            val modes = parameters.supportedFocusModes ?: emptyList()
            if (modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                parameters.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            } else if (modes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                parameters.focusMode = Camera.Parameters.FOCUS_MODE_AUTO
            }
            // 読み取りには、大きすぎない絵のほうが速い(幅 1280 くらいまでで、いちばん大きいもの)
            val size = (parameters.supportedPreviewSizes ?: emptyList())
                .filter { it.width <= 1280 }
                .maxByOrNull { it.width * it.height }
            if (size != null) parameters.setPreviewSize(size.width, size.height)
            try {
                opened.parameters = parameters
            } catch (e: Exception) {
                // 設定を受けつけないカメラは、はじめの設定のまま使う
            }
            opened.setDisplayOrientation(90)                                        // たて持ち
            opened.setPreviewDisplay(surface.holder)
            opened.setPreviewCallback(this)
            opened.startPreview()
        } catch (e: Exception) {
            stopCamera()
            message.text = "カメラを使えませんでした。\n前の画面で、アドレスと合言葉を手で入れてください。"
        }
    }

    private fun stopCamera() {
        val opened = camera ?: return
        camera = null
        try {
            opened.setPreviewCallback(null)
            opened.stopPreview()
        } catch (e: Exception) {
            // もう止まっている
        }
        try {
            opened.release()
        } catch (e: Exception) {
            // もう手放している
        }
    }

    /** カメラの絵が1枚来るたびに呼ばれる。前の1枚を調べている間に来た絵は、捨てる */
    override fun onPreviewFrame(data: ByteArray?, source: Camera?) {
        if (data == null || source == null || finished) return
        if (!decoding.compareAndSet(false, true)) return
        val size = try {
            source.parameters.previewSize
        } catch (e: Exception) {
            decoding.set(false)
            return
        }
        val width = size.width
        val height = size.height
        val copy = data.copyOf()
        try {
            decoder.execute {
                var text: String? = null
                try {
                    val luminance = PlanarYUVLuminanceSource(copy, width, height, 0, 0, width, height, false)
                    text = reader.decode(BinaryBitmap(HybridBinarizer(luminance))).text
                } catch (e: Exception) {
                    // この1枚には、QR コードが写っていない
                } finally {
                    reader.reset()
                    decoding.set(false)
                }
                if (text != null) runOnUiThread { found(text) }
            }
        } catch (e: Exception) {
            decoding.set(false)
        }
    }

    private fun found(text: String) {
        if (finished) return
        if (SetupActivity.parseLink(text) == null) {
            message.text = "これは、m2ts リモコン用の QR コードでは、ないようです。\nPC の「スマホから操作する」の画面の QR コードを、写してください。"
            return
        }
        finished = true
        stopCamera()
        setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, text))
        finish()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
