package com.sniper.bubble

import android.content.Context
import android.os.Build
import android.util.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

class LocalSnifferProxy(private val ctx: Context, private val port: Int = 8899) {
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val certManager = MitmCertManager.getInstance(ctx)

    private val videoExt = Regex("\\.(m3u8|mpd|mp4|mkv|webm)(\\?|$)", RegexOption.IGNORE_CASE)
    private val pdfExt = Regex("\\.pdf(\\?|$)", RegexOption.IGNORE_CASE)
    private val keyUrlHint = Regex("(\\.key(\\?|$)|/key/|/keys/|getkey|enc\\.key|hls.*key|drm.*key|kms)", RegexOption.IGNORE_CASE)
    private val apiHint = Regex("/(api|v1|v2|v3|cams)/.*(course|batch|content|video|lecture|class|chapter|subject|topic|signed)", RegexOption.IGNORE_CASE)
    private val urlInBody = Regex("https?://[^\\s\"'<>\\\\)\\]}]+", RegexOption.IGNORE_CASE)
    private val b64HttpRe = Regex("(?:aHR0cHM6|aHR0cDov)[A-Za-z0-9+/=_-]{10,400}")
    private val nearTitleRe = Regex("\"(?:title|name|lecture_title|video_title|lesson_title|contentName)\"\\s*:\\s*\"([^\"]{2,90})\"", RegexOption.IGNORE_CASE)
    private val folderHintRe = Regex("\"(?:folderName|chapterName|chapter_name|subjectName|batchName|courseName|topicName)\"\\s*:\\s*\"([^\"]{2,60})\"", RegexOption.IGNORE_CASE)
    private val thumbRe = Regex("\"(?:thumbnailUrl|thumbnail|thumb_url|poster)\"\\s*:\\s*\"(https?://[^\"]+)\"", RegexOption.IGNORE_CASE)
    private val idRe = Regex("\"(?:id|contentId|videoId|_id)\"\\s*:\\s*\"?([A-Za-z0-9_-]{3,40})\"?", RegexOption.IGNORE_CASE)

    private val lockTrueRe = Regex("\"(isLocked|locked|isPaywalled|requiresPayment|isRestricted|isBlocked)\"\\s*:\\s*true", RegexOption.IGNORE_CASE)
    private val unlockFalseRe = Regex("\"(isPaid|paid|isEnrolled|hasAccess|isUnlocked|canWatch|canPlay|isFree|isPurchased|isSubscribed)\"\\s*:\\s*false", RegexOption.IGNORE_CASE)

    // System/Payment/Analytics domains ko kabhi MITM nahi karenge — app kabhi hang ya block nahi hoga
    private val bypassHosts = listOf(
        "telegram.org", "t.me", "googleapis.com", "google.com", "gstatic.com", "googleusercontent.com",
        "firebase", "crashlytics", "app-measurement", "doubleclick", "googlesyndication",
        "whatsapp.net", "facebook.com", "fbcdn.net", "razorpay", "paytm", "phonepe", "npci", "bank",
        "truecaller", "onesignal", "clevertap", "moengage", "branch.io", "appsflyer", "sentry.io"
    )

    fun start() {
        if (running) return
        running = true
        CapturedStore.proxyActive = true
        CapturedStore.onUpdate?.invoke()
        pool.execute {
            try {
                serverSocket = ServerSocket(port, 128, InetAddress.getLoopbackAddress())
                while (running) {
                    val client = serverSocket?.accept() ?: break
                    pool.execute { handleClient(client) }
                }
            } catch (_: Exception) {}
        }
    }

    fun stop() {
        running = false
        CapturedStore.proxyActive = false
        try { serverSocket?.close() } catch (_: Exception) {}
        CapturedStore.onUpdate?.invoke()
    }

    private fun shouldBypass(host: String): Boolean {
        val h = host.lowercase().trim()
        if (h.isBlank() || h == "127.0.0.1" || h == "localhost") return true
        if (CapturedStore.isPinnedBypassed(h)) return true
        return bypassHosts.any { h.contains(it) }
    }

    private fun handleClient(client: Socket) {
        client.use { c ->
            c.soTimeout = 25000
            val inp = BufferedInputStream(c.getInputStream())
            val out = c.getOutputStream()

            inp.mark(4)
            val firstByte = inp.read()
            if (firstByte == -1) return
            inp.reset()

            if (firstByte == 0x05) {
                handleSocks5(c, inp, out)
            } else {
                handleHttpProxy(c, inp, out)
            }
        }
    }

    // =========================================================
    // 1. REAL SOCKS5 SERVER (TCP + UDP DNS) FOR HEV-SOCKS5-TUNNEL
    // =========================================================

