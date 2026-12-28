package com.sniper.bubble

import android.content.Intent
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.FileInputStream

class SniperVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.sniper.bubble.VPN_START"
        const val ACTION_STOP = "com.sniper.bubble.VPN_STOP"
        const val EXTRA_TARGET_PKG = "target_pkg"
    }

    private var tunInterface: ParcelFileDescriptor? = null
    @Volatile private var running = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }

        val targetPkg = intent?.getStringExtra(EXTRA_TARGET_PKG) ?: CapturedStore.selectedPkg
        startVpn(targetPkg)
        return START_STICKY
    }

    private fun startVpn(targetPkg: String) {
        stopVpn()
        try {
            val builder = Builder()
                .setSession("Sniper Ultra Per-App Proxy")
                .setMtu(1500)
                .addAddress("10.233.233.1", 32)
                .addRoute("0.0.0.0", 0)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", 8899))
                builder.setMetered(false)
            }

            if (targetPkg.isNotBlank() && targetPkg != packageName) {
                try {
                    builder.addAllowedApplication(targetPkg)
                } catch (_: Exception) {
                    disallowCoreApps(builder)
                }
            } else {
                disallowCoreApps(builder)
            }

            tunInterface = builder.establish()
            if (tunInterface != null) {
                running = true
                CapturedStore.vpnActive = true
                CapturedStore.onUpdate?.invoke()

                // Non-HTTP stray packets drain loop so kernel buffer never blocks
                val fd = tunInterface!!
                Thread {
                    val buf = ByteArray(32767)
                    try {
                        FileInputStream(fd.fileDescriptor).use { fis ->
                            while (running) {
                                val n = fis.read(buf)
                                if (n < 0) break
                            }
                        }
                    } catch (_: Exception) {
                    }
                }.apply { isDaemon = true }.start()
            }
        } catch (_: Exception) {
            CapturedStore.vpnActive = false
            CapturedStore.onUpdate?.invoke()
        }
    }

    private fun disallowCoreApps(builder: Builder) {
        val skip = listOf(
            packageName,
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "com.whatsapp",
            "com.android.vending"
        )
        for (p in skip) {
            try { builder.addDisallowedApplication(p) } catch (_: Exception) {}
        }
    }

    private fun stopVpn() {
        running = false
        CapturedStore.vpnActive = false
        try { tunInterface?.close() } catch (_: Exception) {}
        tunInterface = null
        CapturedStore.onUpdate?.invoke()
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }
}
