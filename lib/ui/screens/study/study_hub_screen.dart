import 'dart:async';

import 'package:fluentui_system_icons/fluentui_system_icons.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/config/navigation/app_routes.dart';
import 'package:mindful/core/enums/item_position.dart';
import 'package:mindful/core/extensions/ext_build_context.dart';
import 'package:mindful/core/extensions/ext_widget.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/models/study_models.dart';
import 'package:mindful/providers/apps/apps_info_provider.dart';
import 'package:mindful/providers/focus/focus_mode_provider.dart';
import 'package:mindful/providers/study/study_providers.dart';
import 'package:mindful/providers/system/parental_controls_provider.dart';
import 'package:mindful/ui/common/content_section_header.dart';
import 'package:mindful/ui/common/default_list_tile.dart';
import 'package:mindful/ui/common/rounded_container.dart';
import 'package:mindful/ui/common/scaffold_shell.dart';
import 'package:mindful/ui/common/sliver_tabs_bottom_padding.dart';
import 'package:mindful/ui/common/styled_text.dart';
import 'package:mindful/ui/controllers/tab_controller_provider.dart';
import 'package:mindful/ui/dialogs/confirmation_dialog.dart';

/// Returns `true` if relaxing/disabling a restriction is permitted right now.
/// Under Invincible strict mode, weakening actions are blocked outside the
/// configured Invincible window.
bool _canRelaxUnderInvincibleMode(BuildContext context, WidgetRef ref) {
  final isInvincibleOn =
      ref.read(parentalControlsProvider.select((v) => v.isInvincibleModeOn));
  final isBetweenWindow =
      ref.read(parentalControlsProvider.notifier).isBetweenInvincibleWindow;

  if (isInvincibleOn && !isBetweenWindow) {
    context.showSnackAlert(context.locale.invincible_mode_snack_alert);
    return false;
  }
  return true;
}

class StudyHubScreen extends ConsumerWidget {
  const StudyHubScreen({super.key, this.initialTabIndex});

  final int? initialTabIndex;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return ScaffoldShell(
      initialTab: (initialTabIndex ?? 0).clamp(0, 4),
      items: [
        NavbarItem(
          icon: FluentIcons.timer_20_regular,
          filledIcon: FluentIcons.timer_20_filled,
          titleText: "Pomodoro",
          sliverBody: const _PomodoroTab(),
        ),
        NavbarItem(
          icon: FluentIcons.lock_closed_20_regular,
          filledIcon: FluentIcons.lock_closed_20_filled,
          titleText: "Offline",
          sliverBody: const _OfflineLearningTab(),
        ),
        NavbarItem(
          icon: FluentIcons.shield_checkmark_20_regular,
          filledIcon: FluentIcons.shield_checkmark_20_filled,
          titleText: "Filters",
          sliverBody: const _StudyControlsTab(),
        ),
        NavbarItem(
          icon: FluentIcons.weather_sunny_20_regular,
          filledIcon: FluentIcons.weather_sunny_20_filled,
          titleText: "Anki",
          sliverBody: const _MorningAnkiTab(),
        ),
        NavbarItem(
          icon: FluentIcons.checkbox_checked_20_regular,
          filledIcon: FluentIcons.checkbox_checked_20_filled,
          titleText: "To-Do",
          sliverBody: const _DailyTodoTab(),
        ),
      ],
    );
  }
}

// ============================================================================
// TAB 0: POMODORO
// ============================================================================
class _PomodoroTab extends ConsumerWidget {
  const _PomodoroTab();

