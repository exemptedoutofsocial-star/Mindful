package com.mindful.android.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import com.mindful.android.R
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.utils.AppUtils
import com.mindful.android.utils.DateTimeUtils
import org.json.JSONArray
import org.json.JSONObject

/**
 * Apple Liquid Glass style home-screen widget showing pending Daily To-Do tasks,
 * daily goal progress, compassionate streak, and XP level.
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
            val rawTodos = SharedPrefsHelper.getSetDailyTodosJson(context, null)
            val rawProgress = SharedPrefsHelper.getSetStudyProgressJson(context, null)
            val todayKey = DateTimeUtils.todayDateKey()

            val pendingTitles = mutableListOf<String>()
            var totalPending = 0
            var doneToday = 0

            runCatching {
                val arr = JSONArray(rawTodos)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val isDone = obj.optBoolean("isDone", false)
                    val completedDate = obj.optString("completedDateKey", "")
                    if (isDone) {
                        if (completedDate == todayKey) doneToday++
                    } else {
                        totalPending++
                        if (pendingTitles.size < 4) {
                            pendingTitles.add("○  ${obj.optString("title", "")}")
                        }
                    }
                }
            }

            var dailyGoal = 3
            var streak = 0
            var xp = 0
            var doneForToday = false
            runCatching {
                val obj = if (rawProgress.isBlank() || rawProgress == "{}") JSONObject() else JSONObject(rawProgress)
                dailyGoal = obj.optInt("dailyTodoGoal", 3).coerceIn(1, 12)
                streak = obj.optInt("streakCurrent", 0).coerceAtLeast(0)
                xp = obj.optInt("xpTotal", 0).coerceAtLeast(0)
                doneForToday = obj.optString("doneForTodayDateKey", "") == todayKey
                val heatmap = obj.optJSONObject("todoHeatmap")
                if (heatmap != null && heatmap.has(todayKey)) {
                    doneToday = maxOf(doneToday, heatmap.optInt(todayKey, 0))
                }
            }

            val level = (xp / 100) + 1
            val pct = ((doneToday * 100) / dailyGoal).coerceIn(0, 100)

            views.setTextViewText(
                R.id.widget_todo_title,
                when {
                    doneForToday -> "Rest & Recharge"
                    totalPending == 0 && doneToday > 0 -> "Daily To-Do • Complete"
                    totalPending == 0 -> "Daily To-Do"
                    else -> "Daily To-Do • $totalPending left"
                }
            )
            views.setTextViewText(R.id.widget_todo_badge, "$doneToday/$dailyGoal")
            views.setProgressBar(R.id.widget_todo_progress, 100, pct, false)
            views.setTextViewText(
                R.id.widget_todo_list,
                when {
                    doneForToday -> "You marked today done.\nOne gentle breath — rest well."
                    pendingTitles.isEmpty() && doneToday > 0 -> "All done for today.\nProgress > perfection."
                    pendingTitles.isEmpty() -> "Tap to add one tiny step."
                    else -> pendingTitles.joinToString("\n")
                }
            )
            views.setTextViewText(R.id.widget_todo_xp, "Lv.$level  •  $xp XP")
            views.setTextViewText(R.id.widget_todo_streak, "✦ ${streak}d")

            // Safe route into the Daily To-Do & Progress tab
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
                ComponentName(context, DailyTodoWidgetProvider::class.java)
            )
            for (id in ids) {
                updateAppWidget(context, manager, id)
            }
        }
    }
}
