import 'dart:convert';

class YoutubeChannelEntry {
  final String channelId;
  final String handle;
  final String name;
  final String subscriberText;
  final String avatarUrl;
  final bool verified;
  final String listType; // 'allow' | 'block'

  const YoutubeChannelEntry({
    this.channelId = '',
    this.handle = '',
    this.name = '',
    this.subscriberText = '',
    this.avatarUrl = '',
    this.verified = false,
    this.listType = 'allow',
  });

  String get identityKey {
    if (channelId.isNotEmpty) return 'id:$channelId';
    if (handle.isNotEmpty) return 'h:${handle.toLowerCase()}';
    return 'n:${name.trim().toLowerCase()}';
  }

  String get displayTitle =>
      name.isNotEmpty ? name : (handle.isNotEmpty ? handle : channelId);

  Map<String, dynamic> toJson() => {
        'channelId': channelId,
        'handle': handle,
        'name': name,
        'subscriberText': subscriberText,
        'avatarUrl': avatarUrl,
        'verified': verified,
        'listType': listType,
      };

  static YoutubeChannelEntry fromJson(Map<String, dynamic> map) {
    final rawAvatar = (map['avatarUrl'] as String? ?? '').trim();
    final safeAvatar = rawAvatar.startsWith('https://') ? rawAvatar : '';
    final listType = map['listType'] == 'block' ? 'block' : 'allow';
    return YoutubeChannelEntry(
      channelId: (map['channelId'] as String? ?? '').trim(),
      handle: (map['handle'] as String? ?? '').trim().toLowerCase(),
      name: (map['name'] as String? ?? '').trim(),
      subscriberText: (map['subscriberText'] as String? ?? '').trim(),
      avatarUrl: safeAvatar,
      verified: map['verified'] as bool? ?? false,
      listType: listType,
    );
  }
}

class StudyScheduleWindow {
  static const String modeFocus = 'focus';
  static const String modeOffline = 'offline';

  final String id;
  final String label;
  final int startTod; // 0..1439
  final int endTod;   // 0..1439 (overnight supported)
  final String mode;  // 'focus' | 'offline' (default choice on confirmation screen)
  final bool usePomodoro;
  final List<int> daysOfWeek; // ISO: 1=Mon .. 7=Sun
  final bool isEnabled;

  const StudyScheduleWindow({
    required this.id,
    this.label = 'Study Block',
    this.startTod = 17 * 60,
    this.endTod = 18 * 60,
    this.mode = modeFocus,
    this.usePomodoro = false,
    this.daysOfWeek = const [1, 2, 3, 4, 5, 6, 7],
    this.isEnabled = true,
  });

  int get durationMinutes =>
      endTod > startTod ? endTod - startTod : (1440 - startTod) + endTod;

  int remainingMinutesAt(int isoDay, int prevIsoDay, int minuteOfDay) {
    if (!isEnabled || startTod == endTod) return 0;
    if (endTod > startTod) {
      if (daysOfWeek.contains(isoDay) &&
          minuteOfDay >= startTod &&
          minuteOfDay < endTod) {
        return endTod - minuteOfDay;
      }
      return 0;
    }
    if (daysOfWeek.contains(isoDay) && minuteOfDay >= startTod) {
      return (1440 - minuteOfDay) + endTod;
    }
    if (daysOfWeek.contains(prevIsoDay) && minuteOfDay < endTod) {
      return endTod - minuteOfDay;
    }
    return 0;
  }

  StudyScheduleWindow copyWith({
    String? id,
    String? label,
    int? startTod,
    int? endTod,
    String? mode,
    bool? usePomodoro,
    List<int>? daysOfWeek,
    bool? isEnabled,
  }) =>
      StudyScheduleWindow(
        id: id ?? this.id,
        label: label ?? this.label,
        startTod: startTod ?? this.startTod,
        endTod: endTod ?? this.endTod,
        mode: mode ?? this.mode,
        usePomodoro: usePomodoro ?? this.usePomodoro,
        daysOfWeek: daysOfWeek ?? this.daysOfWeek,
        isEnabled: isEnabled ?? this.isEnabled,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'label': label,
        'startTod': startTod,
        'endTod': endTod,
        'mode': mode,
        'usePomodoro': usePomodoro,
        'daysOfWeek': daysOfWeek,
        'isEnabled': isEnabled,
      };

  static StudyScheduleWindow? fromJson(Map<String, dynamic> map) {
    final id = (map['id'] as String? ?? '').trim();
    if (id.isEmpty) return null;
    final startTod = ((map['startTod'] as num?)?.toInt() ?? 17 * 60).clamp(0, 1439).toInt();
    final endTod = ((map['endTod'] as num?)?.toInt() ?? 18 * 60).clamp(0, 1439).toInt();
    if (startTod == endTod) return null;
    final mode = map['mode'] == modeOffline ? modeOffline : modeFocus;
    final rawDays = (map['daysOfWeek'] as List?)
            ?.map((e) => (e as num?)?.toInt() ?? -1)
            .where((d) => d >= 1 && d <= 7)
            .toSet()
            .toList() ??
        <int>[];
    rawDays.sort();
    final label = (map['label'] as String? ?? 'Study Block').trim();
    return StudyScheduleWindow(
      id: id,
      label: label.isEmpty ? 'Study Block' : label,
      startTod: startTod,
      endTod: endTod,
      mode: mode,
      usePomodoro: map['usePomodoro'] as bool? ?? false,
      daysOfWeek: rawDays.isNotEmpty ? rawDays : const [1, 2, 3, 4, 5, 6, 7],
      isEnabled: map['isEnabled'] as bool? ?? true,
    );
  }
}

class StudyConfig {
  static const String youtubeModeAllowlist = 'allowlist';
  static const String youtubeModeBlocklist = 'blocklist';

