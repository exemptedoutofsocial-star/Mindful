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

    /** Picks the best writable calendar, strongly preferring the primary Google Calendar account. */
    fun findBestCalendar(context: Context): CalendarInfo? {
        if (!hasPermission(context)) return null
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        val selection = "${CalendarContract.Calendars.VISIBLE} = 1 AND " +
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?"
        val selectionArgs = arrayOf(
            CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()
        )
        var best: CalendarInfo? = null
        var bestScore = -1
        runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars._ID)
                val nameIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
                val acctIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars.ACCOUNT_NAME)
                val typeIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars.ACCOUNT_TYPE)
                val primaryIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars.IS_PRIMARY)

                while (cursor.moveToNext()) {
                    val acctType = cursor.getString(typeIdx).orEmpty()
                    val isPrimary = cursor.getInt(primaryIdx) == 1
                    val score = when {
                        acctType == "com.google" && isPrimary -> 100
                        acctType == "com.google" -> 80
                        isPrimary -> 50
                        else -> 10
                    }
                    if (score > bestScore) {
                        bestScore = score
                        best = CalendarInfo(
                            id = cursor.getLong(idIdx),
                            displayName = cursor.getString(nameIdx).orEmpty().ifBlank { "Calendar" },
                            accountName = cursor.getString(acctIdx).orEmpty(),
                            accountType = acctType,
                        )
                    }
                }
            }
        }.onFailure { Log.w(TAG, "Failed to query calendars", it) }
        return best
    }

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
        description: String = "Synced from Mindful Daily To-Do",
    ): Long? {
        if (!hasPermission(context) || title.isBlank() || startMs <= 0L) return null
        val safeDuration = durationMinutes.coerceIn(5, 720)
        val endMs = startMs + safeDuration * 60_000L
        val tzId = TimeZone.getDefault().id
        val values = ContentValues().apply {
            put(CalendarContract.Events.TITLE, title.trim())
            put(CalendarContract.Events.DESCRIPTION, description)
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, endMs)
            put(CalendarContract.Events.EVENT_TIMEZONE, tzId)
        }

        // Update existing linked event when valid
        if (existingEventId != null && existingEventId > 0L) {
            val updated = runCatching {
                val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, existingEventId)
                context.contentResolver.update(uri, values, null, null)
            }.getOrDefault(0)
            if (updated > 0) return existingEventId
        }

        val cal = findBestCalendar(context) ?: return null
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
        return runCatching {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            context.contentResolver.delete(uri, null, null) > 0
        }.onFailure { Log.w(TAG, "Failed to delete calendar event $eventId", it) }.getOrDefault(false)
    }

    /** Pulls upcoming events (today through [daysAhead] days) from synced calendars. */
    fun getUpcomingEvents(context: Context, daysAhead: Int = 7): List<Map<String, Any>> {
        if (!hasPermission(context)) return emptyList()
        val startCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startMs = startCal.timeInMillis
        val endMs = startMs + daysAhead.coerceIn(1, 30) * 86_400_000L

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
        )
        val out = mutableListOf<Map<String, Any>>()
        val seenIds = mutableSetOf<Long>()
        runCatching {
            context.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_ID)
                val titleIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
                val beginIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
                val endIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.END)
                val allDayIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.ALL_DAY)
                val calIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.CALENDAR_DISPLAY_NAME)

                while (cursor.moveToNext() && out.size < 40) {
                    val eventId = cursor.getLong(idIdx)
                    val title = cursor.getString(titleIdx)?.trim().orEmpty()
                    if (title.isEmpty() || !seenIds.add(eventId)) continue
                    val begin = cursor.getLong(beginIdx)
                    val end = cursor.getLong(endIdx)
                    val durMins = ((end - begin) / 60_000L).toInt().coerceIn(5, 720)
                    out.add(
                        mapOf(
                            "eventId" to eventId,
                            "title" to title,
                            "startMs" to begin,
                            "endMs" to end,
                            "durationMinutes" to durMins,
                            "isAllDay" to (cursor.getInt(allDayIdx) == 1),
                            "calendarName" to cursor.getString(calIdx).orEmpty(),
                        )
                    )
                }
            }
        }.onFailure { Log.w(TAG, "Failed to read upcoming calendar events", it) }
        return out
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
