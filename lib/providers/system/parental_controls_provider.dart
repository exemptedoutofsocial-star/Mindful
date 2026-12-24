/*
 *
 *  * Copyright (c) 2024 Mindful (https://github.com/akaMrNagar/Mindful)
 *  * Author : Pawan Nagar (https://github.com/akaMrNagar)
 *  *
 *  * This source code is licensed under the GPL-2.0 license license found in the
 *  * LICENSE file in the root directory of this source tree.
 *
 */

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/core/database/adapters/time_of_day_adapter.dart';
import 'package:mindful/core/database/app_database.dart';
import 'package:mindful/core/services/drift_db_service.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/core/utils/default_models_utils.dart';

/// A Riverpod state notifier provider that manages [ParentalControls]
final parentalControlsProvider =
    StateNotifierProvider<ParentalControlsNotifier, ParentalControls>(
  (ref) => ParentalControlsNotifier(),
);

class ParentalControlsNotifier extends StateNotifier<ParentalControls> {
  bool _listenerAdded = false;
  bool _isTimeTampered = true;
  bool _changingPolicy = false;
  Future<ParentalControls>? _initializing;

  /// True when manual time / disabled auto-time / monotonic drift was detected.
  bool get isTimeTampered => _isTimeTampered;

  /// Returns `TRUE` ONLY if the time now is between the uninstall window
  /// AND the system clock has not been tampered with (auto-time ON, no skew).
  bool get isBetweenUninstallWindow {
    if (_isTimeTampered) return false;
    return _withinWindow(state.uninstallWindowTime);
  }

  /// Returns `TRUE` ONLY if the time now is between the invincible window
  /// AND the system clock has not been tampered with (auto-time ON, no skew).
  bool get isBetweenInvincibleWindow {
    if (_isTimeTampered) return false;
    return _withinWindow(state.invincibleWindowTime);
  }

  bool _withinWindow(TimeOfDayAdapter start) {
    final now = DateTime.now();
    final minute = now.hour * 60 + now.minute;
    return (minute - start.toMinutes + 1440) % 1440 < 10;
  }

  /// Refreshes native clock-tamper detection state.
  Future<bool> refreshClockTamperStatus() async {
    _isTimeTampered = await MethodChannelService.instance.isClockSkewDetected();
    return _isTimeTampered;
  }

  ParentalControlsNotifier() : super(defaultParentalControlsModel) {
    init();
  }

  /// Initializes the settings state by loading from the database and setting up a listener for saving changes.
  Future<ParentalControls> init() => _initializing ??= _initialize();

  Future<ParentalControls> _initialize() async {
    final dao = DriftDbService.instance.driftDb.uniqueRecordsDao;
    final saved = await dao.loadParentalControls();
    final native = MethodChannelService.instance;
    final policy = await native.getParentalPolicyState();
    // Migrate existing Drift settings only when native preferences do not exist.
    // An already-enforced policy must not be overwritten by stale UI/database state.
    if (policy['uninstallWindowTod'] == null) {
      await native.updateUninstallWindowTod(saved.uninstallWindowTime.toMinutes);
    }
    if (policy['isOn'] == null) {
      await native.updateInvincibleModeState(
        isOn: saved.isInvincibleModeOn,
        windowStartTod: saved.invincibleWindowTime.toMinutes,
      );
    }
    final actual = await native.getParentalPolicyState();
    final uninstall = actual['uninstallWindowTod'] as int?;
    final invincible = actual['invincibleWindowTod'] as int?;
    state = saved.copyWith(
      isInvincibleModeOn: actual['isOn'] as bool? ?? saved.isInvincibleModeOn,
      uninstallWindowTime: uninstall == null
          ? saved.uninstallWindowTime
          : TimeOfDayAdapter.fromMinutes(uninstall),
      invincibleWindowTime: invincible == null
          ? saved.invincibleWindowTime
          : TimeOfDayAdapter.fromMinutes(invincible),
    );
    if (state != saved) await dao.saveParentalControls(state);
    await refreshClockTamperStatus();

    /// Guard against duplicate listener registration (called from both constructor & SplashScreen)
    if (!_listenerAdded) {
      _listenerAdded = true;
      addListener(
        fireImmediately: false,
        (state) {
          dao.saveParentalControls(state);
        },
      );
    }

    return state;
  }

  Future<bool> _updatePolicy(Future<bool> Function() update) async {
    if (_changingPolicy) return false;
    _changingPolicy = true;
    try {
      await init();
      return await update();
    } finally {
      _changingPolicy = false;
    }
  }

  /// Switch protected access
  void switchProtectedAccess() =>
      state = state.copyWith(protectedAccess: !state.protectedAccess);

  /// Changes the start of the ten-minute uninstall window after native approval.
  Future<bool> changeUninstallWindowTime(TimeOfDayAdapter time) =>
      _updatePolicy(() async {
        final accepted = await MethodChannelService.instance
            .updateUninstallWindowTod(time.toMinutes);
        if (accepted) state = state.copyWith(uninstallWindowTime: time);
        return accepted;
      });

  /// Changes the start of the ten-minute Invincible window after native approval.
  Future<bool> changeInvincibleWindowTime(TimeOfDayAdapter time) =>
      _updatePolicy(() async {
        final accepted = await MethodChannelService.instance.updateInvincibleModeState(
          isOn: state.isInvincibleModeOn,
          windowStartTod: time.toMinutes,
        );
        if (accepted) state = state.copyWith(invincibleWindowTime: time);
        return accepted;
      });

  Future<bool> switchInvincibleMode() => _updatePolicy(() async {
        final next = !state.isInvincibleModeOn;
        final accepted = await MethodChannelService.instance.updateInvincibleModeState(
          isOn: next,
          windowStartTod: state.invincibleWindowTime.toMinutes,
        );
        if (accepted) state = state.copyWith(isInvincibleModeOn: next);
        return accepted;
      });

  void toggleIncludeAppsTimer() =>
      state = state.copyWith(includeAppsTimer: !state.includeAppsTimer);

  void toggleIncludeAppsLaunchLimit() => state =
      state.copyWith(includeAppsLaunchLimit: !state.includeAppsLaunchLimit);

  void toggleIncludeAppsActivePeriod() => state =
      state.copyWith(includeAppsActivePeriod: !state.includeAppsActivePeriod);

  void toggleIncludeGroupsTimer() =>
      state = state.copyWith(includeGroupsTimer: !state.includeGroupsTimer);

  void toggleIncludeGroupsActivePeriod() => state = state.copyWith(
      includeGroupsActivePeriod: !state.includeGroupsActivePeriod);

  void toggleIncludeShortsTimer() =>
      state = state.copyWith(includeShortsTimer: !state.includeShortsTimer);

  void toggleIncludeBedtimeSchedule() => state =
      state.copyWith(includeBedtimeSchedule: !state.includeBedtimeSchedule);
}
