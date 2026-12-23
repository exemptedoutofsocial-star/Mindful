package com.mindful.android.helpers.device

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
    fun requestAnkiPermission(activity: Activity): Boolean {
        if (hasAnkiPermission(activity)) return true
        return try {
            ActivityCompat.requestPermissions(
                activity,
                arrayOf(ANKI_PERMISSION),
                9041,
            )
            true
        } catch (e: Exception) {
            Log.e(TAG, "requestAnkiPermission: Failed to request permission", e)
            false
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
            return AnkiStatus(
                isInstalled = true,
                hasPermission = false,
                decks = emptyList(),
                error = "AnkiDroid database permission not granted.",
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
                error = if (decks.isEmpty()) "No Anki decks found." else null,
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "getStatus: Missing AnkiDroid permission", e)
            AnkiStatus(
                isInstalled = true,
                hasPermission = false,
                decks = emptyList(),
                error = "Permission denied by AnkiDroid. Allow Mindful in AnkiDroid settings.",
            )
        } catch (e: Exception) {
            Log.w(TAG, "getStatus: Failed to query AnkiDroid decks", e)
            AnkiStatus(
                isInstalled = true,
                hasPermission = true,
                decks = emptyList(),
                error = e.message ?: "Failed to query AnkiDroid.",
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
            (deckId > 0 && it.id == deckId) ||
                (deckName.isNotBlank() && it.name.equals(deckName, ignoreCase = true))
        }
        return match?.dueCount ?: -1
    }

    /**
     * Opens AnkiDroid (directly to the reviewer/deck picker when supported).
     */
    fun openAnkiDeck(context: Context, deckId: Long = -1L): Boolean {
        return try {
            val intent = if (deckId > 0) {
                Intent(Intent.ACTION_VIEW).apply {
                    setPackage(AppConstants.ANKIDROID_PACKAGE)
                    putExtra("deckId", deckId)
                }
            } else {
                context.packageManager.getLaunchIntentForPackage(AppConstants.ANKIDROID_PACKAGE)
            } ?: context.packageManager.getLaunchIntentForPackage(AppConstants.ANKIDROID_PACKAGE)
                ?: return false

            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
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
                .mapNotNull { it.trim().toIntOrNull() }
            if (nums.isEmpty()) -1 else nums.sum()
        }.getOrDefault(-1)
    }
}
