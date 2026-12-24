import 'dart:convert';

class StudyConfig {
  final bool youtubeStudyEnabled;
  final List<String> allowedYoutubeChannelIds;
  final List<String> allowedYoutubeHandles;
  final List<String> allowedYoutubeChannelNames;
  final bool youtubeBlockUnreadableMetadata;

  final bool chromeStudyAllowlistEnabled;
  final List<String> chromeAllowedSites;
  final bool chromeBlockUnreadableUrl;

  final bool instagramDirectOnlyEnabled;
  final List<String> instagramDirectPackages;

  final bool scheduledChatEnabled;
  final List<String> chatApps;
  final int chatWindowStartTod;
  final int chatWindowEndTod;
  final bool hourlyChatLimitEnabled;
  final int hourlyChatLimitMins;
  final bool offlineLearningAutoDnd;
  final List<String> offlineLearningAllowlist;
  final bool offlineBlockRecents;
  final bool focusBlackoutLauncherEnabled;

  final bool morningPlannerEnabled;
  final int morningPlannerTod;
  final bool morningAnkiMandatory;
  final String morningAnkiDeckName;
  final int morningAnkiDeckId;
  final int morningAnkiDurationMins;
  final List<String> morningAnkiAllowlist;

  const StudyConfig({
    this.youtubeStudyEnabled = false,
    this.allowedYoutubeChannelIds = const [],
    this.allowedYoutubeHandles = const [],
    this.allowedYoutubeChannelNames = const [],
    this.youtubeBlockUnreadableMetadata = false,
    this.chromeStudyAllowlistEnabled = false,
    this.chromeAllowedSites = const [],
    this.chromeBlockUnreadableUrl = true,
    this.instagramDirectOnlyEnabled = false,
    this.instagramDirectPackages = const ['com.instagram.android'],
    this.scheduledChatEnabled = false,
    this.chatApps = const [],
    this.chatWindowStartTod = 18 * 60,
    this.chatWindowEndTod = 19 * 60,
    this.hourlyChatLimitEnabled = false,
    this.hourlyChatLimitMins = 10,
    this.offlineLearningAutoDnd = true,
    this.offlineLearningAllowlist = const [],
    this.offlineBlockRecents = true,
    this.focusBlackoutLauncherEnabled = false,
    this.morningPlannerEnabled = false,
    this.morningPlannerTod = 7 * 60,
    this.morningAnkiMandatory = false,
    this.morningAnkiDeckName = '',
    this.morningAnkiDeckId = -1,
    this.morningAnkiDurationMins = 15,
    this.morningAnkiAllowlist = const [],
  });

  StudyConfig copyWith({
    bool? youtubeStudyEnabled,
    List<String>? allowedYoutubeChannelIds,
    List<String>? allowedYoutubeHandles,
    List<String>? allowedYoutubeChannelNames,
    bool? youtubeBlockUnreadableMetadata,
    bool? chromeStudyAllowlistEnabled,
    List<String>? chromeAllowedSites,
    bool? chromeBlockUnreadableUrl,
    bool? instagramDirectOnlyEnabled,
    List<String>? instagramDirectPackages,
    bool? scheduledChatEnabled,
    List<String>? chatApps,
    int? chatWindowStartTod,
    int? chatWindowEndTod,
    bool? hourlyChatLimitEnabled,
    int? hourlyChatLimitMins,
    bool? offlineLearningAutoDnd,
    List<String>? offlineLearningAllowlist,
    bool? offlineBlockRecents,
    bool? focusBlackoutLauncherEnabled,
    bool? morningPlannerEnabled,
    int? morningPlannerTod,
    bool? morningAnkiMandatory,
    String? morningAnkiDeckName,
    int? morningAnkiDeckId,
    int? morningAnkiDurationMins,
    List<String>? morningAnkiAllowlist,
  }) =>
      StudyConfig(
        youtubeStudyEnabled: youtubeStudyEnabled ?? this.youtubeStudyEnabled,
        allowedYoutubeChannelIds:
            allowedYoutubeChannelIds ?? this.allowedYoutubeChannelIds,
        allowedYoutubeHandles:
            allowedYoutubeHandles ?? this.allowedYoutubeHandles,
        allowedYoutubeChannelNames:
            allowedYoutubeChannelNames ?? this.allowedYoutubeChannelNames,
        youtubeBlockUnreadableMetadata: youtubeBlockUnreadableMetadata ??
            this.youtubeBlockUnreadableMetadata,
        chromeStudyAllowlistEnabled:
            chromeStudyAllowlistEnabled ?? this.chromeStudyAllowlistEnabled,
        chromeAllowedSites: chromeAllowedSites ?? this.chromeAllowedSites,
        chromeBlockUnreadableUrl:
            chromeBlockUnreadableUrl ?? this.chromeBlockUnreadableUrl,
        instagramDirectOnlyEnabled:
            instagramDirectOnlyEnabled ?? this.instagramDirectOnlyEnabled,
        instagramDirectPackages:
            instagramDirectPackages ?? this.instagramDirectPackages,
        scheduledChatEnabled: scheduledChatEnabled ?? this.scheduledChatEnabled,
        chatApps: chatApps ?? this.chatApps,
        chatWindowStartTod: chatWindowStartTod ?? this.chatWindowStartTod,
        chatWindowEndTod: chatWindowEndTod ?? this.chatWindowEndTod,
        hourlyChatLimitEnabled:
            hourlyChatLimitEnabled ?? this.hourlyChatLimitEnabled,
        hourlyChatLimitMins: hourlyChatLimitMins ?? this.hourlyChatLimitMins,
        offlineLearningAutoDnd:
            offlineLearningAutoDnd ?? this.offlineLearningAutoDnd,
        offlineLearningAllowlist:
            offlineLearningAllowlist ?? this.offlineLearningAllowlist,
        offlineBlockRecents: offlineBlockRecents ?? this.offlineBlockRecents,
        focusBlackoutLauncherEnabled:
            focusBlackoutLauncherEnabled ?? this.focusBlackoutLauncherEnabled,
        morningPlannerEnabled:
            morningPlannerEnabled ?? this.morningPlannerEnabled,
        morningPlannerTod: morningPlannerTod ?? this.morningPlannerTod,
        morningAnkiMandatory: morningAnkiMandatory ?? this.morningAnkiMandatory,
        morningAnkiDeckName: morningAnkiDeckName ?? this.morningAnkiDeckName,
        morningAnkiDeckId: morningAnkiDeckId ?? this.morningAnkiDeckId,
        morningAnkiDurationMins:
            morningAnkiDurationMins ?? this.morningAnkiDurationMins,
        morningAnkiAllowlist: morningAnkiAllowlist ?? this.morningAnkiAllowlist,
      );

