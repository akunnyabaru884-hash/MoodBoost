package com.modboost.app

import android.app.ActivityManager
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
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class OverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var edgeHandle: View? = null
    private var edgePill: View? = null
    private var sidebarView: View? = null
    private var miniHudView: View? = null

    private var tempValView: TextView? = null
    private var batValView: TextView? = null
    private var ramValView: TextView? = null
    private var clockValView: TextView? = null
    private var miniHudText: TextView? = null
    private var titleText: TextView? = null
    private var panelBorderDrawable: GradientDrawable? = null

    private var currentMode = 2 // 0=Harian (Hijau), 1=Seimbang (Kuning), 2=X-Mode (Merah)
    private var dndOn = false
    private var animZero = true
    private var brightnessLevel = 1 // 0=Rendah, 1=Sedang, 2=Maks

    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            updateStats()
            handler.postDelayed(this, 2500L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startForegroundNotification()
        createEdgeHandle()
        handler.post(refreshRunnable)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        hideSidebar()
        hideMiniHud()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun modeAccentColor(): String = when (currentMode) {
        0 -> "#10B981" // Harian - Hijau
        1 -> "#F59E0B" // Seimbang - Kuning
        else -> "#FF1744" // X-Mode Fokus Game - Merah ROG
    }

    private fun modeName(): String = when (currentMode) {
        0 -> "NORMAL"
        1 -> "BALANCED"
        else -> "X-MODE"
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
                "ModBoost Game Genie",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("ModBoost X-Mode Aktif")
            .setContentText("Ketuk atau gesek garis neon di tepi kiri.")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .build()

        startForeground(101, notification)
    }

    private fun readTempC(): Double {
        return try {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 350) ?: 350) / 10.0
        } catch (_: Throwable) {
            0.0
        }
    }

    private fun readBatteryPct(): Int {
        return try {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else -1
        } catch (_: Throwable) {
            -1
        }
    }

    private fun readFreeRamGb(): String {
        return try {
            val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            String.format(Locale.US, "%.1f GB", mi.availMem / (1024.0 * 1024.0 * 1024.0))
        } catch (_: Throwable) {
            "- GB"
        }
    }

    private fun currentTime(): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

    private fun updateStats() {
        val temp = String.format(Locale.US, "%.0f°C", readTempC())
        val batPct = readBatteryPct()
        val bat = if (batPct >= 0) "$batPct%" else "-"
        val ram = readFreeRamGb()
        val clock = currentTime()

        tempValView?.text = temp
        batValView?.text = bat
        ramValView?.text = ram
        clockValView?.text = clock
        miniHudText?.text = "${modeName()}  •  $temp  •  $bat  •  $ram  •  $clock"
    }

    private fun runShizuku(command: String, successMsg: String) {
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
            val proc = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            proc.waitFor()
            Toast.makeText(this, successMsg, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(this, "Gagal menjalankan perintah.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateAccentUI() {
        val color = Color.parseColor(modeAccentColor())
        (edgePill?.background as? GradientDrawable)?.setColor(color)
        panelBorderDrawable?.setStroke(dp(1), color)
        titleText?.setTextColor(color)
        titleText?.text = "MODBOOST  //  ${modeName()}"
        updateStats()
    }

    private fun createEdgeHandle() {
        val wrapper = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        val pill = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor(modeAccentColor()))
                cornerRadii = floatArrayOf(0f, 0f, dp(6).toFloat(), dp(6).toFloat(), dp(6).toFloat(), dp(6).toFloat(), 0f, 0f)
                alpha = 240
            }
        }
        edgePill = pill
        wrapper.addView(pill, FrameLayout.LayoutParams(dp(6), dp(96), Gravity.START or Gravity.CENTER_VERTICAL))

        val params = WindowManager.LayoutParams(
            dp(22),
            dp(104),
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

        wrapper.post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                wrapper.systemGestureExclusionRects = listOf(Rect(0, 0, wrapper.width, wrapper.height))
            }
        }

        var startRawX = 0f
        var startRawY = 0f
        var initialY = 0
        var opened = false

        wrapper.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    initialY = params.y
                    opened = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (!opened && dx > dp(16) && dx > abs(dy)) {
                        opened = true
                        showSidebar()
                    } else if (!opened && abs(dy) > dp(10)) {
                        params.y = initialY + dy.toInt()
                        try { windowManager?.updateViewLayout(wrapper, params) } catch (_: Throwable) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (!opened && abs(dx) < dp(14) && abs(dy) < dp(14)) {
                        showSidebar()
                    }
                    true
                }
                else -> false
            }
        }

        edgeHandle = wrapper
        try { windowManager?.addView(wrapper, params) } catch (_: Throwable) {}
    }

    private fun makeStatCard(label: String, initial: String): Pair<LinearLayout, TextView> {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#141923"))
                setStroke(dp(1), Color.parseColor("#263042"))
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
        }
        val lbl = TextView(this).apply {
            text = label
            textSize = 9f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
        }
        val valView = TextView(this).apply {
            text = initial
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F8FAFC"))
            gravity = Gravity.CENTER
        }
        box.addView(lbl)
        box.addView(valView)
        return Pair(box, valView)
    }

    private fun makeTile(title: String, subtitle: String, accentHex: String = "#E2E8F0", onClick: (TextView) -> Unit): LinearLayout {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#151B26"))
                setStroke(dp(1), Color.parseColor("#2A3548"))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
        }
        val t = TextView(this).apply {
            text = title
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(accentHex))
        }
        val sub = TextView(this).apply {
            text = subtitle
            textSize = 9f
            setTextColor(Color.parseColor("#94A3B8"))
        }
        tile.addView(t)
        tile.addView(sub)
        tile.setOnClickListener { onClick(sub) }
        return tile
    }

    private fun makeFooterBtn(label: String, bgHex: String, textHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textHex))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(6), dp(8), dp(6), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun showSidebar() {
        if (sidebarView != null) {
            updateStats()
            return
        }

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#F0080B10"))
            setStroke(dp(1), Color.parseColor(modeAccentColor()))
            cornerRadii = floatArrayOf(0f, 0f, dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), 0f, 0f)
        }
        panelBorderDrawable = bg

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        val title = TextView(this).apply {
            text = "MODBOOST  //  ${modeName()}"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(modeAccentColor()))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleText = title
        val clock = TextView(this).apply {
            text = currentTime()
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        clockValView = clock
        header.addView(title)
        header.addView(clock)
        panel.addView(header)

        // Stat Row (Suhu, Baterai, RAM)
        val statsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        val (tempBox, tempV) = makeStatCard("SUHU", "-")
        val (batBox, batV) = makeStatCard("BATERAI", "-")
        val (ramBox, ramV) = makeStatCard("RAM FREE", "-")
        tempValView = tempV
        batValView = batV
        ramValView = ramV
        statsRow.addView(tempBox)
        statsRow.addView(batBox)
        statsRow.addView(ramBox)
        panel.addView(statsRow)

        // Row 1: Mode & Bersih RAM
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(makeTile("MODE", modeName(), modeAccentColor()) { sub ->
            currentMode = (currentMode + 1) % 3
            sub.text = modeName()
            updateAccentUI()
            val animVal = if (currentMode == 0) 1 else if (currentMode == 1) 0.5 else 0
            runShizuku(
                "settings put global window_animation_scale $animVal && settings put global transition_animation_scale $animVal && settings put global animator_duration_scale $animVal",
                "Mode ${modeName()} aktif"
            )
        })
        row1.addView(makeTile("BERSIH RAM", "Kill latar", "#00E5FF") {
            runShizuku("am kill-all", "Proses latar dibersihkan!")
            updateStats()
        })
        panel.addView(row1)

        // Row 2: DND & Animasi
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(makeTile("DND", if (dndOn) "Aktif" else "Mati", "#FDE047") { sub ->
            dndOn = !dndOn
            sub.text = if (dndOn) "Aktif" else "Mati"
            runShizuku("settings put global zen_mode ${if (dndOn) 1 else 0}", if (dndOn) "DND Aktif" else "DND Mati")
        })
        row2.addView(makeTile("ANIMASI", if (animZero) "0x Cepat" else "1x Normal", "#6EE7B7") { sub ->
            animZero = !animZero
            val v = if (animZero) 0 else 1
            sub.text = if (animZero) "0x Cepat" else "1x Normal"
            runShizuku(
                "settings put global window_animation_scale $v && settings put global transition_animation_scale $v && settings put global animator_duration_scale $v",
                "Animasi diatur ke ${v}x"
            )
        })
        panel.addView(row2)

        // Row 3: Mini HUD & Kecerahan
        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row3.addView(makeTile("MINI HUD", if (miniHudView != null) "Tampil" else "Mati", "#C4B5FD") { sub ->
            if (miniHudView == null) {
                showMiniHud()
                sub.text = "Tampil"
            } else {
                hideMiniHud()
                sub.text = "Mati"
            }
        })
        val brLabels = arrayOf("Rendah", "Sedang", "Maks")
        val brValues = arrayOf(65, 165, 255)
        row3.addView(makeTile("CAHAYA", brLabels[brightnessLevel], "#FDBA74") { sub ->
            brightnessLevel = (brightnessLevel + 1) % 3
            sub.text = brLabels[brightnessLevel]
            runShizuku("settings put system screen_brightness ${brValues[brightnessLevel]}", "Kecerahan: ${brLabels[brightnessLevel]}")
        })
        panel.addView(row3)

        // Footer buttons
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        footer.addView(makeFooterBtn("APLIKASI", "#1E293B", "#E2E8F0") {
            hideSidebar()
            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(openIntent)
        })
        footer.addView(makeFooterBtn("TUTUP", "#27272A", "#FFFFFF") {
            hideSidebar()
        })
        footer.addView(makeFooterBtn("OFF", "#450A0A", "#FCA5A5") {
            hideMiniHud()
            hideSidebar()
            stopSelf()
        })
        panel.addView(footer)

        val params = WindowManager.LayoutParams(
            dp(260),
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
        try { windowManager?.addView(panel, params) } catch (_: Throwable) {}
        updateStats()
    }

    private fun showMiniHud() {
        if (miniHudView != null) return
        val hud = TextView(this).apply {
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#F8FAFC"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC090D14"))
                setStroke(dp(1), Color.parseColor(modeAccentColor()))
                cornerRadius = dp(12).toFloat()
            }
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        miniHudText = hud

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(12)
        }
        applyCutoutShortEdges(params)

        // Draggable Mini HUD
        var sx = 0f; var sy = 0f; var ix = 0; var iy = 0
        hud.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ix = params.x; iy = params.y; true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = ix + (e.rawX - sx).toInt()
                    params.y = iy + (e.rawY - sy).toInt()
                    try { windowManager?.updateViewLayout(hud, params) } catch (_: Throwable) {}
                    true
                }
                else -> false
            }
        }

        miniHudView = hud
        try { windowManager?.addView(hud, params) } catch (_: Throwable) {}
        updateStats()
    }

    private fun hideMiniHud() {
        miniHudView?.let {
            try { windowManager?.removeView(it) } catch (_: Throwable) {}
        }
        miniHudView = null
        miniHudText = null
    }

    private fun hideSidebar() {
        sidebarView?.let {
            try { windowManager?.removeView(it) } catch (_: Throwable) {}
        }
        sidebarView = null
        tempValView = null
        batValView = null
        ramValView = null
        clockValView = null
        titleText = null
        panelBorderDrawable = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshRunnable)
        hideMiniHud()
        hideSidebar()
        edgeHandle?.let {
            try { windowManager?.removeView(it) } catch (_: Throwable) {}
        }
        edgeHandle = null
        super.onDestroy()
    }
}
