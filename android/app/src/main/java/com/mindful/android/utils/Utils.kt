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
package com.mindful.android.utils

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import org.jetbrains.annotations.Contract
import java.net.URI
import java.util.Locale
import kotlin.math.abs

/**
 * A utility class containing static helper methods for various common tasks such as
 * checking if a service is running, encoding images, parsing JSON strings, and manipulating URLs.
 */
object Utils {
    private const val TAG = "Mindful.Utils"

    /**
     * Checks if a service with the given class name is currently running.
     *
     * @param context          The application context.
     * @param serviceClass The class of the service  (e.g., MindfulAppsTrackerService.class)).
     * @return True if the service is running, false otherwise.
     */
    fun isServiceRunning(context: Context, serviceClass: Class<*>): Boolean {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        for (serviceInfo in activityManager.getRunningServices(Int.MAX_VALUE)) {
            if (serviceInfo.service.className == serviceClass.name) {
                return true
            }
        }

        return false
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun safelyRegisterReceiver(
        context: Context,
        receiver: BroadcastReceiver,
        intentFilter: IntentFilter,
        exported: Boolean = false,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val flag = if (exported) Context.RECEIVER_EXPORTED
            else Context.RECEIVER_NOT_EXPORTED
            context.registerReceiver(receiver, intentFilter, flag)
        } else {
            context.registerReceiver(receiver, intentFilter)
        }
    }

    fun vibrateDevice(context: Context, durationMs: Long) {
        val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager =
                context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vibratorManager.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        vibrator.cancel()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(
                VibrationEffect.createOneShot(
                    durationMs,
                    VibrationEffect.DEFAULT_AMPLITUDE
                )
            )
        } else {
            vibrator.vibrate(durationMs)
        }
    }

    /**
     * Formats the total data usage into a human-readable string.
     * Example: 12.35 GB
     *
     * @param totalMBs The total data usage in megabytes (MB).
     * @return A string representing the formatted data usage.
     */
    @Contract(pure = true)
    fun formatDataMBs(totalMBs: Int): String {
        val totalMBsAbs = abs(totalMBs)

        if (totalMBsAbs >= 1024) {
            val gbs = totalMBsAbs / 1024f
            val formattedGBs = String.format(Locale.getDefault(), "%.2f", gbs)
            return "${formattedGBs}gb"
        } else {
            return "${totalMBsAbs}mb"
        }
    }


    /**
     * Ensures the given URL uses the HTTPS protocol.
     *
     *
     * If the URL starts with "https://", it is returned unchanged. If it starts with
     * "http://", the protocol is changed to "https://". If no protocol is present,
     * "https://" is added.
     *
     * @param url The URL to validate (must not be null).
     * @return A URL that starts with "https://".
     */
    fun validateHttpsProtocol(url: String): String {
        return if (url.startsWith("https://")) url else if (url.startsWith("http://")) url.replace(
            "http://",
            "https://"
        ) else ("https://$url")
    }

    /**
     * Parses and normalizes the host name from a URL string.
     * Lowercases and strips leading `www.`, `m.`, and `mobile.` prefixes.
     *
     * @param url The URL string to parse.
     * @return The normalized host name extracted from the URL.
     */
    fun parseHostNameFromUrl(url: String): String? {
        val trimmed = url.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return null

        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }

        // First try using URI class for proper URL parsing
        runCatching { URI(withScheme).host }
            .onSuccess { host ->
                host?.let { originalHost ->
                    return normalizeHost(originalHost)
                }
            }
            .onFailure { e ->
                Log.w(
                    TAG,
                    "parseHostNameFromUrl: Cannot parse url using URI method, trying fallback",
                    e
                )
            }

        // Fallback manual parsing
        val stripped = trimmed
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore(':')
        return normalizeHost(stripped).takeIf { it.isNotEmpty() }
    }

    /**
     * Normalizes a hostname by lowercasing and stripping common subdomain prefixes.
     */
    fun normalizeHost(rawHost: String): String {
        var host = rawHost.trim().lowercase(Locale.ROOT).trimEnd('.')
        var changed = true
        while (changed) {
            changed = false
            when {
                host.startsWith("www.") -> {
                    host = host.removePrefix("www.")
                    changed = true
                }
                host.startsWith("mobile.") -> {
                    host = host.removePrefix("mobile.")
                    changed = true
                }
                host.startsWith("m.") -> {
                    host = host.removePrefix("m.")
                    changed = true
                }
            }
        }
        return host
    }

    /**
     * Returns true if [host] matches any entry in [hosts] either exactly or as a subdomain.
     */
    fun isHostMatched(host: String, hosts: Collection<String>): Boolean {
        val normalizedHost = normalizeHost(host)
        if (normalizedHost.isEmpty()) return false
        for (entry in hosts) {
            val normalizedEntry = normalizeHost(entry)
            if (normalizedEntry.isEmpty()) continue
            if (normalizedHost == normalizedEntry || normalizedHost.endsWith(".$normalizedEntry")) {
                return true
            }
        }
        return false
    }
}