  Map<String, dynamic> toJson() => {
        'youtubeStudyEnabled': youtubeStudyEnabled,
        'allowedYoutubeChannelIds': allowedYoutubeChannelIds,
        'allowedYoutubeHandles': allowedYoutubeHandles,
        'allowedYoutubeChannelNames': allowedYoutubeChannelNames,
        'youtubeBlockUnreadableMetadata': youtubeBlockUnreadableMetadata,
        'chromeStudyAllowlistEnabled': chromeStudyAllowlistEnabled,
        'chromeAllowedSites': chromeAllowedSites,
        'chromeBlockUnreadableUrl': chromeBlockUnreadableUrl,
        'instagramDirectOnlyEnabled': instagramDirectOnlyEnabled,
        'instagramDirectPackages': instagramDirectPackages,
        'scheduledChatEnabled': scheduledChatEnabled,
        'chatApps': chatApps,
        'chatWindowStartTod': chatWindowStartTod,
        'chatWindowEndTod': chatWindowEndTod,
        'hourlyChatLimitEnabled': hourlyChatLimitEnabled,
        'hourlyChatLimitMins': hourlyChatLimitMins,
        'offlineLearningAutoDnd': offlineLearningAutoDnd,
        'offlineLearningAllowlist': offlineLearningAllowlist,
        'offlineBlockRecents': offlineBlockRecents,
        'focusBlackoutLauncherEnabled': focusBlackoutLauncherEnabled,
        'morningPlannerEnabled': morningPlannerEnabled,
        'morningPlannerTod': morningPlannerTod,
        'morningAnkiMandatory': morningAnkiMandatory,
        'morningAnkiDeckName': morningAnkiDeckName,
        'morningAnkiDeckId': morningAnkiDeckId,
        'morningAnkiDurationMins': morningAnkiDurationMins,
        'morningAnkiAllowlist': morningAnkiAllowlist,
      };

