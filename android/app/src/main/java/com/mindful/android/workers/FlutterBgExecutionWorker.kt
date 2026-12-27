package com.mindful.android.workers

import android.content.Context
import android.util.Log
import androidx.annotation.UiThread
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.mindful.android.FgMethodCallHandler
import com.mindful.android.AppConstants
import com.mindful.android.utils.ThreadUtils
import io.flutter.FlutterInjector
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class FlutterBgExecutionWorker(
    private val context: Context,
    workerParams: WorkerParameters,
) : Worker(context, workerParams) {
    companion object {
        private const val TAG = "Mindful.FlutterBgExecutionWorker"
        const val FLUTTER_TASK_ID = "com.mindful.android.flutterTaskId"
    }

    private var flutterEngine: FlutterEngine? = null
    private var fgHandler: FgMethodCallHandler? = null
    private val latch = CountDownLatch(1)
    private val finished = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var successful = false

    override fun doWork(): Result {
        val taskId = inputData.getString(FLUTTER_TASK_ID) ?: return Result.failure()
        ThreadUtils.runOnMainThread {
            if (!finished.get() && !isStopped) {
                try {
                    startEngineAndExecuteTask(taskId)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start background task $taskId", e)
                    finish(false)
                }
            }
        }
        return try {
            if (!latch.await(5, TimeUnit.MINUTES)) {
                Log.e(TAG, "Timed out waiting for $taskId")
                finish(false)
                Result.failure()
            } else if (successful) Result.success() else Result.failure()
        } catch (e: InterruptedException) {
            finish(false)
            Thread.currentThread().interrupt()
            Result.failure()
        }
    }

    /**
     * Starts flutter dart vm in background and execute the task with the give [taskId].
     *
     * @param taskId        The name of the method which will be invoked on the flutter side
     *                      on the background method channel
     */
    @UiThread
    private fun startEngineAndExecuteTask(taskId: String) {
        // Initialize FlutterEngine
        flutterEngine = FlutterEngine(context)

        flutterEngine?.let { engine ->

            // Initialize dart VM
            engine.dartExecutor.executeDartEntrypoint(
                DartExecutor.DartEntrypoint(
                    FlutterInjector.instance().flutterLoader().findAppBundlePath(),
                    "initBgExecutorService"
                )
            )

            // Set up MethodChannels to communicate with Dart
            val fgChannel =
                MethodChannel(
                    engine.dartExecutor.binaryMessenger,
                    AppConstants.FLUTTER_METHOD_CHANNEL_FG
                )
            fgHandler = FgMethodCallHandler(context)
            fgChannel.setMethodCallHandler(fgHandler)


            val bgChannel =
                MethodChannel(
                    engine.dartExecutor.binaryMessenger,
                    AppConstants.FLUTTER_METHOD_CHANNEL_BG
                )
            // Dart replies only once all writes and database cleanup have finished.
            bgChannel.invokeMethod(taskId, null, object : MethodChannel.Result {
                override fun success(result: Any?) = finish(true)
                override fun error(code: String, message: String?, details: Any?) {
                    Log.e(TAG, "Background task $taskId failed ($code)")
                    finish(false)
                }
                override fun notImplemented() = finish(false)
            })
        }
    }

    private fun finish(ok: Boolean) {
        if (!finished.compareAndSet(false, true)) return
        successful = ok
        ThreadUtils.runOnMainThread {
            try {
                fgHandler?.dispose()
            } finally {
                fgHandler = null
                flutterEngine?.destroy()
                flutterEngine = null
            }
        }
        latch.countDown()
    }

    override fun onStopped() {
        finish(false)
        super.onStopped()
    }
}
