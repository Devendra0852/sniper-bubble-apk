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
    val title: String,
    val url: String,
    val kind: String, // "video", "pdf", "api"
    val headers: Map<String, String> = emptyMap(),
    val ts: Long = System.currentTimeMillis()
)

object CapturedStore {
    val items = CopyOnWriteArrayList<CapturedItem>()
    private val seenUrls = LinkedHashSet<String>()
    val latestHeaders = LinkedHashMap<String, String>()
    var latestPageUrl: String = ""
    var autoPushEnabled: Boolean = false
    var onUpdate: (() -> Unit)? = null

    @Synchronized
    fun addItem(title: String, url: String, kind: String, headers: Map<String, String> = emptyMap()): Boolean {
        val clean = url.trim()
        if (clean.isEmpty() || !clean.startsWith("http")) return false
        if (seenUrls.contains(clean)) return false
        seenUrls.add(clean)
        items.add(CapturedItem(title.ifBlank { "Item #${items.size + 1}" }, clean, kind, headers))
        onUpdate?.invoke()
        return true
    }

    @Synchronized
    fun updateAuthHeaders(hdrs: Map<String, String>): Boolean {
        var changed = false
        for ((k, v) in hdrs) {
            val kl = k.lowercase()
            if (kl in listOf("authorization", "x-access-token", "cookie", "x-auth-token", "api-version", "device-id") && v.isNotBlank()) {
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
    fun clear() {
        items.clear()
        seenUrls.clear()
        onUpdate?.invoke()
    }
}

object TelegramPusher {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private const val PREF_NAME = "sniper_cfg"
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

    fun buildJobJson(ctx: Context, selectedItems: List<CapturedItem>): JSONObject {
        val (_, _, targetId) = getConfig(ctx)
        val videos = JSONArray()
        val pdfs = JSONArray()
        val apis = JSONArray()

        selectedItems.forEachIndexed { idx, it ->
            val obj = JSONObject()
                .put("order", idx + 1)
                .put("title", it.title)
                .put("url", it.url)
                .put("id", "${it.url.hashCode()}")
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
            .put("created_at", System.currentTimeMillis())
            .put("target_channel", targetId)
            .put("page_url", CapturedStore.latestPageUrl)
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
        val fileName = "sniper_job_${System.currentTimeMillis() / 1000}.json"
        val jsonBytes = jobJson.toString(2).toByteArray(Charsets.UTF_8)
        val vCount = jobJson.optJSONArray("videos")?.length() ?: 0
        val pCount = jobJson.optJSONArray("pdfs")?.length() ?: 0
        val aCount = jobJson.optJSONArray("apis")?.length() ?: 0
        val caption = "#SNIPER_JOB\nVideos: $vCount | PDFs: $pCount | APIs: $aCount"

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
                    true to "Pushed! ($vCount videos, $pCount PDFs, $aCount APIs)"
                } else {
                    saveOffline(ctx, jobJson)
                    false to "Telegram Error ${resp.code} — Offline queue mein save kar diya."
                }
            }
        } catch (e: Exception) {
            saveOffline(ctx, jobJson)
            false to "Network off — Offline queue mein save ho gaya (${e.message?.take(40)})"
        }
    }

    fun pushTokenUpdate(ctx: Context): Boolean {
        val (botToken, controlId, _) = getConfig(ctx)
        if (botToken.isBlank() || controlId.isBlank() || CapturedStore.latestHeaders.isEmpty()) return false

        val payload = JSONObject()
            .put("type", "TOKEN_UPDATE")
            .put("ts", System.currentTimeMillis())
            .put("headers", JSONObject(CapturedStore.latestHeaders as Map<*, *>))

        val text = "#TOKEN_UPDATE\n${payload}"
        val body = JSONObject()
            .put("chat_id", controlId)
            .put("text", text)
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