  final bool youtubeStudyEnabled;
  final String youtubeFilterMode;
  final List<String> allowedYoutubeChannelIds;
  final List<String> allowedYoutubeHandles;
  final List<String> allowedYoutubeChannelNames;
  final List<String> blockedYoutubeChannelIds;
  final List<String> blockedYoutubeHandles;
  final List<String> blockedYoutubeChannelNames;
  final List<YoutubeChannelEntry> youtubeSavedChannels;
  final bool youtubeBlockUnreadableMetadata;
  final bool youtubeBlockHomeScreen;
  final bool youtubeBlockPipOutsideApp;
  final bool youtubeBlockComments;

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
  final bool keepBottomBarBlockedInApps;
  final bool focusBlackoutLauncherEnabled;
  final bool blockPowerMenuDuringFocus;
  final bool autostartOnBoot;
  final bool floatingTimerEnabled;
  final bool floatingBrainDumpEnabled;

  // ADHD-I / OCD / Anxious Attachment supports (no background music; user uses Spotify)
  final bool transitionWarningsEnabled;
  final bool antiDriftPulseEnabled;
  final int antiDriftPulseMins;
  final String ifThenCue;
  final bool settingsEditCooldownEnabled;
  final int settingsEditMaxPerDay;
  final bool chatReopenCooldownEnabled;
  final int chatReopenCooldownMins;
  final bool topThreeTodosOnly;
  final String activeSubjectTag;
  final List<String> customSubjects;

  // Per-mode notification panel / Control Center blocking
  final bool blockNotificationShadeInFocus;
  final bool blockNotificationShadeInPomodoro;
  final bool blockNotificationShadeInOffline;

  // Fixed Mandatory Study Schedules (auto-start normal Online Focus or Offline Learning)
  final List<StudyScheduleWindow> studySchedules;

  final bool morningPlannerEnabled;
  final int morningPlannerTod;
  final bool morningAnkiMandatory;
  final String morningAnkiDeckName;
  final int morningAnkiDeckId;
  final int morningAnkiDurationMins;
  final List<String> morningAnkiAllowlist;

  static const List<String> defaultSubjects = [
    'Class 11',
    'JLPT N4',
    'Error Review',
    'Revision',
  ];

  List<String> get availableSubjects =>
      customSubjects.isNotEmpty ? customSubjects : defaultSubjects;

