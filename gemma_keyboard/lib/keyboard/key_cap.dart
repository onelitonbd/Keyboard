import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'ime_theme.dart';

class KeyCap extends StatefulWidget {
  final Widget child;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;
  final VoidCallback? onLongPressEnd;
  final Color color;
  final Color pressedColor;
  final double height;
  final double? width;
  final int flex;
  final bool haptic;

  const KeyCap({
    super.key,
    required this.child,
    required this.onTap,
    required this.color,
    required this.pressedColor,
    this.onLongPress,
    this.onLongPressEnd,
    this.height = 46,
    this.width,
    this.flex = 1,
    this.haptic = true,
  });

  @override
  State<KeyCap> createState() => _KeyCapState();
}

class _KeyCapState extends State<KeyCap> {
  bool _pressed = false;

  void _down(PointerDownEvent _) => setState(() => _pressed = true);

  void _up(PointerUpEvent _) {
    setState(() => _pressed = false);
    widget.onLongPressEnd?.call();
  }

  void _cancel(PointerCancelEvent _) {
    setState(() => _pressed = false);
    widget.onLongPressEnd?.call();
  }

  @override
  Widget build(BuildContext context) {
    final theme = ImeTheme.of(context);
    final cap = Listener(
      onPointerDown: _down,
      onPointerUp: _up,
      onPointerCancel: _cancel,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: () {
          if (widget.haptic) HapticFeedback.selectionClick();
          widget.onTap();
        },
        onLongPress: widget.onLongPress == null
            ? null
            : () {
                HapticFeedback.mediumImpact();
                widget.onLongPress!();
              },
        onLongPressEnd: widget.onLongPressEnd == null
            ? null
            : (_) => widget.onLongPressEnd!(),
        onLongPressCancel: widget.onLongPressEnd,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 40),
          height: widget.height,
          width: widget.width,
          decoration: BoxDecoration(
            color: _pressed ? widget.pressedColor : widget.color,
            borderRadius: BorderRadius.circular(6),
            boxShadow: _pressed
                ? const []
                : [
                    BoxShadow(
                      color: theme.shadow,
                      offset: const Offset(0, 1),
                      blurRadius: 0.4,
                    ),
                  ],
          ),
          child: Center(child: widget.child),
        ),
      ),
    );

    if (widget.width != null) {
      return SizedBox(width: widget.width, height: widget.height, child: cap);
    }
    return Expanded(flex: widget.flex, child: cap);
  }
}

class LetterLabel extends StatelessWidget {
  final String text;
  final Color color;
  final double size;

  const LetterLabel(
    this.text, {
    super.key,
    required this.color,
    this.size = 22,
  });

  @override
  Widget build(BuildContext context) {
    return Text(
      text,
      style: TextStyle(
        color: color,
        fontSize: size,
        fontWeight: FontWeight.w400,
        height: 1,
      ),
    );
  }
}
