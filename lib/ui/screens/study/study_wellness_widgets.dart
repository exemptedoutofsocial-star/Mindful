import 'dart:async';

import 'package:fluentui_system_icons/fluentui_system_icons.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mindful/core/extensions/ext_build_context.dart';
import 'package:mindful/models/study_models.dart';
import 'package:mindful/providers/study/study_providers.dart';
import 'package:mindful/ui/common/rounded_container.dart';
import 'package:mindful/ui/common/styled_text.dart';

/// Top summary card showing Level/XP, compassionate Streak with weekly grace days,
/// adjustable Daily Goal, and a healthy "Done for today" boundary toggle.
class StudyProgressBannerCard extends ConsumerWidget {
  const StudyProgressBannerCard({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final progress = ref.watch(studyProgressProvider);
    final notifier = ref.read(studyProgressProvider.notifier);
    final theme = Theme.of(context);
    final todayKey = StudyProgress.dateKeyOf(DateTime.now());
    final doneToday = progress.countForDate(todayKey);
    final goalRatio = (doneToday / progress.dailyTodoGoal).clamp(0.0, 1.0);
    final isDoneForToday = progress.doneForTodayDateKey == todayKey;

    return RoundedContainer(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    StyledText(
                      "Level ${progress.level}  •  ${progress.xpTotal} XP",
                      fontSize: 16,
                      fontWeight: FontWeight.bold,
                    ),
                    const SizedBox(height: 2),
                    StyledText(
                      "${100 - progress.xpIntoLevel} XP to Level ${progress.level + 1} (never loses XP)",
                      fontSize: 11,
                      isSubtitle: true,
                    ),
                  ],
                ),
              ),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                decoration: BoxDecoration(
                  color: theme.colorScheme.primaryContainer,
                  borderRadius: BorderRadius.circular(14),
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    const Icon(FluentIcons.sparkle_20_filled, size: 14),
                    const SizedBox(width: 4),
                    StyledText(
                      "${progress.streakCurrent}d streak",
                      fontSize: 12,
                      fontWeight: FontWeight.bold,
                    ),
                  ],
                ),
              ),
            ],
          ),
          const SizedBox(height: 10),
          ClipRRect(
            borderRadius: BorderRadius.circular(8),
            child: LinearProgressIndicator(
              value: progress.xpIntoLevel / 100.0,
              minHeight: 7,
            ),
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: StyledText(
                  "Daily goal: $doneToday/${progress.dailyTodoGoal} tasks • Best: ${progress.streakLongest}d • ${progress.streakGraceDaysLeft} rest ${progress.streakGraceDaysLeft == 1 ? 'day' : 'days'} left this week",
                  fontSize: 12,
                  isSubtitle: true,
                ),
              ),
              IconButton(
                visualDensity: VisualDensity.compact,
                tooltip: "Lower daily goal",
                icon: const Icon(FluentIcons.subtract_circle_20_regular, size: 20),
                onPressed: progress.dailyTodoGoal <= 1
                    ? null
                    : () => notifier.setDailyGoal(progress.dailyTodoGoal - 1),
              ),
              IconButton(
                visualDensity: VisualDensity.compact,
                tooltip: "Raise daily goal",
                icon: const Icon(FluentIcons.add_circle_20_regular, size: 20),
                onPressed: progress.dailyTodoGoal >= 12
                    ? null
                    : () => notifier.setDailyGoal(progress.dailyTodoGoal + 1),
              ),
            ],
          ),
          const SizedBox(height: 6),
          ClipRRect(
            borderRadius: BorderRadius.circular(8),
            child: LinearProgressIndicator(
              value: goalRatio,
              minHeight: 6,
              color: isDoneForToday ? Colors.teal : theme.colorScheme.secondary,
              backgroundColor: theme.colorScheme.surfaceContainerHighest,
            ),
          ),
          const SizedBox(height: 10),
          Align(
            alignment: Alignment.centerRight,
            child: isDoneForToday
                ? FilledButton.tonalIcon(
                    icon: const Icon(FluentIcons.weather_moon_20_filled, size: 16),
                    label: const Text("Done for today — rest earned"),
                    onPressed: () => notifier.markDoneForToday(),
                  )
                : OutlinedButton.icon(
                    icon: const Icon(FluentIcons.checkmark_circle_20_regular, size: 16),
                    label: const Text("Mark done for today (+10 XP)"),
                    onPressed: () async {
                      await notifier.markDoneForToday();
                      if (context.mounted) {
                        context.showSnackAlert(
                          "Enough for today. You are allowed to stop and rest.",
                        );
                      }
                    },
                  ),
          ),
        ],
      ),
    );
  }
}

/// Subject / Focus Area manager & total time studied summary.
/// Supports adding/removing custom subjects and shows per-subject + overall total time.
class SubjectFocusSummaryCard extends ConsumerStatefulWidget {
  const SubjectFocusSummaryCard({super.key, this.compact = false});

  final bool compact;

  @override
  ConsumerState<SubjectFocusSummaryCard> createState() =>
      _SubjectFocusSummaryCardState();
}

