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

  Future<void> update(StudyConfig next) async {
    state = next;
    await MethodChannelService.instance
        .updateStudyConfigJson(jsonEncode(next.toJson()));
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
        // Force listener refresh for countdown UI
        state = state.copyWith();
      });
    }
  }

  void _reconcilePhase() {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (state.phase == PomodoroPhase.work && now >= state.phaseEndEpochMs) {
      // Count ONLY completed work time in focus stats
      final logged = state.totalWorkSecondsLogged + (state.workMinutes * 60);
      if (state.currentRound >= state.totalRounds) {
        state = state.copyWith(
          phase: PomodoroPhase.completed,
          phaseEndEpochMs: 0,
          totalWorkSecondsLogged: logged,
        );
        MethodChannelService.instance.setPomodoroBreak(false);
        _ticker?.cancel();
      } else {
        // Auto-transition to break and relax session-level restrictions
        state = state.copyWith(
          phase: PomodoroPhase.breakTime,
          phaseEndEpochMs: now + (state.breakMinutes * 60 * 1000),
          totalWorkSecondsLogged: logged,
        );
        MethodChannelService.instance.setPomodoroBreak(true);
      }
      _persist();
    } else if (state.phase == PomodoroPhase.breakTime &&
        now >= state.phaseEndEpochMs) {
      // Auto-transition back to work and restore session-level rules
      state = state.copyWith(
        phase: PomodoroPhase.work,
        currentRound: state.currentRound + 1,
        phaseEndEpochMs: now + (state.workMinutes * 60 * 1000),
      );
      MethodChannelService.instance.setPomodoroBreak(false);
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
