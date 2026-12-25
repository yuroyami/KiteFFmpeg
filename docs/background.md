# Finish an export in the background

An export takes minutes, and people leave the app in the meantime. Android then takes the processor time away from the app, and iOS stops it after some seconds, unless the app says that a long piece of work goes on. Both systems have a way for that, and both want the user to see the progress.

Nobody has run the code on this page on a phone yet, and [#571](https://github.com/yuroyami/KiteFFmpeg/issues/571) stays open for the test. Whether the hardware encoders of each phone go on behind another app is part of that test.

## Android: a foreground service

Android 15 has a type of foreground service that is made for the conversion of media, `mediaProcessing`. Older versions take `dataSync` in its place. The manifest names both, and the permissions for them:

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.WAKE_LOCK" />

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
```

Start it with `ExportService.start(context, input, output)` while the app is on the screen, because Android refuses the start from the background. Ask for `POST_NOTIFICATIONS` first: from Android 13 on, the notification stays hidden without it, and the export runs all the same. The paths have to be files that the app can open itself. A `content://` address needs [a byte source of your own](decoding.md#opening-bytes-from-your-own-code).

The service takes a wake lock, because a phone with a dark screen and no charger sleeps, also under a foreground service. WorkManager takes one by itself, if you use its `setForeground` in place of a service of your own. A second export waits for the first, and the button cancels both.

`Dispatchers.Main` needs the dependency `kotlinx-coroutines-android`, which AndroidX lifecycle also brings. Google Play asks for a declaration of each type of foreground service that an app uses.

An app that targets Android 15 or later gets six hours of `mediaProcessing` in a day, counted for all of its services together, and again from zero when the user opens the app. Then `onTimeout` runs, and the service has some seconds to stop.

## iOS: a continued processing task

iOS 26 has `BGContinuedProcessingTask` for work that began on the screen. The system shows its progress in a Live Activity, where the user can stop it. The export itself is Kotlin, for the iOS source set of your app:

<!-- not compiled: for iOS only -->

```kotlin
import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.posix.remove
import platform.posix.rename

object Exports {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * Writes [output] under another name first, so that a file with its own name is always whole. [onEnd] gets null for a file that is
     * done, or else what went wrong. Cancel the answer to give the export up. Call it on the main thread.
     */
    fun start(input: String, output: String, onProgress: (Double) -> Unit, onEnd: (String?) -> Unit): Job {
        val unfinished = output.substringBeforeLast('/') + "/unfinished-" + output.substringAfterLast('/')
        var problem: String? = "cancelled"
        // It starts at once, so that onEnd also comes after an early cancel.
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                Transcoder.transcode(
                    input = input,
                    output = unfinished,
                    spec = VideoEncoderSpec(CodecId.H264),
                    audioSpec = AudioEncoderSpec(CodecId.Aac),
                    onProgress = { progress -> onProgress(progress.fraction ?: 0.0) },
                )
                // One step, which also replaces an older file.
                problem = if (rename(unfinished, output) == 0) null else "$output cannot be written"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                problem = failure.message ?: "$failure"
            } finally {
                if (problem != null) remove(unfinished)
                onEnd(problem)
            }
        }
    }
}
```

The task around it has to be Swift. Kotlin/Native links every class of Apple that the code names, so an app whose Kotlin names `BGContinuedProcessingTask` does not even start on iOS 25, whatever version check stands around it. Swift leaves the class out there:

```swift
import BackgroundTasks
import Shared  // The framework of your Kotlin code.

@available(iOS 26, *)
enum BackgroundExport {
    /// Call it when the user taps on the export, while the app is on the screen.
    static func start(input: String, output: String) throws {
        // Every export has a name of its own, so two of them do not replace each other.
        let name = "com.example.app.export.\(UUID().uuidString)"
        BGTaskScheduler.shared.register(forTaskWithIdentifier: name, using: .main) { task in
            guard let task = task as? BGContinuedProcessingTask else { return task.setTaskCompleted(success: false) }
            task.progress.totalUnitCount = 1_000
            let export = Exports.shared.start(
                input: input,
                output: output,
                onProgress: { task.progress.completedUnitCount = Int64($0.doubleValue * 1_000) },
                onEnd: { problem in task.setTaskCompleted(success: problem == nil) }
            )
            // The user stopped it, or the system needs what it takes.
            task.expirationHandler = { DispatchQueue.main.async { export.cancel(cause: nil) } }
        }
        try BGTaskScheduler.shared.submit(BGContinuedProcessingTaskRequest(identifier: name, title: "Exporting", subtitle: "Your film"))
    }
}
```

`Info.plist` allows the names, with your bundle identifier in front:

```xml
<key>BGTaskSchedulerPermittedIdentifiers</key>
<array>
    <string>com.example.app.export.*</string>
</array>
```

The Kotlin part was compiled for `iosArm64`, and the Swift part was not compiled at all. Report the progress as it is, as this code does, because iOS first stops the tasks that seem to stand still. When the user closes the app in the app switcher, iOS ends it without a word to the task. Try it with a locked phone too: developers report that a task pauses there in some versions of iOS 26.

Older versions of iOS have nothing for minutes of work. `UIApplication.beginBackgroundTask` gives an app a short time to finish, too little for most exports, and iOS ends the app when it does not call `endBackgroundTask` before that time is over. Call `Exports.shared.start` yourself there and keep the app on the screen: set `UIApplication.shared.isIdleTimerDisabled` to true during the export, and tell the user to stay.

## The half written file

Both examples write to a file whose name starts with `unfinished-`, and give it its real name once it is whole. A file with the real name is therefore always complete.

- After a **cancel**, a **time limit** or the button of the system, the coroutine is cancelled. `transcode` closes its file, which is then valid and short, and the example deletes it. See [Threads and cancellation](transcoding.md#threads-and-cancellation).
- After a **kill**, no code runs. The unfinished file stays, and an MP4 among them does not open, because its index comes last. Delete the files whose names start with `unfinished-` when a new process starts, in `Application.onCreate` or in `application(_:didFinishLaunchingWithOptions:)`, because no export can run by then. An export begins from the start again.
- To keep what a killed export wrote, use `MuxOptions(mp4Layout = Mp4Layout.CrashSafe)`, or write Matroska. [A recording that survives a crash](encoding-muxing.md#a-recording-that-survives-a-crash) has the details.