class _SubjectFocusSummaryCardState
    extends ConsumerState<SubjectFocusSummaryCard> {
  final _addController = TextEditingController();
  bool _showQuickAdd = false;

  @override
  void dispose() {
    _addController.dispose();
    super.dispose();
  }

  Future<void> _addSubject() async {
    final text = _addController.text.trim();
    if (text.isEmpty) return;
    final saved = await ref.read(studyConfigProvider.notifier).addSubject(text);
    if (!mounted) return;
    if (saved) {
      _addController.clear();
      setState(() => _showQuickAdd = false);
    } else {
      context.showSnackAlert("Could not add subject (max 20 subjects).");
    }
  }

  @override
  Widget build(BuildContext context) {
    final cfg = ref.watch(studyConfigProvider);
    final subjectMins =
        ref.watch(studyProgressProvider.select((v) => v.subjectFocusMinutes));
    final totalMins = ref.watch(
      studyProgressProvider.select((v) => v.totalSubjectFocusMinutes),
    );
    final cfgNotifier = ref.read(studyConfigProvider.notifier);
    final theme = Theme.of(context);
    final subjects = cfg.availableSubjects;
    final maxSubjectMins = subjectMins.values.fold<int>(
      1,
      (prev, val) => val > prev ? val : prev,
    );
    final archivedSubjects = subjectMins.entries
        .where((e) =>
            e.value > 0 &&
            !subjects.any((s) => s.toLowerCase() == e.key.toLowerCase()))
        .toList();

    return RoundedContainer(
      padding: const EdgeInsets.all(14),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: StyledText(
                  widget.compact ? "Focus Subject" : "Study Subjects & Time",
                  fontSize: 14,
                  fontWeight: FontWeight.bold,
                ),
              ),
              Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                decoration: BoxDecoration(
                  color: theme.colorScheme.primaryContainer,
                  borderRadius: BorderRadius.circular(12),
                ),
                child: StyledText(
                  "Total: ${StudyProgress.formatMinutes(totalMins)}",
                  fontSize: 11,
                  fontWeight: FontWeight.bold,
                ),
              ),
              if (widget.compact)
                IconButton(
                  tooltip: "Add subject",
                  visualDensity: VisualDensity.compact,
                  icon: Icon(
                    _showQuickAdd
                        ? FluentIcons.dismiss_20_regular
                        : FluentIcons.add_circle_20_regular,
                    size: 18,
                  ),
                  onPressed: () =>
                      setState(() => _showQuickAdd = !_showQuickAdd),
                ),
            ],
          ),
          const SizedBox(height: 4),
          StyledText(
            widget.compact
                ? "Picked before each session so your study time lands in Statistics."
                : "Total time studied across Focus, Pomodoro & Offline sessions.",
            fontSize: 11,
            isSubtitle: true,
          ),
          const SizedBox(height: 10),
          if (widget.compact) ...[
            Wrap(
              spacing: 8,
              runSpacing: 6,
              children: subjects.map((tag) {
                final mins = subjectMins[tag] ?? 0;
                final selected = cfg.activeSubjectTag == tag;
                return ChoiceChip(
                  label: Text(
                    mins > 0
                        ? "$tag • ${StudyProgress.formatMinutes(mins)}"
                        : tag,
                    style: const TextStyle(fontSize: 12),
                  ),
                  selected: selected,
                  onSelected: (_) =>
                      cfgNotifier.update(cfg.copyWith(activeSubjectTag: tag)),
                );
              }).toList(),
            ),
            if (_showQuickAdd) ...[
              const SizedBox(height: 10),
              Row(
                children: [
                  Expanded(
                    child: TextField(
                      controller: _addController,
                      textInputAction: TextInputAction.done,
                      onSubmitted: (_) => _addSubject(),
                      decoration: const InputDecoration(
                        hintText: "New subject (e.g. Physics, Kanji)",
                        border: OutlineInputBorder(),
                        isDense: true,
                      ),
                    ),
                  ),
                  const SizedBox(width: 8),
                  FilledButton.tonal(
                    onPressed: _addSubject,
                    child: const Text("Add"),
                  ),
                ],
              ),
            ],
          ] else ...[
            ...subjects.map((tag) {
              final mins = subjectMins[tag] ?? 0;
              final selected = cfg.activeSubjectTag == tag;
              final ratio = mins <= 0 ? 0.0 : (mins / maxSubjectMins).clamp(0.05, 1.0);
              return InkWell(
                borderRadius: BorderRadius.circular(12),
                onTap: () =>
                    cfgNotifier.update(cfg.copyWith(activeSubjectTag: tag)),
                child: Container(
                  margin: const EdgeInsets.only(bottom: 8),
                  padding:
                      const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                  decoration: BoxDecoration(
                    color: selected
                        ? theme.colorScheme.primaryContainer.withAlpha(110)
                        : theme.colorScheme.surfaceContainerHighest.withAlpha(90),
                    borderRadius: BorderRadius.circular(12),
                    border: selected
                        ? Border.all(
                            color: theme.colorScheme.primary,
                            width: 1.2,
                          )
                        : null,
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Icon(
                            selected
                                ? FluentIcons.checkmark_circle_20_filled
                                : FluentIcons.circle_20_regular,
                            size: 16,
                            color: selected ? theme.colorScheme.primary : null,
                          ),
                          const SizedBox(width: 8),
                          Expanded(
                            child: StyledText(
                              tag,
                              fontSize: 13,
                              fontWeight:
                                  selected ? FontWeight.bold : FontWeight.w500,
                            ),
                          ),
                          StyledText(
                            StudyProgress.formatMinutes(mins),
                            fontSize: 12,
                            fontWeight: FontWeight.bold,
                          ),
                          if (subjects.length > 1) ...[
                            const SizedBox(width: 4),
                            IconButton(
                              tooltip: "Remove subject",
                              visualDensity: VisualDensity.compact,
                              padding: EdgeInsets.zero,
                              constraints: const BoxConstraints(
                                minWidth: 28,
                                minHeight: 28,
                              ),
                              icon: const Icon(
                                FluentIcons.dismiss_16_regular,
                                size: 16,
                              ),
                              onPressed: () => cfgNotifier.removeSubject(tag),
                            ),
                          ],
                        ],
                      ),
                      const SizedBox(height: 6),
                      ClipRRect(
                        borderRadius: BorderRadius.circular(6),
                        child: LinearProgressIndicator(
                          value: ratio,
                          minHeight: 5,
                          backgroundColor:
                              theme.colorScheme.surfaceContainerHighest,
                        ),
                      ),
                    ],
                  ),
                ),
              );
            }),
            if (archivedSubjects.isNotEmpty) ...[
              const SizedBox(height: 4),
              ...archivedSubjects.map((entry) => Padding(
                    padding: const EdgeInsets.only(bottom: 4, left: 4, right: 4),
                    child: Row(
                      children: [
                        Expanded(
                          child: StyledText(
                            "${entry.key} (removed)",
                            fontSize: 11,
                            isSubtitle: true,
                          ),
                        ),
                        StyledText(
                          StudyProgress.formatMinutes(entry.value),
                          fontSize: 11,
                          isSubtitle: true,
                        ),
                      ],
                    ),
                  )),
            ],
            const SizedBox(height: 8),
            Row(
              children: [
                Expanded(
                  child: TextField(
                    controller: _addController,
                    textInputAction: TextInputAction.done,
                    onSubmitted: (_) => _addSubject(),
                    decoration: const InputDecoration(
                      hintText: "Add subject (e.g. Physics, Kanji)...",
                      border: OutlineInputBorder(),
                      isDense: true,
                    ),
                  ),
                ),
                const SizedBox(width: 8),
                FilledButton.tonalIcon(
                  icon: const Icon(FluentIcons.add_20_filled, size: 16),
                  label: const Text("Add"),
                  onPressed: _addSubject,
                ),
              ],
            ),
            Builder(builder: (context) {
              final suggestions = StudyProgress.quickSubjectSuggestions
                  .where((s) => !subjects
                      .any((cur) => cur.toLowerCase() == s.toLowerCase()))
                  .toList();
              if (suggestions.isEmpty) return const SizedBox.shrink();
              return Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Wrap(
                  spacing: 6,
                  runSpacing: 4,
                  children: suggestions
                      .map((s) => ActionChip(
                            visualDensity: VisualDensity.compact,
                            label: Text("+ $s", style: const TextStyle(fontSize: 11)),
                            onPressed: () => cfgNotifier.addSubject(s),
                          ))
                      .toList(),
                ),
              );
            }),
          ],
        ],
      ),
    );
  }
}