  String _fmtSec(int sec) {
    final m = (sec ~/ 60).toString().padLeft(2, '0');
    final s = (sec % 60).toString().padLeft(2, '0');
    return '$m:$s';
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final pomo = ref.watch(pomodoroProvider);
    final notifier = ref.read(pomodoroProvider.notifier);
    final isRunning =
        pomo.phase == PomodoroPhase.work || pomo.phase == PomodoroPhase.breakTime;

    return CustomScrollView(
      physics: const BouncingScrollPhysics(),
      slivers: [
        ContentSectionHeader(title: "Pomodoro Timer").sliver,
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 8),
          child: RoundedContainer(
            padding: const EdgeInsets.all(20),
            child: Column(
              children: [
                StyledText(
                  switch (pomo.phase) {
                    PomodoroPhase.idle => "Ready to focus",
                    PomodoroPhase.work =>
                      "Work • Round ${pomo.currentRound}/${pomo.totalRounds}",
                    PomodoroPhase.breakTime =>
                      "Break • Round ${pomo.currentRound}/${pomo.totalRounds}",
                    PomodoroPhase.completed => "All rounds completed!",
                  },
                  fontSize: 16,
                  fontWeight: FontWeight.bold,
                ),
                const SizedBox(height: 12),
                StyledText(
                  isRunning
                      ? _fmtSec(pomo.remainingSeconds)
                      : _fmtSec(pomo.workMinutes * 60),
                  fontSize: 48,
                  fontWeight: FontWeight.bold,
                ),
                const SizedBox(height: 8),
                StyledText(
                  "Work time logged: ${pomo.totalWorkSecondsLogged ~/ 60} min (breaks excluded)",
                  fontSize: 12,
                  isSubtitle: true,
                ),
                const SizedBox(height: 16),
                Wrap(
                  spacing: 12,
                  children: [
                    if (!isRunning)
                      FilledButton.icon(
                        icon: const Icon(FluentIcons.play_20_filled),
                        label: const Text("Start"),
                        onPressed: () async {
                          await notifier.start();
                          // Also start FocusSessionService with the user's configured Focus profile apps
                          // so Pomodoro work phase ACTUALLY blocks distracting apps and break relaxes them!
                          final focusState = ref.read(focusModeProvider);
                          if (focusState.activeSession.value == null) {
                            if (focusState.focusProfile.distractingApps.isNotEmpty) {
                              await ref
                                  .read(focusModeProvider.notifier)
                                  .startNewSession();
                            } else if (context.mounted) {
                              context.showSnackAlert(
                                "Pomodoro started. Add distracting apps in Focus Mode to block them during work rounds.",
                              );
                            }
                          }
                        },
                      ),
                    if (isRunning)
                      OutlinedButton.icon(
                        icon: const Icon(FluentIcons.stop_20_filled),
                        label: const Text("Stop"),
                        onPressed: () async {
                          if (!_canRelaxUnderInvincibleMode(context, ref)) {
                            return;
                          }
                          await notifier.stop();
                          final active =
                              ref.read(focusModeProvider).activeSession.value;
                          if (active != null) {
                            await ref
                                .read(focusModeProvider.notifier)
                                .giveUpOrFinishFocusSession(
                                  isTheSessionSuccessful: false,
                                  isFiniteSession: active.durationSecs > 0,
                                );
                          }
                        },
                      ),
                  ],
                ),
              ],
            ),
          ),
        ).sliver,
        ContentSectionHeader(title: "Configuration").sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Work duration",
          subtitleText: "${pomo.workMinutes} minutes",
          trailing: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              IconButton(
                icon: const Icon(FluentIcons.subtract_20_regular),
                onPressed: isRunning || pomo.workMinutes <= 5
                    ? null
                    : () => notifier.configure(
                          workMinutes: pomo.workMinutes - 5,
                        ),
              ),
              IconButton(
                icon: const Icon(FluentIcons.add_20_regular),
                onPressed: isRunning || pomo.workMinutes >= 120
                    ? null
                    : () => notifier.configure(
                          workMinutes: pomo.workMinutes + 5,
                        ),
              ),
            ],
          ),
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Break duration",
          subtitleText: "${pomo.breakMinutes} minutes (relaxes session rules only)",
          trailing: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              IconButton(
                icon: const Icon(FluentIcons.subtract_20_regular),
                onPressed: isRunning || pomo.breakMinutes <= 1
                    ? null
                    : () => notifier.configure(
                          breakMinutes: pomo.breakMinutes - 1,
                        ),
              ),
              IconButton(
                icon: const Icon(FluentIcons.add_20_regular),
                onPressed: isRunning || pomo.breakMinutes >= 30
                    ? null
                    : () => notifier.configure(
                          breakMinutes: pomo.breakMinutes + 1,
                        ),
              ),
            ],
          ),
        ).sliver,
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: "Rounds",
          subtitleText: "${pomo.totalRounds} rounds",
          trailing: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              IconButton(
                icon: const Icon(FluentIcons.subtract_20_regular),
                onPressed: isRunning || pomo.totalRounds <= 1
                    ? null
                    : () => notifier.configure(
                          totalRounds: pomo.totalRounds - 1,
                        ),
              ),
              IconButton(
                icon: const Icon(FluentIcons.add_20_regular),
                onPressed: isRunning || pomo.totalRounds >= 12
                    ? null
                    : () => notifier.configure(
                          totalRounds: pomo.totalRounds + 1,
                        ),
              ),
            ],
          ),
        ).sliver,
        const SliverTabsBottomPadding(),
      ],
    );
  }
}

// ============================================================================
// TAB 1: OFFLINE LEARNING LOCKOUT + STUDY APP DOCK
// ============================================================================
class _OfflineLearningTab extends ConsumerStatefulWidget {
  const _OfflineLearningTab();

  @override
  ConsumerState<_OfflineLearningTab> createState() =>
      _OfflineLearningTabState();
}

class _OfflineLearningTabState extends ConsumerState<_OfflineLearningTab> {
  int _durationMins = 45;
  bool _isActive = false;
  int _remainingSec = 0;
  List<String> _allowlist = [];
  bool _hasLoadedInitialAllowlist = false;
  Timer? _timer;

