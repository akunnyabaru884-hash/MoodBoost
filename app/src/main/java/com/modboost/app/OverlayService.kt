package com.modboost.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast

class OverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var edgeHandle: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        createEdgeHandle()
    }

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
            .setContentText("Ketuk pegangan kiri layar untuk panel cepat.")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .build()

        startForeground(101, notification)
    }

    private fun createEdgeHandle() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val handle = View(this).apply {
            setBackgroundColor(Color.parseColor("#EF4444"))
            alpha = 0.85f
            setOnClickListener {
                Toast.makeText(this@OverlayService, "Panel Game Sidebar ModBoost", Toast.LENGTH_SHORT).show()
                val openIntent = Intent(this@OverlayService, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openIntent)
            }
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            18,
            220,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }

        edgeHandle = handle
        windowManager?.addView(handle, params)
    }

    override fun onDestroy() {
        super.onDestroy()
        edgeHandle?.let { windowManager?.removeView(it) }
        edgeHandle = null
    }
}
