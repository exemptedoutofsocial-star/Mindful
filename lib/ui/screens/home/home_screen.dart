/*
 *
 *  * Copyright (c) 2024 Mindful (https://github.com/akaMrNagar/Mindful)
 *  * Author : Pawan Nagar (https://github.com/akaMrNagar)
 *  *
 *  * This source code is licensed under the GPL-2.0 license license found in the
 *  * LICENSE file in the root directory of this source tree.
 *
 */

import 'dart:math';

import 'package:fluentui_system_icons/fluentui_system_icons.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_animate/flutter_animate.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/config/navigation/app_routes.dart';
import 'package:mindful/core/extensions/ext_build_context.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/config/app_constants.dart';
import 'package:mindful/config/hero_tags.dart';
import 'package:mindful/providers/focus/focus_mode_provider.dart';
import 'package:mindful/providers/system/mindful_settings_provider.dart';
import 'package:mindful/ui/common/scaffold_shell.dart';
import 'package:mindful/ui/dialogs/confirmation_dialog.dart';
import 'package:mindful/ui/screens/home/bedtime/tab_bedtime.dart';
import 'package:mindful/ui/screens/home/dashboard/customize_glance_cards.dart';
import 'package:mindful/ui/screens/home/dashboard/focus_now_fab.dart';
import 'package:mindful/ui/screens/home/dashboard/greetings_username.dart';
import 'package:mindful/ui/screens/home/dashboard/tab_dashboard.dart';
import 'package:mindful/ui/screens/home/notifications/new_notification_schedule_fab.dart';
import 'package:mindful/ui/screens/home/statistics/tab_statistics.dart';
import 'package:mindful/ui/screens/home/notifications/tab_notifications.dart';
import 'package:mindful/ui/transitions/default_hero.dart';

class HomeScreen extends ConsumerStatefulWidget {
  const HomeScreen({
    super.key,
    this.initialTabIndex,
  });

  final int? initialTabIndex;

  @override
  ConsumerState<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends ConsumerState<HomeScreen>
    with WidgetsBindingObserver {
  bool _checkingMandatorySchedule = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _showDonationDialog();
      _enforceMandatoryStudySchedule();
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _enforceMandatoryStudySchedule();
    }
  }

  Future<void> _enforceMandatoryStudySchedule() async {
    if (_checkingMandatorySchedule || !mounted) return;
    _checkingMandatorySchedule = true;
    try {
      final active = await MethodChannelService.instance
          .getActiveMandatoryStudySchedule();
      if (!mounted || active['isActive'] != true) return;
      final mode = active['mode'] as String? ?? 'focus';
      final label = active['label'] as String? ?? 'Study Block';
      final remainingSecs = (active['remainingSeconds'] as num?)?.toInt() ?? 0;
      if (remainingSecs < 30) return;

      if (mode == 'offline') {
        final offline =
            await MethodChannelService.instance.getOfflineLearningStatus();
        if (offline['isActive'] == true && mounted) {
          await MethodChannelService.instance
              .openBlackoutLauncher(mode: 'offline');
        }
        return;
      }

      // Online Focus mode: auto-start the EXACT normal Focus session (logged, emergencies & breaks intact!)
      final focusNotifier = ref.read(focusModeProvider.notifier);
      await focusNotifier.ready;
      if (!mounted) return;
      final existingSession = ref.read(focusModeProvider).activeSession.value;
      if (existingSession != null) return;
      final offline =
          await MethodChannelService.instance.getOfflineLearningStatus();
      if (offline['isActive'] == true || !mounted) return;

      await focusNotifier.startNewSession(durationSecs: remainingSecs);
      if (!mounted) return;
      context.showSnackAlert("Mandatory study window started: $label");
      Navigator.of(context).pushNamed(AppRoutes.activeSessionPath);
    } finally {
      _checkingMandatorySchedule = false;
    }
  }

  void _showDonationDialog() async {
    await Future.delayed(10.seconds);

    /// Add randomness (1 out of 10) to skip showing sometimes whenever possible
    final prob = Random().nextInt(10);
    debugPrint("Show donation dialog? : ${prob == 1}");
    if (!mounted || prob != 1) return;

    final isConfirm = await showConfirmationDialog(
      context: context,
      heroTag: HeroTags.donationDialogTag,
      title: context.locale.donation_card_title,
      info: context.locale.donation_card_info,
      icon: FluentIcons.handshake_20_regular,
      positiveLabel: context.locale.donation_card_button_donate,
    );

    if (!isConfirm) return;
    MethodChannelService.instance
        .launchUrl(AppConstants.gitHubDonationSectionUrl);
  }

  @override
  Widget build(BuildContext context) {
    final homeTab =
        ref.watch((mindfulSettingsProvider.select((v) => v.defaultHomeTab)));

    return PopScope(
      onPopInvokedWithResult: (didPop, _) => SystemNavigator.pop(),
      child: ScaffoldShell(
        initialTab: widget.initialTabIndex ?? homeTab.index,
        canGoBack: false,
        items: [
          NavbarItem(
            titleText: context.locale.dashboard_tab_title,
            icon: FluentIcons.home_20_regular,
            filledIcon: FluentIcons.home_20_filled,
            sliverBody: const TabDashboard(),
            titleBuilder: (_) => const GreetingsUsername(),
            fab: const FocusNowFab(),
            actions: const [
              CustomizeGlanceCards(),
              _SettingsButton(),
            ],
          ),
          NavbarItem(
            titleText: context.locale.statistics_tab_title,
            icon: FluentIcons.data_pie_24_regular,
            filledIcon: FluentIcons.data_pie_24_filled,
            sliverBody: const TabStatistics(),
          ),
          NavbarItem(
            icon: FluentIcons.alert_urgent_20_regular,
            filledIcon: FluentIcons.alert_urgent_20_filled,
            titleText: context.locale.notifications_tab_title,
            fab: const NewNotificationScheduleFab(),
            sliverBody: const TabNotifications(),
          ),
          NavbarItem(
            titleText: context.locale.bedtime_tab_title,
            icon: FluentIcons.sleep_20_regular,
            filledIcon: FluentIcons.sleep_20_filled,
            sliverBody: const TabBedtime(),
          ),
        ],
      ),
    );
  }
}

class _SettingsButton extends StatelessWidget {
  const _SettingsButton();

  @override
  Widget build(BuildContext context) {
    return DefaultHero(
      tag: HeroTags.donationDialogTag,
      child: IconButton(
        icon: const Icon(FluentIcons.settings_20_filled),
        onPressed: () =>
            Navigator.of(context).pushNamed(AppRoutes.settingsPath),
      ),
    );
  }
}
