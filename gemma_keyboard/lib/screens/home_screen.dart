import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:permission_handler/permission_handler.dart';

import '../services/settings_store.dart';

class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key});

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> with WidgetsBindingObserver {
  static const _main = MethodChannel('flash_keyboard/main');

  SettingsStore? _settings;
  late final TextEditingController _keyCtrl;
  bool _obscureKey = true;
  bool _saving = false;
  PermissionStatus? _mic;
  bool _imeEnabled = false;
  bool _imeCurrent = false;

  @override
  void initState() {
    super.initState();
    _keyCtrl = TextEditingController();
    WidgetsBinding.instance.addObserver(this);
    _load();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _keyCtrl.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _load();
  }

  Future<void> _load() async {
    final s = await SettingsStore.load();
    final mic = await Permission.microphone.status;
    bool enabled = false;
    bool current = false;
    try {
      enabled = await _main.invokeMethod<bool>('isImeEnabled') ?? false;
      current = await _main.invokeMethod<bool>('isImeCurrent') ?? false;
    } catch (_) {}
    if (!mounted) return;
    _keyCtrl.text = s.apiKey;
    setState(() {
      _settings = s;
      _mic = mic;
      _imeEnabled = enabled;
      _imeCurrent = current;
    });
  }

  Future<void> _save(VoidCallback mutate) async {
    final s = _settings;
    if (s == null) return;
    mutate();
    setState(() => _saving = true);
    await s.save();
    if (mounted) setState(() => _saving = false);
  }

  Future<void> _saveKey() async {
    await _save(() => _settings!.apiKey = _keyCtrl.text.trim());
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(
          _settings!.hasApiKey ? 'API key saved on this device' : 'API key cleared',
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = _settings;
    return Scaffold(
      body: s == null
          ? const Center(child: CircularProgressIndicator())
          : CustomScrollView(
              slivers: [
                SliverAppBar.large(
                  title: const Text('Flash Keyboard'),
                  actions: [
                    if (_saving)
                      const Padding(
                        padding: EdgeInsets.only(right: 16),
                        child: Center(
                          child: SizedBox(
                            width: 18,
                            height: 18,
                            child: CircularProgressIndicator(strokeWidth: 2),
                          ),
                        ),
                      ),
                  ],
                ),
                SliverPadding(
                  padding: const EdgeInsets.fromLTRB(16, 0, 16, 32),
                  sliver: SliverList.list(
                    children: [
                      Text(
                        'Gboard-style keyboard. Voice typing is powered by '
                        'Gemini 3.1 Flash-Lite — you bring your own API key.',
                        style: Theme.of(context).textTheme.bodyLarge,
                      ),
                      const SizedBox(height: 20),
                      _setupCard(s),
                      const SizedBox(height: 16),
                      _keyCard(s),
                      const SizedBox(height: 16),
                      _voiceCard(s),
                      const SizedBox(height: 16),
                      _testCard(),
                      const SizedBox(height: 16),
                      Text(
                        'Audio is sent to Google’s Gemini API only when you tap the mic. '
                        'The key never leaves this device except as the x-goog-api-key header.',
                        style: Theme.of(context).textTheme.bodySmall?.copyWith(
                              color: Theme.of(context).colorScheme.onSurfaceVariant,
                            ),
                      ),
                    ],
                  ),
                ),
              ],
            ),
    );
  }

  Widget _setupCard(SettingsStore s) {
    final micOk = _mic?.isGranted ?? false;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text('Setup', style: Theme.of(context).textTheme.titleMedium),
            const SizedBox(height: 8),
            _step(
              done: s.hasApiKey,
              label: 'Save a Google AI Studio API key',
            ),
            _step(
              done: micOk,
              label: 'Grant microphone permission',
            ),
            _step(
              done: _imeEnabled,
              label: 'Enable Flash Keyboard in system settings',
            ),
            _step(
              done: _imeCurrent,
              label: 'Choose Flash Keyboard as the current IME',
            ),
            const SizedBox(height: 12),
            FilledButton.icon(
              onPressed: () async {
                final status = await Permission.microphone.request();
                if (mounted) setState(() => _mic = status);
              },
              icon: const Icon(Icons.mic),
              label: Text(micOk ? 'Microphone granted' : 'Grant microphone'),
            ),
            const SizedBox(height: 8),
            FilledButton.tonalIcon(
              onPressed: () => _main.invokeMethod('openImeSettings'),
              icon: const Icon(Icons.settings),
              label: const Text('Enable keyboard'),
            ),
            const SizedBox(height: 8),
            OutlinedButton.icon(
              onPressed: () => _main.invokeMethod('showImePicker'),
              icon: const Icon(Icons.keyboard),
              label: const Text('Choose keyboard'),
            ),
          ],
        ),
      ),
    );
  }

  Widget _step({required bool done, required String label}) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Row(
        children: [
          Icon(
            done ? Icons.check_circle : Icons.radio_button_unchecked,
            size: 20,
            color: done
                ? Theme.of(context).colorScheme.primary
                : Theme.of(context).colorScheme.outline,
          ),
          const SizedBox(width: 8),
          Expanded(child: Text(label)),
        ],
      ),
    );
  }

  Widget _keyCard(SettingsStore s) {
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              'Bring your own key',
              style: Theme.of(context).textTheme.titleMedium,
            ),
            const SizedBox(height: 8),
            const Text(
              'Get a free key at aistudio.google.com. Flash Keyboard uses '
              'gemini-3.1-flash-lite: tap the mic, speak, tap again — the '
              'WAV file is sent to Gemini and the transcript is inserted.',
            ),
            const SizedBox(height: 12),
            TextField(
              controller: _keyCtrl,
              obscureText: _obscureKey,
              autocorrect: false,
              enableSuggestions: false,
              keyboardType: TextInputType.visiblePassword,
              decoration: InputDecoration(
                labelText: 'Google AI Studio API key',
                border: const OutlineInputBorder(),
                suffixIcon: IconButton(
                  tooltip: _obscureKey ? 'Show' : 'Hide',
                  icon: Icon(
                    _obscureKey ? Icons.visibility : Icons.visibility_off,
                  ),
                  onPressed: () => setState(() => _obscureKey = !_obscureKey),
                ),
              ),
              onSubmitted: (_) => _saveKey(),
            ),
            const SizedBox(height: 12),
            Row(
              children: [
                FilledButton(
                  onPressed: _saveKey,
                  child: const Text('Save key'),
                ),
                const SizedBox(width: 8),
                TextButton(
                  onPressed: () {
                    _keyCtrl.clear();
                    _saveKey();
                  },
                  child: const Text('Clear'),
                ),
                const Spacer(),
                TextButton(
                  onPressed: () => _main.invokeMethod(
                    'openUrl',
                    {'url': 'https://aistudio.google.com/apikey'},
                  ),
                  child: const Text('Get a key'),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }

  Widget _voiceCard(SettingsStore s) {
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text('Voice typing', style: Theme.of(context).textTheme.titleMedium),
            const SizedBox(height: 8),
            DropdownButtonFormField<String>(
              value: s.language,
              isExpanded: true,
              decoration: const InputDecoration(
                labelText: 'Spoken language',
                border: OutlineInputBorder(),
              ),
              items: [
                for (final l in SettingsStore.languages)
                  DropdownMenuItem(value: l.code, child: Text(l.label)),
              ],
              onChanged: (v) {
                if (v == null) return;
                _save(() => s.language = v);
              },
            ),
            const SizedBox(height: 8),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Smart punctuation'),
              subtitle: const Text(
                'Gemini cleans fillers and adds punctuation so the text is ready to send.',
              ),
              value: s.smartPunctuation,
              onChanged: (v) => _save(() => s.smartPunctuation = v),
            ),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Double-space period'),
              subtitle: const Text('Two spaces insert “. ” like Gboard.'),
              value: s.doubleSpacePeriod,
              onChanged: (v) => _save(() => s.doubleSpacePeriod = v),
            ),
          ],
        ),
      ),
    );
  }

  Widget _testCard() {
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text('Try it', style: Theme.of(context).textTheme.titleMedium),
            const SizedBox(height: 8),
            const Text(
              'After enabling Flash Keyboard, tap this field and use the mic.',
            ),
            const SizedBox(height: 12),
            const TextField(
              maxLines: 5,
              decoration: InputDecoration(
                hintText: 'Type or dictate here…',
                border: OutlineInputBorder(),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
