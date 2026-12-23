package com.mindful.android.services.accessibility

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import com.mindful.android.AppConstants.SETTINGS_PACKAGES
import com.mindful.android.R
import com.mindful.android.helpers.device.PermissionsHelper
import com.mindful.android.models.Wellbeing

class DeviceFeaturesManager(
    private val context: Context,
    private val blockedContentGoBack: () -> Unit,
) {

    /**
     * Checks if a protected Settings surface (Admin, Accessibility, App Info, or Date & Time)
     * is open while Device Admin tamper protection is enabled.
     */
    fun blockFeatures(
        packageName: String,
        node: AccessibilityNodeInfo,
        wellbeing: Wellbeing,
    ) {
        val isFeatureOpen = when (packageName) {
            in SETTINGS_PACKAGES -> isSettingsTamperFeatureOpen(context, node, packageName)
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
            "Use network-provided time",
            "Automatic date & time",
        )

        /**
         * Checks if Device Settings features (Admin, Accessibility, Mindful App Info,
         * or Date & Time) are open while Device Admin is active.
         */
        private fun isSettingsTamperFeatureOpen(
            context: Context,
            node: AccessibilityNodeInfo,
            packageName: String,
        ): Boolean {
            if (!PermissionsHelper.getAndAskAdminPermission(context, false)) return false

            val appName: String = context.getString(R.string.app_name)

            // 1. Device Admin deactivation screen
            val isAdminSectionOpen =
                node.findAccessibilityNodeInfosByViewId("$packageName:id/admin_name")
                    .firstOrNull()?.text == appName ||
                (node.findAccessibilityNodeInfosByText("Deactivate this device admin app")
                    .isNotEmpty() &&
                    node.findAccessibilityNodeInfosByText(appName).any { it.text == appName })

            // 2. Accessibility toggle screen for Mindful
            val isAccessibilitySectionOpen =
                node.findAccessibilityNodeInfosByText(context.getString(R.string.accessibility_description))
                    .isNotEmpty() &&
                node.findAccessibilityNodeInfosByText(appName)
                    .any { it.text == appName }

            // 3. Mindful's own App Info screen (Force Stop / Clear Storage / Uninstall)
            val isMindfulAppInfoOpen =
                node.findAccessibilityNodeInfosByText(appName).any { it.text == appName } &&
                APP_INFO_DANGEROUS_LABELS.any { label ->
                    node.findAccessibilityNodeInfosByText(label).isNotEmpty()
                }

            // 4. Date & Time settings screen (prevents clock-tampering bypass)
            val isDateTimeSettingsOpen =
                DATE_TIME_LABELS.count { label ->
                    node.findAccessibilityNodeInfosByText(label).isNotEmpty()
                } >= 2

            return isAdminSectionOpen ||
                    isAccessibilitySectionOpen ||
                    isMindfulAppInfoOpen ||
                    isDateTimeSettingsOpen
        }
    }
}