  @override
  void initState() {
    super.initState();
    _refresh();
    _timer = Timer.periodic(const Duration(seconds: 2), (_) => _refresh());
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  Future<void> _refresh() async {
    final status = await MethodChannelService.instance.getOfflineLearningStatus();
    if (!mounted) return;
    final active = status['isActive'] as bool? ?? false;
    final nativeAllowlist =
        (status['allowlist'] as List?)?.cast<String>() ?? [];
    setState(() {
      _isActive = active;
      _remainingSec = (status['remainingSeconds'] as num?)?.toInt() ?? 0;
      // Only overwrite user's allowlist checkboxes on initial load or while locked
      if (!_hasLoadedInitialAllowlist || active) {
        _allowlist = nativeAllowlist;
        _hasLoadedInitialAllowlist = true;
      }
    });
  }

  Future<void> _startLockout() async {
    await MethodChannelService.instance.startOfflineLearningLockout(
      durationMinutes: _durationMins,
      allowlist: _allowlist,
    );
    await _refresh();
  }

  Future<void> _emergencyRelease() async {
    if (!_canRelaxUnderInvincibleMode(context, ref)) return;
    final ok = await showConfirmationDialog(
      context: context,
      icon: FluentIcons.warning_20_filled,
      heroTag: 'offline_emergency_release',
      title: "Emergency Release",
      info:
          "Are you sure you want to end Offline Learning lockout early? This will restore normal app access.",
      positiveLabel: "Release Lockout",
    );
    if (!ok) return;
    final released =
        await MethodChannelService.instance.stopOfflineLearningLockout();
    if (!released && mounted) {
      context.showSnackAlert(context.locale.invincible_mode_snack_alert);
      return;
    }
    await _refresh();
  }

  @override
  Widget build(BuildContext context) {
    final appsAsync = ref.watch(appsInfoProvider);
    final appsMap = appsAsync.value ?? {};

    return CustomScrollView(
      physics: const BouncingScrollPhysics(),
      slivers: [
        ContentSectionHeader(title: "Offline Learning Lockout").sliver,
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 8),
          child: RoundedContainer(
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                StyledText(
                  _isActive
                      ? "Lockout Active • ${(_remainingSec ~/ 60)}m ${(_remainingSec % 60)}s left"
                      : "Timed lockout with an allowlisted study-app dock",
                  fontSize: 15,
                  fontWeight: FontWeight.bold,
                ),
                const SizedBox(height: 12),
                if (!_isActive) ...[
                  Row(
                    mainAxisAlignment: MainAxisAlignment.spaceBetween,
                    children: [
                      StyledText("Duration: $_durationMins min", fontSize: 14),
                      Row(
                        children: [
                          IconButton(
                            icon: const Icon(FluentIcons.subtract_20_regular),
                            onPressed: _durationMins <= 10
                                ? null
                                : () => setState(() => _durationMins -= 10),
                          ),
                          IconButton(
                            icon: const Icon(FluentIcons.add_20_regular),
                            onPressed: _durationMins >= 240
                                ? null
                                : () => setState(() => _durationMins += 10),
                          ),
                        ],
                      ),
                    ],
                  ),
                  FilledButton.icon(
                    icon: const Icon(FluentIcons.lock_closed_20_filled),
                    label: const Text("Start Offline Lockout"),
                    onPressed: _startLockout,
                  ),
                ] else ...[
                  OutlinedButton.icon(
                    icon: const Icon(FluentIcons.warning_20_regular),
                    label: const Text("Emergency Release"),
                    onPressed: _emergencyRelease,
                  ),
                ],
              ],
            ),
          ),
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Auto Do Not Disturb (Block Notifications)",
          subtitleText:
              "Automatically turns DND ON during Offline Learning and restores it on exit.",
          switchValue: ref.watch(
            studyConfigProvider.select((v) => v.offlineLearningAutoDnd),
          ),
          onPressed: () {
            final cfg = ref.read(studyConfigProvider);
            if (cfg.offlineLearningAutoDnd &&
                _isActive &&
                !_canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            ref.read(studyConfigProvider.notifier).update(
                  cfg.copyWith(
                    offlineLearningAutoDnd: !cfg.offlineLearningAutoDnd,
                  ),
                );
          },
        ).sliver,
        ContentSectionHeader(title: "Study-App Dock (Allowlist)").sliver,
        if (_allowlist.isNotEmpty)
          SliverList(
            delegate: SliverChildBuilderDelegate(
              (context, i) {
                final pkg = _allowlist[i];
                final name = appsMap[pkg]?.name ?? pkg;
                return DefaultListTile(
                  position: ItemPosition.mid,
                  titleText: name,
                  subtitleText: pkg,
                  trailing: IconButton(
                    icon: const Icon(FluentIcons.open_20_regular),
                    onPressed: () =>
                        MethodChannelService.instance.openAppWithPackage(pkg),
                  ),
                  onPressed: () =>
                      MethodChannelService.instance.openAppWithPackage(pkg),
                );
              },
              childCount: _allowlist.length,
            ),
          ),
        if (!_isActive)
          SliverList(
            delegate: SliverChildBuilderDelegate(
              (context, i) {
                final entry = appsMap.entries.elementAt(i);
                final pkg = entry.key;
                final selected = _allowlist.contains(pkg);
                return DefaultListTile(
                  position: ItemPosition.mid,
                  titleText: entry.value.name,
                  subtitleText: pkg,
                  switchValue: selected,
                  onPressed: () {
                    setState(() {
                      if (selected) {
                        _allowlist = _allowlist.where((p) => p != pkg).toList();
                      } else {
                        _allowlist = [..._allowlist, pkg];
                      }
                    });
                  },
                );
              },
              childCount: appsMap.length,
            ),
          ),
        const SliverTabsBottomPadding(),
      ],
    );
  }
}

