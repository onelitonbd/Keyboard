# Android JVM test doubles

These tiny stand-ins provide just enough of Android's view API to compile and
exercise the real `KeyView` and provide `InputType` constants for field-policy
tests, without an SDK or emulator. The views model child text only; they do
**not** test Android rendering, real input connections, touch, accessibility or
voice. They are outside the Android source sets and are used only by
`scripts/test_keyboard_layout.sh`. Device testing is still needed.
