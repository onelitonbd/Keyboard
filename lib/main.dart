import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'ai_config.dart';

/// Method channel bridging the Flutter settings UI and the native
/// [MainActivity] / IME side.
const MethodChannel _channel = MethodChannel('oneliton/keyboard');

const String appTitle = 'OneLiton Keyboard';

/// Preference keys. The IME (KeyboardService + AiConfigStore) reads the same
/// keys from the default SharedPreferences file (`<package>_preferences`), so
/// changes made here apply the next time the keyboard opens.
const String kPrefHaptics = 'haptics';
const String kPrefSound = 'sound';
const String kPrefTheme = 'theme';

/// The AI chain: every provider the user added, the failover rules and each
/// provider's health. One JSON document, shared with the keyboard.
const String kPrefAiConfig = 'ai_config';

/// Legacy (single-key) storage: still mirrored, and read once to migrate.
const String kPrefGeminiKey = 'gemini_api_key';
const String kPrefModels = 'gemini_models';

/// Built-in default for the voice-dictation model.
const String kDefaultModelId = AiConfig.kAiDefaultGeminiModel;

void main() {
  runApp(const KeyboardSettingsApp());
}

class KeyboardSettingsApp extends StatelessWidget {
  const KeyboardSettingsApp({super.key});

  @override
  Widget build(BuildContext context) {
    final seed = const Color(0xFF4F63FF);
    return MaterialApp(
      title: appTitle,
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(seedColor: seed),
        useMaterial3: true,
      ),
      darkTheme: ThemeData(
        colorScheme: ColorScheme.fromSeed(
          seedColor: seed,
          brightness: Brightness.dark,
        ),
        useMaterial3: true,
      ),
      home: const SettingsScreen(),
    );
  }
}

class SettingsScreen extends StatefulWidget {
  const SettingsScreen({super.key});

  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends State<SettingsScreen>
    with WidgetsBindingObserver {
  bool _imeEnabled = false;
  bool _haptics = true;
  bool _sound = false;
  String _theme = 'system';

  // Voice input: the AI chain and its failover rules (BYOK).
  AiConfig _ai = AiConfig();
  String _defaultKey = '';
  bool _micGranted = false;
  bool _testingAll = false;
  final Set<String> _busy = <String>{};
  final TextEditingController _defaultKeyController = TextEditingController();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _load();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _defaultKeyController.dispose();
    super.dispose();
  }

