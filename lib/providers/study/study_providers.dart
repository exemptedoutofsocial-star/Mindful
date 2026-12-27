import 'dart:async';
import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/models/study_models.dart';
import 'package:mindful/providers/focus/focus_mode_provider.dart';

final studyConfigProvider =
    StateNotifierProvider<StudyConfigNotifier, StudyConfig>(
  (ref) => StudyConfigNotifier(),
);

class StudyConfigNotifier extends StateNotifier<StudyConfig> {
  late final Future<void> _ready;
  Future<void> _pending = Future.value();

  StudyConfigNotifier() : super(const StudyConfig()) {
    _ready = load();
  }

  Future<void> load() async {
    final raw = await MethodChannelService.instance.getStudyConfigJson();
    if (mounted) {
      state = StudyConfig.fromJsonString(raw);
    }
  }

  Future<bool> update(StudyConfig next) {
    final operation = _pending.then((_) async {
      // Wait for initial hydration so defaults never overwrite persisted rules.
      await _ready;
      if (!mounted) return false;
      final saved = await MethodChannelService.instance
          .updateStudyConfigJson(jsonEncode(next.toJson()));
      if (saved && state.settingsEditCooldownEnabled && next.settingsEditCooldownEnabled) {
        final onlyHarmlessUiChanged =
            state.activeSubjectTag != next.activeSubjectTag ||
            state.customSubjects.join('|') != next.customSubjects.join('|') ||
            state.topThreeTodosOnly != next.topThreeTodosOnly ||
            state.ifThenCue != next.ifThenCue;
        if (!onlyHarmlessUiChanged) {
          final todayKey = StudyProgress.dateKeyOf(DateTime.now());
          final rawP = await MethodChannelService.instance.getStudyProgressJson();
          final p = StudyProgress.fromJsonString(rawP);
          final nextP = p.copyWith(
            settingsEditsDateKey: todayKey,
            settingsEditsCount: p.settingsEditsToday(todayKey) + 1,
          );
          await MethodChannelService.instance
              .saveStudyProgressJson(jsonEncode(nextP.toJson()));
        }
      }
      await load();
      return saved;
    });
    _pending = operation.then<void>(
      (_) {},
      onError: (Object error, StackTrace stackTrace) {},
    );
    return operation;
  }

  Future<bool> addSubject(String rawName) async {
    final name = rawName.trim();
    if (name.isEmpty) return false;
    await _ready;
    final current = List<String>.from(state.availableSubjects);
    final existingIdx =
        current.indexWhere((e) => e.toLowerCase() == name.toLowerCase());
    if (existingIdx >= 0) {
      return update(state.copyWith(activeSubjectTag: current[existingIdx]));
    }
    if (current.length >= 20) return false;
    current.add(name);
    return update(
      state.copyWith(customSubjects: current, activeSubjectTag: name),
    );
  }

  Future<bool> removeSubject(String name) async {
    await _ready;
    final current = List<String>.from(state.availableSubjects);
    if (current.length <= 1) return false;
    final next = current.where((e) => e != name).toList();
    if (next.length == current.length || next.isEmpty) return false;
    final nextActive =
        state.activeSubjectTag == name ? next.first : state.activeSubjectTag;
    return update(
      state.copyWith(customSubjects: next, activeSubjectTag: nextActive),
    );
  }
}

final pomodoroProvider = StateNotifierProvider<PomodoroNotifier, PomodoroState>(
  (ref) {
    final notifier = PomodoroNotifier();
    ref.listen(focusModeProvider, (previous, next) {
      if (previous?.activeSession.value != null && next.activeSession.value == null) {
        notifier.refreshAfterFocusStop();
      }
    });
    return notifier;
  },
);

class PomodoroNotifier extends StateNotifier<PomodoroState> {
  Timer? _ticker;
  late final Future<void> _ready;
  Future<void> _pending = Future.value();
  bool _tickPending = false;

  PomodoroNotifier() : super(const PomodoroState()) {
    _ready = _restore();
  }

  Future<T> _enqueue<T>(Future<T> Function() action) {
    final operation = _pending.then((_) async {
      await _ready;
      return action();
    });
    _pending = operation.then<void>((_) {}, onError: (Object error, StackTrace stackTrace) {});
    return operation;
  }

