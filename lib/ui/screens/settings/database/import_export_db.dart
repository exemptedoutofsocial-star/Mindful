/*
 *
 *  * Copyright (c) 2024 Mindful (https://github.com/akaMrNagar/Mindful)
 *  * Author : Pawan Nagar (https://github.com/akaMrNagar)
 *  *
 *  * This source code is licensed under the GPL-2.0 license license found in the
 *  * LICENSE file in the root directory of this source tree.
 *
 */

import 'dart:io';

import 'package:file_picker/file_picker.dart';
import 'package:fluentui_system_icons/fluentui_system_icons.dart';
import 'package:flutter/material.dart';
import 'package:flutter_animate/flutter_animate.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:intl/intl.dart';
import 'package:mindful/core/enums/item_position.dart';
import 'package:mindful/core/extensions/ext_build_context.dart';
import 'package:mindful/core/extensions/ext_widget.dart';
import 'package:mindful/core/services/database_backup.dart';
import 'package:mindful/core/services/drift_db_service.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/config/hero_tags.dart';
import 'package:mindful/core/utils/db_utils.dart';
import 'package:mindful/ui/common/content_section_header.dart';
import 'package:mindful/ui/common/default_list_tile.dart';
import 'package:mindful/ui/dialogs/confirmation_dialog.dart';
import 'package:mindful/ui/dialogs/time_countdown_dialog.dart';
import 'package:path_provider/path_provider.dart';
import 'package:mindful/ui/transitions/default_hero.dart';
import 'package:sliver_tools/sliver_tools.dart';

class ImportExportDb extends ConsumerStatefulWidget {
  const ImportExportDb({super.key});

  @override
  ConsumerState<ConsumerStatefulWidget> createState() => _ImportExportDbState();
}

class _ImportExportDbState extends ConsumerState<ImportExportDb> {
  bool _isExporting = false;
  bool _isImporting = false;

  @override
  Widget build(BuildContext context) {
    return MultiSliver(
      children: [
        ContentSectionHeader(title: context.locale.database_tab_title).sliver,

        /// Import
        DefaultHero(
          tag: HeroTags.importDatabaseTileTag,
          child: DefaultListTile(
            position: ItemPosition.top,
            titleText: context.locale.import_db_tile_title,
            subtitleText: context.locale.import_db_tile_subtitle,
            leadingIcon: FluentIcons.arrow_download_20_regular,
            trailing: _isImporting
                ? const SizedBox.square(
                    dimension: 24,
                    child:
                        CircularProgressIndicator(strokeCap: StrokeCap.round),
                  )
                : const Icon(FluentIcons.chevron_right_20_regular),
            onPressed: _importDatabase,
          ),
        ).sliver,

        /// Export
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: context.locale.export_db_tile_title,
          subtitleText: context.locale.export_db_tile_subtitle,
          leadingIcon: FluentIcons.arrow_upload_20_regular,
          trailing: _isExporting
              ? const SizedBox.square(
                  dimension: 24,
                  child: CircularProgressIndicator(strokeCap: StrokeCap.round),
                )
              : const Icon(FluentIcons.chevron_right_20_regular),
          onPressed: _exportDatabase,
        ).sliver,
      ],
    );
  }

  void _importDatabase() async {
    if (_isImporting || _isExporting) return;
    try {
      setState(() => _isImporting = true);

      final result = await FilePicker.platform.pickFiles(
        compressionQuality: 0,
        type: FileType.any,
      );
      if (!mounted || result == null || result.count == 0) return;
      final selected = result.files.first;
      if (selected.extension?.toLowerCase() != 'sqlite') {
        throw const FormatException('Select a Mindful SQLite backup');
      }
      final confirmed = await showConfirmationDialog(
        context: context,
        heroTag: HeroTags.importDatabaseTileTag,
        title: context.locale.import_db_tile_title,
        info: 'This will replace the current database with the selected backup. '
            'Export your current data first if you want to keep it.',
        icon: FluentIcons.arrow_download_20_regular,
        positiveLabel: context.locale.import_db_tile_title,
      );
      if (!mounted || !confirmed) return;
      final service = MethodChannelService.instance;
      if (await service.isInvincibleModeRestrictingNow()) {
        if (mounted) {
          context.showSnackAlert(context.locale.invincible_mode_snack_alert);
        }
        return;
      }
      if (!mounted) return;
      await DatabaseBackup.restore(
        await getSqliteDbPath(),
        File(selected.xFile.path),
        await getTemporaryDirectory(),
      );
      if (mounted) {
        await showCountDownDialog(
          context: context,
          heroTag: HeroTags.importDatabaseTileTag,
          timerDuration: 5.seconds,
          title: context.locale.app_restart_dialog_title,
          info: context.locale.app_restart_dialog_info,
          icon: FluentIcons.arrow_repeat_all_20_filled,
          onCountDownFinish: service.restartApp,
        );
      } else {
        await service.restartApp();
      }
    } catch (e) {
      debugPrint("Error occurred while importing database: $e");
      if (!mounted) return;
      context.showSnackAlert(context.locale.operation_failed_snack_alert);
    } finally {
      if (mounted) {
        setState(() => _isImporting = false);
      }
    }
  }

  void _exportDatabase() async {
    if (_isImporting || _isExporting) return;
    try {
      setState(() => _isExporting = true);

      final dbFileBytes = await DatabaseBackup.export(
        await getSqliteDbPath(),
        await getTemporaryDirectory(),
      );
      if (!mounted) return;
      final timeStamp = DateFormat("yyyy-MM-dd'T'HH-mm-ss").format(DateTime.now());
      final dbVersionCode = DriftDbService.instance.driftDb.schemaVersion;
      final mindfulVersionCode = MethodChannelService
          .instance.deviceInfo.mindfulVersion
          .split("+")
          .lastOrNull;

      await FilePicker.platform.saveFile(
        fileName:
            "Mindful_v${mindfulVersionCode}_dbv${dbVersionCode}_$timeStamp.sqlite",
        bytes: dbFileBytes,
      );
    } catch (e) {
      debugPrint("Error occurred while exporting database: $e");
      if (!mounted) return;
      context.showSnackAlert(context.locale.operation_failed_snack_alert);
    } finally {
      if (mounted) {
        setState(() => _isExporting = false);
      }
    }
  }
}
