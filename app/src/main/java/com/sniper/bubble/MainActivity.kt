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

class MainActivity : Activity() {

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
            text = "🎯 Sniper Bubble v2.0 (Native App MITM)"
            setTextColor(Color.WHITE)
            textSize = 20f
        }
        root.addView(title)

        val sub = TextView(this).apply {
            text = "Android-Only Coaching Apps ke liye Real HTTPS Decryptor + Floating Bubble + Telegram Queue"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, 6, 0, 20)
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
            text = "💾 Step 1: Save Telegram Settings"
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

        val caBtn = Button(this).apply {
            text = "🔐 Step 2 (1-Time): Export SniperCA.crt Certificate"
            setBackgroundColor(Color.parseColor("#7C3AED"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                try {
                    val path = MitmCertManager.getInstance(this@MainActivity).exportCaCertToDownloads()
                    Toast.makeText(
                        this@MainActivity,
                        "Saved: $path\nAb Phone Settings -> Security -> Install CA Certificate karein!",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Export Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        root.addView(caBtn)

        val bubbleBtn = Button(this).apply {
            text = "🎯 Step 3: Start Floating Sniper Bubble + HTTPS Proxy (:8899)"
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
                    Toast.makeText(this@MainActivity, "HTTPS Proxy (:8899) + Bubble ON ho gaya!", Toast.LENGTH_SHORT).show()
                }
            }
        }
        root.addView(bubbleBtn)

        val guide = TextView(this).apply {
            text = """
                
                ANDROID-ONLY APPS KE LIYE QUICK SETUP:
                1) Step 2 se SniperCA.crt export karke Phone Settings > Security > Install CA Certificate mein install karein (sirf 1 baar).
                2) Target coaching app ko Colab ke apk-mitm script se patch karke install karein (taaki wo SniperCA.crt trust kare).
                3) Proxy Route ON karein:
                   • Wi-Fi par: Wi-Fi Settings > Proxy Manual > Host: 127.0.0.1, Port: 8899
                   • Jio 5G / Mobile Data par: Play Store se free 'Super Proxy' app mein HTTP Proxy 127.0.0.1:8899 add karke ON karein.
                4) Step 3 se Bubble ON karein, coaching app khol kar batch/lecture open karein — Bubble mein count badhega -> tap karke 'Push All to Telegram Queue' daba dein!
            """.trimIndent()
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
        }
        root.addView(guide)

        scroll.addView(root)
        setContentView(scroll)
    }
}
