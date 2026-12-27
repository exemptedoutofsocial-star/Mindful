import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mindful/providers/study/study_providers.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('com.mindful.android.methodchannel.fg');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late ProviderContainer container;
  late DailyTodosNotifier todos;
  late List<int> deleted;
  late int inserts;
  late int? insertedId;
  late bool allowSave;
  late List<Map<String, Object>>? events;

  setUp(() {
    var tasksJson = '[]';
    var progressJson = '{}';
    events = [];
    allowSave = true;
    deleted = [];
    inserts = 0;
    insertedId = 77;
    messenger.setMockMethodCallHandler(channel, (call) async {
      switch (call.method) {
        case 'getDailyTodosJson':
          return tasksJson;
        case 'saveDailyTodosJson':
          if (!allowSave) return false;
          tasksJson = call.arguments as String;
          return true;
        case 'getStudyProgressJson':
          return progressJson;
        case 'saveStudyProgressJson':
          progressJson = call.arguments as String;
          return true;
        case 'upsertCalendarEvent':
          inserts++;
          return insertedId;
        case 'deleteCalendarEvent':
          deleted.add(call.arguments['eventId'] as int);
          return true;
        case 'getUpcomingCalendarEvents':
          return events;
        default:
          throw StateError(call.method);
      }
    });
    container = ProviderContainer();
    todos = container.read(dailyTodosProvider.notifier);
  });

  tearDown(() {
    container.dispose();
    messenger.setMockMethodCallHandler(channel, null);
  });

  test('two rapid taps undo completion without double counting', () async {
    expect(await todos.addTask('Read'), isTrue);
    final id = container.read(dailyTodosProvider).single.id;
    await Future.wait([todos.toggleTask(id), todos.toggleTask(id)]);
    await todos.load();
    expect(container.read(dailyTodosProvider).single.isDone, isFalse);
    final progress = container.read(studyProgressProvider);
    expect(progress.todoHeatmap, isEmpty);
    expect(progress.rewardedTaskIds, [id]);
    expect(progress.xpTotal, 15);
  });

  test('concurrent schedule and delete use the latest persisted link', () async {
    await todos.addTask('Read');
    final id = container.read(dailyTodosProvider).single.id;
    final first = todos.scheduleTask(id, dueEpochMs: 60000);
    final second = todos.scheduleTask(id, dueEpochMs: 60000);
    final remove = todos.deleteTask(id);
    expect((await first)?.calendarEventId, 77);
    expect((await second)?.calendarEventId, 77);
    expect(await remove, isTrue);
    expect(inserts, 1);
    expect(deleted, [77]);
    expect(await todos.scheduleTask(id, dueEpochMs: 60000), isNull);
    expect(inserts, 1);
    expect(container.read(dailyTodosProvider), isEmpty);
  });

  test('failed saves never create events, failed links keep local tasks', () async {
    allowSave = false;
    expect(await todos.addTimedTask('Read', dueEpochMs: 60000), isNull);
    expect(inserts, 0);
    allowSave = true;
    insertedId = null;
    final saved = await todos.addTimedTask('Read', dueEpochMs: 60000);
    expect(saved?.dueEpochMs, 60000);
    expect(saved?.calendarEventId, isNull);
    expect(inserts, 1);
    await todos.load();
    expect(container.read(dailyTodosProvider).single.title, 'Read');
  });

  test('sync distinguishes provider failure from zero changes', () async {
    events = null;
    expect(await todos.syncFromGoogleCalendar(), -1);
    events = [];
    expect(await todos.syncFromGoogleCalendar(), 0);
  });

  test('recurring occurrences stay separate and imported events are read-only',
      () async {
    events = [
      for (final start in [60000, 86460000])
        {'eventId': 9, 'title': 'Read', 'startMs': start, 'recurring': true},
    ];
    expect(await todos.syncFromGoogleCalendar(), 2);
    final first = container.read(dailyTodosProvider).first;
    await todos.toggleTask(first.id);
    expect(await todos.syncFromGoogleCalendar(), 0);
    final items = container.read(dailyTodosProvider);
    expect(items.length, 2);
    expect(items.first.isDone, isTrue);
    expect(items.last.isDone, isFalse);
    expect(await todos.scheduleTask(first.id, dueEpochMs: 90000), isNull);
    expect(await todos.deleteTask(first.id), isTrue);
    expect(deleted, isEmpty);
    expect(inserts, 0);
  });
}
