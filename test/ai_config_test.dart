import 'package:flutter_test/flutter_test.dart';

import 'package:keyboard/ai_config.dart';

/// The settings app mirrors the keyboard's config document, so these tests pin
/// the parts the UI depends on: the JSON shape shared with AiConfigStore, the
/// "who gets asked first" order, and the cooldown display.
AiBackend entry(
  String model, {
  String kind = kAiKindGemini,
  String key = 'AIza-test',
  bool enabled = true,
  bool acceptsAudio = true,
  int parkedUntil = 0,
  int failures = 0,
}) =>
    AiBackend(
      id: AiConfig.uniqueId(kind, model),
      name: model,
      kind: kind,
      model: model,
      key: key,
      enabled: enabled,
      acceptsAudio: acceptsAudio,
      parkedUntil: parkedUntil,
      failures: failures,
    );

AiConfig chain(List<AiBackend> backends, {String preferred = '', bool failover = true}) =>
    AiConfig(
      backends: backends,
      preferredId: preferred,
      failoverEnabled: failover,
      maxAttempts: 3,
      cooldownMs: 120000,
    )..normalize();

void main() {
  const now = 1700000000000;

  group('storage format', () {
    test('survives a round trip through the keyboard\'s JSON document', () {
      final config = AiConfig(
        backends: [
          entry('gemini-3.1-flash-lite'),
          entry('gpt-4o-mini', kind: kAiKindOpenAi, key: 'sk-x'),
        ],
        preferredId: AiConfig.uniqueId(kAiKindGemini, 'gemini-3.1-flash-lite'),
        failoverEnabled: false,
        maxAttempts: 2,
        cooldownMs: 600000,
      );
      final decoded = AiConfig.decode(config.encode(nowMs: now))!;
      expect(decoded.savedAt, now);
      expect(decoded.failoverEnabled, isFalse);
      expect(decoded.maxAttempts, 2);
      expect(decoded.cooldownMs, 600000);
      expect(decoded.preferredId, config.preferredId);
      expect(decoded.backends.length, 2);
      expect(decoded.backends[1].kind, kAiKindOpenAi);
      expect(decoded.backends[1].key, 'sk-x');
      expect(decoded.backends[1].endpoint, 'https://api.openai.com/v1');
    });

    test('rejects anything that is not a config, so migration can run', () {
      expect(AiConfig.decode(null), isNull);
      expect(AiConfig.decode(''), isNull);
      expect(AiConfig.decode('[]'), isNull);
      expect(AiConfig.decode('{"backends": "nope"}'), isNull);
      expect(AiConfig.decode('{'), isNull);
    });

    test('tolerates partial entries written by another version', () {
      final decoded = AiConfig.decode('{"backends":[{"id":"a","model":"m"}]}')!;
      expect(decoded.backends.single.id, 'a');
      expect(decoded.backends.single.acceptsAudio, isTrue);
      expect(decoded.backends.single.enabled, isTrue);
      expect(decoded.failoverEnabled, isTrue);
      expect(decoded.maxAttempts, AiConfig.kAiDefaultMaxAttempts);
    });

    test('unique ids collide safely, the same way the native store does', () {
      expect(AiConfig.uniqueId(kAiKindGemini, 'gemini-3.5-flash-lite'),
          'gemini-gemini-3.5-flash-lite');
      expect(
        AiConfig.uniqueId(kAiKindGemini, 'gemini-3.5-flash-lite',
            taken: ['gemini-gemini-3.5-flash-lite']),
        'gemini-gemini-3.5-flash-lite-2',
      );
      expect(AiConfig.uniqueId(kAiKindGemini, 'weird model!'), 'gemini-weird-model-');
    });

    test('normalize clamps the knobs and drops duplicates', () {
      final dupe = entry('a-model');
      final config = AiConfig(
        backends: [dupe, entry('a-model'), AiBackend(id: '', model: 'x')],
        maxAttempts: 99,
        cooldownMs: 1,
      )..normalize();
      expect(config.backends.length, 1);
      expect(config.maxAttempts, AiConfig.kAiMaxAttemptsLimit);
      expect(config.cooldownMs, AiConfig.kAiMinCooldownMs);
      expect(config.preferredId, dupe.id);
    });
  });

  group('failover chain', () {
    test('the AI that answered last is asked first', () {
      final config = chain([entry('a-model'), entry('b-model'), entry('c-model')],
          preferred: AiConfig.uniqueId(kAiKindGemini, 'b-model'));
      expect(
        config.planNow(now).map((b) => b.model),
        ['b-model', 'a-model', 'c-model'],
      );
    });

    test('an AI without a key, switched off, or unknown, is not in the chain', () {
      final config = chain([
        entry('a-model', key: '  '),
        entry('b-model', enabled: false),
        AiBackend(id: 'c', name: 'c'),
        entry('d-model'),
      ]);
      expect(config.hasUsableBackend, isTrue);
      expect(config.planNow(now).map((b) => b.model), ['d-model']);
      expect(config.statusLine(now), '1 AI ✓ · 1 AI only');
    });

    test('a cooling AI is skipped for now and returns on its own', () {
      final cooling = entry('a-model', parkedUntil: now + 60000, failures: 2);
      final config = chain([cooling, entry('b-model')]);
      expect(config.planNow(now).map((b) => b.model), ['b-model']);
      // once it cools off it is first again, because it was the user's first
      expect(config.planNow(now + 61000).map((b) => b.model),
          ['a-model', 'b-model']);
      expect(cooling.parkRemainingMs(now), 60000);
      expect(cooling.healthLine, contains('2× error'));
    });

    test('failover off asks exactly one AI, at most maxAttempts when on', () {
      final backends = [entry('a'), entry('b'), entry('c'), entry('d')];
      expect(chain(backends, failover: false).planNow(now).length, 1);
      final three = chain(backends, failover: true);
      expect(three.planNow(now).length, three.maxAttempts);
    });

    test('a text-only model never takes a dictation but can still be pinged', () {
      final config = chain([entry('a-model', acceptsAudio: false), entry('b-model')]);
      expect(config.planNow(now).map((b) => b.model), ['b-model']);
      expect(config.readyNow(now, needAudio: false).map((b) => b.model),
          ['a-model', 'b-model']);
    });

    test('when everything is cooling, the card says so instead of naming an AI', () {
      final config = chain([
        entry('a-model', parkedUntil: now + 5000),
        entry('b-model', parkedUntil: now + 5000),
      ]);
      expect(config.planNow(now), isEmpty);
      expect(config.statusLine(now), 'All 2 AIs cooling · retrying soon');
    });

    test('the first-run preset is one Gemini entry holding the legacy key', () {
      final config = AiConfig.starter(defaultKey: 'AIza-legacy', models: ['gemini-3.5-flash-lite']);
      expect(config.backends.single.model, 'gemini-3.5-flash-lite');
      expect(config.backends.single.key, 'AIza-legacy');
      expect(config.backends.single.displayName, 'Gemini 3.5 Flash Lite');
      expect(config.preferredId, config.backends.single.id);
      expect(config.planNow(now).length, 1);
    });
  });

  group('default key', () {
    test('fills blanks and rotates AIs that still use the old default', () {
      final config = AiConfig(backends: [
        AiBackend(id: 'a', model: 'a-model', key: ''),
        AiBackend(id: 'b', model: 'b-model', key: 'AIza-old'),
        AiBackend(id: 'c', model: 'c-model', key: 'sk-own-key'),
      ]);
      config.applyDefaultKey('AIza-old', 'AIza-new');
      expect(config.backends[0].key, 'AIza-new');
      expect(config.backends[1].key, 'AIza-new');
      expect(config.backends[2].key, 'sk-own-key');
    });

    test('an empty field never wipes the AIs that already have a key', () {
      final config = AiConfig(backends: [AiBackend(id: 'b', model: 'b', key: 'AIza-old')]);
      config.applyDefaultKey('AIza-old', '   ');
      expect(config.backends.single.key, 'AIza-old');
    });
  });
}
