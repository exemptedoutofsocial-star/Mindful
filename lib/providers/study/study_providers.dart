import 'dart:async';
import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/models/study_models.dart';
import 'package:mindful/providers/focus/focus_mode_provider.dart';
import 'package:mindful/providers/study/study_progress_provider.dart';

export 'package:mindful/providers/study/study_progress_provider.dart';

final studyConfigProvider =
    StateNotifierProvider<StudyConfigNotifier, StudyConfig>(
  (ref) => StudyConfigNotifier(ref),
);

class StudyConfigNotifier extends StateNotifier<StudyConfig> {
  late final Future<void> _ready;
  Future<void> _pending = Future.value();

  final Ref _ref;

  StudyConfigNotifier(this._ref) : super(const StudyConfig()) {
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
          if (mounted) {
            await _ref.read(studyProgressProvider.notifier).recordSettingsEdit();
          }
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
        final started = await focus.startNewSession(
          durationSecs: fitted.plannedDurationSeconds,
          prepare: () async {
            if (!mounted) return false;
            final now = DateTime.now().millisecondsSinceEpoch;
            state = fitted.copyWith(
              currentRound: 1,
              phase: PomodoroPhase.work,
              phaseEndEpochMs: now + fitted.workMinutes * 60000,
              cycleStartEpochMs: now,
            );
            return _persist();
          },
        );
        if (!mounted || !started) return false;
        _ensureTicker();
        return true;
      });

  Future<bool> stop({
    required FocusModeNotifier focus,
    required int cycleStartEpochMs,
  }) => _enqueue(() async {
    await focus.ready;
    if (!mounted || state.cycleStartEpochMs != cycleStartEpochMs ||
        (state.phase != PomodoroPhase.work && state.phase != PomodoroPhase.breakTime)) {
      return false;
    }
    // A denied stop must leave both clocks and the work block intact.
    final active = focus.activeSession;
    if (active != null && state.matchesFocusSession(
      active.startDateTime.millisecondsSinceEpoch,
      active.durationSecs,
    )) {
      return focus.giveUpOrFinishFocusSession(
        isTheSessionSuccessful: false,
        isFiniteSession: true,
      );
    }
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
