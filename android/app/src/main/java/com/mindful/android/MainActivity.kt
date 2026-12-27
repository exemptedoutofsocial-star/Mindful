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
package com.mindful.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import com.mindful.android.helpers.AlarmTasksSchedulingHelper.scheduleMidnightResetTask
import com.mindful.android.helpers.device.NotificationHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterFragmentActivity() {
    private lateinit var fgMethodCallHandler: FgMethodCallHandler
    private lateinit var vpnPermissionLauncher: ActivityResultLauncher<Intent>
    private lateinit var multiWindowGuard: MultiWindowGuard

    override fun onCreate(savedInstanceState: Bundle?) {

        // Store uncaught exceptions
        Thread.setDefaultUncaughtExceptionHandler { _: Thread?, exception: Throwable ->
            SharedPrefsHelper.insertCrashLogToPrefs(
                this, exception
            )
        }

        // Register notification channels
        NotificationHelper.registerNotificationChannels(this)

        // Register VPN permission launcher
        vpnPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { }

        // initialize method channel and bind to services
        fgMethodCallHandler = FgMethodCallHandler(
            context = this,
            activity = this,
            vpnPermLauncher = vpnPermissionLauncher
        )

        // Schedule midnight 12 task if already not scheduled
        scheduleMidnightResetTask(this, true)
        super.onCreate(savedInstanceState)
        multiWindowGuard = MultiWindowGuard(this)
        multiWindowGuard.sync()
    }


    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        val methodChannel = MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            AppConstants.FLUTTER_METHOD_CHANNEL_FG
        )
        methodChannel.setMethodCallHandler(fgMethodCallHandler)

        // Get the self start status
        val isSelfStart =
            intent.getBooleanExtra(AppConstants.INTENT_EXTRA_IS_SELF_RESTART, false)

        // Update self start status on flutter side
        methodChannel.invokeMethod("updateSelfStartStatus", isSelfStart)
        super.configureFlutterEngine(flutterEngine)
    }


    override fun onNewIntent(intent: Intent) {
        setIntent(intent)
        super.onNewIntent(intent)
    }

    override fun onMultiWindowModeChanged(
        isInMultiWindowMode: Boolean,
        newConfig: android.content.res.Configuration,
    ) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (::multiWindowGuard.isInitialized) multiWindowGuard.sync(isInMultiWindowMode)
    }

    override fun onDestroy() {
        if (::multiWindowGuard.isInitialized) multiWindowGuard.dispose()
        fgMethodCallHandler.dispose()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == com.mindful.android.helpers.device.GoogleCalendarHelper.REQUEST_CODE_CALENDAR &&
            ::fgMethodCallHandler.isInitialized
        ) {
            fgMethodCallHandler.onCalendarPermissionResult()
        }
        if (requestCode == com.mindful.android.helpers.device.AnkiHelper.PERMISSION_REQUEST_CODE) {
            if (::fgMethodCallHandler.isInitialized) fgMethodCallHandler.onAnkiPermissionResult()
            android.util.Log.d(TAG, "Anki runtime permission granted=" +
                com.mindful.android.helpers.device.AnkiHelper.hasAnkiPermission(this))
        }
    }

    override fun onResume() {
        super.onResume()
        if (::multiWindowGuard.isInitialized) multiWindowGuard.sync()
        // Settings grants become effective when the user returns to Mindful.
        if (SharedPrefsHelper.getOfflineLearningRemainingMs(this) > 0L &&
            com.mindful.android.models.StudyConfig.fromJson(
                SharedPrefsHelper.getSetStudyConfigJson(this, null)
            ).offlineLearningAutoDnd &&
            com.mindful.android.helpers.device.PermissionsHelper.getAndAskDndPermission(this, false)
        ) {
            NotificationHelper.toggleDnd(this, com.mindful.android.enums.DndWakeLock.OFFLINE_LEARNING, true)
        } else if (SharedPrefsHelper.getOfflineLearningRemainingMs(this) <= 0L) {
            // Retry cleanup if DND access was revoked at the original expiry.
            NotificationHelper.toggleDnd(this, com.mindful.android.enums.DndWakeLock.OFFLINE_LEARNING, false)
        }
    }

    companion object {
        private const val TAG = "Mindful.MainActivity"
    }
}
