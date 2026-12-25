# Finish an export in the background

An export takes minutes, and people leave the app in the meantime. Android then takes the processor time away from the app, and iOS stops it after some seconds, unless the app says that a long piece of work goes on. Both systems have a way for that, and both want the user to see the progress.

Nobody has run the code on this page on a phone yet. It compiles, and [#571](https://github.com/yuroyami/KiteFFmpeg/issues/571) stays open for the test. Whether the hardware encoders of each phone go on behind another app is part of that test.

## Android: a foreground service

Android 15 has a type of foreground service that is made for the conversion of media, `mediaProcessing`. Older versions take `dataSync` in its place. The manifest names both, and the permissions for them:

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<application>
    <service
        android:name=".ExportService"
        android:exported="false"
        android:foregroundServiceType="mediaProcessing|dataSync" />
</application>
```

The service shows a notification with the progress and a button that cancels. The imports are in [`ExportService.kt`](https://github.com/yuroyami/KiteFFmpeg/blob/main/kiteffmpeg-android-check/src/ExportService.kt), which the CI compiles:

<!-- not compiled: a part of kiteffmpeg-android-check/src/ExportService.kt -->

```kotlin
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
```

Start it with `ExportService.start(context, input, output)` while the app is on the screen, because Android refuses the start from the background. Ask for `POST_NOTIFICATIONS` first: from Android 13 on, the notification stays hidden without it, and the export runs all the same. The paths have to be files that the app can open itself. A `content://` address needs [a byte source of your own](decoding.md#opening-bytes-from-your-own-code).

An app that targets Android 15 or later gets six hours of `mediaProcessing` in a day, counted for all of its services together, and again from zero when the user opens the app. Then `onTimeout` runs, and the service has some seconds to stop.

## iOS: a continued processing task

iOS 26 has `BGContinuedProcessingTask` for work that began on the screen. The system shows its progress in a Live Activity, where the user can stop it. List its identifier in `Info.plist`:

```xml
<key>BGTaskSchedulerPermittedIdentifiers</key>
<array>
    <string>com.example.app.export</string>
</array>
```

This is the Kotlin side, for the iOS source set of your app:

<!-- not compiled: for iOS only -->

```kotlin
import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.BackgroundTasks.BGContinuedProcessingTask
import platform.BackgroundTasks.BGContinuedProcessingTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSFileManager

@OptIn(ExperimentalForeignApi::class)
object Exports {
    // Your bundle identifier stands in front. Info.plist lists it under BGTaskSchedulerPermittedIdentifiers.
    private const val TASK = "com.example.app.export"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var next: Pair<String, String>? = null

    /** Call it once, before the app has finished launching. */
    fun register() {
        BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(TASK, usingQueue = null) { task ->
            val files = next
            if (task is BGContinuedProcessingTask && files != null) run(task, files.first, files.second)
            else task?.setTaskCompletedWithSuccess(false)
        }
    }

    /** Call it when the user taps on the export, while the app is on the screen. False when iOS refuses. */
    fun start(input: String, output: String): Boolean {
        next = input to output
        val request = BGContinuedProcessingTaskRequest(TASK, title = "Exporting", subtitle = "Your film")
        return BGTaskScheduler.sharedScheduler.submitTaskRequest(request, error = null)
    }

    private fun run(task: BGContinuedProcessingTask, input: String, output: String) {
        val files = NSFileManager.defaultManager
        val unfinished = output.substringBeforeLast('/') + "/unfinished-" + output.substringAfterLast('/')
        task.progress.totalUnitCount = 1_000
        val export = scope.launch {
            var isDone = false
            try {
                Transcoder.transcode(
                    input = input,
                    output = unfinished,
                    spec = VideoEncoderSpec(CodecId.H264),
                    audioSpec = AudioEncoderSpec(CodecId.Aac),
                    onProgress = { task.progress.completedUnitCount = ((it.fraction ?: 0.0) * 1_000).toLong() },
                )
                files.removeItemAtPath(output, error = null)
                isDone = files.moveItemAtPath(unfinished, toPath = output, error = null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                println("The export failed: $failure")
            } finally {
                files.removeItemAtPath(unfinished, error = null)
                task.setTaskCompletedWithSuccess(isDone)
            }
        }
        // The user stopped it, or the system needs what it takes.
        task.expirationHandler = { export.cancel() }
    }
}
```

Call `Exports.register()` while the app launches and `Exports.start(input, output)` from the button. Report the progress as it is, as this code does, because iOS stops the tasks that seem to stand still first. When the user closes the app in the app switcher, iOS ends it without a word to the task.

Older versions of iOS have nothing for minutes of work. `UIApplication.beginBackgroundTaskWithExpirationHandler` gives an app a short time to finish, too little for most exports, and iOS ends the app when it does not call `endBackgroundTask` before that time is over. Keep the app on the screen there: set `UIApplication.idleTimerDisabled` to true during the export, and tell the user to stay. Use the class above on iOS 26 and later only.

## The half written file

Both examples write to a file whose name starts with `unfinished-`, and give it its real name once it is whole. A file with the real name is therefore always complete.

- After a **cancel**, a **time limit** or the button of the system, the coroutine is cancelled. `transcode` closes its file, which is then valid and short, and the example deletes it. See [Threads and cancellation](transcoding.md#threads-and-cancellation).
- After a **kill**, no code runs. The unfinished file stays, and an MP4 among them does not open, because its index comes last. Delete the files whose names start with `unfinished-` when the app starts and no export runs. An export begins from the start again.
- To keep what a killed export wrote, use `MuxOptions(mp4Layout = Mp4Layout.CrashSafe)`, or write Matroska. [A recording that survives a crash](encoding-muxing.md#a-recording-that-survives-a-crash) has the details.
