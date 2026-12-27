import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/core/utils/date_time_utils.dart';
import 'package:mindful/models/usage_model.dart';
import 'package:mindful/providers/shared_unique_data_provider.dart';

/// A state notifier provider that manages a map of Package and installed Android applications and respected usage for today.
final todaysAppsUsageProvider = StateNotifierProvider<TodaysUsageNotifier,
    AsyncValue<Map<String, UsageModel>>>(
  (ref) => TodaysUsageNotifier(
    ref.watch(sharedUniqueDataProvider.select((v) => v.excludedApps)),
  ),
);

class TodaysUsageNotifier
    extends StateNotifier<AsyncValue<Map<String, UsageModel>>> {
  final List<String> _excludedApps;
  int _request = 0;

  TodaysUsageNotifier(this._excludedApps) : super(const AsyncLoading()) {
    refreshTodaysUsage();
  }

  /// Fetches and updates apps usage for today.
  Future<void> refreshTodaysUsage({bool resetState = false}) async {
    final request = ++_request;
    /// Set to loading if already loaded
    if (resetState) state = const AsyncLoading();

    final usageMap =
        await MethodChannelService.instance.fetchAppsUsageForInterval(
      start: dateToday,
      end: DateTime.now(),
    );

    if (!mounted || request != _request) return;
    state = AsyncData({
      for (final entry in usageMap.entries)
        if (!_excludedApps.contains(entry.key)) entry.key: entry.value,
    });
  }
}