    private fun handleSocks5(c: Socket, inp: BufferedInputStream, out: OutputStream) {
        val dis = DataInputStream(inp)
        val ver = dis.readUnsignedByte()
        if (ver != 5) return
        val nMethods = dis.readUnsignedByte()
        val methods = ByteArray(nMethods)
        dis.readFully(methods)

        // Reply: No Authentication Required
        out.write(byteArrayOf(0x05, 0x00))
        out.flush()

        val reqVer = dis.readUnsignedByte()
        val cmd = dis.readUnsignedByte()
        dis.readUnsignedByte() // RSV
        val atyp = dis.readUnsignedByte()
        if (reqVer != 5) return

        val dstHost = when (atyp) {
            1 -> {
                val b = ByteArray(4)
                dis.readFully(b)
                InetAddress.getByAddress(b).hostAddress ?: return
            }
            3 -> {
                val len = dis.readUnsignedByte()
                val b = ByteArray(len)
                dis.readFully(b)
                String(b, Charsets.UTF_8)
            }
            4 -> {
                val b = ByteArray(16)
                dis.readFully(b)
                InetAddress.getByAddress(b).hostAddress ?: return
            }
            else -> return
        }
        val dstPort = dis.readUnsignedShort()

        when (cmd) {
            1 -> handleSocks5TcpConnect(c, inp, out, dstHost, dstPort)
            3 -> handleSocks5UdpAssociate(c, inp, out)
            else -> {
                out.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                out.flush()
            }
        }
    }

