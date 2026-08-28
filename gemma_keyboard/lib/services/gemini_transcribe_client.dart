import 'dart:convert';
import 'dart:typed_data';

import 'package:http/http.dart' as http;

/// Sends a recorded WAV file to Gemini 3.1 Flash-Lite and returns a
/// keyboard-ready transcript.
///
/// Flow: audio bytes → `inlineData` (audio/wav) → generateContent → text.
/// The model is used as a speech-to-text engine, not as a chatbot.
class GeminiTranscribeClient {
  static const modelId = 'gemini-3.1-flash-lite';
  static const _endpoint =
      'https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent';

  final String apiKey;
  final http.Client _http;

  GeminiTranscribeClient({required this.apiKey, http.Client? httpClient})
      : _http = httpClient ?? http.Client();

  Future<String> transcribe({
    required Uint8List wavBytes,
    required String language,
    String? contextBefore,
    bool smartPunctuation = true,
  }) async {
    if (wavBytes.length < 44) {
      throw TranscribeException('Recording was too short.');
    }

    final payload = _buildPayload(
      wavBytes: wavBytes,
      language: language,
      contextBefore: contextBefore,
      smartPunctuation: smartPunctuation,
    );

    http.Response res;
    try {
      res = await _post(payload);
    } on TranscribeException {
      rethrow;
    } catch (e) {
      throw TranscribeException('Network error: $e');
    }

    if (res.statusCode == 400) {
      // thinkingBudget is not accepted on some model revisions — retry plain.
      final retried = Map<String, dynamic>.from(payload);
      final gen = Map<String, dynamic>.from(
        (retried['generationConfig'] as Map).cast<String, dynamic>(),
      );
      gen.remove('thinkingConfig');
      retried['generationConfig'] = gen;
      try {
        res = await _post(retried);
      } catch (e) {
        throw TranscribeException('Network error: $e');
      }
    }

    if (res.statusCode != 200) {
      throw TranscribeException(_friendlyHttpError(res.statusCode, res.body));
    }

    Map<String, dynamic> decoded;
    try {
      decoded = jsonDecode(res.body) as Map<String, dynamic>;
    } catch (_) {
      throw TranscribeException('Unexpected response from Gemini.');
    }

    final text = extractTranscript(decoded);
    if (text == null) {
      throw TranscribeException(_blockReason(decoded) ?? 'Empty transcript.');
    }
    return sanitize(text);
  }

  Future<http.Response> _post(Map<String, dynamic> payload) {
    return _http
        .post(
          Uri.parse(_endpoint),
          headers: {
            'Content-Type': 'application/json',
            'x-goog-api-key': apiKey,
          },
          body: jsonEncode(payload),
        )
        .timeout(const Duration(seconds: 45));
  }

  Map<String, dynamic> _buildPayload({
    required Uint8List wavBytes,
    required String language,
    String? contextBefore,
    required bool smartPunctuation,
  }) {
    final langRule = switch (language) {
      'auto' =>
        'Preserve the spoken language. Do not translate. If the speaker mixes languages, keep the mix.',
      'bn' =>
        'The speech is Bangla (Bengali). Transcribe in Bengali script (বাংলা). Do not translate into English.',
      'en' => 'The speech is English. Transcribe in English.',
      _ =>
        'The speech is in language code "$language". Transcribe in that language. Do not translate.',
    };

    final punctRule = smartPunctuation
        ? 'Add natural punctuation and capitalization so the text is ready to insert into a text field. Remove filler words (um, uh, আহ, মানে, like) unless they carry meaning.'
        : 'Transcribe verbatim. Do not add extra punctuation.';

    final contextRule = (contextBefore != null && contextBefore.trim().isNotEmpty)
        ? 'The user is already typing this text before the cursor:\n"""${_clip(contextBefore, 240)}"""\nContinue from there if the speech is a continuation. Do not repeat the existing text.'
        : 'There is no surrounding text.';

    return {
      'systemInstruction': {
        'parts': [
          {
            'text':
                'You are a speech-to-text engine for a mobile keyboard.\n'
                'Output ONLY the transcript. No quotes, labels, markdown, or commentary.\n'
                'Do not answer questions in the audio — transcribe them.\n'
                'If the audio is silent or unintelligible, output the single token: <empty>\n'
                '$langRule\n'
                '$punctRule',
          },
        ],
      },
      'contents': [
        {
          'role': 'user',
          'parts': [
            {
              'inlineData': {
                'mimeType': 'audio/wav',
                'data': base64Encode(wavBytes),
              },
            },
            {
              'text': 'Transcribe this recording.\n$contextRule',
            },
          ],
        },
      ],
      'generationConfig': {
        'temperature': 0.1,
        'maxOutputTokens': 2048,
        'responseMimeType': 'text/plain',
        'thinkingConfig': {'thinkingBudget': 0},
      },
    };
  }

