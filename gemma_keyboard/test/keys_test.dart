import 'package:flutter_test/flutter_test.dart';
import 'package:gemma_keyboard/keyboard/keys.dart';

void main() {
  test('qwerty rows have Gboard widths', () {
    expect(KeyDefinitions.qwertyTop, hasLength(10));
    expect(KeyDefinitions.qwertyMid, hasLength(9));
    expect(KeyDefinitions.qwertyBot, hasLength(7));
    expect(KeyDefinitions.digits, hasLength(10));
  });

  test('long-press e offers accents', () {
    expect(KeyDefinitions.altsFor('e', shift: false), contains('é'));
    expect(KeyDefinitions.altsFor('e', shift: true), contains('É'));
  });

  test('unknown keys have no alts', () {
    expect(KeyDefinitions.altsFor('q', shift: false), isEmpty);
  });
}
