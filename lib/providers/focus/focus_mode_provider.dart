/*
 *
 *  * Copyright (c) 2024 Mindful (https://github.com/akaMrNagar/Mindful)
 *  * Author : Pawan Nagar (https://github.com/akaMrNagar)
 *  *
 *  * This source code is licensed under the GPL-2.0 license license found in the
 *  * LICENSE file in the root directory of this source tree.
 *
 */

import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter_animate/flutter_animate.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/core/database/app_database.dart';
import 'package:mindful/core/database/daos/dynamic_records_dao.dart';
import 'package:mindful/core/database/daos/unique_records_dao.dart';
import 'package:mindful/core/enums/session_state.dart';
import 'package:mindful/core/enums/session_type.dart';
import 'package:mindful/core/extensions/ext_date_time.dart';
import 'package:mindful/core/services/drift_db_service.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/core/utils/default_models_utils.dart';
import 'package:mindful/models/focus_mode_model.dart';
import 'package:mindful/models/study_models.dart';
import 'package:mindful/providers/study/study_progress_provider.dart';

/// A Riverpod state notifier provider that manages [FocusModeModel].
final focusModeProvider =
    StateNotifierProvider<FocusModeNotifier, FocusModeModel>(
  (ref) => FocusModeNotifier(ref),
);

