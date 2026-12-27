package com.mindful.android.services.tracking

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.MainThread
import com.mindful.android.R
import com.mindful.android.helpers.device.AnkiHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.StudyConfig
import com.mindful.android.enums.RestrictionType
import com.mindful.android.models.RestrictionState
import com.mindful.android.utils.AppUtils
import com.mindful.android.utils.DateTimeUtils
import com.mindful.android.utils.MindfulQuotes
import com.mindful.android.utils.ThreadUtils

object OverlayBuilder {
    @MainThread
    fun buildToastOverlay(
        context: Context,
        packageName: String,
        screenTimeUsedInMins: Int,
    ): View {
        // Inflate the custom layout for the dialog
        val inflater = LayoutInflater.from(context)
        val toastView = inflater.inflate(R.layout.overlay_toast_layout, null)

        // Resolve app icon and label
        val (appName, appIcon) = getAppLabelAndIcon(context, packageName)

        // App infos
        val appNameTxt = toastView.findViewById<TextView>(R.id.overlay_toast_app_name)
        val appIconImg = toastView.findViewById<ImageView>(R.id.overlay_toast_app_icon)
        appNameTxt.text = appName
        appIconImg.setImageDrawable(appIcon)

        // limit spent text
        val limitSpentTxt = toastView.findViewById<TextView>(R.id.overlay_toast_screen_time)
        limitSpentTxt.text = context.getString(
            R.string.app_screen_time_usage_info,
            DateTimeUtils.minutesToTimeStr(screenTimeUsedInMins)
        )

        // Set initial state
        toastView.alpha = 0f

        // Set click listener
        toastView.setOnClickListener {
            // Open mindful
            context.applicationContext.startActivity(
                AppUtils.getIntentForMindfulUri(
                    context,
                    "com.mindful.android://open/appDashboard?package=$packageName"
                )
            )
        }

        return toastView
    }

