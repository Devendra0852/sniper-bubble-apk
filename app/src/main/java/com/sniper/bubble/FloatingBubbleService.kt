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
        val chId = "sniper_ultra_v4_ch"
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(chId, "Sniper Ultra v4", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = Notification.Builder(this, chId)
            .setContentTitle("Sniper Ultra v4.0 Active")
            .setContentText("Target: ${CapturedStore.selectedAppName.ifBlank { "Selected App" }} | MITM + Key Vault ON")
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
            155, 155,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 330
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
            setBackgroundColor(Color.parseColor("#F50B1120"))
            setPadding(26, 26, 26, 26)
        }

        root.addView(TextView(this).apply {
            text = "⚡ Sniper Ultra v4.0 — ${CapturedStore.selectedAppName.ifBlank { "Vault" }}"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 15f
        })

        statusText = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11f
            setPadding(0, 6, 0, 10)
        }
        root.addView(statusText)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 360)
        }
        listText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
        }
        scroll.addView(listText)
        root.addView(scroll)

        // 1. Tele Sync (Videos + PDFs + AES Keys + Signer Blueprint + Locked Candidates)
        val syncBtn = Button(this).apply {
            text = "🚀 Tele Sync All (Vault + Keys + Signer)"
            setBackgroundColor(Color.parseColor("#16A34A"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                val snap = CapturedStore.items.toList()
                if (snap.isEmpty() && CapturedStore.lockedCandidates.isEmpty()) {
                    Toast.makeText(this@FloatingBubbleService, "Abhi koi video/API capture nahi hua!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                statusText?.text = "Telegram Control Channel par sync ho raha hai..."
                scope.launch {
                    val job = TelegramPusher.buildJobJson(this@FloatingBubbleService, snap)
                    val (ok, msg) = TelegramPusher.pushJobToControlChannel(this@FloatingBubbleService, job)
                    withContext(Dispatchers.Main) {
                        statusText?.text = msg
                        Toast.makeText(this@FloatingBubbleService, msg, Toast.LENGTH_LONG).show()
                        if (ok) CapturedStore.clear()
                    }
                }
            }
        }
        root.addView(syncBtn)

        // 2. Row: Ghost Crawler + Server-Side Assault
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val crawlBtn = Button(this).apply {
            text = "🕸️ Deep Crawl"
            textSize = 11f
            setBackgroundColor(Color.parseColor("#0284C7"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                statusText?.text = "Phone Ghost Crawler chal raha hai..."
                scope.launch {
                    val res = ShadowProbeEngine.runPhoneGhostCrawler()
                    withContext(Dispatchers.Main) {
                        statusText?.text = res
                        Toast.makeText(this@FloatingBubbleService, res, Toast.LENGTH_LONG).show()
                        refreshUI()
                    }
                }
            }
        }

        val assaultBtn = Button(this).apply {
            text = "🔥 Server Assault (${CapturedStore.lockedCandidates.size})"
            textSize = 11f
            setBackgroundColor(Color.parseColor("#7C3AED"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                statusText?.text = "5-Vector Server Assault chal raha hai..."
                scope.launch {
                    val res = ShadowProbeEngine.runServerSideAssault()
                    withContext(Dispatchers.Main) {
                        statusText?.text = res
                        Toast.makeText(this@FloatingBubbleService, res, Toast.LENGTH_LONG).show()
                        refreshUI()
                    }
                }
            }
        }
        row1.addView(crawlBtn)
        row1.addView(assaultBtn)
        root.addView(row1)

        // 3. Row: Bypass Toggle + Sync Token + Stop Rec / Hide
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val bypassBtn = Button(this).apply {
            text = if (CapturedStore.clientLockBypassEnabled) "🔓 Bypass:ON" else "🔒 Bypass:OFF"
            textSize = 10f
            setOnClickListener {
                CapturedStore.clientLockBypassEnabled = !CapturedStore.clientLockBypassEnabled
                text = if (CapturedStore.clientLockBypassEnabled) "🔓 Bypass:ON" else "🔒 Bypass:OFF"
            }
        }

        val tokenBtn = Button(this).apply {
            text = "🔑 Token"
            textSize = 10f
            setOnClickListener {
                scope.launch {
                    val ok = TelegramPusher.pushTokenUpdate(this@FloatingBubbleService)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@FloatingBubbleService, if (ok) "Token Synced!" else "Token empty/error", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        val recStopBtn = Button(this).apply {
            text = if (CapturedStore.recorderActive) "⏹ Stop Rec" else "Hide"
            textSize = 10f
            setOnClickListener {
                if (CapturedStore.recorderActive) {
                    startService(Intent(this@FloatingBubbleService, GhostRecorderService::class.java).apply {
                        action = GhostRecorderService.ACTION_STOP
                    })
                    text = "Hide"
                } else {
                    togglePanel()
                }
            }
        }
        row2.addView(bypassBtn)
        row2.addView(tokenBtn)
        row2.addView(recStopBtn)
        root.addView(row2)

        val stopBtn = Button(this).apply {
            text = "🛑 Stop Bubble + VPN"
            setBackgroundColor(Color.parseColor("#DC2626"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                startService(Intent(this@FloatingBubbleService, SniperVpnService::class.java).apply {
                    action = SniperVpnService.ACTION_STOP
                })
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
        ).apply { gravity = Gravity.CENTER }

        panelView = root
        wm.addView(root, panelParams)
        refreshUI()
    }

    private fun refreshUI() {
        val vids = CapturedStore.items.count { it.kind == "video" }
        val pdfs = CapturedStore.items.count { it.kind == "pdf" }
        val keys = CapturedStore.aesKeys.size
        val locked = CapturedStore.lockedCandidates.size
        val hasSigner = if (CapturedStore.signerBlueprint != null) "YES" else "NO"
        val recTag = if (CapturedStore.recorderActive) " | 🔴REC" else ""

        bubbleView.text = if (CapturedStore.recorderActive) "🔴\n${CapturedStore.items.size}" else "🎯\n${CapturedStore.items.size}"
        statusText?.text = "VPN:${if (CapturedStore.vpnActive) "ON" else "OFF"} | Vid:$vids PDF:$pdfs | Keys:$keys | Signer:$hasSigner | Locked:$locked$recTag"

        val grouped = CapturedStore.items.takeLast(14).groupBy { it.folder }
        val preview = grouped.entries.joinToString("\n\n") { (folder, list) ->
            "📁 $folder (${list.size})\n" + list.joinToString("\n") { "  • [${it.kind.uppercase()}] ${it.title}" }
        }
        listText?.text = preview.ifBlank { "Coaching app mein batch/lecture open karein — videos, AES keys & Signer auto-capture honge." }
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
