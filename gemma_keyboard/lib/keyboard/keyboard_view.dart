import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'ime_theme.dart';
import 'key_cap.dart';
import 'keyboard_controller.dart';
import 'keys.dart';
import 'voice_panel.dart';

/// Gboard-like 4-row keyboard plus a toolbar (language + mic).
class KeyboardView extends StatefulWidget {
  final KeyboardController controller;
  const KeyboardView({super.key, required this.controller});

  @override
  State<KeyboardView> createState() => _KeyboardViewState();
}

class _KeyboardViewState extends State<KeyboardView> {
  KeyboardPage _page = KeyboardPage.letters;
  bool _shift = true;
  bool _caps = false;
  bool _lastWasSpace = false;
  List<String> _alts = const [];
  Timer? _backspaceRepeat;
  late final VoidCallback _listener;

  KeyboardController get c => widget.controller;

  @override
  void initState() {
    super.initState();
    _listener = () => setState(() {});
    c.addListener(_listener);
  }

  @override
  void dispose() {
    _backspaceRepeat?.cancel();
    c.removeListener(_listener);
    super.dispose();
  }

  String _shown(String key) {
    if (_page != KeyboardPage.letters) return key;
    if (key.length == 1 && _isLetter(key)) {
      return _shift ? key.toUpperCase() : key;
    }
    return key;
  }

  bool _isLetter(String s) =>
      s.length == 1 &&
      s.toLowerCase() != s.toUpperCase();

  void _type(String raw) {
    final text = _shown(raw);
    c.commit(text);
    _lastWasSpace = false;
    setState(() {
      _alts = const [];
      if (_shift && !_caps) _shift = false;
      if (text == '.' || text == '!' || text == '?' || text == '।') {
        _shift = true;
      }
    });
  }

  void _space() {
    if (c.settings.doubleSpacePeriod && _lastWasSpace) {
      c.deleteBackward();
      c.commit('. ');
      _lastWasSpace = false;
      setState(() => _shift = true);
      HapticFeedback.selectionClick();
      return;
    }
    c.commit(' ');
    _lastWasSpace = true;
    setState(() => _alts = const []);
    HapticFeedback.selectionClick();
  }

  void _toggleShift() {
    setState(() {
      if (_caps) {
        _caps = false;
        _shift = false;
      } else if (_shift) {
        _caps = true;
      } else {
        _shift = true;
      }
    });
  }

  void _showAlts(String key) {
    final list = KeyDefinitions.altsFor(key, shift: _shift);
    setState(() => _alts = list);
  }

  Future<void> _onMic() async {
    if (c.voiceActive || c.voiceState == VoiceStatus.listening) {
      await c.stopVoice();
    } else if (c.voiceState == VoiceStatus.processing) {
      return;
    } else {
      await c.startVoice();
    }
  }

  void _startBackspaceRepeat() {
    _backspaceRepeat?.cancel();
    _backspaceRepeat = Timer.periodic(const Duration(milliseconds: 55), (_) {
      c.deleteBackward();
    });
  }

