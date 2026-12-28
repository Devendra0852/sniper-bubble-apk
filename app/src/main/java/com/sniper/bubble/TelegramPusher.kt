package com.sniper.bubble

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

data class CapturedItem(
    val folder: String,
    val title: String,
    val url: String,
    val kind: String, // "video", "pdf", "api"
    val headers: Map<String, String> = emptyMap(),
    val itemId: String = "",
    val ts: Long = System.currentTimeMillis()
)

data class LockedCandidate(
    val folder: String,
    val title: String,
    val thumbUrl: String,
    val itemId: String = ""
)

object CapturedStore {
    val items = CopyOnWriteArrayList<CapturedItem>()
    val lockedCandidates = CopyOnWriteArrayList<LockedCandidate>()
    private val seenUrls = LinkedHashSet<String>()
    private val seenThumbs = LinkedHashSet<String>()
    val latestHeaders = LinkedHashMap<String, String>()

    @Volatile var demoStreamUrl: String = ""
    @Volatile var currentFolderHint: String = "General"
    @Volatile var selectedPkg: String = ""
    @Volatile var selectedAppName: String = ""
    @Volatile var autoPushEnabled: Boolean = false
    @Volatile var clientLockBypassEnabled: Boolean = true
    @Volatile var vpnActive: Boolean = false
    @Volatile var proxyActive: Boolean = false
    @Volatile var locksPatchedCount: Int = 0

    var onUpdate: (() -> Unit)? = null

    @Synchronized
    fun addItem(
        title: String,
        url: String,
        kind: String,
        headers: Map<String, String> = emptyMap(),
        folder: String = "",
        itemId: String = ""
    ): Boolean {
        val clean = url.trim()
        if (clean.isEmpty() || !clean.startsWith("http")) return false
        val dedupeKey = clean.substringBefore("?").lowercase()
        if (seenUrls.contains(clean) || (kind == "video" && seenUrls.contains(dedupeKey))) return false

        seenUrls.add(clean)
        if (kind == "video") {
            seenUrls.add(dedupeKey)
            if (clean.contains(".m3u8", true) && demoStreamUrl.isBlank()) {
                demoStreamUrl = clean
            }
        }

        val resolvedFolder = folder.ifBlank { currentFolderHint.ifBlank { "General" } }.take(45)
        items.add(
            CapturedItem(
                folder = resolvedFolder,
                title = title.ifBlank { "Item #${items.size + 1}" }.take(90),
                url = clean,
                kind = kind,
                headers = headers,
                itemId = itemId
            )
        )
        onUpdate?.invoke()
        return true
    }

    @Synchronized
    fun addLockedCandidate(folder: String, title: String, thumbUrl: String, itemId: String = "") {
        val cleanThumb = thumbUrl.trim()
        if (!cleanThumb.startsWith("http") || seenThumbs.contains(cleanThumb)) return
        seenThumbs.add(cleanThumb)
        lockedCandidates.add(
            LockedCandidate(
                folder = folder.ifBlank { currentFolderHint.ifBlank { "General" } }.take(45),
                title = title.ifBlank { "Locked #${lockedCandidates.size + 1}" }.take(90),
                thumbUrl = cleanThumb,
                itemId = itemId
            )
        )
        onUpdate?.invoke()
    }

    @Synchronized
    fun updateAuthHeaders(hdrs: Map<String, String>): Boolean {
        var changed = false
        for ((k, v) in hdrs) {
            val kl = k.lowercase()
            if (kl in listOf("authorization", "x-access-token", "cookie", "x-auth-token", "api-version", "device-id", "token") && v.isNotBlank()) {
                if (latestHeaders[k] != v) {
                    latestHeaders[k] = v
                    changed = true
                }
            }
        }
        if (changed) onUpdate?.invoke()
        return changed
    }

    @Synchronized
    fun getFolders(): List<String> = items.map { it.folder }.distinct()

    @Synchronized
    fun clear() {
        items.clear()
        lockedCandidates.clear()
        seenUrls.clear()
        seenThumbs.clear()
        locksPatchedCount = 0
        onUpdate?.invoke()
    }
}

object TelegramPusher {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private const val PREF_NAME = "sniper_ultra_cfg"
    private const val OFFLINE_KEY = "offline_queue_json"

    fun getConfig(ctx: Context): Triple<String, String, String> {
        val p = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return Triple(
            (p.getString("bot_token", "") ?: "").trim(),
            (p.getString("control_id", "") ?: "").trim(),
            (p.getString("target_id", "") ?: "").trim()
        )
    }

    fun saveConfig(ctx: Context, botToken: String, controlId: String, targetId: String) {
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString("bot_token", botToken.trim())
            .putString("control_id", controlId.trim())
            .putString("target_id", targetId.trim())
            .apply()
    }

    fun saveSelectedApp(ctx: Context, pkg: String, name: String) {
        CapturedStore.selectedPkg = pkg
        CapturedStore.selectedAppName = name
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString("target_pkg", pkg)
            .putString("target_app_name", name)
            .apply()
    }

