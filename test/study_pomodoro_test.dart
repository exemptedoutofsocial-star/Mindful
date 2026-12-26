import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:mindful/models/study_models.dart';

void main() {
  const start = 1000000;
  const initial = PomodoroState(
    workMinutes: 5,
    breakMinutes: 1,
    totalRounds: 3,
    phase: PomodoroPhase.work,
    phaseEndEpochMs: start + 300000,
    cycleStartEpochMs: start,
  );

  test('first work deadline enters break and logs only completed work', () {
    final state = initial.reconcileAt(start + 300000);
    expect(state.phase, PomodoroPhase.breakTime);
    expect(state.currentRound, 1);
    expect(state.totalWorkSecondsLogged, 300);
    expect(state.phaseEndEpochMs, start + 360000);
  });

  test('restore across several phases preserves round and deadlines', () {
    final restored = PomodoroState.fromJsonString(jsonEncode(initial.toJson()));
    final state = restored.reconcileAt(start + 720001);
    expect(state.phase, PomodoroPhase.work);
    expect(state.currentRound, 3);
    expect(state.totalWorkSecondsLogged, 600);
    expect(state.phaseEndEpochMs, start + 1020000);
    expect(state.cycleStartEpochMs, start);
  });

  test('completed cycle never logs breaks or double-counts later ticks', () {
    final state = initial.reconcileAt(start + 1020000);
    expect(state.phase, PomodoroPhase.completed);
    expect(state.totalWorkSecondsLogged, 900);
    expect(state.completedCycleWorkSeconds, 900);
    expect(state.plannedDurationSeconds, 1020);
    expect(state.reconcileAt(start + 2000000).totalWorkSecondsLogged, 900);
  });

  test('a partial work round contributes no completed work', () {
    final state = initial.reconcileAt(start + 200000);
    expect(state.completedCycleWorkSeconds, 0);
    expect(state, same(initial));
  });

  test('break and work deadlines are exact and never count break time', () {
    final beforeBreak = initial.reconcileAt(start + 299999);
    final breakState = initial.reconcileAt(start + 300000);
    final lastBreakMs = breakState.reconcileAt(start + 359999);
    final nextWork = breakState.reconcileAt(start + 360000);
    expect(beforeBreak.completedCycleWorkSeconds, 0);
    expect(lastBreakMs.phase, PomodoroPhase.breakTime);
    expect(lastBreakMs.completedCycleWorkSeconds, 300);
    expect(nextWork.phase, PomodoroPhase.work);
    expect(nextWork.currentRound, 2);
    expect(nextWork.completedCycleWorkSeconds, 300);
    expect(nextWork.totalWorkSecondsLogged, 300);
  });

  test('unrelated Focus sessions cannot match a persisted Pomodoro', () {
    expect(initial.matchesFocusSession(start, initial.plannedDurationSeconds), isTrue);
    expect(initial.matchesFocusSession(start + 30001, initial.plannedDurationSeconds), isFalse);
    expect(initial.matchesFocusSession(start, initial.plannedDurationSeconds + 1), isFalse);
    expect(const PomodoroState().matchesFocusSession(start, initial.plannedDurationSeconds), isFalse);
  });

  test('invalid persisted Pomodoro values cannot create an endless running phase', () {
    final restored = PomodoroState.fromJsonString(jsonEncode({
      'phase': 'work',
      'workMinutes': 0,
      'breakMinutes': -1,
      'totalRounds': 999,
      'currentRound': 999,
      'phaseEndEpochMs': 0,
    }));
    expect(restored.phase, PomodoroPhase.idle);
    expect(restored.workMinutes, 1);
    expect(restored.breakMinutes, 1);
    expect(restored.totalRounds, 12);
    expect(restored.currentRound, 12);
  });

  test('study configuration time and quota values stay within UI/native bounds', () {
    final restored = StudyConfig.fromJsonString(jsonEncode({
      'chatWindowStartTod': 1500,
      'chatWindowEndTod': -1,
      'hourlyChatLimitMins': 0,
      'morningPlannerTod': 10000,
    }));
    expect(restored.chatWindowStartTod, 1439);
    expect(restored.chatWindowEndTod, 0);
    expect(restored.hourlyChatLimitMins, 1);
    expect(restored.morningPlannerTod, 1439);
  });

  test('offline allowlist, recents blocking, and focus blackout launcher round-trip', () {
    const defaults = StudyConfig();
    expect(defaults.offlineLearningAllowlist, isEmpty);
    expect(defaults.offlineBlockRecents, isTrue);
    expect(defaults.focusBlackoutLauncherEnabled, isFalse);

    final updated = defaults.copyWith(
      offlineLearningAllowlist: ['com.ichi2.anki', 'com.google.android.apps.docs'],
      offlineBlockRecents: false,
      focusBlackoutLauncherEnabled: true,
    );
    final restored = StudyConfig.fromJsonString(jsonEncode(updated.toJson()));
    expect(restored.offlineLearningAllowlist, ['com.ichi2.anki', 'com.google.android.apps.docs']);
    expect(restored.offlineBlockRecents, isFalse);
    expect(restored.focusBlackoutLauncherEnabled, isTrue);
  });

  test('youtube channel names and strict metadata flag round-trip', () {
    const defaults = StudyConfig();
    expect(defaults.allowedYoutubeChannelNames, isEmpty);
    expect(defaults.youtubeBlockUnreadableMetadata, isFalse);

    final updated = defaults.copyWith(
      allowedYoutubeChannelNames: ['physics wallah', 'khan academy'],
      youtubeBlockUnreadableMetadata: true,
    );
    final restored = StudyConfig.fromJsonString(jsonEncode(updated.toJson()));
    expect(restored.allowedYoutubeChannelNames, ['physics wallah', 'khan academy']);
    expect(restored.youtubeBlockUnreadableMetadata, isTrue);
  });

  test('new focus safety, YouTube home block, boot autostart, and floating tools round-trip', () {
    const defaults = StudyConfig();
    expect(defaults.youtubeBlockHomeScreen, isTrue);
    expect(defaults.autostartOnBoot, isTrue);
    expect(defaults.blockPowerMenuDuringFocus, isTrue);
    expect(defaults.keepBottomBarBlockedInApps, isFalse);
    expect(defaults.floatingTimerEnabled, isTrue);
    expect(defaults.floatingBrainDumpEnabled, isTrue);

    final updated = defaults.copyWith(
      youtubeBlockHomeScreen: false,
      autostartOnBoot: false,
      blockPowerMenuDuringFocus: false,
      keepBottomBarBlockedInApps: true,
      floatingTimerEnabled: false,
      floatingBrainDumpEnabled: false,
    );
    final restored = StudyConfig.fromJsonString(jsonEncode(updated.toJson()));
    expect(restored.youtubeBlockHomeScreen, isFalse);
    expect(restored.autostartOnBoot, isFalse);
    expect(restored.blockPowerMenuDuringFocus, isFalse);
    expect(restored.keepBottomBarBlockedInApps, isTrue);
    expect(restored.floatingTimerEnabled, isFalse);
    expect(restored.floatingBrainDumpEnabled, isFalse);
  });

  test('compassionate streak uses weekly grace days and preserves XP and longest streak', () {
    final day1 = DateTime(2026, 12, 21); // Monday
    final day3 = DateTime(2026, 12, 23); // Wednesday (1 missed day -> covered by grace)
    final day8 = DateTime(2026, 12, 28); // Next Monday (4 missed days -> soft restart)

    final p1 = const StudyProgress(xpTotal: 60).withCompassionateActivity(day1);
    expect(p1.streakCurrent, 1);
    expect(p1.streakGraceDaysLeft, 2);

    final p2 = p1.withCompassionateActivity(day3);
    expect(p2.streakCurrent, 2);
    expect(p2.streakLongest, 2);
    expect(p2.streakGraceDaysLeft, 1);

    final p3 = p2.withCompassionateActivity(day8).withUnlockedRewards();
    expect(p3.streakCurrent, 1);
    expect(p3.streakLongest, 2);
    expect(p3.xpTotal, 60);
    expect(p3.unlockedRewards, containsAll(['first_step', 'calm_catcher']));
  });

  test('StudyProgress and DailyTodoItem stay backward compatible with old JSON', () {
    final legacyTodos = DailyTodoItem.listFromJsonString(jsonEncode([
      {'id': '1', 'title': 'Read chapter 3', 'isDone': false, 'createdAtMs': 123},
    ]));
    expect(legacyTodos.length, 1);
    expect(legacyTodos.first.completedDateKey, isNull);

    final progress = StudyProgress.fromJsonString(jsonEncode({
      'dailyTodoGoal': 99,
      'xpTotal': 250,
      'todoHeatmap': {'2026-12-24': 4, '2026-12-23': 0},
      'brainDumpItems': [
        {'id': 'b1', 'text': 'Check exam timetable', 'createdAtMs': 555, 'archived': false},
      ],
    }));
    expect(progress.dailyTodoGoal, 12);
    expect(progress.level, 3);
    expect(progress.xpIntoLevel, 50);
    expect(progress.todoHeatmap, {'2026-12-24': 4});
    expect(progress.brainDumpItems.single.text, 'Check exam timetable');
    expect(progress.brainDumpItems.single.tag, 'Idea');
  });

  test('transition warnings, anti-drift, reopen cooldown, tagged dumps, delay vault & subject tags round-trip', () {
    const defaults = StudyConfig();
    expect(defaults.transitionWarningsEnabled, isTrue);
    expect(defaults.antiDriftPulseEnabled, isTrue);
    expect(defaults.antiDriftPulseMins, 15);
    expect(defaults.chatReopenCooldownEnabled, isFalse);
    expect(defaults.chatReopenCooldownMins, 10);
    expect(defaults.topThreeTodosOnly, isTrue);
    expect(defaults.activeSubjectTag, 'Class 11');

    final updatedCfg = defaults.copyWith(
      antiDriftPulseMins: 20,
      ifThenCue: 'After Anki -> Maths Ch 1',
      chatReopenCooldownEnabled: true,
      chatReopenCooldownMins: 12,
      settingsEditCooldownEnabled: true,
      settingsEditMaxPerDay: 2,
      activeSubjectTag: 'JLPT N4',
    );
    final restoredCfg = StudyConfig.fromJsonString(jsonEncode(updatedCfg.toJson()));
    expect(restoredCfg.antiDriftPulseMins, 20);
    expect(restoredCfg.ifThenCue, 'After Anki -> Maths Ch 1');
    expect(restoredCfg.chatReopenCooldownEnabled, isTrue);
    expect(restoredCfg.chatReopenCooldownMins, 12);
    expect(restoredCfg.settingsEditCooldownEnabled, isTrue);
    expect(restoredCfg.activeSubjectTag, 'JLPT N4');

    final vault = DelayVaultItem(
      id: 'v1',
      draftText: 'Wait before texting',
      createdAtMs: 1000,
      unlockAtMs: 901000,
    );
    expect(vault.isUnlockedAt(1000), isFalse);
    expect(vault.isUnlockedAt(901000), isTrue);
    expect(vault.remainingSecondsAt(841000), 60);

    final prog = StudyProgress.fromJsonString(jsonEncode(StudyProgress(
      brainDumpItems: [
        const BrainDumpItem(id: 'k1', text: '読む (よむ)', tag: 'Kanji', createdAtMs: 1),
      ],
      subjectFocusMinutes: const {'Class 11': 50, 'JLPT N4': 25},
      delayVaultItems: [vault],
      settingsEditsDateKey: '2026-12-24',
      settingsEditsCount: 2,
    ).toJson()));
    expect(prog.brainDumpItems.single.tag, 'Kanji');
    expect(prog.subjectFocusMinutes['JLPT N4'], 25);
    expect(prog.delayVaultItems.single.draftText, 'Wait before texting');
    expect(prog.settingsEditsToday('2026-12-24'), 2);
    expect(prog.settingsEditsToday('2026-12-25'), 0);
  });

  test('customSubjects, notification shade block flags, and total study time helpers', () {
    const cfg = StudyConfig(
      customSubjects: ['Physics', 'Maths', 'JLPT N4'],
      activeSubjectTag: 'Physics',
      blockNotificationShadeInFocus: true,
      blockNotificationShadeInPomodoro: false,
      blockNotificationShadeInOffline: true,
    );
    final decoded = StudyConfig.fromJsonString(jsonEncode(cfg.toJson()));
    expect(decoded.customSubjects, ['Physics', 'Maths', 'JLPT N4']);
    expect(decoded.availableSubjects, ['Physics', 'Maths', 'JLPT N4']);
    expect(decoded.activeSubjectTag, 'Physics');
    expect(decoded.blockNotificationShadeInFocus, isTrue);
    expect(decoded.blockNotificationShadeInPomodoro, isFalse);
    expect(decoded.blockNotificationShadeInOffline, isTrue);

    // Fallback and deduplication when malformed/empty
    final fallback = StudyConfig.fromJsonString('{"customSubjects":["", "  "]}');
    expect(fallback.availableSubjects, StudyConfig.defaultSubjects);
    final dedup = StudyConfig.fromJsonString(
      '{"customSubjects":["Physics","physics","Kanji"]}',
    );
    expect(dedup.customSubjects, ['Physics', 'Kanji']);

    const progress = StudyProgress(
      subjectFocusMinutes: {'Physics': 75, 'Kanji': 45, 'Old': 10},
    );
    expect(progress.totalSubjectFocusMinutes, 130);
    expect(StudyProgress.formatMinutes(0), '0m');
    expect(StudyProgress.formatMinutes(45), '45m');
    expect(StudyProgress.formatMinutes(60), '1h');
    expect(StudyProgress.formatMinutes(130), '2h 10m');
  });

  test('dailyFocusMinutes and dailySubjectMinutes monthly stats round-trip', () {
    final progress = StudyProgress(
      todoHeatmap: const {
        '2026-12-24': 2,
        '2026-12-25': 1,
        '2026-11-30': 3,
      },
      dailyFocusMinutes: const {
        '2026-12-24': 75,
        '2026-12-25': 45,
        '2026-11-30': 60,
      },
      dailySubjectMinutes: const {
        '2026-12-24': {'Maths': 50, 'Japanese': 25},
        '2026-12-25': {'Hindi': 45},
        '2026-11-30': {'Maths': 60},
      },
    );

    final decoded = StudyProgress.fromJsonString(jsonEncode(progress.toJson()));
    expect(decoded.focusedMinutesOn('2026-12-24'), 75);
    expect(decoded.subjectMinutesOn('2026-12-24')['Maths'], 50);
    expect(decoded.focusedMinutesInMonth(2026, 12), 120);
    expect(decoded.tasksDoneInMonth(2026, 12), 3);
    expect(decoded.activeDaysInMonth(2026, 12), 2);
    expect(decoded.bestDayFocusMinutesInMonth(2026, 12), 75);
    final decSubjects = decoded.subjectMinutesInMonth(2026, 12);
    expect(decSubjects['Maths'], 50);
    expect(decSubjects['Japanese'], 25);
    expect(decSubjects['Hindi'], 45);
    expect(decSubjects.containsKey('Other'), isFalse);

    // Older JSON missing daily maps defaults cleanly
    final oldDecoded = StudyProgress.fromJsonString('{"xpTotal":100}');
    expect(oldDecoded.dailyFocusMinutes, isEmpty);
    expect(oldDecoded.dailySubjectMinutes, isEmpty);
    expect(oldDecoded.focusedMinutesInMonth(2026, 12), 0);
  });

  test('youtube filterMode, blocklist, saved channel entries, and avatar sanitization round-trip', () {
    const cfg = StudyConfig(
      youtubeStudyEnabled: true,
      youtubeFilterMode: StudyConfig.youtubeModeBlocklist,
      allowedYoutubeChannelIds: ['UCiGyWN6DEbnj2alu7iapuKQ'],
      blockedYoutubeChannelIds: ['UCX6OQ3DkcsbYNE6H8uQQuVA'],
      blockedYoutubeHandles: ['@mrbeast'],
      blockedYoutubeChannelNames: ['mrbeast'],
      youtubeSavedChannels: [
        YoutubeChannelEntry(
          channelId: 'UCX6OQ3DkcsbYNE6H8uQQuVA',
          handle: '@mrbeast',
          name: 'MrBeast',
          subscriberText: '300M subscribers',
          avatarUrl: 'https://yt3.ggpht.com/avatar.jpg',
          verified: true,
          listType: 'block',
        ),
        YoutubeChannelEntry(
          channelId: 'UCiGyWN6DEbnj2alu7iapuKQ',
          handle: '@physicswallah',
          name: 'Physics Wallah',
          avatarUrl: 'http://insecure.example/pic.jpg',
          listType: 'allow',
        ),
      ],
    );
    final decoded = StudyConfig.fromJsonString(jsonEncode(cfg.toJson()));
    expect(decoded.youtubeFilterMode, StudyConfig.youtubeModeBlocklist);
    expect(decoded.blockedYoutubeChannelIds, ['UCX6OQ3DkcsbYNE6H8uQQuVA']);
    expect(decoded.blockedYoutubeHandles, ['@mrbeast']);
    expect(decoded.blockedYoutubeChannelNames, ['mrbeast']);
    expect(decoded.youtubeSavedChannels.length, 2);
    expect(decoded.youtubeSavedChannels.first.verified, isTrue);
    expect(decoded.youtubeSavedChannels.first.avatarUrl, 'https://yt3.ggpht.com/avatar.jpg');
    expect(decoded.youtubeSavedChannels.last.avatarUrl, isEmpty);
    expect(decoded.youtubeSavedChannels.last.identityKey, 'id:UCiGyWN6DEbnj2alu7iapuKQ');

    // Legacy JSON defaults cleanly to allowlist with empty blocklists & PiP block ON
    final legacy = StudyConfig.fromJsonString('{"youtubeStudyEnabled":true}');
    expect(legacy.youtubeFilterMode, StudyConfig.youtubeModeAllowlist);
    expect(legacy.blockedYoutubeChannelIds, isEmpty);
    expect(legacy.youtubeSavedChannels, isEmpty);
    expect(legacy.youtubeBlockPipOutsideApp, isTrue);

    final pipOff = StudyConfig.fromJsonString(
      jsonEncode(legacy.copyWith(youtubeBlockPipOutsideApp: false).toJson()),
    );
    expect(pipOff.youtubeBlockPipOutsideApp, isFalse);
  });

  test('youtubeBlockComments default ON and StudyScheduleWindow same-day/overnight round-trip', () {
    const defaults = StudyConfig();
    expect(defaults.youtubeBlockComments, isTrue);
    expect(defaults.studySchedules, isEmpty);

    const evening = StudyScheduleWindow(
      id: 'w1',
      label: 'Maths Block',
      startTod: 17 * 60,
      endTod: 18 * 60 + 30,
      mode: StudyScheduleWindow.modeFocus,
      usePomodoro: true,
      daysOfWeek: [1, 2, 3, 4, 5],
      isEnabled: true,
    );
    expect(evening.durationMinutes, 90);
    expect(evening.remainingMinutesAt(1, 7, 17 * 60 + 15), 75);
    expect(evening.remainingMinutesAt(6, 5, 17 * 60 + 15), 0); // Sat off
    expect(evening.remainingMinutesAt(1, 7, 18 * 60 + 30), 0); // exact end

    const overnight = StudyScheduleWindow(
      id: 'w2',
      label: 'Night Revision',
      startTod: 23 * 60,
      endTod: 1 * 60,
      mode: StudyScheduleWindow.modeOffline,
      daysOfWeek: [1],
      isEnabled: true,
    );
    expect(overnight.durationMinutes, 120);
    expect(overnight.remainingMinutesAt(1, 7, 23 * 60 + 30), 90);
    expect(overnight.remainingMinutesAt(2, 1, 30), 30); // Tue 00:30 from Mon
    expect(overnight.remainingMinutesAt(3, 2, 30), 0);

    final cfg = defaults.copyWith(
      youtubeBlockComments: false,
      studySchedules: const [evening, overnight],
    );
    final decoded = StudyConfig.fromJsonString(jsonEncode(cfg.toJson()));
    expect(decoded.youtubeBlockComments, isFalse);
    expect(decoded.studySchedules.length, 2);
    expect(decoded.studySchedules.first.label, 'Maths Block');
    expect(decoded.studySchedules.first.usePomodoro, isTrue);
    expect(decoded.studySchedules.last.mode, StudyScheduleWindow.modeOffline);
    expect(decoded.studySchedules.last.usePomodoro, isFalse);
    expect(decoded.studySchedules.last.daysOfWeek, [1]);

    // Pomodoro window fitting stays mathematically consistent with logging.
    const basePomo = PomodoroState(workMinutes: 25, breakMinutes: 5, totalRounds: 4);
    final fit90 = basePomo.fitForWindowMinutes(90);
    expect(fit90.workMinutes, 25);
    expect(fit90.totalRounds, 3);
    expect(fit90.plannedDurationSeconds, 85 * 60);
    final fitShort = basePomo.fitForWindowMinutes(15);
    expect(fitShort.workMinutes, 15);
    expect(fitShort.totalRounds, 1);
    expect(fitShort.plannedDurationSeconds, 15 * 60);
  });

  test('DailyTodoItem calendar due time and link fields stay backward compatible', () {
    final oldList = DailyTodoItem.listFromJsonString(
      '[{"id":"legacy","title":"Revise Kanji","isDone":false,"createdAtMs":1000}]',
    );
    expect(oldList.length, 1);
    expect(oldList.first.dueEpochMs, isNull);
    expect(oldList.first.durationMinutes, 30);
    expect(oldList.first.calendarEventId, isNull);
    expect(oldList.first.fromCalendar, isFalse);
    expect(oldList.first.formattedDueTime, isNull);

    final due = DateTime(2026, 12, 26, 17, 30).millisecondsSinceEpoch;
    final linked = DailyTodoItem(
      id: 'cal_42',
      title: 'Maths Revision',
      createdAtMs: 2000,
      dueEpochMs: due,
      durationMinutes: 60,
      calendarEventId: 42,
      fromCalendar: true,
    );
    final roundTrip = DailyTodoItem.listFromJsonString(
      jsonEncode([linked.toJson()]),
    ).single;
    expect(roundTrip.dueEpochMs, due);
    expect(roundTrip.durationMinutes, 60);
    expect(roundTrip.calendarEventId, 42);
    expect(roundTrip.fromCalendar, isTrue);
    expect(roundTrip.formattedDueTime, isNotNull);
    expect(roundTrip.formattedDueTime, contains('17:30'));
  });
}
