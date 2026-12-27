package com.mindful.android.helpers.device

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.mindful.android.utils.AppUtils
import java.util.Calendar
import java.util.TimeZone

/**
 * Links Mindful's Daily To-Do items with the device's synced Google Calendar via Android's
 * native [CalendarContract] provider (zero API keys or separate OAuth needed).
 * Falls back cleanly to pre-filled Calendar intents when runtime permission isn't granted.
 */
object GoogleCalendarHelper {
    private const val TAG = "Mindful.GoogleCalendar"
    private const val GOOGLE_CALENDAR_PACKAGE = "com.google.android.calendar"
    private const val TASK_DESCRIPTION = "Synced from Mindful Daily To-Do"
    const val REQUEST_CODE_CALENDAR = 7104

    data class CalendarInfo(
        val id: Long,
        val displayName: String,
        val accountName: String,
        val accountType: String,
    )

    fun hasPermission(context: Context): Boolean {
        val read = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR)
        val write = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR)
        return read == PackageManager.PERMISSION_GRANTED &&
            write == PackageManager.PERMISSION_GRANTED
    }

    fun requestPermission(activity: Activity): Boolean {
        return runCatching {
            ActivityCompat.requestPermissions(
                activity,
                arrayOf(
                    Manifest.permission.READ_CALENDAR,
                    Manifest.permission.WRITE_CALENDAR,
                ),
                REQUEST_CODE_CALENDAR,
            )
            true
        }.getOrDefault(false)
    }

    /** Never fall back to a shared, hidden or unrelated device calendar. */
    private fun findBestCalendar(context: Context): CalendarInfo? {
        if (!hasPermission(context)) return null
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.IS_PRIMARY,
        )
        val selection = "${CalendarContract.Calendars.VISIBLE} = 1 AND " +
            "${CalendarContract.Calendars.SYNC_EVENTS} = 1 AND " +
            "${CalendarContract.Calendars.ACCOUNT_TYPE} = ? AND " +
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?"
        val args = arrayOf("com.google", CalendarContract.Calendars.CAL_ACCESS_OWNER.toString())
        return runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI, projection, selection, args,
                "${CalendarContract.Calendars._ID} ASC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getInt(3) != 1) continue
                    return@use CalendarInfo(
                        id = cursor.getLong(0),
                        displayName = cursor.getString(1).orEmpty().ifBlank { "Calendar" },
                        accountName = cursor.getString(2).orEmpty(),
                        accountType = "com.google",
                    )
                }
                null
            }
        }.onFailure { Log.w(TAG, "Failed to query calendars", it) }.getOrNull()
    }

    // Provider IDs can be reused after account removal or a provider reset.
    private val linkedEventSelection = "${CalendarContract.Events._ID} = ? AND " +
        "${CalendarContract.Events.CALENDAR_ID} = ? AND ${CalendarContract.Events.DESCRIPTION} = ?"

    fun getStatusMap(context: Context): Map<String, Any> {
        val granted = hasPermission(context)
        val cal = if (granted) findBestCalendar(context) else null
        return mapOf(
            "hasPermission" to granted,
            "hasCalendar" to (cal != null),
            "calendarName" to (cal?.displayName ?: ""),
            "accountName" to (cal?.accountName ?: ""),
            "isGoogle" to (cal?.accountType == "com.google"),
        )
    }

    /** Inserts or updates a timed To-Do event inside the synced Google Calendar. */
    fun upsertEvent(
        context: Context,
        existingEventId: Long?,
        title: String,
        startMs: Long,
        durationMinutes: Int,
    ): Long? {
        if (!hasPermission(context) || title.isBlank() || startMs <= 0L) return null
        val safeDuration = durationMinutes.coerceIn(5, 720)
        val endMs = startMs + safeDuration * 60_000L
        val tzId = TimeZone.getDefault().id
        val values = ContentValues().apply {
            put(CalendarContract.Events.TITLE, title.trim())
            put(CalendarContract.Events.DESCRIPTION, TASK_DESCRIPTION)
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, endMs)
            put(CalendarContract.Events.EVENT_TIMEZONE, tzId)
        }

        val cal = findBestCalendar(context) ?: return null
        if (existingEventId != null) {
            val args = arrayOf(existingEventId.toString(), cal.id.toString(), TASK_DESCRIPTION)
            return runCatching {
                val count = context.contentResolver.update(
                    CalendarContract.Events.CONTENT_URI, values, linkedEventSelection, args,
                )
                existingEventId.takeIf { count == 1 }
            }.onFailure { Log.w(TAG, "Failed to update linked event", it) }.getOrNull()
        }

        values.put(CalendarContract.Events.CALENDAR_ID, cal.id)
        return runCatching {
            val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            val newId = uri?.lastPathSegment?.toLongOrNull() ?: return@runCatching null
            // Add a gentle 10-minute reminder notification on the synced Google Calendar event
            val reminder = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, newId)
                put(CalendarContract.Reminders.MINUTES, 10)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            runCatching {
                context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, reminder)
            }
            newId
        }.onFailure { Log.w(TAG, "Failed to insert calendar event", it) }.getOrNull()
    }

    fun deleteEvent(context: Context, eventId: Long): Boolean {
        if (!hasPermission(context) || eventId <= 0L) return false
        val cal = findBestCalendar(context) ?: return false
        val args = arrayOf(eventId.toString(), cal.id.toString(), TASK_DESCRIPTION)
        return runCatching {
            context.contentResolver.delete(
                CalendarContract.Events.CONTENT_URI, linkedEventSelection, args,
            ) == 1
        }.onFailure { Log.w(TAG, "Failed to delete calendar event $eventId", it) }.getOrDefault(false)
    }

    /** Pulls upcoming events (today through [daysAhead] days) from synced calendars. */
    fun getUpcomingEvents(context: Context, daysAhead: Int = 7): List<Map<String, Any>>? {
        val cal = findBestCalendar(context) ?: return null
        val startCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startMs = startCal.timeInMillis
        startCal.add(Calendar.DAY_OF_YEAR, daysAhead.coerceIn(1, 30))
        val endMs = startCal.timeInMillis

        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, startMs)
        ContentUris.appendId(builder, endMs)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Events.RRULE,
            CalendarContract.Events.RDATE,
        )
        val out = mutableListOf<Map<String, Any>>()
        val seen = mutableSetOf<Pair<Long, Long>>()
        return runCatching {
            context.contentResolver.query(
                builder.build(),
                projection,
                "${CalendarContract.Instances.CALENDAR_ID} = ? AND " +
                    "${CalendarContract.Events.DELETED} = 0 AND " +
                    "(${CalendarContract.Events.STATUS} IS NULL OR ${CalendarContract.Events.STATUS} != ?)",
                arrayOf(cal.id.toString(), CalendarContract.Events.STATUS_CANCELED.toString()),
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_ID)
                val titleIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
                val beginIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
                val endIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.END)
                val allDayIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.ALL_DAY)
                val calIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.CALENDAR_DISPLAY_NAME)

                val ruleIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.RRULE)
                val datesIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.RDATE)
                while (cursor.moveToNext() && out.size < 40) {
                    val eventId = cursor.getLong(idIdx)
                    val title = cursor.getString(titleIdx)?.trim().orEmpty()
                    val begin = cursor.getLong(beginIdx)
                    if (title.isEmpty() || !seen.add(eventId to begin)) continue
                    val recurring = !cursor.getString(ruleIdx).isNullOrBlank() ||
                        !cursor.getString(datesIdx).isNullOrBlank()
                    val end = cursor.getLong(endIdx)
                    val durMins = ((end - begin) / 60_000L).toInt().coerceIn(5, 720)
                    out.add(
                        mapOf(
                            "eventId" to eventId,
                            "title" to title,
                            "recurring" to recurring,
                            "startMs" to begin,
                            "endMs" to end,
                            "durationMinutes" to durMins,
                            "isAllDay" to (cursor.getInt(allDayIdx) == 1),
                            "calendarName" to cursor.getString(calIdx).orEmpty(),
                        )
                    )
                }
                out
            }
        }.onFailure { Log.w(TAG, "Failed to read upcoming calendar events", it) }.getOrNull()
    }

    /** Opens an existing or pre-filled new event inside Google Calendar (works without permission too!). */
    fun openInGoogleCalendar(
        context: Context,
        title: String,
        startMs: Long,
        durationMinutes: Int,
        eventId: Long? = null,
    ): Boolean {
        val intent = if (eventId != null && eventId > 0L) {
            Intent(
                Intent.ACTION_VIEW,
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId),
            )
        } else {
            val safeStart = if (startMs > 0L) startMs else System.currentTimeMillis() + 30 * 60_000L
            val safeEnd = safeStart + durationMinutes.coerceIn(5, 720) * 60_000L
            Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
                putExtra(CalendarContract.Events.TITLE, title.trim())
                putExtra(CalendarContract.Events.DESCRIPTION, "Linked from Mindful Daily To-Do")
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, safeStart)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, safeEnd)
            }
        }
        val hasGoogleCal = runCatching {
            context.packageManager.getPackageInfo(GOOGLE_CALENDAR_PACKAGE, 0)
            true
        }.getOrDefault(false)
        if (hasGoogleCal) intent.setPackage(GOOGLE_CALENDAR_PACKAGE)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return AppUtils.launchActivitySafely(context, intent)
    }
}
