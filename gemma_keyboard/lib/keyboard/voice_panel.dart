import 'dart:math' as math;

import 'package:flutter/material.dart';

import 'ime_theme.dart';
import 'keyboard_controller.dart';

/// Gboard-like voice overlay that replaces the key rows while recording.
class VoicePanel extends StatelessWidget {
  final KeyboardController controller;
  final VoidCallback onStop;
  final VoidCallback onCancel;

  const VoicePanel({
    super.key,
    required this.controller,
    required this.onStop,
    required this.onCancel,
  });

  @override
  Widget build(BuildContext context) {
    final theme = ImeTheme.of(context);
    final listening = controller.voiceState == VoiceStatus.listening ||
        controller.voiceState == VoiceStatus.connecting;
    final processing = controller.voiceState == VoiceStatus.processing;

    return SizedBox(
      width: double.infinity,
      height: 214,
      child: Column(
        children: [
          Expanded(
            child: GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTap: listening ? onStop : null,
              child: Column(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  if (processing)
                    SizedBox(
                      width: 36,
                      height: 36,
                      child: CircularProgressIndicator(
                        strokeWidth: 3,
                        color: theme.mic,
                      ),
                    )
                  else
                    _MicBurst(
                      level: controller.audioLevel,
                      color: listening ? theme.micActive : theme.mic,
                    ),
                  const SizedBox(height: 12),
                  Text(
                    controller.voiceMessage.isEmpty
                        ? (listening ? 'Listening…' : 'Voice')
                        : controller.voiceMessage,
                    textAlign: TextAlign.center,
                    style: TextStyle(
                      color: theme.keyText,
                      fontSize: 15,
                      fontWeight: FontWeight.w500,
                    ),
                  ),
                  const SizedBox(height: 10),
                  _LevelBars(
                    level: controller.audioLevel,
                    color: theme.mic,
                    active: listening,
                  ),
                ],
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 8),
            child: Row(
              children: [
                _RoundBtn(
                  icon: Icons.keyboard_alt_outlined,
                  color: theme.specialKey,
                  iconColor: theme.keyText,
                  onTap: onCancel,
                ),
                const Spacer(),
                if (listening)
                  _RoundBtn(
                    icon: Icons.stop_rounded,
                    color: theme.micActive,
                    iconColor: Colors.white,
                    onTap: onStop,
                  )
                else
                  const SizedBox(width: 48),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _MicBurst extends StatelessWidget {
  final double level;
  final Color color;
  const _MicBurst({required this.level, required this.color});

  @override
  Widget build(BuildContext context) {
    final ring = 48 + level * 28;
    return SizedBox(
      width: 84,
      height: 84,
      child: Center(
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 80),
          width: ring,
          height: ring,
          decoration: BoxDecoration(
            shape: BoxShape.circle,
            color: color.withValues(alpha: 0.14 + level * 0.2),
          ),
          child: Icon(Icons.mic, color: color, size: 36),
        ),
      ),
    );
  }
}

class _LevelBars extends StatelessWidget {
  final double level;
  final Color color;
  final bool active;
  const _LevelBars({
    required this.level,
    required this.color,
    required this.active,
  });

  @override
  Widget build(BuildContext context) {
    const n = 16;
    return SizedBox(
      height: 28,
      child: Row(
        mainAxisAlignment: MainAxisAlignment.center,
        children: [
          for (var i = 0; i < n; i++) ...[
            _bar(i, n),
            if (i != n - 1) const SizedBox(width: 3),
          ],
        ],
      ),
    );
  }

  Widget _bar(int i, int n) {
    final center = (n - 1) / 2;
    final dist = (i - center).abs() / center;
    final shape = 1 - dist * 0.45;
    final h = active ? (6 + (level * 22 + 4) * shape) : 6.0;
    return AnimatedContainer(
      duration: const Duration(milliseconds: 70),
      width: 3.5,
      height: math.max(6, h),
      decoration: BoxDecoration(
        color: color.withValues(alpha: active ? 0.85 : 0.35),
        borderRadius: BorderRadius.circular(2),
      ),
    );
  }
}

class _RoundBtn extends StatelessWidget {
  final IconData icon;
  final Color color;
  final Color iconColor;
  final VoidCallback onTap;
  const _RoundBtn({
    required this.icon,
    required this.color,
    required this.iconColor,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Material(
      color: color,
      shape: const CircleBorder(),
      child: InkWell(
        customBorder: const CircleBorder(),
        onTap: onTap,
        child: SizedBox(
          width: 48,
          height: 48,
          child: Icon(icon, color: iconColor, size: 24),
        ),
      ),
    );
  }
}
