import 'package:shared_preferences/shared_preferences.dart';

/// Persistent settings shared by the host app and the IME (two Flutter
/// engines, one Android process, same SharedPreferences file).
class SettingsStore {
  static const modelId = 'gemini-3.1-flash-lite';

  static const _kApiKey = 'gemini_api_key';
  static const _kLanguage = 'voice_language';
  static const _kSmartPunct = 'smart_punctuation';
  static const _kDoubleSpace = 'double_space_period';

  static const List<LanguageOption> languages = [
    LanguageOption('auto', 'Auto-detect'),
    LanguageOption('bn', 'বাংলা (Bangla)'),
    LanguageOption('en', 'English'),
    LanguageOption('hi', 'हिन्दी (Hindi)'),
    LanguageOption('ar', 'العربية (Arabic)'),
    LanguageOption('es', 'Español'),
    LanguageOption('fr', 'Français'),
    LanguageOption('de', 'Deutsch'),
    LanguageOption('pt', 'Português'),
    LanguageOption('ja', '日本語'),
    LanguageOption('ko', '한국어'),
    LanguageOption('zh', '中文'),
    LanguageOption('ru', 'Русский'),
    LanguageOption('tr', 'Türkçe'),
    LanguageOption('id', 'Indonesia'),
    LanguageOption('th', 'ไทย'),
    LanguageOption('vi', 'Tiếng Việt'),
    LanguageOption('it', 'Italiano'),
    LanguageOption('nl', 'Nederlands'),
    LanguageOption('pl', 'Polski'),
    LanguageOption('sv', 'Svenska'),
    LanguageOption('ur', 'اردو (Urdu)'),
    LanguageOption('ta', 'தமிழ் (Tamil)'),
  ];

  String apiKey;
  String language;
  bool smartPunctuation;
  bool doubleSpacePeriod;

  SettingsStore({
    required this.apiKey,
    required this.language,
    required this.smartPunctuation,
    required this.doubleSpacePeriod,
  });

  bool get hasApiKey => apiKey.trim().isNotEmpty;

  String get languageLabel {
    for (final l in languages) {
      if (l.code == language) return l.label;
    }
    return language;
  }

  static Future<SettingsStore> load() async {
    final p = await SharedPreferences.getInstance();
    return SettingsStore(
      apiKey: p.getString(_kApiKey) ?? '',
      language: p.getString(_kLanguage) ?? 'auto',
      smartPunctuation: p.getBool(_kSmartPunct) ?? true,
      doubleSpacePeriod: p.getBool(_kDoubleSpace) ?? true,
    );
  }

  Future<void> save() async {
    final p = await SharedPreferences.getInstance();
    await p.setString(_kApiKey, apiKey);
    await p.setString(_kLanguage, language);
    await p.setBool(_kSmartPunct, smartPunctuation);
    await p.setBool(_kDoubleSpace, doubleSpacePeriod);
  }

  Future<void> reload() async {
    final fresh = await SettingsStore.load();
    apiKey = fresh.apiKey;
    language = fresh.language;
    smartPunctuation = fresh.smartPunctuation;
    doubleSpacePeriod = fresh.doubleSpacePeriod;
  }
}

class LanguageOption {
  final String code;
  final String label;
  const LanguageOption(this.code, this.label);
}
