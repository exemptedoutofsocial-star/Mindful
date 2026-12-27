import 'dart:async';

import 'package:fluentui_system_icons/fluentui_system_icons.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/config/app_constants.dart';
import 'package:mindful/config/navigation/app_routes.dart';
import 'package:mindful/core/enums/item_position.dart';
import 'package:mindful/core/extensions/ext_build_context.dart';
import 'package:mindful/core/extensions/ext_widget.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/models/app_info.dart';
import 'package:mindful/models/study_models.dart';
import 'package:mindful/providers/apps/apps_info_provider.dart';
import 'package:mindful/providers/focus/focus_mode_provider.dart';
import 'package:mindful/providers/study/study_providers.dart';
import 'package:mindful/providers/system/parental_controls_provider.dart';
import 'package:mindful/ui/common/application_icon.dart';
import 'package:mindful/ui/common/content_section_header.dart';
import 'package:mindful/ui/common/default_list_tile.dart';
import 'package:mindful/ui/common/rounded_container.dart';
import 'package:mindful/ui/common/scaffold_shell.dart';
import 'package:mindful/ui/common/sliver_tabs_bottom_padding.dart';
import 'package:mindful/ui/common/styled_text.dart';
import 'package:mindful/ui/controllers/tab_controller_provider.dart';
import 'package:mindful/ui/dialogs/confirmation_dialog.dart';
import 'package:mindful/ui/screens/focus/focus_mode/focus_distracting_apps_list.dart';
import 'package:mindful/ui/screens/study/study_wellness_widgets.dart';

/// Returns `true` for raw package-like strings such as `com.foo.bar` so they
/// are never shown as app display names.
bool _isRawPackageLabel(String label) {
  final trimmed = label.trim();
  if (trimmed.isEmpty) return true;
  if (trimmed.startsWith('com.') || trimmed.contains('.com.')) return true;
  return RegExp(r'^[a-zA-Z0-9_]+(\.[a-zA-Z0-9_]+){2,}$').hasMatch(trimmed);
}

bool _isDisplayableStudyApp(AppInfo app) =>
    app.packageName != AppConstants.removedAppPackage &&
    app.packageName != AppConstants.tetheringAppPackage &&
    !_isRawPackageLabel(app.name);

/// Returns `true` if relaxing/disabling a restriction is permitted right now.
/// Under Invincible strict mode, weakening actions are blocked outside the
/// configured Invincible window.
Future<bool> _canRelaxUnderInvincibleMode(BuildContext context, WidgetRef ref) async {
  await ref.read(parentalControlsProvider.notifier).init();
  if (!context.mounted) return false;
  final restricted = await MethodChannelService.instance.isInvincibleModeRestrictingNow();
  if (!context.mounted) return false;
  if (restricted) {
    context.showSnackAlert(context.locale.invincible_mode_snack_alert);
    return false;
  }
  return true;
}

class StudyHubScreen extends ConsumerWidget {
  const StudyHubScreen({
    super.key,
    this.initialTabIndex,
    this.autoFocusAddTodo = false,
    this.suggestedFocusTask,
  });

  final int? initialTabIndex;
  final bool autoFocusAddTodo;
  final String? suggestedFocusTask;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return ScaffoldShell(
      initialTab: (initialTabIndex ?? 0).clamp(0, 4),
      items: [
        NavbarItem(
          icon: FluentIcons.timer_20_regular,
          filledIcon: FluentIcons.timer_20_filled,
          titleText: "Pomodoro",
          sliverBody: _PomodoroTab(suggestedTask: suggestedFocusTask),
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
          icon: FluentIcons.data_pie_24_regular,
          filledIcon: FluentIcons.data_pie_24_filled,
          titleText: "Statistics",
          sliverBody: _DailyTodoTab(autoFocusAdd: autoFocusAddTodo),
        ),
      ],
    );
  }
}

// ============================================================================
// TAB 0: POMODORO
// ============================================================================
class _PomodoroTab extends ConsumerWidget {
  const _PomodoroTab({this.suggestedTask});

  final String? suggestedTask;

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
    final cleanTask = suggestedTask?.trim();

