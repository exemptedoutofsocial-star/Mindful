package com.mindful.android.models

import org.json.JSONObject

/** Mirrors the persisted Dart Pomodoro state (no database migration). */
data class PomodoroState(
    val workMinutes: Int,
    val breakMinutes: Int,
    val totalRounds: Int,
    val currentRound: Int,
    val phase: String,
    val phaseEndEpochMs: Long,
    val totalWorkSecondsLogged: Long,
    val cycleStartEpochMs: Long,
) {
    val isRunning get() = phase == "work" || phase == "breakTime"
    fun toJson(): String = JSONObject()
        .put("workMinutes", workMinutes)
        .put("breakMinutes", breakMinutes)
        .put("totalRounds", totalRounds)
        .put("currentRound", currentRound)
        .put("phase", phase)
        .put("phaseEndEpochMs", phaseEndEpochMs)
        .put("totalWorkSecondsLogged", totalWorkSecondsLogged)
        .put("cycleStartEpochMs", cycleStartEpochMs)
        .toString()
    fun matchesFocusSession(session: FocusSession): Boolean =
        cycleStartEpochMs > 0L && kotlin.math.abs(session.startTimeMsEpoch - cycleStartEpochMs) <= 30_000L &&
            session.durationSecs == (workMinutes * totalRounds + breakMinutes * (totalRounds - 1)) * 60

    fun reconcile(now: Long): PomodoroState {
        var next = this
        while (next.isRunning && next.phaseEndEpochMs > 0L && now >= next.phaseEndEpochMs) {
            next = if (next.phase == "work") {
                val logged = next.totalWorkSecondsLogged + next.workMinutes * 60L
                if (next.currentRound >= next.totalRounds) {
                    next.copy(phase = "completed", phaseEndEpochMs = 0L, totalWorkSecondsLogged = logged)
                } else {
                    next.copy(phase = "breakTime",
                        phaseEndEpochMs = next.phaseEndEpochMs + next.breakMinutes * 60_000L,
                        totalWorkSecondsLogged = logged)
                }
            } else {
                next.copy(phase = "work", currentRound = next.currentRound + 1,
                    phaseEndEpochMs = next.phaseEndEpochMs + next.workMinutes * 60_000L)
            }
        }
        return next
    }

    companion object {
        fun fromJson(raw: String): PomodoroState? = runCatching {
            val obj = JSONObject(raw)
            PomodoroState(
                obj.optInt("workMinutes", 25),
                obj.optInt("breakMinutes", 5),
                obj.optInt("totalRounds", 4),
                obj.optInt("currentRound", 1),
                obj.optString("phase", "idle"),
                obj.optLong("phaseEndEpochMs", 0L),
                obj.optLong("totalWorkSecondsLogged", 0L),
                obj.optLong("cycleStartEpochMs", 0L),
            ).takeIf {
                it.workMinutes in 1..120 && it.breakMinutes in 1..30 &&
                    it.totalRounds in 1..12 && it.currentRound in 1..it.totalRounds &&
                    it.phase in setOf("idle", "work", "breakTime", "completed") &&
                    (!it.isRunning || it.phaseEndEpochMs > 0L) && it.totalWorkSecondsLogged >= 0L
            }
        }.getOrNull()
    }
}
