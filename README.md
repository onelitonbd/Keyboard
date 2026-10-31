# OneLiton Keyboard

A **system-wide Android keyboard (IME)** shipped as a Flutter app. The Flutter
app is the settings/launcher UI; the keyboard itself is a native Kotlin
`InputMethodService` living in the same APK.

> **Why two technologies?** Android only allows *native* services
> (`InputMethodService`) to be system keyboards. Flutter can't replace that
> layer — so the app uses the proven hybrid pattern: Kotlin owns the IME
> (key grid, text committing), Flutter owns everything the user sees in the
> app (settings, enable flow, theming).

```
┌────────────────────────────────────────────────────────┐
│  APK: com.example.keyboard                             │
│                                                        │
│  Flutter app (lib/main.dart)          Kotlin (android) │
│  ┌──────────────────────────┐         ┌──────────────┐ │
│  │ Settings UI (Material 3) │◄──ch.──►│ MainActivity │ │
│  │  • enable IME button     │         │ (MethodChan.)│ │
│  │  • haptics / sound /theme│         └──────────────┘ │
│  └────────────┬─────────────┘         ┌──────────────┐ │
│               │ SharedPreferences     │ Keyboard-    │ │
│               ▼                       │ Service (IME)│ │
│      <package>_preferences  ◄──reads──│  QWERTY grid │ │
│                                       │  Input-      │ │
│                                       │  Connection  │ │
│                                       └──────┬───────┘ │
└──────────────────────────────────────────────┼─────────
                                               ▼
                                   system text fields
                                   (any app on the phone)
```

## Features (v2 — Gboard-2026 style)

- Top toolbar: **mic · live recording timer · send** — voice dictation
- **Voice input (BYOK)**: tap mic → record (auto-stops at 3:00, or send
  early; tap mic again to cancel) → your own Gemini API key transcribes it →
  the text is typed into the field. No language selection — Gemini detects
  the language automatically
- **Set the key from the keyboard**: tap the **gear** on the toolbar (or
  hold the mic / tap the mic when no key is set) → native key/model screen
  with Test + Save. The key is stored in a plain file inside the keyboard's
  own package that the mic reads directly — the app is not in the path.
  The toolbar shows `Ready — key ✓` or `No key — tap the gear`
- **Model manager** in the app: add/remove Gemini models (default
  `gemini-3.1-flash-lite`, e.g. add `gemini-3.5-flash-lite`), tap a model to
  make it default, "Test key" button, grant the microphone permission here
- QWERTY with **number superscripts** (q¹ w² … p⁰): tap = letter,
  **long-press = the number**
- Two symbol pages (1234 page included) + `=\<` alternate symbol set
- Bottom row: `?123` · emoji · globe (opens the system IME picker) ·
  "English" spacebar · `.` · return icon
- **Shift, iPhone-style**: tap once = the *next letter only* is upper-case
  (then it drops back by itself), tap twice = locked upper-case until you tap
  Shift again (long-press also locks). Labels switch lowercase ⇄ uppercase
  instantly, auto-capitalize after `. ! ?` and at the start of a field
- Rectangular keys with small 6dp corners, even gutters, a centered home row,
  and accent-colored shift / return states
- **Fast-typing safe**: keys fire however far your thumb slides (no touch-slop
  cancellation), both thumbs can type at once, and every tap commits
  immediately — no queue, no artificial gap, no extra binder reads
- **Banglish → Bangla** (app → *Typing language* → **Banglish**): type
  `ami kemon achi`, press space → **আমি কেমন আছি**. Powered by a curated
  Banglish dictionary (correct spellings: `choto` → ছোট, `dhonnobad` → ধন্যবাদ,
  `tomar` → তোমার) plus spelling rules for any word the dictionary lacks.
  The suggestion strip shows the Bangla form while you type — tap it to
  accept, or just keep typing: the spacebar finalises the word
