import 'dart:io';

import 'package:drift/native.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mindful/core/database/app_database.dart';
import 'package:mindful/core/services/database_backup.dart';
import 'package:sqlite3/sqlite3.dart';

void main() {
  late Directory cache;
  late String live;
  late File backup;
  late AppDatabase db;

  setUp(() async {
    cache = await Directory.systemTemp.createTemp('mindful-test-');
    live = '${cache.path}/live.sqlite';
    backup = File('${cache.path}/backup.sqlite');
    db = AppDatabase(NativeDatabase(File(live)));
    await db.customStatement("INSERT INTO mindful_settings_table (username) VALUES ('Original')");
  });

  tearDown(() async {
    await db.close();
    await cache.delete(recursive: true);
  });

  Future<String> user() async => (await db
          .customSelect('SELECT username FROM mindful_settings_table')
          .getSingle())
      .read<String>('username');

  Future<void> snapshot() async {
    await backup.writeAsBytes(await DatabaseBackup.export(live, cache));
    await db.customStatement("UPDATE mindful_settings_table SET username = 'Current'");
  }

  test('restore includes committed WAL data and keeps the connection usable', () async {
    await db.customSelect('PRAGMA journal_mode = WAL').get();
    await db.customStatement("UPDATE mindful_settings_table SET username = 'Saved'");
    await snapshot();
    await DatabaseBackup.restore(live, backup, cache);
    expect(await user(), 'Saved');
    expect(db.schemaVersion, 9);
  });

  test('corrupt files never replace live records', () async {
    await backup.writeAsString('not a database');
    await expectLater(DatabaseBackup.restore(live, backup, cache), throwsA(anything));
    expect(await user(), 'Original');
  });

  test('future schema is rejected without touching the current data', () async {
    await snapshot();
    final other = sqlite3.open(backup.path);
    other.userVersion = db.schemaVersion + 1;
    other.dispose();
    await expectLater(DatabaseBackup.restore(live, backup, cache), throwsFormatException);
    expect(await user(), 'Current');
  });

  test('missing last table rolls back the entire restore', () async {
    await snapshot();
    final other = sqlite3.open(backup.path);
    other.execute('DROP TABLE notifications_table');
    other.dispose();
    await expectLater(DatabaseBackup.restore(live, backup, cache), throwsA(anything));
    expect(await user(), 'Current');
    expect(cache.listSync().whereType<Directory>(), isEmpty);
  });
}