  Future<void> _restore() async {
    final raw = await MethodChannelService.instance.getPomodoroStateJson();
    if (!mounted) return;
    state = PomodoroState.fromJsonString(raw);
    await _reconcilePhase();
    if (!mounted) return;
    await MethodChannelService.instance.setPomodoroBreak(
      state.phase == PomodoroPhase.breakTime,
    );
    if (mounted) _ensureTicker();
  }

  Future<void> refreshAfterFocusStop() => _enqueue(() async {
    if (mounted) await _restore();
  });

  Future<bool> _persist() async {
    final saved = await MethodChannelService.instance
        .savePomodoroStateJson(jsonEncode(state.toJson()));
    if (!saved) {
      final raw = await MethodChannelService.instance.getPomodoroStateJson();
      if (mounted) state = PomodoroState.fromJsonString(raw);
    }
    return saved;
  }

  void _ensureTicker() {
    _ticker?.cancel();
    if (state.phase == PomodoroPhase.work ||
        state.phase == PomodoroPhase.breakTime) {
      _ticker = Timer.periodic(const Duration(seconds: 1), (_) async {
        if (_tickPending) return;
        _tickPending = true;
        try {
          await _enqueue(() async {
            if (!mounted) return;
            await _reconcilePhase();
            // Only force UI tick refresh if still running
            if (mounted && (state.phase == PomodoroPhase.work ||
                state.phase == PomodoroPhase.breakTime)) {
              state = state.copyWith();
            }
          });
        } finally {
          _tickPending = false;
        }
      });
    }
  }

  /// Loops across elapsed phases so process death over multiple rounds restores
  /// the exact right phase/round and counts ONLY completed work time.
  Future<void> _reconcilePhase() async {
    final now = DateTime.now().millisecondsSinceEpoch;
    final updated = state.reconcileAt(now);
    if (!identical(state, updated)) {
      state = updated;
      final saved = await _persist();
      if (!mounted || !saved) return;
      await MethodChannelService.instance.setPomodoroBreak(
        state.phase == PomodoroPhase.breakTime,
      );
      if (mounted && state.phase == PomodoroPhase.completed) _ticker?.cancel();
    }
  }

  Future<void> configure({
    int? workMinutes,
    int? breakMinutes,
    int? totalRounds,
  }) => _enqueue(() async {
    if (!mounted) return;
    if (state.phase == PomodoroPhase.work ||
        state.phase == PomodoroPhase.breakTime) {
      return;
    }
    state = state.copyWith(
      workMinutes: workMinutes,
      breakMinutes: breakMinutes,
      totalRounds: totalRounds,
      currentRound: 1,
      phase: PomodoroPhase.idle,
      cycleStartEpochMs: 0,
    );
    await _persist();
  });

  Future<bool> start({
    required FocusModeNotifier focus,
    int? targetTotalMinutes,
  }) =>
      _enqueue(() async {
        await focus.ready;
        if (!mounted) return false;
        if (state.phase == PomodoroPhase.work ||
            state.phase == PomodoroPhase.breakTime) {
          return false;
        }
        final fitted = targetTotalMinutes != null && targetTotalMinutes > 0
            ? state.fitForWindowMinutes(targetTotalMinutes)
            : state;
        final now = DateTime.now().millisecondsSinceEpoch;
        state = fitted.copyWith(
          currentRound: 1,
          phase: PomodoroPhase.work,
          phaseEndEpochMs: now + (fitted.workMinutes * 60 * 1000),
          cycleStartEpochMs: now,
        );
        if (!await _persist()) return false;
        await MethodChannelService.instance.setPomodoroBreak(false);
        if (!mounted) return false;
        // Finish linking the Focus session independently of the initiating widget's lifetime.
        await focus.startNewSession(durationSecs: state.plannedDurationSeconds);
        if (!mounted) return false;
        _ensureTicker();
        return true;
      });

  Future<bool> stop() => _enqueue(() async {
    if (!mounted) return false;
    state = state.reconcileAt(DateTime.now().millisecondsSinceEpoch).copyWith(
      phase: PomodoroPhase.idle,
      phaseEndEpochMs: 0,
      currentRound: 1,
    );
    if (!await _persist()) {
      _ensureTicker();
      return false;
    }
    _ticker?.cancel();
    await MethodChannelService.instance.setPomodoroBreak(false);
    return true;
  });

