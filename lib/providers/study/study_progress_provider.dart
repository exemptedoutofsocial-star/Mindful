import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/models/study_models.dart';

final studyProgressProvider =
    StateNotifierProvider<StudyProgressNotifier, StudyProgress>(
  (ref) => StudyProgressNotifier(),
);

class StudyProgressNotifier extends StateNotifier<StudyProgress> {
  late final Future<void> _ready;
  Future<void> _pending = Future.value();

  StudyProgressNotifier() : super(const StudyProgress()) {
    _ready = load();
  }

  Future<void> load() async {
    final before = state;
    final raw = await MethodChannelService.instance.getStudyProgressJson();
    if (mounted && identical(state, before)) {
      state = StudyProgress.fromJsonString(raw).withUnlockedRewards();
    }
  }

  Future<bool> _mutate(StudyProgress Function(StudyProgress) change) {
    final operation = _pending.then((_) async {
      await _ready;
      if (!mounted) return false;
      // Native focus logging and floating notes can change progress while
      // Flutter is editing it. Reapply the edit to the latest snapshot.
      final channel = MethodChannelService.instance;
      for (var attempt = 0; attempt < 3; attempt++) {
        final raw = await channel.getStudyProgressJson();
        final next = change(StudyProgress.fromJsonString(raw)).withUnlockedRewards();
        final saved = await channel.saveStudyProgressJson(
          jsonEncode(next.toJson()),
          expected: raw,
        );
        if (saved) {
          if (mounted) state = next;
          return true;
        }
      }
      await load();
      return false;
    });
    _pending = operation.then<void>(
      (_) {},
      onError: (Object error, StackTrace stackTrace) {},
    );
    return operation;
  }

  Future<bool> recordTodoToggled({
    required String taskId,
    required bool nowDone,
    required String dateKey,
  }) =>
      _mutate((p) {
        final heatmap = Map<String, int>.from(p.todoHeatmap);
        var xp = p.xpTotal;
        var rewarded = [...p.rewardedTaskIds];
        var next = p;

        if (nowDone) {
          heatmap[dateKey] = (heatmap[dateKey] ?? 0) + 1;
          // Anti-farming & anti-OCD: award XP once per unique task ID
          if (!rewarded.contains(taskId)) {
            xp += 15;
            rewarded.add(taskId);
            if (rewarded.length > 500) {
              rewarded = rewarded.sublist(rewarded.length - 500);
            }
          }
          next = next.withCompassionateActivity(DateTime.now());
        } else {
          final current = heatmap[dateKey] ?? 0;
          if (current <= 1) {
            heatmap.remove(dateKey);
          } else {
            heatmap[dateKey] = current - 1;
          }
        }
        return next.copyWith(
          todoHeatmap: heatmap,
          xpTotal: xp,
          rewardedTaskIds: rewarded,
        );
      });

  Future<bool> awardXp(int amount, {bool countStreakActivity = false}) =>
      _mutate((p) {
        if (amount <= 0) return p;
        final base = countStreakActivity
            ? p.withCompassionateActivity(DateTime.now())
            : p;
        return base.copyWith(xpTotal: base.xpTotal + amount);
      });

  Future<bool> setDailyGoal(int goal) =>
      _mutate((p) => p.copyWith(dailyTodoGoal: goal.clamp(1, 12).toInt()));

  Future<bool> markDoneForToday() => _mutate((p) {
        final todayKey = StudyProgress.dateKeyOf(DateTime.now());
        if (p.doneForTodayDateKey == todayKey) {
          return p.copyWith(doneForTodayDateKey: '');
        }
        // Reward healthy stopping instead of endless perfectionist tweaking.
        final bonus = p.lastDoneRewardDateKey == todayKey ? 0 : 10;
        return p.withCompassionateActivity(DateTime.now()).copyWith(
              doneForTodayDateKey: todayKey,
              lastDoneRewardDateKey: todayKey,
              xpTotal: p.xpTotal + bonus,
            );
      });

