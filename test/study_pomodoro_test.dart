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
}
