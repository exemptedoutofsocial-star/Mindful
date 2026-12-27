package com.mindful.android

import com.mindful.android.models.FocusSession
import com.mindful.android.models.PomodoroState
import com.mindful.android.models.StudyConfig
import com.mindful.android.models.StudyScheduleWindow
import com.mindful.android.services.accessibility.DeviceFeaturesManager
import com.mindful.android.services.accessibility.StudyContentManager
import com.mindful.android.services.accessibility.YoutubeChannelEngine
import com.mindful.android.utils.Utils
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyPolicyTest {
    private val monday = StudyScheduleWindow(
        id = "study", startTod = 17 * 60, endTod = 18 * 60, daysOfWeek = setOf(1),
    )
    private val config = StudyConfig(studySchedules = listOf(monday))

    private fun time(day: Int, hour: Int, minute: Int, second: Int = 0): Long =
        Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.JANUARY, day, hour, minute, second)
        }.timeInMillis

    @Test
    fun datedOccurrenceKeepsItsEndAcrossPrestartDelayAndExpiry() {
        val end = time(5, 18, 0)
        assertNull(config.promptOccurrence(time(5, 16, 54, 59)))
        assertEquals(end, config.promptOccurrence(time(5, 16, 55))?.endMs)
        assertEquals(end, config.promptOccurrence(time(5, 17, 10, 37))?.endMs)
        assertEquals(end, config.promptOccurrence(time(5, 17, 59, 59))?.endMs)
        assertNull(config.promptOccurrence(end))
        assertNull(config.promptOccurrence(time(6, 17, 30)))
    }

    @Test
    fun fallbackAlarmDoesNotSkipTheFinalSecond() {
        assertEquals(time(5, 16, 55), monday.nextAlarmEpochMs(time(5, 16, 54, 59)))
        assertEquals(time(5, 17, 0), monday.nextAlarmEpochMs(time(5, 16, 55)))
        assertEquals(time(5, 17, 10), monday.nextAlarmEpochMs(time(5, 17, 9, 59) + 999))
        assertEquals(time(12, 16, 55), monday.nextAlarmEpochMs(time(5, 17, 10)))
    }

    @Test
    fun overnightWindowUsesThePreviousWeekdayAndExactDeadline() {
        val window = monday.copy(startTod = 1435, endTod = 30, daysOfWeek = setOf(7))
        val cfg = StudyConfig(studySchedules = listOf(window))
        val afterMidnight = cfg.promptOccurrence(time(5, 0, 3, 4))!!
        assertEquals(time(4, 23, 55), afterMidnight.startMs)
        assertEquals(time(5, 0, 5), afterMidnight.fallbackMs)
        assertEquals(time(5, 0, 30), afterMidnight.endMs)
        assertNull(cfg.promptOccurrence(time(5, 0, 30)))
        assertTrue(window.covers(monday.copy(startTod = 0, endTod = 30)))
        assertFalse(window.covers(monday.copy(startTod = 0, endTod = 31)))
    }

    @Test
    fun invincibleRejectsShiftedHoursAndBroaderExemptions() {
        val shifted = monday.copy(startTod = 1080, endTod = 1140)
        assertTrue(config.copy(studySchedules = listOf(shifted)).weakens(config))
        val extended = monday.copy(startTod = 960)
        assertFalse(config.copy(studySchedules = listOf(extended)).weakens(config))
        val guarded = config.copy(
            morningAnkiMandatory = true, youtubeStudyEnabled = true,
            chatApps = setOf("chat"), chatReopenCooldownEnabled = true,
            chromeStudyAllowlistEnabled = true, scheduledChatEnabled = true,
            hourlyChatLimitEnabled = true,
        )
        assertFalse(guarded.weakens(guarded))
        assertTrue(guarded.copy(morningAnkiAllowlist = setOf("other")).weakens(guarded))
        assertTrue(guarded.copy(offlineLearningAllowlist = setOf("other")).weakens(guarded))
        assertTrue(guarded.copy(chatApps = emptySet()).weakens(guarded))
        assertTrue(guarded.copy(scheduledChatEnabled = false).weakens(guarded))
        assertTrue(guarded.copy(hourlyChatLimitMins = 11).weakens(guarded))
        assertTrue(guarded.copy(chromeAllowedSites = setOf("example.org")).weakens(guarded))
        assertTrue(guarded.copy(allowedYoutubeHandles = setOf("@extra")).weakens(guarded))
    }

    @Test
    fun runtimeGrantPromptIsDistinctFromPermissionSettings() {
        val controller = "com.android.permissioncontroller"
        assertTrue(DeviceFeaturesManager.isRuntimeGrantPrompt(
            controller, "com.android.permissioncontroller.permission.ui.GrantPermissionsActivity", false,
        ))
        assertTrue(DeviceFeaturesManager.isRuntimeGrantPrompt(controller, null, true))
        assertFalse(DeviceFeaturesManager.isRuntimeGrantPrompt(controller, "ManagePermissionsActivity", false))
        assertFalse(DeviceFeaturesManager.isRuntimeGrantPrompt("com.android.settings", null, true))
    }

    @Test
    fun cooldownAloneKeepsTheTrackerAliveOnlyForSelectedApps() {
        val chat = config.copy(chatApps = setOf("chat"))
        assertFalse(chat.needsChatTracking)
        assertTrue(chat.copy(chatReopenCooldownEnabled = true).needsChatTracking)
        assertTrue(chat.copy(hourlyChatLimitEnabled = true).needsChatTracking)
        assertTrue(chat.copy(scheduledChatEnabled = true).needsChatTracking)
        assertFalse(config.copy(chatReopenCooldownEnabled = true).needsChatTracking)
    }

    @Test
    fun browserLandingExceptionDoesNotAllowSearchOrRedirects() {
        assertTrue(StudyConfig.isBrowserLandingPage("https://www.google.com/"))
        assertFalse(StudyConfig.isBrowserLandingPage("google.com/search?q=anything"))
        assertFalse(StudyConfig.isBrowserLandingPage("google.com/url?url=example.org"))
        assertFalse(StudyConfig.isBrowserLandingPage("google.com.example.org"))
        assertNull(StudyConfig.parseStudyHost("https://example.org@other.test/"))
        assertTrue(Utils.isHostMatched("math.example.org", setOf("example.org")))
        assertFalse(Utils.isHostMatched("notexample.org", setOf("example.org")))
    }

    @Test
    fun youtubeMatchesExactIdsHandlesAndNamesWithoutLookalikePrefixes() {
        val id = "UC1234567890123456789012"
        val rules = config.copy(
            youtubeStudyEnabled = true, allowedYoutubeChannelIds = setOf(id),
            allowedYoutubeHandles = setOf("@learn"), allowedYoutubeChannelNames = setOf("study maths"),
        )
        val allowed = YoutubeChannelEngine.Verdict.ALLOWED
        val blocked = YoutubeChannelEngine.Verdict.BLOCKED
        fun verdict(identity: YoutubeChannelEngine.ChannelIdentity) =
            YoutubeChannelEngine.evaluateChannel(identity, rules)
        assertEquals(allowed, verdict(YoutubeChannelEngine.ChannelIdentity(channelIds = setOf(id))))
        assertEquals(allowed, verdict(YoutubeChannelEngine.ChannelIdentity(handles = setOf("@LeArN"))))
        assertEquals(allowed, verdict(YoutubeChannelEngine.ChannelIdentity(channelNames = setOf("Study Maths"))))
        assertEquals(blocked, verdict(YoutubeChannelEngine.ChannelIdentity(handles = setOf("@learner"))))
        assertEquals(blocked, verdict(YoutubeChannelEngine.ChannelIdentity(channelNames = setOf("Learn"))))
        assertEquals(blocked, verdict(YoutubeChannelEngine.ChannelIdentity(channelNames = setOf("Study Maths Extra"))))
    }

    @Test
    fun aStoredAllowlistCannotOpenAStudyExceptionInBlocklistMode() {
        val allowed = config.copy(allowedYoutubeHandles = setOf("@lectures"))
        assertTrue(allowed.canUseYoutubeStudyShortcut)
        assertFalse(config.canUseYoutubeStudyShortcut)
        assertFalse(allowed.copy(youtubeFilterMode = StudyConfig.YOUTUBE_MODE_BLOCKLIST).canUseYoutubeStudyShortcut)
    }

    @Test
    fun fullscreenApprovalNeedsTheSameTitleClientSurfaceAndRules() {
        val approval = StudyContentManager.Approval("youtube", false, "Physics", config, 100L)
        assertTrue(approval.validFor("youtube", false, "Physics", config, 101L))
        assertFalse(approval.validFor("youtube", false, null, config, 102L))
        assertFalse(approval.validFor("youtube", false, "New", config, 102L))
        assertFalse(approval.validFor("youtube", true, "Physics", config, 102L))
        assertFalse(approval.validFor("other", false, "Physics", config, 102L))
        assertFalse(approval.validFor("youtube", false, "Physics", config.copy(youtubeStudyEnabled = true), 102L))
        assertFalse(approval.validFor("youtube", false, "Physics", config, 99L))
        assertFalse(approval.validFor("youtube", false, "Physics", config, 1_800_100L))
    }

    @Test
    fun mediaCannotOverrideAnUnrelatedVisiblePlayer() {
        val visible = YoutubeChannelEngine.ChannelIdentity(
            handles = setOf("@lecture"), videoTitle = "Lesson", videoId = "12345678901",
        )
        assertTrue(visible.corroborates(visible.copy(handles = setOf("@LECTURE"))))
        assertFalse(visible.corroborates(visible.copy(videoTitle = "Next")))
        assertFalse(visible.corroborates(visible.copy(videoId = "10987654321")))
        assertFalse(visible.corroborates(visible.copy(handles = setOf("@unrelated"))))
        assertFalse(YoutubeChannelEngine.ChannelIdentity().corroborates(visible))
        assertFalse(visible.corroborates(YoutubeChannelEngine.ChannelIdentity()))
    }

    @Test
    fun invalidVideoKeyCompletesWithoutNetwork() {
        var callbacks = 0
        YoutubeChannelEngine.resolveVideoAsync(observer = this, videoId = "invalid") {
            callbacks++
            assertNull(it)
        }
        assertEquals(1, callbacks)
    }

    @Test
    fun searchPrefixesAndAmbiguousTitlesDoNotVerifyAnOwner() {
        val owner = YoutubeChannelEngine.ChannelResult(channelId = "first", name = "Teacher")
        val other = YoutubeChannelEngine.ChannelResult(channelId = "second", name = "Teacher Extra")
        val results = listOf("Physics Lesson" to owner, "Physics Lesson" to other)
        assertNull(YoutubeChannelEngine.matchingOwner(results, "Physics Lesson", ""))
        assertNull(YoutubeChannelEngine.matchingOwner(results, "Physics", "Teacher"))
        assertNull(YoutubeChannelEngine.matchingOwner(results, "Physics Lesson", "Teach"))
        assertEquals(owner, YoutubeChannelEngine.matchingOwner(results, "Physics  LESSON", "Teacher"))
    }

    @Test
    fun restoreUsesOriginalDeadlineAndNeverRestartsStoppedOrExpiredCycles() {
        val session = FocusSession(startTimeMsEpoch = 10_000L, durationSecs = 660)
        val cycle = PomodoroState(5, 1, 2, 1, "work", 310_000L, 0L, 10_000L)
        assertTrue(session.canResumeAt(310_000L, cycle))
        assertEquals("breakTime", cycle.reconcile(310_000L).phase)
        assertEquals(2, cycle.reconcile(370_000L).currentRound)
        assertFalse(session.canResumeAt(320_000L, cycle.copy(phase = "idle")))
        assertFalse(session.canResumeAt(670_000L, cycle))
        assertFalse(session.canResumeAt(310_000L, cycle.copy(cycleStartEpochMs = 70_000L)))
        assertTrue(session.canResumeAt(669_999L))
        assertFalse(session.canResumeAt(670_000L))
        assertTrue(session.copy(durationSecs = 0).canResumeAt(670_000L))
        assertFalse(FocusSession().canResumeAt(10_000L))
    }
}
