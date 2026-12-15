import 'dart:convert';

/// Dart mirror of the native `AiBackend` / `AiConfigStore` document, so the
/// settings app and the keyboard read and write exactly the same JSON.
///
/// The keyboard owns the *behaviour* (which AI to ask, when to park one); this
/// file only mirrors the data plus the read-only ordering helpers the UI needs
/// to show "who would be asked first". Keep the field names in sync with
/// `android/app/src/main/kotlin/com/example/keyboard/AiConfigStore.kt`.
class AiBackend {
  AiBackend({
    required this.id,
    this.name = '',
    this.kind = kAiKindGemini,
    this.model = '',
    this.key = '',
    this.baseUrl = '',
    this.acceptsAudio = true,
    this.enabled = true,
    this.failures = 0,
    this.parkedUntil = 0,
    this.lastError = '',
    this.lastErrorKind = '',
    this.lastSuccessAt = 0,
    this.lastLatencyMs = 0,
  });

  String id;
  String name;

  /// [kAiKindGemini] or [kAiKindOpenAi].
  String kind;
  String model;
  String key;

  /// Empty means "use the provider's public endpoint".
  String baseUrl;

  /// False for text-only models: they are skipped for dictation.
  bool acceptsAudio;
  bool enabled;

  // Health, written by the keyboard after every message.
  int failures;
  int parkedUntil;
  String lastError;
  String lastErrorKind;
  int lastSuccessAt;
  int lastLatencyMs;

  bool get isConfigured =>
      enabled && model.trim().isNotEmpty && key.trim().isNotEmpty;

  String get displayName {
    if (name.trim().isNotEmpty) return name.trim();
    if (model.trim().isNotEmpty) return model.trim();
    return kindLabel;
  }

  String get kindLabel => kind == kAiKindOpenAi ? 'OpenAI-compatible' : 'Gemini';

  String get endpoint => baseUrl.trim().isNotEmpty
      ? baseUrl.trim()
      : (kind == kAiKindOpenAi
          ? 'https://api.openai.com/v1'
          : 'https://generativelanguage.googleapis.com/v1beta');

  bool isParked(int nowMs) => parkedUntil > nowMs;

  int parkRemainingMs(int nowMs) => parkedUntil > nowMs ? parkedUntil - nowMs : 0;

  String get healthLine {
    if (!enabled) return 'Switched off';
    if (model.trim().isEmpty || key.trim().isEmpty) return 'Needs a model id and a key';
    if (failures > 0) {
      final kind = lastErrorKind.replaceAll('_', ' ').toLowerCase();
      return '$failures× ${kind.isEmpty ? 'error' : kind}'
          '${lastError.isEmpty ? '' : ' — ${_oneLine(lastError, 70)}'}';
    }
    if (lastSuccessAt > 0) {
      return lastLatencyMs > 0 ? 'Healthy · ${lastLatencyMs}ms' : 'Healthy';
    }
    return 'Not tried yet';
  }

  Map<String, dynamic> toMap() => <String, dynamic>{
        'id': id,
        'name': name,
        'kind': kind,
        'model': model,
        'key': key,
        'baseUrl': baseUrl,
        'acceptsAudio': acceptsAudio,
        'enabled': enabled,
        'failures': failures,
        'parkedUntil': parkedUntil,
        'lastError': lastError,
        'lastErrorKind': lastErrorKind,
        'lastSuccessAt': lastSuccessAt,
        'lastLatencyMs': lastLatencyMs,
      };

  factory AiBackend.fromMap(Map raw) => AiBackend(
        id: (raw['id'] as String?) ?? '',
        name: (raw['name'] as String?) ?? '',
        kind: (raw['kind'] as String?) ?? kAiKindGemini,
        model: (raw['model'] as String?) ?? '',
        key: (raw['key'] as String?) ?? '',
        baseUrl: (raw['baseUrl'] as String?) ?? '',
        acceptsAudio: raw['acceptsAudio'] != false,
        enabled: raw['enabled'] != false,
        failures: (raw['failures'] as num?)?.toInt() ?? 0,
        parkedUntil: (raw['parkedUntil'] as num?)?.toInt() ?? 0,
        lastError: (raw['lastError'] as String?) ?? '',
        lastErrorKind: (raw['lastErrorKind'] as String?) ?? '',
        lastSuccessAt: (raw['lastSuccessAt'] as num?)?.toInt() ?? 0,
        lastLatencyMs: (raw['lastLatencyMs'] as num?)?.toInt() ?? 0,
      );