    private fun handleSocks5UdpAssociate(ctrlSocket: Socket, ctrlIn: InputStream, ctrlOut: OutputStream) {
        val relay = DatagramSocket(0, InetAddress.getLoopbackAddress())
        relay.soTimeout = 30000
        val rPort = relay.localPort
        ctrlOut.write(
            byteArrayOf(
                0x05, 0x00, 0x00, 0x01,
                127, 0, 0, 1,
                ((rPort shr 8) and 0xFF).toByte(), (rPort and 0xFF).toByte()
            )
        )
        ctrlOut.flush()

        @Volatile var alive = true
        val watchThread = Thread {
            try {
                while (ctrlIn.read() != -1) {
                    // keep alive until TCP control socket closes
                }
            } catch (_: Exception) {
            } finally {
                alive = false
                try { relay.close() } catch (_: Exception) {}
            }
        }
        watchThread.isDaemon = true
        watchThread.start()

        val pktBuf = ByteArray(65535)
        try {
            while (alive && running && !ctrlSocket.isClosed) {
                val inPkt = DatagramPacket(pktBuf, pktBuf.size)
                relay.receive(inPkt)
                val len = inPkt.length
                if (len < 10) continue
                if (pktBuf[2].toInt() != 0) continue // drop fragmented SOCKS5 UDP

                val atyp = pktBuf[3].toInt() and 0xFF
                var offset = 4
                val destAddr: InetAddress
                when (atyp) {
                    1 -> {
                        if (len < 10) continue
                        destAddr = InetAddress.getByAddress(pktBuf.copyOfRange(offset, offset + 4))
                        offset += 4
                    }
                    3 -> {
                        val dLen = pktBuf[offset].toInt() and 0xFF
                        offset += 1
                        if (len < offset + dLen + 2) continue
                        val hostStr = String(pktBuf, offset, dLen, Charsets.UTF_8)
                        destAddr = InetAddress.getByName(hostStr)
                        offset += dLen
                    }
                    4 -> {
                        if (len < 22) continue
                        destAddr = InetAddress.getByAddress(pktBuf.copyOfRange(offset, offset + 16))
                        offset += 16
                    }
                    else -> continue
                }

                val destPort = ((pktBuf[offset].toInt() and 0xFF) shl 8) or (pktBuf[offset + 1].toInt() and 0xFF)
                offset += 2

                // Drop UDP 443 (QUIC/HTTP3) cleanly -> forces apps onto TCP HTTPS 443 for MITM capture!
                if (destPort == 443) continue

                val payload = pktBuf.copyOfRange(offset, len)
                val clientAddr = inPkt.address
                val clientPort = inPkt.port

                pool.execute {
                    try {
                        DatagramSocket().use { outSock ->
                            outSock.soTimeout = 5000
                            outSock.send(DatagramPacket(payload, payload.size, destAddr, destPort))
                            val respBuf = ByteArray(4096)
                            val respPkt = DatagramPacket(respBuf, respBuf.size)
                            outSock.receive(respPkt)

                            val srcIpBytes = respPkt.address.address
                            val respAtyp: Byte = if (srcIpBytes.size == 16) 4 else 1
                            val hdrLen = 4 + srcIpBytes.size + 2
                            val wrapped = ByteArray(hdrLen + respPkt.length)
                            wrapped[0] = 0
                            wrapped[1] = 0
                            wrapped[2] = 0
                            wrapped[3] = respAtyp
                            System.arraycopy(srcIpBytes, 0, wrapped, 4, srcIpBytes.size)
                            wrapped[4 + srcIpBytes.size] = ((respPkt.port shr 8) and 0xFF).toByte()
                            wrapped[5 + srcIpBytes.size] = (respPkt.port and 0xFF).toByte()
                            System.arraycopy(respBuf, 0, wrapped, hdrLen, respPkt.length)

                            if (!relay.isClosed) {
                                relay.send(DatagramPacket(wrapped, wrapped.size, clientAddr, clientPort))
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {
        } finally {
            alive = false
            try { relay.close() } catch (_: Exception) {}
        }
    }

    private fun handleSocks5TcpConnect(
        c: Socket,
        inp: BufferedInputStream,
        out: OutputStream,
        dstHost: String,
        dstPort: Int
    ) {
        // Immediately acknowledge CONNECT so app sends ClientHello / HTTP request
        out.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
        out.flush()

        val firstBuf = ByteArray(4096)
        val firstLen = try {
            c.soTimeout = 15000
            inp.read(firstBuf)
        } catch (_: Exception) {
            -1
        }
        if (firstLen <= 0) return
        val firstChunk = firstBuf.copyOf(firstLen)

        val isTls = firstLen >= 6 && firstChunk[0] == 0x16.toByte() && firstChunk[1] == 0x03.toByte()
        if (isTls) {
            val sniHost = extractTlsSni(firstChunk)
            val targetHost = sniHost ?: dstHost

            if (sniHost == null || shouldBypass(targetHost)) {
                rawPassthroughWithPrefix(dstHost, dstPort, firstChunk, inp, out)
                return
            }

            // Transparent TLS MITM using 100%-compatible local loopback kernel socket bridge
            runTransparentTlsMitm(targetHost, dstHost, dstPort, firstChunk, inp, out)
            return
        }

        val headStr = String(firstChunk, 0, minOf(firstLen, 16), Charsets.ISO_8859_1)
        val isPlainHttp = listOf("GET ", "POST ", "HEAD ", "PUT ", "DELETE ", "OPTIONS ", "PATCH ").any { headStr.startsWith(it) }
        if (isPlainHttp) {
            try {
                Socket().use { remote ->
                    remote.connect(InetSocketAddress(dstHost, dstPort), 12000)
                    remote.soTimeout = 25000
                    val combinedIn = BufferedInputStream(SequenceInputStream(ByteArrayInputStream(firstChunk), inp))
                    runHttpMitmLoop(
                        combinedIn, out,
                        BufferedInputStream(remote.getInputStream()), remote.getOutputStream(),
                        "http", dstHost
                    )
                }
            } catch (_: Exception) {}
        } else {
            // Raw TCP (MQTT, RTMP, custom sockets) -> direct passthrough, zero block!
            rawPassthroughWithPrefix(dstHost, dstPort, firstChunk, inp, out)
        }
    }

    private fun runTransparentTlsMitm(
        sniHost: String,
        connectHost: String,
        dstPort: Int,
        firstChunk: ByteArray,
        clientIn: InputStream,
        clientOut: OutputStream
    ) {
        val bridgeSrv = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        bridgeSrv.soTimeout = 5000
        val bridgePort = bridgeSrv.localPort

        val feeder = Thread {
            try {
                Socket(InetAddress.getLoopbackAddress(), bridgePort).use { bs ->
                    bs.soTimeout = 25000
                    val bOut = bs.getOutputStream()
                    val bIn = bs.getInputStream()
                    bOut.write(firstChunk)
                    bOut.flush()
                    pipeBidirectional(clientIn, clientOut, bIn, bOut)
                }
            } catch (_: Exception) {}
        }
        feeder.isDaemon = true
        feeder.start()

        val accepted = try {
            bridgeSrv.accept()
        } catch (_: Exception) {
            null
        } finally {
            try { bridgeSrv.close() } catch (_: Exception) {}
        }
        if (accepted == null) return

        accepted.use { realSock ->
            realSock.soTimeout = 25000
            val clientSsl = try {
                val sslCtx = certManager.getSslContextForHost(sniHost)
                (sslCtx.socketFactory.createSocket(realSock, sniHost, dstPort, true) as SSLSocket).apply {
                    useClientMode = false
                    soTimeout = 25000
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val p = sslParameters
                        p.applicationProtocols = arrayOf("http/1.1")
                        sslParameters = p
                    }
                    startHandshake()
                }
            } catch (_: Exception) {
                // SSL PINNING DETECTED -> Auto-learn bypass so app NEVER loses internet on retry!
                CapturedStore.markPinnedHost(sniHost)
                return
            }

            try {
                val upFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val remoteSsl = (upFactory.createSocket(connectHost, dstPort) as SSLSocket).apply {
                    soTimeout = 25000
                    val p = sslParameters
                    p.serverNames = listOf(SNIHostName(sniHost))
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        p.applicationProtocols = arrayOf("http/1.1")
                    }
                    sslParameters = p
                    startHandshake()
                }

                clientSsl.use { cs ->
                    remoteSsl.use { rs ->
                        runHttpMitmLoop(
                            BufferedInputStream(cs.inputStream), cs.outputStream,
                            BufferedInputStream(rs.inputStream), rs.outputStream,
                            "https", sniHost
                        )
                    }
                }
            } catch (_: Exception) {
                try { clientSsl.close() } catch (_: Exception) {}
            }
        }
    }

    private fun rawPassthroughWithPrefix(
        host: String,
        port: Int,
        prefix: ByteArray,
        clientIn: InputStream,
        clientOut: OutputStream
    ) {
        try {
            Socket().use { remote ->
                remote.connect(InetSocketAddress(host, port), 12000)
                remote.soTimeout = 25000
                val rOut = remote.getOutputStream()
                rOut.write(prefix)
                rOut.flush()
                pipeBidirectional(clientIn, clientOut, remote.getInputStream(), rOut)
            }
        } catch (_: Exception) {}
    }

    private fun extractTlsSni(data: ByteArray): String? {
        try {
            if (data.size < 45) return null
            if (data[0] != 0x16.toByte()) return null // Handshake record
            var pos = 5
            if (data[pos] != 0x01.toByte()) return null // ClientHello
            pos += 4 // handshake header
            pos += 2 + 32 // version + random
            if (pos >= data.size) return null
            val sessLen = data[pos].toInt() and 0xFF
            pos += 1 + sessLen
            if (pos + 2 > data.size) return null
            val cipherLen = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            pos += 2 + cipherLen
            if (pos >= data.size) return null
            val compLen = data[pos].toInt() and 0xFF
            pos += 1 + compLen
            if (pos + 2 > data.size) return null
            val extTotalLen = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            pos += 2
            val end = minOf(data.size, pos + extTotalLen)
            while (pos + 4 <= end) {
                val extType = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
                val extLen = ((data[pos + 2].toInt() and 0xFF) shl 8) or (data[pos + 3].toInt() and 0xFF)
                pos += 4
                if (pos + extLen > end) break
                if (extType == 0 && extLen >= 5) { // server_name extension
                    val nameType = data[pos + 2].toInt() and 0xFF
                    val nameLen = ((data[pos + 3].toInt() and 0xFF) shl 8) or (data[pos + 4].toInt() and 0xFF)
                    if (nameType == 0 && pos + 5 + nameLen <= end) {
                        return String(data, pos + 5, nameLen, Charsets.US_ASCII)
                    }
                }
                pos += extLen
            }
        } catch (_: Exception) {}
        return null
    }

    // =========================================================
    // 2. HTTP / HTTPS CONNECT PROXY (ZERO-VPN STEALTH MODE)
    // =========================================================

    private fun handleHttpProxy(c: Socket, inp: BufferedInputStream, out: OutputStream) {
        val headerBytes = readHeaderBlock(inp) ?: return
        val headerText = String(headerBytes, Charsets.ISO_8859_1)
        val lines = headerText.split("\r\n")
        if (lines.isEmpty()) return

        val parts = lines[0].split(" ")
        if (parts.size < 2) return
        val method = parts[0].uppercase()
        val target = parts[1]

        if (method == "CONNECT") {
            val hostPort = target.split(":")
            val host = hostPort[0]
            val destPort = hostPort.getOrNull(1)?.toIntOrNull() ?: 443

            if (shouldBypass(host)) {
                Socket().use { remote ->
                    remote.connect(InetSocketAddress(host, destPort), 12000)
                    out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                    out.flush()
                    pipeBidirectional(inp, out, remote.getInputStream(), remote.getOutputStream())
                }
                return
            }

            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            out.flush()

            val clientSsl = try {
                val sslCtx = certManager.getSslContextForHost(host)
                (sslCtx.socketFactory.createSocket(c, host, destPort, true) as SSLSocket).apply {
                    useClientMode = false
                    soTimeout = 25000
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val p = sslParameters
                        p.applicationProtocols = arrayOf("http/1.1")
                        sslParameters = p
                    }
                    startHandshake()
                }
            } catch (_: Exception) {
                CapturedStore.markPinnedHost(host)
                return
            }

            try {
                val upFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val remoteSsl = (upFactory.createSocket(host, destPort) as SSLSocket).apply {
                    soTimeout = 25000
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val p = sslParameters
                        p.applicationProtocols = arrayOf("http/1.1")
                        sslParameters = p
                    }
                    startHandshake()
                }

                clientSsl.use { cs ->
                    remoteSsl.use { rs ->
                        runHttpMitmLoop(
                            BufferedInputStream(cs.inputStream), cs.outputStream,
                            BufferedInputStream(rs.inputStream), rs.outputStream,
                            "https", host
                        )
                    }
                }
            } catch (_: Exception) {
                try { clientSsl.close() } catch (_: Exception) {}
            }
        } else {
            val uri = try { URI(target) } catch (_: Exception) { return }
            val host = uri.host ?: return
            val destPort = if (uri.port > 0) uri.port else 80
            Socket().use { remote ->
                remote.connect(InetSocketAddress(host, destPort), 12000)
                remote.soTimeout = 25000
                val firstReqStream = SequenceInputStream(headerBytes.inputStream(), inp)
                runHttpMitmLoop(
                    BufferedInputStream(firstReqStream), out,
                    BufferedInputStream(remote.getInputStream()), remote.getOutputStream(),
                    "http", host
                )
            }
        }
    }

    // =========================================================
    // 3. HTTP MITM LOOP (AES KEYS + SIGNER + X-RAY + LOCK BYPASS)
    // =========================================================

    private fun runHttpMitmLoop(
        cIn: BufferedInputStream, cOut: OutputStream,
        rIn: BufferedInputStream, rOut: OutputStream,
        scheme: String, defaultHost: String
    ) {
        while (running) {
            val reqHdrBytes = readHeaderBlock(cIn) ?: break
            val reqText = String(reqHdrBytes, Charsets.ISO_8859_1)
            val reqLines = reqText.split("\r\n")
            if (reqLines.isEmpty()) break

            val firstParts = reqLines[0].split(" ")
            if (firstParts.size < 3) break
            val method = firstParts[0].uppercase()
            val rawPath = firstParts[1]
            val httpVer = firstParts[2]

            val reqHdrs = LinkedHashMap<String, String>()
            val outReqHdr = StringBuilder()

            val forwardPath = if (rawPath.startsWith("http")) {
                try {
                    val u = URI(rawPath)
                    (u.rawPath ?: "/") + (if (u.rawQuery != null) "?${u.rawQuery}" else "")
                } catch (_: Exception) { rawPath }
            } else rawPath

            outReqHdr.append("$method $forwardPath $httpVer\r\n")

            var reqContentLen = 0L
            var reqChunked = false
            var clientWantsClose = false

            for (i in 1 until reqLines.size) {
                val ln = reqLines[i]
                val idx = ln.indexOf(':')
                if (idx <= 0) continue
                val k = ln.substring(0, idx).trim()
                val v = ln.substring(idx + 1).trim()
                val kl = k.lowercase()
                reqHdrs[k] = v

                when (kl) {
                    "accept-encoding", "proxy-connection" -> continue
                    "content-length" -> reqContentLen = v.toLongOrNull() ?: 0L
                    "transfer-encoding" -> if (v.contains("chunked", true)) reqChunked = true
                    "connection" -> if (v.contains("close", true)) clientWantsClose = true
                }
                outReqHdr.append("$k: $v\r\n")
            }
            outReqHdr.append("Accept-Encoding: identity\r\n\r\n")

            val host = reqHdrs.entries.firstOrNull { it.key.equals("host", true) }?.value ?: defaultHost
            val fullUrl = if (rawPath.startsWith("http")) rawPath else "$scheme://$host$forwardPath"

            if (CapturedStore.updateAuthHeaders(reqHdrs) && CapturedStore.autoPushEnabled) {
                pool.execute { TelegramPusher.pushTokenUpdate(ctx) }
            }
            inspectUrl(fullUrl, reqHdrs)

            val reqBodyCapture = if (reqContentLen in 1..32768 || reqChunked) ByteArrayOutputStream() else null

            rOut.write(outReqHdr.toString().toByteArray(Charsets.ISO_8859_1))
            if (reqChunked) {
                relayChunked(cIn, rOut, reqBodyCapture)
            } else if (reqContentLen > 0) {
                relayFixed(cIn, rOut, reqContentLen, reqBodyCapture)
            }
            rOut.flush()
            val reqBodyStr = reqBodyCapture?.toString("UTF-8") ?: ""

            val respHdrBytes = readHeaderBlock(rIn) ?: break
            val respText = String(respHdrBytes, Charsets.ISO_8859_1)
            val respLines = respText.split("\r\n")
            if (respLines.isEmpty()) break

            val statusCode = respLines[0].split(" ").getOrNull(1)?.toIntOrNull() ?: 200
            var respContentLen = -1L
            var respChunked = false
            var respContentType = ""
            var respEncoding = ""
            var serverWantsClose = false

            for (i in 1 until respLines.size) {
                val idx = respLines[i].indexOf(':')
                if (idx <= 0) continue
                val k = respLines[i].substring(0, idx).trim().lowercase()
                val v = respLines[i].substring(idx + 1).trim()
                when (k) {
                    "content-length" -> respContentLen = v.toLongOrNull() ?: -1L
                    "transfer-encoding" -> if (v.contains("chunked", true)) respChunked = true
                    "content-type" -> respContentType = v.lowercase()
                    "content-encoding" -> respEncoding = v.lowercase()
                    "connection" -> if (v.contains("close", true)) serverWantsClose = true
                }
            }

            val noBody = (method == "HEAD" || statusCode in 100..199 || statusCode == 204 || statusCode == 304)
            val isPotentialAesKey = !noBody && statusCode == 200 && (
                respContentLen == 16L || (keyUrlHint.containsMatchIn(fullUrl) && respContentLen in 1..64)
            )
            val isJsonResp = !noBody && respContentType.contains("json") && respContentLen <= 1_500_000L

            if (isPotentialAesKey) {
                val keyBytes = readFullResponseBody(rIn, respChunked, respContentLen)
                if (keyBytes.size == 16) {
                    CapturedStore.addAesKey(fullUrl, Base64.encodeToString(keyBytes, Base64.NO_WRAP))
                }
                cOut.write(rebuildHeadersWithLength(respLines, keyBytes.size, stripEncoding = false))
                cOut.write(keyBytes)
                cOut.flush()
            } else if (isJsonResp && CapturedStore.clientLockBypassEnabled) {
                val rawBody = readFullResponseBody(rIn, respChunked, respContentLen)
                if (respContentLen < 0 && !respChunked) serverWantsClose = true

                val decodedStr = decodeBodyText(rawBody, respEncoding)
                pool.execute { scanResponseBodyForMedia(decodedStr, fullUrl, method, reqHdrs, reqBodyStr) }

                val (patchedStr, patchedHits) = applyClientLockBypass(decodedStr)
                val outBytes = if (patchedHits > 0) {
                    CapturedStore.locksPatchedCount += patchedHits
                    CapturedStore.onUpdate?.invoke()
                    patchedStr.toByteArray(Charsets.UTF_8)
                } else {
                    if (respEncoding.contains("gzip")) rawBody else decodedStr.toByteArray(Charsets.UTF_8)
                }

                cOut.write(rebuildHeadersWithLength(respLines, outBytes.size, stripEncoding = patchedHits > 0))
                cOut.write(outBytes)
                cOut.flush()
            } else {
                cOut.write(respHdrBytes)
                cOut.flush()

                val shouldScanBody = !noBody &&
                    (respContentType.contains("json") || respContentType.contains("text") || respContentType.contains("mpegurl")) &&
                    (respContentLen <= 1_500_000L)

                val capturedBody = if (shouldScanBody) ByteArrayOutputStream() else null
                if (!noBody) {
                    when {
                        respChunked -> relayChunked(rIn, cOut, capturedBody)
                        respContentLen >= 0 -> relayFixed(rIn, cOut, respContentLen, capturedBody)
                        else -> {
                            relayToEof(rIn, cOut, capturedBody)
                            serverWantsClose = true
                        }
                    }
                    cOut.flush()
                }

                if (capturedBody != null && capturedBody.size() > 20) {
                    val bytes = capturedBody.toByteArray()
                    pool.execute {
                        scanResponseBodyForMedia(decodeBodyText(bytes, respEncoding), fullUrl, method, reqHdrs, reqBodyStr)
                    }
                }
            }

            if (clientWantsClose || serverWantsClose) break
        }
    }

    private fun decodeBodyText(bytes: ByteArray, encoding: String): String {
        return try {
            if (encoding.contains("gzip") || (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte())) {
                GZIPInputStream(ByteArrayInputStream(bytes)).bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                String(bytes, Charsets.UTF_8)
            }
        } catch (_: Exception) {
            String(bytes, Charsets.UTF_8)
        }
    }

    private fun applyClientLockBypass(json: String): Pair<String, Int> {
        var hits = 0
        var out = lockTrueRe.replace(json) { m ->
            hits++
            "\"${m.groupValues[1]}\":false"
        }
        out = unlockFalseRe.replace(out) { m ->
            hits++
            "\"${m.groupValues[1]}\":true"
        }
        return out to hits
    }

    private fun rebuildHeadersWithLength(respLines: List<String>, newLen: Int, stripEncoding: Boolean): ByteArray {
        val sb = StringBuilder()
        sb.append(respLines[0]).append("\r\n")
        for (i in 1 until respLines.size) {
            val ln = respLines[i]
            if (ln.isBlank()) continue
            val kl = ln.substringBefore(':').trim().lowercase()
            if (kl == "content-length" || kl == "transfer-encoding") continue
            if (stripEncoding && kl == "content-encoding") continue
            sb.append(ln).append("\r\n")
        }
        sb.append("Content-Length: $newLen\r\n\r\n")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private fun scanResponseBodyForMedia(
        body: String, reqUrl: String, reqMethod: String, hdrMap: Map<String, String>, reqBodyStr: String
    ) {
        val clean = body.replace("\\/", "/").replace("\\u0026", "&").replace("\\u002F", "/")
        val folderMatch = folderHintRe.find(clean)?.groupValues?.getOrNull(1)?.trim()
        if (!folderMatch.isNullOrBlank()) CapturedStore.currentFolderHint = folderMatch
        val activeFolder = folderMatch ?: CapturedStore.currentFolderHint

        val looksLikeSignedResp = clean.contains(".m3u8", true) &&
            (clean.contains("hdnts=", true) || clean.contains("Signature=", true) ||
                clean.contains("signedUrl", true) || clean.contains("Policy=", true) ||
                reqUrl.contains("signed", true) || reqUrl.contains("video", true))
        if (looksLikeSignedResp && !videoExt.containsMatchIn(reqUrl)) {
            CapturedStore.saveSignerBlueprint(reqMethod, reqUrl, hdrMap, reqBodyStr)
        }

        for (m in urlInBody.findAll(clean)) {
            val u = m.value.trimEnd('.', ',', ';', '"', '\'')
            val kind = when {
                videoExt.containsMatchIn(u) -> "video"
                pdfExt.containsMatchIn(u) -> "pdf"
                else -> continue
            }
            val start = maxOf(0, m.range.first - 260)
            val end = minOf(clean.length, m.range.last + 260)
            val snippet = clean.substring(start, end)
            val title = nearTitleRe.find(snippet)?.groupValues?.getOrNull(1)?.trim() ?: guessTitle(u)
            val itemId = idRe.find(snippet)?.groupValues?.getOrNull(1)?.trim() ?: ""
            val added = CapturedStore.addItem(title, u, kind, hdrMap, folder = activeFolder, itemId = itemId)
            if (added && CapturedStore.autoPushEnabled) {
                val latest = CapturedStore.items.lastOrNull() ?: continue
                TelegramPusher.pushJobToControlChannel(ctx, TelegramPusher.buildJobJson(ctx, listOf(latest)))
            }
        }

        for (bm in b64HttpRe.findAll(clean)) {
            try {
                val decoded = String(Base64.decode(bm.value, Base64.DEFAULT), Charsets.UTF_8)
                for (um in urlInBody.findAll(decoded)) {
                    val u = um.value.trimEnd('.', ',', ';', '"', '\'')
                    val kind = when {
                        videoExt.containsMatchIn(u) -> "video"
                        pdfExt.containsMatchIn(u) -> "pdf"
                        else -> continue
                    }
                    CapturedStore.addItem("XRay: ${guessTitle(u)}", u, kind, hdrMap, folder = activeFolder)
                }
            } catch (_: Exception) {}
        }

        for (tm in thumbRe.findAll(clean)) {
            val thumbUrl = tm.groupValues.getOrNull(1)?.trim() ?: continue
            val start = maxOf(0, tm.range.first - 260)
            val end = minOf(clean.length, tm.range.last + 260)
            val snippet = clean.substring(start, end)
            if (!videoExt.containsMatchIn(snippet)) {
                val title = nearTitleRe.find(snippet)?.groupValues?.getOrNull(1)?.trim() ?: "Locked Lecture"
                val itemId = idRe.find(snippet)?.groupValues?.getOrNull(1)?.trim() ?: ""
                CapturedStore.addLockedCandidate(activeFolder, title, thumbUrl, itemId)
            }
        }
    }

    private fun inspectUrl(url: String, hdrMap: Map<String, String>) {
        if (!url.startsWith("http")) return
        val added = when {
            videoExt.containsMatchIn(url) -> CapturedStore.addItem(guessTitle(url), url, "video", hdrMap)
            pdfExt.containsMatchIn(url) -> CapturedStore.addItem(guessTitle(url), url, "pdf", hdrMap)
            apiHint.containsMatchIn(url) -> CapturedStore.addItem("API: ${url.substringAfter("://").take(45)}", url, "api", hdrMap)
            else -> false
        }
        if (added && CapturedStore.autoPushEnabled) {
            val latest = CapturedStore.items.lastOrNull() ?: return
            pool.execute {
                TelegramPusher.pushJobToControlChannel(ctx, TelegramPusher.buildJobJson(ctx, listOf(latest)))
            }
        }
    }

    private fun guessTitle(url: String): String {
        val clean = url.substringBefore("?").substringAfterLast("/")
        return clean.ifBlank { "Captured Stream" }.take(65)
    }

    private fun readFullResponseBody(inp: InputStream, chunked: Boolean, contentLen: Long): ByteArray {
        val out = ByteArrayOutputStream()
        when {
            chunked -> {
                while (true) {
                    val sizeLine = readLineCrlf(inp) ?: break
                    val chunkSize = sizeLine.substringBefore(";").trim().toIntOrNull(16) ?: break
                    if (chunkSize == 0) {
                        while (true) {
                            val trailer = readLineCrlf(inp) ?: break
                            if (trailer.isEmpty()) break
                        }
                        break
                    }
                    readExactToStream(inp, out, chunkSize.toLong())
                    readLineCrlf(inp)
                }
            }
            contentLen >= 0 -> readExactToStream(inp, out, contentLen)
            else -> {
                val buf = ByteArray(16384)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
        }
        return out.toByteArray()
    }

    private fun readExactToStream(inp: InputStream, out: ByteArrayOutputStream, length: Long) {
        var rem = length
        val buf = ByteArray(16384)
        while (rem > 0) {
            val n = inp.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
            if (n <= 0) break
            out.write(buf, 0, n)
            rem -= n
        }
    }

    private fun readHeaderBlock(inp: InputStream): ByteArray? {
        val buf = ArrayList<Byte>(1024)
        var b: Int
        while (true) {
            b = inp.read()
            if (b == -1) return if (buf.isEmpty()) null else buf.toByteArray()
            buf.add(b.toByte())
            val n = buf.size
            if (n >= 4 && buf[n - 4] == 13.toByte() && buf[n - 3] == 10.toByte() &&
                buf[n - 2] == 13.toByte() && buf[n - 1] == 10.toByte()
            ) return buf.toByteArray()
            if (n > 65536) return buf.toByteArray()
        }
    }

    private fun readLineCrlf(inp: InputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val b = inp.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (prev == '\r'.code && b == '\n'.code) {
                sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
            prev = b
        }
    }

    private fun relayFixed(inp: InputStream, out: OutputStream, length: Long, tee: ByteArrayOutputStream?) {
        var rem = length
        val buf = ByteArray(16384)
        while (rem > 0) {
            val n = inp.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
            if (n <= 0) break
            out.write(buf, 0, n)
            if (tee != null && tee.size() < 1_500_000) tee.write(buf, 0, n)
            rem -= n
        }
    }

    private fun relayChunked(inp: InputStream, out: OutputStream, tee: ByteArrayOutputStream?) {
        while (true) {
            val sizeLine = readLineCrlf(inp) ?: break
            out.write("$sizeLine\r\n".toByteArray(Charsets.ISO_8859_1))
            val chunkSize = sizeLine.substringBefore(";").trim().toIntOrNull(16) ?: break
            if (chunkSize == 0) {
                while (true) {
                    val trailer = readLineCrlf(inp) ?: break
                    out.write("$trailer\r\n".toByteArray(Charsets.ISO_8859_1))
                    if (trailer.isEmpty()) break
                }
                break
            }
            relayFixed(inp, out, chunkSize.toLong(), tee)
            val crlf = readLineCrlf(inp) ?: ""
            out.write("$crlf\r\n".toByteArray(Charsets.ISO_8859_1))
        }
    }

    private fun relayToEof(inp: InputStream, out: OutputStream, tee: ByteArrayOutputStream?) {
        val buf = ByteArray(16384)
        while (true) {
            val n = inp.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
            if (tee != null && tee.size() < 1_500_000) tee.write(buf, 0, n)
        }
    }

    private fun pipeBidirectional(cIn: InputStream, cOut: OutputStream, rIn: InputStream, rOut: OutputStream) {
        val t = Thread {
            try {
                val b = ByteArray(16384)
                while (true) {
                    val n = cIn.read(b)
                    if (n <= 0) break
                    rOut.write(b, 0, n)
                    rOut.flush()
                }
            } catch (_: Exception) {}
        }
        t.start()
        try {
            val b = ByteArray(16384)
            while (true) {
                val n = rIn.read(b)
                if (n <= 0) break
                cOut.write(b, 0, n)
                cOut.flush()
            }
        } catch (_: Exception) {}
        try { t.join(500) } catch (_: Exception) {}
    }
}
