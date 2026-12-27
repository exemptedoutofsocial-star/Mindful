import 'dart:async';

import 'package:fluentui_system_icons/fluentui_system_icons.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/config/navigation/app_routes.dart';
import 'package:mindful/core/extensions/ext_build_context.dart';
import 'package:mindful/core/services/method_channel_service.dart';
import 'package:mindful/providers/focus/focus_mode_provider.dart';
import 'package:mindful/providers/study/study_providers.dart';
import 'package:mindful/ui/common/rounded_container.dart';
import 'package:mindful/ui/common/styled_text.dart';

/// Pre-session & live confirmation screen for fixed mandatory study windows.
/// Lets the user choose **Online** (Normal Focus or Pomodoro) or **Offline Vault**
/// before the mandatory session begins, with notification blocking visible right here.
class MandatorySchedulePromptScreen extends ConsumerStatefulWidget {
  const MandatorySchedulePromptScreen({super.key});

  /// Tracks an upcoming (pre-start) alert dismissed for its current occurrence
  /// so the heads-up dialog does not repeatedly pop before the actual start minute.
  static String? dismissedUpcomingKey;

  @override
  ConsumerState<MandatorySchedulePromptScreen> createState() =>
      _MandatorySchedulePromptScreenState();
}

class _MandatorySchedulePromptScreenState
    extends ConsumerState<MandatorySchedulePromptScreen> {
  bool _loading = true;
  bool _starting = false;
  bool _isActive = false;
  bool _isUpcoming = false;
  String _id = '';
  String _label = 'Study Block';
  int _startTod = 0;
  int _endTod = 0;
  int _startMs = 0;
  int _endMs = 0;
  int _fallbackMs = 0;
  int _remainingSeconds = 0;
  int _startsInMinutes = 0;
  int _autoOfflineInSeconds = 600;
  bool _usePomodoro = false;
  Timer? _autoOfflineTimer;

  @override
  void initState() {
    super.initState();
    _loadSchedule();
  }

  @override
  void dispose() {
    _autoOfflineTimer?.cancel();
    super.dispose();
  }

  String _fmtTod(int tod) {
    final h = (tod ~/ 60).toString().padLeft(2, '0');
    final m = (tod % 60).toString().padLeft(2, '0');
    return '$h:$m';
  }

  String _fmtCountdown(int secs) {
    final safe = secs.clamp(0, 3600);
    final m = (safe ~/ 60).toString().padLeft(2, '0');
    final s = (safe % 60).toString().padLeft(2, '0');
    return '$m:$s';
  }

  // Recalculate from the dated occurrence so sleep and delayed frames cannot
  // extend the countdown or start an expired window.
  void _updateClock(int now) {
    _isActive = now >= _startMs && now < _endMs;
    _isUpcoming = now < _startMs;
    _remainingSeconds = ((_endMs - now) / 1000).ceil();
    _startsInMinutes = ((_startMs - now) / 60000).ceil();
    _autoOfflineInSeconds = ((_fallbackMs - now) / 1000).ceil();
  }

  void _tick(Timer timer) {
    if (!mounted || _starting) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now >= _endMs || (_isUpcoming && now >= _startMs)) {
      timer.cancel();
      _loadSchedule();
      return;
    }
    setState(() => _updateClock(now));
    if (_isActive && _autoOfflineInSeconds <= 0) {
      timer.cancel();
      _startOffline();
    }
  }

  Future<void> _loadSchedule() async {
    _autoOfflineTimer?.cancel();
    final info =
        await MethodChannelService.instance.getActiveMandatoryStudySchedule();
    if (!mounted) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    final end = (info['endEpochMs'] as num?)?.toInt() ?? 0;
    if (end <= now) {
      setState(() {
        _isActive = false;
        _loading = true;
      });
      // Let PopScope observe the unlocked state before dismissing the route.
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted || ModalRoute.of(context)?.isCurrent != true) return;
        final navigator = Navigator.of(context);
        if (navigator.canPop()) {
          navigator.maybePop();
        } else {
          navigator.pushReplacementNamed(AppRoutes.homePath);
        }
      });
      return;
    }
    setState(() {
      _loading = false;
      _id = info['id'] as String? ?? '';
      _label = info['label'] as String? ?? 'Study Block';
      _startTod = (info['startTod'] as num?)?.toInt() ?? 0;
      _endTod = (info['endTod'] as num?)?.toInt() ?? 0;
      _startMs = (info['startEpochMs'] as num).toInt();
      _endMs = end;
      _fallbackMs = (info['fallbackEpochMs'] as num).toInt();
      _updateClock(now);
      _usePomodoro = info['usePomodoro'] as bool? ?? false;
    });
    _autoOfflineTimer = Timer.periodic(const Duration(seconds: 1), _tick);
  }

  Future<void> _startOnline() async {
    if (_starting || _loading) return;
    setState(() => _starting = true);
    try {
      final focus = ref.read(focusModeProvider.notifier);
      await focus.ready;
      if (!mounted) return;
      final existing = ref.read(focusModeProvider).activeSession.value;
      if (existing != null) {
        Navigator.of(context).pushReplacementNamed(AppRoutes.activeSessionPath);
        return;
      }
      final offline =
          await MethodChannelService.instance.getOfflineLearningStatus();
      if (!mounted) return;
      if (offline['isActive'] == true) {
        await MethodChannelService.instance.openBlackoutLauncher(mode: 'offline');
        return;
      }

      final latest =
          await MethodChannelService.instance.getActiveMandatoryStudySchedule();
      if (!mounted) return;
      if (latest['id'] != _id || latest['startEpochMs'] != _startMs ||
          latest['endEpochMs'] != _endMs) {
        await _loadSchedule();
        return;
      }
      _updateClock(DateTime.now().millisecondsSinceEpoch);
      if (_remainingSeconds <= 0) {
        await _loadSchedule();
        return;
      }
      if (_usePomodoro && _remainingSeconds >= 60) {
        final targetMins = (_remainingSeconds ~/ 60).clamp(1, 720);
        final started = await ref.read(pomodoroProvider.notifier).start(
              focus: focus,
              targetTotalMinutes: targetMins,
            );
        if (!mounted) return;
        if (started) {
          MandatorySchedulePromptScreen.dismissedUpcomingKey = null;
          Navigator.of(context).pushReplacementNamed(
            AppRoutes.studyPath,
            arguments: {'tab': '0'},
          );
          return;
        }
        context.showSnackAlert("Could not start Pomodoro. Starting normal Focus.");
      }

      _updateClock(DateTime.now().millisecondsSinceEpoch);
      if (_remainingSeconds <= 0) {
        await _loadSchedule();
        return;
      }
      final started = await focus.startNewSession(durationSecs: _remainingSeconds);
      if (!mounted) return;
      if (!started) {
        context.showSnackAlert("Another session is active. Refreshing the schedule.");
        await _loadSchedule();
        return;
      }
      MandatorySchedulePromptScreen.dismissedUpcomingKey = null;
      Navigator.of(context).pushReplacementNamed(AppRoutes.activeSessionPath);
    } finally {
      if (mounted) setState(() => _starting = false);
    }
  }

  Future<void> _startOffline() async {
    if (_starting || _loading) return;
    setState(() => _starting = true);
    try {
      final cfg = ref.read(studyConfigProvider);
      final mins = (_remainingSeconds / 60).ceil().clamp(1, 720);
      final res = await MethodChannelService.instance.startOfflineLearningLockout(
        durationMinutes: mins,
        allowlist: cfg.offlineLearningAllowlist,
        subject: cfg.activeSubjectTag,
        scheduleId: _id,
        scheduleStartMs: _startMs,
      );
      if (!mounted) return;
      if (res['error'] == 'SCHEDULE_CHANGED') {
        await _loadSchedule();
        return;
      }
      if (res['error'] == 'FOCUS_ACTIVE') {
        Navigator.of(context).pushReplacementNamed(AppRoutes.activeSessionPath);
        return;
      }
      MandatorySchedulePromptScreen.dismissedUpcomingKey = null;
      Navigator.of(context).pushReplacementNamed(
        AppRoutes.studyPath,
        arguments: {'tab': '1'},
      );
    } finally {
      if (mounted) setState(() => _starting = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final cfg = ref.watch(studyConfigProvider);
    final pomo = ref.watch(pomodoroProvider);
    final remainingMins = (_remainingSeconds / 60).ceil().clamp(1, 1500);
    final fittedPomo = pomo.fitForWindowMinutes(_remainingSeconds ~/ 60);
    final onlineNotifBlocked = _usePomodoro
        ? cfg.blockNotificationShadeInPomodoro
        : cfg.blockNotificationShadeInFocus;

    return PopScope(
      canPop: !_isActive,
      child: Scaffold(
        body: SafeArea(
          child: _loading
              ? const Center(child: CircularProgressIndicator())
              : SingleChildScrollView(
                  padding: const EdgeInsets.fromLTRB(20, 28, 20, 28),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      // Status badge
                      Align(
                        alignment: Alignment.centerLeft,
                        child: Container(
                          padding: const EdgeInsets.symmetric(
                            horizontal: 12,
                            vertical: 5,
                          ),
                          decoration: BoxDecoration(
                            color: _isActive
                                ? cs.primaryContainer
                                : Colors.amber.withAlpha(45),
                            borderRadius: BorderRadius.circular(20),
                          ),
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Icon(
                                _isActive
                                    ? FluentIcons.shield_lock_20_filled
                                    : FluentIcons.alert_20_filled,
                                size: 15,
                                color: _isActive ? cs.primary : Colors.amber.shade800,
                              ),
                              const SizedBox(width: 6),
                              Text(
                                _isActive
                                    ? "MANDATORY • ${remainingMins}m LEFT"
                                    : "STARTS IN ${_startsInMinutes}m",
                                style: TextStyle(
                                  fontSize: 11.5,
                                  fontWeight: FontWeight.w800,
                                  letterSpacing: 0.4,
                                  color: _isActive
                                      ? cs.primary
                                      : Colors.amber.shade900,
                                ),
                              ),
                            ],
                          ),
                        ),
                      ),
                      const SizedBox(height: 14),
                      StyledText(
                        _label,
                        fontSize: 26,
                        fontWeight: FontWeight.w800,
                      ),
                      const SizedBox(height: 4),
                      StyledText(
                        "${_fmtTod(_startTod)} – ${_fmtTod(_endTod)}  •  Choose how to complete this block",
                        fontSize: 13,
                        isSubtitle: true,
                      ),
                      const SizedBox(height: 18),

                      // Subject quick-picker
                      RoundedContainer(
                        padding: const EdgeInsets.all(14),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            const StyledText(
                              "Subject tag",
                              fontSize: 12,
                              fontWeight: FontWeight.w700,
                            ),
                            const SizedBox(height: 8),
                            Wrap(
                              spacing: 6,
                              runSpacing: 6,
                              children: cfg.availableSubjects.map((subj) {
                                final selected = cfg.activeSubjectTag == subj;
                                return ChoiceChip(
                                  visualDensity: VisualDensity.compact,
                                  label: Text(subj, style: const TextStyle(fontSize: 12)),
                                  selected: selected,
                                  onSelected: (_) => ref
                                      .read(studyConfigProvider.notifier)
                                      .update(cfg.copyWith(activeSubjectTag: subj)),
                                );
                              }).toList(),
                            ),
                          ],
                        ),
                      ),
                      const SizedBox(height: 14),

                      // Online Focus Card
                      RoundedContainer(
                        padding: const EdgeInsets.all(16),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            Row(
                              children: [
                                Icon(
                                  FluentIcons.target_20_filled,
                                  color: cs.primary,
                                  size: 22,
                                ),
                                const SizedBox(width: 10),
                                const Expanded(
                                  child: StyledText(
                                    "Online Session",
                                    fontSize: 16,
                                    fontWeight: FontWeight.bold,
                                  ),
                                ),
                              ],
                            ),
                            const SizedBox(height: 6),
                            StyledText(
                              _usePomodoro
                                  ? "Runs ${fittedPomo.totalRounds} × ${fittedPomo.workMinutes}m work (${fittedPomo.breakMinutes}m breaks) inside your window. Only completed work rounds count."
                                  : "Runs a continuous $remainingMins min Focus session with your blocked apps, DND, breaks, and logging.",
                              fontSize: 12,
                              isSubtitle: true,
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
                              onSelectionChanged: _starting
                                  ? null
                                  : (sel) =>
                                      setState(() => _usePomodoro = sel.first),
                            ),
                            const SizedBox(height: 10),
                            SwitchListTile(
                              contentPadding: EdgeInsets.zero,
                              dense: true,
                              title: Text(
                                _usePomodoro
                                    ? "Block notifications & shade (Pomodoro)"
                                    : "Block notifications & shade (Online Focus)",
                                style: const TextStyle(
                                  fontSize: 12.5,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                              subtitle: const Text(
                                "Auto-closes shade & silences distracting alerts. Calls, alarms & Spotify stay allowed.",
                                style: TextStyle(fontSize: 11),
                              ),
                              value: onlineNotifBlocked,
                              onChanged: (val) {
                                final latest = ref.read(studyConfigProvider);
                                if (!val && _isActive) {
                                  context.showSnackAlert(
                                    "Cannot disable notification blocking during an active mandatory block.",
                                  );
                                  return;
                                }
                                ref.read(studyConfigProvider.notifier).update(
                                      _usePomodoro
                                          ? latest.copyWith(
                                              blockNotificationShadeInPomodoro:
                                                  val,
                                            )
                                          : latest.copyWith(
                                              blockNotificationShadeInFocus: val,
                                            ),
                                    );
                              },
                            ),
                            const SizedBox(height: 8),
                            FilledButton.icon(
                              onPressed: _starting ? null : _startOnline,
                              icon: const Icon(FluentIcons.play_20_filled),
                              label: Text(
                                _usePomodoro
                                    ? "Start Online Pomodoro"
                                    : "Start Online Focus",
                              ),
                            ),
                          ],
                        ),
                      ),
                      const SizedBox(height: 14),

                      // Offline Vault Card
                      RoundedContainer(
                        padding: const EdgeInsets.all(16),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            const Row(
                              children: [
                                Icon(
                                  FluentIcons.lock_closed_20_filled,
                                  color: Colors.teal,
                                  size: 22,
                                ),
                                SizedBox(width: 10),
                                Expanded(
                                  child: StyledText(
                                    "Offline Vault",
                                    fontSize: 16,
                                    fontWeight: FontWeight.bold,
                                  ),
                                ),
                              ],
                            ),
                            const SizedBox(height: 6),
                            StyledText(
                              "Locks distracting apps behind Blackout Launcher for $remainingMins min. ${cfg.offlineLearningAllowlist.length} allowlisted study apps stay accessible.",
                              fontSize: 12,
                              isSubtitle: true,
                            ),
                            const SizedBox(height: 12),
                            FilledButton.tonalIcon(
                              onPressed: _starting ? null : _startOffline,
                              icon: const Icon(FluentIcons.shield_lock_20_filled),
                              label: const Text("Start Offline Vault"),
                            ),
                          ],
                        ),
                      ),

                      if (_isUpcoming && !_isActive) ...[
                        const SizedBox(height: 12),
                        TextButton(
                          onPressed: _starting
                              ? null
                              : () {
                                  MandatorySchedulePromptScreen
                                          .dismissedUpcomingKey =
                                      '$_id:$_startMs';
                                  Navigator.of(context).maybePop();
                                },
                          child: Text(
                            "Wait until ${_fmtTod(_startTod)}",
                          ),
                        ),
                      ] else ...[
                        const SizedBox(height: 12),
                        StyledText(
                          "Mandatory block — auto-starts Offline Vault in ${_fmtCountdown(_autoOfflineInSeconds)} if no choice is made. Play Store is locked.",
                          fontSize: 11.5,
                          isSubtitle: true,
                          textAlign: TextAlign.center,
                        ),
                      ],
                    ],
                  ),
                ),
        ),
      ),
    );
  }
}