class FocusModeNotifier extends StateNotifier<FocusModeModel>
    with WidgetsBindingObserver {
  late DynamicRecordsDao _dynamicDao;
  late UniqueRecordsDao _uniqueDao;
  Timer? _activeSessionTimer;
  VoidCallback? _sessionSuccessCallback;
  bool _isAppPaused = false;
  bool _finishingSession = false;
  bool _startingSession = false;
  late final Future<void> _ready;
  Future<void> get ready => _ready;
  FocusSession? get activeSession => mounted ? state.activeSession.value : null;

  final Ref _ref;
  int _timerGeneration = 0;
  Future<void> _profileEdits = Future.value();

  FocusModeNotifier(this._ref)
      : super(FocusModeModel(
          focusMode: defaultFocusModeModel,
          focusProfile: defaultFocusProfileModel,
        )) {
    _ready = _init();
  }

  /// Initializes state by loading data from the database and setting up listeners.
  /// If an active session is found, resumes the session timer.
  Future<void> _init() async {
    _dynamicDao = DriftDbService.instance.driftDb.dynamicRecordsDao;
    _uniqueDao = DriftDbService.instance.driftDb.uniqueRecordsDao;

    /// load from database
    final focusMode = await _uniqueDao.loadFocusModeSettings();
    final focusProfile =
        await _dynamicDao.fetchFocusProfileBySessionType(focusMode.sessionType);
    final activeSession = await _dynamicDao.fetchLastActiveFocusSession();

    if (!mounted) return;
    /// update state
    state = state.copyWith(
      focusMode: focusMode,
      focusProfile: focusProfile,
      activeSession: activeSession,
    );

    /// Run after a delay to avoid database deadlock
    await Future.delayed(1.seconds, () {
      if (!mounted) return;
      /// restart session service if needed
      if (activeSession != null && state.activeSession.value?.id == activeSession.id) {
        _startSessionServiceAndTimer(activeSession);
      }

      /// Reset streak if needed
      _incrementOrResetStreaks(shouldIncrement: false);
    });

    if (mounted) WidgetsBinding.instance.addObserver(this);
  }

  /// Starts a session timer and service for managing focus sessions.
  ///
  /// If the session duration is set to zero, an infinite timer is started.
  Future<bool> _startSessionServiceAndTimer(FocusSession session, {bool creating = false}) async {
    if (!mounted || _finishingSession) return false;
    final generation = ++_timerGeneration;
    _activeSessionTimer?.cancel();
    final isFiniteSession = session.durationSecs > 0;
    final elapsedSeconds =
        DateTime.now().difference(session.startDateTime).inSeconds;

    /// check if it is already completed
    if (isFiniteSession && elapsedSeconds >= session.durationSecs) {
      return giveUpOrFinishFocusSession(
        isTheSessionSuccessful: true,
        isFiniteSession: isFiniteSession,
      );
    }

    /// Start service
    final accepted = await MethodChannelService.instance.updateFocusSession(
      session: session,
      profile: state.focusProfile,
    );

    if (!mounted || state.activeSession.value?.id != session.id ||
        generation != _timerGeneration) {
      return false;
    }
    if (!accepted && creating) {
      await _dynamicDao.updateFocusSessionById(
        session.copyWith(state: SessionState.failed, durationSecs: 0),
      );
      if (mounted) state = state.removeActiveSession();
      return false;
    }
    /// Start timer
    _activeSessionTimer = Timer.periodic(
      1.seconds,
      (timer) {
        if (!mounted || generation != _timerGeneration ||
            state.activeSession.value?.id != session.id) {
          timer.cancel();
          return;
        }
        if (_finishingSession) return;
        /// Update elapsed time
        state = state.copyWith(
          elapsedTimeSec:
              DateTime.now().difference(session.startDateTime).inSeconds,
        );

        /// Check for completion if session is finite
        if (isFiniteSession && state.elapsedTimeSec >= session.durationSecs) {
          giveUpOrFinishFocusSession(
            isTheSessionSuccessful: true,
            isFiniteSession: isFiniteSession,
          );
        }
      },
    );
    return true;
  }

  /// Sets a callback function to be executed when a session completes successfully.
  void setSessionSuccessCallback(VoidCallback callback) =>
      _sessionSuccessCallback = callback;

  /// set the duration for the session
  void setSessionDuration(int durationSec) {
    state = state.copyWith(
      focusProfile: state.focusProfile.copyWith(sessionDuration: durationSec),
    );

    _updateFocusProfileInDb();
  }

  /// Enables or disables Do Not Disturb during the Focus Session.
  void setShouldStartDnd(bool shouldStartDnd) async {
    state = state.copyWith(
      focusProfile: state.focusProfile.copyWith(shouldStartDnd: shouldStartDnd),
    );

    _updateFocusProfileInDb();
  }

  /// Enables or disables enforced mode for session.
  void setEnforceFocus(bool shouldEnforce) async {
    state = state.copyWith(
      focusProfile: state.focusProfile.copyWith(enforceSession: shouldEnforce),
    );

    _updateFocusProfileInDb();
  }

  /// Updates session reflection.
  void updateActiveSessionReflection(String reflection) async {
    if (!_finishingSession && state.activeSession.value != null) {
      state = state.copyWith(
        activeSession: state.activeSession.valueOrNull?.copyWith(
          reflection: reflection,
        ),
      );

      /// Update session in database
      await _dynamicDao.updateFocusSessionById(state.activeSession.value!);
    }
  }

  /// Adds or removes an app from the distracting apps list.
  /// Updates the session service if an active session is present.
  Future<void> insertRemoveDistractingApp(String appPackage, bool shouldInsert) {
    final type = state.focusMode.sessionType;
    final operation = _profileEdits.then((_) async {
      if (!mounted || state.focusMode.sessionType != type || _finishingSession) return;
      final apps = state.focusProfile.distractingApps.toSet();
      final changed = shouldInsert ? apps.add(appPackage) : apps.remove(appPackage);
      if (!changed) return;
      final next = state.focusProfile.copyWith(distractingApps: apps.toList());
      final session = state.activeSession.value;
      if (session != null) {
        final accepted = await MethodChannelService.instance.updateFocusSession(
          session: session,
          profile: next,
        );
        if (!accepted || !mounted || state.activeSession.value?.id != session.id) return;
      }
      state = state.copyWith(
        focusProfile: state.focusProfile.copyWith(distractingApps: apps.toList()),
      );
      await _dynamicDao.insertFocusProfileBySessionType(state.focusProfile);
    });
    _profileEdits = operation.then<void>((_) {}, onError: (Object e, StackTrace st) {});
    return operation;
  }

  int _profileRequest = 0;

  void setSessionType(SessionType sessionType) async {
    if (_startingSession || state.activeSession.value != null) return;
    final request = ++_profileRequest;
    final profile = await _dynamicDao.fetchFocusProfileBySessionType(sessionType);
    if (!mounted || request != _profileRequest || _startingSession ||
        state.activeSession.value != null) {
      return;
    }
    state = state.copyWith(
      focusMode: state.focusMode.copyWith(sessionType: sessionType),
      focusProfile: profile,
    );

    /// Update db
    _updateFocusModeInDb();
  }

  /// Reserve the start before persisting a linked Pomodoro cycle.
  Future<bool> startNewSession({
    int? durationSecs,
    Future<bool> Function()? prepare,
  }) async {
    await _ready;
    if (!mounted || state.activeSession.value != null ||
        _startingSession || _finishingSession) {
      return false;
    }
    _startingSession = true;
    try {
      await _profileEdits;
      final status = await MethodChannelService.instance.getOfflineLearningStatus();
      if (!mounted || status['isActive'] == true) return false;
      if (prepare != null && !await prepare()) return false;
      /// Insert session to database
      final session = await _dynamicDao.insertFocusSession(
        type: state.focusMode.sessionType,
        durationSecs: durationSecs ?? state.focusProfile.sessionDuration,
      );

      if (!mounted) return false;
      /// Update state and start service and timer
      state = state.copyWith(
        activeSession: session,
        elapsedTimeSec: 0,
      );
      return await _startSessionServiceAndTimer(session, creating: true);
    } finally {
      _startingSession = false;
    }
  }

  /// Ends the active focus session, updating its status based on success or failure.
  ///
  /// Updates the session in the database and stops the focus session service.
  Future<bool> giveUpOrFinishFocusSession({
    required bool isTheSessionSuccessful,
    required bool isFiniteSession,
  }) async {
    if (state.activeSession.value == null || _finishingSession) return false;
    _finishingSession = true;
    try {
      // Capture the linked cycle before native stop can reset its phase.
      final session = state.activeSession.value!;
      final pomodoro = PomodoroState.fromJsonString(
        await MethodChannelService.instance.getPomodoroStateJson(),
      );
      if (!mounted || state.activeSession.value?.id != session.id) return false;
      final stoppedAt = DateTime.now();
      // Ask native policy before changing the persisted session or cancelling its timer.
      final stopped =
          await MethodChannelService.instance.giveUpOrFinishFocusSession(
        isTheSessionSuccessful: isTheSessionSuccessful,
        session: state.activeSession.value!,
      );
      if (!stopped || !mounted || state.activeSession.value == null) return false;
      _timerGeneration++;
      _activeSessionTimer?.cancel();

      final diffFromNow = max(0, stoppedAt.difference(session.startDateTime).inSeconds);
      var validDuration = isFiniteSession
          ? min(session.durationSecs, diffFromNow)
          : diffFromNow;
      if (pomodoro.phase != PomodoroPhase.idle && pomodoro.matchesFocusSession(
        session.startDateTime.millisecondsSinceEpoch,
        session.durationSecs,
      )) {
        // Drift stores whole seconds. The Focus deadline can be slightly
        // earlier than the millisecond cycle deadline on the final round.
        validDuration = isTheSessionSuccessful && diffFromNow >= session.durationSecs
            ? pomodoro.totalRounds * pomodoro.workMinutes * 60
            : pomodoro.reconcileAt(stoppedAt.millisecondsSinceEpoch).completedCycleWorkSeconds;
      }
      final updatedSession = session.copyWith(
        state: isTheSessionSuccessful
            ? SessionState.successful
            : SessionState.failed,
        durationSecs: validDuration,
      );
      await _dynamicDao.updateFocusSessionById(updatedSession);

      final completedMinutes = validDuration ~/ 60;
      if (mounted && completedMinutes > 0) {
        try {
          final progress = _ref.read(studyProgressProvider.notifier);
          final cfg = StudyConfig.fromJsonString(
            await MethodChannelService.instance.getStudyConfigJson(),
          );
          final saved = await progress.recordSubjectFocusMinutes(
            cfg.activeSubjectTag.trim().isEmpty
                ? cfg.availableSubjects.first
                : cfg.activeSubjectTag,
            completedMinutes,
            sessionStart: session.startDateTime,
            awardBonusXp: isTheSessionSuccessful,
          );
          if (!saved) debugPrint('Study progress changed repeatedly during focus save.');
        } catch (error) {
          debugPrint('Could not save study progress: ${error.runtimeType}');
        }
      }
      if (!mounted) return true;
      state = state.removeActiveSession();
      if (isTheSessionSuccessful) {
        if (completedMinutes > 0) {
          _incrementOrResetStreaks(activityDay: session.startDateTime.dateOnly);
        }
        _sessionSuccessCallback?.call();
      }
      return true;
    } finally {
      _finishingSession = false;
    }
  }

  /// Updates the user's streak count in the database.
  /// Increments the streak if it hasn’t been updated today or resets if there is a gap day.
  void _incrementOrResetStreaks({bool shouldIncrement = true, DateTime? activityDay}) {
    /// If streak is already updated then return
    final today = activityDay ?? DateTime.now().dateOnly;
    final lastUpdatedDay = state.focusMode.lastTimeStreakUpdated.dateOnly;

    /// Return if already updated today
    if (!lastUpdatedDay.isBefore(today)) return;

    /// Reset if have gap in streak
    final oldStreak = state.focusMode.currentStreak;
    final consecutive = lastUpdatedDay == today.copyWith(day: today.day - 1);
    final newStreak = (consecutive ? oldStreak : 0) + (shouldIncrement ? 1 : 0);

    state = state.copyWith(
      focusMode: state.focusMode.copyWith(
        currentStreak: newStreak,
        longestStreak: max(newStreak, state.focusMode.longestStreak),
        lastTimeStreakUpdated: shouldIncrement ? today : null,
      ),
    );

    _updateFocusModeInDb();
  }

  /// Saves the current focus mode configuration to the database.
  void _updateFocusModeInDb() async =>
      await _uniqueDao.saveFocusModeSettings(state.focusMode);

  /// Saves the current focus profile configuration to the database.
  void _updateFocusProfileInDb() async =>
      await _dynamicDao.insertFocusProfileBySessionType(state.focusProfile);

  @override
  void dispose() {
    super.dispose();
    _activeSessionTimer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
  }

  /// Synchronize timer when the app resumes from background.
  @override
  void didChangeAppLifecycleState(AppLifecycleState appState) async {
    /// Mark app as invisible or paused
    if (appState == AppLifecycleState.paused) {
      _isAppPaused = true;
    }

    /// Synchronize timer if resumed after pause or not
    if (appState == AppLifecycleState.resumed &&
        _isAppPaused && !_startingSession && !_finishingSession &&
        state.activeSession.value != null) {
      _isAppPaused = false;
      _startSessionServiceAndTimer(state.activeSession.value!);
    }
  }
}