// ============================================================================
// TAB 2: YOUTUBE STUDY, CHROME ALLOWLIST, IG DIRECT-ONLY, CHAT WINDOWS
// ============================================================================
class _StudyControlsTab extends ConsumerStatefulWidget {
  const _StudyControlsTab();

  @override
  ConsumerState<_StudyControlsTab> createState() => _StudyControlsTabState();
}

class _StudyControlsTabState extends ConsumerState<_StudyControlsTab> {
  final _ytController = TextEditingController();
  final _chromeController = TextEditingController();
  Map<String, String> _variantStatuses = {};

  @override
  void initState() {
    super.initState();
    _loadVariantStatuses();
  }

  Future<void> _loadVariantStatuses() async {
    final map = await MethodChannelService.instance.getStudyVariantStatuses();
    if (!mounted) return;
    setState(() => _variantStatuses = map);
  }

  @override
  void dispose() {
    _ytController.dispose();
    _chromeController.dispose();
    super.dispose();
  }

  Future<void> _pickTime(int currentTod, ValueChanged<int> onPicked) async {
    final picked = await showTimePicker(
      context: context,
      initialTime: TimeOfDay(hour: currentTod ~/ 60, minute: currentTod % 60),
    );
    if (picked != null) {
      onPicked(picked.hour * 60 + picked.minute);
    }
  }

  String _fmtTod(int tod) {
    final h = (tod ~/ 60).toString().padLeft(2, '0');
    final m = (tod % 60).toString().padLeft(2, '0');
    return '$h:$m';
  }