  const StudyConfig({
    this.youtubeStudyEnabled = false,
    this.youtubeFilterMode = youtubeModeAllowlist,
    this.allowedYoutubeChannelIds = const [],
    this.allowedYoutubeHandles = const [],
    this.allowedYoutubeChannelNames = const [],
    this.blockedYoutubeChannelIds = const [],
    this.blockedYoutubeHandles = const [],
    this.blockedYoutubeChannelNames = const [],
    this.youtubeSavedChannels = const [],
    this.youtubeBlockUnreadableMetadata = false,
    this.youtubeBlockHomeScreen = true,
    this.youtubeBlockPipOutsideApp = true,
    this.youtubeBlockComments = true,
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
    this.keepBottomBarBlockedInApps = false,
    this.focusBlackoutLauncherEnabled = false,
    this.blockPowerMenuDuringFocus = true,
    this.autostartOnBoot = true,
    this.floatingTimerEnabled = true,
    this.floatingBrainDumpEnabled = true,
    this.transitionWarningsEnabled = true,
    this.antiDriftPulseEnabled = true,
    this.antiDriftPulseMins = 15,
    this.ifThenCue = '',
    this.settingsEditCooldownEnabled = false,
    this.settingsEditMaxPerDay = 2,
    this.chatReopenCooldownEnabled = false,
    this.chatReopenCooldownMins = 10,
    this.topThreeTodosOnly = true,
    this.activeSubjectTag = 'Class 11',
    this.customSubjects = defaultSubjects,
    this.blockNotificationShadeInFocus = false,
    this.blockNotificationShadeInPomodoro = false,
    this.blockNotificationShadeInOffline = false,
    this.studySchedules = const [],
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
    String? youtubeFilterMode,
    List<String>? allowedYoutubeChannelIds,
    List<String>? allowedYoutubeHandles,
    List<String>? allowedYoutubeChannelNames,
    List<String>? blockedYoutubeChannelIds,
    List<String>? blockedYoutubeHandles,
    List<String>? blockedYoutubeChannelNames,
    List<YoutubeChannelEntry>? youtubeSavedChannels,
    bool? youtubeBlockUnreadableMetadata,
    bool? youtubeBlockHomeScreen,
    bool? youtubeBlockPipOutsideApp,
    bool? youtubeBlockComments,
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
    bool? keepBottomBarBlockedInApps,
    bool? focusBlackoutLauncherEnabled,
    bool? blockPowerMenuDuringFocus,
    bool? autostartOnBoot,
    bool? floatingTimerEnabled,
    bool? floatingBrainDumpEnabled,
    bool? transitionWarningsEnabled,
    bool? antiDriftPulseEnabled,
    int? antiDriftPulseMins,
    String? ifThenCue,
    bool? settingsEditCooldownEnabled,
    int? settingsEditMaxPerDay,
    bool? chatReopenCooldownEnabled,
    int? chatReopenCooldownMins,
    bool? topThreeTodosOnly,
    String? activeSubjectTag,
    List<String>? customSubjects,
    bool? blockNotificationShadeInFocus,
    bool? blockNotificationShadeInPomodoro,
    bool? blockNotificationShadeInOffline,
    List<StudyScheduleWindow>? studySchedules,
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
        youtubeFilterMode: youtubeFilterMode ?? this.youtubeFilterMode,
        allowedYoutubeChannelIds:
            allowedYoutubeChannelIds ?? this.allowedYoutubeChannelIds,
        allowedYoutubeHandles:
            allowedYoutubeHandles ?? this.allowedYoutubeHandles,
        allowedYoutubeChannelNames:
            allowedYoutubeChannelNames ?? this.allowedYoutubeChannelNames,
        blockedYoutubeChannelIds:
            blockedYoutubeChannelIds ?? this.blockedYoutubeChannelIds,
        blockedYoutubeHandles:
            blockedYoutubeHandles ?? this.blockedYoutubeHandles,
        blockedYoutubeChannelNames:
            blockedYoutubeChannelNames ?? this.blockedYoutubeChannelNames,
        youtubeSavedChannels:
            youtubeSavedChannels ?? this.youtubeSavedChannels,
        youtubeBlockUnreadableMetadata: youtubeBlockUnreadableMetadata ??
            this.youtubeBlockUnreadableMetadata,
        youtubeBlockHomeScreen:
            youtubeBlockHomeScreen ?? this.youtubeBlockHomeScreen,
        youtubeBlockPipOutsideApp:
            youtubeBlockPipOutsideApp ?? this.youtubeBlockPipOutsideApp,
        youtubeBlockComments:
            youtubeBlockComments ?? this.youtubeBlockComments,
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
        keepBottomBarBlockedInApps:
            keepBottomBarBlockedInApps ?? this.keepBottomBarBlockedInApps,
        focusBlackoutLauncherEnabled:
            focusBlackoutLauncherEnabled ?? this.focusBlackoutLauncherEnabled,
        blockPowerMenuDuringFocus:
            blockPowerMenuDuringFocus ?? this.blockPowerMenuDuringFocus,
        autostartOnBoot: autostartOnBoot ?? this.autostartOnBoot,
        floatingTimerEnabled: floatingTimerEnabled ?? this.floatingTimerEnabled,
        floatingBrainDumpEnabled:
            floatingBrainDumpEnabled ?? this.floatingBrainDumpEnabled,
        transitionWarningsEnabled:
            transitionWarningsEnabled ?? this.transitionWarningsEnabled,
        antiDriftPulseEnabled:
            antiDriftPulseEnabled ?? this.antiDriftPulseEnabled,
        antiDriftPulseMins: antiDriftPulseMins ?? this.antiDriftPulseMins,
        ifThenCue: ifThenCue ?? this.ifThenCue,
        settingsEditCooldownEnabled:
            settingsEditCooldownEnabled ?? this.settingsEditCooldownEnabled,
        settingsEditMaxPerDay:
            settingsEditMaxPerDay ?? this.settingsEditMaxPerDay,
        chatReopenCooldownEnabled:
            chatReopenCooldownEnabled ?? this.chatReopenCooldownEnabled,
        chatReopenCooldownMins:
            chatReopenCooldownMins ?? this.chatReopenCooldownMins,
        topThreeTodosOnly: topThreeTodosOnly ?? this.topThreeTodosOnly,
        activeSubjectTag: activeSubjectTag ?? this.activeSubjectTag,
        customSubjects: customSubjects ?? this.customSubjects,
        blockNotificationShadeInFocus:
            blockNotificationShadeInFocus ?? this.blockNotificationShadeInFocus,
        blockNotificationShadeInPomodoro: blockNotificationShadeInPomodoro ??
            this.blockNotificationShadeInPomodoro,
        blockNotificationShadeInOffline: blockNotificationShadeInOffline ??
            this.blockNotificationShadeInOffline,
        studySchedules: studySchedules ?? this.studySchedules,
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
        'youtubeFilterMode': youtubeFilterMode,
        'allowedYoutubeChannelIds': allowedYoutubeChannelIds,
        'allowedYoutubeHandles': allowedYoutubeHandles,
        'allowedYoutubeChannelNames': allowedYoutubeChannelNames,
        'blockedYoutubeChannelIds': blockedYoutubeChannelIds,
        'blockedYoutubeHandles': blockedYoutubeHandles,
        'blockedYoutubeChannelNames': blockedYoutubeChannelNames,
        'youtubeSavedChannels':
            youtubeSavedChannels.map((e) => e.toJson()).toList(),
        'youtubeBlockUnreadableMetadata': youtubeBlockUnreadableMetadata,
        'youtubeBlockHomeScreen': youtubeBlockHomeScreen,
        'youtubeBlockPipOutsideApp': youtubeBlockPipOutsideApp,
        'youtubeBlockComments': youtubeBlockComments,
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
        'keepBottomBarBlockedInApps': keepBottomBarBlockedInApps,
        'focusBlackoutLauncherEnabled': focusBlackoutLauncherEnabled,
        'blockPowerMenuDuringFocus': blockPowerMenuDuringFocus,
        'autostartOnBoot': autostartOnBoot,
        'floatingTimerEnabled': floatingTimerEnabled,
        'floatingBrainDumpEnabled': floatingBrainDumpEnabled,
        'transitionWarningsEnabled': transitionWarningsEnabled,
        'antiDriftPulseEnabled': antiDriftPulseEnabled,
        'antiDriftPulseMins': antiDriftPulseMins,
        'ifThenCue': ifThenCue,
        'settingsEditCooldownEnabled': settingsEditCooldownEnabled,
        'settingsEditMaxPerDay': settingsEditMaxPerDay,
        'chatReopenCooldownEnabled': chatReopenCooldownEnabled,
        'chatReopenCooldownMins': chatReopenCooldownMins,
        'topThreeTodosOnly': topThreeTodosOnly,
        'activeSubjectTag': activeSubjectTag,
        'customSubjects': customSubjects,
        'blockNotificationShadeInFocus': blockNotificationShadeInFocus,
        'blockNotificationShadeInPomodoro': blockNotificationShadeInPomodoro,
        'blockNotificationShadeInOffline': blockNotificationShadeInOffline,
        'studySchedules': studySchedules.map((e) => e.toJson()).toList(),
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
      final filterMode = map['youtubeFilterMode'] == youtubeModeBlocklist
          ? youtubeModeBlocklist
          : youtubeModeAllowlist;
      final savedRaw = map['youtubeSavedChannels'];
      final savedChannels = <YoutubeChannelEntry>[];
      if (savedRaw is List) {
        for (final item in savedRaw) {
          if (item is Map) {
            savedChannels.add(
              YoutubeChannelEntry.fromJson(Map<String, dynamic>.from(item)),
            );
          }
        }
      }
      final schedulesRaw = map['studySchedules'];
      final schedules = <StudyScheduleWindow>[];
      if (schedulesRaw is List) {
        for (final item in schedulesRaw.take(12)) {
          if (item is Map) {
            final parsed = StudyScheduleWindow.fromJson(
              Map<String, dynamic>.from(item),
            );
            if (parsed != null) schedules.add(parsed);
          }
        }
      }
      return StudyConfig(
        youtubeStudyEnabled: map['youtubeStudyEnabled'] as bool? ?? false,
        youtubeFilterMode: filterMode,
        allowedYoutubeChannelIds:
            (map['allowedYoutubeChannelIds'] as List?)?.cast<String>() ??
                const [],
        allowedYoutubeHandles:
            (map['allowedYoutubeHandles'] as List?)?.cast<String>() ?? const [],
        allowedYoutubeChannelNames:
            (map['allowedYoutubeChannelNames'] as List?)?.cast<String>() ??
                const [],
        blockedYoutubeChannelIds:
            (map['blockedYoutubeChannelIds'] as List?)?.cast<String>() ??
                const [],
        blockedYoutubeHandles:
            (map['blockedYoutubeHandles'] as List?)?.cast<String>() ?? const [],
        blockedYoutubeChannelNames:
            (map['blockedYoutubeChannelNames'] as List?)?.cast<String>() ??
                const [],
        youtubeSavedChannels: savedChannels,
        youtubeBlockUnreadableMetadata:
            map['youtubeBlockUnreadableMetadata'] as bool? ?? false,
        youtubeBlockHomeScreen: map['youtubeBlockHomeScreen'] as bool? ?? true,
        youtubeBlockPipOutsideApp:
            map['youtubeBlockPipOutsideApp'] as bool? ?? true,
        youtubeBlockComments: map['youtubeBlockComments'] as bool? ?? true,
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
        keepBottomBarBlockedInApps:
            map['keepBottomBarBlockedInApps'] as bool? ?? false,
        focusBlackoutLauncherEnabled:
            map['focusBlackoutLauncherEnabled'] as bool? ?? false,
        blockPowerMenuDuringFocus:
            map['blockPowerMenuDuringFocus'] as bool? ?? true,
        autostartOnBoot: map['autostartOnBoot'] as bool? ?? true,
        floatingTimerEnabled: map['floatingTimerEnabled'] as bool? ?? true,
        floatingBrainDumpEnabled:
            map['floatingBrainDumpEnabled'] as bool? ?? true,
        transitionWarningsEnabled:
            map['transitionWarningsEnabled'] as bool? ?? true,
        antiDriftPulseEnabled: map['antiDriftPulseEnabled'] as bool? ?? true,
        antiDriftPulseMins:
            ((map['antiDriftPulseMins'] as num?)?.toInt() ?? 15).clamp(10, 45).toInt(),
        ifThenCue: map['ifThenCue'] as String? ?? '',
        settingsEditCooldownEnabled:
            map['settingsEditCooldownEnabled'] as bool? ?? false,
        settingsEditMaxPerDay:
            ((map['settingsEditMaxPerDay'] as num?)?.toInt() ?? 2).clamp(1, 5).toInt(),
        chatReopenCooldownEnabled:
            map['chatReopenCooldownEnabled'] as bool? ?? false,
        chatReopenCooldownMins:
            ((map['chatReopenCooldownMins'] as num?)?.toInt() ?? 10).clamp(2, 30).toInt(),
        topThreeTodosOnly: map['topThreeTodosOnly'] as bool? ?? true,
        customSubjects: _parseSubjects(map['customSubjects']),
        activeSubjectTag:
            (map['activeSubjectTag'] as String?)?.trim().isNotEmpty == true
                ? (map['activeSubjectTag'] as String).trim()
                : _parseSubjects(map['customSubjects']).first,
        blockNotificationShadeInFocus:
            map['blockNotificationShadeInFocus'] as bool? ?? false,
        blockNotificationShadeInPomodoro:
            map['blockNotificationShadeInPomodoro'] as bool? ?? false,
        blockNotificationShadeInOffline:
            map['blockNotificationShadeInOffline'] as bool? ?? false,
        studySchedules: schedules,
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

  static List<String> _parseSubjects(dynamic raw) {
    if (raw is! List) return defaultSubjects;
    final out = <String>[];
    for (final item in raw) {
      final s = item?.toString().trim() ?? '';
      if (s.isNotEmpty && !out.any((e) => e.toLowerCase() == s.toLowerCase())) {
        out.add(s);
      }
    }
    return out.isNotEmpty ? out : defaultSubjects;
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

  /// Returns a copy whose work/break rounds fit within [totalMinutes].
  /// Keeps configured workMinutes/breakMinutes whenever at least one full work round fits.
  PomodoroState fitForWindowMinutes(int totalMinutes) {
    final safeTotal = totalMinutes.clamp(1, 720).toInt();
    final safeWork = workMinutes.clamp(1, 180).toInt();
    final safeBreak = breakMinutes.clamp(0, 60).toInt();
    if (safeTotal < safeWork) {
      return copyWith(workMinutes: safeTotal, totalRounds: 1);
    }
    final cycle = safeWork + safeBreak;
    final rounds = ((safeTotal + safeBreak) ~/ (cycle > 0 ? cycle : safeWork))
        .clamp(1, 12)
        .toInt();
    return copyWith(totalRounds: rounds);
  }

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
    return diff > 0 ? ((diff + 999) ~/ 1000) : 0;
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
  final String? completedDateKey;
  final int? dueEpochMs;
  final int durationMinutes;
  final int? calendarEventId;
  final bool fromCalendar;

  const DailyTodoItem({
    required this.id,
    required this.title,
    this.isDone = false,
    required this.createdAtMs,
    this.completedDateKey,
    this.dueEpochMs,
    this.durationMinutes = 30,
    this.calendarEventId,
    this.fromCalendar = false,
  });

  /// Match the widget: earliest deadlines first, with stable order for ties.
  static List<DailyTodoItem> pendingByDeadline(List<DailyTodoItem> tasks) {
    final entries = tasks.indexed.where((entry) => !entry.$2.isDone).toList();
    entries.sort((a, b) {
      final first = a.$2.dueEpochMs ?? 0;
      final second = b.$2.dueEpochMs ?? 0;
      if (first > 0 && second > 0 && first != second) {
        return first.compareTo(second);
      }
      if ((first > 0) != (second > 0)) return first > 0 ? -1 : 1;
      return a.$1.compareTo(b.$1);
    });
    return entries.map((entry) => entry.$2).toList();
  }

  String? get formattedDueTime {
    final ms = dueEpochMs;
    if (ms == null || ms <= 0 || ms > 8640000000000000) return null;
    final dt = DateTime.fromMillisecondsSinceEpoch(ms);
    final now = DateTime.now();
    final hh = dt.hour.toString().padLeft(2, '0');
    final mm = dt.minute.toString().padLeft(2, '0');
    final isToday =
        dt.year == now.year && dt.month == now.month && dt.day == now.day;
    final tomorrow = now.copyWith(day: now.day + 1);
    final isTomorrow = dt.year == tomorrow.year &&
        dt.month == tomorrow.month &&
        dt.day == tomorrow.day;
    if (isToday) return 'Today • $hh:$mm';
    if (isTomorrow) return 'Tomorrow • $hh:$mm';
    const months = [
      'Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun',
      'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec',
    ];
    return '${dt.day} ${months[dt.month - 1]} • $hh:$mm';
  }

  DailyTodoItem copyWith({
    String? title,
    bool? isDone,
    String? completedDateKey,
    bool clearCompletedDate = false,
    int? dueEpochMs,
    bool clearDueDate = false,
    int? durationMinutes,
    int? calendarEventId,
    bool clearCalendarLink = false,
    bool? fromCalendar,
  }) =>
      DailyTodoItem(
        id: id,
        title: title ?? this.title,
        isDone: isDone ?? this.isDone,
        createdAtMs: createdAtMs,
        completedDateKey:
            clearCompletedDate ? null : (completedDateKey ?? this.completedDateKey),
        dueEpochMs: clearDueDate ? null : (dueEpochMs ?? this.dueEpochMs),
        durationMinutes: durationMinutes ?? this.durationMinutes,
        calendarEventId: clearCalendarLink
            ? null
            : (calendarEventId ?? this.calendarEventId),
        fromCalendar: fromCalendar ?? this.fromCalendar,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'title': title,
        'isDone': isDone,
        'createdAtMs': createdAtMs,
        if (completedDateKey != null) 'completedDateKey': completedDateKey,
        if (dueEpochMs != null) 'dueEpochMs': dueEpochMs,
        'durationMinutes': durationMinutes,
        if (calendarEventId != null) 'calendarEventId': calendarEventId,
        if (fromCalendar) 'fromCalendar': fromCalendar,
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
          completedDateKey: m['completedDateKey'] as String?,
          dueEpochMs: (m['dueEpochMs'] as num?)?.toInt(),
          durationMinutes:
              ((m['durationMinutes'] as num?)?.toInt() ?? 30).clamp(5, 720).toInt(),
          calendarEventId: (m['calendarEventId'] as num?)?.toInt(),
          fromCalendar: m['fromCalendar'] as bool? ?? false,
        );
      }).toList();
    } catch (_) {
      return [];
    }
  }
}

