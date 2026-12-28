package com.sniper.bubble

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import hev.htproxy.TProxyService
import java.io.File

class SniperVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.sniper.bubble.VPN_START"
        const val ACTION_STOP = "com.sniper.bubble.VPN_STOP"
        const val EXTRA_TARGET_PKG = "target_pkg"
    }

    private var tunInterface: ParcelFileDescriptor? = null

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
                .setSession("Sniper Ultra v5 TUN")
                .setMtu(8500)
                .addAddress("10.233.233.1", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("8.8.8.8")
                .addDnsServer("1.1.1.1")
                .setMetered(false)

            // SIRF target coaching app ko TUN mein daalenge — Sniper app ke khud ke sockets 100% direct chalenge (zero loop!)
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
            val fd = tunInterface?.fd ?: return

            val confFile = File(cacheDir, "tproxy.conf")
            confFile.writeText(
                """
                tunnel:
                  mtu: 8500
                socks5:
                  port: 8899
                  address: 127.0.0.1
                  udp: 'udp'
                """.trimIndent() + "\n"
            )

            TProxyService.TProxyStartService(confFile.absolutePath, fd)
            CapturedStore.vpnActive = true
            CapturedStore.onUpdate?.invoke()
        } catch (_: Exception) {
            CapturedStore.vpnActive = false
            CapturedStore.onUpdate?.invoke()
        }
    }

    private fun disallowCoreApps(builder: Builder) {
        listOf(
            packageName,
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "com.whatsapp",
            "com.android.vending"
        ).forEach { p ->
            try { builder.addDisallowedApplication(p) } catch (_: Exception) {}
        }
    }

    private fun stopVpn() {
        CapturedStore.vpnActive = false
        try { TProxyService.TProxyStopService() } catch (_: Exception) {}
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
