#!/usr/bin/env bash
#
# Runs JVM regressions for layout, composing, offline typing, policy, UI state,
# and the multi-AI failover brain.
# KeyView uses lightweight Android view stand-ins from test/keyboard/android-stubs.
# Requires `python3`, `kotlinc`, and `java` on PATH (or KOTLINC / JAVA overrides).
#
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KOTLINC="${KOTLINC:-kotlinc}"
JAVA="${JAVA:-java}"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

# When TEST_LOG is set, mirror everything (kotlinc diagnostics included) into
# it so CI can upload the reason a compile failed as a build artifact.
TEST_LOG="${TEST_LOG:-}"
if [ -n "$TEST_LOG" ]; then
  mkdir -p "$(dirname "$TEST_LOG")"
  exec > >(tee -a "$TEST_LOG") 2>&1
fi

python3 "$ROOT/scripts/build_avro_rules.py" --check
python3 "$ROOT/test/keyboard/verify_subtypes.py" "$ROOT/android/app/src/main/res/xml/method.xml"

"$KOTLINC" \
  "$ROOT"/test/keyboard/android-stubs/*.kt \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/KeyboardLayout.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/KeyView.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/PhoneticEngine.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/AvroGrammar.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/SuggestionEngine.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/EditorPolicy.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/ComposingSession.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/KeyboardUiState.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/AsyncStamp.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/AiBackend.kt" \
  "$ROOT/android/app/src/main/kotlin/com/example/keyboard/AiFailover.kt" \
  "$ROOT/test/keyboard/KeyboardLayoutTest.kt" \
  "$ROOT/test/keyboard/KeyViewTest.kt" \
  "$ROOT/test/keyboard/TypingEngineTest.kt" \
  "$ROOT/test/keyboard/EditingSessionTest.kt" \
  "$ROOT/test/keyboard/KeyboardUiStateTest.kt" \
  "$ROOT/test/keyboard/AiFailoverTest.kt" \
  -include-runtime -d "$OUT/keyboard-layout-tests.jar"

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT/keyboard-layout-tests.jar" KeyboardLayoutTestKt
"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT/keyboard-layout-tests.jar" KeyViewTestKt
"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT/keyboard-layout-tests.jar" TypingEngineTestKt \
  "$ROOT/android/app/src/main/assets/avro/AvroPhonetic.tsv" \
  "$ROOT/test/keyboard/data/rupantor-corpus.tsv" \
  "$ROOT/android/app/src/main/assets/dictionaries/words_en.txt" \
  "$ROOT/android/app/src/main/assets/dictionaries/words_bn.txt"
"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT/keyboard-layout-tests.jar" EditingSessionTestKt \
  "$ROOT/android/app/src/main/assets/avro/AvroPhonetic.tsv"
"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT/keyboard-layout-tests.jar" KeyboardUiStateTestKt
"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT/keyboard-layout-tests.jar" AiFailoverTestKt