  /// Re-check the IME + mic-permission state whenever the user comes back
  /// from system settings / the permission dialog — and pick up the health the
  /// keyboard recorded (including any AI it had to fail over to).
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshImeStatus();
      _refreshMicStatus();
      _reloadAi();
    }
  }

  Future<void> _load() async {
    final prefs = await SharedPreferences.getInstance();
    // The plugin caches its snapshot; reload() sees what the native keyboard
    // screen wrote while this app was in the background.
    await prefs.reload();
    final defaultKey = prefs.getString(kPrefGeminiKey) ?? '';
    final config =
        AiConfig.decode(prefs.getString(kPrefAiConfig)) ?? _migrateLegacy(prefs, defaultKey);
    setState(() {
      _haptics = prefs.getBool(kPrefHaptics) ?? true;
      _sound = prefs.getBool(kPrefSound) ?? false;
      _theme = prefs.getString(kPrefTheme) ?? 'system';
      _defaultKey = defaultKey;
      _defaultKeyController.text = defaultKey;
      _ai = config;
    });
    await _refreshImeStatus();
    await _refreshMicStatus();
  }

  Future<void> _reloadAi() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.reload();
    final decoded = AiConfig.decode(prefs.getString(kPrefAiConfig));
    if (decoded == null || !mounted) return;
    setState(() => _ai = decoded);
  }

  /// v1/v2 stored one key plus a flat model list — keep that list, with the
  /// model that was marked default at the head of the chain.
  AiConfig _migrateLegacy(SharedPreferences prefs, String defaultKey) {
    final ids = <String>[];
    final names = <String, String>{};
    var preferred = '';
    final rawModels = prefs.getString(kPrefModels);
    if (rawModels != null && rawModels.isNotEmpty) {
      try {
        final decoded = jsonDecode(rawModels);
        if (decoded is List) {
          for (final m in decoded) {
            if (m is Map && m['id'] is String && (m['id'] as String).isNotEmpty) {
              final id = m['id'] as String;
              if (!ids.contains(id)) ids.add(id);
              final name = m['name'];
              if (name is String && name.trim().isNotEmpty) names[id] = name.trim();
              if (m['default'] == true) preferred = id;
            }
          }
        }
      } catch (_) {
        // corrupt JSON — fall through to the default preset
      }
    }
    if (preferred.isNotEmpty && ids.remove(preferred)) ids.insert(0, preferred);
    final config = AiConfig.starter(defaultKey: defaultKey, models: ids);
    for (final b in config.backends) {
      final name = names[b.model];
      if (name != null) b.name = name;
    }
    return config;
  }

  /// Countdowns are computed per rebuild (load, resume, edit) — no timer is
  /// kept running inside the settings app.
  int get _now => DateTime.now().millisecondsSinceEpoch;

  Future<void> _refreshImeStatus() async {
    try {
      final enabled = await _channel.invokeMethod<bool>('isImeEnabled') ??
          false;
      if (!mounted) return;
      setState(() => _imeEnabled = enabled);
    } on PlatformException {
      if (!mounted) return;
      setState(() => _imeEnabled = false);
    } on MissingPluginException {
      if (!mounted) return;
      setState(() => _imeEnabled = false);
    }
  }

  Future<void> _refreshMicStatus() async {
    try {
      final granted =
          await _channel.invokeMethod<bool>('recordAudioGranted') ?? false;
      if (!mounted) return;
      setState(() => _micGranted = granted);
    } on PlatformException {
      if (!mounted) return;
      setState(() => _micGranted = false);
    } on MissingPluginException {
      if (!mounted) return;
      setState(() => _micGranted = false);
    }
  }

  Future<void> _openImeSettings() async {
    try {
      await _channel.invokeMethod('openImeSettings');
      if (!mounted) return;
      _snackbar('Find "OneLiton Keyboard" in the list and turn it on.');
    } on PlatformException catch (e) {
      if (!mounted) return;
      _snackbar(
        'Could not open system settings (${e.code}). Open Settings → System → '
        'Languages & input → On-screen keyboard manually.',
      );
    } on MissingPluginException {
      _snackbar('Native side unavailable — rebuild the app from source.');
    }
  }

  Future<void> _showImePicker() async {
    try {
      await _channel.invokeMethod('showImePicker');
    } on PlatformException {
      // Picker unavailable; the user can long-press a text field instead.
    }
  }

  Future<void> _openNativeAiScreen() async {
    try {
      await _channel.invokeMethod('openAiSettings');
    } on PlatformException {
      _snackbar('Could not open the keyboard\'s AI screen.');
    } on MissingPluginException {
      _snackbar('Native side unavailable — rebuild the app from source.');
    }
  }

  void _snackbar(String message) {
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(SnackBar(content: Text(message)));
  }

  Future<void> _saveHaptics(bool value) async {
    setState(() => _haptics = value);
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool(kPrefHaptics, value);
  }

  Future<void> _saveSound(bool value) async {
    setState(() => _sound = value);
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool(kPrefSound, value);
  }

  Future<void> _saveTheme(String value) async {
    setState(() => _theme = value);
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(kPrefTheme, value);
  }

  // ---- Voice input: the AI chain (BYOK + failover) -----------------------

  Future<void> _saveAi() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(kPrefAiConfig, _ai.encode());
  }

  Future<void> _saveDefaultKey(String value) async {
    final previous = _defaultKey;
    final next = value.trim();
    setState(() {
      _defaultKey = next;
      // Blank keys — and AIs still holding the old default — follow this field.
      _ai.applyDefaultKey(previous, value);
    });
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(kPrefGeminiKey, next);
    await prefs.setString(kPrefAiConfig, _ai.encode());
  }

  void _addAi(AiBackend backend) {
    setState(() {
      _ai.backends.add(backend);
      if (_ai.preferredId.isEmpty) _ai.preferredId = backend.id;
      _ai.normalize();
    });
    _saveAi();
  }

  void _updateAi(int index, AiBackend next) {
    setState(() {
      _ai.backends[index] = next;
      _ai.normalize();
    });
    _saveAi();
  }

  void _removeAi(int index) {
    setState(() {
      final removed = _ai.backends.removeAt(index);
      if (_ai.preferredId == removed.id) _ai.preferredId = '';
      if (_ai.backends.isEmpty) {
        // the chain is never empty: one Gemini slot to start again from
        _ai.backends.add(
          AiBackend(
            id: AiConfig.uniqueId(kAiKindGemini, kDefaultModelId),
            name: AiConfig.prettyModelId(kDefaultModelId),
            kind: kAiKindGemini,
            model: kDefaultModelId,
            key: _defaultKey,
          ),
        );
      }
      _ai.normalize();
    });
    _saveAi();
  }

  void _moveAi(int index, int delta) {
    final target = index + delta;
    if (target < 0 || target >= _ai.backends.length) return;
    setState(() {
      final list = _ai.backends;
      final moved = list.removeAt(index);
      list.insert(target, moved);
      // Moving something to the top is an explicit choice, so it takes the
      // crown too — otherwise the remembered AI would still be asked first.
      if (target == 0) _ai.preferredId = moved.id;
    });
    _saveAi();
  }

  void _setPreferred(int index) {
    setState(() => _ai.preferredId = _ai.backends[index].id);
    _saveAi();
  }

  void _toggleEnabled(int index) {
    setState(() => _ai.backends[index].enabled = !_ai.backends[index].enabled);
    _saveAi();
  }

  void _setFailover(bool value) {
    setState(() => _ai.failoverEnabled = value);
    _saveAi();
  }

  void _setMaxAttempts(int value) {
    setState(() => _ai.maxAttempts = value);
    _saveAi();
  }

  void _setCooldown(int ms) {
    setState(() => _ai.cooldownMs = ms);
    _saveAi();
  }

  /// Forgets every failure the keyboard recorded, so all AIs are eligible
  /// again right away (useful the moment a provider comes back up).
  void _clearHealth() {
    setState(() {
      for (final b in _ai.backends) {
        b.failures = 0;
        b.parkedUntil = 0;
        b.lastError = '';
        b.lastErrorKind = '';
        b.enabled = true;
      }
      _ai.normalize();
    });
    _saveAi();
    _snackbar('Health reset — every AI is eligible again.');
  }

  Future<void> _requestMic() async {
    try {
      await _channel.invokeMethod('requestRecordAudioPermission');
      // The dialog (if any) is up; state refreshes on resume — check now in
      // case it was already granted.
      await _refreshMicStatus();
    } on PlatformException {
      _snackbar('Could not request microphone access.');
    } on MissingPluginException {
      _snackbar('Native side unavailable — rebuild the app from source.');
    }
  }

  Future<String> _ping(AiBackend b) async {
    try {
      return await _channel.invokeMethod<String>('testAiBackend', {
            'name': b.displayName,
            'kind': b.kind,
            'model': b.model,
            'key': b.key,
            'baseUrl': b.baseUrl,
          }) ??
          'No answer.';
    } on PlatformException catch (e) {
      return 'Failed: ${e.message ?? e.code}';
    } on MissingPluginException {
      return 'Native side unavailable — rebuild the app from source.';
    }
  }

  Future<void> _testOne(AiBackend b) async {
    if (b.model.trim().isEmpty || b.key.trim().isEmpty) {
      _snackbar('That AI needs a model id and an API key first.');
      return;
    }
    setState(() => _busy.add(b.id));
    final result = await _ping(b);
    if (!mounted) return;
    setState(() => _busy.remove(b.id));
    _snackbar('${b.displayName}: $result');
  }

  /// Walks the chain exactly like the keyboard does, so the user can see
  /// whether a fallback is actually reachable before relying on it.
  Future<void> _testAll() async {
    final chain = _ai.readyNow(_now, needAudio: false);
    if (chain.isEmpty) {
      _snackbar('Add an AI with a key and a model first.');
      return;
    }
    setState(() => _testingAll = true);
    final lines = <String>[];
    for (final b in chain) {
      setState(() => _busy.add(b.id));
      final out = await _ping(b);
      lines.add('${b.displayName}: $out');
      if (!mounted) return;
      setState(() => _busy.remove(b.id));
    }
    if (!mounted) return;
    setState(() => _testingAll = false);
    _snackbar(lines.join('   ·   '));
  }

  Future<void> _editAi(int index) async {
    final next = await showModalBottomSheet<AiBackend>(
      context: context,
      isScrollControlled: true,
      builder: (_) => _AiEditorSheet(
        initial: _ai.backends[index],
        takenIds: _ai.backends.map((b) => b.id).toList(),
      ),
    );
    if (next != null) _updateAi(index, next);
  }

  Future<void> _addAiDialog() async {
    final next = await showModalBottomSheet<AiBackend>(
      context: context,
      isScrollControlled: true,
      builder: (_) => _AiEditorSheet(
        defaultKey: _defaultKey,
        takenIds: _ai.backends.map((b) => b.id).toList(),
      ),
    );
    if (next != null) _addAi(next);
  }

  // ---- build -------------------------------------------------------------

  @override
  Widget build(BuildContext context) {
    final textTheme = Theme.of(context).textTheme;
    final colorScheme = Theme.of(context).colorScheme;
    final now = _now;
    final chain = _ai.planNow(now);
    final preview = chain.map((b) => b.displayName).join(' → ');

    return Scaffold(
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.all(20),
          children: [
            const _Header(),
            const SizedBox(height: 20),
            _StatusCard(
              enabled: _imeEnabled,
              onOpenSettings: _openImeSettings,
              onShowPicker: _showImePicker,
            ),
            const SizedBox(height: 16),
            Card(
              child: Padding(
                padding:
                    const EdgeInsets.symmetric(horizontal: 20, vertical: 12),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('Preferences', style: textTheme.titleMedium),
                    const SizedBox(height: 4),
                    SwitchListTile(
                      contentPadding: EdgeInsets.zero,
                      title: const Text('Haptic feedback'),
                      subtitle: const Text('Vibrate on key press'),
                      value: _haptics,
                      onChanged: _saveHaptics,
                    ),
                    SwitchListTile(
                      contentPadding: EdgeInsets.zero,
                      title: const Text('Key sound'),
                      subtitle: const Text('Play a click sound per key'),
                      value: _sound,
                      onChanged: _saveSound,
                    ),
                    const SizedBox(height: 8),
                    Text('Theme', style: textTheme.titleSmall),
                    const SizedBox(height: 4),
                    Row(
                      children: const [
                        ('system', 'System'),
                        ('light', 'Light'),
                        ('dark', 'Dark'),
                      ].map((option) {
                        return Expanded(
                          child: Padding(
                            padding: const EdgeInsets.symmetric(horizontal: 4),
                            child: ChoiceChip(
                              label: Text(option.$2),
                              selected: _theme == option.$1,
                              onSelected: (_) => _saveTheme(option.$1),
                            ),
                          ),
                        );
                      }).toList(),
                    ),
                    const SizedBox(height: 8),
                  ],
                ),
              ),
            ),
            const SizedBox(height: 16),
            _AiCard(
              config: _ai,
              now: now,
              defaultKey: _defaultKey,
              defaultKeyController: _defaultKeyController,
              onDefaultKeyChanged: _saveDefaultKey,
              busy: _busy,
              testingAll: _testingAll,
              micGranted: _micGranted,
              onRequestMic: _requestMic,
              onTestOne: _testOne,
              onTestAll: _testAll,
              onAdd: _addAiDialog,
              onEdit: _editAi,
              onRemove: _removeAi,
              onMove: _moveAi,
              onSetPreferred: _setPreferred,
              onToggleEnabled: _toggleEnabled,
              onSetFailover: _setFailover,
              onSetMaxAttempts: _setMaxAttempts,
              onSetCooldown: _setCooldown,
              onClearHealth: _clearHealth,
              onOpenNative: _openNativeAiScreen,
              chainPreview: preview,
              statusLine: _ai.statusLine(now),
            ),
            const SizedBox(height: 16),
            const _HowToCard(),
            const SizedBox(height: 12),
            Text(
              'Preferences apply the next time the keyboard opens.',
              textAlign: TextAlign.center,
              style: textTheme.bodySmall?.copyWith(
                color: colorScheme.onSurface.withOpacity(0.65),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

// ---------------------------------------------------------------------------
// Voice input: AI chain + failover card
// ---------------------------------------------------------------------------

class _AiCard extends StatelessWidget {
  const _AiCard({
    required this.config,
    required this.now,
    required this.defaultKey,
    required this.defaultKeyController,
    required this.onDefaultKeyChanged,
    required this.busy,
    required this.testingAll,
    required this.micGranted,
    required this.onRequestMic,
    required this.onTestOne,
    required this.onTestAll,
    required this.onAdd,
    required this.onEdit,
    required this.onRemove,
    required this.onMove,
    required this.onSetPreferred,
    required this.onToggleEnabled,
    required this.onSetFailover,
    required this.onSetMaxAttempts,
    required this.onSetCooldown,
    required this.onClearHealth,
    required this.onOpenNative,
    required this.chainPreview,
    required this.statusLine,
  });

  final AiConfig config;
  final int now;
  final String defaultKey;
  final TextEditingController defaultKeyController;
  final ValueChanged<String> onDefaultKeyChanged;
  final Set<String> busy;
  final bool testingAll;
  final bool micGranted;
  final VoidCallback onRequestMic;
  final ValueChanged<AiBackend> onTestOne;
  final VoidCallback onTestAll;
  final VoidCallback onAdd;
  final ValueChanged<int> onEdit;
  final ValueChanged<int> onRemove;
  final void Function(int index, int delta) onMove;
  final ValueChanged<int> onSetPreferred;
  final ValueChanged<int> onToggleEnabled;
  final ValueChanged<bool> onSetFailover;
  final ValueChanged<int> onSetMaxAttempts;
  final ValueChanged<int> onSetCooldown;
  final VoidCallback onClearHealth;
  final VoidCallback onOpenNative;
  final String chainPreview;
  final String statusLine;

  @override
  Widget build(BuildContext context) {
    final textTheme = Theme.of(context).textTheme;
    final colorScheme = Theme.of(context).colorScheme;
    final backends = config.backends;
    final ready = config.readyNow(now);

    return Card(
      child: Padding(
        padding: const EdgeInsets.all(20),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(Icons.mic_rounded, size: 20, color: colorScheme.primary),
                const SizedBox(width: 8),
                Expanded(
                  child: Text('Voice input — AI models',
                      style: textTheme.titleMedium),
                ),
                PopupMenuButton<String>(
                  tooltip: 'More',
                  onSelected: (value) {
                    if (value == 'native') onOpenNative();
                    if (value == 'reset') onClearHealth();
                    if (value == 'test-all') onTestAll();
                  },
                  itemBuilder: (_) => const [
                    PopupMenuItem(
                      value: 'test-all',
                      child: Text('Test every AI'),
                    ),
                    PopupMenuItem(
                      value: 'reset',
                      child: Text('Reset health (un-park all)'),
                    ),
                    PopupMenuItem(
                      value: 'native',
                      child: Text('Open the keyboard\'s own AI screen'),
                    ),
                  ],
                ),
              ],
            ),
            const SizedBox(height: 6),
            Text(
              'Tap the mic on the keyboard to dictate (up to 3:00), then tap '
              'send. Your own API key transcribes it (BYOK) and the text is '
              'typed into the field.\n\n'
              'Add more than one AI and the keyboard switches on its own: if a '
              'model errors out, the next one answers the same message — and '
              'the AI that worked is asked first from then on, so you do not '
              'pay for the broken one again every time.\n\n'
              'Audio and keys leave this device only for the request you sent. '
              'A cancelled recording is never uploaded late.',
              style: textTheme.bodySmall?.copyWith(
                color: colorScheme.onSurface.withOpacity(0.75),
              ),
            ),
            const SizedBox(height: 12),
            TextField(
              controller: defaultKeyController,
              onChanged: onDefaultKeyChanged,
              obscureText: true,
              decoration: InputDecoration(
                labelText: 'Default API key',
                helperText: defaultKey.isEmpty
                    ? 'Used by any AI whose own key is blank. '
                        'Get a free Gemini key at aistudio.google.com/apikey'
                    : 'Applied to AIs with a blank key — and to AIs still '
                        'using the previous default.',
                border: const OutlineInputBorder(),
                isDense: true,
              ),
            ),
            const SizedBox(height: 10),
            Row(
              children: [
                Expanded(
                  child: FilledButton.icon(
                    onPressed: onRequestMic,
                    icon: Icon(
                      micGranted ? Icons.mic_rounded : Icons.mic_off_outlined,
                      size: 18,
                    ),
                    label: Text(
                        micGranted ? 'Microphone granted' : 'Grant microphone'),
                  ),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: OutlinedButton.icon(
                    onPressed: testingAll ? null : onTestAll,
                    icon: SizedBox(
                      width: 16,
                      height: 16,
                      child: testingAll
                          ? const CircularProgressIndicator(strokeWidth: 2)
                          : const Icon(Icons.network_check_outlined, size: 16),
                    ),
                    label: Text(testingAll ? 'Testing…' : 'Test all'),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 14),
            // Wrap, not Row: the health line is long ("1 of 2 AIs ✓ ·
            // auto-switch · 1 cooling") and a Row would overflow it off the
            // right edge of a narrow phone. Here it drops to its own line.
            Wrap(
              spacing: 10,
              runSpacing: 2,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                Text('The chain — tried in this order',
                    style: textTheme.titleSmall),
                Text(statusLine,
                    textAlign: TextAlign.end,
                    style: textTheme.labelSmall?.copyWith(
                      color: ready.isEmpty
                          ? colorScheme.error
                          : (ready.length > 1
                              ? Colors.green.shade600
                              : colorScheme.onSurface.withOpacity(0.6)),
                    )),
              ],
            ),
            const SizedBox(height: 2),
            Text(
              backends.isEmpty
                  ? 'Add at least one AI below.'
                  : (chainPreview.isEmpty
                      ? 'Nothing is ready right now — add a key, or reset '
                          'health to retry a cooling AI.'
                      : 'Next message: $chainPreview'),
              style: textTheme.bodySmall?.copyWith(
                color: colorScheme.onSurface.withOpacity(0.6),
              ),
            ),
            const SizedBox(height: 6),
            for (var i = 0; i < backends.length; i++)
              _AiTile(
                key: ValueKey('${backends[i].id}_$i'),
                rank: i + 1,
                backend: backends[i],
                isPreferred: backends[i].id == config.preferredId,
                isReady: backends[i].isConfigured &&
                    !backends[i].isParked(now) &&
                    backends[i].acceptsAudio,
                busy: busy.contains(backends[i].id),
                parkRemainingMs: backends[i].parkRemainingMs(now),
                canMoveUp: i > 0,
                canMoveDown: i < backends.length - 1,
                onTest: () => onTestOne(backends[i]),
                onEdit: () => onEdit(i),
                onRemove: () => onRemove(i),
                onMoveUp: () => onMove(i, -1),
                onMoveDown: () => onMove(i, 1),
                onMakeFirst: () => onSetPreferred(i),
                onToggleEnabled: () => onToggleEnabled(i),
              ),
            const SizedBox(height: 8),
            SizedBox(
              width: double.infinity,
              child: OutlinedButton.icon(
                onPressed: onAdd,
                icon: const Icon(Icons.add, size: 18),
                label: const Text('Add an AI'),
              ),
            ),
            const SizedBox(height: 14),
            Text('If one fails', style: textTheme.titleSmall),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Switch to the next AI automatically'),
              subtitle: Text(
                config.failoverEnabled
                    ? 'On one error the same recording is sent to the next AI.'
                    : 'Off: one AI answers, and you see its error.',
              ),
              value: config.failoverEnabled,
              onChanged: onSetFailover,
            ),
            Wrap(
              spacing: 8,
              runSpacing: 4,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                Text('Try at most', style: textTheme.bodyMedium),
                for (var n = 1; n <= AiConfig.kAiMaxAttemptsLimit; n++)
                  ChoiceChip(
                    label: Text('$n'),
                    selected: config.maxAttempts == n,
                    onSelected: (_) => onSetMaxAttempts(n),
                  ),
              ],
            ),
            const SizedBox(height: 6),
            Wrap(
              spacing: 8,
              runSpacing: 4,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                Text('Skip a failing AI for', style: textTheme.bodyMedium),
                DropdownButton<int>(
                  value: _cooldownValue(config.cooldownMs),
                  underline: const SizedBox.shrink(),
                  items: const [
                    DropdownMenuItem(value: 30000, child: Text('30 sec')),
                    DropdownMenuItem(value: 120000, child: Text('2 min')),
                    DropdownMenuItem(value: 600000, child: Text('10 min')),
                    DropdownMenuItem(value: 1800000, child: Text('30 min')),
                  ],
                  onChanged: (v) {
                    if (v != null) onSetCooldown(v);
                  },
                ),
              ],
            ),
            Text(
              'The first failing AI waits this long before it is tried again; '
              'each further failure doubles the wait (up to an hour). An AI '
              'that answers becomes the first one to ask.',
              style: textTheme.bodySmall?.copyWith(
                color: colorScheme.onSurface.withOpacity(0.6),
              ),
            ),
          ],
        ),
      ),
    );
  }

  static int _cooldownValue(int stored) {
    for (final v in const [30000, 120000, 600000, 1800000]) {
      if (v >= stored) return v;
    }
    return 1800000;
  }
}

