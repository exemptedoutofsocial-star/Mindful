import 'dart:io';
import 'dart:isolate';
import 'dart:typed_data';

import 'package:drift/native.dart';
import 'package:mindful/core/database/app_database.dart';
import 'package:sqlite3/sqlite3.dart';

/// Keep the live database open. Other isolates may still hold connections to it.
class DatabaseBackup {
  static Future<Uint8List> export(String livePath, Directory cache) async {
    final temp = await cache.createTemp('mindful-export-');
    try {
      final snapshot = '${temp.path}/snapshot.sqlite';
      await Isolate.run(() {
        final db = sqlite3.open(livePath, mode: OpenMode.readWrite);
        try {
          db.execute('PRAGMA busy_timeout = 5000');
          // SQLite provides a consistent snapshot including committed WAL pages.
          db.execute('VACUUM INTO ?', [snapshot]);
        } finally {
          db.dispose();
        }
      });
      return await File(snapshot).readAsBytes();
    } finally {
      await temp.delete(recursive: true);
    }
  }

  static Future<void> restore(
    String livePath,
    File source,
    Directory cache,
  ) async {
    final temp = await cache.createTemp('mindful-restore-');
    try {
      final staged = await source.copy('${temp.path}/candidate.sqlite');
      final path = staged.path;
      await Isolate.run(() => _restoreCopy(livePath, path));
    } finally {
      await temp.delete(recursive: true);
    }
  }

  static Future<void> _restoreCopy(String livePath, String path) async {
    final candidate = sqlite3.open(path, mode: OpenMode.readOnly);
    late final int version;
    try {
      candidate.execute('PRAGMA trusted_schema = OFF');
      version = candidate.userVersion;
      final objects = candidate.select(
        "SELECT name, type, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'",
      );
      final names = objects.map((row) => row['name']).toSet();
      if (version < 1 ||
          !names.containsAll({'mindful_settings_table', 'focus_sessions_table'}) ||
          objects.any((row) =>
              !const {'table', 'index'}.contains(row['type']) ||
              row['sql'].toString().toUpperCase().contains('VIRTUAL TABLE')) ||
          candidate.select('PRAGMA integrity_check(1)').single.values.first != 'ok') {
        throw const FormatException('Invalid Mindful backup');
      }
    } finally {
      candidate.dispose();
    }

    // Run existing migrations only against the disposable copy. Always select
    // columns by their generated names, never by physical order in a backup.
    final staged = AppDatabase(NativeDatabase(File(path)));
    final tables = <String, List<String>>{};
    try {
      if (version > staged.schemaVersion) {
        throw const FormatException('This backup needs a newer Mindful version');
      }
      await staged.customSelect('SELECT 1').get();
      for (final table in staged.allTables) {
        tables[table.actualTableName] =
            table.$columns.map((column) => '"${column.$name}"').toList();
      }
    } finally {
      await staged.close();
    }

    final db = sqlite3.open(livePath, mode: OpenMode.readWrite);
    try {
      db.execute('PRAGMA busy_timeout = 5000');
      db.execute('PRAGMA trusted_schema = OFF');
      db.execute('ATTACH DATABASE ? AS incoming', [path]);
      final incomingVersion =
          db.select('PRAGMA incoming.user_version').single.values.first;
      if (db.userVersion != incomingVersion) {
        throw const FormatException('Database versions do not match');
      }
      db.execute('BEGIN IMMEDIATE');
      try {
        for (final entry in tables.entries) {
          final table = '"${entry.key}"';
          final columns = entry.value.join(', ');
          // Qualify column references so SQLite cannot treat a missing
          // double-quoted column as a string literal.
          final fields = entry.value.map((c) => 'src.$c').join(', ');
          db.execute('DELETE FROM main.$table');
          db.execute('INSERT INTO main.$table ($columns) '
              'SELECT $fields FROM incoming.$table AS src');
        }
        db.execute('COMMIT');
      } catch (_) {
        db.execute('ROLLBACK');
        rethrow;
      }
    } finally {
      db.dispose();
    }
  }
}
