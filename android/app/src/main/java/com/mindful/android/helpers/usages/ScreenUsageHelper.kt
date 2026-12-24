/*
 *
 *  *
 *  *  * Copyright (c) 2024 Mindful (https://github.com/akaMrNagar/Mindful)
 *  *  * Author : Pawan Nagar (https://github.com/akaMrNagar)
 *  *  *
 *  *  * This source code is licensed under the GPL-2.0 license license found in the
 *  *  * LICENSE file in the root directory of this source tree.
 *  *
 *
 */
package com.mindful.android.helpers.usages

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import java.util.Calendar

/**
 * ScreenUsageHelper provides utility methods for gathering and calculating screen usage statistics
 * for Android applications. It interacts with the UsageStatsManager to query and process usage data.
 */
object ScreenUsageHelper {
    /**
     * Fetches screen usage statistics for a specified time interval using usage events.
     * If the target package is not null then this method will fetch usage for that app only
     * otherwise for all device apps.
     *
     * @param usageStatsManager The UsageStatsManager used to query screen usage data.
     * @param start             The start time of the interval in milliseconds.
     * @param end               The end time of the interval in milliseconds.
     * @return A map with package names as keys and their corresponding screen usage time in seconds as values.
     */
    fun fetchUsageForInterval(
        usageStatsManager: UsageStatsManager,
        start: Long,
        end: Long,
    ): Map<String, Long> = fetchUsageMillisForInterval(usageStatsManager, start, end)
        .mapValues { (_, millis) -> millis / 1000L }
        .filterValues { it > 0L }

    /** Keep millisecond precision for live hourly enforcement. */
    fun fetchUsageMillisForInterval(
        usageStatsManager: UsageStatsManager,
        start: Long,
        end: Long,
    ): Map<String, Long> {
        val intervals = mutableMapOf<String, MutableList<Pair<Long, Long>>>()
        val resumedPackages = mutableMapOf<String, String>()
        val countingSince = mutableMapOf<String, Long>()
        var screenInteractive = true
        var keyguardVisible = false
        fun addInterval(packageName: String, resumed: Long, stopped: Long) {
            val from = maxOf(start, resumed)
            val until = minOf(end, stopped)
            if (until > from) intervals.getOrPut(packageName) { mutableListOf() }.add(from to until)
        }
        fun stopCounting(timestamp: Long) {
            countingSince.forEach { (key, resumed) ->
                resumedPackages[key]?.let { addInterval(it, resumed, timestamp) }
            }
            countingSince.clear()
        }
        fun resumeCounting(timestamp: Long) {
            if (screenInteractive && !keyguardVisible) {
                resumedPackages.keys.forEach { countingSince.getOrPut(it) { timestamp } }
            }
        }
        runCatching {
            // Load 3 hour earlier events for granularity
            val usageEvents = usageStatsManager.queryEvents(start - (3 * 60 * 60 * 1000), end)

            while (usageEvents.hasNextEvent()) {
                // Never move this outside the while loop otherwise the usage will be 0
                val event = UsageEvents.Event()
                usageEvents.getNextEvent(event)

                val currentTimeStamp = event.timeStamp
                // Some OEMs keep the foreground Activity resumed while the screen
                // is off or the keyguard is showing. Don't charge that idle time.
                when (event.eventType) {
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                        screenInteractive = false
                        stopCounting(currentTimeStamp)
                        continue
                    }
                    UsageEvents.Event.SCREEN_INTERACTIVE -> {
                        screenInteractive = true
                        resumeCounting(currentTimeStamp)
                        continue
                    }
                    UsageEvents.Event.KEYGUARD_SHOWN -> {
                        keyguardVisible = true
                        stopCounting(currentTimeStamp)
                        continue
                    }
                    UsageEvents.Event.KEYGUARD_HIDDEN -> {
                        keyguardVisible = false
                        resumeCounting(currentTimeStamp)
                        continue
                    }
                    UsageEvents.Event.DEVICE_SHUTDOWN -> {
                        stopCounting(currentTimeStamp)
                        resumedPackages.clear()
                        keyguardVisible = false
                        screenInteractive = true
                        continue
                    }
                }
                val packageName = event.packageName ?: continue
                val eventKey = "$packageName/${event.className}"

                when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> {
                        resumedPackages[eventKey] = packageName
                        if (screenInteractive && !keyguardVisible) countingSince.getOrPut(eventKey) { currentTimeStamp }
                    }
                    UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                        // If any resume event for the key
                        countingSince.remove(eventKey)?.let { addInterval(packageName, it, currentTimeStamp) }
                        resumedPackages.remove(eventKey)
                    }

                    else -> {}
                }
            }
        }.onFailure { android.util.Log.w("Mindful.ScreenUsage", "Usage event query failed", it) }

        // Multiple apps can remain resumed in split-screen; count each one, and
        // merge overlapping activities of the same package to avoid double charging.
        stopCounting(end)

        return intervals
            .mapValues { (_, ranges) ->
                var total = 0L
                var coveredUntil = start
                ranges.sortedBy { it.first }.forEach { (from, until) ->
                    total += (until - maxOf(from, coveredUntil)).coerceAtLeast(0L)
                    coveredUntil = maxOf(coveredUntil, until)
                }
                total
            }
            .filterValues { it > 0L }       // Only keep entries with usage
    }

    /**
     * Fetches the screen usage time of a all installed application for the current day until now using usage events.
     *
     * @param usageStatsManager The UsageStatsManager used to query screen usage data.
     * @return The total screen usage time of the specified application in seconds.
     */
    fun fetchAppUsageTodayTillNow(usageStatsManager: UsageStatsManager): Map<String, Long> {
        val midNightCal = Calendar.getInstance()
        midNightCal[Calendar.HOUR_OF_DAY] = 0
        midNightCal[Calendar.MINUTE] = 0
        midNightCal[Calendar.SECOND] = 0
        midNightCal[Calendar.MILLISECOND] = 0

        val start = midNightCal.timeInMillis
        val end = System.currentTimeMillis()
        return fetchUsageForInterval(usageStatsManager, start, end)
    }
}