  static String _oneLine(String value, int max) {
    final flat = value.replaceAll('\n', ' ').trim();
    return flat.length <= max ? flat : '${flat.substring(0, max)}…';
  }
}

const String kAiKindGemini = 'gemini';
const String kAiKindOpenAi = 'openai_compatible';

/// The whole AI setup: the chain, who is first, and the failover rules.
class AiConfig {
  AiConfig({
    List<AiBackend>? backends,
    this.preferredId = '',
    this.failoverEnabled = true,
    this.maxAttempts = kAiDefaultMaxAttempts,
    this.cooldownMs = kAiDefaultCooldownMs,
    this.savedAt = 0,
  }) : backends = backends ?? <AiBackend>[];

  List<AiBackend> backends;

  /// The AI that answered last — asked first from then on, which is what makes
  /// the switch stick across messages.
  String preferredId;
  bool failoverEnabled;
  int maxAttempts;
  int cooldownMs;
  int savedAt;

  static const int kAiVersion = 2;
  static const int kAiDefaultMaxAttempts = 3;
  static const int kAiMaxAttemptsLimit = 5;
  static const int kAiDefaultCooldownMs = 120000;
  static const int kAiMinCooldownMs = 15000;
  static const String kAiDefaultGeminiModel = 'gemini-3.1-flash-lite';

  AiBackend? byId(String id) {
    for (final b in backends) {
      if (b.id == id) return b;
    }
    return null;
  }

  bool get hasUsableBackend => backends.any((b) => b.isConfigured);

  int get configuredCount => backends.where((b) => b.isConfigured).length;

  /// Configured backends in the order the keyboard would try them.
  List<AiBackend> get priority {
    final usable = backends.where((b) => b.isConfigured).toList();
    final head = byId(preferredId);
    if (head == null || !head.isConfigured) return usable;
    return <AiBackend>[head, ...usable.where((b) => b.id != head.id)];
  }

  /// Same rule as the native planner: ready now, the winner first.
  List<AiBackend> readyNow(int nowMs, {bool needAudio = true}) => priority
      .where((b) => !b.isParked(nowMs) && (!needAudio || b.acceptsAudio))
      .toList();

  List<AiBackend> planNow(int nowMs, {bool needAudio = true}) {
    final ready = readyNow(nowMs, needAudio: needAudio);
    if (ready.isEmpty) return const <AiBackend>[];
    if (!failoverEnabled) return ready.take(1).toList();
    return ready.take(maxAttempts < 1 ? 1 : maxAttempts).toList();
  }

  String statusLine(int nowMs, {bool needAudio = true}) {
    if (configuredCount == 0) return 'No AI set up';
    final ready = readyNow(nowMs, needAudio: needAudio);
    if (ready.isEmpty) return 'All $configuredCount AIs cooling · retrying soon';
    final cooling = backends
        .where((b) => b.isConfigured && b.isParked(nowMs))
        .length;
    final base = configuredCount == 1
        ? '1 AI ✓'
        : '${ready.length} of $configuredCount AIs ✓';
    final mode = (failoverEnabled && configuredCount > 1)
        ? 'auto-switch'
        : '1 AI only';
    return '$base · $mode${cooling > 0 ? ' · $cooling cooling' : ''}';
  }

  /// Stable, collision-free id for a new entry — mirrors AiConfigStore.uniqueId,
  /// so both sides derive the same id for the same provider + model.
  static String uniqueId(String kind, String model, {Iterable<String> taken = const []}) {
    final raw = '${kind.toLowerCase()}-${model.trim().toLowerCase()}';
    final base = raw.replaceAll(RegExp(r'[^a-z0-9_.-]'), '-');
    final used = taken.toSet();
    if (!used.contains(base)) return base;
    var n = 2;
    while (used.contains('$base-$n')) {
      n++;
    }
    return '$base-$n';
  }

