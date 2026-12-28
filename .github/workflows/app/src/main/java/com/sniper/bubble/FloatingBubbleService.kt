package com.sniper.bubble

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class FloatingBubbleService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var bubbleView: TextView
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private var panelView: LinearLayout? = null
    private var listText: TextView? = null
    private var statusText: TextView? = null
    private var proxy: LocalSnifferProxy? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startAsForeground()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        proxy = LocalSnifferProxy(this, 8899).also { it.start() }
        createBubble()

        CapturedStore.onUpdate = {
            mainHandler.post { refreshUI() }
        }
    }

    private fun startAsForeground() {
        val chId = "sniper_bubble_ch"
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(chId, "Sniper Bubble Service", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = Notification.Builder(this, chId)
            .setContentTitle("Sniper Bubble Active")
            .setContentText("Proxy 127.0.0.1:8899 | Bubble screen par active hai")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(101, notif)
        }
    }

    private fun createBubble() {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#2563EB"))
            setStroke(4, Color.WHITE)
        }

        bubbleView = TextView(this).apply {
            text = "🎯\n0"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            background = bg
            setPadding(18, 12, 18, 12)
        }

        bubbleParams = WindowManager.LayoutParams(
            155,
            155,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 350
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        bubbleView.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = bubbleParams.x
                    initY = bubbleParams.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    bubbleParams.x = initX + dx
                    bubbleParams.y = initY + dy
                    wm.updateViewLayout(bubbleView, bubbleParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel()
                    true
                }
                else -> false
            }
        }

        wm.addView(bubbleView, bubbleParams)
    }

    private fun togglePanel() {
        if (panelView != null) {
            try { wm.removeView(panelView) } catch (_: Exception) {}
            panelView = null
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EE0F172A"))
            setPadding(28, 28, 28, 28)
        }

        val header = TextView(this).apply {
            text = "🎯 Ghost Sniper Queue (Proxy :8899)"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 16f
        }
        root.addView(header)

        statusText = TextView(this).apply {
            text = "Captured: ${CapturedStore.items.size} | Tokens: ${CapturedStore.latestHeaders.size}"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setPadding(0, 8, 0, 12)
        }
        root.addView(statusText)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 380)
        }
        listText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
        }
        scroll.addView(listText)
        root.addView(scroll)

        val pushBtn = Button(this).apply {
            text = "🚀 Push All to Telegram Queue"
            setBackgroundColor(Color.parseColor("#16A34A"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                val snapshot = CapturedStore.items.toList()
                if (snapshot.isEmpty()) {
                    Toast.makeText(this@FloatingBubbleService, "Abhi koi video/API capture nahi hua!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                statusText?.text = "Telegram Control Channel par bhej rahe hain..."
                scope.launch {
                    val job = TelegramPusher.buildJobJson(this@FloatingBubbleService, snapshot)
                    val (ok, msg) = TelegramPusher.pushJobToControlChannel(this@FloatingBubbleService, job)
                    withContext(Dispatchers.Main) {
                        statusText?.text = msg
                        Toast.makeText(this@FloatingBubbleService, msg, Toast.LENGTH_LONG).show()
                        if (ok) CapturedStore.clear()
                    }
                }
            }
        }
        root.addView(pushBtn)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val autoBtn = Button(this).apply {
            text = if (CapturedStore.autoPushEnabled) "Auto-Push: ON" else "Auto-Push: OFF"
            setOnClickListener {
                CapturedStore.autoPushEnabled = !CapturedStore.autoPushEnabled
                text = if (CapturedStore.autoPushEnabled) "Auto-Push: ON" else "Auto-Push: OFF"
            }
        }

        val tokenBtn = Button(this).apply {
            text = "🔑 Push Token"
            setOnClickListener {
                scope.launch {
                    val ok = TelegramPusher.pushTokenUpdate(this@FloatingBubbleService)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@FloatingBubbleService,
                            if (ok) "Fresh Token Cloud par update ho gaya!" else "Token empty ya error!",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        val closeBtn = Button(this).apply {
            text = "Hide"
            setOnClickListener { togglePanel() }
        }

        row.addView(autoBtn)
        row.addView(tokenBtn)
        row.addView(closeBtn)
        root.addView(row)

        val stopBtn = Button(this).apply {
            text = "Clear List / Stop Bubble"
            setBackgroundColor(Color.parseColor("#DC2626"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                CapturedStore.clear()
                stopSelf()
            }
        }
        root.addView(stopBtn)

        val panelParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        panelView = root
        wm.addView(root, panelParams)
        refreshUI()
    }

    private fun refreshUI() {
        val count = CapturedStore.items.size
        bubbleView.text = "🎯\n$count"
        statusText?.text = "Captured: $count | Auth Keys: ${CapturedStore.latestHeaders.size}"
        val preview = CapturedStore.items.takeLast(12).joinToString("\n\n") {
            "[${it.kind.uppercase()}] ${it.title}\n${it.url.take(75)}"
        }
        listText?.text = preview.ifBlank { "Koi item nahi — Coaching App ya Web Sniper mein course kholein." }
    }

    override fun onDestroy() {
        super.onDestroy()
        CapturedStore.onUpdate = null
        proxy?.stop()
        scope.cancel()
        try { wm.removeView(bubbleView) } catch (_: Exception) {}
        try { panelView?.let { wm.removeView(it) } } catch (_: Exception) {}
    }
}
