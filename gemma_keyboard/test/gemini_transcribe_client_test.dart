import 'package:flutter_test/flutter_test.dart';
import 'package:gemma_keyboard/services/gemini_transcribe_client.dart';

void main() {
  group('extractTranscript', () {
    test('reads plain text parts', () {
      final body = {
        'candidates': [
          {
            'content': {
              'parts': [
                {'text': 'hello world'},
              ],
            },
          },
        ],
      };
      expect(GeminiTranscribeClient.extractTranscript(body), 'hello world');
    });

    test('skips thought parts', () {
      final body = {
        'candidates': [
          {
            'content': {
              'parts': [
                {'text': 'thinking…', 'thought': true},
                {'text': 'কেমন আছো?'},
              ],
            },
          },
        ],
      };
      expect(GeminiTranscribeClient.extractTranscript(body), 'কেমন আছো?');
    });

    test('returns null when empty', () {
      expect(GeminiTranscribeClient.extractTranscript({}), isNull);
      expect(
        GeminiTranscribeClient.extractTranscript({
          'candidates': [
            {
              'content': {
                'parts': [
                  {'text': '   ', 'thought': true},
                ],
              },
            },
          ],
        }),
        isNull,
      );
    });
  });

  group('sanitize', () {
    test('strips empty token', () {
      expect(GeminiTranscribeClient.sanitize('<empty>'), '');
    });

    test('strips fences and quotes', () {
      expect(
        GeminiTranscribeClient.sanitize('```\nHello.\n```'),
        'Hello.',
      );
      expect(GeminiTranscribeClient.sanitize('"Hello."'), 'Hello.');
    });

    test('strips transcript prefix', () {
      expect(
        GeminiTranscribeClient.sanitize('Transcript: meet me at 5'),
        'meet me at 5',
      );
    });
  });
}
