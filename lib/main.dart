import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Method channel bridging the Flutter settings UI and the native
/// [MainActivity] / IME side.
const MethodChannel _channel = MethodChannel('oneliton/keyboard');

const String appTitle = 'OneLiton Keyboard';

/// Preference keys. The IME (KeyboardService) reads the same keys from the
/// default SharedPreferences file (`<package>_preferences`), so changes made
/// here apply the next time the keyboard opens.
const String kPrefHaptics = 'haptics';
const String kPrefSound = 'sound';
const String kPrefTheme = 'theme';
const String kPrefLanguage = 'language';
const String kPrefGeminiKey = 'gemini_api_key';
const String kPrefModels = 'gemini_models';

/// Built-in default for the voice-dictation model.
const String kDefaultModelId = 'gemini-3.1-flash-lite';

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

  /// 'english' (default) or 'banglish' — Banglish types Bangla.
  String _language = 'english';

  // Voice input (Gemini BYOK)
  String _apiKey = '';
  final List<Map<String, dynamic>> _models = [];
  bool _micGranted = false;
  bool _testing = false;
  final TextEditingController _newModelController = TextEditingController();
  final TextEditingController _apiKeyController = TextEditingController();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _load();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _newModelController.dispose();
    _apiKeyController.dispose();
    super.dispose();
  }

  /// Re-check the IME + mic-permission state whenever the user comes back
  /// from system settings / the permission dialog.
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshImeStatus();
      _refreshMicStatus();
    }
  }

  Future<void> _load() async {
    final prefs = await SharedPreferences.getInstance();
    setState(() {
      _haptics = prefs.getBool(kPrefHaptics) ?? true;
      _sound = prefs.getBool(kPrefSound) ?? false;
      _theme = prefs.getString(kPrefTheme) ?? 'system';
      _language = prefs.getString(kPrefLanguage) ?? 'english';
      _apiKey = prefs.getString(kPrefGeminiKey) ?? '';
      _apiKeyController.text = _apiKey;
    });
    final rawModels = prefs.getString(kPrefModels);
    if (rawModels != null && rawModels.isNotEmpty) {
      try {
        final decoded = jsonDecode(rawModels);
        if (decoded is List) {
          for (final m in decoded) {
            if (m is Map && m['id'] is String && (m['id'] as String).isNotEmpty) {
              _models.add({
                'id': m['id'] as String,
                'name': (m['name'] is String && (m['name'] as String).isNotEmpty)
                    ? m['name'] as String
                    : _prettyModelId(m['id'] as String),
                'default': m['default'] == true,
              });
            }
          }
        }
      } catch (_) {
        // corrupt JSON — fall through to the default preset
      }
    }
    if (_models.isEmpty) _models.add(_presetModel());
    if (!_models.any((m) => m['default'] == true)) _models[0]['default'] = true;
    await _refreshImeStatus();
    await _refreshMicStatus();
  }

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

  Future<void> _saveLanguage(String value) async {
    setState(() => _language = value);
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(kPrefLanguage, value);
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

  // ---- Voice input (Gemini BYOK) ----------------------------------------

  Future<void> _saveApiKey(String value) async {
    setState(() => _apiKey = value);
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(kPrefGeminiKey, value.trim());
  }

  Future<void> _saveModels() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(kPrefModels, jsonEncode(_models));
  }

  void _addModel() {
    final id = _newModelController.text.trim();
    if (id.isEmpty) return;
    if (!RegExp(r'^[a-zA-Z0-9._-]+$').hasMatch(id)) {
      _snackbar('Model IDs look like gemini-3.5-flash-lite (letters, numbers, '
          'dots, dashes).');
      return;
    }
    if (_models.any((m) => m['id'] == id)) {
      _snackbar('That model is already in the list.');
      return;
    }
    setState(() {
      _models.add({
        'id': id,
        'name': _prettyModelId(id),
        'default': _models.isEmpty,
      });
      _newModelController.clear();
    });
    _saveModels();
  }

  void _removeModel(int index) {
    final removed = _models[index];
    setState(() {
      _models.removeAt(index);
      if (_models.isEmpty) {
        _models.add(_presetModel());
      } else if (removed['default'] == true) {
        _models[0]['default'] = true;
      } else if (!_models.any((m) => m['default'] == true)) {
        _models[0]['default'] = true;
      }
    });
    _saveModels();
  }

  void _setDefaultModel(int index) {
    setState(() {
      for (var i = 0; i < _models.length; i++) {
        _models[i]['default'] = i == index;
      }
    });
    _saveModels();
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

  Future<void> _testConnection() async {
    final key = _apiKey.trim();
    final model = _models.firstWhere(
      (m) => m['default'] == true,
      orElse: () => _models.first,
    );
    setState(() => _testing = true);
    try {
      final result = await _channel.invokeMethod<String>(
        'testGemini',
        {'key': key, 'model': model['id'] as String},
      );
      _snackbar(result ?? 'Done.');
    } on PlatformException catch (e) {
      _snackbar('Test failed: ${e.message ?? e.code}');
    } on MissingPluginException {
      _snackbar('Native side unavailable — rebuild the app from source.');
    } finally {
      if (mounted) setState(() => _testing = false);
    }
  }

  static Map<String, dynamic> _presetModel() => {
        'id': kDefaultModelId,
        'name': 'Gemini 3.1 Flash Lite',
        'default': true,
      };

  static String _prettyModelId(String id) => id
      .split('-')
      .map((w) => w.isEmpty ? w : w[0].toUpperCase() + w.substring(1))
      .join(' ');

  // ---- build -------------------------------------------------------------

  @override
  Widget build(BuildContext context) {
    final textTheme = Theme.of(context).textTheme;
    final colorScheme = Theme.of(context).colorScheme;

    return Scaffold(
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.all(20),
          children: [
            _Header(),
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
                    const EdgeInsets.symmetric(horizontal: 20, vertical: 16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Expanded(
                          child: Text('Typing language',
                              style: textTheme.titleMedium),
                        ),
                        if (_language == 'banglish')
                          const Text('বাংলা',
                              style: TextStyle(
                                  fontSize: 18, fontWeight: FontWeight.w600)),
                      ],
                    ),
                    const SizedBox(height: 4),
                    Text(
                      _language == 'banglish'
                          ? 'Banglish — type "ami kemon achi" and get '
                              '"আমি কেমন আছি"'
                          : 'English — plain QWERTY',
                      style: textTheme.bodySmall,
                    ),
                    const SizedBox(height: 12),
                    Row(
                      children: [
                        ('english', 'English', 'A'),
                        ('banglish', 'Banglish', 'অ'),
                      ].map((option) {
                        return Expanded(
                          child: Padding(
                            padding: const EdgeInsets.symmetric(horizontal: 4),
                            child: ChoiceChip(
                              label: Row(
                                mainAxisAlignment: MainAxisAlignment.center,
                                children: [
                                  Text(option.$3,
                                      style: const TextStyle(fontSize: 16)),
                                  const SizedBox(width: 8),
                                  Text(option.$2),
                                ],
                              ),
                              selected: _language == option.$1,
                              onSelected: (_) => _saveLanguage(option.$1),
                            ),
                          ),
                        );
                      }).toList(),
                    ),
                    if (_language == 'banglish') ...[
                      const SizedBox(height: 10),
                      Text(
                        'The suggestion strip above the keys shows the Bangla '
                        'spelling of the word you are typing. Tap it to accept.',
                        style: textTheme.bodySmall,
                      ),
                    ],
                  ],
                ),
              ),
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
            _VoiceCard(
              apiKey: _apiKey,
              apiKeyController: _apiKeyController,
              onApiKeyChanged: _saveApiKey,
              models: _models,
              onAddModel: _addModel,
              newModelController: _newModelController,
              onRemoveModel: _removeModel,
              onSetDefaultModel: _setDefaultModel,
              micGranted: _micGranted,
              onRequestMic: _requestMic,
              testing: _testing,
              onTest: _testConnection,
            ),
            const SizedBox(height: 16),
            _HowToCard(),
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
// Voice input card
// ---------------------------------------------------------------------------

