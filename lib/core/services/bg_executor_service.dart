import 'package:drift/drift.dart';
import 'package:flutter/services.dart';
import 'package:mindful/core/database/app_database.dart';
import 'package:mindful/core/services/crash_log_service.dart';
import 'package:mindful/core/services/drift_db_service.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/core/utils/date_time_utils.dart';
import 'package:mindful/initializer.dart';

/// This class handles the Flutter method channel and is responsible for invoking flutter code.
///
/// The service executes tasks requested by native side in background.
class BgExecutorService {
  /// Singleton instance.
  static final BgExecutorService instance = BgExecutorService._();

  /// Private constructor for enforcing the singleton pattern.
  BgExecutorService._();

  /// The method channel object used for communication.
  final MethodChannel _methodChannel = const MethodChannel(
    'com.mindful.android.methodchannel.bg',
  );

  /// Return the actual task result through the original MethodChannel call.
  Future<void> init() async {
    _methodChannel.setMethodCallHandler((call) async {
      await MethodChannelService.instance.init();
      await DriftDbService.instance.init();
      try {
        switch (call.method) {
          case 'onBootOrAppUpdate':
            await Initializer.initializeServicesAndSchedules();
          case 'onMidnightReset':
            await _onMidnightReset();
          default:
            throw MissingPluginException(call.method);
        }
      } finally {
        await DriftDbService.instance.driftDb.close();
      }
    });
  }

  /// This method will be invoked everyday at Midnight 12
  ///
  /// Backup app's usage for yesterday to database
  Future<void> _onMidnightReset() async {
    final dynamicDao = DriftDbService.instance.driftDb.dynamicRecordsDao;
    final uniqueDao = DriftDbService.instance.driftDb.uniqueRecordsDao;

    /// Load crash logs
    await CrashLogService.instance.loadLogsFromNativeToDriftDb();

    /// Date yesterday
    final today = dateToday;
    final dateYesterday = today.copyWith(day: today.day - 1);

    /// ============== Clean older notifications ===============
    final notificationHistoryDays =
        (await uniqueDao.loadNotificationSettings()).notificationHistoryWeeks *
            7;
    await dynamicDao.removeBatchNotificationsBefore(
      dateYesterday.copyWith(day: dateYesterday.day - notificationHistoryDays),
    );

    /// ============== Clean older usage and insert fresh ===============

    /// Remove usages before the specified history time
    final usageHistoryDays =
        (await uniqueDao.loadMindfulSettings()).usageHistoryWeeks * 7;
    await dynamicDao.removeBatchAppUsagesBefore(
      dateYesterday.copyWith(day: dateYesterday.day - usageHistoryDays),
    );

    /// Fetch and insert usage for yesterday
    final usages =
        await MethodChannelService.instance.fetchAppsUsageForInterval(
      start: dateYesterday,
      end: today,
    );

    final usageCompanions = usages.entries
        .map(
          (entry) => AppUsageTableCompanion(
            date: Value(dateYesterday),
            packageName: Value(entry.key),
            screenTime: Value(entry.value.screenTime),
            mobileData: Value(entry.value.mobileData),
            wifiData: Value(entry.value.wifiData),
          ),
        )
        .toList();

    await dynamicDao.insertBatchAppUsages(usageCompanions);
  }
}