  @override
  Widget build(BuildContext context) {
    final cfg = ref.watch(studyConfigProvider);
    final notifier = ref.read(studyConfigProvider.notifier);
    final appsMap = ref.watch(appsInfoProvider).value ?? {};
    final sortedApps = appsMap.entries.toList()
      ..sort((a, b) => a.value.name.compareTo(b.value.name));

    return CustomScrollView(
      physics: const BouncingScrollPhysics(),
      slivers: [
        // --- YouTube Study Mode ---
        ContentSectionHeader(title: "YouTube Study Mode").sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Enable YouTube Study Mode",
          subtitleText:
              "Allow only approved channel IDs (UC...) or @handles. Shorts blocking remains independent.",
          switchValue: cfg.youtubeStudyEnabled,
          onPressed: () {
            if (cfg.youtubeStudyEnabled &&
                !_canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(
              cfg.copyWith(youtubeStudyEnabled: !cfg.youtubeStudyEnabled),
            );
          },
        ).sliver,
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 6),
          child: Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _ytController,
                  decoration: const InputDecoration(
                    hintText: "@handle or UC... channel ID",
                    border: OutlineInputBorder(),
                    isDense: true,
                  ),
                ),
              ),
              const SizedBox(width: 8),
              FilledButton(
                onPressed: () {
                  // Adding to the allowlist widens access (relaxing rule)
                  if (cfg.youtubeStudyEnabled &&
                      !_canRelaxUnderInvincibleMode(context, ref)) {
                    return;
                  }
                  final raw = _ytController.text.trim();
                  if (raw.isEmpty) return;
                  if (raw.startsWith('UC') && raw.length >= 20) {
                    notifier.update(cfg.copyWith(
                      allowedYoutubeChannelIds: [
                        ...cfg.allowedYoutubeChannelIds,
                        raw,
                      ],
                    ));
                  } else {
                    final h = raw.startsWith('@')
                        ? raw.toLowerCase()
                        : '@${raw.toLowerCase()}';
                    notifier.update(cfg.copyWith(
                      allowedYoutubeHandles: [...cfg.allowedYoutubeHandles, h],
                    ));
                  }
                  _ytController.clear();
                },
                child: const Text("Add"),
              ),
            ],
          ),
        ).sliver,
        if (cfg.allowedYoutubeChannelIds.isNotEmpty ||
            cfg.allowedYoutubeHandles.isNotEmpty)
          Wrap(
            spacing: 8,
            children: [
              ...cfg.allowedYoutubeChannelIds.map(
                (id) => Chip(
                  label: Text(id),
                  onDeleted: () => notifier.update(cfg.copyWith(
                    allowedYoutubeChannelIds: cfg.allowedYoutubeChannelIds
                        .where((e) => e != id)
                        .toList(),
                  )),
                ),
              ),
              ...cfg.allowedYoutubeHandles.map(
                (h) => Chip(
                  label: Text(h),
                  onDeleted: () => notifier.update(cfg.copyWith(
                    allowedYoutubeHandles:
                        cfg.allowedYoutubeHandles.where((e) => e != h).toList(),
                  )),
                ),
              ),
            ],
          ).sliver,

        // --- Chrome Study Allowlist ---
        ContentSectionHeader(title: "Chrome Study Allowlist").sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Enable during Focus work phase",
          subtitleText: "Only configured domains and subdomains are allowed.",
          switchValue: cfg.chromeStudyAllowlistEnabled,
          onPressed: () {
            if (cfg.chromeStudyAllowlistEnabled &&
                !_canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(cfg.copyWith(
              chromeStudyAllowlistEnabled: !cfg.chromeStudyAllowlistEnabled,
            ));
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: "Block incognito / unreadable URLs",
          subtitleText: "Reports and blocks tabs where URL cannot be verified.",
          switchValue: cfg.chromeBlockUnreadableUrl,
          onPressed: () {
            if (cfg.chromeBlockUnreadableUrl &&
                !_canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(cfg.copyWith(
              chromeBlockUnreadableUrl: !cfg.chromeBlockUnreadableUrl,
            ));
          },
        ).sliver,
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 6),
          child: Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _chromeController,
                  decoration: const InputDecoration(
                    hintText: "e.g. wikipedia.org",
                    border: OutlineInputBorder(),
                    isDense: true,
                  ),
                ),
              ),
              const SizedBox(width: 8),
              FilledButton(
                onPressed: () {
                  if (cfg.chromeStudyAllowlistEnabled &&
                      !_canRelaxUnderInvincibleMode(context, ref)) {
                    return;
                  }
                  final raw = _chromeController.text.trim().toLowerCase();
                  if (raw.isEmpty) return;
                  notifier.update(cfg.copyWith(
                    chromeAllowedSites: [...cfg.chromeAllowedSites, raw],
                  ));
                  _chromeController.clear();
                },
                child: const Text("Add"),
              ),
            ],
          ),
        ).sliver,
        if (cfg.chromeAllowedSites.isNotEmpty)
          Wrap(
            spacing: 8,
            children: cfg.chromeAllowedSites
                .map(
                  (site) => Chip(
                    label: Text(site),
                    onDeleted: () => notifier.update(cfg.copyWith(
                      chromeAllowedSites: cfg.chromeAllowedSites
                          .where((e) => e != site)
                          .toList(),
                    )),
                  ),
                )
                .toList(),
          ).sliver,

        // --- Instagram Direct-only ---
        ContentSectionHeader(title: "Instagram Direct-Only").sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Direct-only mode (Official Instagram)",
          subtitleText:
              "Keeps inbox & threads open while restricting feed, Stories, Reels, and Explore.",
          switchValue: cfg.instagramDirectOnlyEnabled,
          onPressed: () {
            if (cfg.instagramDirectOnlyEnabled &&
                !_canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(cfg.copyWith(
              instagramDirectOnlyEnabled: !cfg.instagramDirectOnlyEnabled,
            ));
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: "Include com.instagram.basel",
          subtitleText:
              "Status: ${_variantStatuses['com.instagram.basel'] ?? 'not_checked_yet'} — Note: com.instagram.basel is Instagram Edits, not main Instagram.",
          switchValue:
              cfg.instagramDirectPackages.contains('com.instagram.basel'),
          onPressed: () {
            final pkgs = [...cfg.instagramDirectPackages];
            if (pkgs.contains('com.instagram.basel')) {
              if (!_canRelaxUnderInvincibleMode(context, ref)) return;
              pkgs.remove('com.instagram.basel');
            } else {
              pkgs.add('com.instagram.basel');
            }
            notifier.update(cfg.copyWith(instagramDirectPackages: pkgs));
          },
        ).sliver,

        // --- Scheduled Chat Windows ---
        ContentSectionHeader(title: "Scheduled Chat Windows").sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Enable shared chat window",
          subtitleText:
              "Separate control from Instagram Direct-only. Blocks selected chat apps outside window.",
          switchValue: cfg.scheduledChatEnabled,
          onPressed: () {
            if (cfg.scheduledChatEnabled &&
                !_canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(cfg.copyWith(
              scheduledChatEnabled: !cfg.scheduledChatEnabled,
            ));
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Window start",
          trailing: StyledText(_fmtTod(cfg.chatWindowStartTod), fontSize: 14),
          onPressed: () {
            if (cfg.scheduledChatEnabled &&
                !_canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            _pickTime(
              cfg.chatWindowStartTod,
              (tod) => notifier.update(cfg.copyWith(chatWindowStartTod: tod)),
            );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: "Window end",
          trailing: StyledText(_fmtTod(cfg.chatWindowEndTod), fontSize: 14),
          onPressed: () {
            if (cfg.scheduledChatEnabled &&
                !_canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            _pickTime(
              cfg.chatWindowEndTod,
              (tod) => notifier.update(cfg.copyWith(chatWindowEndTod: tod)),
            );
          },
        ).sliver,

        // --- Hourly Chat / DM Budget (strictly UNDER daily limit) ---
        ContentSectionHeader(title: "Hourly DM / Chat Limit").sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Limit chat/DM apps per hour",
          subtitleText:
              "Allows up to ${cfg.hourlyChatLimitMins} min/hour, strictly capped by each app's daily limit.",
          switchValue: cfg.hourlyChatLimitEnabled,
          onPressed: () {
            if (cfg.hourlyChatLimitEnabled &&
                !_canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(cfg.copyWith(
              hourlyChatLimitEnabled: !cfg.hourlyChatLimitEnabled,
            ));
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: "Minutes allowed per hour",
          subtitleText: "${cfg.hourlyChatLimitMins} min/hour",
          trailing: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              IconButton(
                icon: const Icon(FluentIcons.subtract_20_regular),
                onPressed: cfg.hourlyChatLimitMins <= 1
                    ? null
                    : () => notifier.update(cfg.copyWith(
                          hourlyChatLimitMins: cfg.hourlyChatLimitMins - 1,
                        )),
              ),
              IconButton(
                icon: const Icon(FluentIcons.add_20_regular),
                onPressed: cfg.hourlyChatLimitMins >= 60
                    ? null
                    : () {
                        if (cfg.hourlyChatLimitEnabled &&
                            !_canRelaxUnderInvincibleMode(context, ref)) {
                          return;
                        }
                        notifier.update(cfg.copyWith(
                          hourlyChatLimitMins: cfg.hourlyChatLimitMins + 1,
                        ));
                      },
              ),
            ],
          ),
        ).sliver,
        ContentSectionHeader(
          title: "Chat / DM Apps (${cfg.chatApps.length} selected)",
        ).sliver,
        if (sortedApps.isEmpty)
          const Padding(
            padding: EdgeInsets.all(12),
            child: StyledText(
              "No installed apps loaded yet.",
              fontSize: 13,
              isSubtitle: true,
            ),
          ).sliver
        else
          SliverList(
            delegate: SliverChildBuilderDelegate(
              (context, i) {
                final entry = sortedApps[i];
                final pkg = entry.key;
                final selected = cfg.chatApps.contains(pkg);
                return DefaultListTile(
                  position: ItemPosition.mid,
                  titleText: entry.value.name,
                  subtitleText: pkg,
                  switchValue: selected,
                  onPressed: () {
                    final next = [...cfg.chatApps];
                    if (selected) {
                      if ((cfg.scheduledChatEnabled ||
                              cfg.hourlyChatLimitEnabled) &&
                          !_canRelaxUnderInvincibleMode(context, ref)) {
                        return;
                      }
                      next.remove(pkg);
                    } else {
                      next.add(pkg);
                    }
                    notifier.update(cfg.copyWith(chatApps: next));
                  },
                );
              },
              childCount: sortedApps.length,
            ),
          ),
        const SliverTabsBottomPadding(),
      ],
    );
  }
}

