package com.mindful.android.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews
import com.mindful.android.R
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.utils.AppUtils
import org.json.JSONArray

/**
 * Home-screen widget showing pending Daily To-Do count and top tasks,
 * with a safe deep-link route straight into the task flow.
 */
class DailyTodoWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        for (appWidgetId in appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId)
        }
    }

    companion object {
        fun updateAppWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_daily_todo_layout)
            val raw = SharedPrefsHelper.getSetDailyTodosJson(context, null)
            val pendingTitles = mutableListOf<String>()
            var totalPending = 0

            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (!obj.optBoolean("isDone", false)) {
                        totalPending++
                        if (pendingTitles.size < 3) {
                            pendingTitles.add("• ${obj.optString("title", "")}")
                        }
                    }
                }
            }

            views.setTextViewText(
                R.id.widget_todo_title,
                if (totalPending == 0) "Daily To-Do • All done!"
                else "Daily To-Do ($totalPending left)"
            )
            views.setTextViewText(
                R.id.widget_todo_list,
                if (pendingTitles.isEmpty()) "Tap to add your next study task."
                else pendingTitles.joinToString("\n")
            )

            // Safe route into the Daily To-Do task flow
            val openPendingIntent = AppUtils.getPendingIntentForMindfulUri(
                context,
                "com.mindful.android://open/study?tab=4",
            )
            views.setOnClickPendingIntent(R.id.widget_todo_root, openPendingIntent)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                android.content.ComponentName(context, DailyTodoWidgetProvider::class.java)
            )
            for (id in ids) {
                updateAppWidget(context, manager, id)
            }
        }
    }
}
