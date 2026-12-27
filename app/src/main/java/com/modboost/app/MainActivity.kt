package com.modboost.app

import android.annotation.SuppressLint
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == 1001) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            runOnUiThread {
                webView.evaluateJavascript("window.onShizukuStatus && window.onShizukuStatus($granted);", null)
                Toast.makeText(
                    this,
                    if (granted) "Shizuku terhubung!" else "Izin Shizuku ditolak.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {}

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
        }

        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                val intent = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                fileChooserLauncher.launch(intent)
                return true
            }
        }

        webView.addJavascriptInterface(ModBoostBridge(), "AndroidBridge")
        webView.loadUrl("file:///android_asset/modboost_app.html")
    }

    override fun onResume() {
        super.onResume()
        OverlayService.isAppInForeground = true
        OverlayService.activeInstance?.syncHandleVisibility()
    }

    override fun onPause() {
        super.onPause()
        OverlayService.isAppInForeground = false
        OverlayService.activeInstance?.syncHandleVisibility()
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {}
        if (isFinishing) {
            try { stopService(Intent(this, OverlayService::class.java)) } catch (_: Throwable) {}
        }
        super.onDestroy()
    }

    private fun isShizukuReady(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    private fun isSafeCommand(cmd: String): Boolean {
        val blocked = listOf(
            Regex("""rm\s+-rf""", RegexOption.IGNORE_CASE),
            Regex("""mkfs""", RegexOption.IGNORE_CASE),
            Regex("""dd\s+if=""", RegexOption.IGNORE_CASE),
            Regex("""format\s+data""", RegexOption.IGNORE_CASE),
            Regex("""reboot\s+bootloader""", RegexOption.IGNORE_CASE)
        )
        return blocked.none { it.containsMatchIn(cmd) }
    }

    inner class ModBoostBridge {
        @JavascriptInterface
        fun isShizukuAvailable(): Boolean = isShizukuReady()

        @JavascriptInterface
        fun requestShizukuPermission() {
            try {
                if (!Shizuku.pingBinder()) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Aplikasi Shizuku belum berjalan.", Toast.LENGTH_SHORT).show()
                    }
                    return
                }
                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    Shizuku.requestPermission(1001)
                } else {
                    runOnUiThread {
                        webView.evaluateJavascript("window.onShizukuStatus && window.onShizukuStatus(true);", null)
                    }
                }
            } catch (_: Throwable) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Shizuku tidak tersedia di perangkat ini.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun getBatteryTempC(): Double {
            return try {
                val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val temp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 360) ?: 360
                temp / 10.0
            } catch (_: Throwable) {
                36.0
            }
        }

        @JavascriptInterface
        fun getBatteryPercent(): Int {
            return try {
                val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else -1
            } catch (_: Throwable) {
                -1
            }
        }

        @JavascriptInterface
        fun runShellCommand(command: String): String {
            if (!isSafeCommand(command)) {
                return "BLOCK:Perintah diblokir oleh pemeriksa keamanan."
            }
            if (!isShizukuReady()) {
                return "ERR:Shizuku belum aktif atau belum diberi izin."
            }
            return try {
                val method = Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java
                )
                method.isAccessible = true
                val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
                val out = BufferedReader(InputStreamReader(process.inputStream)).readText().trim()
                val err = BufferedReader(InputStreamReader(process.errorStream)).readText().trim()
                val code = process.waitFor()
                if (code == 0) {
                    "OK:${out.ifEmpty { "Selesai" }}"
                } else {
                    "ERR:${err.ifEmpty { "Exit code $code" }}"
                }
            } catch (e: Throwable) {
                "ERR:${e.message ?: "Gagal menjalankan perintah"}"
            }
        }

        @JavascriptInterface
        fun openAppFloating(packageName: String): Boolean {
            return try {
                val intent = packageManager.getLaunchIntentForPackage(packageName)
                    ?: (if (packageName == "com.ss.android.ugc.trill") packageManager.getLaunchIntentForPackage("com.zhiliaoapp.musically") else null)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                    try {
                        val opts = android.app.ActivityOptions.makeBasic()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            val m = opts.javaClass.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                            m.invoke(opts, 5) // WINDOWING_MODE_FREEFORM
                        }
                        startActivity(intent, opts.toBundle())
                    } catch (_: Throwable) {
                        startActivity(intent)
                    }
                    true
                } else {
                    runOnUiThread { Toast.makeText(this@MainActivity, "Aplikasi tidak terpasang.", Toast.LENGTH_SHORT).show() }
                    false
                }
            } catch (_: Throwable) {
                false
            }
        }

        @JavascriptInterface
        fun launchGame(packageName: String): Boolean {
            return try {
                val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launchIntent)
                    true
                } else {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Game $packageName tidak terpasang di HP.", Toast.LENGTH_SHORT).show()
                    }
                    false
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Gagal membuka game: ${e.message}", Toast.LENGTH_SHORT).show()
                }
                false
            }
        }

        @JavascriptInterface
        fun startGameOverlay() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this@MainActivity)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                    Toast.makeText(this@MainActivity, "Aktifkan izin 'Display over other apps' untuk Game Sidebar.", Toast.LENGTH_LONG).show()
                } else {
                    val serviceIntent = Intent(this@MainActivity, OverlayService::class.java)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(serviceIntent)
                    } else {
                        startService(serviceIntent)
                    }
                }
            }
        }

        @JavascriptInterface
        fun stopGameOverlay() {
            stopService(Intent(this@MainActivity, OverlayService::class.java))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
