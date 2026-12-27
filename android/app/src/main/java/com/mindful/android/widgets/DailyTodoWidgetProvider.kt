package com.mindful.android.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import com.mindful.android.R
import com.mindful.android.models.StudyConfig
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.utils.AppUtils
import com.mindful.android.utils.DateTimeUtils
import org.json.JSONArray
import org.json.JSONObject

/**
 * Apple Liquid Glass style home-screen widget synced with the Statistics To-Do list,
 * showing up to 4 tasks with individual ▶ focus buttons, a top-right + button to add
 * a task, daily goal progress, today's focused time, streak, and XP level.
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
        private val ROW_IDS = intArrayOf(
            R.id.widget_todo_row_1,
            R.id.widget_todo_row_2,
            R.id.widget_todo_row_3,
            R.id.widget_todo_row_4,
        )
        private val ROW_TEXT_IDS = intArrayOf(
            R.id.widget_todo_row_text_1,
            R.id.widget_todo_row_text_2,
            R.id.widget_todo_row_text_3,
            R.id.widget_todo_row_text_4,
        )
        private val ROW_PLAY_IDS = intArrayOf(
            R.id.widget_todo_row_play_1,
            R.id.widget_todo_row_play_2,
            R.id.widget_todo_row_play_3,
            R.id.widget_todo_row_play_4,
        )

        private fun formatMinutes(minutes: Int): String {
            val safe = minutes.coerceAtLeast(0)
            val h = safe / 60
            val m = safe % 60
            return when {
                h == 0 -> "${m}m"
                m == 0 -> "${h}h"
                else -> "${h}h ${m}m"
            }
        }

        fun updateAppWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_daily_todo_layout)
            val rawTodos = SharedPrefsHelper.getSetDailyTodosJson(context, null)
            val rawProgress = SharedPrefsHelper.getSetStudyProgressJson(context, null)
            val todayKey = DateTimeUtils.todayDateKey()
            val topThree = StudyConfig.fromJson(
                SharedPrefsHelper.getSetStudyConfigJson(context, null)
            ).topThreeTodosOnly

            val pendingEntries = mutableListOf<Triple<String, String, Long>>()
            var totalPending = 0
            var doneToday = 0

            runCatching {
                val arr = JSONArray(rawTodos)
                val timeFmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                val dateFmt = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault())
                val dayStart = DateTimeUtils.todToTodayCal(0)
                val startMs = dayStart.timeInMillis
                dayStart.add(java.util.Calendar.DAY_OF_MONTH, 1)
                val endMs = dayStart.timeInMillis
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val isDone = obj.optBoolean("isDone", false)
                    val completedDate = obj.optString("completedDateKey", "")
                    val title = obj.optString("title", "").trim()
                    val dueMs = obj.optLong("dueEpochMs", 0L)
                    if (isDone) {
                        if (completedDate == todayKey) doneToday++
                    } else if (title.isNotEmpty()) {
                        totalPending++
                        val label = if (dueMs > 0L) {
                            val fmt = if (dueMs in startMs until endMs) timeFmt else dateFmt
                            "$title • ${fmt.format(java.util.Date(dueMs))}"
                        } else {
                            title
                        }
                        pendingEntries.add(Triple(title, label, if (dueMs > 0L) dueMs else Long.MAX_VALUE))
                    }
                }
            }
            val pendingTasks = pendingEntries
                .sortedBy { it.third }
                .take(if (topThree) 3 else ROW_IDS.size)

            var dailyGoal = 3
            var streak = 0
            var xp = 0
            var todayFocusMins = 0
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
                val dailyFocus = obj.optJSONObject("dailyFocusMinutes")
                if (dailyFocus != null && dailyFocus.has(todayKey)) {
                    todayFocusMins = dailyFocus.optInt(todayKey, 0).coerceAtLeast(0)
                }
            }

            val level = (xp / 100) + 1
            val pct = ((doneToday * 100) / dailyGoal).coerceIn(0, 100)

            views.setTextViewText(
                R.id.widget_todo_title,
                when {
                    doneForToday -> "Rest & Recharge"
                    totalPending == 0 && doneToday > 0 -> "To-Do • Complete"
                    totalPending == 0 -> "Daily To-Do"
                    else -> "To-Do • $totalPending left"
                }
            )
            views.setTextViewText(R.id.widget_todo_badge, "$doneToday/$dailyGoal")
            views.setProgressBar(R.id.widget_todo_progress, 100, pct, false)

            val statsIntent = AppUtils.getPendingIntentForMindfulUri(
                context,
                "com.mindful.android://open/study?tab=4",
            )
            val addTodoIntent = AppUtils.getPendingIntentForMindfulUri(
                context,
                "com.mindful.android://open/study?tab=4&addTodo=1",
            )

            views.setOnClickPendingIntent(R.id.widget_todo_root, statsIntent)
            views.setOnClickPendingIntent(R.id.widget_todo_add_btn, addTodoIntent)

            if (pendingTasks.isEmpty() || doneForToday) {
                views.setViewVisibility(R.id.widget_todo_empty, View.VISIBLE)
                views.setTextViewText(
                    R.id.widget_todo_empty,
                    when {
                        doneForToday -> "You marked today done.\nRest well and recharge."
                        doneToday > 0 -> "All done for today!\nTap + to add another task."
                        else -> "No tasks yet.\nTap + in the corner to add one."
                    }
                )
                for (i in ROW_IDS.indices) {
                    views.setViewVisibility(ROW_IDS[i], View.GONE)
                }
            } else {
                views.setViewVisibility(R.id.widget_todo_empty, View.GONE)
                for (i in ROW_IDS.indices) {
                    if (i < pendingTasks.size) {
                        val (title, label, _) = pendingTasks[i]
                        views.setViewVisibility(ROW_IDS[i], View.VISIBLE)
                        views.setTextViewText(ROW_TEXT_IDS[i], "○  $label")
                        views.setOnClickPendingIntent(ROW_TEXT_IDS[i], statsIntent)
                        val encodedTask = Uri.encode(title)
                        val playIntent = AppUtils.getPendingIntentForMindfulUri(
                            context,
                            "com.mindful.android://open/study?tab=0&focusTask=$encodedTask",
                        )
                        views.setOnClickPendingIntent(ROW_PLAY_IDS[i], playIntent)
                    } else {
                        views.setViewVisibility(ROW_IDS[i], View.GONE)
                    }
                }
            }

            views.setTextViewText(
                R.id.widget_todo_xp,
                "Lv.$level • $xp XP • ${formatMinutes(todayFocusMins)} today",
            )
            views.setTextViewText(R.id.widget_todo_streak, "✦ ${streak}d")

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
