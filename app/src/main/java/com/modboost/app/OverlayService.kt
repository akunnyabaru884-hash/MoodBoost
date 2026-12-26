package com.modboost.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.math.abs

class OverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var edgeHandle: View? = null
    private var sidebarView: View? = null
    private var infoTextView: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startForegroundNotification()
        createEdgeHandle()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        hideSidebar()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun overlayType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun applyCutoutShortEdges(params: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun startForegroundNotification() {
        val channelId = "modboost_overlay"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "ModBoost Game Sidebar",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("ModBoost Game Space Aktif")
            .setContentText("Ketuk atau gesek garis merah di tepi kiri.")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .build()

        startForeground(101, notification)
    }

    private fun readBatteryInfo(): String {
        return try {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tempC = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else -1
            "Suhu HP: ${tempC}°C  |  Baterai: ${if (pct >= 0) "$pct%" else "-"}"
        } catch (_: Throwable) {
            "Suhu HP: -  |  Baterai: -"
        }
    }

    private fun runShizukuKillAll() {
        try {
            if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Shizuku belum aktif / belum diberi izin.", Toast.LENGTH_SHORT).show()
                return
            }
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            val proc = method.invoke(null, arrayOf("sh", "-c", "am kill-all"), null, null) as Process
            proc.waitFor()
            Toast.makeText(this, "Proses latar dibersihkan!", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(this, "Gagal menjalankan bersih RAM.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createEdgeHandle() {
        // Transparent outer touch target (22dp wide) so it is easy to grab/swipe
        val wrapper = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        // Visible thin red pill (6dp wide) flush on the left edge
        val pill = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EF4444"))
                cornerRadii = floatArrayOf(0f, 0f, dp(6).toFloat(), dp(6).toFloat(), dp(6).toFloat(), dp(6).toFloat(), 0f, 0f)
                alpha = 235
            }
        }
        val pillLp = FrameLayout.LayoutParams(dp(6), dp(92), Gravity.START or Gravity.CENTER_VERTICAL)
        wrapper.addView(pill, pillLp)

        val params = WindowManager.LayoutParams(
            dp(22),
            dp(100),
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            x = 0
            y = 0
        }
        applyCutoutShortEdges(params)

        // Prevent Android Back gesture from stealing swipes on the handle
        wrapper.post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                wrapper.systemGestureExclusionRects = listOf(Rect(0, 0, wrapper.width, wrapper.height))
            }
        }

        var startRawX = 0f
        var startRawY = 0f
        var initialY = 0
        var handledSwipe = false

        wrapper.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    initialY = params.y
                    handledSwipe = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (!handledSwipe && dx > dp(16) && dx > abs(dy)) {
                        handledSwipe = true
                        showSidebar()
                    } else if (!handledSwipe && abs(dy) > dp(10)) {
                        params.y = initialY + dy.toInt()
                        try {
                            windowManager?.updateViewLayout(wrapper, params)
                        } catch (_: Throwable) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (!handledSwipe && abs(dx) < dp(14) && abs(dy) < dp(14)) {
                        showSidebar()
                    }
                    true
                }
                else -> false
            }
        }

        edgeHandle = wrapper
        try {
            windowManager?.addView(wrapper, params)
        } catch (_: Throwable) {}
    }

    private fun makeBtn(label: String, bgHex: String, textHex: String = "#FFFFFF", onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor(textHex))
            textSize = 12f
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun showSidebar() {
        if (sidebarView != null) {
            infoTextView?.text = readBatteryInfo()
            return
        }

        val containerBg = GradientDrawable().apply {
            setColor(Color.parseColor("#E60B0F17"))
            setStroke(dp(1), Color.parseColor("#EF4444"))
            cornerRadii = floatArrayOf(0f, 0f, dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), 0f, 0f)
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = containerBg
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        val title = TextView(this).apply {
            text = "MODBOOST SIDEBAR"
            setTextColor(Color.parseColor("#FCA5A5"))
            textSize = 12f
            paint.isFakeBoldText = true
        }

        val info = TextView(this).apply {
            text = readBatteryInfo()
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
            setPadding(0, dp(8), 0, dp(4))
        }
        infoTextView = info

        panel.addView(title)
        panel.addView(info)
        panel.addView(makeBtn("Bersih RAM (Shizuku)", "#1E293B", "#67E8F9") {
            runShizukuKillAll()
            infoTextView?.text = readBatteryInfo()
        })
        panel.addView(makeBtn("Buka Aplikasi ModBoost", "#EF4444", "#FFFFFF") {
            hideSidebar()
            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(openIntent)
        })
        panel.addView(makeBtn("Tutup Panel", "#1F2937", "#E2E8F0") {
            hideSidebar()
        })
        panel.addView(makeBtn("Matikan Overlay", "#3F1D1D", "#FCA5A5") {
            stopSelf()
        })

        val params = WindowManager.LayoutParams(
            dp(220),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            x = 0
            y = 0
        }
        applyCutoutShortEdges(params)

        sidebarView = panel
        try {
            windowManager?.addView(panel, params)
        } catch (_: Throwable) {}
    }

    private fun hideSidebar() {
        sidebarView?.let {
            try { windowManager?.removeView(it) } catch (_: Throwable) {}
        }
        sidebarView = null
        infoTextView = null
    }

    override fun onDestroy() {
        super.onDestroy()
        hideSidebar()
        edgeHandle?.let {
            try { windowManager?.removeView(it) } catch (_: Throwable) {}
        }
        edgeHandle = null
    }
}