class BrainDumpItem {
  static const List<String> validTags = ['Idea', 'Mistake', 'Kanji'];

  final String id;
  final String text;
  final String tag;
  final int createdAtMs;
  final bool archived;

  const BrainDumpItem({
    required this.id,
    required this.text,
    this.tag = 'Idea',
    required this.createdAtMs,
    this.archived = false,
  });

  BrainDumpItem copyWith({bool? archived, String? tag}) => BrainDumpItem(
        id: id,
        text: text,
        tag: tag ?? this.tag,
        createdAtMs: createdAtMs,
        archived: archived ?? this.archived,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'text': text,
        'tag': tag,
        'createdAtMs': createdAtMs,
        'archived': archived,
      };

  static BrainDumpItem fromJson(Map<String, dynamic> map) {
    final rawTag = map['tag'] as String? ?? 'Idea';
    return BrainDumpItem(
      id: map['id'] as String? ?? '',
      text: map['text'] as String? ?? '',
      tag: validTags.contains(rawTag) ? rawTag : 'Idea',
      createdAtMs: (map['createdAtMs'] as num?)?.toInt() ?? 0,
      archived: map['archived'] as bool? ?? false,
    );
  }
}

class DelayVaultItem {
  final String id;
  final String draftText;
  final int createdAtMs;
  final int unlockAtMs;