class _AiTile extends StatelessWidget {
  const _AiTile({
    super.key,
    required this.rank,
    required this.backend,
    required this.isPreferred,
    required this.isReady,
    required this.busy,
    required this.parkRemainingMs,
    required this.canMoveUp,
    required this.canMoveDown,
    required this.onTest,
    required this.onEdit,
    required this.onRemove,
    required this.onMoveUp,
    required this.onMoveDown,
    required this.onMakeFirst,
    required this.onToggleEnabled,
  });

  final int rank;
  final AiBackend backend;
  final bool isPreferred;
  final bool isReady;
  final bool busy;
  final int parkRemainingMs;
  final bool canMoveUp;
  final bool canMoveDown;
  final VoidCallback onTest;
  final VoidCallback onEdit;
  final VoidCallback onRemove;
  final VoidCallback onMoveUp;
  final VoidCallback onMoveDown;
  final VoidCallback onMakeFirst;
  final VoidCallback onToggleEnabled;

  @override
  Widget build(BuildContext context) {
    final textTheme = Theme.of(context).textTheme;
    final colorScheme = Theme.of(context).colorScheme;
    final parked = parkRemainingMs > 0;
    final detail = StringBuffer('${backend.kindLabel} · ${backend.model}');
    if (!backend.acceptsAudio) detail.write(' · text only');
    if (!backend.isConfigured && backend.enabled) detail.write(' · needs a key');

    return Material(
      color: isPreferred ? colorScheme.secondaryContainer : Colors.transparent,
      borderRadius: BorderRadius.circular(10),
      child: InkWell(
        borderRadius: BorderRadius.circular(10),
        onTap: onEdit,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(6, 6, 0, 6),
          child: Row(
            children: [
              Container(
                width: 26,
                height: 26,
                alignment: Alignment.center,
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  color: isReady
                      ? colorScheme.primaryContainer
                      : colorScheme.surfaceContainerHighest,
                ),
                child: Text('$rank',
                    style: textTheme.labelSmall
                        ?.copyWith(fontWeight: FontWeight.w700)),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Flexible(
                          child: Text(
                            backend.displayName,
                            style: textTheme.bodyMedium,
                            overflow: TextOverflow.ellipsis,
                          ),
                        ),
                        if (isPreferred) ...[
                          const SizedBox(width: 6),
                          Icon(Icons.star_rounded,
                              size: 15, color: colorScheme.primary),
                        ],
                        if (!backend.enabled) ...[
                          const SizedBox(width: 6),
                          Icon(Icons.visibility_off_outlined,
                              size: 14, color: colorScheme.outline),
                        ],
                      ],
                    ),
                    Text(
                      detail.toString(),
                      style: textTheme.bodySmall?.copyWith(
                        color: colorScheme.onSurface.withOpacity(0.6),
                      ),
                      overflow: TextOverflow.ellipsis,
                    ),
                    Text(
                      parked
                          ? 'Cooling down ${_fmt(parkRemainingMs)} · ${_errorLabel()}'
                          : backend.healthLine,
                      style: textTheme.bodySmall?.copyWith(
                        color: parked
                            ? Colors.orange.shade800
                            : (backend.failures > 0
                                ? colorScheme.error
                                : (backend.lastSuccessAt > 0
                                    ? Colors.green.shade700
                                    : colorScheme.onSurface
                                        .withOpacity(0.55))),
                      ),
                      overflow: TextOverflow.ellipsis,
                    ),
                  ],
                ),
              ),
              IconButton(
                tooltip: 'Test this AI',
                iconSize: 18,
                visualDensity: VisualDensity.compact,
                onPressed: busy ? null : onTest,
                icon: busy
                    ? const SizedBox(
                        width: 14,
                        height: 14,
                        child: CircularProgressIndicator(strokeWidth: 2),
                      )
                    : const Icon(Icons.network_check_outlined),
              ),
              PopupMenuButton<String>(
                tooltip: 'Options',
                onSelected: (value) {
                  if (value == 'first') {
                    onMakeFirst();
                  } else if (value == 'up') {
                    onMoveUp();
                  } else if (value == 'down') {
                    onMoveDown();
                  } else if (value == 'toggle') {
                    onToggleEnabled();
                  } else if (value == 'remove') {
                    onRemove();
                  } else {
                    onEdit();
                  }
                },
                itemBuilder: (_) => [
                  if (!isPreferred)
                    const PopupMenuItem(
                        value: 'first', child: Text('Ask this one first')),
                  if (canMoveUp)
                    const PopupMenuItem(
                        value: 'up', child: Text('Move up in the chain')),
                  if (canMoveDown)
                    const PopupMenuItem(
                        value: 'down', child: Text('Move down in the chain')),
                  PopupMenuItem(
                      value: 'toggle',
                      child: Text(
                          backend.enabled ? 'Skip this AI' : 'Include this AI')),
                  const PopupMenuItem(value: 'edit', child: Text('Edit…')),
                  const PopupMenuItem(
                      value: 'remove',
                      child: Text('Remove',
                          style: TextStyle(color: Colors.red))),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }

  String _errorLabel() => backend.lastErrorKind.isEmpty
      ? 'error'
      : backend.lastErrorKind.toLowerCase().replaceAll('_', ' ');

  static String _fmt(int ms) {
    final s = ms ~/ 1000;
    if (s < 60) return '${s}s';
    if (s < 3600) return '${s ~/ 60}m ${(s % 60).toString().padLeft(2, '0')}s';
    return '${s ~/ 3600}h';
  }
}

// ---------------------------------------------------------------------------
// Add / edit one AI
// ---------------------------------------------------------------------------

class _AiEditorSheet extends StatefulWidget {
  const _AiEditorSheet({this.initial, this.defaultKey = '', this.takenIds = const []});