  @override
  void dispose() {
    _ticker?.cancel();
    super.dispose();
  }
}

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
    final raw = await MethodChannelService.instance.getStudyProgressJson();
    if (mounted) {
      state = StudyProgress.fromJsonString(raw).withUnlockedRewards();
    }
  }

  Future<bool> _mutate(StudyProgress Function(StudyProgress) change) {
    final operation = _pending.then((_) async {
      await _ready;
      if (!mounted) return false;
      // Reload latest so thoughts dumped from the native floating bubble are preserved!
      final latestRaw = await MethodChannelService.instance.getStudyProgressJson();
      final base = StudyProgress.fromJsonString(latestRaw);
      final next = change(base).withUnlockedRewards();
      final saved = await MethodChannelService.instance
          .saveStudyProgressJson(jsonEncode(next.toJson()));
      if (saved && mounted) state = next;
      return saved;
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
        final bonus = p.doneForTodayDateKey == todayKey ? 0 : 10;
        return p.withCompassionateActivity(DateTime.now()).copyWith(
              doneForTodayDateKey: todayKey,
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

  Future<bool> recordSubjectFocusMinutes(String tag, int minutes) =>
      _mutate((p) {
        if (minutes <= 0) return p;
        final nextMap = Map<String, int>.from(p.subjectFocusMinutes);
        final key = tag.trim().isEmpty ? 'Class 11' : tag.trim();
        nextMap[key] = (nextMap[key] ?? 0) + minutes;
        return p.copyWith(subjectFocusMinutes: nextMap);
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

final dailyTodosProvider =
    StateNotifierProvider<DailyTodosNotifier, List<DailyTodoItem>>(
  (ref) => DailyTodosNotifier(ref),
);

class DailyTodosNotifier extends StateNotifier<List<DailyTodoItem>> {
  final Ref _ref;
  Future<void> _pending = Future.value();

  DailyTodosNotifier(this._ref) : super([]) {
    _pending = _readTodos();
  }

  Future<void> _readTodos() async {
    final raw = await MethodChannelService.instance.getDailyTodosJson();
    if (mounted) state = DailyTodoItem.listFromJsonString(raw);
  }

  // Serialize reads and side effects too. Each tap must see the last saved task.
  Future<T> _enqueue<T>(Future<T> Function() action) {
    final operation = _pending.then((_) => action());
    _pending = operation.then<void>(
      (_) {},
      onError: (Object error, StackTrace stackTrace) {},
    );
    return operation;
  }

  Future<void> load() => _enqueue(_readTodos);

  Future<bool> _save(List<DailyTodoItem> next) async {
    final saved = await MethodChannelService.instance.saveDailyTodosJson(
      jsonEncode(next.map((e) => e.toJson()).toList()),
    );
    if (saved && mounted) state = next;
    return saved;
  }

  Future<bool> addTask(String title) async =>
      await addTimedTask(title, syncToCalendar: false) != null;

  Future<DailyTodoItem?> addTimedTask(
    String title, {
    int? dueEpochMs,
    int durationMinutes = 30,
    bool syncToCalendar = true,
  }) =>
      _enqueue(() async {
        final trimmed = title.trim();
        if (!mounted || trimmed.isEmpty) return null;
        final now = DateTime.now();
        var id = now.microsecondsSinceEpoch.toString();
        while (state.any((task) => task.id == id)) {
          id = '${id}_';
        }
        final task = DailyTodoItem(
          id: id,
          title: trimmed,
          createdAtMs: now.millisecondsSinceEpoch,
          dueEpochMs: dueEpochMs,
          durationMinutes: durationMinutes.clamp(5, 720).toInt(),
        );
        if (!await _save([task, ...state])) return null;
        return syncToCalendar ? await _linkTask(task) : task;
      });

  Future<DailyTodoItem?> scheduleTask(
    String id, {
    required int dueEpochMs,
    int durationMinutes = 30,
    bool syncToCalendar = true,
  }) =>
      _enqueue(() async {
        if (!mounted || dueEpochMs <= 0) return null;
        final current = state.where((t) => t.id == id).firstOrNull;
        // A second tap may have been queued while the first was linking.
        if (current == null || current.fromCalendar) return null;
        if (current.calendarEventId != null) return current;
        final task = current.copyWith(
          dueEpochMs: dueEpochMs,
          durationMinutes: durationMinutes.clamp(5, 720).toInt(),
        );
        if (!await _replace(task)) return null;
        return syncToCalendar ? await _linkTask(task) : task;
      });

  Future<bool> _replace(DailyTodoItem task) =>
      _save([for (final t in state) t.id == task.id ? task : t]);

  Future<DailyTodoItem> _linkTask(DailyTodoItem task) async {
    final due = task.dueEpochMs;
    if (!mounted || due == null || due <= 0) return task;
    final service = MethodChannelService.instance;
    final eventId = await service.upsertCalendarEvent(
      title: task.title,
      startMs: due,
      durationMinutes: task.durationMinutes,
    );
    if (eventId == null || eventId <= 0) return task;
    final linked = task.copyWith(calendarEventId: eventId);
    if (mounted && await _replace(linked)) return linked;
    // Only roll back the event just inserted for this local task.
    await service.deleteCalendarEvent(eventId);
    return task;
  }

  /// Imports/updates upcoming events (next 7 days) from the device's synced Google Calendar.
  Future<int> syncFromGoogleCalendar({int daysAhead = 7}) =>
      _enqueue(() async {
        if (!mounted) return -1;
        final events = await MethodChannelService.instance
            .getUpcomingCalendarEvents(daysAhead: daysAhead);
        if (!mounted || events == null) return -1;
        var importedOrUpdated = 0;
        final next = List<DailyTodoItem>.from(state);
        for (final e in events) {
          final eventId = (e['eventId'] as num?)?.toInt();
          final title = (e['title'] as String? ?? '').trim();
          final startMs = (e['startMs'] as num?)?.toInt() ?? 0;
          final durMins =
              ((e['durationMinutes'] as num?)?.toInt() ?? 30).clamp(5, 720).toInt();
          if (eventId == null || eventId <= 0 || title.isEmpty || startMs <= 0) {
            continue;
          }
          // Recurring instances share an event ID but have independent completion.
          final recurring = e['recurring'] == true;
          final existingIdx = next.indexWhere((t) =>
              t.calendarEventId == eventId &&
              (!recurring || t.dueEpochMs == startMs));
          if (existingIdx != -1) {
            final existing = next[existingIdx];
            if (existing.title != title ||
                existing.dueEpochMs != startMs ||
                existing.durationMinutes != durMins) {
              next[existingIdx] = existing.copyWith(
                title: title,
                dueEpochMs: startMs,
                durationMinutes: durMins,
              );
              importedOrUpdated++;
            }
          } else {
            next.add(
              DailyTodoItem(
                id: recurring ? 'cal_${eventId}_$startMs' : 'cal_$eventId',
                title: title,
                createdAtMs: DateTime.now().millisecondsSinceEpoch,
                dueEpochMs: startMs,
                durationMinutes: durMins,
                calendarEventId: eventId,
                fromCalendar: true,
              ),
            );
            importedOrUpdated++;
          }
        }
        if (importedOrUpdated == 0) return 0;
        return await _save(next) ? importedOrUpdated : -1;
      });

  Future<bool> toggleTask(String id) => _enqueue(() async {
        if (!mounted) return false;
        final prev = state.where((t) => t.id == id).firstOrNull;
        if (prev == null) return false;
        final nowDone = !prev.isDone;
        final todayKey = StudyProgress.dateKeyOf(DateTime.now());
        final saved = await _replace(prev.copyWith(
          isDone: nowDone,
          completedDateKey: nowDone ? todayKey : null,
          clearCompletedDate: !nowDone,
        ));
        if (saved && mounted) {
          await _ref.read(studyProgressProvider.notifier).recordTodoToggled(
                taskId: id,
                nowDone: nowDone,
                dateKey: nowDone ? todayKey : (prev.completedDateKey ?? todayKey),
              );
        }
        return saved;
      });

  Future<bool> deleteTask(String id) => _enqueue(() async {
        if (!mounted) return false;
        final target = state.where((t) => t.id == id).firstOrNull;
        if (target == null) return false;
        final deleted = await _save(state.where((t) => t.id != id).toList());
        final eventId = target.calendarEventId;
        if (deleted && !target.fromCalendar && eventId != null && eventId > 0) {
          await MethodChannelService.instance.deleteCalendarEvent(eventId);
        }
        return deleted;
      });
}