  const DelayVaultItem({
    required this.id,
    required this.draftText,
    required this.createdAtMs,
    required this.unlockAtMs,
  });

  bool isUnlockedAt(int nowMs) => nowMs >= unlockAtMs;

  int remainingSecondsAt(int nowMs) =>
      nowMs >= unlockAtMs ? 0 : ((unlockAtMs - nowMs) + 999) ~/ 1000;

  Map<String, dynamic> toJson() => {
        'id': id,
        'draftText': draftText,
        'createdAtMs': createdAtMs,
        'unlockAtMs': unlockAtMs,
      };

  static DelayVaultItem fromJson(Map<String, dynamic> map) => DelayVaultItem(
        id: map['id'] as String? ?? '',
        draftText: map['draftText'] as String? ?? '',
        createdAtMs: (map['createdAtMs'] as num?)?.toInt() ?? 0,
        unlockAtMs: (map['unlockAtMs'] as num?)?.toInt() ?? 0,
      );
}

class StudyReward {
  final String id;
  final String title;
  final String description;
  final int xpRequired;
  final String iconLabel;

  const StudyReward({
    required this.id,
    required this.title,
    required this.description,
    required this.xpRequired,
    required this.iconLabel,
  });

  static const List<StudyReward> catalog = [
    StudyReward(
      id: 'first_step',
      title: 'First Tiny Step',
      description: 'Started small and showed up today.',
      xpRequired: 15,
      iconLabel: '🌱',
    ),
    StudyReward(
      id: 'calm_catcher',
      title: 'Thought Catcher',
      description: 'Parked distractions in Brain Dump instead of spiralling.',
      xpRequired: 50,
      iconLabel: '🫧',
    ),
    StudyReward(
      id: 'steady_spark',
      title: 'Steady Spark',
      description: 'Gentle consistency beats perfection.',
      xpRequired: 120,
      iconLabel: '✨',
    ),
    StudyReward(
      id: 'focus_explorer',
      title: 'Focus Explorer',
      description: 'Built momentum across calm focus blocks.',
      xpRequired: 250,
      iconLabel: '🧭',
    ),
    StudyReward(
      id: 'rest_guardian',
      title: 'Kind Boundary',
      description: 'Balanced effort with honest rest.',
      xpRequired: 450,
      iconLabel: '🌙',
    ),
    StudyReward(
      id: 'quiet_architect',
      title: 'Quiet Architect',
      description: 'Designed a gentler, steadier study life.',
      xpRequired: 800,
      iconLabel: '🏔️',
    ),
  ];
}

