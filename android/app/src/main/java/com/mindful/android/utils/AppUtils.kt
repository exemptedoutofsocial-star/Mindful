package com.mindful.android.utils

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.Log
import com.mindful.android.MainActivity
import java.io.ByteArrayOutputStream

object AppUtils {

    private val RAW_PACKAGE_REGEX = Regex("^[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+){2,}$")

    /**
     * Returns true if [label] looks like a raw Android package identifier (e.g. `com.foo.bar`)
     * rather than a human-readable app name.
     */
    fun isRawPackageName(label: String): Boolean {
        val trimmed = label.trim()
        return trimmed.isEmpty() || RAW_PACKAGE_REGEX.matches(trimmed) ||
            trimmed.startsWith("com.") || trimmed.contains(".com.")
    }

    /**
     * Creates a intent for Mindful with the provided URI.
     *
     * @param context          The application context.
     * @param uriString          The string representation of URI.
     * @return The intent targeting [MainActivity].
     */
    fun getIntentForMindfulUri(
        context: Context,
        uriString: String = "com.mindful.android://open/home",
    ): Intent {
        return Intent(
            Intent.ACTION_VIEW,
            Uri.parse(uriString),
            context.applicationContext,
            MainActivity::class.java
        ).apply {
            `package` = context.packageName
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
    }

    /**
     * Launches an Activity reliably even from a foreground Service / overlay window on
     * Android 10–16 and strict OEM ROMs (MIUI/HyperOS/ColorOS/OneUI).
     */
    fun launchActivitySafely(context: Context, intent: Intent): Boolean {
        val appContext = context.applicationContext
        val safeIntent = Intent(intent).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            val requestCode = (safeIntent.component?.className ?: safeIntent.dataString ?: safeIntent.`package` ?: "launch").hashCode()
            val pendingIntent = PendingIntent.getActivity(
                appContext,
                requestCode,
                safeIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val options = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                pendingIntent.send(options.toBundle())
            } else {
                pendingIntent.send()
            }
            true
        }.getOrElse { piErr ->
            Log.w("Mindful.AppUtils", "PendingIntent launch failed, falling back to startActivity", piErr)
            runCatching {
                appContext.startActivity(safeIntent)
                true
            }.getOrElse { err ->
                Log.e("Mindful.AppUtils", "Failed to launch activity: $safeIntent", err)
                false
            }
        }
    }

    /**
     * Creates a pending intent for Mindful with the provided URI.
     *
     * @param context          The application context.
     * @param uriString          The string representation of URI.
     * @return The pending intent.
     */
    fun getPendingIntentForMindfulUri(
        context: Context,
        uriString: String = "com.mindful.android://open/home",
    ): PendingIntent {

        return PendingIntent.getActivity(
            context.applicationContext,
            uriString.hashCode(),
            getIntentForMindfulUri(context, uriString),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }


    /**
     * Get the current app version.
     *
     * @param context The context from which the method is called
     * @return The app version as a string
     */
    fun getAppVersion(context: Context): String {
        try {
            val packageManager = context.packageManager
            val packageName = context.packageName
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                packageInfo.versionCode
            }

            val sb = StringBuilder()
            sb.append("v")
            sb.append(packageInfo.versionName)
            if (packageName.contains(".debug")) sb.append("-debug")
            sb.append("+")
            sb.append(versionCode)

            return sb.toString()
        } catch (e: Exception) {
            return "unknown"
        }
    }

    /**
     * Resolve the device information and  returns it
     *
     * @return Map containing Manufacturer, Model, Android Version, SDK Version and Mindful version.
     */
    fun getDeviceInfoMap(context: Context): Map<String, Any> {
        val infoMap = HashMap<String, Any>()
        infoMap["manufacturer"] = Build.MANUFACTURER
        infoMap["model"] = Build.MODEL
        infoMap["androidVersion"] = Build.VERSION.RELEASE
        infoMap["sdkVersion"] = Build.VERSION.SDK_INT
        infoMap["mindfulVersion"] = getAppVersion(context)
        return infoMap
    }


    /**
     * Encodes a Drawable (app icon) to a Base64 string.
     *
     * @param iconData The Drawable to encode.
     * @return The Base64 encoded string representing the app icon.
     */
    private fun encodeToBase64(iconData: Drawable): String {
        val byteArrayOS = ByteArrayOutputStream()
        val image = Bitmap.createBitmap(
            iconData.intrinsicWidth,
            iconData.intrinsicHeight,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(image)
        iconData.setBounds(0, 0, canvas.width, canvas.height)
        iconData.draw(canvas)
        image.compress(Bitmap.CompressFormat.PNG, 100, byteArrayOS)
        return Base64.encodeToString(byteArrayOS.toByteArray(), Base64.NO_WRAP)
    }

    /**
     * Encodes and returns the Base64 representation of an app icon.
     *
     * @param icon The app icon as a Drawable.
     * @return The Base64 encoded string of the app icon.
     */
    fun getEncodedAppIcon(icon: Drawable): String {
        var appIcon = ""
        try {
            appIcon = encodeToBase64(icon)
        } catch (e: Exception) {
            Log.e("Mindful.AppUtils", "getEncodedAppIcon: Cannot parse app icon from memory", e)
        }
        return appIcon
    }
}