// ============================================================================
// TAB 3: MORNING PLANNER & MANDATORY ANKI DECK LOCK
// ============================================================================
class _MorningAnkiTab extends ConsumerStatefulWidget {
  const _MorningAnkiTab();

  @override
  ConsumerState<_MorningAnkiTab> createState() => _MorningAnkiTabState();
}

class _MorningAnkiTabState extends ConsumerState<_MorningAnkiTab> {
  bool _isInstalled = false;
  bool _hasPermission = false;
  bool _isLocked = false;
  int _dueCount = -1;
  String? _error;
  List<Map<String, dynamic>> _decks = [];

  @override
  void initState() {
    super.initState();
    _checkAnki();
  }

  Future<void> _checkAnki() async {
    final status = await MethodChannelService.instance.getAnkiStatus();
    final locked = await MethodChannelService.instance.isMorningAnkiLockActive();
    final cfg = ref.read(studyConfigProvider);
    int due = -1;
    if ((status['isInstalled'] as bool? ?? false) &&
        (status['hasPermission'] as bool? ?? false) &&
        (cfg.morningAnkiDeckId > 0 || cfg.morningAnkiDeckName.isNotEmpty)) {
      due = await MethodChannelService.instance.getAnkiDueCount(
        deckId: cfg.morningAnkiDeckId,
        deckName: cfg.morningAnkiDeckName,
      );
    }
    if (!mounted) return;
    setState(() {
      _isInstalled = status['isInstalled'] as bool? ?? false;
      _hasPermission = status['hasPermission'] as bool? ?? false;
      _decks = ((status['decks'] as List?) ?? [])
          .map((e) => Map<String, dynamic>.from(e as Map))
          .toList();
      _error = status['error'] as String?;
      _isLocked = locked;
      _dueCount = due;
    });
  }