class StudyProgress {
  static const List<String> subjectTags = [
    'Class 11',
    'JLPT N4',
    'Error Review',
    'Revision',
  ];

  final Map<String, int> todoHeatmap;
  final int dailyTodoGoal;
  final int streakCurrent;
  final int streakLongest;
  final String streakLastActiveDate;
  final int streakGraceDaysLeft;
  final String streakGraceWeekKey;
  final int xpTotal;
  final List<String> rewardedTaskIds;
  final List<String> unlockedRewards;
  final String doneForTodayDateKey;
  final String lastDoneRewardDateKey;
  final String calmAnchorNote;
  final List<BrainDumpItem> brainDumpItems;
  final Map<String, int> subjectFocusMinutes;
  final Map<String, int> dailyFocusMinutes;
  final Map<String, Map<String, int>> dailySubjectMinutes;
  final List<DelayVaultItem> delayVaultItems;
  final String settingsEditsDateKey;
  final int settingsEditsCount;

  static const List<String> quickSubjectSuggestions = [
    'Maths',
    'Physics',
    'Chemistry',
    'Japanese',
    'Hindi',
    'English',
  ];

  static const String defaultAnchor =
      'I am safe to go at a gentle pace. One tiny step is enough right now.';

  const StudyProgress({
    this.todoHeatmap = const {},
    this.dailyTodoGoal = 3,
    this.streakCurrent = 0,
    this.streakLongest = 0,
    this.streakLastActiveDate = '',
    this.streakGraceDaysLeft = 2,
    this.streakGraceWeekKey = '',
    this.xpTotal = 0,
    this.rewardedTaskIds = const [],
    this.unlockedRewards = const [],
    this.doneForTodayDateKey = '',
    this.lastDoneRewardDateKey = '',
    this.calmAnchorNote = defaultAnchor,
    this.brainDumpItems = const [],
    this.subjectFocusMinutes = const {},
    this.dailyFocusMinutes = const {},
    this.dailySubjectMinutes = const {},
    this.delayVaultItems = const [],
    this.settingsEditsDateKey = '',
    this.settingsEditsCount = 0,
  });

  int get level => (xpTotal ~/ 100) + 1;
  int get xpIntoLevel => xpTotal % 100;
  int get totalSubjectFocusMinutes =>
      subjectFocusMinutes.values.fold(0, (sum, mins) => sum + (mins > 0 ? mins : 0));

  static String formatMinutes(int minutes) {
    final safe = minutes < 0 ? 0 : minutes;
    final h = safe ~/ 60;
    final m = safe % 60;
    if (h == 0) return '${m}m';
    if (m == 0) return '${h}h';
    return '${h}h ${m}m';
  }

  static String monthPrefixOf(int year, int month) =>
      '${year.toString().padLeft(4, '0')}-${month.toString().padLeft(2, '0')}-';

  int focusedMinutesOn(String dateKey) {
    final direct = dailyFocusMinutes[dateKey] ?? 0;
    if (direct > 0) return direct;
    final bySubject = dailySubjectMinutes[dateKey];
    if (bySubject == null) return 0;
    return bySubject.values.fold(0, (sum, v) => sum + (v > 0 ? v : 0));
  }

  Map<String, int> subjectMinutesOn(String dateKey) =>
      dailySubjectMinutes[dateKey] ?? const {};

  int focusedMinutesInMonth(int year, int month) {
    final prefix = monthPrefixOf(year, month);
    var total = 0;
    dailyFocusMinutes.forEach((k, v) {
      if (k.startsWith(prefix) && v > 0) total += v;
    });
    return total;
  }

  int tasksDoneInMonth(int year, int month) {
    final prefix = monthPrefixOf(year, month);
    var total = 0;
    todoHeatmap.forEach((k, v) {
      if (k.startsWith(prefix) && v > 0) total += v;
    });
    return total;
  }

  int activeDaysInMonth(int year, int month) {
    final prefix = monthPrefixOf(year, month);
    final days = <String>{};
    todoHeatmap.forEach((k, v) {
      if (k.startsWith(prefix) && v > 0) days.add(k);
    });
    dailyFocusMinutes.forEach((k, v) {
      if (k.startsWith(prefix) && v > 0) days.add(k);
    });
    return days.length;
  }