  static String prettyModelId(String id) => id
      .split('-')
      .map((w) => w.isEmpty ? w : '${w[0].toUpperCase()}${w.substring(1)}')
      .join(' ');

  Map<String, dynamic> toMap() => <String, dynamic>{
        'version': kAiVersion,
        'savedAt': savedAt,
        'preferred': preferredId,
        'failover': failoverEnabled,
        'maxAttempts': maxAttempts,
        'cooldownMs': cooldownMs,
        'backends': backends.map((b) => b.toMap()).toList(),
      };

  String encode({int? nowMs}) {
    normalize();
    savedAt = nowMs ?? DateTime.now().millisecondsSinceEpoch;
    return jsonEncode(toMap());
  }

  /// Null for anything that is not a config we understand (the native side
  /// then migrates the older `gemini_api_key` / `gemini_models` prefs).
  static AiConfig? decode(String? raw) {
    final text = (raw ?? '').trim();
    if (text.isEmpty || !text.startsWith('{')) return null;
    try {
      final root = jsonDecode(text);
      if (root is! Map) return null;
      final list = root['backends'];
      if (list is! List) return null;
      final config = AiConfig(
        backends: list
            .whereType<Map>()
            .map((m) => AiBackend.fromMap(m))
            .where((b) => b.id.isNotEmpty)
            .toList(),
        preferredId: (root['preferred'] as String?) ?? '',
        failoverEnabled: root['failover'] != false,
        maxAttempts: (root['maxAttempts'] as num?)?.toInt() ?? kAiDefaultMaxAttempts,
        cooldownMs: (root['cooldownMs'] as num?)?.toInt() ?? kAiDefaultCooldownMs,
        savedAt: (root['savedAt'] as num?)?.toInt() ?? 0,
      );
      config.normalize();
      return config;
    } catch (_) {
      return null;
    }
  }

  /// Keeps ids unique and clamps the knobs, exactly like `normalized()` in
  /// Kotlin, so a save from either side lands in the same shape.
  void normalize() {
    final seen = <String>{};
    backends = backends.where((b) => b.id.isNotEmpty && seen.add(b.id)).toList();
    final preferred = byId(preferredId);
    if (preferred == null || !preferred.isConfigured) {
      preferredId = backends.firstWhere(
        (b) => b.isConfigured,
        orElse: () => backends.isNotEmpty ? backends.first : AiBackend(id: '', model: ''),
      ).id;
    }
    if (maxAttempts < 1) maxAttempts = 1;
    if (maxAttempts > kAiMaxAttemptsLimit) maxAttempts = kAiMaxAttemptsLimit;
    if (cooldownMs < kAiMinCooldownMs) cooldownMs = kAiMinCooldownMs;
    if (cooldownMs > 3600000) cooldownMs = 3600000;
  }

  /// The app's "default key" field fills blank keys, and rotates the AIs that
  /// were still using the old default — same rule as the native screen.
  void applyDefaultKey(String previousDefault, String nextDefault) {
    final next = nextDefault.trim();
    final previous = previousDefault.trim();
    if (next.isEmpty) return;
    for (final b in backends) {
      final blank = b.key.trim().isEmpty;
      final wasDefault = previous.isNotEmpty && b.key.trim() == previous;
      if (blank || wasDefault) b.key = next;
    }
  }

  /// First-run state: one Gemini slot holding the legacy key, if any.
  static AiConfig starter({String defaultKey = '', List<String> models = const []}) {
    final ids = models.isEmpty ? const [kAiDefaultGeminiModel] : models;
    final config = AiConfig(
      backends: ids
          .map(
            (model) => AiBackend(
              id: uniqueId(kAiKindGemini, model),
              name: prettyModelId(model),
              kind: kAiKindGemini,
              model: model,
              key: defaultKey,
            ),
          )
          .toList(),
    );
    config.preferredId = config.backends.first.id;
    config.normalize();
    return config;
  }
}