  /// Pulls visible (non-thought) text out of a generateContent JSON body.
  static String? extractTranscript(Map<String, dynamic> body) {
    final candidates = body['candidates'];
    if (candidates is! List || candidates.isEmpty) return null;
    final first = candidates.first;
    if (first is! Map) return null;
    final content = first['content'];
    if (content is! Map) return null;
    final parts = content['parts'];
    if (parts is! List || parts.isEmpty) return null;
    final buf = StringBuffer();
    for (final p in parts) {
      if (p is! Map) continue;
      if (p['thought'] == true) continue;
      final t = p['text'];
      if (t is String) buf.write(t);
    }
    final out = buf.toString().trim();
    return out.isEmpty ? null : out;
  }

  static String? _blockReason(Map<String, dynamic> body) {
    final feedback = body['promptFeedback'];
    if (feedback is Map && feedback['blockReason'] != null) {
      return 'Gemini blocked the audio (${feedback['blockReason']}).';
    }
    final candidates = body['candidates'];
    if (candidates is List && candidates.isNotEmpty) {
      final first = candidates.first;
      if (first is Map && first['finishReason'] == 'SAFETY') {
        return 'Gemini blocked the audio (safety).';
      }
    }
    return null;
  }

  /// Strips model chrome (fences, quotes, the silent token).
  static String sanitize(String raw) {
    var t = raw.trim();
    if (t == '<empty>' || t.toLowerCase() == '<empty>') return '';
    if (t.startsWith('```') && t.endsWith('```')) {
      t = t.replaceFirst(RegExp(r'^```[a-zA-Z0-9]*\n?'), '');
      t = t.replaceFirst(RegExp(r'\n?```$'), '');
      t = t.trim();
    }
    if ((t.startsWith('"') && t.endsWith('"') && t.length >= 2) ||
        (t.startsWith("'") && t.endsWith("'") && t.length >= 2)) {
      t = t.substring(1, t.length - 1).trim();
    }
    const prefixes = [
      'Transcript:',
      'Transcription:',
      'Here is the transcript:',
    ];
    for (final p in prefixes) {
      if (t.toLowerCase().startsWith(p.toLowerCase())) {
        t = t.substring(p.length).trim();
      }
    }
    return t;
  }

  static String _friendlyHttpError(int code, String body) {
    String detail = '';
    try {
      final decoded = jsonDecode(body);
      if (decoded is Map && decoded['error'] is Map) {
        detail = (decoded['error']['message'] as String?) ?? '';
      }
    } catch (_) {}
    switch (code) {
      case 400:
        return detail.isEmpty ? 'Bad request to Gemini.' : detail;
      case 401:
      case 403:
        return 'API key rejected. Check the key in settings.';
      case 404:
        return 'Model $modelId was not found for this key.';
      case 429:
        return 'Gemini rate limit hit. Try again in a moment.';
      default:
        return detail.isEmpty
            ? 'Gemini HTTP $code'
            : 'Gemini HTTP $code: $detail';
    }
  }

  static String _clip(String s, int n) {
    final t = s.trim();
    if (t.length <= n) return t;
    return t.substring(t.length - n);
  }

  void close() => _http.close();
}

class TranscribeException implements Exception {
  final String message;
  TranscribeException(this.message);
  @override
  String toString() => message;
}
