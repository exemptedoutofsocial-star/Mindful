/*
 *
 *  * Copyright (c) 2024 Mindful (https://github.com/akaMrNagar/Mindful)
 *  * Author : Pawan Nagar (https://github.com/akaMrNagar)
 *  *
 *  * This source code is licensed under the GPL-2.0 license license found in the
 *  * LICENSE file in the root directory of this source tree.
 *
 */

import 'package:fluentui_system_icons/fluentui_system_icons.dart';
import 'package:flutter/material.dart';
import 'package:flutter_animate/flutter_animate.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/core/enums/item_position.dart';
import 'package:mindful/core/enums/session_type.dart';
import 'package:mindful/core/extensions/ext_build_context.dart';
import 'package:mindful/core/extensions/ext_duration.dart';
import 'package:mindful/core/extensions/ext_widget.dart';
import 'package:mindful/config/hero_tags.dart';
import 'package:mindful/providers/focus/focus_mode_provider.dart';
import 'package:mindful/providers/study/study_providers.dart';
import 'package:mindful/providers/system/parental_controls_provider.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/ui/common/default_dropdown_tile.dart';
import 'package:mindful/ui/common/default_expandable_list_tile.dart';
import 'package:mindful/ui/common/default_list_tile.dart';
import 'package:mindful/ui/common/device_dnd_tile.dart';
import 'package:mindful/ui/common/content_section_header.dart';
import 'package:mindful/ui/common/styled_text.dart';
import 'package:mindful/ui/dialogs/timer_picker_dialog.dart';
import 'package:mindful/ui/permissions/dnd_switch_tile.dart';
import 'package:mindful/ui/transitions/default_hero.dart';
import 'package:sliver_tools/sliver_tools.dart';

class FocusConfigurations extends ConsumerWidget {
  const FocusConfigurations({super.key});