    return CustomScrollView(
      physics: const BouncingScrollPhysics(),
      slivers: [
        ContentSectionHeader(title: "Pomodoro Timer").sliver,
        if (cleanTask != null && cleanTask.isNotEmpty && !isRunning)
          Padding(
            padding: const EdgeInsets.only(bottom: 8),
            child: RoundedContainer(
              color: Theme.of(context).colorScheme.primaryContainer.withAlpha(140),
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
              child: Row(
                children: [
                  const Icon(FluentIcons.checkbox_checked_20_regular, size: 16),
                  const SizedBox(width: 8),
                  Expanded(
                    child: StyledText(
                      "Ready to focus on: $cleanTask",
                      fontSize: 12,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ],
              ),
            ),
          ).sliver,
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 8),
          child: Builder(
            builder: (context) {
              final theme = Theme.of(context);
              final cs = theme.colorScheme;
              final totalPhaseSecs = pomo.phase == PomodoroPhase.breakTime
                  ? pomo.breakMinutes * 60
                  : pomo.workMinutes * 60;
              final ringProgress = isRunning && totalPhaseSecs > 0
                  ? (1.0 - (pomo.remainingSeconds / totalPhaseSecs)).clamp(0.0, 1.0)
                  : pomo.phase == PomodoroPhase.completed
                      ? 1.0
                      : 0.0;
              final accentColor = switch (pomo.phase) {
                PomodoroPhase.breakTime => Colors.teal,
                PomodoroPhase.completed => Colors.green,
                _ => cs.primary,
              };
              final phaseBadge = switch (pomo.phase) {
                PomodoroPhase.idle => "READY TO FOCUS",
                PomodoroPhase.work => "DEEP WORK",
                PomodoroPhase.breakTime => "RECHARGE BREAK",
                PomodoroPhase.completed => "SESSION COMPLETE",
              };

              return Container(
                padding: const EdgeInsets.fromLTRB(20, 20, 20, 18),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(24),
                  gradient: LinearGradient(
                    begin: Alignment.topLeft,
                    end: Alignment.bottomRight,
                    colors: [
                      cs.primaryContainer.withAlpha(
                        theme.brightness == Brightness.dark ? 115 : 170,
                      ),
                      cs.surfaceContainerHigh.withAlpha(220),
                    ],
                  ),
                  border: Border.all(color: accentColor.withAlpha(60)),
                ),
                child: Column(
                  children: [
                    // Phase pill badge
                    Container(
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
                      decoration: BoxDecoration(
                        color: accentColor.withAlpha(32),
                        borderRadius: BorderRadius.circular(20),
                      ),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Icon(
                            pomo.phase == PomodoroPhase.breakTime
                                ? FluentIcons.weather_moon_20_filled
                                : pomo.phase == PomodoroPhase.completed
                                    ? FluentIcons.checkmark_circle_20_filled
                                    : FluentIcons.target_20_filled,
                            size: 14,
                            color: accentColor,
                          ),
                          const SizedBox(width: 5),
                          Text(
                            phaseBadge,
                            style: TextStyle(
                              fontSize: 11,
                              letterSpacing: 0.7,
                              fontWeight: FontWeight.w800,
                              color: accentColor,
                            ),
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(height: 18),
                    // Circular countdown ring
                    SizedBox(
                      width: 176,
                      height: 176,
                      child: Stack(
                        alignment: Alignment.center,
                        children: [
                          SizedBox(
                            width: 176,
                            height: 176,
                            child: CircularProgressIndicator(
                              value: isRunning ? ringProgress : 1.0,
                              strokeWidth: 9,
                              strokeCap: StrokeCap.round,
                              color: isRunning
                                  ? accentColor
                                  : accentColor.withAlpha(90),
                              backgroundColor: cs.surface.withAlpha(110),
                            ),
                          ),
                          Column(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              StyledText(
                                isRunning
                                    ? _fmtSec(pomo.remainingSeconds)
                                    : _fmtSec(pomo.workMinutes * 60),
                                fontSize: 42,
                                fontWeight: FontWeight.w800,
                              ),
                              const SizedBox(height: 2),
                              StyledText(
                                isRunning
                                    ? "Round ${pomo.currentRound} of ${pomo.totalRounds}"
                                    : "${pomo.totalRounds} × ${pomo.workMinutes}m • ${pomo.breakMinutes}m break",
                                fontSize: 11,
                                isSubtitle: true,
                              ),
                            ],
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(height: 14),
                    // Round indicator dots
                    Row(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: List.generate(pomo.totalRounds.clamp(1, 12), (idx) {
                        final roundNum = idx + 1;
                        final done = pomo.phase == PomodoroPhase.completed ||
                            roundNum < pomo.currentRound ||
                            (roundNum == pomo.currentRound &&
                                pomo.phase == PomodoroPhase.breakTime);
                        final active = isRunning &&
                            roundNum == pomo.currentRound &&
                            pomo.phase == PomodoroPhase.work;
                        return Container(
                          width: active ? 20 : 8,
                          height: 8,
                          margin: const EdgeInsets.symmetric(horizontal: 3),
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(8),
                            color: done
                                ? accentColor
                                : active
                                    ? accentColor.withAlpha(170)
                                    : cs.outline.withAlpha(80),
                          ),
                        );
                      }),
                    ),
                    if (!isRunning) ...[
                      const SizedBox(height: 14),
                      Wrap(
                        spacing: 6,
                        runSpacing: 4,
                        alignment: WrapAlignment.center,
                        children: [15, 25, 45, 60].map((mins) {
                          final selected = pomo.workMinutes == mins;
                          return ChoiceChip(
                            visualDensity: VisualDensity.compact,
                            label: Text(
                              "${mins}m",
                              style: const TextStyle(fontSize: 11.5),
                            ),
                            selected: selected,
                            onSelected: (_) => notifier.configure(workMinutes: mins),
                          );
                        }).toList(),
                      ),
                    ],
                    const SizedBox(height: 10),
                    StyledText(
                      "Work time logged: ${pomo.totalWorkSecondsLogged ~/ 60} min (breaks excluded)",
                      fontSize: 11,
                      isSubtitle: true,
                    ),
                    const SizedBox(height: 14),
                    Wrap(
                      spacing: 12,
                      children: [
                        if (!isRunning)
                          FilledButton.icon(
                            style: FilledButton.styleFrom(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 28,
                                vertical: 12,
                              ),
                            ),
                            icon: const Icon(FluentIcons.play_20_filled),
                            label: const Text("Start Focus"),
                            onPressed: () async {
                              final offlineStatus = await MethodChannelService.instance
                                  .getOfflineLearningStatus();
                              if (!context.mounted) return;
                              if (offlineStatus['isActive'] == true) {
                                context.showSnackAlert(
                                  "Offline Learning mode is already active. Release it before starting Pomodoro.",
                                );
                                return;
                              }
                              final focus = ref.read(focusModeProvider.notifier);
                              await focus.ready;
                              if (!context.mounted) return;
                              final focusState = ref.read(focusModeProvider);
                              if (focusState.activeSession.value != null) {
                                context.showSnackAlert("Finish the existing Focus session before starting Pomodoro.");
                                return;
                              }
                              final chosenSubject = await showSubjectPickerSheet(
                                context,
                                ref,
                                modeLabel: 'Pomodoro',
                              );
                              if (chosenSubject == null || !context.mounted) return;
                              if (!await notifier.start(focus: focus) || !context.mounted) return;
                              if (focusState.focusProfile.distractingApps.isEmpty && context.mounted) {
                                context.showSnackAlert(
                                  "Pomodoro started. Select distracting apps below to block them during work rounds.",
                                );
                              }
                            },
                          ),
                        if (isRunning)
                          OutlinedButton.icon(
                            style: OutlinedButton.styleFrom(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 24,
                                vertical: 12,
                              ),
                            ),
                            icon: const Icon(FluentIcons.stop_20_filled),
                            label: const Text("Stop"),
                            onPressed: () async {
                              if (!await _canRelaxUnderInvincibleMode(context, ref) || !context.mounted) {
                                return;
                              }
                              final completedWorkSeconds = pomo
                                  .reconcileAt(DateTime.now().millisecondsSinceEpoch)
                                  .completedCycleWorkSeconds;
                              if (!await notifier.stop() || !context.mounted) {
                                if (context.mounted) {
                                  context.showSnackAlert(context.locale.invincible_mode_snack_alert);
                                }
                                return;
                              }
                              final active =
                                  ref.read(focusModeProvider).activeSession.value;
                              if (active != null && pomo.matchesFocusSession(
                                active.startDateTime.millisecondsSinceEpoch,
                                active.durationSecs,
                              )) {
                                await ref
                                    .read(focusModeProvider.notifier)
                                    .giveUpOrFinishFocusSession(
                                      isTheSessionSuccessful: false,
                                      isFiniteSession: active.durationSecs > 0,
                                      completedWorkSeconds: completedWorkSeconds,
                                    );
                                await ref.read(studyProgressProvider.notifier).load();
                              }
                            },
                          ),
                      ],
                    ),
                  ],
                ),
              );
            },
          ),
        ).sliver,
        const Padding(
          padding: EdgeInsets.only(bottom: 10),
          child: SubjectFocusSummaryCard(compact: true),
        ).sliver,
        const Padding(
          padding: EdgeInsets.only(bottom: 10),
          child: _FixedStudySchedulesCard(),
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
          position: ItemPosition.mid,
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
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Block Home & use Blackout Launcher",
          subtitleText:
              "Redirects Home screen to Mindful's minimal launcher during focus rounds.",
          switchValue: ref.watch(
            studyConfigProvider.select((v) => v.focusBlackoutLauncherEnabled),
          ),
          onPressed: () async {
            final cfg = ref.read(studyConfigProvider);
            if (cfg.focusBlackoutLauncherEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            if (!context.mounted) return;
            await ref.read(studyConfigProvider.notifier).update(
                  cfg.copyWith(
                    focusBlackoutLauncherEnabled:
                        !cfg.focusBlackoutLauncherEnabled,
                  ),
                );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Block notifications & panel (Online Focus)",
          subtitleText:
              "Auto-closes the shade & silences distracting alerts during Online Focus (calls, alarms & Spotify stay allowed).",
          switchValue: ref.watch(
            studyConfigProvider.select((v) => v.blockNotificationShadeInFocus),
          ),
          onPressed: () async {
            final cfg = ref.read(studyConfigProvider);
            if (cfg.blockNotificationShadeInFocus &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            if (!context.mounted) return;
            await ref.read(studyConfigProvider.notifier).update(
                  cfg.copyWith(
                    blockNotificationShadeInFocus:
                        !cfg.blockNotificationShadeInFocus,
                  ),
                );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: "Block notifications & panel (Pomodoro)",
          subtitleText:
              "Auto-closes the shade & silences distracting alerts during Pomodoro work rounds (allowed during breaks).",
          switchValue: ref.watch(
            studyConfigProvider.select((v) => v.blockNotificationShadeInPomodoro),
          ),
          onPressed: () async {
            final cfg = ref.read(studyConfigProvider);
            if (cfg.blockNotificationShadeInPomodoro &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            if (!context.mounted) return;
            await ref.read(studyConfigProvider.notifier).update(
                  cfg.copyWith(
                    blockNotificationShadeInPomodoro:
                        !cfg.blockNotificationShadeInPomodoro,
                  ),
                );
          },
        ).sliver,
        const SliverToBoxAdapter(child: SizedBox(height: 24)),
        const FocusDistractingAppsList(),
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

class _OfflineLearningTabState extends ConsumerState<_OfflineLearningTab>
    with WidgetsBindingObserver {
  int _durationMins = 45;
  bool _isActive = false;
  int _remainingSec = 0;
  List<String> _allowlist = [];
  bool _hasLoadedInitialAllowlist = false;
  Timer? _timer;
  bool? _hasDndAccess;
  bool _isDeviceOwner = false;
  bool _refreshing = false;
  final TextEditingController _searchController = TextEditingController();
  String _searchQuery = '';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refresh();
    _timer = Timer.periodic(const Duration(seconds: 2), (_) => _refresh());
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _timer?.cancel();
    _searchController.dispose();
    super.dispose();
  }

  Future<void> _refresh() async {
    if (_refreshing) return;
    _refreshing = true;
    try {
      final status = await MethodChannelService.instance.getOfflineLearningStatus();
      final hasDnd = await MethodChannelService.instance.getAndAskDndPermission();
      final isOwner = await MethodChannelService.instance.isDeviceOwnerApp();
      if (!mounted) return;
      final active = status['isActive'] as bool? ?? false;
      final nativeAllowlist =
          (status['allowlist'] as List?)?.cast<String>() ?? [];
      final savedCfgAllowlist = ref.read(studyConfigProvider).offlineLearningAllowlist;
      setState(() {
        _hasDndAccess = hasDnd;
        _isDeviceOwner = isOwner;
        _isActive = active;
        _remainingSec = (status['remainingSeconds'] as num?)?.toInt() ?? 0;
        // Prefer the locked snapshot while active; otherwise load saved StudyConfig allowlist.
        if (active) {
          _allowlist = nativeAllowlist.isNotEmpty ? nativeAllowlist : savedCfgAllowlist;
          _hasLoadedInitialAllowlist = true;
        } else if (!_hasLoadedInitialAllowlist) {
          _allowlist = savedCfgAllowlist.isNotEmpty ? savedCfgAllowlist : nativeAllowlist;
          _hasLoadedInitialAllowlist = true;
        }
      });
    } finally {
      _refreshing = false;
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refresh();
  }

  Future<void> _toggleAllowlistApp(String pkg, bool selected) async {
    if (_isActive) return;
    if (!selected && !await _canRelaxUnderInvincibleMode(context, ref)) {
      return;
    }
    if (!mounted || _isActive) return;
    final next = selected
        ? _allowlist.where((p) => p != pkg).toList()
        : [..._allowlist.where((p) => p != pkg), pkg];
    setState(() => _allowlist = next);
    final cfg = ref.read(studyConfigProvider);
    final saved = await ref.read(studyConfigProvider.notifier).update(
          cfg.copyWith(offlineLearningAllowlist: next),
        );
    if (!saved && mounted && identical(_allowlist, next)) {
      setState(() {
        _allowlist = ref.read(studyConfigProvider).offlineLearningAllowlist;
      });
      context.showSnackAlert("The app list could not be changed right now.");
    }
  }

  Future<void> _startLockout() async {
    final focusState = ref.read(focusModeProvider);
    final pomo = ref.read(pomodoroProvider);
    final pomoRunning =
        pomo.phase == PomodoroPhase.work || pomo.phase == PomodoroPhase.breakTime;
    if (focusState.activeSession.value != null || pomoRunning) {
      if (mounted) {
        context.showSnackAlert(
          "Finish your active Focus / Pomodoro session before starting Offline Mode.",
        );
      }
      return;
    }
    final chosenSubject = await showSubjectPickerSheet(
      context,
      ref,
      modeLabel: 'Offline Session',
    );
    if (chosenSubject == null || !mounted) return;
    final cfg = ref.read(studyConfigProvider);
    final saved = await ref.read(studyConfigProvider.notifier).update(
          cfg.copyWith(offlineLearningAllowlist: _allowlist),
        );
    if (!mounted) return;
    if (!saved) {
      context.showSnackAlert("Check your allowed apps before starting.");
      return;
    }
    final res = await MethodChannelService.instance.startOfflineLearningLockout(
      durationMinutes: _durationMins,
      allowlist: _allowlist,
      subject: chosenSubject,
    );
    if (!mounted) return;
    if (res['error'] == 'INVINCIBLE') {
      context.showSnackAlert(context.locale.invincible_mode_snack_alert);
      return;
    }
    if (res['error'] == 'FOCUS_ACTIVE') {
      context.showSnackAlert(
        "Finish your active Focus / Pomodoro session before starting Offline Mode.",
      );
      return;
    }
    await _refresh();
  }

  Future<void> _emergencyRelease() async {
    if (!await _canRelaxUnderInvincibleMode(context, ref) || !mounted) return;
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
    await ref.read(studyProgressProvider.notifier).load();
    await _refresh();
  }

  @override
  Widget build(BuildContext context) {
    final appsAsync = ref.watch(appsInfoProvider);
    final appsMap = appsAsync.value ?? {};
    final blockRecents = ref.watch(
      studyConfigProvider.select((v) => v.offlineBlockRecents),
    );
    final savedCfgAllowlist = ref.watch(
      studyConfigProvider.select((v) => v.offlineLearningAllowlist),
    );
    final activeAllowlist = (!_isActive && !_hasLoadedInitialAllowlist && savedCfgAllowlist.isNotEmpty)
        ? savedCfgAllowlist
        : _allowlist;

    // Filter out raw `.com.` package entries and Mindful dummy entries
    final displayableApps = appsMap.values
        .where(_isDisplayableStudyApp)
        .where((app) =>
            _searchQuery.isEmpty ||
            app.name.toLowerCase().contains(_searchQuery))
        .toList()
      ..sort((a, b) => a.name.toLowerCase().compareTo(b.name.toLowerCase()));

    final enabledApps = activeAllowlist
        .map((pkg) => appsMap[pkg])
        .whereType<AppInfo>()
        .where(_isDisplayableStudyApp)
        .toList()
      ..sort((a, b) => a.name.toLowerCase().compareTo(b.name.toLowerCase()));

    final otherApps = displayableApps
        .where((app) => !activeAllowlist.contains(app.packageName))
        .toList();

    return CustomScrollView(
      physics: const BouncingScrollPhysics(),
      slivers: [
        ContentSectionHeader(title: "Offline Learning Lockout").sliver,
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 8),
          child: Builder(
            builder: (context) {
              final theme = Theme.of(context);
              final cs = theme.colorScheme;
              final accent = _isActive ? Colors.teal : cs.primary;
              return Container(
                padding: const EdgeInsets.all(18),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(24),
                  gradient: LinearGradient(
                    begin: Alignment.topLeft,
                    end: Alignment.bottomRight,
                    colors: [
                      (_isActive ? Colors.teal : cs.primaryContainer).withAlpha(
                        theme.brightness == Brightness.dark ? 95 : 155,
                      ),
                      cs.surfaceContainerHigh.withAlpha(220),
                    ],
                  ),
                  border: Border.all(color: accent.withAlpha(70)),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    Row(
                      children: [
                        Container(
                          width: 48,
                          height: 48,
                          decoration: BoxDecoration(
                            shape: BoxShape.circle,
                            color: accent.withAlpha(36),
                          ),
                          child: Icon(
                            _isActive
                                ? FluentIcons.phone_lock_20_filled
                                : FluentIcons.lock_closed_20_filled,
                            color: accent,
                            size: 24,
                          ),
                        ),
                        const SizedBox(width: 12),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Container(
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 8,
                                  vertical: 2,
                                ),
                                decoration: BoxDecoration(
                                  color: accent.withAlpha(32),
                                  borderRadius: BorderRadius.circular(10),
                                ),
                                child: Text(
                                  _isActive ? "LOCKED IN" : "FOCUS VAULT",
                                  style: TextStyle(
                                    fontSize: 10,
                                    letterSpacing: 0.7,
                                    fontWeight: FontWeight.w800,
                                    color: accent,
                                  ),
                                ),
                              ),
                              const SizedBox(height: 4),
                              StyledText(
                                _isActive
                                    ? "${(_remainingSec ~/ 60)}m ${(_remainingSec % 60).toString().padLeft(2, '0')}s remaining"
                                    : "Blackout launcher + saved study dock",
                                fontSize: 15,
                                fontWeight: FontWeight.bold,
                              ),
                            ],
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 14),
                    if (!_isActive) ...[
                      Wrap(
                        spacing: 6,
                        runSpacing: 4,
                        children: [20, 45, 60, 90, 120].map((mins) {
                          return ChoiceChip(
                            visualDensity: VisualDensity.compact,
                            label: Text(
                              mins >= 60 && mins % 60 == 0
                                  ? "${mins ~/ 60}h"
                                  : "${mins}m",
                              style: const TextStyle(fontSize: 11.5),
                            ),
                            selected: _durationMins == mins,
                            onSelected: (_) => setState(() => _durationMins = mins),
                          );
                        }).toList(),
                      ),
                      const SizedBox(height: 8),
                      Row(
                        mainAxisAlignment: MainAxisAlignment.spaceBetween,
                        children: [
                          StyledText("Duration: $_durationMins min", fontSize: 13.5, fontWeight: FontWeight.w600),
                          Row(
                            children: [
                              IconButton(
                                icon: const Icon(FluentIcons.subtract_20_regular),
                                onPressed: _durationMins <= 10
                                    ? null
                                    : () => setState(() => _durationMins = (_durationMins - 10).clamp(10, 240).toInt()),
                              ),
                              IconButton(
                                icon: const Icon(FluentIcons.add_20_regular),
                                onPressed: _durationMins >= 240
                                    ? null
                                    : () => setState(() => _durationMins = (_durationMins + 10).clamp(10, 240).toInt()),
                              ),
                            ],
                          ),
                        ],
                      ),
                      const SizedBox(height: 6),
                      FilledButton.icon(
                        style: FilledButton.styleFrom(
                          padding: const EdgeInsets.symmetric(vertical: 12),
                        ),
                        icon: const Icon(FluentIcons.lock_closed_20_filled),
                        label: const Text("Start Offline Lockout"),
                        onPressed: _startLockout,
                      ),
                    ] else ...[
                      FilledButton.icon(
                        style: FilledButton.styleFrom(
                          padding: const EdgeInsets.symmetric(vertical: 12),
                        ),
                        icon: const Icon(FluentIcons.phone_lock_20_filled),
                        label: const Text("Open Blackout Launcher"),
                        onPressed: () => MethodChannelService.instance
                            .openBlackoutLauncher(mode: 'offline'),
                      ),
                      const SizedBox(height: 8),
                      if (!_isDeviceOwner)
                        OutlinedButton.icon(
                          icon: const Icon(FluentIcons.pin_20_regular),
                          label: const Text("Pin Screen (Disable Swipe-Up Recents)"),
                          onPressed: () => MethodChannelService.instance
                              .openBlackoutLauncher(mode: 'offline', requestPin: true),
                        ),
                      if (!_isDeviceOwner) const SizedBox(height: 8),
                      OutlinedButton.icon(
                        icon: const Icon(FluentIcons.warning_20_regular),
                        label: const Text("Emergency Release"),
                        onPressed: _emergencyRelease,
                      ),
                    ],
                  ],
                ),
              );
            },
          ),
        ).sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Fullscreen & Block Recents",
          subtitleText: _isDeviceOwner
              ? "Device Owner active: OS-level kiosk lock disables swipe-up recents & Home."
              : "Keeps Blackout Launcher fullscreen and blocks recents via Accessibility (or use Pin Screen for OS lock).",
          switchValue: blockRecents,
          onPressed: () async {
            final cfg = ref.read(studyConfigProvider);
            if (cfg.offlineBlockRecents &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            if (!context.mounted) return;
            await ref.read(studyConfigProvider.notifier).update(
                  cfg.copyWith(offlineBlockRecents: !cfg.offlineBlockRecents),
                );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Freeze bottom taskbar edge in allowed apps",
          subtitleText:
              "Keeps a slim touch-absorbing bar along the bottom edge even inside allowed study apps to reduce taskbar/recents swipes.",
          switchValue: ref.watch(
            studyConfigProvider.select((v) => v.keepBottomBarBlockedInApps),
          ),
          onPressed: () async {
            final cfg = ref.read(studyConfigProvider);
            if (cfg.keepBottomBarBlockedInApps &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            if (!context.mounted) return;
            await ref.read(studyConfigProvider.notifier).update(
                  cfg.copyWith(
                    keepBottomBarBlockedInApps: !cfg.keepBottomBarBlockedInApps,
                  ),
                );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Block power off / restart menu",
          subtitleText:
              "Dismisses the on-screen power menu during active Offline & Focus modes (hardware forced reboot cannot be blocked by Android apps).",
          switchValue: ref.watch(
            studyConfigProvider.select((v) => v.blockPowerMenuDuringFocus),
          ),
          onPressed: () async {
            final cfg = ref.read(studyConfigProvider);
            if (cfg.blockPowerMenuDuringFocus &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            if (!context.mounted) return;
            await ref.read(studyConfigProvider.notifier).update(
                  cfg.copyWith(
                    blockPowerMenuDuringFocus: !cfg.blockPowerMenuDuringFocus,
                  ),
                );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Block notifications & panel (Offline)",
          subtitleText:
              "Auto-closes the shade & silences non-allowlisted alerts during Offline Learning lockouts (calls, alarms & Spotify stay allowed).",
          switchValue: ref.watch(
            studyConfigProvider.select((v) => v.blockNotificationShadeInOffline),
          ),
          onPressed: () async {
            final cfg = ref.read(studyConfigProvider);
            if (cfg.blockNotificationShadeInOffline &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            if (!context.mounted) return;
            await ref.read(studyConfigProvider.notifier).update(
                  cfg.copyWith(
                    blockNotificationShadeInOffline:
                        !cfg.blockNotificationShadeInOffline,
                  ),
                );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: "Auto Do Not Disturb (Block Notifications)",
          subtitleText: _hasDndAccess == true
              ? "Do Not Disturb access granted. Restores only DND activated by Mindful."
              : "Special Do Not Disturb access required. Offline lockout still works without it.",
          switchValue: ref.watch(
            studyConfigProvider.select((v) => v.offlineLearningAutoDnd),
          ),
          onPressed: () async {
            final cfg = ref.read(studyConfigProvider);
            if (cfg.offlineLearningAutoDnd &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            if (!context.mounted) return;
            final enabling = !cfg.offlineLearningAutoDnd;
            if (enabling) {
              final hasDnd = await MethodChannelService.instance
                  .getAndAskDndPermission(askPermissionToo: false);
              if (!hasDnd && context.mounted) {
                context.showSnackAlert(
                  "Grant Do Not Disturb access so Offline Mode can silence notifications automatically.",
                );
                await MethodChannelService.instance
                    .getAndAskDndPermission(askPermissionToo: true);
              }
            }
            if (!mounted) return;
            final latest = ref.read(studyConfigProvider);
            await ref.read(studyConfigProvider.notifier).update(
                  latest.copyWith(offlineLearningAutoDnd: enabling),
                );
            await _refresh();
          },
        ).sliver,
        if (_hasDndAccess == false)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 6),
            child: OutlinedButton(
              onPressed: () async {
                await MethodChannelService.instance
                    .getAndAskDndPermission(askPermissionToo: true);
                await _refresh();
              },
              child: const Text("Grant Do Not Disturb access"),
            ),
          ).sliver,
        ContentSectionHeader(
          title: "Enabled Dock Apps (${enabledApps.length})",
        ).sliver,
        if (enabledApps.isEmpty)
          const Padding(
            padding: EdgeInsets.symmetric(horizontal: 12, vertical: 8),
            child: StyledText(
              "No apps selected yet. Toggle study apps below to save them in your dock.",
              fontSize: 13,
              isSubtitle: true,
            ),
          ).sliver
        else
          SliverList(
            delegate: SliverChildBuilderDelegate(
              (context, i) {
                final app = enabledApps[i];
                final position = enabledApps.length == 1
                    ? ItemPosition.none
                    : i == 0
                        ? ItemPosition.top
                        : i == enabledApps.length - 1
                            ? ItemPosition.bottom
                            : ItemPosition.mid;
                return DefaultListTile(
                  position: position,
                  leading: ApplicationIcon(appInfo: app, size: 18),
                  titleText: app.name,
                  trailing: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      IconButton(
                        tooltip: "Open",
                        icon: const Icon(FluentIcons.open_20_regular),
                        onPressed: () => MethodChannelService.instance
                            .openAppWithPackage(app.packageName),
                      ),
                      if (!_isActive)
                        IconButton(
                          tooltip: "Remove",
                          icon: const Icon(FluentIcons.dismiss_circle_20_regular),
                          onPressed: () =>
                              _toggleAllowlistApp(app.packageName, true),
                        ),
                    ],
                  ),
                  onPressed: () => MethodChannelService.instance
                      .openAppWithPackage(app.packageName),
                );
              },
              childCount: enabledApps.length,
            ),
          ),
        if (!_isActive) ...[
          ContentSectionHeader(title: "Select Apps for Dock").sliver,
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 6),
            child: TextField(
              controller: _searchController,
              onChanged: (v) =>
                  setState(() => _searchQuery = v.trim().toLowerCase()),
              decoration: InputDecoration(
                hintText: "Search apps...",
                prefixIcon: const Icon(FluentIcons.search_20_regular),
                suffixIcon: _searchQuery.isEmpty
                    ? null
                    : IconButton(
                        icon: const Icon(FluentIcons.dismiss_20_regular),
                        onPressed: () {
                          _searchController.clear();
                          setState(() => _searchQuery = '');
                        },
                      ),
                border: const OutlineInputBorder(),
                isDense: true,
              ),
            ),
          ).sliver,
          SliverList(
            delegate: SliverChildBuilderDelegate(
              (context, i) {
                final app = otherApps[i];
                final position = otherApps.length == 1
                    ? ItemPosition.none
                    : i == 0
                        ? ItemPosition.top
                        : i == otherApps.length - 1
                            ? ItemPosition.bottom
                            : ItemPosition.mid;
                return DefaultListTile(
                  position: position,
                  leading: ApplicationIcon(appInfo: app, size: 18),
                  titleText: app.name,
                  switchValue: false,
                  onPressed: () => _toggleAllowlistApp(app.packageName, false),
                );
              },
              childCount: otherApps.length,
            ),
          ),
        ],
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

  // Live YouTube Channel Engine state
  Map<String, dynamic> _ytEngineStatus = {};
  List<YoutubeChannelEntry> _ytSearchResults = [];
  bool _ytSearching = false;
  bool _ytSearchAttempted = false;
  String _ytSearchQuery = '';
  int _ytSearchSeq = 0;
  Timer? _ytSearchDebounce;

  @override
  void initState() {
    super.initState();
    _loadVariantStatuses();
    _loadYoutubeEngineStatus();
  }

  Future<void> _loadVariantStatuses() async {
    final map = await MethodChannelService.instance.getStudyVariantStatuses();
    if (!mounted) return;
    setState(() => _variantStatuses = map);
  }

  Future<void> _loadYoutubeEngineStatus() async {
    final status = await MethodChannelService.instance.getYoutubeEngineStatus();
    if (!mounted) return;
    setState(() => _ytEngineStatus = status);
  }

  @override
  void dispose() {
    _ytSearchDebounce?.cancel();
    _ytController.dispose();
    _chromeController.dispose();
    super.dispose();
  }

  void _onYoutubeQueryChanged(String value) {
    _ytSearchDebounce?.cancel();
    final trimmed = value.trim();
    if (trimmed.length < 2) {
      setState(() {
        _ytSearchQuery = trimmed;
        _ytSearchResults = [];
        _ytSearching = false;
        _ytSearchAttempted = false;
      });
      return;
    }
    setState(() => _ytSearchQuery = trimmed);
    _ytSearchDebounce = Timer(
      const Duration(milliseconds: 450),
      () => _runYoutubeSearch(trimmed),
    );
  }

  Future<void> _runYoutubeSearch(String rawQuery) async {
    final query = rawQuery.trim();
    if (query.length < 2) return;
    final seq = ++_ytSearchSeq;
    setState(() {
      _ytSearching = true;
      _ytSearchAttempted = true;
      _ytSearchQuery = query;
    });
    final raw = await MethodChannelService.instance.searchYoutubeChannels(query);
    if (!mounted || seq != _ytSearchSeq) return;
    final mode = ref.read(studyConfigProvider).youtubeFilterMode;
    final listType =
        mode == StudyConfig.youtubeModeBlocklist ? 'block' : 'allow';
    final parsed = raw
        .map((m) => YoutubeChannelEntry.fromJson({...m, 'listType': listType}))
        .where((e) => e.displayTitle.isNotEmpty)
        .toList();
    setState(() {
      _ytSearchResults = parsed;
      _ytSearching = false;
    });
  }

  bool _isEntryInList(StudyConfig cfg, YoutubeChannelEntry entry, String listType) {
    final ids = listType == 'block'
        ? cfg.blockedYoutubeChannelIds
        : cfg.allowedYoutubeChannelIds;
    final handles = listType == 'block'
        ? cfg.blockedYoutubeHandles
        : cfg.allowedYoutubeHandles;
    final names = listType == 'block'
        ? cfg.blockedYoutubeChannelNames
        : cfg.allowedYoutubeChannelNames;
    if (entry.channelId.isNotEmpty && ids.contains(entry.channelId)) return true;
    final normHandle = entry.handle.toLowerCase();
    if (normHandle.isNotEmpty && handles.contains(normHandle)) return true;
    final normName = entry.name.toLowerCase().replaceAll(RegExp(r'\s+'), ' ').trim();
    if (normName.isNotEmpty && names.contains(normName)) return true;
    return false;
  }

  Future<void> _addYoutubeEntry(
    YoutubeChannelEntry entry, {
    required String listType,
  }) async {
    final isBlock = listType == 'block';
    final cfg = ref.read(studyConfigProvider);
    // In Allowlist mode, adding widens access (relaxing rule -> check Invincible Mode).
    if (!isBlock &&
        cfg.youtubeStudyEnabled &&
        !await _canRelaxUnderInvincibleMode(context, ref)) {
      return;
    }
    if (!mounted) return;
    final latest = ref.read(studyConfigProvider);
    final notifier = ref.read(studyConfigProvider.notifier);

    final idValid = RegExp(r'^UC[A-Za-z0-9_-]{22}$').hasMatch(entry.channelId);
    final normHandle = entry.handle.trim().toLowerCase();
    final handleValid = RegExp(r'^@[a-z0-9._-]{3,30}$').hasMatch(normHandle);
    final normName =
        entry.name.trim().toLowerCase().replaceAll(RegExp(r'\s+'), ' ');
    final nameValid = normName.length >= 2;

    if (!idValid && !handleValid && !nameValid) {
      context.showSnackAlert(
        "Enter a channel name (min 2 chars), @handle, or UC... ID.",
      );
      return;
    }

    final savedEntry = YoutubeChannelEntry(
      channelId: idValid ? entry.channelId : '',
      handle: handleValid ? normHandle : '',
      name: entry.name.trim(),
      subscriberText: entry.subscriberText,
      avatarUrl: entry.avatarUrl,
      verified: entry.verified,
      listType: listType,
    );

    final updatedSaved = [
      ...latest.youtubeSavedChannels.where(
        (e) => !(e.listType == listType && e.identityKey == savedEntry.identityKey),
      ),
      savedEntry,
    ];

    final StudyConfig next;
    if (isBlock) {
      next = latest.copyWith(
        blockedYoutubeChannelIds: idValid
            ? {...latest.blockedYoutubeChannelIds, savedEntry.channelId}.toList()
            : latest.blockedYoutubeChannelIds,
        blockedYoutubeHandles: handleValid
            ? {...latest.blockedYoutubeHandles, normHandle}.toList()
            : latest.blockedYoutubeHandles,
        blockedYoutubeChannelNames: nameValid
            ? {...latest.blockedYoutubeChannelNames, normName}.toList()
            : latest.blockedYoutubeChannelNames,
        youtubeSavedChannels: updatedSaved,
      );
    } else {
      next = latest.copyWith(
        allowedYoutubeChannelIds: idValid
            ? {...latest.allowedYoutubeChannelIds, savedEntry.channelId}.toList()
            : latest.allowedYoutubeChannelIds,
        allowedYoutubeHandles: handleValid
            ? {...latest.allowedYoutubeHandles, normHandle}.toList()
            : latest.allowedYoutubeHandles,
        allowedYoutubeChannelNames: nameValid
            ? {...latest.allowedYoutubeChannelNames, normName}.toList()
            : latest.allowedYoutubeChannelNames,
        youtubeSavedChannels: updatedSaved,
      );
    }

    final saved = await notifier.update(next);
    if (!mounted) return;
    if (saved) {
      context.showSnackAlert(
        isBlock
            ? "Blocked '${savedEntry.displayTitle}'."
            : "Allowed '${savedEntry.displayTitle}'.",
      );
    } else {
      context.showSnackAlert("Could not save YouTube channel rule.");
    }
  }

  Future<void> _removeYoutubeEntry(YoutubeChannelEntry entry) async {
    final isBlock = entry.listType == 'block';
    final cfg = ref.read(studyConfigProvider);
    // In Blocklist mode, removing a blocked channel weakens protection.
    if (isBlock &&
        cfg.youtubeStudyEnabled &&
        !await _canRelaxUnderInvincibleMode(context, ref)) {
      return;
    }
    if (!mounted) return;
    final latest = ref.read(studyConfigProvider);
    final notifier = ref.read(studyConfigProvider.notifier);

    final remainingSaved = latest.youtubeSavedChannels
        .where(
          (e) =>
              !(e.listType == entry.listType && e.identityKey == entry.identityKey),
        )
        .toList();
    final sameListRemaining =
        remainingSaved.where((e) => e.listType == entry.listType).toList();
    final normName =
        entry.name.trim().toLowerCase().replaceAll(RegExp(r'\s+'), ' ');

    bool keepId = entry.channelId.isNotEmpty &&
        sameListRemaining.any((e) => e.channelId == entry.channelId);
    bool keepHandle = entry.handle.isNotEmpty &&
        sameListRemaining.any((e) => e.handle == entry.handle);
    bool keepName = normName.isNotEmpty &&
        sameListRemaining.any(
          (e) =>
              e.name.trim().toLowerCase().replaceAll(RegExp(r'\s+'), ' ') ==
              normName,
        );

    final StudyConfig next;
    if (isBlock) {
      next = latest.copyWith(
        blockedYoutubeChannelIds: keepId
            ? latest.blockedYoutubeChannelIds
            : latest.blockedYoutubeChannelIds
                .where((id) => id != entry.channelId)
                .toList(),
        blockedYoutubeHandles: keepHandle
            ? latest.blockedYoutubeHandles
            : latest.blockedYoutubeHandles
                .where((h) => h != entry.handle)
                .toList(),
        blockedYoutubeChannelNames: keepName
            ? latest.blockedYoutubeChannelNames
            : latest.blockedYoutubeChannelNames
                .where((n) => n != normName)
                .toList(),
        youtubeSavedChannels: remainingSaved,
      );
    } else {
      next = latest.copyWith(
        allowedYoutubeChannelIds: keepId
            ? latest.allowedYoutubeChannelIds
            : latest.allowedYoutubeChannelIds
                .where((id) => id != entry.channelId)
                .toList(),
        allowedYoutubeHandles: keepHandle
            ? latest.allowedYoutubeHandles
            : latest.allowedYoutubeHandles
                .where((h) => h != entry.handle)
                .toList(),
        allowedYoutubeChannelNames: keepName
            ? latest.allowedYoutubeChannelNames
            : latest.allowedYoutubeChannelNames
                .where((n) => n != normName)
                .toList(),
        youtubeSavedChannels: remainingSaved,
      );
    }
    await notifier.update(next);
  }

  Future<void> _addManualYoutubeQuery(String rawInput, String listType) async {
    final raw = rawInput.trim();
    if (raw.isEmpty) return;
    final isChannelId = RegExp(r'^UC[A-Za-z0-9_-]{22}$').hasMatch(raw);
    final isHandle = raw.startsWith('@') &&
        RegExp(r'^@[A-Za-z0-9._-]{3,30}$').hasMatch(raw);
    final entry = YoutubeChannelEntry(
      channelId: isChannelId ? raw : '',
      handle: isHandle ? raw.toLowerCase() : '',
      name: (!isChannelId && !isHandle) ? raw : '',
      listType: listType,
    );
    await _addYoutubeEntry(entry, listType: listType);
    if (mounted) _ytController.clear();
  }

  Widget _buildYoutubeAvatar(String avatarUrl, double size) {
    final safe = avatarUrl.startsWith('https://');
    if (!safe) {
      return CircleAvatar(
        radius: size / 2,
        child: Icon(FluentIcons.person_20_regular, size: size * 0.55),
      );
    }
    return ClipOval(
      child: Image.network(
        avatarUrl,
        width: size,
        height: size,
        fit: BoxFit.cover,
        errorBuilder: (_, __, ___) => CircleAvatar(
          radius: size / 2,
          child: Icon(FluentIcons.person_20_regular, size: size * 0.55),
        ),
      ),
    );
  }

  Widget _buildYoutubeEngineStatusCard(BuildContext context, StudyConfig cfg) {
    final cs = Theme.of(context).colorScheme;
    final ready = _ytEngineStatus['mediaSessionReady'] == true;
    final lastChannel = (_ytEngineStatus['lastChannelName'] as String? ?? '').isNotEmpty
        ? _ytEngineStatus['lastChannelName'] as String
        : (_ytEngineStatus['lastHandle'] as String? ?? '');
    final lastVideo = _ytEngineStatus['lastVideoTitle'] as String? ?? '';
    final lastSource = _ytEngineStatus['lastSource'] as String? ?? '';
    final lastVerdict = (_ytEngineStatus['lastVerdict'] as String? ?? 'none').toUpperCase();

    final statusColor = ready ? Colors.green : Colors.amber.shade700;

    return RoundedContainer(
      margin: const EdgeInsets.symmetric(vertical: 6),
      padding: const EdgeInsets.all(12),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(
                ready
                    ? FluentIcons.checkmark_circle_20_filled
                    : FluentIcons.warning_20_filled,
                color: statusColor,
                size: 18,
              ),
              const SizedBox(width: 8),
              Expanded(
                child: StyledText(
                  ready
                      ? "MediaSession Engine Active"
                      : "Enable Notification Access for Fullscreen Engine",
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                ),
              ),
              IconButton(
                visualDensity: VisualDensity.compact,
                tooltip: "Refresh engine status",
                icon: const Icon(FluentIcons.arrow_sync_20_regular, size: 18),
                onPressed: _loadYoutubeEngineStatus,
              ),
            ],
          ),
          const SizedBox(height: 4),
          StyledText(
            ready
                ? "Reads exact playing channel & video ID directly from YouTube playback (fullscreen, landscape & PiP) and pauses blocked channels immediately."
                : "Without Notification Access, Mindful can only fall back to screen-reading. Enable it once so blocking works reliably in fullscreen & landscape.",
            fontSize: 11.5,
            color: cs.onSurfaceVariant,
          ),
          if (!ready) ...[
            const SizedBox(height: 8),
            FilledButton.tonalIcon(
              onPressed: () async {
                await MethodChannelService.instance
                    .getAndAskNotificationAccessPermission(askPermissionToo: true);
                if (!mounted) return;
                Future.delayed(const Duration(seconds: 2), () {
                  if (mounted) _loadYoutubeEngineStatus();
                });
              },
              icon: const Icon(FluentIcons.shield_keyhole_20_regular, size: 16),
              label: const Text("Enable Notification Access"),
            ),
          ],
          if (lastChannel.isNotEmpty || lastVideo.isNotEmpty) ...[
            const Divider(height: 16),
            StyledText(
              "Last detected ($lastSource • $lastVerdict):",
              fontSize: 11,
              color: cs.onSurfaceVariant,
            ),
            const SizedBox(height: 2),
            StyledText(
              lastChannel.isNotEmpty
                  ? (lastVideo.isNotEmpty ? "$lastChannel — $lastVideo" : lastChannel)
                  : lastVideo,
              fontSize: 12,
              fontWeight: FontWeight.w500,
              maxLines: 2,
            ),
          ],
        ],
      ),
    );
  }

  List<YoutubeChannelEntry> _savedEntriesWithLegacy(
    StudyConfig cfg,
    String listType,
  ) {
    final saved = cfg.youtubeSavedChannels
        .where((e) => e.listType == listType)
        .toList();
    final ids = listType == 'block'
        ? cfg.blockedYoutubeChannelIds
        : cfg.allowedYoutubeChannelIds;
    final handles = listType == 'block'
        ? cfg.blockedYoutubeHandles
        : cfg.allowedYoutubeHandles;
    final names = listType == 'block'
        ? cfg.blockedYoutubeChannelNames
        : cfg.allowedYoutubeChannelNames;

    final coveredIds = saved.map((e) => e.channelId).where((e) => e.isNotEmpty).toSet();
    final coveredHandles = saved.map((e) => e.handle.toLowerCase()).where((e) => e.isNotEmpty).toSet();
    final coveredNames = saved
        .map((e) => e.name.trim().toLowerCase().replaceAll(RegExp(r'\s+'), ' '))
        .where((e) => e.isNotEmpty)
        .toSet();

    final legacy = <YoutubeChannelEntry>[];
    for (final id in ids) {
      if (!coveredIds.contains(id)) {
        legacy.add(YoutubeChannelEntry(channelId: id, listType: listType));
      }
    }
    for (final h in handles) {
      if (!coveredHandles.contains(h.toLowerCase())) {
        legacy.add(YoutubeChannelEntry(handle: h, listType: listType));
      }
    }
    for (final n in names) {
      final norm = n.trim().toLowerCase().replaceAll(RegExp(r'\s+'), ' ');
      if (!coveredNames.contains(norm)) {
        legacy.add(YoutubeChannelEntry(name: n, listType: listType));
      }
    }
    return [...saved, ...legacy];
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
    final sortedApps = appsMap.entries
        .where((e) => _isDisplayableStudyApp(e.value))
        .toList()
      ..sort((a, b) => a.value.name.compareTo(b.value.name));
    final isBlocklistMode =
        cfg.youtubeFilterMode == StudyConfig.youtubeModeBlocklist;
    final activeListType = isBlocklistMode ? 'block' : 'allow';
    final allowEntries = _savedEntriesWithLegacy(cfg, 'allow');
    final blockEntries = _savedEntriesWithLegacy(cfg, 'block');
    final activeEntries = isBlocklistMode ? blockEntries : allowEntries;
    final cs = Theme.of(context).colorScheme;

    return CustomScrollView(
      physics: const BouncingScrollPhysics(),
      slivers: [
        // --- YouTube Study Mode ---
        ContentSectionHeader(title: "YouTube Channel Engine").sliver,
        _buildYoutubeEngineStatusCard(context, cfg).sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Enable YouTube Channel Filter",
          subtitleText: isBlocklistMode
              ? "Blocklist mode: stops blocked channels across videos, Shorts & mini-players and returns to Search (without exiting YouTube)."
              : "Allowlist mode: allows only approved channels across videos & Shorts, returning blocked channels to Search.",
          switchValue: cfg.youtubeStudyEnabled,
          onPressed: () async {
            if (cfg.youtubeStudyEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(
              cfg.copyWith(youtubeStudyEnabled: !cfg.youtubeStudyEnabled),
            );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Block YouTube Home Screen (Search only)",
          subtitleText:
              "Redirects YouTube's distracting Home feed straight to the Search bar when active.",
          switchValue: cfg.youtubeBlockHomeScreen,
          onPressed: () async {
            if (cfg.youtubeBlockHomeScreen &&
                cfg.youtubeStudyEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(
              cfg.copyWith(
                youtubeBlockHomeScreen: !cfg.youtubeBlockHomeScreen,
              ),
            );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Block YouTube comment sections",
          subtitleText:
              "Default ON: automatically closes the comments panel on videos and Shorts (even on allowed channels).",
          switchValue: cfg.youtubeBlockComments,
          onPressed: () async {
            if (cfg.youtubeBlockComments &&
                cfg.youtubeStudyEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(
              cfg.copyWith(youtubeBlockComments: !cfg.youtubeBlockComments),
            );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.mid,
          titleText: "Block unapproved YouTube mini-player (PiP)",
          subtitleText:
              "Allowed channels can use PiP in Study Mode. Restricted channels and unverified PiP are stopped and closed.",
          switchValue: cfg.youtubeBlockPipOutsideApp,
          onPressed: () async {
            if (cfg.youtubeBlockPipOutsideApp &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(
              cfg.copyWith(
                youtubeBlockPipOutsideApp: !cfg.youtubeBlockPipOutsideApp,
              ),
            );
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: "Strict unknown-channel blocking (Allowlist)",
          subtitleText:
              "Only applies in Allowlist mode: blocks playback if channel info cannot be verified.",
          switchValue: cfg.youtubeBlockUnreadableMetadata,
          onPressed: () async {
            if (!cfg.youtubeBlockUnreadableMetadata &&
                cfg.youtubeStudyEnabled) {
              await notifier.update(
                cfg.copyWith(youtubeBlockUnreadableMetadata: true),
              );
              return;
            }
            if (cfg.youtubeBlockUnreadableMetadata &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            await notifier.update(
              cfg.copyWith(
                youtubeBlockUnreadableMetadata:
                    !cfg.youtubeBlockUnreadableMetadata,
              ),
            );
          },
        ).sliver,
        Padding(
          padding: const EdgeInsets.only(top: 10, bottom: 6),
          child: SizedBox(
            width: double.infinity,
            child: SegmentedButton<String>(
              segments: const [
                ButtonSegment(
                  value: StudyConfig.youtubeModeAllowlist,
                  icon: Icon(FluentIcons.shield_checkmark_20_regular, size: 16),
                  label: Text("Allowlist"),
                ),
                ButtonSegment(
                  value: StudyConfig.youtubeModeBlocklist,
                  icon: Icon(FluentIcons.prohibited_20_regular, size: 16),
                  label: Text("Blocklist"),
                ),
              ],
              selected: {cfg.youtubeFilterMode},
              onSelectionChanged: (sel) async {
                final nextMode = sel.first;
                if (nextMode == cfg.youtubeFilterMode) return;
                // Switching Allowlist -> Blocklist widens access under Invincible Mode.
                if (cfg.youtubeStudyEnabled &&
                    cfg.youtubeFilterMode == StudyConfig.youtubeModeAllowlist &&
                    nextMode == StudyConfig.youtubeModeBlocklist &&
                    !await _canRelaxUnderInvincibleMode(context, ref)) {
                  return;
                }
                await notifier.update(cfg.copyWith(youtubeFilterMode: nextMode));
              },
            ),
          ),
        ).sliver,
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 6),
          child: Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _ytController,
                  textInputAction: TextInputAction.search,
                  onChanged: _onYoutubeQueryChanged,
                  onSubmitted: _runYoutubeSearch,
                  decoration: InputDecoration(
                    prefixIcon: const Icon(FluentIcons.search_20_regular, size: 18),
                    suffixIcon: _ytController.text.isNotEmpty
                        ? IconButton(
                            icon: const Icon(FluentIcons.dismiss_16_regular, size: 16),
                            onPressed: () {
                              _ytSearchDebounce?.cancel();
                              _ytController.clear();
                              setState(() {
                                _ytSearchQuery = '';
                                _ytSearchResults = [];
                                _ytSearching = false;
                                _ytSearchAttempted = false;
                              });
                            },
                          )
                        : null,
                    hintText: isBlocklistMode
                        ? "Search YouTube channels to block, @handle, or URL"
                        : "Search YouTube channels to allow, @handle, or URL",
                    border: const OutlineInputBorder(),
                    isDense: true,
                  ),
                ),
              ),
              const SizedBox(width: 8),
              FilledButton(
                onPressed: _ytSearching
                    ? null
                    : () => _runYoutubeSearch(_ytController.text),
                child: _ytSearching
                    ? const SizedBox(
                        width: 16,
                        height: 16,
                        child: CircularProgressIndicator(strokeWidth: 2),
                      )
                    : const Text("Search"),
              ),
            ],
          ),
        ).sliver,
        if (_ytSearching)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 8),
            child: Row(
              children: [
                const SizedBox(
                  width: 16,
                  height: 16,
                  child: CircularProgressIndicator(strokeWidth: 2),
                ),
                const SizedBox(width: 10),
                StyledText(
                  "Searching YouTube for '$_ytSearchQuery'...",
                  fontSize: 12,
                  color: cs.onSurfaceVariant,
                ),
              ],
            ),
          ).sliver,
        if (!_ytSearching && _ytSearchResults.isNotEmpty)
          RoundedContainer(
            margin: const EdgeInsets.only(bottom: 8),
            padding: const EdgeInsets.symmetric(vertical: 4),
            child: Column(
              children: _ytSearchResults.map((ch) {
                final alreadySaved = _isEntryInList(cfg, ch, activeListType);
                final subParts = [
                  if (ch.handle.isNotEmpty) ch.handle,
                  if (ch.subscriberText.isNotEmpty) ch.subscriberText,
                ];
                return ListTile(
                  dense: true,
                  leading: _buildYoutubeAvatar(ch.avatarUrl, 36),
                  title: Row(
                    children: [
                      Flexible(
                        child: Text(
                          ch.displayTitle,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(fontWeight: FontWeight.w600),
                        ),
                      ),
                      if (ch.verified) ...[
                        const SizedBox(width: 4),
                        Icon(
                          FluentIcons.checkmark_starburst_16_filled,
                          size: 14,
                          color: cs.primary,
                        ),
                      ],
                    ],
                  ),
                  subtitle: Text(
                    subParts.isNotEmpty
                        ? subParts.join(' • ')
                        : (ch.channelId.isNotEmpty ? ch.channelId : 'YouTube channel'),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                  trailing: alreadySaved
                      ? OutlinedButton(
                          onPressed: () => _removeYoutubeEntry(
                            YoutubeChannelEntry(
                              channelId: ch.channelId,
                              handle: ch.handle,
                              name: ch.name,
                              listType: activeListType,
                            ),
                          ),
                          child: Text(isBlocklistMode ? "Blocked" : "Allowed"),
                        )
                      : FilledButton.tonal(
                          style: isBlocklistMode
                              ? FilledButton.styleFrom(
                                  backgroundColor: cs.errorContainer,
                                  foregroundColor: cs.onErrorContainer,
                                )
                              : null,
                          onPressed: () => _addYoutubeEntry(
                            ch,
                            listType: activeListType,
                          ),
                          child: Text(isBlocklistMode ? "Block" : "Allow"),
                        ),
                );
              }).toList(),
            ),
          ).sliver,
        if (!_ytSearching && _ytSearchAttempted && _ytSearchResults.isEmpty && _ytSearchQuery.length >= 2)
          RoundedContainer(
            margin: const EdgeInsets.only(bottom: 8),
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
            child: Row(
              children: [
                Expanded(
                  child: StyledText(
                    "No live results for '$_ytSearchQuery'. You may be offline or YouTube changed search markup.",
                    fontSize: 12,
                    color: cs.onSurfaceVariant,
                  ),
                ),
                const SizedBox(width: 8),
                TextButton(
                  onPressed: () => _addManualYoutubeQuery(
                    _ytSearchQuery,
                    activeListType,
                  ),
                  child: Text(isBlocklistMode ? "Block manually" : "Allow manually"),
                ),
              ],
            ),
          ).sliver,
        Padding(
          padding: const EdgeInsets.only(top: 6, bottom: 4),
          child: StyledText(
            isBlocklistMode
                ? "Blocked channels (${activeEntries.length})"
                : "Allowed study channels (${activeEntries.length})",
            fontSize: 12,
            fontWeight: FontWeight.w600,
            color: cs.onSurfaceVariant,
          ),
        ).sliver,
        if (activeEntries.isEmpty)
          Padding(
            padding: const EdgeInsets.only(bottom: 8),
            child: StyledText(
              isBlocklistMode
                  ? "No channels blocked yet. Search above to block distracting channels."
                  : "No study channels allowed yet. Search above to allow trusted channels.",
              fontSize: 12,
              color: cs.onSurfaceVariant,
            ),
          ).sliver
        else
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: activeEntries.map((entry) {
              final subtitle = entry.handle.isNotEmpty && entry.name.isNotEmpty
                  ? "${entry.name} (${entry.handle})"
                  : entry.displayTitle;
              return Chip(
                avatar: _buildYoutubeAvatar(entry.avatarUrl, 22),
                label: Text(subtitle, overflow: TextOverflow.ellipsis),
                onDeleted: () => _removeYoutubeEntry(entry),
              );
            }).toList(),
          ).sliver,

        // --- Chrome Study Allowlist ---
        ContentSectionHeader(title: "Chrome Study Allowlist").sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Enable during Focus work phase",
          subtitleText: "Only configured domains and subdomains are allowed.",
          switchValue: cfg.chromeStudyAllowlistEnabled,
          onPressed: () async {
            if (cfg.chromeStudyAllowlistEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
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
          onPressed: () async {
            if (cfg.chromeBlockUnreadableUrl &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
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
                onPressed: () async {
                  if (cfg.chromeStudyAllowlistEnabled &&
                      !await _canRelaxUnderInvincibleMode(context, ref)) {
                    return;
                  }
                  if (!context.mounted) return;
                  final raw = _chromeController.text.trim().toLowerCase();
                  if (raw.isEmpty) return;
                  final uri = Uri.tryParse(raw.contains('://') ? raw : 'https://$raw');
                  if (uri == null || !['http', 'https'].contains(uri.scheme) ||
                      uri.host.isEmpty || uri.userInfo.isNotEmpty || raw.contains(RegExp(r'\s'))) {
                    context.showSnackAlert("Enter a valid website domain.");
                    return;
                  }
                  final latest = ref.read(studyConfigProvider);
                  final host = uri.host;
                  final saved = await notifier.update(latest.copyWith(
                    chromeAllowedSites: [...latest.chromeAllowedSites.where((site) => site != host), host],
                  ));
                  if (!context.mounted) return;
                  if (saved) {
                    _chromeController.clear();
                  } else {
                    context.showSnackAlert("The allowlist change could not be saved.");
                  }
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
          onPressed: () async {
            if (cfg.instagramDirectOnlyEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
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
          onPressed: () async {
            final pkgs = [...cfg.instagramDirectPackages];
            if (pkgs.contains('com.instagram.basel')) {
              if (!await _canRelaxUnderInvincibleMode(context, ref)) return;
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
          onPressed: () async {
            if (cfg.scheduledChatEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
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
          onPressed: () async {
            if (cfg.scheduledChatEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            if (!context.mounted) return;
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
          onPressed: () async {
            if (cfg.scheduledChatEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            if (!context.mounted) return;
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
          onPressed: () async {
            if (cfg.hourlyChatLimitEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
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
                    : () async {
                        if (cfg.hourlyChatLimitEnabled &&
                            !await _canRelaxUnderInvincibleMode(context, ref)) {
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
        // --- App Reopen Cooldown (reduces anxious re-checking) ---
        ContentSectionHeader(title: "Chat App Reopen Cooldown").sliver,
        DefaultListTile(
          position: ItemPosition.top,
          titleText: "Pause before reopening chat apps",
          subtitleText:
              "After leaving a selected chat app, waits ${cfg.chatReopenCooldownMins} min before reopening so anxious checking eases off.",
          switchValue: cfg.chatReopenCooldownEnabled,
          onPressed: () async {
            if (cfg.chatReopenCooldownEnabled &&
                !await _canRelaxUnderInvincibleMode(context, ref)) {
              return;
            }
            notifier.update(cfg.copyWith(
              chatReopenCooldownEnabled: !cfg.chatReopenCooldownEnabled,
            ));
          },
        ).sliver,
        DefaultListTile(
          position: ItemPosition.bottom,
          titleText: "Cooldown duration",
          subtitleText: "${cfg.chatReopenCooldownMins} minutes",
          trailing: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              IconButton(
                icon: const Icon(FluentIcons.subtract_20_regular),
                onPressed: cfg.chatReopenCooldownMins <= 2
                    ? null
                    : () async {
                        if (cfg.chatReopenCooldownEnabled &&
                            !await _canRelaxUnderInvincibleMode(context, ref)) {
                          return;
                        }
                        notifier.update(cfg.copyWith(
                          chatReopenCooldownMins:
                              (cfg.chatReopenCooldownMins - 2).clamp(2, 30).toInt(),
                        ));
                      },
              ),
              IconButton(
                icon: const Icon(FluentIcons.add_20_regular),
                onPressed: cfg.chatReopenCooldownMins >= 30
                    ? null
                    : () => notifier.update(cfg.copyWith(
                          chatReopenCooldownMins:
                              (cfg.chatReopenCooldownMins + 2).clamp(2, 30).toInt(),
                        )),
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
                  leading: ApplicationIcon(appInfo: entry.value, size: 18),
                  titleText: entry.value.name,
                  switchValue: selected,
                  onPressed: () async {
                    final next = [...cfg.chatApps];
                    if (selected) {
                      if ((cfg.scheduledChatEnabled ||
                              cfg.hourlyChatLimitEnabled) &&
                          !await _canRelaxUnderInvincibleMode(context, ref)) {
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

class _MorningAnkiTabState extends ConsumerState<_MorningAnkiTab>
    with WidgetsBindingObserver {
  bool _isInstalled = false;
  bool _hasPermission = false;
  bool _isLocked = false;
  int _dueCount = -1;
  String? _error;
  List<Map<String, dynamic>> _decks = [];
  bool _checking = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _checkAnki();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _checkAnki();
  }

  Future<void> _checkAnki() async {
    if (_checking || !mounted) return;
    _checking = true;
    try {
      final status = await MethodChannelService.instance.getAnkiStatus();
      if (!mounted) return;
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
      final locked = await MethodChannelService.instance.isMorningAnkiLockActive();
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
    } catch (error) {
      debugPrint('Anki status check failed: $error');
      if (mounted) {
        setState(() {
          _error = 'Could not verify AnkiDroid. Check database access and refresh.';
          _dueCount = -1;
        });
      }
    } finally {
      _checking = false;
    }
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
                      if (!await _canRelaxUnderInvincibleMode(context, ref) || !context.mounted) return;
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
                !await _canRelaxUnderInvincibleMode(context, ref)) {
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
              if (!await _canRelaxUnderInvincibleMode(context, ref) || !context.mounted) return;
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
                    _error ?? (_isInstalled && _hasPermission && _decks.isNotEmpty
                      ? "Connected to AnkiDroid (${_decks.length} decks)"
                      : "AnkiDroid unavailable"),
                  fontSize: 14,
                  fontWeight: FontWeight.bold,
                ),
                const SizedBox(height: 8),
                if (_isInstalled && !_hasPermission)
                  const StyledText(
                    "If Android does not show a permission dialog, use Mindful App Info > Permissions. Also enable database access in AnkiDroid settings.",
                    fontSize: 13,
                    isSubtitle: true,
                  ),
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
                          final opened = await MethodChannelService.instance
                              .requestAnkiPermission();
                          if (!opened && context.mounted) {
                            context.showSnackAlert("Could not open Anki permission settings.");
                          }
                          await _checkAnki();
                        },
                      ),
                    if (!_isInstalled || !_hasPermission || _decks.isEmpty || _dueCount < 0)
                      TextButton(
                        onPressed: () async {
                          if (!await _canRelaxUnderInvincibleMode(context, ref) || !context.mounted) return;
                          final ok = await MethodChannelService.instance
                              .setMorningAnkiLockActive(false);
                          if (!context.mounted) return;
                          if (!ok) {
                            context.showSnackAlert(context.locale.invincible_mode_snack_alert);
                            return;
                          }
                          await notifier.update(ref.read(studyConfigProvider)
                              .copyWith(morningAnkiMandatory: false));
                          await _checkAnki();
                        },
                        child: const Text("Skip Anki gate for now"),
                      ),
                    if (!_isLocked &&
                        _isInstalled &&
                        _hasPermission &&
                        cfg.morningPlannerEnabled &&
                        cfg.morningAnkiMandatory &&
                        _dueCount > 0 &&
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
                          final started = await MethodChannelService.instance
                              .setMorningAnkiLockActive(true);
                          if (!started && context.mounted) {
                            context.showSnackAlert("Anki gate could not start. Refresh the selected deck and check setup.");
                          }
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
                  onPressed: () async {
                    if (cfg.morningAnkiMandatory &&
                        (cfg.morningAnkiDeckId > 0 || cfg.morningAnkiDeckName.isNotEmpty) &&
                        !selected &&
                        !await _canRelaxUnderInvincibleMode(context, ref)) {
                      return;
                    }
                    final saved = await notifier.update(cfg.copyWith(
                      morningAnkiDeckId: id,
                      morningAnkiDeckName: name,
                    ));
                    if (saved) await _checkAnki();
                  },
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
// TAB 4: STATISTICS & DAILY TO-DO (keyboard-safe on phones & tablets)
// ============================================================================
class _DailyTodoTab extends ConsumerStatefulWidget {
  const _DailyTodoTab({this.autoFocusAdd = false});

  final bool autoFocusAdd;

  @override
  ConsumerState<_DailyTodoTab> createState() => _DailyTodoTabState();
}

class _DailyTodoTabState extends ConsumerState<_DailyTodoTab> {
  final _taskController = TextEditingController();
  final _taskFocusNode = FocusNode();
  bool _adding = false;
  bool _syncingCalendar = false;
  bool _hasCalendarPerm = false;
  bool _calendarReady = false;
  String _calendarAccount = '';
  int? _pendingDueMs;
  int _pendingDurationMins = 30;

  @override
  void initState() {
    super.initState();
    Future.microtask(() async {
      if (!mounted) return;
      await ref.read(studyProgressProvider.notifier).load();
      if (!mounted) return;
      await ref.read(dailyTodosProvider.notifier).load();
      if (!mounted) return;
      await _refreshCalendarStatus();
      if (mounted && widget.autoFocusAdd) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted) _taskFocusNode.requestFocus();
        });
      }
    });
  }

  @override
  void dispose() {
    _taskController.dispose();
    _taskFocusNode.dispose();
    super.dispose();
  }

  Future<void> _refreshCalendarStatus() async {
    final status = await MethodChannelService.instance.getCalendarStatus();
    if (!mounted) return;
    setState(() {
      _hasCalendarPerm = status['hasPermission'] == true;
      _calendarReady = _hasCalendarPerm &&
          status['hasCalendar'] == true &&
          status['isGoogle'] == true;
      _calendarAccount = (status['accountName'] as String? ?? '').trim();
    });
  }

  Future<void> _connectOrSyncCalendar() async {
    if (_syncingCalendar) return;
    setState(() => _syncingCalendar = true);
    try {
      await _refreshCalendarStatus();
      if (!mounted) return;
      if (!_hasCalendarPerm) {
        await MethodChannelService.instance.requestCalendarPermission();
        if (!mounted) return;
        await _refreshCalendarStatus();
        if (!mounted) return;
        if (!_hasCalendarPerm) {
          context.showSnackAlert(
            "Allow Calendar permission to sync To-Do tasks with Google Calendar.",
          );
          return;
        }
      }
      if (!_calendarReady) {
        context.showSnackAlert(
          "Enable sync for a visible primary Google calendar, then try again.",
        );
        return;
      }
      final count = await ref
          .read(dailyTodosProvider.notifier)
          .syncFromGoogleCalendar(daysAhead: 7);
      if (!mounted) return;
      context.showSnackAlert(
        count < 0
            ? "Sync failed. Check Calendar access and try again."
            : count == 0
                ? "Google Calendar is up to date."
                : "Synced $count event${count == 1 ? '' : 's'} from Google Calendar.",
      );
    } finally {
      if (mounted) setState(() => _syncingCalendar = false);
    }
  }

  Future<(int, int)?> _pickDateTimeAndDuration({
    int? initialEpochMs,
    int initialDurationMins = 30,
  }) async {
    final now = DateTime.now();
    final base = initialEpochMs != null && initialEpochMs > 0
        ? DateTime.fromMillisecondsSinceEpoch(initialEpochMs)
        : now.add(const Duration(hours: 1));
    final lastDate = now.add(const Duration(days: 365));
    final date = await showDatePicker(
      context: context,
      initialDate: base.isBefore(now) ? now : (base.isAfter(lastDate) ? lastDate : base),
      firstDate: now.subtract(const Duration(days: 1)),
      lastDate: lastDate,
    );
    if (date == null || !mounted) return null;
    final time = await showTimePicker(
      context: context,
      initialTime: TimeOfDay(hour: base.hour, minute: base.minute),
    );
    if (time == null || !mounted) return null;
    final scheduled = DateTime(date.year, date.month, date.day, time.hour, time.minute);
    final duration = await showDialog<int>(
      context: context,
      builder: (ctx) => SimpleDialog(
        title: const Text("Duration"),
        children: [15, 30, 45, 60, 90, 120].map((m) {
          final label = m >= 60
              ? (m % 60 == 0 ? '${m ~/ 60}h' : '${m ~/ 60}h ${m % 60}m')
              : '${m}m';
          return SimpleDialogOption(
            onPressed: () => Navigator.of(ctx).pop(m),
            child: Text(
              m == initialDurationMins ? '$label (current)' : label,
              style: TextStyle(
                fontWeight: m == initialDurationMins
                    ? FontWeight.bold
                    : FontWeight.normal,
              ),
            ),
          );
        }).toList(),
      ),
    );
    if (duration == null) return null;
    return (scheduled.millisecondsSinceEpoch, duration);
  }

  String _formatShortDue(int epochMs) {
    final dt = DateTime.fromMillisecondsSinceEpoch(epochMs);
    final hh = dt.hour.toString().padLeft(2, '0');
    final mm = dt.minute.toString().padLeft(2, '0');
    final now = DateTime.now();
    if (dt.year == now.year && dt.month == now.month && dt.day == now.day) {
      return 'Today $hh:$mm';
    }
    return '${dt.day}/${dt.month} $hh:$mm';
  }

  Future<void> _addTask() async {
    final text = _taskController.text.trim();
    if (text.isEmpty || _adding) return;
    _adding = true;
    try {
      final dueMs = _pendingDueMs;
      final duration = _pendingDurationMins;
      final saved = await ref.read(dailyTodosProvider.notifier).addTimedTask(
            text,
            dueEpochMs: dueMs,
            durationMinutes: duration,
            syncToCalendar: _calendarReady,
          );
      if (!mounted) return;
      if (saved == null) {
        context.showSnackAlert("Task could not be saved. Please try again.");
        return;
      }
      if (_taskController.text.trim() == text &&
          _pendingDueMs == dueMs &&
          _pendingDurationMins == duration) {
        _taskController.clear();
        setState(() {
          _pendingDueMs = null;
          _pendingDurationMins = 30;
        });
      }
      if (dueMs != null) {
        context.showSnackAlert(
          saved.calendarEventId != null
              ? "Linked to Google Calendar (${_formatShortDue(dueMs)} • ${duration}m)."
              : "Saved locally (${_formatShortDue(dueMs)}). Tap the calendar icon to link.",
        );
      }
    } finally {
      _adding = false;
    }
  }

  @override
  Widget build(BuildContext context) {
    final todos = ref.watch(dailyTodosProvider);
    final cfg = ref.watch(studyConfigProvider);
    final cfgNotifier = ref.read(studyConfigProvider.notifier);
    final notifier = ref.read(dailyTodosProvider.notifier);
    final bottomInset = MediaQuery.of(context).viewInsets.bottom;
    final pendingTodos = todos.where((t) => !t.isDone).toList();
    final displayedTodos = cfg.topThreeTodosOnly
        ? pendingTodos.take(3).toList()
        : todos;
    final hiddenCount = todos.length - displayedTodos.length;

    return CustomScrollView(
      physics: const BouncingScrollPhysics(),
      slivers: [
        const Padding(
          padding: EdgeInsets.only(top: 8, bottom: 10),
          child: StudyProgressBannerCard(),
        ).sliver,
        const Padding(
          padding: EdgeInsets.only(bottom: 10),
          child: TodoDailyHeatmapCard(),
        ).sliver,
        const Padding(
          padding: EdgeInsets.only(bottom: 10),
          child: SubjectFocusSummaryCard(),
        ).sliver,
        // Google Calendar Sync bar
        Padding(
          padding: const EdgeInsets.only(bottom: 8),
          child: RoundedContainer(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
            child: Row(
              children: [
                Icon(
                  FluentIcons.calendar_ltr_20_filled,
                  size: 18,
                  color: _calendarReady ? Colors.teal : Colors.grey,
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      StyledText(
                        _calendarReady
                            ? "Google Calendar linked"
                            : "Link Google Calendar",
                        fontSize: 12.5,
                        fontWeight: FontWeight.bold,
                      ),
                      StyledText(
                        _calendarReady
                            ? (_calendarAccount.isNotEmpty
                                ? _calendarAccount
                                : "Timed tasks auto-sync with reminders")
                            : (_hasCalendarPerm
                                ? "Enable your primary Google calendar"
                                : "Sync timed tasks & upcoming events"),
                        fontSize: 11,
                        isSubtitle: true,
                      ),
                    ],
                  ),
                ),
                FilledButton.tonalIcon(
                  style: FilledButton.styleFrom(
                    visualDensity: VisualDensity.compact,
                  ),
                  icon: Icon(
                    _calendarReady
                        ? FluentIcons.arrow_sync_20_regular
                        : FluentIcons.link_20_regular,
                    size: 15,
                  ),
                  label: Text(
                    _syncingCalendar
                        ? "Syncing..."
                        : (_calendarReady ? "Sync" : "Connect"),
                    style: const TextStyle(fontSize: 11.5),
                  ),
                  onPressed: _syncingCalendar ? null : _connectOrSyncCalendar,
                ),
              ],
            ),
          ),
        ).sliver,
        Row(
          children: [
            const Expanded(child: ContentSectionHeader(title: "Daily To-Do")),
            FilterChip(
              label: Text(
                cfg.topThreeTodosOnly ? "Top 3 only" : "Showing all",
                style: const TextStyle(fontSize: 11),
              ),
              selected: cfg.topThreeTodosOnly,
              visualDensity: VisualDensity.compact,
              onSelected: (v) =>
                  cfgNotifier.update(cfg.copyWith(topThreeTodosOnly: v)),
            ),
          ],
        ).sliver,
        // Pinned input + time picker + Add button always visible above the keyboard
        Padding(
          padding: EdgeInsets.only(bottom: 8 + (bottomInset > 0 ? 8 : 0)),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Expanded(
                    child: TextField(
                      controller: _taskController,
                      focusNode: _taskFocusNode,
                      textInputAction: TextInputAction.done,
                      onSubmitted: (_) => _addTask(),
                      decoration: const InputDecoration(
                        hintText: "Add one gentle task...",
                        border: OutlineInputBorder(),
                        isDense: true,
                      ),
                    ),
                  ),
                  IconButton(
                    tooltip: "Pick date & time (Google Calendar)",
                    icon: Icon(
                      _pendingDueMs != null
                          ? FluentIcons.calendar_clock_20_filled
                          : FluentIcons.calendar_clock_20_regular,
                      color: _pendingDueMs != null ? Colors.teal : null,
                    ),
                    onPressed: () async {
                      final picked = await _pickDateTimeAndDuration(
                        initialEpochMs: _pendingDueMs,
                        initialDurationMins: _pendingDurationMins,
                      );
                      if (picked == null || !mounted) return;
                      setState(() {
                        _pendingDueMs = picked.$1;
                        _pendingDurationMins = picked.$2;
                      });
                    },
                  ),
                  FilledButton.icon(
                    icon: const Icon(FluentIcons.add_20_filled),
                    label: const Text("Add"),
                    onPressed: _addTask,
                  ),
                ],
              ),
              if (_pendingDueMs != null) ...[
                const SizedBox(height: 6),
                InputChip(
                  visualDensity: VisualDensity.compact,
                  avatar: const Icon(FluentIcons.calendar_clock_16_regular,
                      size: 14),
                  label: Text(
                    "${_formatShortDue(_pendingDueMs!)} • ${_pendingDurationMins}m",
                    style: const TextStyle(fontSize: 11),
                  ),
                  onDeleted: () => setState(() {
                    _pendingDueMs = null;
                    _pendingDurationMins = 30;
                  }),
                ),
              ],
            ],
          ),
        ).sliver,
        if (displayedTodos.isEmpty)
          Padding(
            padding: const EdgeInsets.all(20),
            child: Center(
              child: StyledText(
                todos.isEmpty
                    ? "No tasks yet. Add one small, doable task above!"
                    : "All top tasks done! Toggle 'Top 3 only' to view completed items.",
                fontSize: 13,
                isSubtitle: true,
              ),
            ),
          ).sliver
        else
          SliverList(
            delegate: SliverChildBuilderDelegate(
              (context, i) {
                final task = displayedTodos[i];
                final dueLabel = task.formattedDueTime;
                final subtitle = task.isDone
                    ? (dueLabel != null
                        ? "Completed (+15 XP) • $dueLabel"
                        : "Completed (+15 XP)")
                    : dueLabel != null
                        ? "$dueLabel (${task.durationMinutes}m)${task.calendarEventId != null ? ' • Calendar' : ''}"
                        : "Tap play to start focus";
                return DefaultListTile(
                  position: displayedTodos.length == 1
                      ? ItemPosition.none
                      : i == 0
                          ? ItemPosition.top
                          : i == displayedTodos.length - 1
                              ? ItemPosition.bottom
                              : ItemPosition.mid,
                  leading: Checkbox(
                    value: task.isDone,
                    onChanged: (_) => notifier.toggleTask(task.id),
                  ),
                  titleText: task.title,
                  subtitleText: subtitle,
                  trailing: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      IconButton(
                        tooltip: task.calendarEventId != null
                            ? "Open in Google Calendar"
                            : "Schedule in Google Calendar",
                        icon: Icon(
                          task.calendarEventId != null
                              ? FluentIcons.calendar_checkmark_20_filled
                              : FluentIcons.calendar_add_20_regular,
                          size: 19,
                          color:
                              task.calendarEventId != null ? Colors.teal : null,
                        ),
                        onPressed: () async {
                          if (task.calendarEventId != null) {
                            await MethodChannelService.instance
                                .openInGoogleCalendar(
                              eventId: task.calendarEventId,
                              title: task.title,
                              startMs: task.dueEpochMs ?? 0,
                              durationMinutes: task.durationMinutes,
                            );
                            return;
                          }
                          final picked = await _pickDateTimeAndDuration(
                            initialEpochMs: task.dueEpochMs,
                            initialDurationMins: task.durationMinutes,
                          );
                          if (picked == null || !mounted) return;
                          final saved = await notifier.scheduleTask(
                            task.id,
                            dueEpochMs: picked.$1,
                            durationMinutes: picked.$2,
                            syncToCalendar: _calendarReady,
                          );
                          if (!context.mounted) return;
                          if (saved == null) {
                            context.showSnackAlert("Task could not be scheduled.");
                          } else if (saved.calendarEventId != null) {
                            context.showSnackAlert(
                              "Linked '${task.title}' to Google Calendar.",
                            );
                          } else if (!_calendarReady) {
                            await MethodChannelService.instance
                                .openInGoogleCalendar(
                              title: task.title,
                              startMs: picked.$1,
                              durationMinutes: picked.$2,
                            );
                          } else {
                            context.showSnackAlert(
                              "Saved locally. Google Calendar could not be updated.",
                            );
                          }
                        },
                      ),
                      IconButton(
                        tooltip: "Start Focus",
                        icon: const Icon(FluentIcons.play_20_regular),
                        onPressed: () async {
                          final offlineStatus = await MethodChannelService.instance
                              .getOfflineLearningStatus();
                          if (!context.mounted) return;
                          if (offlineStatus['isActive'] == true) {
                            context.showSnackAlert(
                              "Offline Learning mode is active. Release it before starting Pomodoro.",
                            );
                            return;
                          }
                          final focus = ref.read(focusModeProvider.notifier);
                          await focus.ready;
                          if (!context.mounted) return;
                          final pomo = ref.read(pomodoroProvider);
                          final focusState = ref.read(focusModeProvider);
                          final isRunning = pomo.phase == PomodoroPhase.work ||
                              pomo.phase == PomodoroPhase.breakTime;
                          if (!isRunning) {
                            if (focusState.activeSession.value != null) {
                              context.showSnackAlert("Finish the existing Focus session before starting Pomodoro.");
                              return;
                            }
                            final chosenSubject = await showSubjectPickerSheet(
                              context,
                              ref,
                              modeLabel: 'Pomodoro',
                            );
                            if (chosenSubject == null || !context.mounted) return;
                            final started = await ref.read(pomodoroProvider.notifier).start(focus: focus);
                            if (!started || !context.mounted) return;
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
              childCount: displayedTodos.length,
            ),
          ),
        if (hiddenCount > 0)
          Align(
            alignment: Alignment.center,
            child: TextButton(
              onPressed: () =>
                  cfgNotifier.update(cfg.copyWith(topThreeTodosOnly: false)),
              child: Text("Show $hiddenCount more task${hiddenCount == 1 ? '' : 's'}"),
            ),
          ).sliver,
        const Padding(
          padding: EdgeInsets.only(top: 12),
          child: MessageDelayVaultCard(),
        ).sliver,
        const Padding(
          padding: EdgeInsets.only(top: 12),
          child: BrainDumpInboxCard(),
        ).sliver,
        const Padding(
          padding: EdgeInsets.only(top: 12),
          child: StudyRewardsShelfCard(),
        ).sliver,
        SizedBox(height: bottomInset + 108).sliver,
      ],
    );
  }
}

// ============================================================================
// FIXED MANDATORY STUDY SCHEDULES (forces normal Online Focus or Offline Vault)
// ============================================================================
class _FixedStudySchedulesCard extends ConsumerWidget {
  const _FixedStudySchedulesCard();

  static const List<String> _dayShort = ['M', 'T', 'W', 'T', 'F', 'S', 'S'];

  String _fmtTod(int tod) {
    final h = (tod ~/ 60).toString().padLeft(2, '0');
    final m = (tod % 60).toString().padLeft(2, '0');
    return '$h:$m';
  }

  String _fmtDays(List<int> days) {
    if (days.length == 7) return 'Every day';
    if (days.length == 5 &&
        days.every((d) => d >= 1 && d <= 5)) {
      return 'Weekdays';
    }
    return days.map((d) => _dayShort[(d - 1).clamp(0, 6)]).join(' ');
  }

  Future<void> _openAddSheet(BuildContext context, WidgetRef ref) async {
    final created = await showModalBottomSheet<StudyScheduleWindow>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      builder: (_) => const _AddStudyScheduleSheet(),
    );
    if (created == null || !context.mounted) return;
    final cfg = ref.read(studyConfigProvider);
    final saved = await ref.read(studyConfigProvider.notifier).update(
          cfg.copyWith(studySchedules: [...cfg.studySchedules, created]),
        );
    if (!context.mounted) return;
    context.showSnackAlert(
      saved
          ? "Scheduled '${created.label}' (${_fmtTod(created.startTod)}–${_fmtTod(created.endTod)})."
          : "Could not save study schedule.",
    );
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final cfg = ref.watch(studyConfigProvider);
    final notifier = ref.read(studyConfigProvider.notifier);
    final cs = Theme.of(context).colorScheme;
    final schedules = cfg.studySchedules;

    final now = DateTime.now();
    final isoDay = now.weekday;
    final prevIsoDay = isoDay == 1 ? 7 : isoDay - 1;
    final minuteOfDay = now.hour * 60 + now.minute;

    return RoundedContainer(
      padding: const EdgeInsets.all(14),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Expanded(
                child: StyledText(
                  "Fixed Study Schedule (Mandatory)",
                  fontSize: 14,
                  fontWeight: FontWeight.bold,
                ),
              ),
              FilledButton.tonalIcon(
                style: FilledButton.styleFrom(
                  visualDensity: VisualDensity.compact,
                ),
                icon: const Icon(FluentIcons.add_20_filled, size: 16),
                label: const Text("Add"),
                onPressed: schedules.length >= 12
                    ? null
                    : () => _openAddSheet(context, ref),
              ),
            ],
          ),
          const SizedBox(height: 4),
          const StyledText(
            "5 min before start, Mindful prompts you to pick Online (Normal or Pomodoro) or Offline Vault. No reply in 10 min auto-starts Offline Vault. Play Store stays blocked.",
            fontSize: 11,
            isSubtitle: true,
          ),
          if (schedules.isEmpty) ...[
            const SizedBox(height: 10),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
              decoration: BoxDecoration(
                color: cs.surfaceContainerHighest.withAlpha(90),
                borderRadius: BorderRadius.circular(12),
              ),
              child: const StyledText(
                "No fixed study windows yet. Tap Add to schedule a mandatory study block.",
                fontSize: 11.5,
                isSubtitle: true,
              ),
            ),
          ] else ...[
            const SizedBox(height: 10),
            ...schedules.map((w) {
              final activeMins =
                  w.remainingMinutesAt(isoDay, prevIsoDay, minuteOfDay);
              final isLive = activeMins > 0;
              return Container(
                margin: const EdgeInsets.only(bottom: 8),
                padding:
                    const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                decoration: BoxDecoration(
                  color: isLive
                      ? cs.primaryContainer.withAlpha(130)
                      : cs.surfaceContainerHighest.withAlpha(90),
                  borderRadius: BorderRadius.circular(14),
                  border: isLive
                      ? Border.all(color: cs.primary, width: 1.2)
                      : null,
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Icon(
                          w.usePomodoro
                              ? FluentIcons.clock_alarm_20_filled
                              : FluentIcons.target_20_filled,
                          size: 18,
                          color: w.usePomodoro ? Colors.deepOrange : cs.primary,
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Row(
                                children: [
                                  Flexible(
                                    child: StyledText(
                                      w.label,
                                      fontSize: 13,
                                      fontWeight: FontWeight.bold,
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                    ),
                                  ),
                                  if (isLive) ...[
                                    const SizedBox(width: 6),
                                    Container(
                                      padding: const EdgeInsets.symmetric(
                                        horizontal: 6,
                                        vertical: 1,
                                      ),
                                      decoration: BoxDecoration(
                                        color: cs.primary,
                                        borderRadius: BorderRadius.circular(8),
                                      ),
                                      child: Text(
                                        "LIVE • ${activeMins}m",
                                        style: TextStyle(
                                          fontSize: 9.5,
                                          fontWeight: FontWeight.w800,
                                          color: cs.onPrimary,
                                        ),
                                      ),
                                    ),
                                  ],
                                ],
                              ),
                              const SizedBox(height: 2),
                              StyledText(
                                "${_fmtTod(w.startTod)} – ${_fmtTod(w.endTod)} • ${_fmtDays(w.daysOfWeek)}",
                                fontSize: 11,
                                isSubtitle: true,
                              ),
                            ],
                          ),
                        ),
                        Switch(
                          value: w.isEnabled,
                          onChanged: (val) async {
                            if (!val &&
                                !await _canRelaxUnderInvincibleMode(
                                    context, ref)) {
                              return;
                            }
                            final latest = ref.read(studyConfigProvider);
                            await notifier.update(
                              latest.copyWith(
                                studySchedules: latest.studySchedules
                                    .map((e) => e.id == w.id
                                        ? e.copyWith(isEnabled: val)
                                        : e)
                                    .toList(),
                              ),
                            );
                          },
                        ),
                        IconButton(
                          visualDensity: VisualDensity.compact,
                          tooltip: "Remove schedule",
                          icon: const Icon(FluentIcons.dismiss_16_regular,
                              size: 16),
                          onPressed: () async {
                            if (w.isEnabled &&
                                !await _canRelaxUnderInvincibleMode(
                                    context, ref)) {
                              return;
                            }
                            final latest = ref.read(studyConfigProvider);
                            await notifier.update(
                              latest.copyWith(
                                studySchedules: latest.studySchedules
                                    .where((e) => e.id != w.id)
                                    .toList(),
                              ),
                            );
                          },
                        ),
                      ],
                    ),
                    const SizedBox(height: 4),
                    Wrap(
                      spacing: 6,
                      runSpacing: 4,
                      children: [
                        ChoiceChip(
                          visualDensity: VisualDensity.compact,
                          label: const Text("Normal Focus",
                              style: TextStyle(fontSize: 10.5)),
                          selected: !w.usePomodoro,
                          onSelected: (on) async {
                            if (!on) return;
                            final latest = ref.read(studyConfigProvider);
                            await notifier.update(
                              latest.copyWith(
                                studySchedules: latest.studySchedules
                                    .map((e) => e.id == w.id
                                        ? e.copyWith(usePomodoro: false)
                                        : e)
                                    .toList(),
                              ),
                            );
                          },
                        ),
                        ChoiceChip(
                          visualDensity: VisualDensity.compact,
                          label: const Text("Pomodoro",
                              style: TextStyle(fontSize: 10.5)),
                          selected: w.usePomodoro,
                          onSelected: (on) async {
                            if (!on) return;
                            final latest = ref.read(studyConfigProvider);
                            await notifier.update(
                              latest.copyWith(
                                studySchedules: latest.studySchedules
                                    .map((e) => e.id == w.id
                                        ? e.copyWith(usePomodoro: true)
                                        : e)
                                    .toList(),
                              ),
                            );
                          },
                        ),
                        if (isLive)
                          ActionChip(
                            visualDensity: VisualDensity.compact,
                            avatar: const Icon(FluentIcons.play_16_filled,
                                size: 13),
                            label: const Text("Choose Mode",
                                style: TextStyle(fontSize: 10.5)),
                            onPressed: () => Navigator.of(context)
                                .pushNamed(AppRoutes.mandatorySchedulePromptPath),
                          ),
                      ],
                    ),
                  ],
                ),
              );
            }),
          ],
        ],
      ),
    );
  }
}

class _AddStudyScheduleSheet extends StatefulWidget {
  const _AddStudyScheduleSheet();

  @override
  State<_AddStudyScheduleSheet> createState() => _AddStudyScheduleSheetState();
}

class _AddStudyScheduleSheetState extends State<_AddStudyScheduleSheet> {
  final _labelController = TextEditingController(text: 'Deep Study');
  int _startTod = 17 * 60;
  int _endTod = 18 * 60 + 30;
  bool _usePomodoro = false;
  final Set<int> _days = {1, 2, 3, 4, 5, 6, 7};

  static const List<String> _dayLabels = [
    'Mon',
    'Tue',
    'Wed',
    'Thu',
    'Fri',
    'Sat',
    'Sun',
  ];

  @override
  void dispose() {
    _labelController.dispose();
    super.dispose();
  }

  String _fmtTod(int tod) {
    final h = (tod ~/ 60).toString().padLeft(2, '0');
    final m = (tod % 60).toString().padLeft(2, '0');
    return '$h:$m';
  }

  Future<void> _pick(bool isStart) async {
    final cur = isStart ? _startTod : _endTod;
    final picked = await showTimePicker(
      context: context,
      initialTime: TimeOfDay(hour: cur ~/ 60, minute: cur % 60),
    );
    if (picked == null || !mounted) return;
    setState(() {
      final tod = picked.hour * 60 + picked.minute;
      if (isStart) {
        _startTod = tod;
      } else {
        _endTod = tod;
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final bottomInset = MediaQuery.of(context).viewInsets.bottom;
    final valid = _startTod != _endTod && _days.isNotEmpty;

    return Padding(
      padding: EdgeInsets.fromLTRB(16, 4, 16, 18 + bottomInset),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          const StyledText(
            "New Fixed Study Window",
            fontSize: 17,
            fontWeight: FontWeight.bold,
          ),
          const SizedBox(height: 4),
          const StyledText(
            "5 min before start, you'll get a confirmation alert & screen to pick Online or Offline Vault.",
            fontSize: 12,
            isSubtitle: true,
          ),
          const SizedBox(height: 12),
          TextField(
            controller: _labelController,
            textInputAction: TextInputAction.done,
            decoration: const InputDecoration(
              labelText: "Block name",
              hintText: "e.g. Evening Maths, JLPT N4",
              border: OutlineInputBorder(),
              isDense: true,
            ),
          ),
          const SizedBox(height: 12),
          SegmentedButton<bool>(
            segments: const [
              ButtonSegment(
                value: false,
                icon: Icon(FluentIcons.timer_20_regular, size: 16),
                label: Text("Normal Focus"),
              ),
              ButtonSegment(
                value: true,
                icon: Icon(FluentIcons.clock_alarm_20_regular, size: 16),
                label: Text("Pomodoro"),
              ),
            ],
            selected: {_usePomodoro},
            onSelectionChanged: (sel) => setState(() => _usePomodoro = sel.first),
          ),
          const SizedBox(height: 4),
          const StyledText(
            "Default Online style when the confirmation screen opens (you can still switch between Online Focus, Pomodoro, or Offline Vault).",
            fontSize: 11,
            isSubtitle: true,
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: OutlinedButton.icon(
                  icon: const Icon(FluentIcons.clock_20_regular, size: 16),
                  label: Text("Start: ${_fmtTod(_startTod)}"),
                  onPressed: () => _pick(true),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: OutlinedButton.icon(
                  icon: const Icon(FluentIcons.clock_20_filled, size: 16),
                  label: Text("End: ${_fmtTod(_endTod)}"),
                  onPressed: () => _pick(false),
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 6,
            runSpacing: 4,
            children: List.generate(7, (i) {
              final day = i + 1;
              final selected = _days.contains(day);
              return FilterChip(
                visualDensity: VisualDensity.compact,
                label: Text(_dayLabels[i], style: const TextStyle(fontSize: 11)),
                selected: selected,
                onSelected: (on) {
                  setState(() {
                    if (on) {
                      _days.add(day);
                    } else if (_days.length > 1) {
                      _days.remove(day);
                    }
                  });
                },
              );
            }),
          ),
          const SizedBox(height: 16),
          FilledButton.icon(
            icon: const Icon(FluentIcons.checkmark_circle_20_filled),
            label: const Text("Save Mandatory Schedule"),
            onPressed: !valid
                ? null
                : () {
                    final sortedDays = _days.toList()..sort();
                    final label = _labelController.text.trim();
                    Navigator.of(context).pop(
                      StudyScheduleWindow(
                        id: DateTime.now().microsecondsSinceEpoch.toString(),
                        label: label.isEmpty ? 'Study Block' : label,
                        startTod: _startTod,
                        endTod: _endTod,
                        mode: StudyScheduleWindow.modeFocus,
                        usePomodoro: _usePomodoro,
                        daysOfWeek: sortedDays,
                        isEnabled: true,
                      ),
                    );
                  },
          ),
        ],
      ),
    );
  }
}