  Future<bool> setCalmAnchorNote(String note) => _mutate(
        (p) => p.copyWith(
          calmAnchorNote: note.trim().isEmpty
              ? StudyProgress.defaultAnchor
              : note.trim(),
        ),
      );

  Future<bool> addBrainDump(String text, {String tag = 'Idea'}) {
    final trimmed = text.trim();
    if (trimmed.isEmpty) return Future.value(false);
    final safeTag = BrainDumpItem.validTags.contains(tag) ? tag : 'Idea';
    return _mutate((p) {
      final item = BrainDumpItem(
        id: '${DateTime.now().microsecondsSinceEpoch}',
        text: trimmed,
        tag: safeTag,
        createdAtMs: DateTime.now().millisecondsSinceEpoch,
      );
      return p.copyWith(
        brainDumpItems: [item, ...p.brainDumpItems.take(199)],
        xpTotal: p.xpTotal + 5,
      );
    });
  }

  Future<bool> archiveBrainDump(String id) => _mutate(
        (p) => p.copyWith(
          brainDumpItems: p.brainDumpItems
              .where((item) => item.id != id)
              .toList(),
        ),
      );

  Future<bool> addDelayVaultDraft(String text, {int waitMinutes = 15}) {
    final trimmed = text.trim();
    if (trimmed.isEmpty) return Future.value(false);
    final now = DateTime.now().millisecondsSinceEpoch;
    return _mutate((p) {
      final item = DelayVaultItem(
        id: '$now',
        draftText: trimmed,
        createdAtMs: now,
        unlockAtMs: now + waitMinutes.clamp(5, 60) * 60000,
      );
      return p.copyWith(
        delayVaultItems: [item, ...p.delayVaultItems.take(29)],
        xpTotal: p.xpTotal + 5,
      );
    });
  }

  Future<bool> removeDelayVaultItem(String id) => _mutate(
        (p) => p.copyWith(
          delayVaultItems: p.delayVaultItems
              .where((item) => item.id != id)
              .toList(),
        ),
      );

  Future<bool> recordSubjectFocusMinutes(
    String tag,
    int minutes, {
    DateTime? sessionStart,
    bool awardBonusXp = false,
  }) =>
      _mutate((p) {
        if (minutes <= 0) return p;
        final start = sessionStart ?? DateTime.now();
        final day = StudyProgress.dateKeyOf(start);
        final key = tag.trim().isEmpty ? 'Study' : tag.trim();
        final subjects = {...p.subjectFocusMinutes};
        final daily = {...p.dailyFocusMinutes};
        final todaySubjects = <String, int>{...?p.dailySubjectMinutes[day]};
        subjects[key] = (subjects[key] ?? 0) + minutes;
        daily[day] = (daily[day] ?? 0) + minutes;
        todaySubjects[key] = (todaySubjects[key] ?? 0) + minutes;
        // A restored session belongs to its timeline day. Do not rewind
        // a streak if another activity was already recorded more recently.
        final base = awardBonusXp && day.compareTo(p.streakLastActiveDate) >= 0
            ? p.withCompassionateActivity(start)
            : p;
        return base.copyWith(
          xpTotal: base.xpTotal + (awardBonusXp ? 25 : 0),
          subjectFocusMinutes: subjects,
          dailyFocusMinutes: daily,
          dailySubjectMinutes: {...p.dailySubjectMinutes, day: todaySubjects},
        );
      });

  Future<bool> recordSettingsEdit() => _mutate((p) {
        final todayKey = StudyProgress.dateKeyOf(DateTime.now());
        final count = p.settingsEditsDateKey == todayKey
            ? p.settingsEditsCount + 1
            : 1;
        return p.copyWith(
          settingsEditsDateKey: todayKey,
          settingsEditsCount: count,
        );
      });
}
