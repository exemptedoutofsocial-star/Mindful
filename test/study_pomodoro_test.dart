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
  });
}
