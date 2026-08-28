import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'keyboard/keyboard_controller.dart';
import 'keyboard/keyboard_view.dart';
import 'screens/home_screen.dart';
import 'services/settings_store.dart';
import 'theme.dart';

/// Single Dart entrypoint for both the host app and the IME.
///
/// The native side answers `flash_keyboard/mode` with `"ime"` or `"host"`
/// before this function runs, so we can pick the widget tree without a
/// second entrypoint (which AOT would tree-shake away).
void main() async {
  WidgetsFlutterBinding.ensureInitialized();
  const modeCh = MethodChannel('flash_keyboard/mode');
  String mode = 'host';
  try {
    final m = await modeCh.invokeMethod<String>('get');
    if (m != null) mode = m;
  } catch (_) {}

  if (mode == 'ime') {
    runApp(const _ImeApp());
  } else {
    runApp(const FlashKeyboardApp());
  }
}

class FlashKeyboardApp extends StatelessWidget {
  const FlashKeyboardApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Flash Keyboard',
      debugShowCheckedModeBanner: false,
      theme: FlashTheme.light(),
      darkTheme: FlashTheme.dark(),
      themeMode: ThemeMode.system,
      home: const HomeScreen(),
    );
  }
}

class _ImeApp extends StatefulWidget {
  const _ImeApp();

  @override
  State<_ImeApp> createState() => _ImeAppState();
}

class _ImeAppState extends State<_ImeApp> {
  KeyboardController? _controller;
  String? _error;

  @override
  void initState() {
    super.initState();
    _init();
  }

  Future<void> _init() async {
    try {
      final settings = await SettingsStore.load();
      _controller = KeyboardController(settings);
      if (mounted) setState(() {});
    } catch (e) {
      _error = e.toString();
      if (mounted) setState(() {});
    }
  }

  @override
  void dispose() {
    _controller?.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (_error != null) {
      return Material(
        color: const Color(0xFF1F1F1F),
        child: SizedBox(
          height: 48,
          child: Center(
            child: Text(
              _error!,
              style: const TextStyle(color: Colors.white70, fontSize: 12),
            ),
          ),
        ),
      );
    }
    if (_controller == null) {
      return const SizedBox.shrink();
    }
    // Transparent MaterialApp so a leftover full-size FlutterView does not
    // paint a full-screen panel. KeyboardView draws only its own strip.
    return MaterialApp(
      debugShowCheckedModeBanner: false,
      color: Colors.transparent,
      theme: ThemeData.light(useMaterial3: true).copyWith(
        canvasColor: Colors.transparent,
        scaffoldBackgroundColor: Colors.transparent,
      ),
      darkTheme: ThemeData.dark(useMaterial3: true).copyWith(
        canvasColor: Colors.transparent,
        scaffoldBackgroundColor: Colors.transparent,
      ),
      themeMode: ThemeMode.system,
      builder: (context, child) {
        return Align(
          alignment: Alignment.bottomCenter,
          child: child ?? const SizedBox.shrink(),
        );
      },
      home: KeyboardView(controller: _controller!),
    );
  }
}
