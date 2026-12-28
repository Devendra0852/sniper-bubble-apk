package com.sniper.bubble

import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

object ShadowProbeEngine {
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private data class DemoBlueprint(
        val scheme: String,
        val host: String,
        val suffix: String,
        val query: String
    )

    private fun parseDemoBlueprint(demoUrl: String): DemoBlueprint? {
        if (!demoUrl.startsWith("http")) return null
        return try {
            val u = URI(demoUrl)
            val parts = (u.rawPath ?: "").split("/").filter { it.isNotBlank() }
            val suffix = when {
                parts.size >= 2 && parts[parts.size - 2].lowercase() in listOf("hls", "dash", "stream", "video", "vod") ->
                    "${parts[parts.size - 2]}/${parts.last()}"
                parts.isNotEmpty() -> parts.last()
                else -> "master.m3u8"
            }
            DemoBlueprint(u.scheme ?: "https", u.host ?: return null, suffix, u.rawQuery ?: "")
        } catch (_: Exception) {
            null
        }
    }

    private fun deriveCandidates(thumbUrl: String, bp: DemoBlueprint?): List<Pair<String, String>> {
        val clean = thumbUrl.substringBefore("?").trim()
        val lastSlash = clean.lastIndexOf('/')
        if (lastSlash <= 8) return emptyList()
        val baseDir = clean.substring(0, lastSlash)
        val u = try { URI(baseDir) } catch (_: Exception) { return emptyList() }
        val host = (u.host ?: "").lowercase()
        val path = (u.rawPath ?: "").trimEnd('/')

        val list = ArrayList<Pair<String, String>>()
        val seen = HashSet<String>()
        fun push(tag: String, url: String) {
            if (seen.add(url)) list.add(tag to url)
        }

        if (bp != null) {
            val q = if (bp.query.isNotBlank()) "?${bp.query}" else ""
            if (q.isNotBlank()) {
                push("demo_same_tok", "$baseDir/${bp.suffix}$q")
                if (bp.host.lowercase() != host) {
                    push("demo_host_tok", "${bp.scheme}://${bp.host}$path/${bp.suffix}$q")
                    push("demo_proxy_tok", "${bp.scheme}://${bp.host}/$host$path/${bp.suffix}$q")
                }
            }
            push("demo_same", "$baseDir/${bp.suffix}")
            if (bp.host.lowercase() != host) {
                push("demo_host", "${bp.scheme}://${bp.host}$path/${bp.suffix}")
            }
        }

        push("master", "$baseDir/master.m3u8")
        push("index", "$baseDir/index.m3u8")
        push("hls_master", "$baseDir/hls/master.m3u8")

        if (host.contains("akamai-cdn.classplusapp.com")) {
            push("cp_mediacdn", "https://media-cdn.classplusapp.com$path/master.m3u8")
            push("cp_tencdn", "https://tencdn.classplusapp.com$path/master.m3u8")
        } else if (host.contains("media-cdn.classplusapp.com")) {
            push("cp_akamai", "https://akamai-cdn.classplusapp.com$path/master.m3u8")
        }
        return list
    }

    private fun isPlayableM3u8(url: String): Boolean {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
                .header("Range", "bytes=0-1024")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val ct = (resp.header("Content-Type") ?: "").lowercase()
                val body = resp.body?.string()?.take(500) ?: ""
                body.contains("#EXTM3U") || ct.contains("mpegurl") || ct.contains("video")
            }
        } catch (_: Exception) {
            false
        }
    }

    fun runShadowProbe(): String {
        val locked = CapturedStore.lockedCandidates.toList()
        if (locked.isEmpty()) {
            return "Koi locked thumbnail/item capture nahi hua! Pehle batch folder kholein."
        }
        val bp = parseDemoBlueprint(CapturedStore.demoStreamUrl)
        var winningTag: String? = null
        var unlockedCount = 0

        for (cand in locked) {
            val options = deriveCandidates(cand.thumbUrl, bp)
            val toTry = if (winningTag != null) {
                options.filter { it.first == winningTag }
            } else {
                options
            }
            for ((tag, testUrl) in toTry) {
                if (isPlayableM3u8(testUrl)) {
                    winningTag = tag
                    val added = CapturedStore.addItem(
                        title = "🔓 ${cand.title}",
                        url = testUrl,
                        kind = "video",
                        headers = CapturedStore.latestHeaders.toMap(),
                        folder = cand.folder,
                        itemId = cand.itemId
                    )
                    if (added) unlockedCount++
                    break
                }
            }
        }

        return if (unlockedCount > 0) {
            "Shadow Probe SUCCESS! $unlockedCount/${locked.size} locked videos unlock ho gaye ($winningTag)."
        } else {
            "Shadow Probe done (${locked.size} checked): Server-side signed lock active hai (0 direct unlock)."
        }
    }
}
