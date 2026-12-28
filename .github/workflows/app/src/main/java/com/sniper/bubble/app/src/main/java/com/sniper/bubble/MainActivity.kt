package com.sniper.bubble

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : Activity() {

    private val scope = CoroutineScope(Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 201)
            }
        }

        val (savedBot, savedCtrl, savedTarget) = TelegramPusher.getConfig(this)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1120"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(42, 60, 42, 60)
        }

        fun label(txt: String) = TextView(this).apply {
            text = txt
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 13f
            setPadding(0, 22, 0, 6)
        }

        fun field(hintTxt: String, value: String) = EditText(this).apply {
            hint = hintTxt
            setText(value)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(24, 20, 24, 20)
        }

        val title = TextView(this).apply {
            text = "🎯 Ghost Sniper Bubble v1.0"
            setTextColor(Color.WHITE)
            textSize = 22f
        }
        root.addView(title)

        val sub = TextView(this).apply {
            text = "Zero-Cloudflare Telegram Queue Bridge + Local Proxy (:8899) + Web Sniper"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, 6, 0, 24)
        }
        root.addView(sub)

        root.addView(label("1. Telegram Bot Token (@BotFather)"))
        val botInput = field("123456:ABC-DEF...", savedBot)
        root.addView(botInput)

        root.addView(label("2. Control Channel ID (Private Queue Channel -100...)"))
        val ctrlInput = field("-1001234567890", savedCtrl)
        root.addView(ctrlInput)

        root.addView(label("3. Target Video Channel ID (Jahan videos upload honge -100...)"))
        val targetInput = field("-1009876543210", savedTarget)
        root.addView(targetInput)

        val saveBtn = Button(this).apply {
            text = "💾 Save 1-Time Settings"
            setBackgroundColor(Color.parseColor("#2563EB"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                TelegramPusher.saveConfig(
                    this@MainActivity,
                    botInput.text.toString(),
                    ctrlInput.text.toString(),
                    targetInput.text.toString()
                )
                Toast.makeText(this@MainActivity, "Settings save ho gayi!", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(saveBtn)

        val bubbleBtn = Button(this).apply {
            text = "🎯 Start Floating Sniper Bubble + Proxy (:8899)"
            setBackgroundColor(Color.parseColor("#16A34A"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                TelegramPusher.saveConfig(
                    this@MainActivity,
                    botInput.text.toString(),
                    ctrlInput.text.toString(),
                    targetInput.text.toString()
                )
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Overlay permission Allow karein, phir wapas aayein!", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } else {
                    startForegroundService(Intent(this@MainActivity, FloatingBubbleService::class.java))
                    Toast.makeText(this@MainActivity, "Sniper Bubble screen par ON ho gaya!", Toast.LENGTH_SHORT).show()
                }
            }
        }
        root.addView(bubbleBtn)

        val webBtn = Button(this).apply {
            text = "🌐 Open Built-in Zero-Pinning Web Sniper"
            setBackgroundColor(Color.parseColor("#7C3AED"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                TelegramPusher.saveConfig(
                    this@MainActivity,
                    botInput.text.toString(),
                    ctrlInput.text.toString(),
                    targetInput.text.toString()
                )
                startActivity(Intent(this@MainActivity, WebSniperActivity::class.java))
            }
        }
        root.addView(webBtn)

        root.addView(label("Quick Manual Push (Title | URL per line — seedha Telegram Queue mein bhejein)"))
        val bulkBox = EditText(this).apply {
            hint = "Lecture 01 | https://.../master.m3u8"
            minLines = 4
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(20, 16, 20, 16)
        }
        root.addView(bulkBox)

        val quickPushBtn = Button(this).apply {
            text = "⚡ Send Manual Links to Cloud Queue"
            setBackgroundColor(Color.parseColor("#EA580C"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                val lines = bulkBox.text.toString().lines().map { it.trim() }.filter { it.contains("http") }
                if (lines.isEmpty()) {
                    Toast.makeText(this@MainActivity, "Kam se kam 1 valid URL daalein!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val list = lines.mapIndexed { i, ln ->
                    if ("|" in ln) {
                        val p = ln.split("|", limit = 2)
                        CapturedItem(p[0].trim(), p[1].trim(), if (p[1].contains(".pdf", true)) "pdf" else "video")
                    } else {
                        CapturedItem("Video #${i + 1}", ln, if (ln.contains(".pdf", true)) "pdf" else "video")
                    }
                }
                scope.launch {
                    val job = TelegramPusher.buildJobJson(this@MainActivity, list)
                    val (_, msg) = TelegramPusher.pushJobToControlChannel(this@MainActivity, job)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        root.addView(quickPushBtn)

        val note = TextView(this).apply {
            text = "\nTip: Native unpinned apps se full HTTPS capture ke liye Wi-Fi Proxy 127.0.0.1:8899 (HTTP) ya Reqable + hamara Bot push use karein; Web portals ke liye Built-in Web Sniper 100% HTTPS auto-capture karta hai."
            setTextColor(Color.parseColor("#64748B"))
            textSize = 11f
        }
        root.addView(note)

        scroll.addView(root)
        setContentView(scroll)
    }
}
