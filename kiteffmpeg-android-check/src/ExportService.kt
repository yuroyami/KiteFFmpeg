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
import android.os.PowerManager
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The service of docs/background.md, which quotes this file. The check does not start it: it is here so that it compiles. */
class ExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val waiting = ArrayDeque<Pair<String, File>>()
    private var export: Job? = null
    private var lastStart = 0

    /** With the screen off, a phone without a charger sleeps, and a foreground service does not keep it awake. */
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:export").apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val input = intent?.getStringExtra(INPUT)
        val output = intent?.getStringExtra(OUTPUT)
        if (intent?.action == CANCEL) {
            // The button in the notification gives up the exports that wait, too.
            waiting.clear()
            export?.cancel()
        } else if (input != null && output != null) {
            waiting += input to File(output)
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Exports", NotificationManager.IMPORTANCE_LOW))
            goToForeground()
        }
        if (export == null) export = scope.launch { exportAll() }
        // After a kill, a new start of the service would know nothing of the work.
        return START_NOT_STICKY
    }

    /** Exports one file after the other, also those that are asked for in the meantime. */
    private suspend fun exportAll() {
        try {
            while (true) {
                val (input, output) = waiting.removeFirstOrNull() ?: break
                awake.acquire(LONGEST_MILLIS)
                val message = export(input, output)
                notify(output.path, DONE, notification("${output.name}: $message", isRunning = false))
            }
        } finally {
            if (awake.isHeld) awake.release()
            if (waiting.isNotEmpty() && scope.isActive) {
                // Asked for while a cancel was under way.
                export = scope.launch { exportAll() }
            } else {
                export = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                // The number says which start was the last, so the service lives on when the system has another one on the way.
                stopSelf(lastStart)
            }
        }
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
                    if (percent != shown) notify(null, RUNNING, notification("Exporting", isRunning = true, percent))
                    shown = percent
                },
            )
            if (!unfinished.renameTo(output)) throw IOException("$output cannot be written")
            return "the export is done"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return "the export failed: ${failure.message}"
        } finally {
            unfinished.delete()
        }
    }

    /** The six hours of a day are used up. The system stops an app that is still in the foreground some seconds later. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        notify(null, DONE, notification("The export took too long", isRunning = false))
        waiting.clear()
        export?.cancel()
        // The transcode closes its file first, and the system waits for a few seconds only.
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notify(tag: String?, id: Int, notification: Notification) = getSystemService(NotificationManager::class.java).notify(tag, id, notification)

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
        private const val LONGEST_MILLIS = 6 * 60 * 60 * 1_000L
        private const val CANCEL = "cancel"
        private const val INPUT = "input"
        private const val OUTPUT = "output"

        /** Call it while the app is on the screen: Android refuses the start from the background. A second export waits for the first. */
        fun start(context: Context, input: String, output: File) {
            context.startForegroundService(Intent(context, ExportService::class.java).putExtra(INPUT, input).putExtra(OUTPUT, output.path))
        }
    }
}