  final AiBackend? initial;
  final String defaultKey;
  final List<String> takenIds;

  @override
  State<_AiEditorSheet> createState() => _AiEditorSheetState();
}

class _AiEditorSheetState extends State<_AiEditorSheet> {
  late final TextEditingController _name;
  late final TextEditingController _model;
  late final TextEditingController _key;
  late final TextEditingController _baseUrl;
  late String _kind;
  late bool _acceptsAudio;
  late bool _useDefaultKey;
  String? _error;

  @override
  void initState() {
    super.initState();
    final b = widget.initial;
    _kind = b?.kind ?? kAiKindGemini;
    _name = TextEditingController(text: b?.name ?? '');
    _model = TextEditingController(text: b?.model ?? '');
    _useDefaultKey = b == null && widget.defaultKey.trim().isNotEmpty;
    _key = TextEditingController(text: _useDefaultKey ? '' : (b?.key ?? ''));
    _baseUrl = TextEditingController(text: b?.baseUrl ?? '');
    _acceptsAudio = b?.acceptsAudio ?? true;
  }

  @override
  void dispose() {
    _name.dispose();
    _model.dispose();
    _key.dispose();
    _baseUrl.dispose();
    super.dispose();
  }

  bool get _isGemini => _kind == kAiKindGemini;

