import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'package:keyboard/ai_config.dart';
import 'package:keyboard/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const channel = MethodChannel('oneliton/keyboard');

  // The settings page is one long ListView with a scrollable card inside it,
  // so `scrollUntilVisible` cannot pick a scrollable ("Too many elements") and
  // buttons below the fold cannot be tapped. A viewport as tall as the page
  // lays every card out at once, which is what these tests actually assert on.
  setUp(() {
    final view =
        TestWidgetsFlutterBinding.instance.platformDispatcher.views.first;
    view.physicalSize = const Size(420, 3200);
    view.devicePixelRatio = 1.0;
    addTearDown(view.resetPhysicalSize);
    addTearDown(view.resetDevicePixelRatio);
  });

  /// The native side of the channel: IME state plus one AI ping, which answers
  /// successfully for `a-model` and with a rate-limit error for everything else
  /// — enough to watch the chain being walked in order.
  void mockChannel({List<String> tested = const []}) {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'isImeEnabled') return false;
      if (call.method == 'testAiBackend') {
        final model = '${call.arguments['model']}';
        tested.add(model);
        return model == 'a-model'
            ? 'Connected to a-model ✓'
            : 'Failed: HTTP 429 slow down';
      }
      return null;
    });
  }

  /// Everything the AI card shows is already on screen at this viewport size;
  /// one pump is enough to let the config load settle.
  Future<void> openAiCard(WidgetTester tester) async {
    await tester.pump();
    expect(find.text('Add an AI'), findsWidgets);
  }

  testWidgets('settings screen renders with status and preferences',
      (tester) async {
    SharedPreferences.setMockInitialValues({});
    mockChannel();

    await tester.pumpWidget(const KeyboardSettingsApp());
    await tester.pumpAndSettle();

    expect(find.text('OneLiton Keyboard'), findsWidgets);
    expect(find.text('Keyboard not enabled yet'), findsOneWidget);
    expect(find.text('Preferences'), findsOneWidget);
    expect(find.text('Haptic feedback'), findsOneWidget);
    expect(find.text('Key sound'), findsOneWidget);

    await openAiCard(tester);
    expect(find.text('How it works'), findsOneWidget);
  });

  testWidgets('a fresh install offers one Gemini slot and the failover rules',
      (tester) async {
    SharedPreferences.setMockInitialValues({});
    mockChannel();

    await tester.pumpWidget(const KeyboardSettingsApp());
    await tester.pumpAndSettle();
    await openAiCard(tester);

    expect(find.text('Voice input — AI models'), findsOneWidget);
    // No key yet: the keyboard would ask nothing until one is filled in.
    expect(find.text('No AI set up'), findsOneWidget);
    expect(find.textContaining('gemini-3.1-flash-lite'), findsWidgets);
    expect(find.text('Add an AI'), findsOneWidget);
    expect(find.text('Try at most'), findsOneWidget);
    expect(find.text('If one fails'), findsOneWidget);
    expect(find.text('Switch to the next AI automatically'), findsOneWidget);
  });

  testWidgets('the saved chain is shown in order, with each AI\'s health',
      (tester) async {
    final config = AiConfig(
      backends: [
        AiBackend(id: 'gemini-a-model', name: 'Primary', model: 'a-model', key: 'AIza-1'),
        AiBackend(
          id: 'openai_b',
          name: 'Backup',
          kind: kAiKindOpenAi,
          model: 'gpt-4o-mini',
          key: 'sk-2',
          failures: 2,
          // parked by the keyboard after two 429s
          parkedUntil: DateTime.now().millisecondsSinceEpoch + 45000,
          lastError: 'HTTP 429 slow down',
          lastErrorKind: 'RATE_LIMIT',
        ),
      ],
      preferredId: 'gemini-a-model',
      maxAttempts: 3,
    );
    SharedPreferences.setMockInitialValues({kPrefAiConfig: config.encode()});
    mockChannel();

    await tester.pumpWidget(const KeyboardSettingsApp());
    await tester.pumpAndSettle();
    await openAiCard(tester);

    expect(find.text('1 of 2 AIs ✓ · auto-switch · 1 cooling'), findsOneWidget);
    expect(find.text('Backup'), findsOneWidget);
    expect(find.textContaining('Cooling down'), findsOneWidget);
    expect(find.textContaining('Next message: Primary'), findsOneWidget);
    // the cooling AI is not in the preview of the next message
    expect(find.textContaining('Next message: Primary → Backup'), findsNothing);
  });

  testWidgets('test-all walks the chain and reports each AI', (tester) async {
    final config = AiConfig(
      backends: [
        AiBackend(id: 'gemini-a-model', model: 'a-model', key: 'AIza-1'),
        AiBackend(id: 'openai_b', model: 'b-model', kind: kAiKindOpenAi, key: 'sk-2'),
      ],
    );
    SharedPreferences.setMockInitialValues({kPrefAiConfig: config.encode()});
    final tested = <String>[];
    mockChannel(tested: tested);

    await tester.pumpWidget(const KeyboardSettingsApp());
    await tester.pumpAndSettle();
    await openAiCard(tester);

    expect(find.text('Test all'), findsOneWidget);
    await tester.tap(find.text('Test all'));
    // Deliberately not pumpAndSettle(): the in-flight spinner animates forever.
    for (var i = 0; i < 8; i++) {
      await tester.pump(const Duration(milliseconds: 200));
    }

    expect(tested, ['a-model', 'b-model']);
    expect(find.textContaining('a-model: Connected to a-model ✓'), findsOneWidget);
    expect(find.textContaining('b-model: Failed: HTTP 429'), findsOneWidget);
  });

  testWidgets('adding an AI writes it into the shared config document',
      (tester) async {
    SharedPreferences.setMockInitialValues({
      kPrefGeminiKey: 'AIza-default',
    });
    mockChannel();

    await tester.pumpWidget(const KeyboardSettingsApp());
    await tester.pumpAndSettle();
    await openAiCard(tester);

    await tester.tap(find.text('Add an AI'));
    await tester.pumpAndSettle();
    await tester.enterText(
        find.widgetWithText(TextField, 'Model id'), 'gemini-3.5-flash-lite');
    await tester.tap(find.text('Add to the chain'));
    await tester.pumpAndSettle();

    final prefs = await SharedPreferences.getInstance();
    await prefs.reload();
    final saved = AiConfig.decode(prefs.getString(kPrefAiConfig));
    expect(saved, isNotNull);
    expect(
      saved!.backends.map((b) => b.model),
      containsAllInOrder(['gemini-3.1-flash-lite', 'gemini-3.5-flash-lite']),
    );
    // the new AI picked up the default key, like the native screen promises
    expect(saved.backends.last.key, 'AIza-default');
    expect(jsonDecode(prefs.getString(kPrefAiConfig)!), isA<Map<String, dynamic>>());
  });

  testWidgets('a one-AI install migrates to a chain, default model first',
      (tester) async {
    SharedPreferences.setMockInitialValues({
      kPrefGeminiKey: 'AIza-legacy',
      kPrefModels: jsonEncode([
        {'id': 'gemini-3.1-flash-lite', 'name': 'Flash Lite', 'default': false},
        {'id': 'gemini-3.5-flash-lite', 'name': 'Newer flash', 'default': true},
      ]),
    });
    mockChannel();

    await tester.pumpWidget(const KeyboardSettingsApp());
    await tester.pumpAndSettle();
    await openAiCard(tester);

    // Nothing saved yet by the app: the legacy list is only shown as a chain.
    final prefs = await SharedPreferences.getInstance();
    expect(AiConfig.decode(prefs.getString(kPrefAiConfig)), isNull);
    expect(find.text('Newer flash'), findsOneWidget);
    expect(find.text('Flash Lite'), findsOneWidget);
    expect(
      find.textContaining('Next message: Newer flash → Flash Lite'),
      findsOneWidget,
    );
    expect(find.text('2 of 2 AIs ✓ · auto-switch'), findsOneWidget);
  });
}