class _VoiceCard extends StatelessWidget {
  const _VoiceCard({
    required this.apiKey,
    required this.apiKeyController,
    required this.onApiKeyChanged,
    required this.models,
    required this.onAddModel,
    required this.newModelController,
    required this.onRemoveModel,
    required this.onSetDefaultModel,
    required this.micGranted,
    required this.onRequestMic,
    required this.testing,
    required this.onTest,
  });

  final String apiKey;
  final TextEditingController apiKeyController;
  final ValueChanged<String> onApiKeyChanged;
  final List<Map<String, dynamic>> models;
  final VoidCallback onAddModel;
  final TextEditingController newModelController;
  final ValueChanged<int> onRemoveModel;
  final ValueChanged<int> onSetDefaultModel;
  final bool micGranted;
  final VoidCallback onRequestMic;
  final bool testing;
  final VoidCallback onTest;

  @override
  Widget build(BuildContext context) {
    final textTheme = Theme.of(context).textTheme;
    final colorScheme = Theme.of(context).colorScheme;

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
                Text('Voice input (Gemini)', style: textTheme.titleMedium),
              ],
            ),
            const SizedBox(height: 6),
            Text(
              'Tap the mic on the keyboard to dictate (up to 3:00), then tap '
              'send. Gemini transcribes it and the text is typed into the '
              'field. Bring your own API key — your audio only ever goes to '
              'Google with that key.\n\n'
              'Tip: the fastest way to set the key is from the keyboard '
              'itself — tap the gear button on the keyboard (or hold the '
              'mic). That screen saves the key exactly where the mic reads '
              'it from.',
              style: textTheme.bodySmall?.copyWith(
                color: colorScheme.onSurface.withOpacity(0.75),
              ),
            ),
            const SizedBox(height: 12),
            TextField(
              controller: apiKeyController,
              onChanged: onApiKeyChanged,
              decoration: const InputDecoration(
                labelText: 'Gemini API key',
                hintText: 'AIza…',
                border: OutlineInputBorder(),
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
                    onPressed: testing
                        ? null
                        : (apiKey.trim().isEmpty ? null : onTest),
                    icon: SizedBox(
                      width: 16,
                      height: 16,
                      child: testing
                          ? const CircularProgressIndicator(strokeWidth: 2)
                          : const Icon(Icons.network_check_outlined, size: 16),
                    ),
                    label: Text(testing ? 'Testing…' : 'Test key'),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 14),
            Text('Transcription models', style: textTheme.titleSmall),
            const SizedBox(height: 2),
            Text(
              'Tap a model to make it the default.',
              style: textTheme.bodySmall?.copyWith(
                color: colorScheme.onSurface.withOpacity(0.6),
              ),
            ),
            const SizedBox(height: 6),
            for (var i = 0; i < models.length; i++)
              _ModelTile(
                key: ValueKey('${models[i]['id']}_$i'),
                name: models[i]['name'] as String,
                id: models[i]['id'] as String,
                isDefault: models[i]['default'] == true,
                onSetDefault: () => onSetDefaultModel(i),
                onRemove: () => onRemoveModel(i),
              ),
            const SizedBox(height: 8),
            Row(
              children: [
                Expanded(
                  child: TextField(
                    controller: newModelController,
                    onSubmitted: (_) => onAddModel(),
                    decoration: const InputDecoration(
                      hintText: 'e.g. gemini-3.5-flash-lite',
                      border: OutlineInputBorder(),
                      isDense: true,
                    ),
                  ),
                ),
                const SizedBox(width: 10),
                FilledButton.tonalIcon(
                  onPressed: onAddModel,
                  icon: const Icon(Icons.add, size: 18),
                  label: const Text('Add'),
                ),
              ],
            ),
            const SizedBox(height: 6),
            Text(
              'Get a free key at aistudio.google.com/apikey',
              style: textTheme.bodySmall?.copyWith(
                color: colorScheme.onSurface.withOpacity(0.6),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _ModelTile extends StatelessWidget {
  const _ModelTile({
    super.key,
    required this.name,
    required this.id,
    required this.isDefault,
    required this.onSetDefault,
    required this.onRemove,
  });

  final String name;
  final String id;
  final bool isDefault;
  final VoidCallback onSetDefault;
  final VoidCallback onRemove;

  @override
  Widget build(BuildContext context) {
    final textTheme = Theme.of(context).textTheme;
    final colorScheme = Theme.of(context).colorScheme;
    return Material(
      color: isDefault ? colorScheme.secondaryContainer : Colors.transparent,
      borderRadius: BorderRadius.circular(10),
      child: InkWell(
        borderRadius: BorderRadius.circular(10),
        onTap: onSetDefault,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
          child: Row(
            children: [
              Icon(
                isDefault ? Icons.star_rounded : Icons.star_border_rounded,
                size: 20,
                color: isDefault
                    ? colorScheme.onSecondaryContainer
                    : colorScheme.onSurface.withOpacity(0.4),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(name, style: textTheme.bodyMedium),
                    Text(
                      id,
                      style: textTheme.bodySmall?.copyWith(
                        color: colorScheme.onSurface.withOpacity(0.55),
                      ),
                    ),
                  ],
                ),
              ),
              IconButton(
                icon: const Icon(Icons.delete_outline, size: 18),
                visualDensity: VisualDensity.compact,
                onPressed: onRemove,
              ),
            ],
          ),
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
      'Add your Gemini API key (voice input section) and grant the microphone.',
      'Open any text field in any app and pick OneLiton Keyboard.',
      'Type, or tap the mic to dictate and send for transcription.',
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