  @override
  Widget build(BuildContext context) {
    final cfg = ref.watch(studyConfigProvider);
    final notifier = ref.read(studyConfigProvider.notifier);

    return CustomScrollView(
      physics: const BouncingScrollPhysics(),
      slivers: [
        ContentSectionHeader(title: "Morning Planner & Anki Lock").sliver,
        if (_isLocked)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 6),
            child: RoundedContainer(
              padding: const EdgeInsets.all(16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  const StyledText(
                    "Device Locked — Complete Your Anki Deck",
                    fontSize: 15,
                    fontWeight: FontWeight.bold,
                  ),
                  const SizedBox(height: 6),
                  StyledText(
                    _dueCount > 0
                        ? "$_dueCount due cards remaining in ${cfg.morningAnkiDeckName.isEmpty ? 'selected deck' : cfg.morningAnkiDeckName}."
                        : "Finish all due cards in AnkiDroid, then tap Verify Completion.",
                    fontSize: 13,
                    isSubtitle: true,
                  ),
                  const SizedBox(height: 12),
                  Row(
                    children: [
                      Expanded(
                        child: FilledButton(
                          onPressed: () => MethodChannelService.instance
                              .openAnkiDeck(cfg.morningAnkiDeckId),
                          child: const Text("Open AnkiDroid"),
                        ),
                      ),
                      const SizedBox(width: 8),
                      OutlinedButton(
                        onPressed: _checkAnki,
                        child: const Text("Verify"),
                      ),
                    ],
                  ),
                  const SizedBox(height: 8),
                  OutlinedButton.icon(
                    icon: const Icon(FluentIcons.lock_open_20_regular),
                    label: const Text("Turn Off Anki Gate"),
                    onPressed: () async {
                      if (!_canRelaxUnderInvincibleMode(context, ref)) return;
                      final ok = await MethodChannelService.instance
                          .setMorningAnkiLockActive(false);
                      if (!ok && context.mounted) {
                        context.showSnackAlert(
                          context.locale.invincible_mode_snack_alert,
                        );
                        return;
                      }
                      await notifier.update(
                        cfg.copyWith(morningAnkiMandatory: false),
                      );
                      await _checkAnki();
                    },
                  ),
                ],
              ),
            ),
          ).sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Enable Morning Planner prompt",
          subtitleText:
              "Opt-in daily schedule (${(cfg.morningPlannerTod ~/ 60).toString().padLeft(2, '0')}:${(cfg.morningPlannerTod % 60).toString().padLeft(2, '0')}) — tap to change time",
          switchValue: cfg.morningPlannerEnabled,
          onPressed: () async {
            if (cfg.morningPlannerEnabled &&
                !_canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(cfg.copyWith(
              morningPlannerEnabled: !cfg.morningPlannerEnabled,
            ));
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Morning Planner time",
          trailing: StyledText(
            "${(cfg.morningPlannerTod ~/ 60).toString().padLeft(2, '0')}:${(cfg.morningPlannerTod % 60).toString().padLeft(2, '0')}",
            fontSize: 14,
          ),
          onPressed: () async {
            final picked = await showTimePicker(
              context: context,
              initialTime: TimeOfDay(
                hour: cfg.morningPlannerTod ~/ 60,
                minute: cfg.morningPlannerTod % 60,
              ),
            );
            if (picked != null) {
              notifier.update(cfg.copyWith(
                morningPlannerTod: picked.hour * 60 + picked.minute,
              ));
            }
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: "Mandatory Anki Gate",
          subtitleText:
              "When ON, blocks non-allowlisted apps until the selected Anki deck has 0 due cards. Turn OFF anytime outside Invincible Mode.",
          switchValue: cfg.morningAnkiMandatory,
          onPressed: () async {
            if (cfg.morningAnkiMandatory) {
              if (!_canRelaxUnderInvincibleMode(context, ref)) return;
              final unlocked = await MethodChannelService.instance
                  .setMorningAnkiLockActive(false);
              if (!unlocked && context.mounted) {
                context.showSnackAlert(
                  context.locale.invincible_mode_snack_alert,
                );
                return;
              }
            }
            await notifier.update(cfg.copyWith(
              morningAnkiMandatory: !cfg.morningAnkiMandatory,
            ));
            await _checkAnki();
          },
        ).sliver,
        ContentSectionHeader(title: "AnkiDroid Integration Status").sliver,
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 6),
          child: RoundedContainer(
            padding: const EdgeInsets.all(14),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                StyledText(
                  _isInstalled && _hasPermission
                      ? "Connected to AnkiDroid (${_decks.length} decks)"
                      : (_error ?? "AnkiDroid unavailable"),
                  fontSize: 14,
                  fontWeight: FontWeight.bold,
                ),
                const SizedBox(height: 8),
                Wrap(
                  spacing: 8,
                  children: [
                    OutlinedButton.icon(
                      icon: const Icon(FluentIcons.arrow_sync_20_regular),
                      label: const Text("Refresh"),
                      onPressed: _checkAnki,
                    ),
                    if (_isInstalled && !_hasPermission)
                      FilledButton.icon(
                        icon: const Icon(FluentIcons.key_20_regular),
                        label: const Text("Grant Anki Permission"),
                        onPressed: () async {
                          await MethodChannelService.instance
                              .requestAnkiPermission();
                          await Future.delayed(
                            const Duration(milliseconds: 800),
                          );
                          await _checkAnki();
                        },
                      ),
                    if (!_isInstalled || !_hasPermission)
                      TextButton(
                        onPressed: () {
                          context.showSnackAlert(
                            "Install AnkiDroid & grant Mindful database access to enable strict Anki locking.",
                          );
                        },
                        child: const Text("Setup Help / Skip for now"),
                      ),
                    if (!_isLocked &&
                        _isInstalled &&
                        _hasPermission &&
                        (cfg.morningAnkiDeckId > 0 ||
                            cfg.morningAnkiDeckName.isNotEmpty))
                      FilledButton.icon(
                        icon: const Icon(FluentIcons.lock_closed_20_regular),
                        label: const Text("Lock Until Deck Done"),
                        onPressed: () async {
                          if (_dueCount == 0) {
                            context.showSnackAlert(
                              "Selected deck already has 0 due cards today!",
                            );
                            return;
                          }
                          await MethodChannelService.instance
                              .setMorningAnkiLockActive(true);
                          await _checkAnki();
                        },
                      ),
                  ],
                ),
              ],
            ),
          ),
        ).sliver,
        if (_decks.isNotEmpty) ...[
          ContentSectionHeader(title: "Select Required Deck").sliver,
          SliverList(
            delegate: SliverChildBuilderDelegate(
              (context, i) {
                final deck = _decks[i];
                final id = (deck['id'] as num).toInt();
                final name = deck['name'] as String? ?? '';
                final due = (deck['dueCount'] as num?)?.toInt() ?? -1;
                final selected = cfg.morningAnkiDeckId == id;
                return DefaultListTile(
                  position: ItemPosition.mid,
                  titleText: name,
                  subtitleText: due >= 0 ? "$due due cards" : "Due count unavailable",
                  trailing: selected
                      ? const Icon(FluentIcons.checkmark_circle_20_filled)
                      : null,
                  onPressed: () => notifier.update(cfg.copyWith(
                    morningAnkiDeckId: id,
                    morningAnkiDeckName: name,
                  )),
                );
              },
              childCount: _decks.length,
            ),
          ),
        ],
        const SliverTabsBottomPadding(),
      ],
    );
  }
}