  int bestDayFocusMinutesInMonth(int year, int month) {
    final prefix = monthPrefixOf(year, month);
    var best = 0;
    dailyFocusMinutes.forEach((k, v) {
      if (k.startsWith(prefix) && v > best) best = v;
    });
    return best;
  }

  Map<String, int> subjectMinutesInMonth(int year, int month) {
    final prefix = monthPrefixOf(year, month);
    final out = <String, int>{};
    dailySubjectMinutes.forEach((dateKey, subMap) {
      if (!dateKey.startsWith(prefix)) return;
      subMap.forEach((subject, mins) {
        if (mins > 0) out[subject] = (out[subject] ?? 0) + mins;
      });
    });
    return out;
  }

  int settingsEditsToday(String todayKey) =>
      settingsEditsDateKey == todayKey ? settingsEditsCount : 0;

  static String dateKeyOf(DateTime dt) =>
      '${dt.year.toString().padLeft(4, '0')}-${dt.month.toString().padLeft(2, '0')}-${dt.day.toString().padLeft(2, '0')}';

  static String weekKeyOf(DateTime dt) {
    final monday = DateTime(dt.year, dt.month, dt.day)
        .subtract(Duration(days: dt.weekday - 1));
    return dateKeyOf(monday);
  }

  int countForDate(String dateKey) => todoHeatmap[dateKey] ?? 0;

  StudyProgress copyWith({
    Map<String, int>? todoHeatmap,
    int? dailyTodoGoal,
    int? streakCurrent,
    int? streakLongest,
    String? streakLastActiveDate,
    int? streakGraceDaysLeft,
    String? streakGraceWeekKey,
    int? xpTotal,
    List<String>? rewardedTaskIds,
    List<String>? unlockedRewards,
    String? doneForTodayDateKey,
    String? lastDoneRewardDateKey,
    String? calmAnchorNote,
    List<BrainDumpItem>? brainDumpItems,
    Map<String, int>? subjectFocusMinutes,
    Map<String, int>? dailyFocusMinutes,
    Map<String, Map<String, int>>? dailySubjectMinutes,
    List<DelayVaultItem>? delayVaultItems,
    String? settingsEditsDateKey,
    int? settingsEditsCount,
  }) =>
      StudyProgress(
        todoHeatmap: todoHeatmap ?? this.todoHeatmap,
        dailyTodoGoal: (dailyTodoGoal ?? this.dailyTodoGoal).clamp(1, 12).toInt(),
        streakCurrent: streakCurrent ?? this.streakCurrent,
        streakLongest: streakLongest ?? this.streakLongest,
        streakLastActiveDate: streakLastActiveDate ?? this.streakLastActiveDate,
        streakGraceDaysLeft:
            (streakGraceDaysLeft ?? this.streakGraceDaysLeft).clamp(0, 2).toInt(),
        streakGraceWeekKey: streakGraceWeekKey ?? this.streakGraceWeekKey,
        xpTotal: (xpTotal ?? this.xpTotal) < 0 ? 0 : (xpTotal ?? this.xpTotal),
        rewardedTaskIds: rewardedTaskIds ?? this.rewardedTaskIds,
        unlockedRewards: unlockedRewards ?? this.unlockedRewards,
        doneForTodayDateKey: doneForTodayDateKey ?? this.doneForTodayDateKey,
        lastDoneRewardDateKey: lastDoneRewardDateKey ?? this.lastDoneRewardDateKey,
        calmAnchorNote: calmAnchorNote ?? this.calmAnchorNote,
        brainDumpItems: brainDumpItems ?? this.brainDumpItems,
        subjectFocusMinutes: subjectFocusMinutes ?? this.subjectFocusMinutes,
        dailyFocusMinutes: dailyFocusMinutes ?? this.dailyFocusMinutes,
        dailySubjectMinutes: dailySubjectMinutes ?? this.dailySubjectMinutes,
        delayVaultItems: delayVaultItems ?? this.delayVaultItems,
        settingsEditsDateKey: settingsEditsDateKey ?? this.settingsEditsDateKey,
        settingsEditsCount: settingsEditsCount ?? this.settingsEditsCount,
      );

  /// Updates the compassionate streak using up to 2 weekly rest/grace days so
  /// an off day never triggers an all-or-nothing reset spiral.
  StudyProgress withCompassionateActivity(DateTime today) {
    final todayKey = dateKeyOf(today);
    final thisWeek = weekKeyOf(today);
    var graceLeft =
        streakGraceWeekKey == thisWeek ? streakGraceDaysLeft : 2;
    var nextStreak = streakCurrent;

    if (streakLastActiveDate == todayKey) {
      return copyWith(
        streakGraceWeekKey: thisWeek,
        streakGraceDaysLeft: graceLeft,
      );
    }

    if (streakLastActiveDate.isEmpty) {
      nextStreak = 1;
    } else {
      final last = DateTime.tryParse(streakLastActiveDate);
      if (last == null) {
        nextStreak = 1;
      } else {
        final dayDiff = DateTime.utc(today.year, today.month, today.day)
            .difference(DateTime.utc(last.year, last.month, last.day))
            .inDays;
        if (dayDiff <= 0) {
          return copyWith(
            streakGraceWeekKey: thisWeek,
            streakGraceDaysLeft: graceLeft,
          );
        } else if (dayDiff == 1) {
          nextStreak = streakCurrent + 1;
        } else {
          final missedDays = dayDiff - 1;
          if (missedDays <= graceLeft) {
            graceLeft -= missedDays;
            nextStreak = streakCurrent + 1;
          } else {
            // Soft restart: always preserve longestStreak and XP.
            nextStreak = 1;
          }
        }
      }
    }

    return copyWith(
      streakCurrent: nextStreak,
      streakLongest: nextStreak > streakLongest ? nextStreak : streakLongest,
      streakLastActiveDate: todayKey,
      streakGraceWeekKey: thisWeek,
      streakGraceDaysLeft: graceLeft,
    );
  }

