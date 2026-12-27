import 'package:drift/native.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mindful/core/database/adapters/time_of_day_adapter.dart';
import 'package:mindful/core/database/app_database.dart';
import 'package:mindful/core/enums/session_state.dart';
import 'package:mindful/core/enums/session_type.dart';
import 'package:mindful/core/extensions/ext_date_time.dart';
import 'package:mindful/core/services/drift_db_service.dart';
import 'package:mindful/core/utils/provider_utils.dart';
import 'package:mindful/models/study_models.dart';
import 'package:mindful/providers/focus/focus_mode_provider.dart';
import 'package:mindful/providers/study/study_providers.dart';
import 'package:mindful/providers/usage/weekly_device_usage_provider.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('bedtime is start-inclusive and end-exclusive across midnight', () {
    const start = TimeOfDayAdapter(hour: 22, minute: 30);
    const end = TimeOfDayAdapter(hour: 6, minute: 0);
    expect(DateTime(2026, 2, 1, 22, 30).isBetweenTod(start, end), isTrue);
    expect(DateTime(2026, 2, 2, 1).isBetweenTod(start, end), isTrue);
    expect(DateTime(2026, 2, 2, 6).isBetweenTod(start, end), isFalse);
    expect(DateTime(2026, 2, 2, 7).isBetweenTod(start, start), isFalse);
  });

  test('calendar weeks cover seven midnights across a year boundary', () {
    final week = generateEmptyWeekUsage(DateTime(2026, 1, 4, 23));
    expect(week.keys.first, DateTime(2025, 12, 29));
    expect(week.keys.last, DateTime(2026, 1, 4));
    expect(week, hasLength(7));
    expect(DateTime(2024, 2).daysInMonth, 29);
  });

  test('top tasks follow widget deadlines and keep equal dates stable', () {
    DailyTodoItem task(String name, int? due, {bool done = false}) =>
        DailyTodoItem(id: name, title: name, createdAtMs: 0, dueEpochMs: due, isDone: done);
    final tasks = [task('undated', null), task('later', 20), task('done', 1, done: true),
      task('first', 10), task('second', 10), task('also undated', 0)];
    expect(DailyTodoItem.pendingByDeadline(tasks).map((e) => e.id),
        ['first', 'second', 'later', 'undated', 'also undated']);
    expect(tasks.first.id, 'undated');
  });

  group('in-memory history', () {
    late AppDatabase db;
    setUp(() {
      db = AppDatabase(NativeDatabase.memory());
      DriftDbService.instance.driftDb = db;
    });
    tearDown(() => db.close());

    test('linked timers survive rejected stops and app removals, and start only once', () async {
      const channel = MethodChannel('com.mindful.android.methodchannel.fg');
      final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      var cycle = '{}';
      var allowed = false;
      var starts = 0;
      var offline = true;
      messenger.setMockMethodCallHandler(channel, (call) async {
        switch (call.method) {
          case 'getOfflineLearningStatus':
            return {'isActive': offline};
          case 'getPomodoroStateJson':
            return cycle;
          case 'savePomodoroStateJson':
            cycle = call.arguments as String;
            starts++;
            return true;
          case 'setPomodoroBreak':
            return true;
          case 'updateFocusSession':
            return (call.arguments as String).contains('example.chat');
          case 'giveUpOrFinishFocusSession':
            if (!allowed) return false;
            cycle = '{}';
            return true;
          default:
            throw StateError(call.method);
        }
      });
      addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
      final container = ProviderContainer();
      addTearDown(container.dispose);
      final focus = container.read(focusModeProvider.notifier);
      final timer = container.read(pomodoroProvider.notifier);
      await focus.ready;
      await focus.insertRemoveDistractingApp('example.chat', true);
      expect(await timer.start(focus: focus), isFalse);
      expect(starts, 0);
      offline = false;
      expect(await Future.wait([timer.start(focus: focus), timer.start(focus: focus)]),
          [true, false]);
      expect(starts, 1);
      final active = focus.activeSession!;
      final start = container.read(pomodoroProvider).cycleStartEpochMs;
      await focus.insertRemoveDistractingApp('example.chat', false);
      final profile = await db.dynamicRecordsDao.fetchFocusProfileBySessionType(active.type);
      expect(profile.distractingApps, contains('example.chat'));
      expect(await timer.stop(focus: focus, cycleStartEpochMs: start), isFalse);
      expect(focus.activeSession?.id, active.id);
      expect(container.read(pomodoroProvider).phase, PomodoroPhase.work);
      allowed = true;
      expect(await timer.stop(focus: focus, cycleStartEpochMs: start), isTrue);
      await timer.refreshAfterFocusStop();
      expect(container.read(pomodoroProvider).phase, PomodoroPhase.idle);
      expect(focus.activeSession, isNull);
      final saved = await db.dynamicRecordsDao.fetchFocusSessionById(active.id);
      expect(saved?.durationSecs, 0);
      expect(saved?.state, SessionState.failed);
    });

    test('empty usage permissions terminate after one history scan', () async {
      const channel = MethodChannel('com.mindful.android.methodchannel.fg');
      final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      final ranges = <List<DateTime>>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        final args = call.arguments as Map;
        ranges.add([
          DateTime.fromMillisecondsSinceEpoch(args['startDateTime'] as int),
          DateTime.fromMillisecondsSinceEpoch(args['endDateTime'] as int),
        ]);
        return [];
      });
      addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
      final today = DateTime.now().dateOnly;
      final usage = WeeklyDeviceUsageNotifier(today.weekRange, {});
      addTearDown(usage.dispose);
      await usage.initialLoad;
      await Future<void>.delayed(const Duration(milliseconds: 25));
      expect(ranges, hasLength(10));
      expect(ranges.first.last, today);
      expect(ranges.last.first, today.copyWith(day: today.day - 10));
      for (final range in ranges) {
        expect(range.first.endOfDay, range.last);
      }
    });

    test('active and zero-work sessions do not inflate productive days', () async {
      final dao = db.dynamicRecordsDao;
      final day = DateTime(2026, 1, 3);
      final session = await dao.insertFocusSession(type: SessionType.study, durationSecs: 1500);
      Future<Map<DateTime, int>> totals() =>
          dao.fetchSessionsDurationMapForInterval(day, day.endOfDay);
      await dao.updateFocusSessionById(session.copyWith(startDateTime: day));
      expect(await totals(), isEmpty);
      await dao.updateFocusSessionById(session.copyWith(
        startDateTime: day, state: SessionState.failed, durationSecs: 0,
      ));
      expect(await totals(), isEmpty);
      await dao.updateFocusSessionById(session.copyWith(
        startDateTime: day, state: SessionState.successful,
      ));
      expect(await totals(), {day: 1500});
    });
  });
}
