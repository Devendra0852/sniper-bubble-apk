package com.sniper.bubble

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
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
import java.io.File
import java.io.FileInputStream

class MainActivity : Activity() {

    private val REQ_VPN = 701
    private lateinit var selectedAppLabel: TextView
    private lateinit var liveStatusBanner: TextView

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
            setPadding(40, 52, 40, 60)
        }

        fun label(txt: String) = TextView(this).apply {
            text = txt
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 13f
            setPadding(0, 20, 0, 6)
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
            text = "🎯 Sniper Ultra v3.0 (All-in-One)"
            setTextColor(Color.WHITE)
            textSize = 21f
        })

        liveStatusBanner = TextView(this).apply {
            text = "Built-in Per-App VPN + Shadow Probe + Lock Bypass + Tele Sync"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            setPadding(0, 6, 0, 18)
        }
        root.addView(liveStatusBanner)

        // === SECTION 1: TARGET APP PICKER & 1-TAP LAUNCH ===
        selectedAppLabel = TextView(this).apply {
            text = if (savedAppName.isNotBlank()) {
                "Selected Coaching App: $savedAppName ($savedPkg)"
            } else {
                "Selected Coaching App: Koi app select nahi hai"
            }
            setTextColor(Color.parseColor("#FDE047"))
            textSize = 13f
            setPadding(0, 8, 0, 12)
        }
        root.addView(selectedAppLabel)

        val pickAppBtn = Button(this).apply {
            text = "📱 1. Select Coaching App (Installed Apps)"
            setBackgroundColor(Color.parseColor("#334155"))
            setTextColor(Color.WHITE)
            setOnClickListener { openAppPickerDialog() }
        }
        root.addView(pickAppBtn)

        val launchBtn = Button(this).apply {
            text = "🚀 2. LAUNCH APP & START SNIPER (1-Tap)"
            setBackgroundColor(Color.parseColor("#16A34A"))
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(20, 28, 20, 28)
            setOnClickListener { startEverythingOneTap() }
        }
        root.addView(launchBtn)

        val stopAllBtn = Button(this).apply {
            text = "🛑 Stop Sniper & VPN"
            setBackgroundColor(Color.parseColor("#DC2626"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                startService(Intent(this@MainActivity, SniperVpnService::class.java).apply {
                    action = SniperVpnService.ACTION_STOP
                })
                stopService(Intent(this@MainActivity, FloatingBubbleService::class.java))
                Toast.makeText(this@MainActivity, "Sniper Proxy & VPN band ho gaya.", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(stopAllBtn)

        // === SECTION 2: 1-TIME TELEGRAM & CA SETUP ===
        root.addView(label("Telegram Bot Token (@BotFather)"))
        val botInput = field("123456:ABC-DEF...", savedBot)
        root.addView(botInput)

        root.addView(label("Control Channel ID (Private Queue -100...)"))
        val ctrlInput = field("-1001234567890", savedCtrl)
        root.addView(ctrlInput)

        root.addView(label("Target Video Channel ID (-100...)"))
        val targetInput = field("-1009876543210", savedTarget)
        root.addView(targetInput)

        val saveBtn = Button(this).apply {
            text = "💾 Save Telegram Sync Settings"
            setBackgroundColor(Color.parseColor("#2563EB"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                TelegramPusher.saveConfig(
                    this@MainActivity,
                    botInput.text.toString(),
                    ctrlInput.text.toString(),
                    targetInput.text.toString()
                )
                Toast.makeText(this@MainActivity, "Tele Sync settings save ho gayi!", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(saveBtn)

        val caBtn = Button(this).apply {
            text = "🔐 Export SniperCA.crt (Sirf 1 Baar Install)"
            setBackgroundColor(Color.parseColor("#7C3AED"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                try {
                    val path = MitmCertManager.getInstance(this@MainActivity).exportCaCertToDownloads()
                    Toast.makeText(this@MainActivity, "Saved: $path -> Settings > Install CA Cert", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        root.addView(caBtn)

        val exportApkBtn = Button(this).apply {
            text = "📦 Export Selected App APK (Agar SSL Pinning Ho)"
            setBackgroundColor(Color.parseColor("#475569"))
            setTextColor(Color.WHITE)
            setOnClickListener { exportSelectedAppApk() }
        }
        root.addView(exportApkBtn)

        root.addView(TextView(this).apply {
            text = "\nBas upar se apna Coaching App select karo aur 'LAUNCH APP & START SNIPER' dabao. Na Super Proxy chahiye na Wi-Fi proxy setting! Videos dikhte hi Bubble tap karke 'Tele Sync All' daba do."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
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
            selectedAppLabel.text = "Selected Coaching App: $name ($pkg)"
            Toast.makeText(this, "Selected: $name", Toast.LENGTH_SHORT).show()
            dlg.dismiss()
        }
        dlg.show()
    }

    private fun startEverythingOneTap() {
        if (CapturedStore.selectedPkg.isBlank()) {
            Toast.makeText(this, "Pehle Step 1 se Coaching App select karein!", Toast.LENGTH_SHORT).show()
            openAppPickerDialog()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Overlay permission Allow karein, phir wapas tap karein!", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val vpnPrep = VpnService.prepare(this)
        if (vpnPrep != null) {
            startActivityForResult(vpnPrep, REQ_VPN)
        } else {
            activatePipelineAndLaunchTarget()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN && resultCode == RESULT_OK) {
            activatePipelineAndLaunchTarget()
        } else if (requestCode == REQ_VPN) {
            Toast.makeText(this, "Built-in VPN permission zaroori hai!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun activatePipelineAndLaunchTarget() {
        // 1. Floating Bubble + Local HTTPS MITM Proxy (:8899)
        startForegroundService(Intent(this, FloatingBubbleService::class.java))

        // 2. Built-in Per-App Proxy VPN targeting ONLY selected coaching app
        startService(Intent(this, SniperVpnService::class.java).apply {
            action = SniperVpnService.ACTION_START
            putExtra(SniperVpnService.EXTRA_TARGET_PKG, CapturedStore.selectedPkg)
        })

        // 3. Auto-launch the selected coaching app!
        val launchIntent = packageManager.getLaunchIntentForPackage(CapturedStore.selectedPkg)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
        } else {
            Toast.makeText(this, "Sniper ON! Ab apna coaching app kholein.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun exportSelectedAppApk() {
        val pkg = CapturedStore.selectedPkg
        if (pkg.isBlank()) {
            Toast.makeText(this, "Pehle Coaching App select karein!", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            val src = File(ai.sourceDir)
            val hasSplits = !ai.splitSourceDirs.isNullOrEmpty()
            val outName = "${pkg}_base.apk"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, outName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Downloads mein save nahi hua")
                contentResolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(src).use { it.copyTo(out) }
                }
            } else {
                @Suppress("DEPRECATION")
                val dest = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), outName)
                src.copyTo(dest, overwrite = true)
            }
            val splitMsg = if (hasSplits) " (Split APK app hai — full merge ke liye AntiSplit-M use karein)" else ""
            Toast.makeText(this, "Exported: Downloads/$outName$splitMsg", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Export error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