  void _submit() {
    final model = _model.text.trim();
    if (model.isEmpty) {
      setState(() => _error = 'Type a model id, e.g. ${_isGemini ? 'gemini-3.5-flash-lite' : 'gpt-4o-mini'}.');
      return;
    }
    if (!RegExp(r'^[a-zA-Z0-9._:/-]+$').hasMatch(model)) {
      setState(() => _error = 'Model ids use letters, numbers, dots and dashes.');
      return;
    }
    final key = _useDefaultKey ? widget.defaultKey.trim() : _key.text.trim();
    if (key.isEmpty) {
      setState(() => _error = 'Add an API key (or a default key for it to use).');
      return;
    }
    final base = _baseUrl.text.trim();
    if (base.isNotEmpty && !base.startsWith('http')) {
      setState(() => _error = 'A base URL starts with http:// or https://');
      return;
    }
    final id = widget.initial?.id ??
        AiConfig.uniqueId(_kind, model, taken: widget.takenIds);
    final backend = AiBackend(
      id: id,
      name: _name.text.trim().isEmpty
          ? AiConfig.prettyModelId(model)
          : _name.text.trim(),
      kind: _kind,
      model: model,
      key: key,
      baseUrl: base,
      acceptsAudio: _acceptsAudio,
      enabled: widget.initial?.enabled ?? true,
      failures: widget.initial?.failures ?? 0,
      parkedUntil: widget.initial?.parkedUntil ?? 0,
      lastError: widget.initial?.lastError ?? '',
      lastErrorKind: widget.initial?.lastErrorKind ?? '',
      lastSuccessAt: widget.initial?.lastSuccessAt ?? 0,
      lastLatencyMs: widget.initial?.lastLatencyMs ?? 0,
    );
    Navigator.of(context).pop(backend);
  }

