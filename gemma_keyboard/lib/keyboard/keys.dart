/// Static Gboard-like layouts and long-press character maps.
class KeyDefinitions {
  static const List<String> qwertyTop = [
    'q', 'w', 'e', 'r', 't', 'y', 'u', 'i', 'o', 'p',
  ];
  static const List<String> qwertyMid = [
    'a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l',
  ];
  static const List<String> qwertyBot = [
    'z', 'x', 'c', 'v', 'b', 'n', 'm',
  ];

  static const List<String> digits = [
    '1', '2', '3', '4', '5', '6', '7', '8', '9', '0',
  ];
  static const List<String> digitsMid = [
    '@', '#', r'$', '_', '&', '-', '+', '(', ')', '/',
  ];
  static const List<String> digitsBot = [
    '*', '"', "'", ':', ';', '!', '?',
  ];

  static const List<String> symbolsTop = [
    '~', '`', '|', '•', '√', 'π', '÷', '×', '¶', '∆',
  ];
  static const List<String> symbolsMid = [
    '£', '€', '¥', '^', '°', '=', '{', '}', r'\', '%',
  ];
  static const List<String> symbolsBot = [
    '<', '>', '[', ']', '©', '®', '™',
  ];

  static const List<String> emojis = [
    '😀', '😂', '🥰', '😍', '🤔', '😅', '😊', '😎',
    '😢', '😭', '😡', '🤗', '👍', '👎', '🙏', '👏',
    '🔥', '❤️', '✨', '🎉', '💯', '✅', '⭐', '💡',
    '👋', '💪', '🫶', '👌', '🙌', '🤝', '😴', '🤩',
    '☀️', '🌙', '🌸', '🍕', '☕', '🎵', '📱', '📝',
  ];

  /// Gboard-style long-press alternatives. Keys are lowercase.
  static const Map<String, List<String>> longPress = {
    'a': ['à', 'á', 'â', 'ä', 'æ', 'ã', 'å', 'ā'],
    'c': ['ç', 'ć', 'č'],
    'e': ['è', 'é', 'ê', 'ë', 'ē', 'ė', 'ę'],
    'i': ['ì', 'í', 'î', 'ï', 'ī', 'į'],
    'l': ['ł'],
    'n': ['ñ', 'ń'],
    'o': ['ò', 'ó', 'ô', 'ö', 'œ', 'õ', 'ø', 'ō'],
    's': ['ß', 'ś', 'š'],
    'u': ['ù', 'ú', 'û', 'ü', 'ū'],
    'y': ['ÿ'],
    'z': ['ž', 'ź', 'ż'],
    '1': ['¹', '½', '⅓', '¼', '⅛'],
    '2': ['²', '⅔'],
    '3': ['³', '¾'],
    '4': ['⁴'],
    '0': ['⁰', 'ⁿ', '∅'],
    '-': ['—', '–', '·', '_'],
    '/': [r'\', '÷'],
    r'$': ['¢', '€', '£', '¥', '₱', '₩', '₹'],
    '&': ['§'],
    '"': ['“', '”', '«', '»'],
    "'": ['‘', '’', '`'],
    '?': ['¿', '‽'],
    '!': ['¡'],
    '%': ['‰', '℅'],
    '.': ['…', '•'],
    ',': ['،'],
    '(': ['[', '{', '<'],
    ')': [']', '}', '>'],
  };

  static List<String> altsFor(String key, {required bool shift}) {
    final list = longPress[key.toLowerCase()];
    if (list == null) return const [];
    if (!shift) return list;
    return [
      for (final s in list) s.toUpperCase(),
    ];
  }
}

enum KeyboardPage { letters, digits, symbols, emoji }
