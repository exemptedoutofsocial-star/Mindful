package com.mindful.android.services.accessibility

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import com.mindful.android.AppConstants.INSTALLER_PACKAGES
import com.mindful.android.AppConstants.PERMISSION_CONTROLLER_PACKAGES
import com.mindful.android.AppConstants.SETTINGS_PACKAGES
import com.mindful.android.AppConstants.TAMPER_PROTECTED_PACKAGES
import com.mindful.android.R
import com.mindful.android.helpers.device.PermissionsHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.Wellbeing

class DeviceFeaturesManager(
    private val context: Context,
    private val blockedContentGoBack: (customMessage: String?) -> Unit,
) {

    /**
     * Enforces tamper & permissions protection across Settings, Package Installers, and
     * Permission Controllers:
     * - Date & Time (Time-Changer Blocker): blocked during Admin, Invincible, Offline, Anki Lock, or Focus.
     * - Uninstall dialog, App Info (Force stop / Clear data / Uninstall), Permission Controller,
     *   Accessibility toggle, Device Admin deactivation, and Special App Access revocations:
     *   blocked whenever Device Admin OR Invincible Mode is active (while still allowing
     *   activation dialogs when a permission is NOT yet granted!).
     */
    fun blockFeatures(
        packageName: String,
        node: AccessibilityNodeInfo,
        wellbeing: Wellbeing,
        eventClassName: String? = null,
    ) {
        if (packageName !in TAMPER_PROTECTED_PACKAGES) return
        val blockReason = detectTamperBlockReason(
            context = context,
            node = node,
            packageName = packageName,
            eventClassName = eventClassName,
        )
        if (blockReason != null) {
            blockedContentGoBack.invoke(blockReason)
        }
    }

    companion object {
        private val APP_INFO_DANGEROUS_LABELS = listOf(
            "Force stop",
            "Clear storage",
            "Clear data",
            "Clear all data",
            "Uninstall",
            "Uninstall updates",
            "Disable",
            "App permissions",
            "Other permissions",
        )
        private val UNINSTALL_DIALOG_LABELS = listOf(
            "uninstall",
            "delete app",
            "remove app",
            "do you want to uninstall",
        )
        private val DATE_TIME_LABELS = listOf(
            "Date & time",
            "Date and time",
            "Set time",
            "Set date",
            "Set time automatically",
            "Use network-provided time",
            "Automatic date & time",
            "Automatic time",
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
        private val ACCESSIBILITY_CLASS_HINTS = listOf(
            "Accessibility",
            "InstalledService",
            "ToggleAccessibilityService",
        )
        private val SPECIAL_ACCESS_CLASS_HINTS = listOf(
            "NotificationAccess",
            "NotificationListener",
            "UsageAccess",
            "DrawOverlay",
            "ManageOverlay",
            "AppDrawOverlay",
            "BatteryOptimization",
            "PowerUsage",
            "AppMemory",
            "AutoStart",
        )
        private val SPECIAL_ACCESS_LABELS = listOf(
            "Allow notification access",
            "Notification access",
            "Permit usage access",
            "Usage access",
            "Allow display over other apps",
            "Display over other apps",
            "Appear on top",
            "Battery saver",
            "Restrict background",
            "Autostart",
            "Background autostart",
        )

        fun shouldBlockTimeChanger(context: Context): Boolean {
            val adminOn = PermissionsHelper.getAndAskAdminPermission(context, false)
            val invincibleOn = SharedPrefsHelper.isInvincibleModeOn(context)
            val offlineOn = SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L
            val ankiLockOn = SharedPrefsHelper.isMorningAnkiLockActive(context)
            return adminOn || invincibleOn || offlineOn || ankiLockOn ||
                MindfulAccessibilityService.isFocusWorkPhaseActive
        }

        private fun hasText(node: AccessibilityNodeInfo, text: String): Boolean =
            runCatching { node.findAccessibilityNodeInfosByText(text).isNotEmpty() }
                .getOrDefault(false)

        private fun mentionsMindful(node: AccessibilityNodeInfo, appName: String): Boolean {
            val matches = runCatching { node.findAccessibilityNodeInfosByText(appName) }
                .getOrDefault(emptyList())
            if (matches.any { it.text?.toString()?.equals(appName, ignoreCase = true) == true }) {
                return true
            }
            if (matches.any {
                    val t = it.text?.toString().orEmpty()
                    t.contains(appName, ignoreCase = true) && t.length <= appName.length + 28
                }
            ) {
                return true
            }
            return hasText(node, "com.mindful.android")
        }

        private fun isMindfulPermissionScreen(
            node: AccessibilityNodeInfo,
            appName: String,
            eventClassName: String?,
        ): Boolean {
            val cls = eventClassName.orEmpty()
            val mentions = mentionsMindful(node, appName)
            if (!mentions) return false
            val classHit = SPECIAL_ACCESS_CLASS_HINTS.any { cls.contains(it, ignoreCase = true) }
            val labelHit = SPECIAL_ACCESS_LABELS.any { hasText(node, it) }
            val permissionControllerUi = hasText(node, "App permissions") ||
                hasText(node, "Don't allow") ||
                hasText(node, "Remove permissions") ||
                hasText(node, "Pause app activity if unused") ||
                hasText(node, "Revoke")
            return classHit || labelHit || permissionControllerUi
        }

        private fun detectTamperBlockReason(
            context: Context,
            node: AccessibilityNodeInfo,
            packageName: String,
            eventClassName: String?,
        ): String? {
            val adminOn = PermissionsHelper.getAndAskAdminPermission(context, false)
            val invincibleOn = SharedPrefsHelper.isInvincibleModeOn(context)
            val invincibleRestricting = SharedPrefsHelper.isInvincibleModeRestrictingNow(context)
            val uninstallAllowedNow = SharedPrefsHelper.isUninstallWindowAllowedNow(context)
            val blockTime = shouldBlockTimeChanger(context)

            if (!adminOn && !invincibleOn && !blockTime) return null

            val appName: String = context.getString(R.string.app_name)
            val hasMindful = mentionsMindful(node, appName)

            // 1. Standalone Uninstall Dialog (stock, Google, HyperOS/MIUI, Samsung Package Installer)
            if (packageName in INSTALLER_PACKAGES) {
                if ((adminOn || invincibleRestricting) && !uninstallAllowedNow && hasMindful) {
                    val isUninstallPrompt = UNINSTALL_DIALOG_LABELS.any { hasText(node, it) }
                    if (isUninstallPrompt) {
                        return "Uninstall is locked by Invincible Mode / Tamper Protection."
                    }
                }
                return null
            }

            // 2. Runtime Permission Controller (Android / Google / HyperOS LBE Security)
            if (packageName in PERMISSION_CONTROLLER_PACKAGES) {
                if ((adminOn || invincibleRestricting) && hasMindful) {
                    val isModifyingExisting = hasText(node, "Don't allow") ||
                        hasText(node, "Deny") ||
                        hasText(node, "Remove permissions") ||
                        hasText(node, "App permissions") ||
                        hasText(node, "Pause app activity if unused")
                    if (isModifyingExisting) {
                        return "Mindful permissions cannot be revoked during Invincible Mode."
                    }
                }
                return null
            }

            if (packageName !in SETTINGS_PACKAGES) return null

            // 3. Time-Changer Blocker (runs under Admin, Invincible, Offline, Anki, OR Focus!)
            if (blockTime) {
                val classMatches = !eventClassName.isNullOrBlank() &&
                    DATE_TIME_CLASS_HINTS.any { hint ->
                        eventClassName.contains(hint, ignoreCase = true)
                    }
                val labelMatches = DATE_TIME_LABELS.count { label ->
                    hasText(node, label)
                } >= 2
                if (classMatches || labelMatches) {
                    return "Date & Time settings are locked while protection is active."
                }
            }

            if (!adminOn && !invincibleOn) return null

            val accessibilityOn = PermissionsHelper.getAndAskAccessibilityPermission(context, false)

            // 4. Device Admin deactivation screen (never block initial activation!)
            val isAdminActivationScreen =
                hasText(node, "Activate this device admin app") ||
                    hasText(node, "Activate device admin app") ||
                    (hasText(node, "Activate") && !hasText(node, "Deactivate"))
            val isAdminSectionOpen = adminOn && !isAdminActivationScreen && (
                runCatching {
                    node.findAccessibilityNodeInfosByViewId("$packageName:id/admin_name")
                        .firstOrNull()?.text?.toString().equals(appName, ignoreCase = true)
                }.getOrDefault(false) ||
                    (hasMindful && (
                        hasText(node, "Deactivate this device admin app") ||
                            hasText(node, "Deactivate")
                        ))
                )
            if (isAdminSectionOpen) {
                return "Device Admin deactivation is blocked during Invincible Mode."
            }

            // 5. Accessibility toggle screen for Mindful (only block when already enabled!)
            if (accessibilityOn && (adminOn || invincibleRestricting) && hasMindful) {
                val cls = eventClassName.orEmpty()
                val isA11yClass = ACCESSIBILITY_CLASS_HINTS.any { cls.contains(it, ignoreCase = true) }
                val hasDesc = hasText(node, context.getString(R.string.accessibility_description))
                val hasDetailToggle = hasText(node, "Use $appName") ||
                    hasText(node, "Use service") ||
                    hasText(node, "Stop $appName") ||
                    hasText(node, "Turn off") ||
                    hasText(node, "Shortcut")
                if (hasDesc || (isA11yClass && hasDetailToggle) || (hasDetailToggle && hasText(node, "Accessibility"))) {
                    return "Accessibility settings for Mindful are locked in Invincible Mode."
                }
            }

            // 6. Mindful's own App Info screen (Force Stop / Clear Data / Uninstall / Permissions)
            // FIXED: enforce on EITHER Device Admin OR Invincible Mode (not only Admin!).
            if ((adminOn || invincibleRestricting) && hasMindful) {
                val hasDangerousAction = APP_INFO_DANGEROUS_LABELS.any { hasText(node, it) }
                if (hasDangerousAction) {
                    // Only allow Uninstall when explicitly inside the user's scheduled uninstall window
                    val onlyUninstallShown = hasText(node, "Uninstall") &&
                        !hasText(node, "Force stop") &&
                        !hasText(node, "Clear data") &&
                        !hasText(node, "Clear storage")
                    if (!onlyUninstallShown || !uninstallAllowedNow) {
                        return "App Info & uninstall controls are locked in Invincible Mode."
                    }
                }
            }

            // 7. Special App Access / Permissions (only when permission is already granted so setup still works!)
            if ((adminOn || invincibleRestricting) &&
                isMindfulPermissionScreen(node, appName, eventClassName)
            ) {
                val notifOn = PermissionsHelper.getAndAskNotificationAccessPermission(context, false)
                val usageOn = PermissionsHelper.getAndAskUsageAccessPermission(context, false)
                val overlayOn = PermissionsHelper.getAndAskDisplayOverlayPermission(context, false)
                val batteryOn = PermissionsHelper.getAndAskIgnoreBatteryOptimizationPermission(context, false)
                val cls = eventClassName.orEmpty()
                val tryingNotif = notifOn && (cls.contains("Notification", true) || hasText(node, "Notification access"))
                val tryingUsage = usageOn && (cls.contains("Usage", true) || hasText(node, "Usage access"))
                val tryingOverlay = overlayOn && (cls.contains("Overlay", true) || hasText(node, "Display over other apps") || hasText(node, "Appear on top"))
                val tryingBattery = batteryOn && (cls.contains("Battery", true) || cls.contains("Power", true) || hasText(node, "Battery saver") || hasText(node, "Restrict background"))
                val tryingPerms = hasText(node, "App permissions") || hasText(node, "Other permissions") || hasText(node, "Autostart")
                if (tryingNotif || tryingUsage || tryingOverlay || tryingBattery || tryingPerms) {
                    return "Mindful permission settings are locked during Invincible Mode."
                }
            }

            return null
        }
    }
}
