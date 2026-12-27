/*
 *
 *  * Copyright (c) 2024 Mindful (https://github.com/akaMrNagar/Mindful)
 *  * Author : Pawan Nagar (https://github.com/akaMrNagar)
 *  *
 *  * This source code is licensed under the GPL-2.0 license license found in the
 *  * LICENSE file in the root directory of this source tree.
 *
 */

import 'dart:async';

import 'package:app_links/app_links.dart';
import 'package:flutter/material.dart';
import 'package:flutter_animate/flutter_animate.dart';
import 'package:mindful/config/navigation/app_routes.dart';
import 'package:mindful/config/navigation/app_routes_observer.dart';
import 'package:mindful/initializer.dart';

/// A service class responsible for handling deep link and navigation to different routes externally without widget ui.
class NavigationService {
  /// Private constructor to enforce singleton pattern.
  NavigationService._();

  /// Singleton instance of the [NavigationService].
  static final NavigationService instance = NavigationService._();

  /// Global key used for navigation
  static final GlobalKey<NavigatorState> navigatorKey =
      GlobalKey<NavigatorState>();

  // NOTE: To test  => adb shell am start -W -a android.intent.action.VIEW -d "com.mindful.android://open/settings?tab=1" com.mindful.android.debug
  /// App links package instance
  final _appLinks = AppLinks();
  StreamSubscription<Uri>? _links;
  int _initialization = 0;

  static bool acceptsLink(Uri uri) =>
      uri.scheme == 'com.mindful.android' &&
      uri.authority == 'open' &&
      uri.path != AppRoutes.rootSplashPath &&
      uri.path != AppRoutes.onboardingPath &&
      AppRoutes.routes.containsKey(uri.path);

  /// Go to the initial screen after the splash screen.
  /// Forwards user to desired screen if initial deep link have path
  /// otherwise to home screen.
  ///
  /// Should be called from splash screen after authentication if access is protected
  /// or Onboarding Screen after setup
  Future<void> init({required bool showChangeLogsToo}) async {
    final generation = ++_initialization;
    await _links?.cancel();
    if (_initialization != generation) return;
    Future.delayed(10.seconds, () async {
      if (_initialization == generation) {
        await Initializer.initializeServicesAndSchedules();
      }
    });

    // app_links may deliver the launch URI both here and on the stream.
    // Buffer events until the initial route is known, then handle it once.
    Uri? pending;
    var starting = true;
    _links = _appLinks.uriLinkStream.listen((uri) {
      if (generation != _initialization || !acceptsLink(uri)) return;
      if (starting) {
        pending = uri;
        return;
      }
      _goToRoute(uri.path, parameters: uri.queryParameters);
    }, onError: (Object error) {
      debugPrint('Unable to read app link: ${error.runtimeType}');
    });

    Uri? initialUri;
    try {
      initialUri = await _appLinks.getInitialLink();
    } catch (error) {
      debugPrint('Unable to read launch link: ${error.runtimeType}');
    }
    if (generation != _initialization) return;
    final target = pending ?? initialUri;
    starting = false;
    if (target != null && acceptsLink(target)) {
      await _goToRoute(
        target.path,
        parameters: target.queryParameters,
        replaceCurrent: true,
      );
    } else {
      await _goToRoute(AppRoutes.homePath, replaceCurrent: true);
    }

    if (showChangeLogsToo) {
      await Future.delayed(5.seconds);
      if (generation == _initialization &&
          AppRoutesObserver.instance.currentRoute == AppRoutes.homePath) {
        await _goToRoute(AppRoutes.changeLogsPath);
      }
    }
  }

  /// Forwards or push the new route with the arguments based on the [replaceCurrent].
  /// It checks the current route before pushing the new route and guarantee
  /// no duplicate routes on top of each other.
  ///
  /// If [replaceCurrent] is TRUE the route is replaced otherwise pushed to the current route
  Future<void> _goToRoute(
    String routePath, {
    Map<String, String>? parameters,
    bool replaceCurrent = false,
  }) async {
    try {
      /// If mounted to any widgets
      if (!(navigatorKey.currentState?.mounted ?? false)) return;

      // Get the current route
      final currentRoute = AppRoutesObserver.instance.currentRoute;

      if (!replaceCurrent &&
          currentRoute != routePath &&
          currentRoute != AppRoutes.rootSplashPath) {
        /// Push on top
        navigatorKey.currentState?.pushNamed(
          routePath,
          arguments: parameters,
        );
      } else {
        /// Replace top
        navigatorKey.currentState?.pushReplacementNamed(
          routePath,
          arguments: parameters,
        );
      }
    } catch (e) {
      debugPrint("NavigationService._goToRoute(): Error while navigating: $e");
    }
  }
}
