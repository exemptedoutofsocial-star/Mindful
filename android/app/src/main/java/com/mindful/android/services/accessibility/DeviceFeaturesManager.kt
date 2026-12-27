package com.mindful.android.services.accessibility

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import com.mindful.android.AppConstants.INSTALLER_PACKAGES
import com.mindful.android.AppConstants.PERMISSION_CONTROLLER_PACKAGES
import com.mindful.android.AppConstants.SETTINGS_PACKAGES
import com.mindful.android.AppConstants.TAMPER_PROTECTED_PACKAGES
import com.mindful.android.AppConstants.UNINSTALL_HOST_PACKAGES
import com.mindful.android.R
import com.mindful.android.helpers.device.PermissionsHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.Wellbeing

class DeviceFeaturesManager(
    private val context: Context,
    private val blockedContentGoBack: (customMessage: String?) -> Unit,
) {

    /**
     * Enforces tamper & permissions protection across Settings, Package Installers,
     * Permission Controllers, and launcher/store uninstall dialogs:
     * - Date & Time (Time-Changer Blocker): blocked during Admin, Invincible, Offline, Anki Lock, or Focus.
     * - Entire Device Admin window (apps list, detail page, and deactivation countdown): blocked
     *   whenever Device Admin is ALREADY enabled (so initial activation still works!).
     * - Uninstall dialogs, App Info (Force stop / Clear data / Uninstall), Permission Controller,
     *   Accessibility toggle, and Special App Access revocations: blocked whenever Device Admin
     *   OR Invincible Mode is active.
     */
    fun blockFeatures(
        packageName: String,
        node: AccessibilityNodeInfo,
        wellbeing: Wellbeing,
        eventClassName: String? = null,
    ) {
        if (packageName !in TAMPER_PROTECTED_PACKAGES && packageName !in UNINSTALL_HOST_PACKAGES) {
            return
        }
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
        internal fun isRuntimeGrantPrompt(
            packageName: String,
            className: String?,
            hasGrantButton: Boolean,
        ): Boolean = packageName in PERMISSION_CONTROLLER_PACKAGES &&
            (className?.substringAfterLast('.') == "GrantPermissionsActivity" || hasGrantButton)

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
            "uninstall this app",
            "are you sure you want to uninstall",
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
        private val ADMIN_CLASS_HINTS = listOf(
            "DeviceAdminSettings",
            "DeviceAdminAdd",
            "DeviceAdminList",
            "DeviceAdministrator",
            "DeviceAdmin",
        )
        private val ADMIN_WINDOW_LABELS = listOf(
            "Device admin apps",
            "Device administrators",
            "Device admin app",
            "Deactivate this device admin app",
            "Manage device admin",
            "Active device admin",
            "I'm aware of the possible risks",
            "Remove this device admin",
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
            runCatching {
                node.findAccessibilityNodeInfosByText(text).any { it.isVisibleToUser }
            }.getOrDefault(false)

        private fun hasAnyTextOrDesc(node: AccessibilityNodeInfo, needle: String): Boolean {
            if (hasText(node, needle)) return true
            return runCatching {
                val lower = needle.lowercase()
                val queue = ArrayDeque<AccessibilityNodeInfo>()
                queue.add(node)
                var visited = 0
                while (queue.isNotEmpty() && visited < 120) {
                    val cur = queue.removeFirst()
                    visited++
                    val desc = cur.contentDescription?.toString()?.lowercase().orEmpty()
                    if (cur.isVisibleToUser && desc.contains(lower)) return@runCatching true
                    val count = cur.childCount.coerceAtMost(16)
                    for (i in 0 until count) {
                        cur.getChild(i)?.let { queue.addLast(it) }
                    }
                }
                false
            }.getOrDefault(false)
        }

        private fun mentionsMindful(node: AccessibilityNodeInfo, appName: String): Boolean {
            val matches = runCatching { node.findAccessibilityNodeInfosByText(appName) }
                .getOrDefault(emptyList())
            if (matches.any { it.text?.toString()?.equals(appName, ignoreCase = true) == true }) {
                return true
            }
            if (matches.any {
                    val t = it.text?.toString().orEmpty()
                    val d = it.contentDescription?.toString().orEmpty()
                    (t.contains(appName, ignoreCase = true) && t.length <= appName.length + 32) ||
                        (d.contains(appName, ignoreCase = true) && d.length <= appName.length + 32)
                }
            ) {
                return true
            }
            return hasAnyTextOrDesc(node, "com.mindful.android")
        }

        private fun isMindfulPermissionScreen(
            node: AccessibilityNodeInfo,
            appName: String,
            eventClassName: String?,
        ): Boolean {
            val cls = eventClassName.orEmpty()
            if (!mentionsMindful(node, appName)) return false
            val classHit = SPECIAL_ACCESS_CLASS_HINTS.any { cls.contains(it, ignoreCase = true) }
            val labelHit = SPECIAL_ACCESS_LABELS.any { hasText(node, it) }
            val permissionControllerUi = hasText(node, "App permissions") ||
                hasText(node, "Don't allow") ||
                hasText(node, "Remove permissions") ||
                hasText(node, "Pause app activity if unused") ||
                hasText(node, "Revoke")
            return classHit || labelHit || permissionControllerUi
        }

        private fun isDeviceAdminWindowOpen(
            node: AccessibilityNodeInfo,
            eventClassName: String?,
        ): Boolean {
            val cls = eventClassName.orEmpty()
            if (ADMIN_CLASS_HINTS.any { cls.contains(it, ignoreCase = true) }) {
                return true
            }
            if (ADMIN_WINDOW_LABELS.any { hasText(node, it) }) {
                return true
            }
            // Fallback for HyperOS / OEM Device Admin list/detail pages that only show "Device admin" + toggle/risk cue
            if (hasText(node, "Device admin") && (
                    hasText(node, "Deactivate") ||
                        hasText(node, "Find My Device") ||
                        hasText(node, "Active") ||
                        hasText(node, "risk")
                    )
            ) {
                return true
            }
            return false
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

            // 0. Narrow uninstall confirmation check for HyperOS Launcher (com.miui.home) & Play Store
            if (packageName in UNINSTALL_HOST_PACKAGES) {
                if ((adminOn || invincibleRestricting) && !uninstallAllowedNow) {
                    val isPrompt = UNINSTALL_DIALOG_LABELS.any { hasText(node, it) }
                    if (isPrompt && mentionsMindful(node, appName)) {
                        return "Uninstall is locked by Device Admin / Invincible Mode."
                    }
                }
                return null
            }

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
                    // A fresh Anki or Calendar request also contains "Don't allow".
                    // Content updates may omit the activity name, so check the
                    // controller's grant-dialog button as well.
                    val hasGrantButton = runCatching {
                        node.findAccessibilityNodeInfosByViewId("$packageName:id/permission_allow_button")
                            .any { it.isVisibleToUser }
                    }.getOrDefault(false)
                    if (isRuntimeGrantPrompt(packageName, eventClassName, hasGrantButton)) return null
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

            // 4. ENTIRE Device Admin window (list, detail page, and HyperOS deactivation countdown!)
            // Locked whenever Device Admin is already enabled (initial setup when adminOn == false still works!).
            if (adminOn && isDeviceAdminWindowOpen(node, eventClassName)) {
                return "Device Admin settings are completely locked while tamper protection is enabled."
            }

            val accessibilityOn = PermissionsHelper.getAndAskAccessibilityPermission(context, false)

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
            if ((adminOn || invincibleRestricting) && hasMindful) {
                val hasDangerousAction = APP_INFO_DANGEROUS_LABELS.any { hasText(node, it) }
                if (hasDangerousAction) {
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