  void _pickSessionDuration(
    BuildContext context,
    WidgetRef ref,
    int prevTimer,
  ) async {
    final newTimer = await showFocusTimerPicker(
      heroTag: HeroTags.focusModeTimerTileTag,
      context: context,
      initialTime: prevTimer,
    );

    if (newTimer == null || newTimer == prevTimer) return;
    ref.read(focusModeProvider.notifier).setSessionDuration(newTimer);
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final sessionType =
        ref.watch(focusModeProvider.select((v) => v.focusMode.sessionType));

    final isSessionActive = ref
        .watch(focusModeProvider.select((v) => v.activeSession.value != null));

    final profile = ref.watch(focusModeProvider.select((v) => v.focusProfile));
    final studyCfg = ref.watch(studyConfigProvider);
    final blackoutEnabled = studyCfg.focusBlackoutLauncherEnabled;

    return MultiSliver(
      children: [
        ContentSectionHeader(
          title: context.locale.quick_actions_heading,
        ).sliver,

        /// Session tag
        DefaultDropdownTile<SessionType>(
          position: ItemPosition.top,
          enabled: !isSessionActive,
          titleText: context.locale.focus_profile_tile_title,
          dialogIcon: FluentIcons.door_tag_20_filled,
          value: sessionType,
          onSelected: ref.read(focusModeProvider.notifier).setSessionType,
          items: sessionTypeLabels(context)
              .entries
              .map((e) => DefaultDropdownItem(label: e.value, value: e.key))
              .toList(),
        ).sliver,

        /// Session timer
        DefaultHero(
          tag: HeroTags.focusModeTimerTileTag,
          child: DefaultListTile(
            position: ItemPosition.mid,
            enabled: !isSessionActive,
            titleText: context.locale.focus_session_duration_tile_title,
            subtitle: StyledText(
              profile.sessionDuration > 0
                  ? profile.sessionDuration.seconds.toTimeFull(context)
                  : context.locale.focus_session_duration_tile_subtitle,
              fontSize: 14,
              isSubtitle: true,
            ),
            onPressed: () => _pickSessionDuration(
              context,
              ref,
              profile.sessionDuration,
            ),
          ),
        ),

        DefaultExpandableListTile(
          position: ItemPosition.mid,
          titleText: context.locale.focus_profile_customization_tile_title,
          subtitleText:
              context.locale.focus_profile_customization_tile_subtitle,
          content: Column(
            children: [
              /// Enforce focus mode
              DefaultListTile(
                position: ItemPosition.mid,
                enabled: !isSessionActive,
                switchValue: profile.enforceSession,
                titleText: context.locale.focus_enforce_tile_title,
                subtitleText: context.locale.focus_enforce_tile_subtitle,
                onPressed: () => ref
                    .read(focusModeProvider.notifier)
                    .setEnforceFocus(!profile.enforceSession),
              ),

              /// Block Home screen & switch to Mindful's Blackout Launcher
              DefaultListTile(
                position: ItemPosition.mid,
                switchValue: blackoutEnabled,
                titleText: "Block Home & use Blackout Launcher",
                subtitleText:
                    "Redirects Home screen to Mindful's minimal focus launcher with your saved dock apps.",
                onPressed: () async {
                  if (blackoutEnabled) {
                    await ref.read(parentalControlsProvider.notifier).init();
                    final restricted = await MethodChannelService.instance
                        .isInvincibleModeRestrictingNow();
                    if (!context.mounted) return;
                    if (restricted) {
                      context.showSnackAlert(
                        context.locale.invincible_mode_snack_alert,
                      );
                      return;
                    }
                  }
                  final latest = ref.read(studyConfigProvider);
                  await ref.read(studyConfigProvider.notifier).update(
                        latest.copyWith(
                          focusBlackoutLauncherEnabled: !blackoutEnabled,
                        ),
                      );
                },
              ),

              /// Restrict power off / restart menu during focus
              DefaultListTile(
                position: ItemPosition.mid,
                switchValue: studyCfg.blockPowerMenuDuringFocus,
                titleText: "Block power off / restart menu",
                subtitleText:
                    "Dismisses the on-screen power menu during active Focus, Offline & Anki locks. (Note: Android hardware forced reboot cannot be blocked by apps.)",
                onPressed: () async {
                  if (studyCfg.blockPowerMenuDuringFocus) {
                    await ref.read(parentalControlsProvider.notifier).init();
                    final restricted = await MethodChannelService.instance
                        .isInvincibleModeRestrictingNow();
                    if (!context.mounted) return;
                    if (restricted) {
                      context.showSnackAlert(
                        context.locale.invincible_mode_snack_alert,
                      );
                      return;
                    }
                  }
                  final latest = ref.read(studyConfigProvider);
                  await ref.read(studyConfigProvider.notifier).update(
                        latest.copyWith(
                          blockPowerMenuDuringFocus:
                              !latest.blockPowerMenuDuringFocus,
                        ),
                      );
                },
              ),

              /// Floating draggable timer bubble
              DefaultListTile(
                position: ItemPosition.mid,
                switchValue: studyCfg.floatingTimerEnabled,
                titleText: "Floating draggable timer",
                subtitleText:
                    "Shows a small movable timer pill during focus modes. Tap to return to the Focus screen.",
                onPressed: () async {
                  final latest = ref.read(studyConfigProvider);
                  await ref.read(studyConfigProvider.notifier).update(
                        latest.copyWith(
                          floatingTimerEnabled: !latest.floatingTimerEnabled,
                        ),
                      );
                },
              ),

              /// Floating draggable brain dump bubble
              DefaultListTile(
                position: ItemPosition.mid,
                switchValue: studyCfg.floatingBrainDumpEnabled,
                titleText: "Floating draggable Brain Dump",
                subtitleText:
                    "Shows a movable capture bubble during focus modes to park wandering thoughts (+5 XP).",
                onPressed: () async {
                  final latest = ref.read(studyConfigProvider);
                  await ref.read(studyConfigProvider.notifier).update(
                        latest.copyWith(
                          floatingBrainDumpEnabled:
                              !latest.floatingBrainDumpEnabled,
                        ),
                      );
                },
              ),

              /// Should start dnd
              DndSwitchTile(
                enabled: !isSessionActive,
                switchValue: profile.shouldStartDnd,
                position: ItemPosition.mid,
                onPressed: () => ref
                    .read(focusModeProvider.notifier)
                    .setShouldStartDnd(!profile.shouldStartDnd),
              ),

              /// Manage Dnd settings
              const DeviceDndTile(
                position: ItemPosition.mid,
              ),
            ],
          ),
        ),
      ],
    );
  }
}