// ============================================================================
// TAB 4: DAILY TO-DO (keyboard-safe on phones & tablets, portrait & landscape)
// ============================================================================
class _DailyTodoTab extends ConsumerStatefulWidget {
  const _DailyTodoTab();

  @override
  ConsumerState<_DailyTodoTab> createState() => _DailyTodoTabState();
}

class _DailyTodoTabState extends ConsumerState<_DailyTodoTab> {
  final _taskController = TextEditingController();

  @override
  void dispose() {
    _taskController.dispose();
    super.dispose();
  }

  void _addTask() {
    final text = _taskController.text.trim();
    if (text.isEmpty) return;
    ref.read(dailyTodosProvider.notifier).addTask(text);
    _taskController.clear();
  }

  @override
  Widget build(BuildContext context) {
    final todos = ref.watch(dailyTodosProvider);
    final notifier = ref.read(dailyTodosProvider.notifier);
    final bottomInset = MediaQuery.of(context).viewInsets.bottom;

    return CustomScrollView(
      physics: const BouncingScrollPhysics(),
      slivers: [
        ContentSectionHeader(title: "Daily To-Do").sliver,
        // Pinned input + Add button always visible above the keyboard
        SliverPadding(
          padding: EdgeInsets.only(bottom: 8 + (bottomInset > 0 ? 8 : 0)),
          sliver: SliverToBoxAdapter(
            child: Row(
              children: [
                Expanded(
                  child: TextField(
                    controller: _taskController,
                    textInputAction: TextInputAction.done,
                    onSubmitted: (_) => _addTask(),
                    decoration: const InputDecoration(
                      hintText: "Add a study task...",
                      border: OutlineInputBorder(),
                      isDense: true,
                    ),
                  ),
                ),
                const SizedBox(width: 8),
                FilledButton.icon(
                  icon: const Icon(FluentIcons.add_20_filled),
                  label: const Text("Add"),
                  onPressed: _addTask,
                ),
              ],
            ),
          ),
        ),
        if (todos.isEmpty)
          const Padding(
            padding: EdgeInsets.all(24),
            child: Center(
              child: StyledText(
                "No tasks yet. Add your first focus task above!",
                fontSize: 14,
                isSubtitle: true,
              ),
            ),
          ).sliver
        else
          SliverList(
            delegate: SliverChildBuilderDelegate(
              (context, i) {
                final task = todos[i];
                return DefaultListTile(
                  position: ItemPosition.mid,
                  leading: Checkbox(
                    value: task.isDone,
                    onChanged: (_) => notifier.toggleTask(task.id),
                  ),
                  titleText: task.title,
                  subtitleText: task.isDone ? "Completed" : "Tap play to start focus",
                  trailing: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      IconButton(
                        tooltip: "Start Focus",
                        icon: const Icon(FluentIcons.play_20_regular),
                        onPressed: () async {
                          await ref.read(pomodoroProvider.notifier).start();
                          final focusState = ref.read(focusModeProvider);
                          if (focusState.activeSession.value == null &&
                              focusState.focusProfile.distractingApps.isNotEmpty) {
                            await ref
                                .read(focusModeProvider.notifier)
                                .startNewSession();
                          }
                          if (!context.mounted) return;
                          final controller = TabControllerProvider.maybeOf(context);
                          if (controller != null) {
                            controller.animateToTab(0);
                          } else {
                            Navigator.of(context).pushReplacementNamed(
                              AppRoutes.studyPath,
                              arguments: {"tab": 0},
                            );
                          }
                        },
                      ),
                      IconButton(
                        tooltip: "Delete",
                        icon: const Icon(FluentIcons.delete_20_regular),
                        onPressed: () => notifier.deleteTask(task.id),
                      ),
                    ],
                  ),
                );
              },
              childCount: todos.length,
            ),
          ),
        SliverPadding(padding: EdgeInsets.only(bottom: bottomInset + 24)),
      ],
    );
  }
}
