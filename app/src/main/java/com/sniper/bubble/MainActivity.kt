package com.sniper.bubble

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : Activity() {

    private val REQ_VPN = 701
    private val REQ_REC = 702
    private val scope = CoroutineScope(Dispatchers.IO)

    private lateinit var selectedAppLabel: TextView
    private lateinit var patchStatusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 201)
            }
        }

        val (savedBot, savedCtrl, savedTarget) = TelegramPusher.getConfig(this)
        val (savedPkg, savedAppName) = TelegramPusher.loadSelectedApp(this)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1120"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 60)
        }

        fun label(txt: String) = TextView(this).apply {
            text = txt
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 13f
            setPadding(0, 18, 0, 6)
        }

        fun field(hintTxt: String, value: String) = EditText(this).apply {
            hint = hintTxt
            setText(value)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(22, 18, 22, 18)
        }

        root.addView(TextView(this).apply {
            text = "⚡ Sniper Ultra v5.0 (Zero-Block TUN)"
            setTextColor(Color.WHITE)
            textSize = 21f
        })

        root.addView(TextView(this).apply {
            text = "Real hev-socks5-tunnel Engine + Auto-Bypass + Zero-VPN Stealth + 4-in-1 Cloud Patcher"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 11f
            setPadding(0, 6, 0, 14)
        })

        selectedAppLabel = TextView(this).apply {
            text = if (savedAppName.isNotBlank()) "Target App: $savedAppName ($savedPkg)" else "Target App: Koi app select nahi hai"
            setTextColor(Color.parseColor("#FDE047"))
            textSize = 13f
            setPadding(0, 6, 0, 10)
        }
        root.addView(selectedAppLabel)

        root.addView(Button(this).apply {
            text = "📱 1. Select Coaching App"
            setBackgroundColor(Color.parseColor("#334155"))
            setTextColor(Color.WHITE)
            setOnClickListener { openAppPickerDialog() }
        })

        // MODE A: REAL TUN VPN (Mobile Data / Jio 5G - Zero Blackhole)
        root.addView(Button(this).apply {
            text = "🚀 2A. LAUNCH with Real TUN Engine (Jio 5G / All Traffic)"
            setBackgroundColor(Color.parseColor("#16A34A"))
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(18, 24, 18, 24)
            setOnClickListener { startWithVpnMode() }
        })

        // MODE B: ZERO-VPN STEALTH MODE (No tun0 / No TRANSPORT_VPN)
        root.addView(Button(this).apply {
            text = "👻 2B. LAUNCH Zero-VPN Stealth Mode (Anti-VPN / Wi-Fi Proxy)"
            setBackgroundColor(Color.parseColor("#0284C7"))
            setTextColor(Color.WHITE)
            textSize = 13f
            setOnClickListener { startZeroVpnStealthMode() }
        })

        patchStatusText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#86EFAC"))
            textSize = 11f
            setPadding(0, 6, 0, 6)
        }

        // 4-IN-1 CLOUD PATCHER: SSL Pinning + VPN Protection + Proxy Protection + Blackscreen
        root.addView(Button(this).apply {
            text = "⚡ Cloud Auto-Patch App (Kill SSL + VPN Block + Proxy Block + Blackscreen)"
            setBackgroundColor(Color.parseColor("#EA580C"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                val pkg = CapturedStore.selectedPkg
                if (pkg.isBlank()) {
                    Toast.makeText(this@MainActivity, "Pehle Step 1 se Coaching App select karein!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                patchStatusText.text = "APK package kar rahe hain..."
                scope.launch {
                    val (_, msg) = TelegramPusher.pushApkForCloudUnpin(this@MainActivity, pkg) { prog ->
                        runOnUiThread { patchStatusText.text = prog }
                    }
                    withContext(Dispatchers.Main) {
                        patchStatusText.text = msg
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        })
        root.addView(patchStatusText)

        root.addView(Button(this).apply {
            text = "🎥 Start Ghost HD Recorder (Last-Resort Backup)"
            setBackgroundColor(Color.parseColor("#9333EA"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(mpm.createScreenCaptureIntent(), REQ_REC)
            }
        })

        root.addView(Button(this).apply {
            text = "🛑 Stop Sniper + VPN + Recorder"
            setBackgroundColor(Color.parseColor("#DC2626"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                startService(Intent(this@MainActivity, SniperVpnService::class.java).apply { action = SniperVpnService.ACTION_STOP })
                startService(Intent(this@MainActivity, GhostRecorderService::class.java).apply { action = GhostRecorderService.ACTION_STOP })
                stopService(Intent(this@MainActivity, FloatingBubbleService::class.java))
                Toast.makeText(this@MainActivity, "Sab services band ho gayi.", Toast.LENGTH_SHORT).show()
            }
        })

        root.addView(label("Telegram Bot Token (@BotFather)"))
        val botInput = field("123456:ABC-DEF...", savedBot)
        root.addView(botInput)

        root.addView(label("Control Channel ID (Private Queue -100...)"))
        val ctrlInput = field("-1001234567890", savedCtrl)
        root.addView(ctrlInput)

        root.addView(label("Target Video Channel ID (-100...)"))
        val targetInput = field("-1009876543210", savedTarget)
        root.addView(targetInput)

        root.addView(Button(this).apply {
            text = "💾 Save 1-Time Telegram Settings"
            setBackgroundColor(Color.parseColor("#2563EB"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                TelegramPusher.saveConfig(this@MainActivity, botInput.text.toString(), ctrlInput.text.toString(), targetInput.text.toString())
                Toast.makeText(this@MainActivity, "Settings save ho gayi!", Toast.LENGTH_SHORT).show()
            }
        })

        root.addView(Button(this).apply {
            text = "🔐 Export SniperCA.crt (Sirf 1 Baar Install)"
            setBackgroundColor(Color.parseColor("#475569"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                try {
                    val path = MitmCertManager.getInstance(this@MainActivity).exportCaCertToDownloads()
                    Toast.makeText(this@MainActivity, "Saved: $path -> Settings > Install CA Cert", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        })

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun openAppPickerDialog() {
        val pm = packageManager
        val launchable = pm.getInstalledApplications(0)
            .filter { it.packageName != packageName && pm.getLaunchIntentForPackage(it.packageName) != null }
            .map { pm.getApplicationLabel(it).toString() to it.packageName }
            .sortedBy { it.first.lowercase() }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 12)
        }
        val search = EditText(this).apply { hint = "Coaching app search karein..." }
        val listView = ListView(this)
        box.addView(search)
        box.addView(listView)

        var filtered = launchable
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, filtered.map { "${it.first}\n${it.second}" })
        listView.adapter = adapter

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString()?.trim()?.lowercase() ?: ""
                filtered = if (q.isEmpty()) launchable else launchable.filter {
                    it.first.lowercase().contains(q) || it.second.lowercase().contains(q)
                }
                adapter.clear()
                adapter.addAll(filtered.map { "${it.first}\n${it.second}" })
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        val dlg = AlertDialog.Builder(this)
            .setTitle("Target Coaching App Chunein")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .create()

        listView.setOnItemClickListener { _, _, pos, _ ->
            val (name, pkg) = filtered[pos]
            TelegramPusher.saveSelectedApp(this, pkg, name)
            selectedAppLabel.text = "Target App: $name ($pkg)"
            Toast.makeText(this, "Selected: $name", Toast.LENGTH_SHORT).show()
            dlg.dismiss()
        }
        dlg.show()
    }

    private fun startWithVpnMode() {
        if (CapturedStore.selectedPkg.isBlank()) {
            Toast.makeText(this, "Pehle Step 1 se Coaching App select karein!", Toast.LENGTH_SHORT).show()
            openAppPickerDialog()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Overlay permission Allow karein, phir dubara tap karein!", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val vpnPrep = VpnService.prepare(this)
        if (vpnPrep != null) {
            startActivityForResult(vpnPrep, REQ_VPN)
        } else {
            activateVpnAndLaunch()
        }
    }

    private fun startZeroVpnStealthMode() {
        if (CapturedStore.selectedPkg.isBlank()) {
            Toast.makeText(this, "Pehle Step 1 se Coaching App select karein!", Toast.LENGTH_SHORT).show()
            openAppPickerDialog()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Overlay permission Allow karein!", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        // Stop VPN completely -> Zero tun0, Zero TRANSPORT_VPN!
        startService(Intent(this, SniperVpnService::class.java).apply { action = SniperVpnService.ACTION_STOP })
        startForegroundService(Intent(this, FloatingBubbleService::class.java))
        Toast.makeText(this, "Zero-VPN Mode ON! Wi-Fi Proxy 127.0.0.1:8899 laga kar use karein.", Toast.LENGTH_LONG).show()
        launchSelectedApp()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN && resultCode == RESULT_OK) {
            activateVpnAndLaunch()
        } else if (requestCode == REQ_REC && resultCode == RESULT_OK && data != null) {
            startForegroundService(Intent(this, GhostRecorderService::class.java).apply {
                action = GhostRecorderService.ACTION_START
                putExtra(GhostRecorderService.EXTRA_RESULT_CODE, resultCode)
                putExtra(GhostRecorderService.EXTRA_RESULT_DATA, data)
            })
        }
    }

    private fun activateVpnAndLaunch() {
        startForegroundService(Intent(this, FloatingBubbleService::class.java))
        startService(Intent(this, SniperVpnService::class.java).apply {
            action = SniperVpnService.ACTION_START
            putExtra(SniperVpnService.EXTRA_TARGET_PKG, CapturedStore.selectedPkg)
        })
        launchSelectedApp()
    }

    private fun launchSelectedApp() {
        val launchIntent = packageManager.getLaunchIntentForPackage(CapturedStore.selectedPkg)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
        }
    }
}
