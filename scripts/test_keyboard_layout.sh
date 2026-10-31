#!/usr/bin/env bash
#
# Runs the pure-JVM keyboard regressions:
#   shift labels + row alignment, shift states (one-shot / locked),
#   the suggestion engine (completions, learning, next-word), and
#   Banglish -> Bangla transliteration (dictionary + rules).
# Requires `kotlinc` and `java` on PATH (or KOTLINC / JAVA overrides).
#
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KOTLINC="${KOTLINC:-kotlinc}"
JAVA="${JAVA:-java}"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

"$KOTLINC" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/KeyboardLayout.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/KeyboardPrimitives.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/SuggestionEngine.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/BanglaWords.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/BanglaTransliterator.kt" \
  "$ROOT/test/keyboard/KeyboardLayoutTest.kt" \
  -include-runtime -d "$OUT/keyboard-layout-tests.jar"

# Bangla needs a UTF-8 locale for the console output, not for the checks.
"$JAVA" -Dfile.encoding=UTF-8 -jar "$OUT/keyboard-layout-tests.jar"

"$KOTLINC" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/BanglaWords.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/BanglaTransliterator.kt" \
  "$ROOT/test/keyboard/BanglaTransliterationTest.kt" \
  -include-runtime -d "$OUT/bangla-tests.jar"

"$JAVA" -Dfile.encoding=UTF-8 -jar "$OUT/bangla-tests.jar"