  static StudyConfig fromJsonString(String raw) {
    if (raw.isEmpty || raw == '{}') return const StudyConfig();
    try {
      final map = jsonDecode(raw) as Map<String, dynamic>;
      return StudyConfig(
        youtubeStudyEnabled: map['youtubeStudyEnabled'] as bool? ?? false,
        allowedYoutubeChannelIds:
            (map['allowedYoutubeChannelIds'] as List?)?.cast<String>() ??
                const [],
        allowedYoutubeHandles:
            (map['allowedYoutubeHandles'] as List?)?.cast<String>() ?? const [],
        allowedYoutubeChannelNames:
            (map['allowedYoutubeChannelNames'] as List?)?.cast<String>() ??
                const [],
        youtubeBlockUnreadableMetadata:
            map['youtubeBlockUnreadableMetadata'] as bool? ?? false,
        chromeStudyAllowlistEnabled:
            map['chromeStudyAllowlistEnabled'] as bool? ?? false,
        chromeAllowedSites:
            (map['chromeAllowedSites'] as List?)?.cast<String>() ?? const [],
        chromeBlockUnreadableUrl:
            map['chromeBlockUnreadableUrl'] as bool? ?? true,
        instagramDirectOnlyEnabled:
            map['instagramDirectOnlyEnabled'] as bool? ?? false,
        instagramDirectPackages:
            (map['instagramDirectPackages'] as List?)?.cast<String>() ??
                const ['com.instagram.android'],
        scheduledChatEnabled: map['scheduledChatEnabled'] as bool? ?? false,
        chatApps: (map['chatApps'] as List?)?.cast<String>() ?? const [],
        chatWindowStartTod: (map['chatWindowStartTod'] as int? ?? 18 * 60).clamp(0, 1439).toInt(),
        chatWindowEndTod: (map['chatWindowEndTod'] as int? ?? 19 * 60).clamp(0, 1439).toInt(),
        hourlyChatLimitEnabled: map['hourlyChatLimitEnabled'] as bool? ?? false,
        hourlyChatLimitMins: (map['hourlyChatLimitMins'] as int? ?? 10).clamp(1, 60).toInt(),
        offlineLearningAutoDnd: map['offlineLearningAutoDnd'] as bool? ?? true,
        offlineLearningAllowlist:
            (map['offlineLearningAllowlist'] as List?)?.cast<String>() ??
                const [],
        offlineBlockRecents: map['offlineBlockRecents'] as bool? ?? true,
        focusBlackoutLauncherEnabled:
            map['focusBlackoutLauncherEnabled'] as bool? ?? false,
        morningPlannerEnabled: map['morningPlannerEnabled'] as bool? ?? false,
        morningPlannerTod: (map['morningPlannerTod'] as int? ?? 7 * 60).clamp(0, 1439).toInt(),
        morningAnkiMandatory: map['morningAnkiMandatory'] as bool? ?? false,
        morningAnkiDeckName: map['morningAnkiDeckName'] as String? ?? '',
        morningAnkiDeckId: (map['morningAnkiDeckId'] as num?)?.toInt() ?? -1,
        morningAnkiDurationMins: map['morningAnkiDurationMins'] as int? ?? 15,
        morningAnkiAllowlist:
            (map['morningAnkiAllowlist'] as List?)?.cast<String>() ?? const [],
      );
    } catch (_) {
      return const StudyConfig();
    }
  }
}

enum PomodoroPhase { idle, work, breakTime, completed }

class PomodoroState {
  final int workMinutes;
  final int breakMinutes;
  final int totalRounds;
  final int currentRound;
  final PomodoroPhase phase;
  final int phaseEndEpochMs;
  final int totalWorkSecondsLogged;
  final int cycleStartEpochMs;

  const PomodoroState({
    this.workMinutes = 25,
    this.breakMinutes = 5,
    this.totalRounds = 4,
    this.currentRound = 1,
    this.phase = PomodoroPhase.idle,
    this.phaseEndEpochMs = 0,
    this.totalWorkSecondsLogged = 0,
    this.cycleStartEpochMs = 0,
  });

  int get plannedDurationSeconds =>
      (workMinutes * totalRounds + breakMinutes * (totalRounds - 1)) * 60;

  bool matchesFocusSession(int startEpochMs, int durationSecs) =>
      cycleStartEpochMs > 0 &&
      (startEpochMs - cycleStartEpochMs).abs() <= 30000 &&
      durationSecs == plannedDurationSeconds;

  int get completedCycleWorkSeconds => (phase == PomodoroPhase.completed
          ? totalRounds
          : phase == PomodoroPhase.breakTime
              ? currentRound
              : currentRound - 1) *
      workMinutes *
      60;

  int get remainingSeconds {
    if (phase != PomodoroPhase.work && phase != PomodoroPhase.breakTime) {
      return 0;
    }
    final diff = phaseEndEpochMs - DateTime.now().millisecondsSinceEpoch;
    return diff > 0 ? (diff ~/ 1000) : 0;
  }

