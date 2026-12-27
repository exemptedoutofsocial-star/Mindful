package com.mindful.android.helpers.device

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.mindful.android.AppConstants

/**
 * Integrates with AnkiDroid's documented FlashCardsContract ContentProvider
 * to list decks, check due card counts, and launch a target deck.
 */
object AnkiHelper {
    private const val TAG = "Mindful.AnkiHelper"
    const val ANKI_PERMISSION = "com.ichi2.anki.permission.READ_WRITE_DATABASE"
    const val PERMISSION_REQUEST_CODE = 9041
    enum class PermissionLaunch { DIALOG, SETTINGS, GRANTED, FAILED }
    private const val PERMISSION_REQUESTED = "ankiPermissionRequested"
    private val DECKS_URI: Uri = Uri.parse("content://com.ichi2.anki.flashcards/decks")
    private val SELECTED_DECK_URI: Uri =
        Uri.parse("content://com.ichi2.anki.flashcards/selected_deck")

    data class AnkiDeckInfo(
        val id: Long,
        val name: String,
        val dueCount: Int,
    )

    data class AnkiStatus(
        val isInstalled: Boolean,
        val hasPermission: Boolean,
        val decks: List<AnkiDeckInfo>,
        val error: String? = null,
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "isInstalled" to isInstalled,
            "hasPermission" to hasPermission,
            "decks" to decks.map {
                mapOf(
                    "id" to it.id,
                    "name" to it.name,
                    "dueCount" to it.dueCount,
                )
            },
            "error" to error,
        )
    }

    fun isAnkiInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(AppConstants.ANKIDROID_PACKAGE, 0)
        true
    }.getOrDefault(false)

    fun hasAnkiPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, ANKI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Triggers Android's runtime permission prompt for AnkiDroid's dangerous
     * `READ_WRITE_DATABASE` permission.
     */
    fun requestAnkiPermission(activity: Activity): PermissionLaunch {
        if (!isAnkiInstalled(activity)) {
            Log.w(TAG, "requestAnkiPermission: AnkiDroid is not installed")
            return PermissionLaunch.FAILED
        }
        if (hasAnkiPermission(activity)) {
            Log.d(TAG, "requestAnkiPermission: Already granted")
            return PermissionLaunch.GRANTED
        }
        val prefs = activity.getSharedPreferences("ankiPermission", Context.MODE_PRIVATE)
        return try {
            if (prefs.getBoolean(PERMISSION_REQUESTED, false) &&
                !ActivityCompat.shouldShowRequestPermissionRationale(activity, ANKI_PERMISSION)
            ) {
                Log.w(TAG, "requestAnkiPermission: Dialog suppressed or permanently denied; opening App Info")
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.packageName, null)))
                PermissionLaunch.SETTINGS
            } else {
                Log.d(TAG, "requestAnkiPermission: Requesting runtime database permission")
                ActivityCompat.requestPermissions(activity, arrayOf(ANKI_PERMISSION), PERMISSION_REQUEST_CODE)
                prefs.edit().putBoolean(PERMISSION_REQUESTED, true).apply()
                PermissionLaunch.DIALOG
            }
        } catch (e: Exception) {
            Log.e(TAG, "requestAnkiPermission: Failed to request permission", e)
            PermissionLaunch.FAILED
        }
    }

    /**
     * Queries AnkiDroid for available decks and their remaining due counts.
     * Note: AnkiDroid stores counts as a JSON array [new, learn, review] in `deck_count`
     * when supported, or -1 if unavailable.
     */
    fun getStatus(context: Context): AnkiStatus {
        val installed = isAnkiInstalled(context)
        if (!installed) {
            return AnkiStatus(
                isInstalled = false,
                hasPermission = false,
                decks = emptyList(),
                error = "AnkiDroid is not installed.",
            )
        }
        val granted = hasAnkiPermission(context)
        if (!granted) {
            Log.d(TAG, "getStatus: Runtime database permission not granted")
            return AnkiStatus(
                isInstalled = true,
                hasPermission = false,
                decks = emptyList(),
                error = "Database permission not granted. If no dialog appears, open Mindful App Info > Permissions and allow AnkiDroid database access.",
            )
        }

        val decks = mutableListOf<AnkiDeckInfo>()
        return try {
            context.contentResolver.query(
                DECKS_URI,
                arrayOf("deck_id", "deck_name", "deck_count"),
                null,
                null,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex("deck_id")
                val nameIdx = cursor.getColumnIndex("deck_name")
                val countIdx = cursor.getColumnIndex("deck_count")
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                    val due = if (countIdx >= 0) parseDeckCount(cursor.getString(countIdx)) else -1
                    if (id >= 0 && name.isNotBlank()) {
                        decks.add(AnkiDeckInfo(id = id, name = name, dueCount = due))
                    }
                }
            }
            AnkiStatus(
                isInstalled = true,
                hasPermission = true,
                decks = decks,
                error = if (decks.isEmpty()) "No accessible decks. Enable database access in AnkiDroid settings and create or import a deck, then refresh." else null,
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "getStatus: Missing AnkiDroid permission", e)
            AnkiStatus(
                isInstalled = true,
                hasPermission = true,
                decks = emptyList(),
                error = "Android permission is granted, but AnkiDroid denied database access. Enable database access in AnkiDroid settings.",
            )
        } catch (e: Exception) {
            Log.w(TAG, "getStatus: Failed to query AnkiDroid decks", e)
            AnkiStatus(
                isInstalled = true,
                hasPermission = true,
                decks = emptyList(),
                error = "Unable to read AnkiDroid decks. Check its database access setting and refresh.",
            )
        }
    }

    /**
     * Returns the number of due cards for the specified deck ID or name, or -1 if unavailable.
     */
    fun getDueCountForDeck(context: Context, deckId: Long, deckName: String): Int {
        val status = getStatus(context)
        if (!status.isInstalled || !status.hasPermission) return -1
        val match = status.decks.firstOrNull {
            if (deckId > 0) it.id == deckId
            else deckName.isNotBlank() && it.name.equals(deckName, ignoreCase = true)
        }
        return match?.dueCount ?: -1
    }

    /**
     * Opens AnkiDroid reliably from both Activities and background overlay Services.
     */
    fun openAnkiDeck(context: Context, deckId: Long = -1L): Boolean {
        if (!isAnkiInstalled(context)) {
            Log.w(TAG, "openAnkiDeck: AnkiDroid is not installed")
            return false
        }
        return try {
            val launchIntent = context.packageManager
                .getLaunchIntentForPackage(AppConstants.ANKIDROID_PACKAGE)
                ?.apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    )
                    if (deckId > 0) {
                        putExtra("deckId", deckId)
                    }
                }
            if (launchIntent != null && com.mindful.android.utils.AppUtils.launchActivitySafely(context, launchIntent)) {
                return true
            }
            val fallback = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(AppConstants.ANKIDROID_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val resolved = fallback.resolveActivity(context.packageManager) ?: return false
            fallback.component = resolved
            com.mindful.android.utils.AppUtils.launchActivitySafely(context, fallback)
        } catch (e: Exception) {
            Log.e(TAG, "openAnkiDeck: Failed to launch AnkiDroid", e)
            false
        }
    }

    private fun parseDeckCount(raw: String?): Int {
        if (raw.isNullOrBlank()) return -1
        return runCatching {
            val nums = raw.trim('[', ']', ' ')
                .split(',')
                .map { it.trim().toIntOrNull() ?: return -1 }
            if (nums.size != 3 || nums.any { it < 0 }) -1
            else nums.sumOf { it.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }.getOrDefault(-1)
    }
}
