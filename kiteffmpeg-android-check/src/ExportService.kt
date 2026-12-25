package io.github.yuroyami.kiteffmpeg.check

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** The service of docs/background.md, which quotes this file. The check does not start it: it is here so that it compiles. */
class ExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var export: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val input = intent?.getStringExtra(INPUT)
        val output = intent?.getStringExtra(OUTPUT)
        when {
            // The button in the notification.
            intent?.action == CANCEL -> export?.cancel() ?: stopSelf()
            export != null -> Unit
            input == null || output == null -> stopSelf()
            else -> {
                getSystemService(NotificationManager::class.java)
                    .createNotificationChannel(NotificationChannel(CHANNEL, "Exports", NotificationManager.IMPORTANCE_LOW))
                goToForeground()
                export = scope.launch {
                    try {
                        notify(DONE, notification(export(input, File(output)), isRunning = false))
                    } finally {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        // After a kill, a new start of the service would know nothing of the work.
        return START_NOT_STICKY
    }

    private fun goToForeground() {
        val notification = notification("Exporting", isRunning = true)
        when {
            Build.VERSION.SDK_INT >= 35 -> startForeground(RUNNING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= 29 -> startForeground(RUNNING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> startForeground(RUNNING, notification)
        }
    }

    /** Writes [output] under another name first, so that a file with its own name is always whole. Answers what to tell the user. */
    private suspend fun export(input: String, output: File): String {
        val unfinished = File(output.parentFile, "unfinished-${output.name}")
        var shown = -1
        try {
            Transcoder.transcode(
                input = input,
                output = unfinished.path,
                spec = VideoEncoderSpec(CodecId.H264),
                audioSpec = AudioEncoderSpec(CodecId.Aac),
                onProgress = { progress ->
                    val percent = ((progress.fraction ?: 0.0) * 100).toInt()
                    if (percent != shown) notify(RUNNING, notification("Exporting", isRunning = true, percent))
                    shown = percent
                },
            )
            if (!unfinished.renameTo(output)) throw IOException("$output cannot be written")
            return "The export is done"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return "The export failed: ${failure.message}"
        } finally {
            unfinished.delete()
        }
    }

    /** The six hours of a day are used up. The system stops an app that is still in the foreground some seconds later. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        notify(DONE, notification("The export took too long", isRunning = false))
        export?.cancel()
        // The transcode closes its file first, and the system waits for a few seconds only.
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notify(id: Int, notification: Notification) = getSystemService(NotificationManager::class.java).notify(id, notification)

    private fun notification(text: String, isRunning: Boolean, percent: Int = 0): Notification {
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(text)
            .setOnlyAlertOnce(true)
        if (isRunning) {
            val cancel = PendingIntent.getService(this, 0, Intent(this, ExportService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)
            builder.setProgress(100, percent, percent == 0).setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Cancel", cancel).build())
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "exports"
        private const val RUNNING = 1
        private const val DONE = 2
        private const val CANCEL = "cancel"
        private const val INPUT = "input"
        private const val OUTPUT = "output"

        /** Call it while the app is on the screen: Android refuses the start from the background. */
        fun start(context: Context, input: String, output: File) {
            context.startForegroundService(Intent(context, ExportService::class.java).putExtra(INPUT, input).putExtra(OUTPUT, output.path))
        }
    }
}