  /// Advance from the original phase deadlines, not from the time a delayed
  /// Flutter tick arrives. This also restores the correct round after a restart.
  PomodoroState reconcileAt(int nowEpochMs) {
    var next = this;
    while ((next.phase == PomodoroPhase.work ||
            next.phase == PomodoroPhase.breakTime) &&
        next.phaseEndEpochMs > 0 &&
        nowEpochMs >= next.phaseEndEpochMs) {
      if (next.phase == PomodoroPhase.work) {
        final logged = next.totalWorkSecondsLogged + next.workMinutes * 60;
        if (next.currentRound >= next.totalRounds) {
          return next.copyWith(
            phase: PomodoroPhase.completed,
            phaseEndEpochMs: 0,
            totalWorkSecondsLogged: logged,
          );
        }
        next = next.copyWith(
          phase: PomodoroPhase.breakTime,
          phaseEndEpochMs: next.phaseEndEpochMs + next.breakMinutes * 60000,
          totalWorkSecondsLogged: logged,
        );
      } else {
        next = next.copyWith(
          phase: PomodoroPhase.work,
          currentRound: next.currentRound + 1,
          phaseEndEpochMs: next.phaseEndEpochMs + next.workMinutes * 60000,
        );
      }
    }
    return next;
  }

  PomodoroState copyWith({
    int? workMinutes,
    int? breakMinutes,
    int? totalRounds,
    int? currentRound,
    PomodoroPhase? phase,
    int? phaseEndEpochMs,
    int? totalWorkSecondsLogged,
    int? cycleStartEpochMs,
  }) =>
      PomodoroState(
        workMinutes: workMinutes ?? this.workMinutes,
        breakMinutes: breakMinutes ?? this.breakMinutes,
        totalRounds: totalRounds ?? this.totalRounds,
        currentRound: currentRound ?? this.currentRound,
        phase: phase ?? this.phase,
        phaseEndEpochMs: phaseEndEpochMs ?? this.phaseEndEpochMs,
        totalWorkSecondsLogged:
            totalWorkSecondsLogged ?? this.totalWorkSecondsLogged,
        cycleStartEpochMs: cycleStartEpochMs ?? this.cycleStartEpochMs,
      );

  Map<String, dynamic> toJson() => {
        'workMinutes': workMinutes,
        'breakMinutes': breakMinutes,
        'totalRounds': totalRounds,
        'currentRound': currentRound,
        'phase': phase.name,
        'phaseEndEpochMs': phaseEndEpochMs,
        'totalWorkSecondsLogged': totalWorkSecondsLogged,
        'cycleStartEpochMs': cycleStartEpochMs,
      };

  static PomodoroState fromJsonString(String raw) {
    if (raw.isEmpty || raw == '{}') return const PomodoroState();
    try {
      final map = jsonDecode(raw) as Map<String, dynamic>;
      final phaseName = map['phase'] as String? ?? 'idle';
      final phase = PomodoroPhase.values.firstWhere(
        (e) => e.name == phaseName,
        orElse: () => PomodoroPhase.idle,
      );
      final rounds = (map['totalRounds'] as int? ?? 4).clamp(1, 12).toInt();
      final deadline = (map['phaseEndEpochMs'] as num?)?.toInt() ?? 0;
      final validPhase = deadline <= 0 &&
              (phase == PomodoroPhase.work || phase == PomodoroPhase.breakTime)
          ? PomodoroPhase.idle
          : phase;
      return PomodoroState(
        workMinutes: (map['workMinutes'] as int? ?? 25).clamp(1, 120).toInt(),
        breakMinutes: (map['breakMinutes'] as int? ?? 5).clamp(1, 30).toInt(),
        totalRounds: rounds,
        currentRound: (map['currentRound'] as int? ?? 1).clamp(1, rounds).toInt(),
        phase: validPhase,
        phaseEndEpochMs: validPhase == PomodoroPhase.idle ? 0 : deadline,
        totalWorkSecondsLogged: map['totalWorkSecondsLogged'] as int? ?? 0,
        cycleStartEpochMs: (map['cycleStartEpochMs'] as num?)?.toInt() ?? 0,
      );
    } catch (_) {
      return const PomodoroState();
    }
  }
}

class DailyTodoItem {
  final String id;
  final String title;
  final bool isDone;
  final int createdAtMs;

  const DailyTodoItem({
    required this.id,
    required this.title,
    this.isDone = false,
    required this.createdAtMs,
  });

  DailyTodoItem copyWith({String? title, bool? isDone}) => DailyTodoItem(
        id: id,
        title: title ?? this.title,
        isDone: isDone ?? this.isDone,
        createdAtMs: createdAtMs,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'title': title,
        'isDone': isDone,
        'createdAtMs': createdAtMs,
      };

  static List<DailyTodoItem> listFromJsonString(String raw) {
    if (raw.isEmpty || raw == '[]') return [];
    try {
      final list = jsonDecode(raw) as List<dynamic>;
      return list.whereType<Map<String, dynamic>>().map((m) {
        return DailyTodoItem(
          id: m['id'] as String? ?? '',
          title: m['title'] as String? ?? '',
          isDone: m['isDone'] as bool? ?? false,
          createdAtMs: (m['createdAtMs'] as num?)?.toInt() ?? 0,
        );
      }).toList();
    } catch (_) {
      return [];
    }
  }
}