  StudyProgress withUnlockedRewards() {
    final unlocked = {...unlockedRewards};
    for (final reward in StudyReward.catalog) {
      if (xpTotal >= reward.xpRequired) unlocked.add(reward.id);
    }
    return copyWith(unlockedRewards: unlocked.toList());
  }

  Map<String, dynamic> toJson() => {
        'todoHeatmap': todoHeatmap,
        'dailyTodoGoal': dailyTodoGoal,
        'streakCurrent': streakCurrent,
        'streakLongest': streakLongest,
        'streakLastActiveDate': streakLastActiveDate,
        'streakGraceDaysLeft': streakGraceDaysLeft,
        'streakGraceWeekKey': streakGraceWeekKey,
        'xpTotal': xpTotal,
        'rewardedTaskIds': rewardedTaskIds,
        'unlockedRewards': unlockedRewards,
        'doneForTodayDateKey': doneForTodayDateKey,
        'lastDoneRewardDateKey': lastDoneRewardDateKey,
        'calmAnchorNote': calmAnchorNote,
        'brainDumpItems': brainDumpItems.map((e) => e.toJson()).toList(),
        'subjectFocusMinutes': subjectFocusMinutes,
        'dailyFocusMinutes': dailyFocusMinutes,
        'dailySubjectMinutes': dailySubjectMinutes,
        'delayVaultItems': delayVaultItems.map((e) => e.toJson()).toList(),
        'settingsEditsDateKey': settingsEditsDateKey,
        'settingsEditsCount': settingsEditsCount,
      };

  static StudyProgress fromJsonString(String raw) {
    if (raw.isEmpty || raw == '{}') return const StudyProgress();
    try {
      final map = jsonDecode(raw) as Map<String, dynamic>;
      final rawHeatmap = (map['todoHeatmap'] as Map?) ?? {};
      final heatmap = <String, int>{};
      rawHeatmap.forEach((k, v) {
        final key = k.toString();
        final count = (v as num?)?.toInt() ?? 0;
        if (count > 0) heatmap[key] = count;
      });
      final rawDumps = (map['brainDumpItems'] as List?) ?? [];
      final dumps = rawDumps
          .whereType<Map<String, dynamic>>()
          .map(BrainDumpItem.fromJson)
          .where((e) => e.text.trim().isNotEmpty)
          .toList();
      final rawSubjects = (map['subjectFocusMinutes'] as Map?) ?? {};
      final subjectMins = <String, int>{};
      rawSubjects.forEach((k, v) {
        final mins = (v as num?)?.toInt() ?? 0;
        if (mins > 0) subjectMins[k.toString()] = mins;
      });
      final rawDailyFocus = (map['dailyFocusMinutes'] as Map?) ?? {};
      final dailyFocus = <String, int>{};
      rawDailyFocus.forEach((k, v) {
        final mins = (v as num?)?.toInt() ?? 0;
        if (mins > 0) dailyFocus[k.toString()] = mins;
      });
      final rawDailySubjects = (map['dailySubjectMinutes'] as Map?) ?? {};
      final dailySubjects = <String, Map<String, int>>{};
      rawDailySubjects.forEach((dateKey, subVal) {
        if (subVal is Map) {
          final inner = <String, int>{};
          subVal.forEach((sk, sv) {
            final mins = (sv as num?)?.toInt() ?? 0;
            if (mins > 0) inner[sk.toString()] = mins;
          });
          if (inner.isNotEmpty) dailySubjects[dateKey.toString()] = inner;
        }
      });
      final rawVault = (map['delayVaultItems'] as List?) ?? [];
      final vault = rawVault
          .whereType<Map<String, dynamic>>()
          .map(DelayVaultItem.fromJson)
          .where((e) => e.draftText.trim().isNotEmpty)
          .toList();

      return StudyProgress(
        todoHeatmap: heatmap,
        dailyTodoGoal: ((map['dailyTodoGoal'] as num?)?.toInt() ?? 3).clamp(1, 12).toInt(),
        streakCurrent: (map['streakCurrent'] as num?)?.toInt() ?? 0,
        streakLongest: (map['streakLongest'] as num?)?.toInt() ?? 0,
        streakLastActiveDate: map['streakLastActiveDate'] as String? ?? '',
        streakGraceDaysLeft:
            ((map['streakGraceDaysLeft'] as num?)?.toInt() ?? 2).clamp(0, 2).toInt(),
        streakGraceWeekKey: map['streakGraceWeekKey'] as String? ?? '',
        xpTotal: (map['xpTotal'] as num?)?.toInt() ?? 0,
        rewardedTaskIds:
            (map['rewardedTaskIds'] as List?)?.cast<String>() ?? const [],
        unlockedRewards:
            (map['unlockedRewards'] as List?)?.cast<String>() ?? const [],
        doneForTodayDateKey: map['doneForTodayDateKey'] as String? ?? '',
        lastDoneRewardDateKey: map['lastDoneRewardDateKey'] as String? ??
            map['doneForTodayDateKey'] as String? ?? '',
        calmAnchorNote: (map['calmAnchorNote'] as String?)?.trim().isNotEmpty == true
            ? (map['calmAnchorNote'] as String).trim()
            : defaultAnchor,
        brainDumpItems: dumps,
        subjectFocusMinutes: subjectMins,
        dailyFocusMinutes: dailyFocus,
        dailySubjectMinutes: dailySubjects,
        delayVaultItems: vault,
        settingsEditsDateKey: map['settingsEditsDateKey'] as String? ?? '',
        settingsEditsCount: (map['settingsEditsCount'] as num?)?.toInt() ?? 0,
      );
    } catch (_) {
      return const StudyProgress();
    }
  }
}
