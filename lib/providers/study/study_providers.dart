import 'dart:async';
import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/models/study_models.dart';

final studyConfigProvider =
    StateNotifierProvider<StudyConfigNotifier, StudyConfig>(
  (ref) => StudyConfigNotifier(),
);

class StudyConfigNotifier extends StateNotifier<StudyConfig> {
  StudyConfigNotifier() : super(const StudyConfig()) {
    load();
  }

  Future<void> load() async {
    final raw = await MethodChannelService.instance.getStudyConfigJson();
    state = StudyConfig.fromJsonString(raw);
  }

  Future<bool> update(StudyConfig next) async {
    final saved = await MethodChannelService.instance
        .updateStudyConfigJson(jsonEncode(next.toJson()));
    if (saved) {
      state = next;
    } else {
      await load();
    }
    return saved;
  }
}

final pomodoroProvider = StateNotifierProvider<PomodoroNotifier, PomodoroState>(
  (ref) => PomodoroNotifier(),
);

class PomodoroNotifier extends StateNotifier<PomodoroState> {
  Timer? _ticker;

  PomodoroNotifier() : super(const PomodoroState()) {
    _restore();
  }

  Future<void> _restore() async {
    final raw = await MethodChannelService.instance.getPomodoroStateJson();
    state = PomodoroState.fromJsonString(raw);
    _reconcilePhase();
    _ensureTicker();
  }

  Future<void> _persist() async {
    await MethodChannelService.instance
        .savePomodoroStateJson(jsonEncode(state.toJson()));
  }

  void _ensureTicker() {
    _ticker?.cancel();
    if (state.phase == PomodoroPhase.work ||
        state.phase == PomodoroPhase.breakTime) {
      _ticker = Timer.periodic(const Duration(seconds: 1), (_) {
        _reconcilePhase();
        // Only force UI tick refresh if still running
        if (state.phase == PomodoroPhase.work ||
            state.phase == PomodoroPhase.breakTime) {
          state = state.copyWith();
        }
      });
    }
  }

  /// Loops across elapsed phases so process death over multiple rounds restores
  /// the exact right phase/round and counts ONLY completed work time.
  void _reconcilePhase() {
    final now = DateTime.now().millisecondsSinceEpoch;
    var updated = state;
    var changed = false;

    while ((updated.phase == PomodoroPhase.work ||
            updated.phase == PomodoroPhase.breakTime) &&
        updated.phaseEndEpochMs > 0 &&
        now >= updated.phaseEndEpochMs) {
      changed = true;
      if (updated.phase == PomodoroPhase.work) {
        final logged =
            updated.totalWorkSecondsLogged + (updated.workMinutes * 60);
        if (updated.currentRound >= updated.totalRounds) {
          updated = updated.copyWith(
            phase: PomodoroPhase.completed,
            phaseEndEpochMs: 0,
            totalWorkSecondsLogged: logged,
          );
          break;
        } else {
          updated = updated.copyWith(
            phase: PomodoroPhase.breakTime,
            phaseEndEpochMs:
                updated.phaseEndEpochMs + (updated.breakMinutes * 60 * 1000),
            totalWorkSecondsLogged: logged,
          );
        }
      } else {
        updated = updated.copyWith(
          phase: PomodoroPhase.work,
          currentRound: updated.currentRound + 1,
          phaseEndEpochMs:
              updated.phaseEndEpochMs + (updated.workMinutes * 60 * 1000),
        );
      }
    }

    if (changed) {
      state = updated;
      if (state.phase == PomodoroPhase.completed) {
        MethodChannelService.instance.setPomodoroBreak(false);
        _ticker?.cancel();
      } else if (state.phase == PomodoroPhase.breakTime) {
        MethodChannelService.instance.setPomodoroBreak(true);
      } else if (state.phase == PomodoroPhase.work) {
        MethodChannelService.instance.setPomodoroBreak(false);
      }
      _persist();
    }
  }

  Future<void> configure({
    int? workMinutes,
    int? breakMinutes,
    int? totalRounds,
  }) async {
    state = state.copyWith(
      workMinutes: workMinutes,
      breakMinutes: breakMinutes,
      totalRounds: totalRounds,
    );
    await _persist();
  }

  Future<void> start() async {
    final now = DateTime.now().millisecondsSinceEpoch;
    state = state.copyWith(
      currentRound: 1,
      phase: PomodoroPhase.work,
      phaseEndEpochMs: now + (state.workMinutes * 60 * 1000),
    );
    await MethodChannelService.instance.setPomodoroBreak(false);
    await _persist();
    _ensureTicker();
  }

  Future<void> stop() async {
    _ticker?.cancel();
    state = state.copyWith(
      phase: PomodoroPhase.idle,
      phaseEndEpochMs: 0,
      currentRound: 1,
    );
    await MethodChannelService.instance.setPomodoroBreak(false);
    await _persist();
  }

  @override
  void dispose() {
    _ticker?.cancel();
    super.dispose();
  }
}

final dailyTodosProvider =
    StateNotifierProvider<DailyTodosNotifier, List<DailyTodoItem>>(
  (ref) => DailyTodosNotifier(),
);

class DailyTodosNotifier extends StateNotifier<List<DailyTodoItem>> {
  DailyTodosNotifier() : super([]) {
    load();
  }

  Future<void> load() async {
    final raw = await MethodChannelService.instance.getDailyTodosJson();
    state = DailyTodoItem.listFromJsonString(raw);
  }

  Future<void> _save() async {
    await MethodChannelService.instance
        .saveDailyTodosJson(jsonEncode(state.map((e) => e.toJson()).toList()));
  }

  Future<void> addTask(String title) async {
    final trimmed = title.trim();
    if (trimmed.isEmpty) return;
    final item = DailyTodoItem(
      id: DateTime.now().microsecondsSinceEpoch.toString(),
      title: trimmed,
      createdAtMs: DateTime.now().millisecondsSinceEpoch,
    );
    state = [item, ...state];
    await _save();
  }

  Future<void> toggleTask(String id) async {
    state = state
        .map((t) => t.id == id ? t.copyWith(isDone: !t.isDone) : t)
        .toList();
    await _save();
  }

  Future<void> deleteTask(String id) async {
    state = state.where((t) => t.id != id).toList();
    await _save();
  }
}