  @override
  Widget build(BuildContext context) {
    final theme = ImeTheme.of(context);
    final bottom = MediaQuery.viewPaddingOf(context).bottom;
    final showVoice = c.voiceState == VoiceStatus.listening ||
        c.voiceState == VoiceStatus.connecting ||
        c.voiceState == VoiceStatus.processing;

    return Material(
      color: theme.background,
      child: Padding(
        padding: EdgeInsets.only(bottom: bottom > 0 ? bottom : 6),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          mainAxisAlignment: MainAxisAlignment.end,
          children: [
            _toolbar(theme),
            Stack(
              children: [
                if (showVoice)
                  VoicePanel(
                    controller: c,
                    onStop: () => c.stopVoice(),
                    onCancel: () => c.cancelVoice(),
                  )
                else
                  _rows(theme),
                if (_alts.isNotEmpty && !showVoice)
                  Positioned(
                    top: 0,
                    left: 0,
                    right: 0,
                    child: ColoredBox(
                      color: theme.background,
                      child: _altBar(theme),
                    ),
                  ),
              ],
            ),
          ],
        ),
      ),
    );
  }

  Widget _toolbar(ImeTheme theme) {
    final err = c.voiceState == VoiceStatus.error ||
        c.voiceState == VoiceStatus.noApiKey ||
        c.voiceState == VoiceStatus.needPermission;
    final listening = c.voiceState == VoiceStatus.listening;
    final status = c.voiceMessage.isNotEmpty
        ? c.voiceMessage
        : c.settings.languageLabel;

    return SizedBox(
      height: 42,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 8),
        child: Row(
          children: [
            GestureDetector(
              onTap: () => c.switchIme(),
              onLongPress: () => c.showImePicker(),
              child: Padding(
                padding: const EdgeInsets.only(right: 8),
                child: Icon(Icons.language, size: 20, color: theme.dimText),
              ),
            ),
            Icon(Icons.auto_awesome, size: 16, color: theme.mic),
            const SizedBox(width: 6),
            Expanded(
              child: Text(
                err ? c.voiceMessage : status,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: err ? const Color(0xFFD93025) : theme.dimText,
                  fontSize: 13,
                  fontWeight: FontWeight.w500,
                ),
              ),
            ),
            _micButton(theme, listening),
          ],
        ),
      ),
    );
  }

  Widget _micButton(ImeTheme theme, bool listening) {
    return Material(
      color: listening ? theme.micActive : theme.mic,
      shape: const CircleBorder(),
      child: InkWell(
        customBorder: const CircleBorder(),
        onTap: _onMic,
        child: SizedBox(
          width: 36,
          height: 36,
          child: Icon(
            listening ? Icons.stop_rounded : Icons.mic,
            color: theme.brightness == Brightness.dark && !listening
                ? const Color(0xFF202124)
                : Colors.white,
            size: 20,
          ),
        ),
      ),
    );
  }

  Widget _altBar(ImeTheme theme) {
    return SizedBox(
      height: 44,
      child: ListView.separated(
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
        scrollDirection: Axis.horizontal,
        itemCount: _alts.length,
        separatorBuilder: (_, __) => const SizedBox(width: 6),
        itemBuilder: (_, i) {
          final s = _alts[i];
          return KeyCap(
            width: 40,
            height: 36,
            flex: 0,
            color: theme.key,
            pressedColor: theme.keyPressed,
            onTap: () => _type(s),
            child: LetterLabel(s, color: theme.keyText, size: 18),
          );
        },
      ),
    );
  }

  Widget _rows(ImeTheme theme) {
    switch (_page) {
      case KeyboardPage.letters:
        return _letterRows(theme);
      case KeyboardPage.digits:
        return _digitRows(theme);
      case KeyboardPage.symbols:
        return _symbolRows(theme);
      case KeyboardPage.emoji:
        return _emojiRows(theme);
    }
  }

  Widget _letterRows(ImeTheme theme) {
    return Column(
      children: [
        _charRow(theme, KeyDefinitions.qwertyTop),
        const SizedBox(height: 6),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 14),
          child: _charRow(theme, KeyDefinitions.qwertyMid, padded: true),
        ),
        const SizedBox(height: 6),
        _bottomLetterRow(theme),
        const SizedBox(height: 6),
        _spaceRow(theme, pageKey: '123'),
      ],
    );
  }

  Widget _digitRows(ImeTheme theme) {
    return Column(
      children: [
        _charRow(theme, KeyDefinitions.digits),
        const SizedBox(height: 6),
        _charRow(theme, KeyDefinitions.digitsMid),
        const SizedBox(height: 6),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 4),
          child: Row(
            children: [
              _special(
                theme,
                label: r'=\<',
                onTap: () => setState(() => _page = KeyboardPage.symbols),
                flex: 2,
              ),
              const SizedBox(width: 5),
              ..._charsInRow(theme, KeyDefinitions.digitsBot),
              const SizedBox(width: 5),
              _backspace(theme, flex: 2),
            ],
          ),
        ),
        const SizedBox(height: 6),
        _spaceRow(theme, pageKey: 'ABC'),
      ],
    );
  }

  Widget _symbolRows(ImeTheme theme) {
    return Column(
      children: [
        _charRow(theme, KeyDefinitions.symbolsTop),
        const SizedBox(height: 6),
        _charRow(theme, KeyDefinitions.symbolsMid),
        const SizedBox(height: 6),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 4),
          child: Row(
            children: [
              _special(
                theme,
                label: '123',
                onTap: () => setState(() => _page = KeyboardPage.digits),
                flex: 2,
              ),
              const SizedBox(width: 5),
              ..._charsInRow(theme, KeyDefinitions.symbolsBot),
              const SizedBox(width: 5),
              _backspace(theme, flex: 2),
            ],
          ),
        ),
        const SizedBox(height: 6),
        _spaceRow(theme, pageKey: 'ABC'),
      ],
    );
  }

  Widget _emojiRows(ImeTheme theme) {
    final emojis = KeyDefinitions.emojis;
    return Column(
      children: [
        for (var r = 0; r < 3; r++) ...[
          _charRow(theme, emojis.sublist(r * 8, r * 8 + 8), fontSize: 22),
          const SizedBox(height: 6),
        ],
        _spaceRow(theme, pageKey: 'ABC'),
      ],
    );
  }

  Widget _charRow(
    ImeTheme theme,
    List<String> keys, {
    bool padded = false,
    double fontSize = 22,
  }) {
    return Padding(
      padding: EdgeInsets.symmetric(horizontal: padded ? 0 : 4),
      child: Row(children: _charsInRow(theme, keys, fontSize: fontSize)),
    );
  }

  List<Widget> _charsInRow(
    ImeTheme theme,
    List<String> keys, {
    double fontSize = 22,
  }) {
    final out = <Widget>[];
    for (var i = 0; i < keys.length; i++) {
      if (i > 0) out.add(const SizedBox(width: 5));
      final k = keys[i];
      out.add(
        KeyCap(
          color: theme.key,
          pressedColor: theme.keyPressed,
          onTap: () => _type(k),
          onLongPress: KeyDefinitions.longPress.containsKey(k.toLowerCase())
              ? () => _showAlts(k)
              : null,
          child: LetterLabel(_shown(k), color: theme.keyText, size: fontSize),
        ),
      );
    }
    return out;
  }

  Widget _bottomLetterRow(ImeTheme theme) {
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 4),
      child: Row(
        children: [
          _shiftKey(theme),
          const SizedBox(width: 5),
          ..._charsInRow(theme, KeyDefinitions.qwertyBot),
          const SizedBox(width: 5),
          _backspace(theme, flex: 2),
        ],
      ),
    );
  }

  Widget _spaceRow(ImeTheme theme, {required String pageKey}) {
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 4),
      child: Row(
        children: [
          _special(
            theme,
            label: pageKey,
            onTap: () {
              setState(() {
                if (pageKey == '123') {
                  _page = KeyboardPage.digits;
                } else {
                  _page = KeyboardPage.letters;
                }
                _alts = const [];
              });
            },
            flex: 2,
          ),
          const SizedBox(width: 5),
          _iconKey(
            theme,
            icon: Icons.emoji_emotions_outlined,
            onTap: () => setState(() => _page = KeyboardPage.emoji),
          ),
          const SizedBox(width: 5),
          KeyCap(
            color: theme.key,
            pressedColor: theme.keyPressed,
            onTap: () => _type(','),
            onLongPress: () => _showAlts(','),
            child: LetterLabel(',', color: theme.keyText),
          ),
          const SizedBox(width: 5),
          KeyCap(
            flex: 4,
            color: theme.key,
            pressedColor: theme.keyPressed,
            onTap: _space,
            child: Text(
              'space',
              style: TextStyle(
                color: theme.dimText,
                fontSize: 14,
                fontWeight: FontWeight.w500,
              ),
            ),
          ),
          const SizedBox(width: 5),
          KeyCap(
            color: theme.key,
            pressedColor: theme.keyPressed,
            onTap: () => _type('.'),
            onLongPress: () => _showAlts('.'),
            child: LetterLabel('.', color: theme.keyText),
          ),
          const SizedBox(width: 5),
          _enterKey(theme),
        ],
      ),
    );
  }

  Widget _shiftKey(ImeTheme theme) {
    final on = _shift || _caps;
    return KeyCap(
      flex: 2,
      color: on ? theme.key : theme.specialKey,
      pressedColor: theme.specialPressed,
      onTap: _toggleShift,
      child: Icon(
        _caps ? Icons.keyboard_capslock : Icons.arrow_upward,
        size: 20,
        color: theme.keyText,
      ),
    );
  }

  Widget _backspace(ImeTheme theme, {int flex = 2}) {
    return KeyCap(
      flex: flex,
      color: theme.specialKey,
      pressedColor: theme.specialPressed,
      onTap: () {
        c.deleteBackward();
        _lastWasSpace = false;
      },
      onLongPress: () {
        c.deleteBackward();
        _startBackspaceRepeat();
      },
      onLongPressEnd: () => _backspaceRepeat?.cancel(),
      child: Icon(Icons.backspace_outlined, size: 20, color: theme.keyText),
    );
  }

  Widget _special(
    ImeTheme theme, {
    required String label,
    required VoidCallback onTap,
    int flex = 1,
  }) {
    return KeyCap(
      flex: flex,
      color: theme.specialKey,
      pressedColor: theme.specialPressed,
      onTap: onTap,
      child: Text(
        label,
        style: TextStyle(
          color: theme.keyText,
          fontSize: 14,
          fontWeight: FontWeight.w600,
        ),
      ),
    );
  }

  Widget _iconKey(
    ImeTheme theme, {
    required IconData icon,
    required VoidCallback onTap,
    VoidCallback? onLongPress,
  }) {
    return KeyCap(
      flex: 1,
      color: theme.specialKey,
      pressedColor: theme.specialPressed,
      onTap: onTap,
      onLongPress: onLongPress,
      child: Icon(icon, size: 20, color: theme.keyText),
    );
  }

  Widget _enterKey(ImeTheme theme) {
    final label = c.enterLabel;
    return KeyCap(
      flex: 2,
      color: theme.enter,
      pressedColor: theme.enter.withValues(alpha: 0.78),
      onTap: () => c.enter(),
      child: label == 'enter'
          ? Icon(Icons.keyboard_return, size: 20, color: theme.enterIcon)
          : Text(
              label,
              style: TextStyle(
                color: theme.enterIcon,
                fontSize: 12,
                fontWeight: FontWeight.w700,
              ),
            ),
    );
  }
}
