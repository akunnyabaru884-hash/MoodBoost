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
    private var edgeStripe: View? = null
    private var edgeInnerDrawable: GradientDrawable? = null
    private var sidebarView: View? = null
    private val floatingWindows = mutableMapOf<String, View>()

    private var fpsValView: TextView? = null
    private var tempValView: TextView? = null
    private var tempBarFill: View? = null
    private var batValView: TextView? = null
    private var batBarFill: View? = null
    private var ramValView: TextView? = null
    private var clockValView: TextView? = null
    private var modeBadgeView: TextView? = null
    private var miniHudText: TextView? = null
    private var timerTextView: TextView? = null
    private var panelBorderDrawable: GradientDrawable? = null
    private var topAccentBar: View? = null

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
        compactHandle = getSharedPreferences("modboost_prefs", MODE_PRIVATE)
            .getBoolean("compact_handle", true)
        startForegroundNotification()
        createEdgeHandle()
        syncHandleVisibility()
        handler.post(tickRunnable)
    }

    private fun forceShutdownOverlay() {
        handler.removeCallbacks(tickRunnable)
        closeAllFloating()
        hideSidebar()
        edgeHandle?.let { try { windowManager?.removeView(it) } catch (_: Throwable) {} }
        edgeHandle = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        forceShutdownOverlay()
        super.onTaskRemoved(rootIntent)
    }

    private fun modeAccent(): String = when (currentMode) {
        0 -> "#6EE7B7" // Normal - soft sage green
        1 -> "#FCD34D" // Seimbang - soft warm amber
        else -> "#94A3B8" // X-Mode - natural titanium gray
    }

    private fun modeSoftBg(): String = when (currentMode) {
        0 -> "#226EE7B7"
        1 -> "#22FCD34D"
        else -> "#2894A3B8"
    }

    private fun modeLabel(): String = when (currentMode) {
        0 -> "NORMAL"
        1 -> "SEIMBANG"
        else -> "X-MODE"
    }

    private fun formatTimer(sec: Int): String =
        String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60)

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
        startForeground(
            101,
            b.setContentTitle("ModBoost ${modeLabel()} Aktif")
                .setContentText("Ketuk atau gesek tab neon di tepi kiri.")
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .build()
        )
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

    private fun updateBarFill(view: View?, fraction: Float, colorHex: String) {
        view ?: return
        val parent = view.parent as? View ?: return
        val w = parent.width
        if (w <= 0) {
            parent.post { updateBarFill(view, fraction, colorHex) }
            return
        }
        val lp = view.layoutParams
        lp.width = (w * fraction.coerceIn(0.08f, 1f)).toInt()
        view.layoutParams = lp
        view.background = GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(4).toFloat()
        }
    }

    private fun updateStats() {
        val tempC = readTempC()
        val tempStr = String.format(Locale.US, "%.0f°C", tempC)
        val tempColor = when {
            tempC >= 42 -> "#EF4444"
            tempC >= 39 -> "#F59E0B"
            else -> "#10B981"
        }
        val bp = readBatteryPct()
        val batStr = if (bp >= 0) "$bp%" else "-"
        val batColor = when {
            bp in 0..20 -> "#EF4444"
            bp in 21..45 -> "#F59E0B"
            else -> "#34D399"
        }
        val ram = readFreeRamGb()
        val c = nowClock()

        fpsValView?.text = "$targetFps FPS"
        tempValView?.text = tempStr
        tempValView?.setTextColor(Color.parseColor(tempColor))
        updateBarFill(tempBarFill, ((tempC - 26.0) / 22.0).toFloat(), tempColor)

        batValView?.text = batStr
        batValView?.setTextColor(Color.parseColor(batColor))
        updateBarFill(batBarFill, if (bp >= 0) bp / 100f else 0.5f, batColor)

        ramValView?.text = ram
        clockValView?.text = c
        miniHudText?.text = "${modeLabel()}  •  ${targetFps}FPS  •  $tempStr  •  $ram  •  $c"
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
        val pillW = if (compactHandle) dp(14) else dp(18)
        val pillH = if (compactHandle) dp(64) else dp(86)

        val wrapper = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }

        val innerBg = GradientDrawable().apply {
            setColor(Color.parseColor("#B30F172A"))
            setStroke(dp(1), Color.parseColor(modeAccent()))
            cornerRadii = floatArrayOf(0f, 0f, dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), 0f, 0f)
        }
        edgeInnerDrawable = innerBg

        val pillBox = FrameLayout(this).apply { background = innerBg }
        edgePill = pillBox

        // Subtle left neon energy stripe
        val stripe = View(this).apply { setBackgroundColor(Color.parseColor(modeAccent())) }
        edgeStripe = stripe
        pillBox.addView(stripe, FrameLayout.LayoutParams(dp(2), (pillH * 0.62f).toInt(), Gravity.START or Gravity.CENTER_VERTICAL))

        val chevron = TextView(this).apply {
            text = "›"
            textSize = if (compactHandle) 15f else 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(modeAccent()))
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(dp(2), 0, 0, 0)
        }
        edgeChevron = chevron
        pillBox.addView(chevron, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER
        ))

        wrapper.addView(pillBox, FrameLayout.LayoutParams(pillW, pillH, Gravity.START or Gravity.CENTER_VERTICAL))

        val params = WindowManager.LayoutParams(
            dp(32), pillH + dp(20), overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; x = 0; y = savedY }
        applyCutout(params)

        wrapper.post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                wrapper.systemGestureExclusionRects = listOf(Rect(0, 0, wrapper.width, wrapper.height))
            }
        }

        var sx = 0f; var sy = 0f; var iy = 0; var opened = false; var movedY = false
        wrapper.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    sx = e.rawX; sy = e.rawY; iy = params.y; opened = false; movedY = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (!opened && dx > dp(10) && dx >= abs(dy) * 0.7f) {
                        opened = true; showSidebar()
                    } else if (!opened && abs(dy) > dp(10)) {
                        movedY = true
                        val maxOff = (resources.displayMetrics.heightPixels * 0.42f).toInt()
                        params.y = (iy + dy.toInt()).coerceIn(-maxOff, maxOff)
                        try { windowManager?.updateViewLayout(wrapper, params) } catch (_: Throwable) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (!opened && dx > dp(10) && dx >= abs(dy) * 0.7f) {
                        opened = true; showSidebar()
                    } else if (movedY) {
                        prefs.edit().putInt("handle_y", params.y).apply()
                    } else if (!opened && abs(dx) < dp(14) && abs(dy) < dp(14)) {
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
        edgeStripe?.setBackgroundColor(c)
        panelBorderDrawable?.setStroke(dp(1), c)
        topAccentBar?.setBackgroundColor(c)
        modeBadgeView?.text = modeLabel()
        modeBadgeView?.setTextColor(c)
        modeBadgeView?.background = GradientDrawable().apply {
            setColor(Color.parseColor(modeSoftBg()))
            setStroke(dp(1), c)
            cornerRadius = dp(6).toFloat()
        }
        fpsValView?.setTextColor(c)
        updateStats()
    }

    private fun sectionLabel(text: String): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(9), dp(2), dp(4))
        }
        row.addView(View(this).apply {
            setBackgroundColor(Color.parseColor(modeAccent()))
            layoutParams = LinearLayout.LayoutParams(dp(3), dp(10)).apply { rightMargin = dp(6) }
        })
        row.addView(TextView(this).apply {
            this.text = text.uppercase(Locale.getDefault())
            textSize = 9.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#94A3B8"))
            letterSpacing = 0.08f
        })
        return row
    }

    private fun makeMiniBar(): Pair<FrameLayout, View> {
        val track = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(4).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply {
                topMargin = dp(5)
            }
        }
        val fill = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(16), FrameLayout.LayoutParams.MATCH_PARENT)
        }
        track.addView(fill)
        return Pair(track, fill)
    }

    private fun statCard(label: String, initial: String, valColor: String, withBar: Boolean = false): Triple<LinearLayout, TextView, View?> {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1520"))
                setStroke(dp(1), Color.parseColor("#222E42"))
                cornerRadius = dp(11).toFloat()
            }
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
        }
        box.addView(TextView(this).apply {
            text = label; textSize = 9f; setTextColor(Color.parseColor("#8A99AE"))
        })
        val v = TextView(this).apply {
            text = initial; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(valColor))
            setPadding(0, dp(1), 0, 0)
        }
        box.addView(v)
        var fillView: View? = null
        if (withBar) {
            val (track, fill) = makeMiniBar()
            box.addView(track)
            fillView = fill
        }
        return Triple(box, v, fillView)
    }

    private fun segmentedGroup(items: List<Triple<String, Boolean, () -> Unit>>): LinearLayout {
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0C111A"))
                setStroke(dp(1), Color.parseColor("#1E293B"))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        items.forEach { (label, active, onClick) ->
            track.addView(TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (active) Color.parseColor(modeAccent()) else Color.parseColor("#94A3B8"))
                background = GradientDrawable().apply {
                    setColor(if (active) Color.parseColor(modeSoftBg()) else Color.TRANSPARENT)
                    if (active) setStroke(dp(1), Color.parseColor(modeAccent()))
                    cornerRadius = dp(7).toFloat()
                }
                setPadding(dp(4), dp(7), dp(4), dp(7))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { onClick() }
            })
        }
        return track
    }

    private fun gamingTile(icon: String, title: String, subText: String, active: Boolean, accentHex: String, onClick: () -> Unit): LinearLayout {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor(modeSoftBg()) else Color.parseColor("#0F1520"))
                setStroke(dp(1), if (active) Color.parseColor(modeAccent()) else Color.parseColor("#233044"))
                cornerRadius = dp(11).toFloat()
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
            setOnClickListener { onClick() }
        }
        tile.addView(TextView(this).apply {
            text = icon
            textSize = 14f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#182130"))
                cornerRadius = dp(7).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { rightMargin = dp(7) }
        })
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = title; textSize = 10.5f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (active) Color.parseColor("#FFFFFF") else Color.parseColor(accentHex))
        })
        textCol.addView(TextView(this).apply {
            text = subText; textSize = 8.5f; setTextColor(Color.parseColor("#94A3B8"))
        })
        tile.addView(textCol)
        return tile
    }

    private fun footerBtn(label: String, bgHex: String, textHex: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label; gravity = Gravity.CENTER; textSize = 10f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor(textHex))
        background = GradientDrawable().apply { setColor(Color.parseColor(bgHex)); cornerRadius = dp(9).toFloat() }
        setPadding(dp(6), dp(9), dp(6), dp(9))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
        setOnClickListener { onClick() }
    }

    private fun reopenSidebar() { hideSidebar(); showSidebar() }

    private fun showSidebar() {
        if (sidebarView != null) { updateStats(); return }

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#F506080D"))
            setStroke(dp(1), Color.parseColor(modeAccent()))
            cornerRadii = floatArrayOf(0f, 0f, dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), 0f, 0f)
        }
        panelBorderDrawable = bg

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
        }

        // Top Neon Accent Line
        val accentLine = View(this).apply {
            setBackgroundColor(Color.parseColor(modeAccent()))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3))
        }
        topAccentBar = accentLine
        outer.addView(accentLine)

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }

        // Header Bar
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        val brand = TextView(this).apply {
            text = "MODBOOST"
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.08f
            setTextColor(Color.parseColor("#FFFFFF"))
        }
        val badge = TextView(this).apply {
            text = modeLabel()
            textSize = 8.5f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(modeAccent()))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(modeSoftBg()))
                setStroke(dp(1), Color.parseColor(modeAccent()))
                cornerRadius = dp(6).toFloat()
            }
            setPadding(dp(6), dp(2), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(7) }
        }
        modeBadgeView = badge
        val spacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        val clock = TextView(this).apply {
            text = nowClock(); textSize = 11f; typeface = Typeface.MONOSPACE; setTextColor(Color.parseColor("#CBD5E1"))
        }
        clockValView = clock
        header.addView(brand); header.addView(badge); header.addView(spacer); header.addView(clock)
        panel.addView(header)

        // 2x2 Stat Cards with Live Bars
        val statRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val (fpsBox, fpsV, _) = statCard("FPS Target", "$targetFps FPS", modeAccent(), false)
        val (tempBox, tempV, tempFill) = statCard("Suhu HP", "-", "#10B981", true)
        fpsValView = fpsV; tempValView = tempV; tempBarFill = tempFill
        statRow1.addView(fpsBox); statRow1.addView(tempBox)
        panel.addView(statRow1)

        val statRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val (ramBox, ramV, _) = statCard("RAM Bebas", "-", "#22D3EE", false)
        val (batBox, batV, batFill) = statCard("Baterai", "-", "#34D399", true)
        ramValView = ramV; batValView = batV; batBarFill = batFill
        statRow2.addView(ramBox); statRow2.addView(batBox)
        panel.addView(statRow2)

        // Mode Performa (Segmented Control)
        panel.addView(sectionLabel("Mode Performa"))
        panel.addView(segmentedGroup(listOf(
            Triple("Normal", currentMode == 0) {
                currentMode = 0; refreshTheme()
                runShizuku("settings put global window_animation_scale 1 && settings put global transition_animation_scale 1 && settings put global animator_duration_scale 1", "Mode Normal aktif")
                reopenSidebar()
            },
            Triple("Seimbang", currentMode == 1) {
                currentMode = 1; refreshTheme()
                runShizuku("settings put global window_animation_scale 0.5 && settings put global transition_animation_scale 0.5 && settings put global animator_duration_scale 0.5", "Mode Seimbang aktif")
                reopenSidebar()
            },
            Triple("X-Mode", currentMode == 2) {
                currentMode = 2; refreshTheme()
                runShizuku("settings put global window_animation_scale 0 && settings put global transition_animation_scale 0 && settings put global animator_duration_scale 0", "X-Mode aktif")
                reopenSidebar()
            }
        )))

        // Mode Frame Rate (Segmented Control)
        panel.addView(sectionLabel("Mode Frame Rate"))
        panel.addView(segmentedGroup(listOf(60, 90, 120).map { fps ->
            Triple("$fps Hz", targetFps == fps) {
                targetFps = fps; updateStats(); reopenSidebar()
                Toast.makeText(this, "Target HUD: $fps FPS", Toast.LENGTH_SHORT).show()
            }
        }))

        // Kontrol Cepat (2x2 with icons & active glow)
        panel.addView(sectionLabel("Kontrol Cepat"))
        val ctrlRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ctrlRow1.addView(gamingTile("🔕", "DND", if (dndOn) "Aktif" else "Mati", dndOn, "#FDE047") {
            dndOn = !dndOn
            runShizuku("settings put global zen_mode ${if (dndOn) 1 else 0}", if (dndOn) "DND Aktif" else "DND Mati")
            reopenSidebar()
        })
        ctrlRow1.addView(gamingTile("🚀", "Bersih RAM", "Kill latar", false, "#22D3EE") {
            runShizuku("am kill-all", "Proses latar dibersihkan!")
            updateStats()
        })
        panel.addView(ctrlRow1)

        val ctrlRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ctrlRow2.addView(gamingTile("⚡", "Animasi", if (animZero) "0x Cepat" else "1x Normal", animZero, "#6EE7B7") {
            animZero = !animZero
            val v = if (animZero) 0 else 1
            runShizuku("settings put global window_animation_scale $v && settings put global transition_animation_scale $v && settings put global animator_duration_scale $v", "Animasi ${v}x")
            reopenSidebar()
        })
        val brLabels = arrayOf("Rendah", "Sedang", "Maks")
        val brVals = arrayOf(65, 165, 255)
        ctrlRow2.addView(gamingTile("☀", "Cahaya", brLabels[brightnessLevel], false, "#FDBA74") {
            brightnessLevel = (brightnessLevel + 1) % 3
            runShizuku("settings put system screen_brightness ${brVals[brightnessLevel]}", "Cahaya: ${brLabels[brightnessLevel]}")
            reopenSidebar()
        })
        panel.addView(ctrlRow2)

        // Ukuran Handle (Segmented)
        panel.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(5)) })
        panel.addView(segmentedGroup(listOf(
            Triple("Handle Kecil", compactHandle) {
                compactHandle = true
                getSharedPreferences("modboost_prefs", MODE_PRIVATE).edit().putBoolean("compact_handle", true).apply()
                recreateEdgeHandle(); reopenSidebar()
            },
            Triple("Handle Sedang", !compactHandle) {
                compactHandle = false
                getSharedPreferences("modboost_prefs", MODE_PRIVATE).edit().putBoolean("compact_handle", false).apply()
                recreateEdgeHandle(); reopenSidebar()
            }
        )))

        // Jendela Mengambang (2x2 with icons & active glow)
        panel.addView(sectionLabel("Jendela Mengambang"))
        val flRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        flRow1.addView(gamingTile("📊", "Mini HUD", if (floatingWindows.containsKey("hud")) "Aktif" else "FPS & suhu", floatingWindows.containsKey("hud"), "#F8FAFC") { toggleFloating("hud") })
        flRow1.addView(gamingTile("📝", "Catatan", if (floatingWindows.containsKey("notes")) "Aktif" else "Info taktik", floatingWindows.containsKey("notes"), "#F8FAFC") { toggleFloating("notes") })
        panel.addView(flRow1)

        val flRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        flRow2.addView(gamingTile("⏱", "Timer", if (floatingWindows.containsKey("timer")) "Aktif" else "Durasi main", floatingWindows.containsKey("timer"), "#F8FAFC") { toggleFloating("timer") })
        flRow2.addView(gamingTile("🎮", "Panduan", if (floatingWindows.containsKey("guide")) "Aktif" else "Tips stabil", floatingWindows.containsKey("guide"), "#F8FAFC") { toggleFloating("guide") })
        panel.addView(flRow2)

        val flRow3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        flRow3.addView(gamingTile("💬", "WhatsApp", "Mini window", false, "#34D399") { openExternalFloating("com.whatsapp", "WhatsApp") })
        flRow3.addView(gamingTile("🎵", "TikTok", "Mini window", false, "#F472B6") { openExternalFloating("com.ss.android.ugc.trill", "TikTok") })
        panel.addView(flRow3)

        // Footer
        val footer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        footer.addView(footerBtn("APLIKASI", "#172030", "#E2E8F0") {
            hideSidebar()
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        })
        footer.addView(footerBtn("TUTUP", "#27272A", "#FFFFFF") { hideSidebar() })
        footer.addView(footerBtn("OFF", "#450A0A", "#FCA5A5") { forceShutdownOverlay() })
        panel.addView(footer)

        scroll.addView(panel)
        outer.addView(scroll)

        val maxH = (resources.displayMetrics.heightPixels * 0.93f).toInt()

        // Fullscreen transparent backdrop: tap empty screen area to close sidebar!
        val backdrop = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#55000000"))
            setOnClickListener { hideSidebar() }
        }
        val panelLp = FrameLayout.LayoutParams(dp(282), maxH, Gravity.START or Gravity.CENTER_VERTICAL)
        outer.isClickable = true
        outer.setOnClickListener { /* Consume click inside panel so it does not close */ }
        backdrop.addView(outer, panelLp)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 0 }
        applyCutout(params)

        var bsx = 0f
        backdrop.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { bsx = e.rawX; false }
                MotionEvent.ACTION_MOVE -> {
                    if (bsx - e.rawX > dp(36)) { hideSidebar(); true } else false
                }
                else -> false
            }
        }

        outer.translationX = -dp(290).toFloat()
        sidebarView = backdrop
        syncHandleVisibility()
        try {
            windowManager?.addView(backdrop, params)
            outer.animate().translationX(0f).setDuration(190L).start()
        } catch (_: Throwable) {}
        updateStats()
    }

    private fun openExternalFloating(pkg: String, label: String) {
        try {
            val intent = packageManager.getLaunchIntentForPackage(pkg)
                ?: (if (pkg == "com.ss.android.ugc.trill") packageManager.getLaunchIntentForPackage("com.zhiliaoapp.musically") else null)
            if (intent == null) {
                Toast.makeText(this, "$label tidak terpasang.", Toast.LENGTH_SHORT).show()
                return
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            var launchedFreeform = false
            try {
                val opts = android.app.ActivityOptions.makeBasic()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val m = opts.javaClass.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                    m.invoke(opts, 5) // WINDOWING_MODE_FREEFORM
                }
                startActivity(intent, opts.toBundle())
                launchedFreeform = true
            } catch (_: Throwable) {
                startActivity(intent)
            }
            if (!launchedFreeform) {
                Toast.makeText(this, "HP membatasi mode mengambang untuk $label — aktifkan 'Freeform windows' di Opsi Pengembang atau pakai Split Screen.", Toast.LENGTH_LONG).show()
            }
            hideSidebar()
        } catch (_: Throwable) {
            Toast.makeText(this, "Gagal membuka $label.", Toast.LENGTH_SHORT).show()
        }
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
            if (kind == "hud") WindowManager.LayoutParams.WRAP_CONTENT else dp(215),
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
                setColor(Color.parseColor("#EB070A10"))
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
                    row.addView(footerBtn(if (timerRunning) "PAUSE" else "MULAI", "#172030", "#6EE7B7") {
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
        fpsValView = null; tempValView = null; tempBarFill = null
        batValView = null; batBarFill = null; ramValView = null
        clockValView = null; modeBadgeView = null; topAccentBar = null; panelBorderDrawable = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        closeAllFloating()
        hideSidebar()
        edgeHandle?.let { try { windowManager?.removeView(it) } catch (_: Throwable) {} }
        edgeHandle = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        if (activeInstance === this) activeInstance = null
        super.onDestroy()
    }
}
