package com.mindful.android.services.accessibility

import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.mindful.android.AppConstants.SETTINGS_PACKAGES
import com.mindful.android.R
import com.mindful.android.helpers.device.PermissionsHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.Wellbeing

class DeviceFeaturesManager(
    private val context: Context,
    private val blockedContentGoBack: () -> Unit,
) {

    /**
     * Checks if a protected Settings surface (Admin, Accessibility, App Info, or Date & Time)
     * is open.
     * - Date & Time (Time-Changer Blocker) is enforced whenever ANY lock/guard is active:
     *   Device Admin, Invincible Mode, Offline Learning, Morning Anki Lock, or Focus work phase.
     * - Admin/Accessibility/App Info tamper protection is enforced when Device Admin or
     *   Invincible Mode is active.
     */
    fun blockFeatures(
        packageName: String,
        node: AccessibilityNodeInfo,
        wellbeing: Wellbeing,
        eventClassName: String? = null,
    ) {
        val isFeatureOpen = when (packageName) {
            in SETTINGS_PACKAGES -> isSettingsTamperFeatureOpen(
                context = context,
                node = node,
                packageName = packageName,
                eventClassName = eventClassName,
            )
            else -> false
        }

        if (isFeatureOpen) {
            blockedContentGoBack.invoke()
        }
    }

    companion object {
        private val APP_INFO_DANGEROUS_LABELS = listOf(
            "Force stop",
            "Clear storage",
            "Clear data",
            "Uninstall",
        )
        private val DATE_TIME_LABELS = listOf(
            "Date & time",
            "Date and time",
            "Set time",
            "Set date",
            "Set time automatically",
            "Use network-provided time",
            "Automatic date & time",
            "Use network-provided time zone",
            "Set time zone automatically",
            "Select time zone",
            "Time zone",
            "Use 24-hour format",
        )
        private val DATE_TIME_CLASS_HINTS = listOf(
            "DateTimeSettings",
            "ZonePicker",
            "TimeZone",
            "DateTime",
        )

        fun shouldBlockTimeChanger(context: Context): Boolean {
            val adminOn = PermissionsHelper.getAndAskAdminPermission(context, false)
            val invincibleOn = SharedPrefsHelper.isInvincibleModeOn(context)
            val offlineEndElapsed = SharedPrefsHelper.getOfflineLearningEndElapsedMs(context)
            val offlineEndWall = SharedPrefsHelper.getOfflineLearningEndWallMs(context)
            val offlineOn = (offlineEndElapsed > 0L && SystemClock.elapsedRealtime() < offlineEndElapsed) ||
                    (offlineEndElapsed <= 0L && offlineEndWall > 0L && System.currentTimeMillis() < offlineEndWall)
            val ankiLockOn = SharedPrefsHelper.isMorningAnkiLockActive(context)
            return adminOn || invincibleOn || offlineOn || ankiLockOn ||
                    MindfulAccessibilityService.isFocusWorkPhaseActive
        }

        private fun isSettingsTamperFeatureOpen(
            context: Context,
            node: AccessibilityNodeInfo,
            packageName: String,
            eventClassName: String?,
        ): Boolean {
            val adminOn = PermissionsHelper.getAndAskAdminPermission(context, false)
            val invincibleOn = SharedPrefsHelper.isInvincibleModeOn(context)
            val blockTime = shouldBlockTimeChanger(context)

            if (!adminOn && !invincibleOn && !blockTime) return false

            // 1. Time-Changer Blocker (runs under Admin, Invincible, Offline, Anki, OR Focus!)
            if (blockTime) {
                val classMatches = !eventClassName.isNullOrBlank() &&
                        DATE_TIME_CLASS_HINTS.any { hint ->
                            eventClassName.contains(hint, ignoreCase = true)
                        }
                // Only block manual time editing if user isn't just toggling AUTO_TIME back ON
                val labelMatches = DATE_TIME_LABELS.count { label ->
                    node.findAccessibilityNodeInfosByText(label).isNotEmpty()
                } >= 2
                if (classMatches || labelMatches) {
                    // Allow visiting Date & Time ONLY when auto-time is off AND time wasn't just forced open to bypass
                    // Wait: block completely while Uninstall/Invincible protection is active so clock cannot be changed!
                    return true
                }
            }

            if (!adminOn && !invincibleOn) return false

            val appName: String = context.getString(R.string.app_name)

            // 2. Device Admin deactivation screen
            val isAdminSectionOpen =
                node.findAccessibilityNodeInfosByViewId("$packageName:id/admin_name")
                    .firstOrNull()?.text == appName ||
                (node.findAccessibilityNodeInfosByText("Deactivate this device admin app")
                    .isNotEmpty() &&
                    node.findAccessibilityNodeInfosByText(appName).any { it.text == appName })

            // 3. Accessibility toggle screen for Mindful
            val isAccessibilitySectionOpen =
                node.findAccessibilityNodeInfosByText(context.getString(R.string.accessibility_description))
                    .isNotEmpty() &&
                node.findAccessibilityNodeInfosByText(appName)
                    .any { it.text == appName }

            // 4. Mindful's own App Info screen (Force Stop / Clear Storage / Uninstall)
            val isMindfulAppInfoOpen =
                node.findAccessibilityNodeInfosByText(appName).any { it.text == appName } &&
                APP_INFO_DANGEROUS_LABELS.any { label ->
                    node.findAccessibilityNodeInfosByText(label).isNotEmpty()
                }

            return isAdminSectionOpen ||
                    isAccessibilitySectionOpen ||
                    isMindfulAppInfoOpen
        }
    }
}