  @override
  Widget build(BuildContext context) {
    final textTheme = Theme.of(context).textTheme;
    return Padding(
      padding: EdgeInsets.only(
        left: 20,
        right: 20,
        top: 18,
        bottom: MediaQuery.of(context).viewInsets.bottom + 18,
      ),
      child: SingleChildScrollView(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              widget.initial == null ? 'Add an AI' : 'Edit this AI',
              style: textTheme.titleMedium,
            ),
            const SizedBox(height: 10),
            Text('Provider', style: textTheme.bodySmall),
            Row(
              children: [
                Expanded(
                  child: ChoiceChip(
                    label: const Text('Google Gemini'),
                    selected: _isGemini,
                    onSelected: (_) => setState(() => _kind = kAiKindGemini),
                  ),
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: ChoiceChip(
                    label: const Text('OpenAI-compatible'),
                    selected: !_isGemini,
                    onSelected: (_) => setState(() => _kind = kAiKindOpenAi),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
            TextField(
              controller: _model,
              decoration: InputDecoration(
                labelText: 'Model id',
                hintText: _isGemini ? kDefaultModelId : 'gpt-4o-mini',
                border: const OutlineInputBorder(),
                isDense: true,
              ),
            ),
            const SizedBox(height: 8),
            TextField(
              controller: _name,
              decoration: const InputDecoration(
                labelText: 'Label (shown on the keyboard)',
                hintText: 'Gemini backup',
                border: OutlineInputBorder(),
                isDense: true,
              ),
            ),
            const SizedBox(height: 8),
            CheckboxListTile(
              contentPadding: EdgeInsets.zero,
              dense: true,
              controlAffinity: ListTileControlAffinity.leading,
              value: _useDefaultKey,
              onChanged: widget.defaultKey.trim().isEmpty
                  ? null
                  : (v) => setState(() => _useDefaultKey = v ?? false),
              title: Text(
                widget.defaultKey.trim().isEmpty
                    ? 'Needs its own key (no default key set)'
                    : 'Use the default API key',
                style: textTheme.bodySmall,
              ),
            ),
            if (!_useDefaultKey)
              TextField(
                controller: _key,
                obscureText: true,
                decoration: InputDecoration(
                  labelText: 'API key',
                  hintText: _isGemini ? 'AIza…' : 'sk-…',
                  border: const OutlineInputBorder(),
                  isDense: true,
                ),
              ),
            if (!_isGemini) ...[
              const SizedBox(height: 8),
              TextField(
                controller: _baseUrl,
                decoration: const InputDecoration(
                  labelText: 'Base URL (optional)',
                  helperText: 'OpenAI, Groq, OpenRouter, LM Studio, Ollama…',
                  border: OutlineInputBorder(),
                  isDense: true,
                ),
              ),
            ],
            const SizedBox(height: 4),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              dense: true,
              title: const Text('Can listen to audio'),
              subtitle: Text(
                _acceptsAudio
                    ? 'Used for voice dictation.'
                    : 'Text-only model: used when a voice request falls back '
                        'is disabled, never for dictation.',
                style: textTheme.bodySmall,
              ),
              value: _acceptsAudio,
              onChanged: (v) => setState(() => _acceptsAudio = v),
            ),
            if (_error != null)
              Padding(
                padding: const EdgeInsets.only(top: 6),
                child: Text(_error!,
                    style: textTheme.bodySmall
                        ?.copyWith(color: Theme.of(context).colorScheme.error)),
              ),
            const SizedBox(height: 12),
            Row(
              children: [
                Expanded(
                  child: OutlinedButton(
                    onPressed: () => Navigator.of(context).pop(),
                    child: const Text('Cancel'),
                  ),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: FilledButton(
                    onPressed: _submit,
                    child: Text(
                        widget.initial == null ? 'Add to the chain' : 'Save'),
                  ),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}

// ---------------------------------------------------------------------------
// Shared widgets
// ---------------------------------------------------------------------------

class _Header extends StatelessWidget {
  const _Header();

  @override
  Widget build(BuildContext context) {
    final colorScheme = Theme.of(context).colorScheme;
    final textTheme = Theme.of(context).textTheme;
    return Row(
      children: [
        Container(
          width: 52,
          height: 52,
          decoration: BoxDecoration(
            color: colorScheme.primaryContainer,
            borderRadius: BorderRadius.circular(14),
          ),
          child: Icon(Icons.keyboard_alt_rounded,
              size: 28, color: colorScheme.onPrimaryContainer),
        ),
        const SizedBox(width: 14),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(appTitle,
                  style:
                      textTheme.titleLarge?.copyWith(fontWeight: FontWeight.w700)),
              Text(
                'System keyboard (IME) for Android',
                style: textTheme.bodySmall?.copyWith(
                  color: colorScheme.onSurface.withOpacity(0.7),
                ),
              ),
            ],
          ),
        ),
      ],
    );
  }
}

class _StatusCard extends StatelessWidget {
  const _StatusCard({
    required this.enabled,
    required this.onOpenSettings,
    required this.onShowPicker,
  });

  final bool enabled;
  final VoidCallback onOpenSettings;
  final VoidCallback onShowPicker;

  @override
  Widget build(BuildContext context) {
    final colorScheme = Theme.of(context).colorScheme;
    final textTheme = Theme.of(context).textTheme;
    final statusColor =
        enabled ? Colors.green.shade600 : colorScheme.error;

    return Card(
      child: Padding(
        padding: const EdgeInsets.all(20),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Container(
                  width: 12,
                  height: 12,
                  decoration: BoxDecoration(
                    color: statusColor,
                    shape: BoxShape.circle,
                  ),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    enabled ? 'Keyboard is enabled' : 'Keyboard not enabled yet',
                    style: textTheme.titleMedium,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 6),
            Text(
              enabled
                  ? 'Great! Open any text field and pick '
                      '$appTitle from the keyboard switcher.'
                  : 'Enable it in system settings, then pick it from the '
                      'keyboard switcher when a text field is focused.',
              style: textTheme.bodySmall?.copyWith(
                color: colorScheme.onSurface.withOpacity(0.75),
              ),
            ),
            const SizedBox(height: 14),
            SizedBox(
              width: double.infinity,
              child: FilledButton.icon(
                onPressed: onOpenSettings,
                icon: const Icon(Icons.settings_outlined),
                label: Text(enabled ? 'Keyboard settings' : 'Enable keyboard'),
              ),
            ),
            const SizedBox(height: 8),
            SizedBox(
              width: double.infinity,
              child: OutlinedButton.icon(
                onPressed: onShowPicker,
                icon: const Icon(Icons.keyboard_alt_outlined),
                label: const Text('Open keyboard switcher'),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _HowToCard extends StatelessWidget {
  const _HowToCard();

  @override
  Widget build(BuildContext context) {
    final textTheme = Theme.of(context).textTheme;
    final colorScheme = Theme.of(context).colorScheme;

    const steps = [
      'Tap "Enable keyboard" above and turn on OneLiton Keyboard in system settings.',
      'Add one or more AIs below (key + model) and grant the microphone.',
      'Open any text field in any app and pick OneLiton Keyboard.',
      'Type, or tap the mic to dictate and send for transcription.',
      'If an AI errors out mid-dictation, the next one answers the same '
          'recording — the keyboard remembers who worked and asks it first '
          'next time.',
    ];

    return Card(
      child: Padding(
        padding: const EdgeInsets.all(20),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('How it works', style: textTheme.titleMedium),
            const SizedBox(height: 10),
            for (var i = 0; i < steps.length; i++)
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Container(
                      width: 22,
                      height: 22,
                      alignment: Alignment.center,
                      decoration: BoxDecoration(
                        color: colorScheme.secondaryContainer,
                        shape: BoxShape.circle,
                      ),
                      child: Text(
                        '${i + 1}',
                        style: textTheme.labelSmall?.copyWith(
                          color: colorScheme.onSecondaryContainer,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        steps[i],
                        style: textTheme.bodySmall?.copyWith(
                          color: colorScheme.onSurface.withOpacity(0.8),
                        ),
                      ),
                    ),
                  ],
                ),
              ),
          ],
        ),
      ),
    );
  }
}