/// Modal bottom sheet prompting the user to pick (or add) the focus subject
/// right before starting a Focus, Pomodoro, or Offline session.
Future<String?> showSubjectPickerSheet(
  BuildContext context,
  WidgetRef ref, {
  required String modeLabel,
}) {
  return showModalBottomSheet<String>(
    context: context,
    isScrollControlled: true,
    showDragHandle: true,
    builder: (sheetCtx) => _SubjectPickerSheet(modeLabel: modeLabel),
  );
}

class _SubjectPickerSheet extends ConsumerStatefulWidget {
  const _SubjectPickerSheet({required this.modeLabel});

  final String modeLabel;

  @override
  ConsumerState<_SubjectPickerSheet> createState() =>
      _SubjectPickerSheetState();
}

class _SubjectPickerSheetState extends ConsumerState<_SubjectPickerSheet> {
  final _controller = TextEditingController();
  late String _selected;

  @override
  void initState() {
    super.initState();
    final cfg = ref.read(studyConfigProvider);
    final subjects = cfg.availableSubjects;
    _selected = subjects.contains(cfg.activeSubjectTag)
        ? cfg.activeSubjectTag
        : subjects.first;
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  Future<void> _addAndSelect() async {
    final text = _controller.text.trim();
    if (text.isEmpty) return;
    final saved = await ref.read(studyConfigProvider.notifier).addSubject(text);
    if (!mounted) return;
    if (saved) {
      _controller.clear();
      setState(() => _selected = ref.read(studyConfigProvider).activeSubjectTag);
    }
  }

  @override
  Widget build(BuildContext context) {
    final cfg = ref.watch(studyConfigProvider);
    final subjectMins =
        ref.watch(studyProgressProvider.select((v) => v.subjectFocusMinutes));
    final subjects = cfg.availableSubjects;
    if (!subjects.contains(_selected) && subjects.isNotEmpty) {
      _selected = subjects.first;
    }
    final bottomInset = MediaQuery.of(context).viewInsets.bottom;

    return Padding(
      padding: EdgeInsets.fromLTRB(16, 4, 16, 16 + bottomInset),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          const StyledText(
            "What are you focusing on?",
            fontSize: 17,
            fontWeight: FontWeight.bold,
          ),
          const SizedBox(height: 4),
          StyledText(
            "Time from this ${widget.modeLabel} will be added to your Statistics tab.",
            fontSize: 12,
            isSubtitle: true,
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: subjects.map((tag) {
              final mins = subjectMins[tag] ?? 0;
              return ChoiceChip(
                label: Text(
                  mins > 0
                      ? "$tag • ${StudyProgress.formatMinutes(mins)}"
                      : tag,
                ),
                selected: _selected == tag,
                onSelected: (_) => setState(() => _selected = tag),
              );
            }).toList(),
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _controller,
                  textInputAction: TextInputAction.done,
                  onSubmitted: (_) => _addAndSelect(),
                  decoration: const InputDecoration(
                    hintText: "Add a new subject...",
                    border: OutlineInputBorder(),
                    isDense: true,
                  ),
                ),
              ),
              const SizedBox(width: 8),
              OutlinedButton(
                onPressed: _addAndSelect,
                child: const Text("Add"),
              ),
            ],
          ),
          const SizedBox(height: 16),
          Row(
            children: [
              Expanded(
                child: OutlinedButton(
                  onPressed: () => Navigator.of(context).pop(null),
                  child: const Text("Cancel"),
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                flex: 2,
                child: FilledButton.icon(
                  icon: const Icon(FluentIcons.play_20_filled),
                  label: Text("Start ${widget.modeLabel}"),
                  onPressed: () async {
                    final latest = ref.read(studyConfigProvider);
                    await ref.read(studyConfigProvider.notifier).update(
                          latest.copyWith(activeSubjectTag: _selected),
                        );
                    if (context.mounted) Navigator.of(context).pop(_selected);
                  },
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

/// Full-width responsive Study Heatmap & Monthly Stats card:
/// - Eliminates empty side gaps on wide tablets (dynamic week count via LayoutBuilder)
/// - Shows month headers, weekday labels, and Less -> More legend
/// - Shows Today's focused time, This Month's stats, and Best Day
/// - Shows color-coded subject-wise distribution (This Month / All Time)
/// - Tap any day to inspect focused time, tasks completed, and subject breakdown
class TodoDailyHeatmapCard extends ConsumerStatefulWidget {
  const TodoDailyHeatmapCard({super.key});

  @override
  ConsumerState<TodoDailyHeatmapCard> createState() =>
      _TodoDailyHeatmapCardState();
}

class _TodoDailyHeatmapCardState extends ConsumerState<TodoDailyHeatmapCard> {
  String? _selectedKey;
  bool _showMonthOnly = true;

  static const List<String> _monthShort = [
    'Jan',
    'Feb',
    'Mar',
    'Apr',
    'May',
    'Jun',
    'Jul',
    'Aug',
    'Sep',
    'Oct',
    'Nov',
    'Dec',
  ];

  static const List<Color> _subjectPalette = [
    Color(0xFF4F8EF7), // Blue
    Color(0xFF34C759), // Emerald
    Color(0xFFFF9F0A), // Amber
    Color(0xFFBF5AF2), // Purple
    Color(0xFFFF375F), // Rose
    Color(0xFF5AC8FA), // Cyan
    Color(0xFFFFD60A), // Gold
    Color(0xFF30D158), // Mint
  ];

  Color _colorForIndex(int index) =>
      _subjectPalette[index % _subjectPalette.length];

  @override
  Widget build(BuildContext context) {
    final progress = ref.watch(studyProgressProvider);
    final theme = Theme.of(context);
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    final todayKey = StudyProgress.dateKeyOf(today);

    final activeKey = _selectedKey ?? todayKey;
    final activeTasks = progress.countForDate(activeKey);
    final activeFocusMins = progress.focusedMinutesOn(activeKey);
    final activeDaySubjects = progress.subjectMinutesOn(activeKey);

    final todayFocusMins = progress.focusedMinutesOn(todayKey);
    final todayTasks = progress.countForDate(todayKey);
    final monthFocusMins = progress.focusedMinutesInMonth(now.year, now.month);
    final monthTasks = progress.tasksDoneInMonth(now.year, now.month);
    final monthActiveDays = progress.activeDaysInMonth(now.year, now.month);
    final monthBestMins =
        progress.bestDayFocusMinutesInMonth(now.year, now.month);
    final monthName = _monthShort[(now.month - 1).clamp(0, 11)];

    final rawDist = _showMonthOnly
        ? progress.subjectMinutesInMonth(now.year, now.month)
        : progress.subjectFocusMinutes;
    final distEntries = rawDist.entries.where((e) => e.value > 0).toList()
      ..sort((a, b) => b.value.compareTo(a.value));
    final distTotal =
        distEntries.fold<int>(0, (sum, entry) => sum + entry.value);

    // Align grid end to the end of the current week (Sunday) so rows stay Mon..Sun.
    final weekEnd = today.add(Duration(days: DateTime.sunday - today.weekday));

    return RoundedContainer(
      padding: const EdgeInsets.all(14),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Expanded(
                child: StyledText(
                  "Study Heatmap & Monthly Stats",
                  fontSize: 15,
                  fontWeight: FontWeight.bold,
                ),
              ),
              Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                decoration: BoxDecoration(
                  color: theme.colorScheme.primaryContainer.withAlpha(140),
                  borderRadius: BorderRadius.circular(10),
                ),
                child: StyledText(
                  monthName,
                  fontSize: 11,
                  fontWeight: FontWeight.bold,
                ),
              ),
            ],
          ),
          const SizedBox(height: 10),
          // Today / This Month / Best Day summary strip
          Row(
            children: [
              Expanded(
                child: _MiniStatBox(
                  label: "Today",
                  value: StudyProgress.formatMinutes(todayFocusMins),
                  sub: "$todayTasks ${todayTasks == 1 ? 'task' : 'tasks'}",
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: _MiniStatBox(
                  label: "$monthName Total",
                  value: StudyProgress.formatMinutes(monthFocusMins),
                  sub: "$monthActiveDays active • $monthTasks done",
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: _MiniStatBox(
                  label: "Best Day",
                  value: StudyProgress.formatMinutes(monthBestMins),
                  sub: "in $monthName",
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          // Full-width responsive heatmap (no empty left gap on wide tablets!)
          LayoutBuilder(
            builder: (context, constraints) {
              const labelColWidth = 28.0;
              const gap = 4.0;
              const minCell = 14.0;
              const maxCell = 22.0;
              final available =
                  (constraints.maxWidth - labelColWidth).clamp(120.0, 2000.0);

              // Pick the ideal week count so cells fill 100% of the available width.
              var totalWeeks = ((available + gap) / (18.0 + gap)).floor();
              totalWeeks = totalWeeks.clamp(10, 28);
              final cellSize =
                  ((available - (totalWeeks - 1) * gap) / totalWeeks)
                      .clamp(minCell, maxCell);
              final totalDays = totalWeeks * 7;
              final startDate =
                  weekEnd.subtract(Duration(days: totalDays - 1));

              return Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  // Month headers aligned to week columns
                  Row(
                    children: [
                      const SizedBox(width: labelColWidth),
                      Expanded(
                        child: Row(
                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                          children: List.generate(totalWeeks, (w) {
                            final weekStart =
                                startDate.add(Duration(days: w * 7));
                            final prevWeekStart = w > 0
                                ? startDate.add(Duration(days: (w - 1) * 7))
                                : null;
                            final showMonth = prevWeekStart == null ||
                                weekStart.month != prevWeekStart.month;
                            return SizedBox(
                              width: cellSize,
                              child: showMonth
                                  ? Text(
                                      _monthShort[weekStart.month - 1],
                                      softWrap: false,
                                      overflow: TextOverflow.visible,
                                      style: TextStyle(
                                        fontSize: 9,
                                        color: theme.hintColor,
                                        fontWeight: FontWeight.w600,
                                      ),
                                    )
                                  : null,
                            );
                          }),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 4),
                  // Weekday labels + grid columns filling the full width
                  Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      SizedBox(
                        width: labelColWidth,
                        child: Column(
                          children: List.generate(7, (d) {
                            final label = switch (d) {
                              0 => 'Mon',
                              2 => 'Wed',
                              4 => 'Fri',
                              _ => '',
                            };
                            return SizedBox(
                              height: cellSize + (d < 6 ? gap : 0),
                              child: Align(
                                alignment: Alignment.centerLeft,
                                child: Text(
                                  label,
                                  style: TextStyle(
                                    fontSize: 9,
                                    color: theme.hintColor,
                                  ),
                                ),
                              ),
                            );
                          }),
                        ),
                      ),
                      Expanded(
                        child: Row(
                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                          children: List.generate(totalWeeks, (w) {
                            return Column(
                              children: List.generate(7, (d) {
                                final date =
                                    startDate.add(Duration(days: w * 7 + d));
                                final isFuture = date.isAfter(today);
                                final key = StudyProgress.dateKeyOf(date);
                                final tasks = progress.countForDate(key);
                                final focusMins =
                                    progress.focusedMinutesOn(key);
                                final isSelected = key == activeKey;
                                final isToday = key == todayKey;

                                // Combine focus time (60m = 1.0) & tasks against daily goal
                                final taskScore =
                                    tasks / progress.dailyTodoGoal;
                                final focusScore = focusMins / 90.0;
                                final combined =
                                    (taskScore + focusScore).clamp(0.0, 1.0);

                                final cellColor = isFuture
                                    ? Colors.transparent
                                    : combined <= 0.0
                                        ? theme
                                            .colorScheme.surfaceContainerHighest
                                            .withAlpha(155)
                                        : Color.lerp(
                                            theme.colorScheme.primaryContainer,
                                            theme.colorScheme.primary,
                                            combined.clamp(0.28, 1.0),
                                          )!;

                                return GestureDetector(
                                  onTap: isFuture
                                      ? null
                                      : () =>
                                          setState(() => _selectedKey = key),
                                  child: Container(
                                    width: cellSize,
                                    height: cellSize,
                                    margin: EdgeInsets.only(
                                      bottom: d < 6 ? gap : 0,
                                    ),
                                    decoration: BoxDecoration(
                                      color: cellColor,
                                      borderRadius: BorderRadius.circular(
                                        (cellSize * 0.28).clamp(3.0, 6.0),
                                      ),
                                      border: isFuture
                                          ? null
                                          : isSelected
                                              ? Border.all(
                                                  color: theme
                                                      .colorScheme.onSurface,
                                                  width: 1.6,
                                                )
                                              : isToday
                                                  ? Border.all(
                                                      color: theme
                                                          .colorScheme.primary
                                                          .withAlpha(190),
                                                      width: 1.1,
                                                    )
                                                  : null,
                                    ),
                                  ),
                                );
                              }),
                            );
                          }),
                        ),
                      ),
                    ],
                  ),
                ],
              );
            },
          ),
          const SizedBox(height: 8),
          // Selected day readout + Less -> More legend
          Row(
            children: [
              Expanded(
                child: StyledText(
                  "$activeKey: ${StudyProgress.formatMinutes(activeFocusMins)} focused • $activeTasks ${activeTasks == 1 ? 'task' : 'tasks'}",
                  fontSize: 11,
                  fontWeight: FontWeight.w500,
                ),
              ),
              Text(
                "Less ",
                style: TextStyle(fontSize: 9, color: theme.hintColor),
              ),
              ...List.generate(4, (lvl) {
                final c = lvl == 0
                    ? theme.colorScheme.surfaceContainerHighest.withAlpha(155)
                    : Color.lerp(
                        theme.colorScheme.primaryContainer,
                        theme.colorScheme.primary,
                        lvl / 3.0,
                      )!;
                return Container(
                  width: 9,
                  height: 9,
                  margin: const EdgeInsets.only(right: 2),
                  decoration: BoxDecoration(
                    color: c,
                    borderRadius: BorderRadius.circular(2.5),
                  ),
                );
              }),
              Text(
                " More",
                style: TextStyle(fontSize: 9, color: theme.hintColor),
              ),
            ],
          ),
          if (activeDaySubjects.isNotEmpty) ...[
            const SizedBox(height: 6),
            Wrap(
              spacing: 6,
              runSpacing: 4,
              children: activeDaySubjects.entries
                  .where((e) => e.value > 0)
                  .map((entry) => Container(
                        padding: const EdgeInsets.symmetric(
                            horizontal: 8, vertical: 3),
                        decoration: BoxDecoration(
                          color: theme.colorScheme.surfaceContainerHighest
                              .withAlpha(120),
                          borderRadius: BorderRadius.circular(8),
                        ),
                        child: StyledText(
                          "${entry.key}: ${StudyProgress.formatMinutes(entry.value)}",
                          fontSize: 10,
                          fontWeight: FontWeight.w500,
                        ),
                      ))
                  .toList(),
            ),
          ],
          const SizedBox(height: 14),
          // Subject-wise Distribution (This Month / All Time)
          Row(
            children: [
              const Expanded(
                child: StyledText(
                  "Subject Distribution",
                  fontSize: 13,
                  fontWeight: FontWeight.bold,
                ),
              ),
              SegmentedButton<bool>(
                showSelectedIcon: false,
                style: const ButtonStyle(
                  visualDensity: VisualDensity.compact,
                  tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                ),
                segments: [
                  ButtonSegment(
                    value: true,
                    label: Text(monthName, style: const TextStyle(fontSize: 11)),
                  ),
                  const ButtonSegment(
                    value: false,
                    label: Text("All", style: TextStyle(fontSize: 11)),
                  ),
                ],
                selected: {_showMonthOnly},
                onSelectionChanged: (s) =>
                    setState(() => _showMonthOnly = s.first),
              ),
            ],
          ),
          const SizedBox(height: 8),
          if (distEntries.isEmpty)
            const StyledText(
              "Start a Focus, Pomodoro, or Offline session tagged with a subject (Maths, Japanese, Hindi...) to see your distribution here.",
              fontSize: 11,
              isSubtitle: true,
            )
          else ...[
            ClipRRect(
              borderRadius: BorderRadius.circular(8),
              child: SizedBox(
                height: 12,
                width: double.infinity,
                child: Row(
                  children: List.generate(distEntries.length, (i) {
                    return Expanded(
                      flex: distEntries[i].value,
                      child: Container(
                        color: _colorForIndex(i),
                      ),
                    );
                  }),
                ),
              ),
            ),
            const SizedBox(height: 8),
            Wrap(
              spacing: 12,
              runSpacing: 6,
              children: List.generate(distEntries.length, (i) {
                final entry = distEntries[i];
                final pct = distTotal > 0
                    ? ((entry.value * 100) / distTotal).round()
                    : 0;
                return Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Container(
                      width: 9,
                      height: 9,
                      decoration: BoxDecoration(
                        color: _colorForIndex(i),
                        shape: BoxShape.circle,
                      ),
                    ),
                    const SizedBox(width: 5),
                    StyledText(
                      "${entry.key} • ${StudyProgress.formatMinutes(entry.value)} ($pct%)",
                      fontSize: 11,
                    ),
                  ],
                );
              }),
            ),
          ],
        ],
      ),
    );
  }
}

class _MiniStatBox extends StatelessWidget {
  const _MiniStatBox({
    required this.label,
    required this.value,
    required this.sub,
  });

  final String label;
  final String value;
  final String sub;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
      decoration: BoxDecoration(
        color: theme.colorScheme.surfaceContainerHighest.withAlpha(110),
        borderRadius: BorderRadius.circular(12),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          StyledText(label, fontSize: 10, isSubtitle: true),
          const SizedBox(height: 2),
          StyledText(value, fontSize: 15, fontWeight: FontWeight.bold),
          StyledText(
            sub,
            fontSize: 10,
            isSubtitle: true,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
        ],
      ),
    );
  }
}

/// Positive-only reward milestones unlocked by XP.
class StudyRewardsShelfCard extends ConsumerWidget {
  const StudyRewardsShelfCard({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final progress = ref.watch(studyProgressProvider);
    final theme = Theme.of(context);
    final unlockedSet = progress.unlockedRewards.toSet();

    return RoundedContainer(
      padding: const EdgeInsets.all(14),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          StyledText(
            "Rewards & Milestones (${unlockedSet.length}/${StudyReward.catalog.length})",
            fontSize: 14,
            fontWeight: FontWeight.bold,
          ),
          const SizedBox(height: 10),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: StudyReward.catalog.map((reward) {
              final unlocked =
                  unlockedSet.contains(reward.id) || progress.xpTotal >= reward.xpRequired;
              return Tooltip(
                message: reward.description,
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                  decoration: BoxDecoration(
                    color: unlocked
                        ? theme.colorScheme.primaryContainer
                        : theme.colorScheme.surfaceContainerHighest.withAlpha(110),
                    borderRadius: BorderRadius.circular(14),
                  ),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(reward.iconLabel, style: const TextStyle(fontSize: 14)),
                      const SizedBox(width: 6),
                      Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          StyledText(
                            reward.title,
                            fontSize: 11,
                            fontWeight: FontWeight.bold,
                          ),
                          StyledText(
                            unlocked ? "Unlocked" : "${reward.xpRequired} XP",
                            fontSize: 10,
                            isSubtitle: true,
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              );
            }).toList(),
          ),
        ],
      ),
    );
  }
}

/// Tagged Brain Dump inbox (`Idea` / `Mistake` / `Kanji`) synced with the floating bubble.
class BrainDumpInboxCard extends ConsumerStatefulWidget {
  const BrainDumpInboxCard({super.key});

