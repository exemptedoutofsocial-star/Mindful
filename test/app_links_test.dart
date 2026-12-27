import 'package:flutter_test/flutter_test.dart';
import 'package:mindful/config/navigation/navigation_service.dart';

void main() {
  test('widget and reminder routes are valid Mindful links', () {
    for (final target in ['study?tab=4', 'study?tab=0', 'mandatorySchedulePrompt']) {
      final uri = Uri.parse('com.mindful.android://open/$target');
      expect(NavigationService.acceptsLink(uri), isTrue);
    }
  });

  test('foreign links and setup-only routes are ignored', () {
    for (final target in [
      'https://open/study',
      'com.mindful.android://other/study',
      'com.mindful.android://open/unknown',
      'com.mindful.android://open/onboarding',
      'com.mindful.android://open/',
    ]) {
      expect(NavigationService.acceptsLink(Uri.parse(target)), isFalse);
    }
  });
}
