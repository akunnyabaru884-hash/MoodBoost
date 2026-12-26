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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        @Volatile var isAppInForeground: Boolean = false
        @Volatile var activeInstance: OverlayService? = null
    }

    private var windowManager: WindowManager? = null
    private var edgeHandle: View? = null
    private var edgePill: View? = null
    private var edgeChevron: TextView? = null
    private var edgeInnerDrawable: GradientDrawable? = null
    private var edgeParams: WindowManager.LayoutParams? = null
    private var sidebarView: View? = null
    private val floatingWindows = mutableMapOf<String, View>()

    private var fpsValView: TextView? = null
    private var tempValView: TextView? = null
    private var batValView: TextView? = null
    private var ramValView: TextView? = null
    private var clockValView: TextView? = null
    private var miniHudText: TextView? = null
    private var timerTextView: TextView? = null
    private var titleText: TextView? = null
    private var panelBorderDrawable: GradientDrawable? = null

    private var currentMode = 2 // 0=Normal (Hijau), 1=Seimbang (Kuning), 2=X-Mode (Merah)
    private var targetFps = 90
    private var dndOn = false
    private var animZero = true
    private var brightnessLevel = 1
    private var compactHandle = true

    private var timerRunning = false
    private var timerSeconds = 0

    private val handler = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            if (timerRunning) {
                timerSeconds++
                timerTextView?.text = formatTimer(timerSeconds)
            }
            updateStats()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        activeInstance = this
        val prefs = getSharedPreferences("modboost_prefs", MODE_PRIVATE)
        compactHandle = prefs.getBoolean("compact_handle", true)
        startForegroundNotification()
        createEdgeHandle()
        syncHandleVisibility()
        handler.post(tickRunnable)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        closeAllFloating()
        hideSidebar()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun modeAccent(): String = when (currentMode) {
        0 -> "#10B981"
        1 -> "#F59E0B"
        else -> "#FF1744"
    }

    private fun modeLabel(): String = when (currentMode) {
        0 -> "NORMAL"
        1 -> "SEIMBANG"
        else -> "X-MODE"
    }

    private fun formatTimer(sec: Int): String {
        val m = sec / 60
        val s = sec % 60
        return String.format(Locale.US, "%02d:%02d", m, s)
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun applyCutout(params: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    fun syncHandleVisibility() {
        handler.post {
            val shouldHide = isAppInForeground || sidebarView != null
            edgeHandle?.visibility = if (shouldHide) View.GONE else View.VISIBLE
        }
    }

    private fun startForegroundNotification() {
        val chId = "modboost_overlay"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(chId, "ModBoost Game Genie", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, chId)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        val n = b.setContentTitle("ModBoost ${modeLabel()} Aktif")
            .setContentText("Ketuk atau gesek tab neon di tepi kiri.")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .build()
        startForeground(101, n)
    }

    private fun readTempC(): Double = try {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 350) ?: 350) / 10.0
    } catch (_: Throwable) { 0.0 }

    private fun readBatteryPct(): Int = try {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val lv = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val sc = i?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (lv >= 0 && sc > 0) ((lv * 100f) / sc).toInt() else -1
    } catch (_: Throwable) { -1 }

    private fun readFreeRamGb(): String = try {
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        String.format(Locale.US, "%.1f GB", mi.availMem / (1024.0 * 1024.0 * 1024.0))
    } catch (_: Throwable) { "- GB" }

    private fun nowClock(): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

    private fun updateStats() {
        val t = String.format(Locale.US, "%.0f°C", readTempC())
        val bp = readBatteryPct()
        val b = if (bp >= 0) "$bp%" else "-"
        val r = readFreeRamGb()
        val c = nowClock()
        fpsValView?.text = "$targetFps FPS"
        tempValView?.text = t
        batValView?.text = b
        ramValView?.text = r
        clockValView?.text = c
        miniHudText?.text = "${modeLabel()} • ${targetFps}FPS • $t • $r • $c"
    }

    private fun runShizuku(command: String, okMsg: String) {
        try {
            if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Shizuku belum aktif / belum diberi izin.", Toast.LENGTH_SHORT).show()
                return
            }
            val m = Shizuku::class.java.getDeclaredMethod(
                "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
            )
            m.isAccessible = true
            val p = m.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            p.waitFor()
            Toast.makeText(this, okMsg, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(this, "Gagal menjalankan perintah.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createEdgeHandle() {
        val prefs = getSharedPreferences("modboost_prefs", MODE_PRIVATE)
        val savedY = prefs.getInt("handle_y", 0)
        val pillW = if (compactHandle) dp(12) else dp(16)
        val pillH = if (compactHandle) dp(58) else dp(82)

        val wrapper = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }

        val innerBg = GradientDrawable().apply {
            setColor(Color.parseColor("#E60B0F17"))
            setStroke(dp(1), Color.parseColor(modeAccent()))
            cornerRadii = floatArrayOf(0f, 0f, dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), 0f, 0f)
        }
        edgeInnerDrawable = innerBg

        val pillBox = FrameLayout(this).apply { background = innerBg }
        edgePill = pillBox

        val chevron = TextView(this).apply {
            text = "›"
            textSize = if (compactHandle) 14f else 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(modeAccent()))
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        edgeChevron = chevron
        pillBox.addView(chevron, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER
        ))

        wrapper.addView(pillBox, FrameLayout.LayoutParams(pillW, pillH, Gravity.START or Gravity.CENTER_VERTICAL))

        val params = WindowManager.LayoutParams(
            dp(26), pillH + dp(16), overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            x = 0; y = savedY
        }
        applyCutout(params)
        edgeParams = params

        wrapper.post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                wrapper.systemGestureExclusionRects = listOf(Rect(0, 0, wrapper.width, wrapper.height))
            }
        }

        var sx = 0f; var sy = 0f; var iy = 0; var opened = false; var movedY = false
        wrapper.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; iy = params.y; opened = false; movedY = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (!opened && dx > dp(18) && dx > abs(dy) * 1.15f) {
                        opened = true; showSidebar()
                    } else if (!opened && abs(dy) > dp(8)) {
                        movedY = true
                        val maxOffset = (resources.displayMetrics.heightPixels * 0.42f).toInt()
                        params.y = (iy + dy.toInt()).coerceIn(-maxOffset, maxOffset)
                        try { windowManager?.updateViewLayout(wrapper, params) } catch (_: Throwable) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (movedY) {
                        prefs.edit().putInt("handle_y", params.y).apply()
                    } else if (!opened && abs(e.rawX - sx) < dp(14) && abs(e.rawY - sy) < dp(14)) {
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

    private fun recreateEdgeHandle() {
        edgeHandle?.let { try { windowManager?.removeView(it) } catch (_: Throwable) {} }
        edgeHandle = null
        createEdgeHandle()
        syncHandleVisibility()
    }

    private fun refreshTheme() {
        val c = Color.parseColor(modeAccent())
        edgeInnerDrawable?.setStroke(dp(1), c)
        edgeChevron?.setTextColor(c)
        panelBorderDrawable?.setStroke(dp(1), c)
        titleText?.setTextColor(c)
        titleText?.text = "MODBOOST  //  ${modeLabel()}"
        fpsValView?.setTextColor(c)
        updateStats()
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text; textSize = 10f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#CBD5E1")); setPadding(dp(2), dp(8), 0, dp(4))
    }

    private fun statCard(label: String, initial: String, valColor: String): Pair<LinearLayout, TextView> {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#111722"))
                setStroke(dp(1), Color.parseColor("#243044"))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(9), dp(7), dp(9), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
        }
        val lbl = TextView(this).apply { text = label; textSize = 9f; setTextColor(Color.parseColor("#94A3B8")) }
        val v = TextView(this).apply { text = initial; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor(valColor)) }
        box.addView(lbl); box.addView(v)
        return Pair(box, v)
    }

    private fun chipBtn(label: String, active: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label; gravity = Gravity.CENTER; textSize = 10f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (active) Color.parseColor(modeAccent()) else Color.parseColor("#CBD5E1"))
        background = GradientDrawable().apply {
            setColor(if (active) Color.parseColor("#1E1218") else Color.parseColor("#111722"))
            setStroke(dp(1), if (active) Color.parseColor(modeAccent()) else Color.parseColor("#2B374B"))
            cornerRadius = dp(9).toFloat()
        }
        setPadding(dp(6), dp(7), dp(6), dp(7))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
        setOnClickListener { onClick() }
    }

    private fun actionTile(title: String, subText: String, accentHex: String, onClick: () -> Unit): LinearLayout {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#111722"))
                setStroke(dp(1), Color.parseColor("#263347"))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
            setOnClickListener { onClick() }
        }
        tile.addView(TextView(this).apply { text = title; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor(accentHex)) })
        tile.addView(TextView(this).apply { text = subText; textSize = 9f; setTextColor(Color.parseColor("#94A3B8")) })
        return tile
    }

    private fun footerBtn(label: String, bgHex: String, textHex: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label; gravity = Gravity.CENTER; textSize = 10f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor(textHex))
        background = GradientDrawable().apply { setColor(Color.parseColor(bgHex)); cornerRadius = dp(8).toFloat() }
        setPadding(dp(6), dp(8), dp(6), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
        setOnClickListener { onClick() }
    }

    private fun reopenSidebar() { hideSidebar(); showSidebar() }

    private fun showSidebar() {
        if (sidebarView != null) { updateStats(); return }

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#F2070A0F"))
            setStroke(dp(1), Color.parseColor(modeAccent()))
            cornerRadii = floatArrayOf(0f, 0f, dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), 0f, 0f)
        }
        panelBorderDrawable = bg

        val scroll = ScrollView(this).apply { background = bg; isVerticalScrollBarEnabled = false }
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(2), 0, dp(2), dp(6)) }
        val title = TextView(this).apply {
            text = "MODBOOST  //  ${modeLabel()}"; textSize = 11f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(modeAccent()))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleText = title
        val clock = TextView(this).apply { text = nowClock(); textSize = 11f; typeface = Typeface.MONOSPACE; setTextColor(Color.parseColor("#CBD5E1")) }
        clockValView = clock
        header.addView(title); header.addView(clock)
        panel.addView(header)

        val statRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val (fpsBox, fpsV) = statCard("FPS Target", "$targetFps FPS", modeAccent())
        val (tempBox, tempV) = statCard("Suhu HP", "-", "#F8FAFC")
        fpsValView = fpsV; tempValView = tempV
        statRow1.addView(fpsBox); statRow1.addView(tempBox)
        panel.addView(statRow1)

        val statRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val (ramBox, ramV) = statCard("RAM Bebas", "-", "#22D3EE")
        val (batBox, batV) = statCard("Baterai", "-", "#34D399")
        ramValView = ramV; batValView = batV
        statRow2.addView(ramBox); statRow2.addView(batBox)
        panel.addView(statRow2)

        panel.addView(sectionTitle("Mode Performa"))
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        modeRow.addView(chipBtn("Normal", currentMode == 0) {
            currentMode = 0; refreshTheme()
            runShizuku("settings put global window_animation_scale 1 && settings put global transition_animation_scale 1 && settings put global animator_duration_scale 1", "Mode Normal aktif")
            reopenSidebar()
        })
        modeRow.addView(chipBtn("Seimbang", currentMode == 1) {
            currentMode = 1; refreshTheme()
            runShizuku("settings put global window_animation_scale 0.5 && settings put global transition_animation_scale 0.5 && settings put global animator_duration_scale 0.5", "Mode Seimbang aktif")
            reopenSidebar()
        })
        modeRow.addView(chipBtn("X-Mode", currentMode == 2) {
            currentMode = 2; refreshTheme()
            runShizuku("settings put global window_animation_scale 0 && settings put global transition_animation_scale 0 && settings put global animator_duration_scale 0", "X-Mode aktif")
            reopenSidebar()
        })
        panel.addView(modeRow)

        panel.addView(sectionTitle("Mode Frame Rate"))
        val fpsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(60, 90, 120).forEach { fps ->
            fpsRow.addView(chipBtn("$fps", targetFps == fps) {
                targetFps = fps; updateStats(); reopenSidebar()
                Toast.makeText(this, "Target HUD: $fps FPS", Toast.LENGTH_SHORT).show()
            })
        }
        panel.addView(fpsRow)

        panel.addView(sectionTitle("Kontrol Cepat"))
        val ctrlRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ctrlRow1.addView(actionTile("DND: ${if (dndOn) "Aktif" else "Mati"}", "Jangan ganggu", if (dndOn) "#FDE047" else "#F8FAFC") {
            dndOn = !dndOn
            runShizuku("settings put global zen_mode ${if (dndOn) 1 else 0}", if (dndOn) "DND Aktif" else "DND Mati")
            reopenSidebar()
        })
        ctrlRow1.addView(actionTile("Bersih RAM", "Kill proses latar", "#22D3EE") {
            runShizuku("am kill-all", "Proses latar dibersihkan!")
            updateStats()
        })
        panel.addView(ctrlRow1)

        val ctrlRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ctrlRow2.addView(actionTile("Animasi", if (animZero) "0x Cepat" else "1x Normal", "#6EE7B7") {
            animZero = !animZero
            val v = if (animZero) 0 else 1
            runShizuku("settings put global window_animation_scale $v && settings put global transition_animation_scale $v && settings put global animator_duration_scale $v", "Animasi ${v}x")
            reopenSidebar()
        })
        val brLabels = arrayOf("Rendah", "Sedang", "Maks")
        val brVals = arrayOf(65, 165, 255)
        ctrlRow2.addView(actionTile("Cahaya", brLabels[brightnessLevel], "#FDBA74") {
            brightnessLevel = (brightnessLevel + 1) % 3
            runShizuku("settings put system screen_brightness ${brVals[brightnessLevel]}", "Cahaya: ${brLabels[brightnessLevel]}")
            reopenSidebar()
        })
        panel.addView(ctrlRow2)

        val sizeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(3), 0, 0) }
        sizeRow.addView(chipBtn("Handle: Kecil", compactHandle) {
            compactHandle = true
            getSharedPreferences("modboost_prefs", MODE_PRIVATE).edit().putBoolean("compact_handle", true).apply()
            recreateEdgeHandle(); reopenSidebar()
        })
        sizeRow.addView(chipBtn("Handle: Sedang", !compactHandle) {
            compactHandle = false
            getSharedPreferences("modboost_prefs", MODE_PRIVATE).edit().putBoolean("compact_handle", false).apply()
            recreateEdgeHandle(); reopenSidebar()
        })
        panel.addView(sizeRow)

        panel.addView(sectionTitle("Jendela Mengambang"))
        val flRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        flRow1.addView(actionTile("Mini HUD", "FPS & suhu", "#FFFFFF") { toggleFloating("hud") })
        flRow1.addView(actionTile("Catatan", "Info taktik", "#FFFFFF") { toggleFloating("notes") })
        panel.addView(flRow1)

        val flRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        flRow2.addView(actionTile("Timer Match", "Durasi main", "#FFFFFF") { toggleFloating("timer") })
        flRow2.addView(actionTile("Panduan", "Tips stabil", "#FFFFFF") { toggleFloating("guide") })
        panel.addView(flRow2)

        val footer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        footer.addView(footerBtn("APLIKASI", "#1E293B", "#E2E8F0") {
            hideSidebar()
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        })
        footer.addView(footerBtn("TUTUP", "#27272A", "#FFFFFF") { hideSidebar() })
        footer.addView(footerBtn("OFF", "#450A0A", "#FCA5A5") { closeAllFloating(); hideSidebar(); stopSelf() })
        panel.addView(footer)

        scroll.addView(panel)

        val maxH = (resources.displayMetrics.heightPixels * 0.92f).toInt()
        val params = WindowManager.LayoutParams(
            dp(268), maxH, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; x = 0; y = 0 }
        applyCutout(params)

        sidebarView = scroll
        syncHandleVisibility()
        try { windowManager?.addView(scroll, params) } catch (_: Throwable) {}
        updateStats()
    }

    private fun toggleFloating(kind: String) {
        floatingWindows[kind]?.let {
            try { windowManager?.removeView(it) } catch (_: Throwable) {}
            floatingWindows.remove(kind)
            if (kind == "hud") miniHudText = null
            if (kind == "timer") timerTextView = null
            return
        }

        val params = WindowManager.LayoutParams(
            if (kind == "hud") WindowManager.LayoutParams.WRAP_CONTENT else dp(210),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            (if (kind == "notes") 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = when (kind) { "notes" -> -dp(40); "timer" -> dp(60); else -> 0 }
            y = when (kind) { "hud" -> dp(10); "notes" -> dp(48); "timer" -> dp(80); else -> dp(60) }
        }
        applyCutout(params)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60B0F17"))
                setStroke(dp(1), Color.parseColor(modeAccent()))
                cornerRadius = dp(12).toFloat()
            }
            setPadding(dp(10), dp(7), dp(10), dp(8))
        }

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val lbl = TextView(this).apply {
            text = when (kind) {
                "hud" -> "HUD"
                "notes" -> "CATATAN TAKTIK"
                "timer" -> "TIMER MATCH"
                else -> "PANDUAN STABIL"
            }
            textSize = 10f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor(modeAccent()))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "  ×  "; textSize = 13f; setTextColor(Color.parseColor("#CBD5E1"))
            setOnClickListener { toggleFloating(kind) }
        }
        bar.addView(lbl); bar.addView(closeBtn)

        var sx = 0f; var sy = 0f; var ix = 0; var iy = 0
        bar.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ix = params.x; iy = params.y; true }
                MotionEvent.ACTION_MOVE -> {
                    params.x = ix + (e.rawX - sx).toInt(); params.y = iy + (e.rawY - sy).toInt()
                    try { windowManager?.updateViewLayout(box, params) } catch (_: Throwable) {}
                    true
                }
                else -> false
            }
        }

        if (kind == "hud") {
            val tv = TextView(this).apply { textSize = 10f; typeface = Typeface.MONOSPACE; setTextColor(Color.parseColor("#F8FAFC")) }
            miniHudText = tv
            box.addView(tv)
            box.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ix = params.x; iy = params.y; true }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = ix + (e.rawX - sx).toInt(); params.y = iy + (e.rawY - sy).toInt()
                        try { windowManager?.updateViewLayout(box, params) } catch (_: Throwable) {}
                        true
                    }
                    else -> false
                }
            }
        } else {
            box.addView(bar)
            when (kind) {
                "notes" -> box.addView(EditText(this).apply {
                    hint = "Tulis catatan/combo..."; setHintTextColor(Color.parseColor("#64748B"))
                    setTextColor(Color.parseColor("#FFFFFF")); textSize = 11f; minLines = 2; background = null
                })
                "timer" -> {
                    val tv = TextView(this).apply {
                        text = formatTimer(timerSeconds); textSize = 18f; gravity = Gravity.CENTER
                        typeface = Typeface.MONOSPACE; setTextColor(Color.parseColor("#FFFFFF"))
                        setPadding(0, dp(4), 0, dp(6))
                    }
                    timerTextView = tv
                    box.addView(tv)
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    row.addView(footerBtn(if (timerRunning) "PAUSE" else "MULAI", "#1E293B", "#6EE7B7") {
                        timerRunning = !timerRunning; toggleFloating("timer"); toggleFloating("timer")
                    })
                    row.addView(footerBtn("RESET", "#27272A", "#FCA5A5") {
                        timerRunning = false; timerSeconds = 0; timerTextView?.text = "00:00"
                    })
                    box.addView(row)
                }
                "guide" -> box.addView(TextView(this).apply {
                    text = "• Jaga suhu < 41°C\n• Hindari main sambil ngecas\n• Aktifkan DND biar FPS stabil\n• Bersihkan RAM sebelum match"
                    textSize = 10f; setTextColor(Color.parseColor("#CBD5E1")); setPadding(0, dp(4), 0, 0)
                })
            }
        }

        floatingWindows[kind] = box
        hideSidebar()
        try { windowManager?.addView(box, params) } catch (_: Throwable) {}
        updateStats()
    }

    private fun closeAllFloating() {
        floatingWindows.values.forEach { try { windowManager?.removeView(it) } catch (_: Throwable) {} }
        floatingWindows.clear()
        miniHudText = null
        timerTextView = null
    }

    private fun hideSidebar() {
        sidebarView?.let { try { windowManager?.removeView(it) } catch (_: Throwable) {} }
        sidebarView = null
        syncHandleVisibility()
        fpsValView = null; tempValView = null; batValView = null; ramValView = null
        clockValView = null; titleText = null; panelBorderDrawable = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        closeAllFloating()
        hideSidebar()
        edgeHandle?.let { try { windowManager?.removeView(it) } catch (_: Throwable) {} }
        edgeHandle = null
        if (activeInstance === this) activeInstance = null
        super.onDestroy()
    }
}
