import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../services/gemini_transcribe_client.dart';
import '../services/settings_store.dart';

/// Drives the IME. Talks to Kotlin through `flash_keyboard/text` (commit /
/// delete / enter) and `flash_keyboard/audio` (record a WAV, then transcribe).
class KeyboardController extends ChangeNotifier {
  SettingsStore settings;

  static const textChannel = MethodChannel('flash_keyboard/text');
  static const audioChannel = MethodChannel('flash_keyboard/audio');

  VoiceStatus voiceState = VoiceStatus.idle;
  String voiceMessage = '';
  double audioLevel = 0;
  bool voiceActive = false;
  int _voiceGen = 0;

  /// EditorInfo IME action (search/send/go/done/newline).
  int imeAction = 0;
  int inputType = 0;

  KeyboardController(this.settings) {
    audioChannel.setMethodCallHandler(_onAudio);
    textChannel.setMethodCallHandler(_onText);
  }

  bool get isPasswordField {
    const variation = 0x00000ff0; // TYPE_MASK_VARIATION
    const password = 0x00000080; // TYPE_TEXT_VARIATION_PASSWORD
    const webPassword = 0x000000e0;
    const numberPassword = 0x00000010; // TYPE_NUMBER_VARIATION_PASSWORD
    final v = inputType & variation;
    return v == password || v == webPassword || v == numberPassword;
  }

  String get enterLabel {
    const mask = 0x000000ff; // IME_MASK_ACTION
    switch (imeAction & mask) {
      case 3: // SEARCH
        return 'search';
      case 4: // SEND
        return 'send';
      case 2: // GO
        return 'go';
      case 6: // DONE
        return 'done';
      case 5: // NEXT
        return 'next';
      default:
        return 'enter';
    }
  }

  Future<dynamic> _onAudio(MethodCall call) async {
    switch (call.method) {
      case 'onLevel':
        final v = call.arguments;
        if (v is num) {
          audioLevel = v.toDouble().clamp(0.0, 1.0);
          notifyListeners();
        }
      case 'onMaxDuration':
        if (voiceActive) await stopVoice();
    }
  }

  Future<dynamic> _onText(MethodCall call) async {
    switch (call.method) {
      case 'onStartInput':
        final args = (call.arguments as Map?) ?? {};
        imeAction = (args['imeAction'] as int?) ?? 0;
        inputType = (args['inputType'] as int?) ?? 0;
        try {
          await settings.reload();
        } catch (_) {}
        notifyListeners();
      case 'onFinishInput':
        if (voiceActive) await cancelVoice();
    }
  }

  Future<void> commit(String text) async {
    if (text.isEmpty) return;
    await textChannel.invokeMethod('commitText', {'text': text});
  }

  Future<void> deleteBackward([int count = 1]) async {
    await textChannel.invokeMethod('deleteBackward', {'count': count});
  }

  Future<void> enter() async {
    await textChannel.invokeMethod('performEnter');
  }

  Future<void> hide() async {
    await textChannel.invokeMethod('hideKeyboard');
  }

  Future<void> switchIme() async {
    await textChannel.invokeMethod('switchToNextIme');
  }

  Future<void> showImePicker() async {
    await textChannel.invokeMethod('showImePicker');
  }

  Future<String> textBeforeCursor([int count = 160]) async {
    if (isPasswordField) return '';
    try {
      return await textChannel.invokeMethod<String>(
            'getTextBeforeCursor',
            {'count': count},
          ) ??
          '';
    } catch (_) {
      return '';
    }
  }

  Future<bool> startVoice() async {
    if (voiceActive) return true;
    if (!settings.hasApiKey) {
      _set(VoiceStatus.noApiKey, 'Set API key in Flash Keyboard');
      return false;
    }
    bool hasPerm = false;
    try {
      hasPerm = await audioChannel.invokeMethod<bool>('hasPermission') ?? false;
    } catch (_) {}
    if (!hasPerm) {
      _set(VoiceStatus.needPermission, 'Grant mic in Flash Keyboard app');
      return false;
    }
    _set(VoiceStatus.connecting, 'Starting mic…');
    bool ok = false;
    try {
      ok = await audioChannel.invokeMethod<bool>('start') ?? false;
    } catch (e) {
      _set(VoiceStatus.error, 'Mic failed: $e');
      return false;
    }
    if (!ok) {
      _set(VoiceStatus.error, 'Could not start the microphone');
      return false;
    }
    voiceActive = true;
    audioLevel = 0;
    _set(VoiceStatus.listening, 'Listening… tap to stop');
    return true;
  }

  Future<void> cancelVoice() async {
    if (!voiceActive && voiceState == VoiceStatus.idle) return;
    _voiceGen++;
    voiceActive = false;
    try {
      await audioChannel.invokeMethod('cancel');
    } catch (_) {}
    _set(VoiceStatus.idle, '');
  }

  /// Stop recording, send the WAV to Gemini, insert the transcript.
  Future<void> stopVoice() async {
    if (!voiceActive) return;
    voiceActive = false;
    final gen = ++_voiceGen;
    _set(VoiceStatus.processing, 'Transcribing…');

    String? path;
    try {
      path = await audioChannel.invokeMethod<String>('stop');
    } catch (e) {
      if (gen == _voiceGen) {
        _set(VoiceStatus.error, 'Could not save recording');
      }
      return;
    }
    if (gen != _voiceGen) return;
    if (path == null || path.isEmpty) {
      _set(VoiceStatus.error, 'Speak a little longer');
      return;
    }

    Uint8List bytes;
    try {
      bytes = await File(path).readAsBytes();
    } catch (_) {
      if (gen == _voiceGen) {
        _set(VoiceStatus.error, 'Could not read recording');
      }
      return;
    } finally {
      try {
        await File(path).delete();
      } catch (_) {}
    }

    if (gen != _voiceGen) return;
    // ~0.4s of 16 kHz 16-bit mono plus the 44-byte header.
    if (bytes.length < 44 + 16000 * 2 * 0.35) {
      _set(VoiceStatus.error, 'Speak a little longer');
      return;
    }

    final client = GeminiTranscribeClient(apiKey: settings.apiKey.trim());
    try {
      final context = await textBeforeCursor(160);
      final text = await client.transcribe(
        wavBytes: bytes,
        language: settings.language,
        contextBefore: context,
        smartPunctuation: settings.smartPunctuation,
      );
      if (gen != _voiceGen) return;
      final trimmed = text.trim();
      if (trimmed.isEmpty) {
        _set(VoiceStatus.error, 'No speech detected');
        return;
      }
      await commit(_withTrailingSpace(trimmed));
      if (gen == _voiceGen) _set(VoiceStatus.idle, '');
    } on TranscribeException catch (e) {
      if (gen == _voiceGen) _set(VoiceStatus.error, e.message);
    } catch (e) {
      if (gen == _voiceGen) _set(VoiceStatus.error, e.toString());
    } finally {
      client.close();
    }
  }

  static String _withTrailingSpace(String text) {
    if (text.endsWith('\n') || text.endsWith(' ')) return text;
    return '$text ';
  }

  void _set(VoiceStatus s, String msg) {
    voiceState = s;
    voiceMessage = msg;
    if (s == VoiceStatus.idle) audioLevel = 0;
    notifyListeners();
  }

  @override
  void dispose() {
    audioChannel.setMethodCallHandler(null);
    textChannel.setMethodCallHandler(null);
    super.dispose();
  }
}

enum VoiceStatus {
  idle,
  connecting,
  listening,
  processing,
  needPermission,
  noApiKey,
  error,
}
