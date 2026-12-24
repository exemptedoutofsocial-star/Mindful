package com.mindful.android.utils.executors

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.TimeUnit

class PreciseCountDownExecutor(
    private val duration: Long,
    private val interval: Long,
    private val timeUnit: TimeUnit,
    private val onTick: ((Long) -> Unit)? = null,
    private val onFinish: (() -> Unit)? = null,
) {
    private class Run(val thread: HandlerThread, val handler: Handler, val startTime: Long)
    @Volatile private var activeRun: Run? = null

    @Synchronized
    fun start() {
        cancel()
        val thread = HandlerThread("PreciseCountDownThread").apply { start() }
        val run = Run(thread, Handler(thread.looper), SystemClock.elapsedRealtime())
        activeRun = run
        scheduleNextTick(run)
    }

    private fun scheduleNextTick(run: Run) {
        if (activeRun !== run) return
        val elapsedMs = SystemClock.elapsedRealtime() - run.startTime
        val remainingMs = (timeUnit.toMillis(duration) - elapsedMs).coerceAtLeast(0L)
        val intervalMs = timeUnit.toMillis(interval).coerceAtLeast(1L)
        // Align to the original deadline rather than accumulating callback delays.
        val delay = minOf(intervalMs - elapsedMs % intervalMs, remainingMs)
        run.handler.postAtTime({
            if (activeRun !== run) return@postAtTime
            try {
                val elapsedTimeMs = SystemClock.elapsedRealtime() - run.startTime
                val elapsedTime = timeUnit.convert(elapsedTimeMs, TimeUnit.MILLISECONDS)
                if (elapsedTime < duration) {
                    onTick?.invoke(elapsedTime)
                    scheduleNextTick(run)
                } else if (detach(run)) {
                    onFinish?.invoke()
                }
            } catch (e: Exception) {
                detach(run)
                Log.e("Mindful.CountDown", "Countdown callback failed", e)
            }
        }, SystemClock.uptimeMillis() + delay)
    }

    @Synchronized
    private fun detach(run: Run): Boolean {
        if (activeRun !== run) return false
        activeRun = null
        run.handler.removeCallbacksAndMessages(null)
        run.thread.quitSafely()
        return true
    }

    @Synchronized
    fun cancel() {
        activeRun?.let { detach(it) }
    }
}