    @MainThread
    fun buildFullScreenOverlay(
        context: Context,
        packageName: String,
        state: RestrictionState,
        dismissOverlay: () -> Unit,
        onNavigateToTarget: (targetPackage: String) -> Unit,
        onRefreshYoutubeStudy: (() -> Unit)? = null,
        onOpenOfflineLauncher: (() -> Boolean)? = null,
        addReminderDelay: ((futureMinutes: Int) -> Unit)? = null,
    ): View {
        // Inflate the custom layout for the dialog
        val inflater = LayoutInflater.from(context)
        val sheetView = inflater.inflate(R.layout.overlay_full_screen_layout, null)

        // Set quote and author
        val quoteTxt = sheetView.findViewById<TextView>(R.id.overlay_sheet_quote)
        val quoteAuthorTxt = sheetView.findViewById<TextView>(R.id.overlay_sheet_quote_author)
        val randomQuote = MindfulQuotes.getRandomQuote()
        quoteTxt.text = buildString {
            append("\"")
            append(randomQuote.value)
            append("\"")
        }
        quoteAuthorTxt.text = buildString {
            append("— ")
            append(randomQuote.key)
        }

        // Resolve app icon and label
        val (appName, appIcon) = getAppLabelAndIcon(context, packageName)

        // App infos
        val appNameTxt = sheetView.findViewById<TextView>(R.id.overlay_sheet_app_name)
        val appIconImg = sheetView.findViewById<ImageView>(R.id.overlay_sheet_app_icon)
        appNameTxt.text = appName
        appIconImg.setImageDrawable(appIcon)

        // Emergency / Contextual action button
        val emergencyBtn = sheetView.findViewById<Button>(R.id.overlay_sheet_btn_emergency)
        val actionUri = state.actionUri
        val actionLabel = state.actionLabel
        if (actionUri != null && actionLabel != null) {
            emergencyBtn.visibility = View.VISIBLE
            emergencyBtn.text = actionLabel
            emergencyBtn.setOnClickListener {
                ThreadUtils.runOnMainThread {
                    if (state.type == RestrictionType.MORNING_ANKI) {
                        val cfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
                        onNavigateToTarget.invoke(com.mindful.android.AppConstants.ANKIDROID_PACKAGE)
                        if (AnkiHelper.openAnkiDeck(context, cfg.morningAnkiDeckId)) {
                            dismissOverlay.invoke()
                            return@runOnMainThread
                        }
                        android.widget.Toast.makeText(
                            context,
                            "Could not open AnkiDroid. Opening Anki setup in Mindful.",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    } else if (state.type == RestrictionType.OFFLINE_LEARNING && onOpenOfflineLauncher != null) {
                        onNavigateToTarget.invoke(context.packageName)
                        if (onOpenOfflineLauncher.invoke()) {
                            dismissOverlay.invoke()
                            return@runOnMainThread
                        }
                    }
                    onNavigateToTarget.invoke(context.packageName)
                    val launched = AppUtils.launchActivitySafely(
                        context,
                        AppUtils.getIntentForMindfulUri(context, actionUri)
                    )
                    if (launched) {
                        dismissOverlay.invoke()
                    } else {
                        android.widget.Toast.makeText(
                            context,
                            "Unable to open Mindful right now. Please allow pop-up windows in settings.",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        } else if (state.screenTimeUsed >= state.screenTimeLimit) {
            emergencyBtn.visibility = View.VISIBLE
            emergencyBtn.setOnClickListener {
                ThreadUtils.runOnMainThread {
                    onNavigateToTarget.invoke(context.packageName)
                    /// Open mindful
                    val launched = AppUtils.launchActivitySafely(
                        context,
                        AppUtils.getIntentForMindfulUri(
                            context,
                            "com.mindful.android://open/appDashboard?package=$packageName"
                        )
                    )
                    if (launched) {
                        dismissOverlay.invoke()
                    }
                }
            }
        }

        // Limit type
        val limitType = sheetView.findViewById<TextView>(R.id.overlay_sheet_limit_type)
        limitType.text = when (state.type) {
            RestrictionType.FOCUS -> context.getString(R.string.app_paused_restriction_focus_mode)
            RestrictionType.BEDTIME -> context.getString(R.string.app_paused_restriction_bedtime_mode)
            RestrictionType.LAUNCH_COUNT -> context.getString(R.string.app_paused_restriction_launch_count)
            RestrictionType.APP_TIMER -> context.getString(R.string.app_paused_restriction_app_timer)
            RestrictionType.APP_ACTIVE_PERIOD -> context.getString(R.string.app_paused_restriction_app_active_period)
            RestrictionType.GROUP_TIMER -> context.getString(R.string.app_paused_restriction_group_timer)
            RestrictionType.GROUP_ACTIVE_PERIOD -> context.getString(R.string.app_paused_restriction_group_active_period)
            RestrictionType.OFFLINE_LEARNING -> "Offline Learning Lockout"
            RestrictionType.MORNING_ANKI -> "Morning Anki Required"
            RestrictionType.SCHEDULED_CHAT -> "Scheduled Chat Window"
            RestrictionType.YOUTUBE_STUDY -> "YouTube Study Mode"
            RestrictionType.CHROME_STUDY_ALLOWLIST -> "Chrome Study Allowlist"
            RestrictionType.INSTAGRAM_DIRECT_ONLY -> "Instagram Direct-Only"
        }

        // Limit information (prefer explicit contextual detail when provided)
        val limitInfo = sheetView.findViewById<TextView>(R.id.overlay_sheet_limit_info)
        limitInfo.text = state.detail ?: getRestrictionInfo(context, state)

        // Limit progress, and use more layout
        if (state.screenTimeLimit > 0 && state.screenTimeUsed > 0) {
            // Make limit parent container visible
            val limitContainer =
                sheetView.findViewById<LinearLayout>(R.id.overlay_sheet_limit_container)
            limitContainer.visibility = View.VISIBLE

            // calculate limit in minutes
            val usedLimitMins = (state.screenTimeUsed / 60).toInt()
            val totalLimitMins = (state.screenTimeLimit / 60).toInt()
            val leftLimitMins = if (usedLimitMins < totalLimitMins) totalLimitMins - usedLimitMins
            else 0

            // Progress bar
            val progressBar = sheetView.findViewById<ProgressBar>(R.id.overlay_sheet_limit_progress)
            progressBar.max = state.screenTimeLimit.toInt()
            progressBar.setProgress(state.screenTimeUsed.toInt(), true)

            // limit spent text
            val limitSpentTxt = sheetView.findViewById<TextView>(R.id.overlay_sheet_limit_spent)
            limitSpentTxt.text = DateTimeUtils.minutesToTimeStr(usedLimitMins)

            // limit left text
            val limitLeftTxt = sheetView.findViewById<TextView>(R.id.overlay_sheet_limit_left)
            limitLeftTxt.text = DateTimeUtils.minutesToTimeStr(leftLimitMins)

            // Wish to use more? options layout
            if (leftLimitMins > 0) {
                val useMoreOptions =
                    sheetView.findViewById<LinearLayout>(R.id.overlay_sheet_limit_options_use_more)
                useMoreOptions.visibility = View.VISIBLE

                // Iterate over reminders and the button ids map and set click listener
                // and make them visible if the left limit is more than the specified reminder time
                addReminderDelay?.let { callback ->
                    mapOf(
                        2 to R.id.overlay_sheet_reminder_option_btn_two_mins,
                        5 to R.id.overlay_sheet_reminder_option_btn_five_mins,
                        10 to R.id.overlay_sheet_reminder_option_btn_ten_mins,
                        20 to R.id.overlay_sheet_reminder_option_btn_twenty_mins
                    ).forEach { (reminder, btnId) ->
                        // Always show 2 minute option if left minutes > 0
                        if (reminder == 2 || leftLimitMins >= reminder) {
                            val button = sheetView.findViewById<Button>(btnId)
                            button.visibility = View.VISIBLE
                            button.setOnClickListener {
                                callback(reminder)
                                dismissOverlay.invoke()
                            }
                        }
                    }
                }
            }
        }

        // YouTube Study Mode quick button across EVERY focus/restriction mode (including Offline & Focus)
        val studyModeBtn = sheetView.findViewById<Button>(R.id.overlay_sheet_btn_study_mode)
        val isYoutubeApp = packageName == com.mindful.android.AppConstants.YOUTUBE_PACKAGE ||
                packageName.endsWith(com.mindful.android.AppConstants.YOUTUBE_CLIENT_PACKAGE_SUFFIX)
        if (isYoutubeApp) {
            val rawCfg = SharedPrefsHelper.getSetStudyConfigJson(context, null)
            val cfg = StudyConfig.fromJson(rawCfg)
            val hasChannels = cfg.canUseYoutubeStudyShortcut
            fun accessibilityRunning() = com.mindful.android.utils.Utils.isServiceRunning(
                context,
                com.mindful.android.services.accessibility.MindfulAccessibilityService::class.java
            )
            studyModeBtn.visibility = View.VISIBLE
            studyModeBtn.text = if (state.type == RestrictionType.YOUTUBE_STUDY) {
                "Open YouTube Search (Study Mode)"
            } else if (hasChannels && accessibilityRunning()) {
                if (cfg.youtubeStudyEnabled) "Continue in YouTube Study Mode" else "Switch to YouTube Study Mode"
            } else {
                "Enable YouTube Study Mode"
            }
            studyModeBtn.setOnClickListener {
                ThreadUtils.runOnMainThread {
                    if (state.type == RestrictionType.YOUTUBE_STUDY) {
                        val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
                            setPackage(packageName)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        AppUtils.launchActivitySafely(context, searchIntent)
                        dismissOverlay.invoke()
                        return@runOnMainThread
                    }
                    val unchanged = rawCfg == SharedPrefsHelper.getSetStudyConfigJson(context, null)
                    if (unchanged && hasChannels && accessibilityRunning()) {
                        if (!cfg.youtubeStudyEnabled) {
                            SharedPrefsHelper.getSetStudyConfigJson(
                                context,
                                StudyConfig.enableYoutubeStudyInJson(rawCfg)
                            )
                        }
                        SharedPrefsHelper.getSetYoutubeStudyBypassDateKey(
                            context,
                            DateTimeUtils.todayDateKey()
                        )
                        onRefreshYoutubeStudy?.invoke()
                        com.mindful.android.services.accessibility.MindfulAccessibilityService.grantNavigationGraceStatic(1_200L)
                        dismissOverlay.invoke()
                        if (cfg.youtubeBlockHomeScreen) {
                            val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
                                setPackage(packageName)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(searchIntent) }
                        }
                        android.widget.Toast.makeText(
                            context,
                            "YouTube Study Mode active — approved study channels & search only.",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    } else {
                        onNavigateToTarget.invoke(context.packageName)
                        val launched = AppUtils.launchActivitySafely(
                            context,
                            AppUtils.getIntentForMindfulUri(context, "com.mindful.android://open/study?tab=2")
                        )
                        if (launched) {
                            dismissOverlay.invoke()
                        }
                        val msg = if (!unchanged) {
                            "Study settings changed. Review YouTube Study Mode before continuing."
                        } else if (!hasChannels) {
                            "Select allowlist mode and add approved study channels first."
                        } else {
                            "Enable Accessibility permission so YouTube Study Mode can filter channels."
                        }
                        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        // Close app button (for strict Offline/Anki lock, route back to Mindful instead of blocked Home)
        val closeAppBtn = sheetView.findViewById<Button>(R.id.overlay_sheet_btn_close_app)
        val isStrictLock = state.type == RestrictionType.OFFLINE_LEARNING ||
                state.type == RestrictionType.MORNING_ANKI
        if (isStrictLock) {
            closeAppBtn.text = "Return to Mindful"
            closeAppBtn.setOnClickListener {
                ThreadUtils.runOnMainThread {
                    onNavigateToTarget.invoke(context.packageName)
                    val uri = state.actionUri ?: "com.mindful.android://open/study?tab=1"
                    val launched = AppUtils.launchActivitySafely(
                        context,
                        AppUtils.getIntentForMindfulUri(context, uri)
                    )
                    if (launched) {
                        dismissOverlay.invoke()
                    }
                }
            }
        } else {
            closeAppBtn.text = context.getString(R.string.app_paused_overlay_button_close_app, appName)
            closeAppBtn.setOnClickListener {
                ThreadUtils.runOnMainThread {
                    /// Go to home
                    val homeIntent = Intent(Intent.ACTION_MAIN)
                    homeIntent.addCategory(Intent.CATEGORY_HOME)
                    homeIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    AppUtils.launchActivitySafely(context, homeIntent)

                    /// Remove overlay
                    dismissOverlay.invoke()
                }
            }
        }

        return sheetView
    }


    fun getAppLabelAndIcon(
        context: Context,
        packageName: String,
    ): Pair<String, Drawable> {
        val packageManager = context.packageManager
        val info = packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
        val appName = packageManager.getApplicationLabel(info).toString()
        val appIcon = packageManager.getApplicationIcon(info)

        return appName to appIcon
    }

    private fun getRestrictionInfo(
        context: Context,
        state: RestrictionState,
    ): String {
        val isLimitExhausted = state.screenTimeUsed >= state.screenTimeLimit

        return when (state.type) {
            RestrictionType.FOCUS ->
                context.getString(R.string.app_paused_reason_focus_session)

            RestrictionType.BEDTIME ->
                context.getString(R.string.app_paused_reason_bedtime)

            RestrictionType.LAUNCH_COUNT ->
                context.getString(R.string.app_paused_reason_launch_count_out)

            RestrictionType.APP_TIMER ->
                if (isLimitExhausted) context.getString(R.string.app_paused_reason_app_timer_out)
                else context.getString(R.string.app_paused_reason_app_timer_left)

            RestrictionType.APP_ACTIVE_PERIOD ->
                context.getString(R.string.app_paused_reason_app_active_period_over)

            RestrictionType.GROUP_TIMER ->
                if (isLimitExhausted) context.getString(
                    R.string.app_paused_reason_group_timer_out,
                    state.groupName
                )
                else context.getString(R.string.app_paused_reason_group_timer_left, state.groupName)

            RestrictionType.GROUP_ACTIVE_PERIOD ->
                context.getString(
                    R.string.app_paused_reason_group_active_period_over,
                    state.groupName
                )

            RestrictionType.OFFLINE_LEARNING ->
                "Offline Learning lockout is active."

            RestrictionType.MORNING_ANKI ->
                "Complete your Anki deck to unlock this device."

            RestrictionType.SCHEDULED_CHAT ->
                "This messaging app is only allowed during your scheduled chat window."

            RestrictionType.YOUTUBE_STUDY ->
                "This channel is not on your YouTube Study allowlist."

            RestrictionType.CHROME_STUDY_ALLOWLIST ->
                "This website is not on your Chrome Study allowlist."

            RestrictionType.INSTAGRAM_DIRECT_ONLY ->
                "Instagram Direct-only mode keeps only inbox and threads accessible."
        }
    }
}