    fun loadSelectedApp(ctx: Context): Pair<String, String> {
        val p = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val pkg = p.getString("target_pkg", "") ?: ""
        val name = p.getString("target_app_name", "") ?: ""
        CapturedStore.selectedPkg = pkg
        CapturedStore.selectedAppName = name
        return pkg to name
    }

    fun buildJobJson(ctx: Context, selectedItems: List<CapturedItem>): JSONObject {
        val (_, _, targetId) = getConfig(ctx)
        val videos = JSONArray()
        val pdfs = JSONArray()
        val apis = JSONArray()

        selectedItems.forEachIndexed { idx, it ->
            val labeledTitle = if (it.folder != "General" && !it.title.startsWith(it.folder)) {
                "[${it.folder}] ${it.title}"
            } else {
                it.title
            }
            val obj = JSONObject()
                .put("order", idx + 1)
                .put("folder", it.folder)
                .put("title", labeledTitle)
                .put("url", it.url)
                .put("id", it.itemId.ifBlank { "${it.url.hashCode()}" })
            when (it.kind) {
                "pdf" -> pdfs.put(obj)
                "api" -> apis.put(obj)
                else -> videos.put(obj)
            }
        }

        val hdrObj = JSONObject()
        CapturedStore.latestHeaders.forEach { (k, v) -> hdrObj.put(k, v) }

        return JSONObject()
            .put("type", "SNIPER_JOB")
            .put("source_app", CapturedStore.selectedAppName.ifBlank { "AndroidApp" })
            .put("created_at", System.currentTimeMillis())
            .put("target_channel", targetId)
            .put("headers", hdrObj)
            .put("videos", videos)
            .put("pdfs", pdfs)
            .put("apis", apis)
    }

    fun pushJobToControlChannel(ctx: Context, jobJson: JSONObject): Pair<Boolean, String> {
        val (botToken, controlId, _) = getConfig(ctx)
        if (botToken.isBlank() || controlId.isBlank()) {
            return false to "Pehle BOT_TOKEN aur CONTROL_CHANNEL_ID save karein!"
        }
        val fileName = "sniper_ultra_${System.currentTimeMillis() / 1000}.json"
        val jsonBytes = jobJson.toString(2).toByteArray(Charsets.UTF_8)
        val vCount = jobJson.optJSONArray("videos")?.length() ?: 0
        val pCount = jobJson.optJSONArray("pdfs")?.length() ?: 0
        val aCount = jobJson.optJSONArray("apis")?.length() ?: 0
        val appLabel = jobJson.optString("source_app", "App")
        val caption = "#SNIPER_JOB\nApp: $appLabel\nVideos: $vCount | PDFs: $pCount | APIs: $aCount"

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("chat_id", controlId)
            .addFormDataPart("caption", caption)
            .addFormDataPart(
                "document",
                fileName,
                jsonBytes.toRequestBody("application/json".toMediaType())
            )
            .build()

        val req = Request.Builder()
            .url("https://api.telegram.org/bot$botToken/sendDocument")
            .post(body)
            .build()

        return try {
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    flushOfflineQueue(ctx)
                    true to "Tele Sync OK! ($vCount videos, $pCount PDFs, $aCount APIs)"
                } else {
                    saveOffline(ctx, jobJson)
                    false to "Telegram Error ${resp.code} — Offline queue mein save kiya."
                }
            }
        } catch (e: Exception) {
            saveOffline(ctx, jobJson)
            false to "Offline queue mein save ho gaya (${e.message?.take(35)})"
        }
    }

    fun pushTokenUpdate(ctx: Context): Boolean {
        val (botToken, controlId, _) = getConfig(ctx)
        if (botToken.isBlank() || controlId.isBlank() || CapturedStore.latestHeaders.isEmpty()) return false

        val payload = JSONObject()
            .put("type", "TOKEN_UPDATE")
            .put("ts", System.currentTimeMillis())
            .put("headers", JSONObject(CapturedStore.latestHeaders as Map<*, *>))

        val body = JSONObject()
            .put("chat_id", controlId)
            .put("text", "#TOKEN_UPDATE\n$payload")
            .toString()
            .toRequestBody("application/json".toMediaType())

        val req = Request.Builder()
            .url("https://api.telegram.org/bot$botToken/sendMessage")
            .post(body)
            .build()

        return try {
            http.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    private fun saveOffline(ctx: Context, job: JSONObject) {
        val p = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val arr = try { JSONArray(p.getString(OFFLINE_KEY, "[]")) } catch (_: Exception) { JSONArray() }
        arr.put(job)
        p.edit().putString(OFFLINE_KEY, arr.toString()).apply()
    }

    fun flushOfflineQueue(ctx: Context) {
        val p = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val arr = try { JSONArray(p.getString(OFFLINE_KEY, "[]")) } catch (_: Exception) { return }
        if (arr.length() == 0) return
        p.edit().putString(OFFLINE_KEY, "[]").apply()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            pushJobToControlChannel(ctx, obj)
        }
    }
}
