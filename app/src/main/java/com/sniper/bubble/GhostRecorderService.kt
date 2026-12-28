package com.sniper.bubble

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class GhostRecorderService : Service() {

    companion object {
        const val ACTION_START = "com.sniper.bubble.REC_START"
        const val ACTION_STOP = "com.sniper.bubble.REC_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var outFile: File? = null
    private val scope = CoroutineScope(Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRecordingAndUpload()
            stopSelf()
            return START_NOT_STICKY
        }

        startAsProjectionForeground()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (resultCode != Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = mpm.getMediaProjection(resultCode, data)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopRecordingAndUpload()
                    stopSelf()
                }
            }, null)

            val metrics = resources.displayMetrics
            val width = 720
            val height = ((metrics.heightPixels.toFloat() / metrics.widthPixels.toFloat()) * 720).toInt()
                .let { if (it % 2 != 0) it + 1 else it }
                .coerceIn(720, 1600)

            val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: cacheDir
            outFile = File(dir, "ghost_rec_${System.currentTimeMillis() / 1000}.mp4")

            recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }.apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(outFile!!.absolutePath)
                setVideoSize(width, height)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoEncodingBitRate(2_500_000)
                setVideoFrameRate(24)
                prepare()
            }

            virtualDisplay = projection?.createVirtualDisplay(
                "SniperGhostRec",
                width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder!!.surface, null, null
            )

            recorder?.start()
            CapturedStore.recorderActive = true
            CapturedStore.onUpdate?.invoke()
            Toast.makeText(this, "🎥 Ghost Recording STARTED! Band karne ke liye Bubble tap karein.", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Recorder error: ${e.message}", Toast.LENGTH_LONG).show()
            CapturedStore.recorderActive = false
            CapturedStore.onUpdate?.invoke()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startAsProjectionForeground() {
        val chId = "sniper_rec_ch"
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(chId, "Ghost Recorder", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = Notification.Builder(this, chId)
            .setContentTitle("🎥 Ghost Recorder Active")
            .setContentText("HD screen capture chal raha hai...")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(102, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(102, notif)
        }
    }

    private fun stopRecordingAndUpload() {
        if (!CapturedStore.recorderActive) return
        CapturedStore.recorderActive = false
        CapturedStore.onUpdate?.invoke()

        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        recorder = null
        virtualDisplay = null
        projection = null

        val saved = outFile ?: return
        val appTitle = CapturedStore.selectedAppName.ifBlank { "Lecture" }
        scope.launch {
            val (_, msg) = TelegramPusher.pushRecordedVideo(this@GhostRecorderService, saved, appTitle)
            withContext(Dispatchers.Main) {
                Toast.makeText(this@GhostRecorderService, "🎥 Rec Saved: $msg", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onDestroy() {
        stopRecordingAndUpload()
        super.onDestroy()
    }
}
