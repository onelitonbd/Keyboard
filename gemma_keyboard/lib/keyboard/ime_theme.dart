import 'package:flutter/material.dart';

/// Gboard-like palette for the IME surface.
class ImeTheme {
  final Color background;
  final Color key;
  final Color keyPressed;
  final Color specialKey;
  final Color specialPressed;
  final Color keyText;
  final Color dimText;
  final Color enter;
  final Color enterIcon;
  final Color mic;
  final Color micActive;
  final Color bar;
  final Color shadow;
  final Brightness brightness;

  const ImeTheme({
    required this.background,
    required this.key,
    required this.keyPressed,
    required this.specialKey,
    required this.specialPressed,
    required this.keyText,
    required this.dimText,
    required this.enter,
    required this.enterIcon,
    required this.mic,
    required this.micActive,
    required this.bar,
    required this.shadow,
    required this.brightness,
  });

  static const light = ImeTheme(
    background: Color(0xFFDDE1E6),
    key: Color(0xFFFFFFFF),
    keyPressed: Color(0xFFCDD1D6),
    specialKey: Color(0xFFC5CAD1),
    specialPressed: Color(0xFFB0B5BC),
    keyText: Color(0xFF202124),
    dimText: Color(0xFF5F6368),
    enter: Color(0xFF1A73E8),
    enterIcon: Color(0xFFFFFFFF),
    mic: Color(0xFF1A73E8),
    micActive: Color(0xFFD93025),
    bar: Color(0xFFDDE1E6),
    shadow: Color(0x33000000),
    brightness: Brightness.light,
  );

  static const dark = ImeTheme(
    background: Color(0xFF1F1F1F),
    key: Color(0xFF3C4043),
    keyPressed: Color(0xFF5F6368),
    specialKey: Color(0xFF2D2E30),
    specialPressed: Color(0xFF3C4043),
    keyText: Color(0xFFE8EAED),
    dimText: Color(0xFF9AA0A6),
    enter: Color(0xFF8AB4F8),
    enterIcon: Color(0xFF202124),
    mic: Color(0xFF8AB4F8),
    micActive: Color(0xFFF28B82),
    bar: Color(0xFF1F1F1F),
    shadow: Color(0x66000000),
    brightness: Brightness.dark,
  );

  static ImeTheme of(BuildContext context) {
    final darkMode = MediaQuery.platformBrightnessOf(context) == Brightness.dark;
    return darkMode ? ImeTheme.dark : ImeTheme.light;
  }
}