  @override
  ConsumerState<BrainDumpInboxCard> createState() => _BrainDumpInboxCardState();
}

class _BrainDumpInboxCardState extends ConsumerState<BrainDumpInboxCard> {
  final _dumpController = TextEditingController();
  String _selectedTag = 'Idea';
  String _filterTag = 'All';

  @override
  void dispose() {
    _dumpController.dispose();
    super.dispose();
  }

  Future<void> _submitDump() async {
    final text = _dumpController.text.trim();
    if (text.isEmpty) return;
    final saved = await ref
        .read(studyProgressProvider.notifier)
        .addBrainDump(text, tag: _selectedTag);
    if (saved && mounted) {
      _dumpController.clear();
      context.showSnackAlert("Saved under $_selectedTag (+5 XP).");
    }
  }

  @override
  Widget build(BuildContext context) {
    final dumps = ref.watch(studyProgressProvider.select((v) => v.brainDumpItems));
    final progressNotifier = ref.read(studyProgressProvider.notifier);
    final todoNotifier = ref.read(dailyTodosProvider.notifier);
    final filtered = _filterTag == 'All'
        ? dumps
        : dumps.where((e) => e.tag == _filterTag).toList();

    return RoundedContainer(
      padding: const EdgeInsets.all(14),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Expanded(
                child: StyledText(
                  "Tagged Brain Dump (Idea / Mistake / Kanji)",
                  fontSize: 14,
                  fontWeight: FontWeight.bold,
                ),
              ),
              IconButton(
                tooltip: "Sync thoughts from floating bubble",
                visualDensity: VisualDensity.compact,
                icon: const Icon(FluentIcons.arrow_sync_20_regular, size: 18),
                onPressed: () => progressNotifier.load(),
              ),
            ],
          ),
          const StyledText(
            "Catch wandering thoughts, Class 11 mistakes, or forgotten JLPT N4 kanji for Sunday review.",
            fontSize: 11,
            isSubtitle: true,
          ),
          const SizedBox(height: 8),
          Wrap(
            spacing: 6,
            children: BrainDumpItem.validTags.map((tag) {
              return ChoiceChip(
                label: Text(tag, style: const TextStyle(fontSize: 11)),
                selected: _selectedTag == tag,
                visualDensity: VisualDensity.compact,
                onSelected: (_) => setState(() => _selectedTag = tag),
              );
            }).toList(),
          ),
          const SizedBox(height: 8),
          Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _dumpController,
                  textInputAction: TextInputAction.done,
                  onSubmitted: (_) => _submitDump(),
                  decoration: InputDecoration(
                    hintText: switch (_selectedTag) {
                      'Mistake' => "Mistake or concept to revise...",
                      'Kanji' => "Kanji / word you forgot...",
                      _ => "Drop a thought for later...",
                    },
                    border: const OutlineInputBorder(),
                    isDense: true,
                  ),
                ),
              ),
              const SizedBox(width: 8),
              FilledButton.tonal(
                onPressed: _submitDump,
                child: const Text("Park"),
              ),
            ],
          ),
          if (dumps.isNotEmpty) ...[
            const SizedBox(height: 10),
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              child: Row(
                children: ['All', ...BrainDumpItem.validTags].map((tag) {
                  return Padding(
                    padding: const EdgeInsets.only(right: 6),
                    child: FilterChip(
                      label: Text(
                        tag == 'All'
                            ? "All (${dumps.length})"
                            : "$tag (${dumps.where((e) => e.tag == tag).length})",
                        style: const TextStyle(fontSize: 11),
                      ),
                      selected: _filterTag == tag,
                      visualDensity: VisualDensity.compact,
                      onSelected: (_) => setState(() => _filterTag = tag),
                    ),
                  );
                }).toList(),
              ),
            ),
            const SizedBox(height: 8),
            ...filtered.take(8).map((item) {
              return Padding(
                padding: const EdgeInsets.only(bottom: 6),
                child: Row(
                  children: [
                    Container(
                      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                      margin: const EdgeInsets.only(right: 8),
                      decoration: BoxDecoration(
                        color: Theme.of(context).colorScheme.surfaceContainerHighest,
                        borderRadius: BorderRadius.circular(8),
                      ),
                      child: StyledText(item.tag, fontSize: 10, fontWeight: FontWeight.bold),
                    ),
                    Expanded(child: StyledText(item.text, fontSize: 13)),
                    IconButton(
                      tooltip: "Move to Daily To-Do",
                      visualDensity: VisualDensity.compact,
                      icon: const Icon(FluentIcons.add_circle_20_regular, size: 18),
                      onPressed: () async {
                        final added = await todoNotifier.addTask(item.text);
                        if (added) {
                          await progressNotifier.archiveBrainDump(item.id);
                          if (context.mounted) {
                            context.showSnackAlert("Moved to Daily To-Do.");
                          }
                        }
                      },
                    ),
                    IconButton(
                      tooltip: "Let go / archive",
                      visualDensity: VisualDensity.compact,
                      icon: const Icon(FluentIcons.dismiss_20_regular, size: 18),
                      onPressed: () => progressNotifier.archiveBrainDump(item.id),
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

/// 15-Minute Message Parking / Delay Vault for anxious-attachment urges.
class MessageDelayVaultCard extends ConsumerStatefulWidget {
  const MessageDelayVaultCard({super.key});

  @override
  ConsumerState<MessageDelayVaultCard> createState() =>
      _MessageDelayVaultCardState();
}

class _MessageDelayVaultCardState extends ConsumerState<MessageDelayVaultCard> {
  final _draftController = TextEditingController();
  Timer? _tick;

  @override
  void initState() {
    super.initState();
    _tick = Timer.periodic(const Duration(seconds: 15), (_) {
      if (mounted &&
          ref.read(studyProgressProvider).delayVaultItems.isNotEmpty) {
        setState(() {});
      }
    });
  }

  @override
  void dispose() {
    _tick?.cancel();
    _draftController.dispose();
    super.dispose();
  }

  Future<void> _parkDraft() async {
    final text = _draftController.text.trim();
    if (text.isEmpty) return;
    final saved = await ref
        .read(studyProgressProvider.notifier)
        .addDelayVaultDraft(text, waitMinutes: 15);
    if (saved && mounted) {
      _draftController.clear();
      context.showSnackAlert(
        "Parked for 15 min (+5 XP). Silence right now ≠ anything is wrong.",
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    final items =
        ref.watch(studyProgressProvider.select((v) => v.delayVaultItems));
    final notifier = ref.read(studyProgressProvider.notifier);
    final nowMs = DateTime.now().millisecondsSinceEpoch;

    return RoundedContainer(
      padding: const EdgeInsets.all(14),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const StyledText(
            "15-Min Message Delay Vault",
            fontSize: 14,
            fontWeight: FontWeight.bold,
          ),
          const SizedBox(height: 4),
          const StyledText(
            "Want to double-text or check right away? Park the draft here for 15 min. Silence ≠ abandonment.",
            fontSize: 11,
            isSubtitle: true,
          ),
          const SizedBox(height: 8),
          Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _draftController,
                  maxLines: 2,
                  minLines: 1,
                  decoration: const InputDecoration(
                    hintText: "Write what you want to send...",
                    border: OutlineInputBorder(),
                    isDense: true,
                  ),
                ),
              ),
              const SizedBox(width: 8),
              FilledButton.tonal(
                onPressed: _parkDraft,
                child: const Text("Wait 15m"),
              ),
            ],
          ),
          if (items.isNotEmpty) ...[
            const SizedBox(height: 10),
            ...items.take(4).map((item) {
              final unlocked = item.isUnlockedAt(nowMs);
              final remSec = item.remainingSecondsAt(nowMs);
              final remMin = (remSec + 59) ~/ 60;
              return Padding(
                padding: const EdgeInsets.only(bottom: 6),
                child: Row(
                  children: [
                    Icon(
                      unlocked
                          ? FluentIcons.lock_open_20_regular
                          : FluentIcons.clock_20_regular,
                      size: 16,
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: StyledText(
                        unlocked
                            ? item.draftText
                            : "Cooling down ($remMin min left) — you're safe to wait.",
                        fontSize: 12,
                        isSubtitle: !unlocked,
                      ),
                    ),
                    if (unlocked)
                      IconButton(
                        tooltip: "Copy draft",
                        visualDensity: VisualDensity.compact,
                        icon: const Icon(FluentIcons.copy_20_regular, size: 16),
                        onPressed: () async {
                          await Clipboard.setData(
                            ClipboardData(text: item.draftText),
                          );
                          if (context.mounted) {
                            context.showSnackAlert("Copied — send only if you still want to.");
                          }
                        },
                      ),
                    IconButton(
                      tooltip: "Let go",
                      visualDensity: VisualDensity.compact,
                      icon: const Icon(FluentIcons.dismiss_20_regular, size: 16),
                      onPressed: () => notifier.removeDelayVaultItem(item.id),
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