- **Suggestion strip** above the keys: 3 completions for the word you are
  typing, next-word predictions after a space, and **it learns your own
  words** (names, Bangla-ish spellings, slang) with no dictionary to ship.
  Tap a suggestion to accept it. One-letter prefixes stay silent, and a
  correction is only offered when the prefix is not already a word you use
- **One symbol, then straight back to letters**: `?123` closes itself after a
  single number/symbol, so you never have to hunt for ABC mid-sentence
  (`ABC` still works, and a dedicated number field keeps the number page)
- Backspace with long-press auto-repeat (stops the moment you lift or slide off)
- Auto-switches to the number layout in number/datetime fields
- Enter key respects the field's action (`Done` / `Go` / `Send` / `Next` …)
- Haptic feedback + optional key sound (toggles in the app)
- Light / dark / system theme (applied live, no rebuild)
- 36dp breathing strip below the keys (space for the system IME switcher)
- Permissions: microphone + internet only, both for voice dictation
  (mic is requested from the app; nothing is uploaded anywhere except the
  user's own Gemini API)

## Project structure

```
lib/main.dart                     Flutter settings app + MethodChannel
test/widget_test.dart             Smoke test for the settings screen
test/keyboard/KeyboardLayoutTest.kt  JVM tests: shift labels/rows + states,
                                     suggestion engine (completions, learning,
                                     prediction, typos, backspace)
test/keyboard/BanglaTransliterationTest.kt  JVM tests: Banglish→Bangla words,
                                     sentences, rules fallback, strip order
scripts/check_toolchain.sh        Verifies local Flutter/JDK/SDK versions
scripts/test_keyboard_layout.sh   Runs the keyboard layout regressions
android/app/src/main/
├── AndroidManifest.xml           Declares the IME <service> + BIND_INPUT_METHOD
├── kotlin/com/example/keyboard/
│   ├── MainActivity.kt           Flutter host activity (channel: oneliton/keyboard)
│   ├── KeyboardService.kt        The IME: layout, key handling, text commit
│   ├── KeyboardLayout.kt         Pure letter-label + row-alignment rules
│   ├── KeyboardPrimitives.kt     Pure shift/page rules
│   ├── SuggestionEngine.kt       Pure suggestion + learning engine (no Android)
│   ├── SuggestionStrip.kt        The strip view (reused cells, no re-layout)
│   ├── BanglaWords.kt            Curated Banglish→Bangla dictionary (pure)
│   ├── BanglaTransliterator.kt   Dictionary + spelling rules engine (pure)
│   ├── KeyView.kt                Rectangular key widget with pressed state
│   └── Palette.kt                Light/dark colors
└── res/
    ├── xml/method.xml            IME metadata + English subtype
    ├── values/strings.xml        App + IME labels
    ├── values/styles.xml         Flutter launch/normal themes
    └── drawable/launch_background.xml
```

## Banglish (Bangla typing)

Set **Typing language → Banglish** in the app. Nothing else changes: the same
keys, the same speed. What happens per word:

| You type | Strip shows | After space |
|---|---|---|
| `ami` | আমি | আমি |
| `kemon` | কেমন | কেমন |
| `ghurte` (not in the dictionary) | ঘুরতে | ঘুরতে |
| `123` | — | ১২৩ |

Why a dictionary *and* rules: Bangla transliteration is ambiguous — "choto" is
ছোট (retroflex ট), "dhonnobad" is ধন্যবাদ (conjunct ন্য), "tomar" is তোমার.
Letter-by-letter rules can never recover those, so the common words are stored
with their exact spelling and the rules cover everything else. Words are
converted only when the field really still ends with what the keyboard typed,
so nothing else in your sentence is ever touched.

## Layout + typing regression tests

The shift/page rules, the tap queue and the row/label rules are pure Kotlin
and can be tested without an emulator:

```bash
./scripts/test_keyboard_layout.sh   # requires kotlinc + java on PATH
```

CI runs the same tests before building the APKs.

## Building

> **Toolchain compatibility (verified 2026-08-29)**
>
> Gradle, AGP and Kotlin versions are **generated by `flutter create .`** for
> your installed Flutter, so they can never drift out of sync. The rest:
>
> | Tool | Flutter 3.47.1 (current stable) | Flutter 3.44.9 (previous stable) |
> |---|---|---|
> | Dart | 3.13.1 | 3.12.2 |
> | JDK | 17 (17–24 known-good) | 17 (17–24 known-good) |
> | Android Gradle Plugin | 9.1.0 | 9.0.1 |
> | Gradle | 9.3.1 | 9.1.0 |
> | Kotlin (KGP) | 2.4.0 | 2.3.20 |
> | compileSdk / targetSdk | 36 | 36 |
> | minSdk (device requirement) | 24 (Android 7.0+) | 24 |
>
> | Pub dependency | Version | Constraint |
> |---|---|---|
> | shared_preferences | 2.5.5 | requires Dart ^3.9.0 / Flutter ≥ 3.35.0 |
> | flutter_lints (dev) | 6.0.0 | — |
>
> **Minimum supported: Flutter 3.35 (Dart 3.9).** Anything 3.35–3.47 builds
> this project. Verify your machine first with:
>
> ```bash
> ./scripts/check_toolchain.sh
> ```

**Prereqs:** Flutter 3.35–3.47 (stable) — 3.47.x recommended, JDK 17–24,
Android SDK with platform 36, and a physical device or emulator (API 24+).
The IME is far easier to test on a real phone.

```bash
./scripts/check_toolchain.sh   # optional: verify versions before building

# 1. Restore the standard Flutter/Android scaffolding that is intentionally
#    not checked in (Gradle files, wrapper, launcher icons, debug manifests).
#    It creates only MISSING files — the custom IME files above are untouched.
#    Gradle/AGP/Kotlin versions come from YOUR Flutter, so they always match.
#    NOTE: do NOT pass --org. The default org (com.example) is what the
#    Kotlin sources and method.xml in this repo expect (package
#    com.example.keyboard). See "Changing the application id" below.
flutter create . --project-name keyboard

# 2. Get dependencies
flutter pub get

# 3. Build
flutter build apk --debug      # or --release with signing config
```

> **Changing the application id (org):** if you run `flutter create .` with a
> custom `--org`, the Gradle namespace changes and the IME breaks with
> `ClassNotFoundException: …KeyboardService` (the manifest resolves
> `.KeyboardService` against the namespace). In that case, keep the org
> **and** move the Kotlin sources to the matching package, update the four
> `package` declarations, and set `android:settingsActivity` in
> `android/app/src/main/res/xml/method.xml` to the fully-qualified
> `MainActivity`. Easiest: don't change the org — use `com.example.keyboard`.

> If you upgrade Flutter far past 3.47 (e.g. 3.50+), re-run `flutter create .`
> and `flutter pub get`, then build — the generated scaffolding always tracks
> your Flutter version, and the Kotlin/Dart sources here use no
> version-sensitive APIs.

## Using the keyboard

1. Open the app → **Enable keyboard** → toggle **OneLiton Keyboard** on.
2. Focus any text field in any app.
3. Open the keyboard switcher (⌨ icon / long-press the field) → pick
   **OneLiton Keyboard**.
4. Tweak haptics/sound/theme in the app — changes apply the next time the
   keyboard opens.

## How the keyboard inserts text

`KeyboardService` extends `InputMethodService`:

| Concern | API used |
|---|---|
| Key grid | `onCreateInputView()` returns a `LinearLayout` of `KeyView`s |
| Key touch | `KeyView.onTouchEvent` (per-pointer, slop-free, multi-touch) |
| Insert a character | `currentInputConnection.commitText("a", 1)` — synchronous, immediately |
| Suggestions | `SuggestionEngine` (pure) + `SuggestionStrip` (one reused cell per slot) |
| Backspace | `deleteSurroundingText(1, 0)` (repeat via `Handler`) |
| Enter | `sendDefaultEditorAction(true)`, fallback to raw `KEYCODE_ENTER` |
| Field type detection | `onStartInputView(EditorInfo)` (`TYPE_CLASS_NUMBER`, `…_PASSWORD`) |
| Haptics | `performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)` |

## Customizing

- **Add a key / row** — edit `rebuild()` / the row builders in
  `KeyboardService.kt`; each key is one `makeKey(label, weight) { … }` call.
- **Colors** — `Palette.kt` (light + dark). Corner radius, row heights and
  gutters are constants in `KeyboardService.kt` (`KEY_CORNER_RADIUS_DP`,
  `KEY_ROW_DP`, `ROW_GAP_DP`, `KEY_MARGIN_DP`).
- **Shift labels / row alignment** — `KeyboardLayout.kt`; run
  `./scripts/test_keyboard_layout.sh` after changing either.
- **More languages** — add `<subtype>` entries in `res/xml/method.xml` and
  branch layouts on `onCurrentInputMethodSubtypeChanged` (roadmap).

## Roadmap

- [ ] Candidates/suggestion strip (on-the-fly dictionary)
- [ ] Emoji page
- [ ] Additional language subtypes (Bengali, Hindi, …)
- [ ] Clipboard + swipe actions
- [ ] Custom themes in the app

## Troubleshooting

| Symptom | Fix |
|---|---|
| Keyboard "keeps stopping" / doesn't show after enabling | The IME logs everything under one tag — run `adb logcat -s OneLitonIME` while reproducing and check the stack trace (see below) |
| Globe/switcher button in the bottom-right of the keyboard | Drawn by **Android itself** (a device setting; shown when multiple IMEs are enabled) — no IME can remove it (`shouldOfferSwitchingToNextInputMethod()` is `final` on SDK 36, and Gboard doesn't remove it either). The reserved 36dp strip below the keys gives it its own space, exactly like Gboard's bottom bar. You can disable it in system settings (System navigation → IME switcher) |
| `subtypeId is incompatible with attribute (integer)` in `method.xml` | `android:subtypeId` became an **integer** attribute on SDK 35+ (older examples use strings). Omit it — the framework derives a stable ID from locale + mode |
| Keyboard not in the list | Make sure the APK installed successfully and you look under **Languages & input → On-screen keyboard** (not a different settings page) |
| App settings (haptics/sound/theme) seem ignored | Settings are read every time the keyboard is shown — reopen the keyboard. Keys are stored by the shared_preferences plugin with a `flutter.` prefix, which the IME accounts for |

## Debugging a crashing keyboard

The IME logs its lifecycle and **every** uncaught exception under one tag:

```bash
adb logcat -s OneLitonIME
```

| Log line | Meaning |
|---|---|
| `onCreateInputView` | the system asked for the key grid — the next line should be `onStartInputView inputType=…` |
| `onStartInputView` **missing** | the IME was never bound — it isn't actually enabled/selected yet |
| `rebuild failed` / `onCreateInputView failed` | layout exception — the full stack trace follows; the keyboard shows a fallback message instead of crashing |
| `commit 'a'` | the character was delivered to the target app; if it still doesn't appear, the target app is filtering input |
| `Uncaught exception on Thread[…], …` + stack | the crash — share this output for a fast fix |
| `flutter build` fails on Gradle | Re-run step 1 (`flutter create .`) after a major Flutter upgrade, then build |
| Settings changes don't apply | Kill and reopen the keyboard (settings are read on each `onStartInputView`) |
| IME crashes on old devices | minSdk follows the Flutter default (24 / Android 7.0+); older devices aren't supported |

## References

- [Android: Creating an Input Method](https://developer.android.com/guide/topics/text/creating-input-method)
- [InputMethodService reference](https://developer.android.com/reference/android/inputmethodservice/InputMethodService)
- Example projects: [my-flutter-ime-app](https://github.com/fengyuemoo/my-flutter-ime-app), [flutterIME](https://github.com/ziadaburas/flutterIME), [KeyFlow-IME](https://github.com/anuragkanojiya1/KeyFlow-IME)
