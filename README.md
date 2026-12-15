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

- **One top row**: tools when idle; up to three offline word suggestions while
  typing. Tap `⋯` to reopen tools in that same row. During voice input the row
  instead shows cancel, the recording timer and send; the keyboard never gains
  a second suggestion row. Suggestions replace only the active composed word;
  there is no automatic correction or personal learning.
- **English and Bengali phonetic input**: tap the globe to switch languages and
  type `ami` → `আমি`, `bangla` → `বাংলা`, `kkh` → `ক্ষ`. Hold the globe to
  open Android's keyboard picker. The spacebar shows the active language.
- **Voice input (BYOK)**: tap mic → record (auto-stops at 3:00, or send
  early; tap `×` to cancel) → your own API key transcribes it → the text is
  typed into the field. The model detects the spoken language.
- **Multi-AI failover**: keep a *chain* of AIs (any mix of Google Gemini and
  OpenAI-compatible endpoints). If one errors out mid-dictation, the **same
  recording** is sent to the next one in the chain, so the message still lands.
  The toolbar shows which AI is answering (`Transcribing… AI 2/3 · gpt-4o-mini`,
  amber while a backup is on) and, after a handover, `Switched to X ✓ (Y failed)`.
  The AI that answered becomes the one asked *first* from then on, so the switch
  is remembered instead of re-failing on every message; a failing AI is parked
  for a cool-down (exponential, capped at 1 h) and rejoins when it is over.
- **AI manager** in the app and on the keyboard: add / edit / remove AIs, set
  which one is asked first, reorder the chain, switch one off, "Test" or
  "Test all", and tune the failover rules (on/off, at most N tries, cool-down).
  Grant the microphone permission here too.
- **Set the keys from the keyboard**: tap the **gear** on the toolbar (or hold
  the mic) → the native AI screen, with the chain, Test and Save. It saves into
  a plain file inside the keyboard's own package that the mic reads directly —
  the app is not in the path. The toolbar shows `Ready — 2 AIs ✓ (auto-switch)`
  or `No key — tap the gear to add an AI`.
- QWERTY with **number superscripts** (q¹ w² … p⁰): tap = letter,
  **long-press = the number**
- Two symbol pages (1234 page included) + `=\<` alternate symbol set
- Bottom row: `?123` · emoji (not implemented yet) · language globe ·
  language-labelled spacebar · `.` / `।` · return icon. In Bangla text, hold
  a symbol-page digit for `০–৯`; hold `।` for an English full stop.
- Toggle shift (long-press toggles caps lock); key labels switch between
  lowercase and uppercase immediately. English auto-capitalizes after `. ! ?`.
- Rectangular keys with small 6dp corners, even gutters, a centered home row,
  and accent-colored shift / return states
- Backspace with long-press auto-repeat; composing Bangla deletes one phonetic
  keystroke. Committed non-sensitive text uses Android's Unicode character
  boundaries; password/PIN deletion does not read preceding characters.
- Number, date and phone fields stay on the symbol page after a digit; both
  symbol pages have backspace
- Enter key respects the field's action (`Done` / `Go` / `Send` / `Next` …)
- Haptic feedback + optional key sound (toggles in the app)
- Light / dark / system theme (applied live, no rebuild)
- 36dp breathing strip below the keys (space for the system IME switcher)
- Suggestions and phonetic typing run locally, without a network or learned
  history. Standard password/PIN fields disable suggestions, composing and
  voice; `NO_SUGGESTIONS`, email and URL fields do not show word suggestions.
- Microphone + internet permissions are for voice dictation. Audio is uploaded
  when the user sends a recording, or when the three-minute limit auto-sends
  it, to their configured Gemini API. A cancelled/in-flight transcription is
  ignored if the editor changes; a request already sent cannot be retracted.
  In the same editor, a transcript is inserted at the current cursor/selection,
  so avoid moving the cursor or selecting text while transcribing.

## Project structure

```
lib/main.dart                     Flutter settings app + MethodChannel
lib/ai_config.dart                Dart mirror of the shared AI config document
test/widget_test.dart             Smoke test for the settings screen
test/keyboard/KeyboardLayoutTest.kt  JVM tests for shift labels + row alignment
test/keyboard/KeyViewTest.kt      JVM tests for the real key's label and number hint
test/keyboard/TypingEngineTest.kt    Phonetic corpus + offline dictionary tests
test/keyboard/EditingSessionTest.kt  Composition and sensitive-field tests
test/keyboard/KeyboardUiStateTest.kt Single-row, async and candidate-safety tests
test/keyboard/AiFailoverTest.kt    Multi-AI chain: order, failover, parking
test/ai_config_test.dart           The Dart mirror of the config document
test/keyboard/verify_subtypes.py   Checks Android IME subtype metadata
test/keyboard/android-stubs/      Minimal Android stand-ins for JVM tests
scripts/check_toolchain.sh        Verifies local Flutter/JDK/SDK versions
scripts/test_keyboard_layout.sh   Runs the keyboard regression suites
scripts/build_avro_rules.py       Regenerates TSV from the bundled Avro grammar
THIRD_PARTY.md                    Sources, pinned commits and licences
android/app/src/main/
├── AndroidManifest.xml           Declares the IME <service> + BIND_INPUT_METHOD
├── kotlin/com/example/keyboard/
│   ├── MainActivity.kt           Flutter host activity (channel: oneliton/keyboard)
│   ├── KeyboardService.kt        The IME: layout, key handling, text commit
│   ├── KeyboardLayout.kt         Pure letter-label + row-alignment rules
│   ├── KeyView.kt                Rectangular key widget with pressed state
│   ├── ComposingSession.kt       Current-word composition / safe fallback
│   ├── PhoneticEngine.kt         Avro-compatible Bengali rule interpreter
│   ├── SuggestionEngine.kt       Offline prefix-completion indexes
│   ├── EditorPolicy.kt           Field-specific privacy and input rules
│   ├── KeyboardUiState.kt        Single-row UI and safe-candidate decisions
│   ├── AsyncStamp.kt             Async editor-session / request guards
│   ├── AiBackend.kt              AI entry + error kinds (pure data, no Android)
│   ├── AiFailover.kt             Chain order, parking, "remember the switch"
│   ├── AiClient.kt               One HTTP client: Gemini + OpenAI-compatible
│   ├── AiConfigStore.kt          The shared ai_config document (file + prefs)
│   ├── AiSettingsActivity.kt     Native chain/key/failover screen (from the gear)
│   └── Palette.kt                Light/dark colors
├── assets/                       Avro grammar, dictionaries and licences
└── res/
    ├── xml/method.xml            IME metadata + English/Bengali subtypes
    ├── values/strings.xml        App + IME labels
    ├── values/styles.xml         Flutter launch/normal themes
    └── drawable/launch_background.xml
```

## Keyboard regression tests

The JVM suites cover shift and number hints, 413 upstream Avro reference cases,
real offline dictionaries, composition/backspace/fallback, sensitive-field
policy, async guards, the one-row state machine and the AI failover chain
(who is asked first, when a failing AI is skipped, what the user is told). A separate check verifies
IME subtype attributes. `KeyView` is exercised with minimal Android view
stand-ins. Run them without an emulator:

```bash
./scripts/test_keyboard_layout.sh   # requires python3, kotlinc and java on PATH
```

CI runs the same tests before building the APKs. The stand-ins do **not** test
Android rendering, the real `InputConnection`, subtype switching, microphone
code or touch. Before release, test on Android devices/emulators: all number
hints and long-presses; English and Bengali composition and candidate taps;
cursor/selection changes; password/PIN and number fields; orientation; and
record/cancel/send while switching or closing editors.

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

GitHub Actions also builds a universal APK alongside the per-ABI APKs and
App Bundle. The generated Flutter scaffold currently signs release builds with
its **debug key**: these APKs are for testing, not production distribution,
and may not update an existing installation signed with a different key.
Configure a persistent release signing key before publishing to users.

> **Changing the application id (org):** if you run `flutter create .` with a
> custom `--org`, the Gradle namespace changes and the IME breaks with
> `ClassNotFoundException: …KeyboardService` (the manifest resolves
> `.KeyboardService` against the namespace). In that case, keep the org
> **and** move the Kotlin sources to the matching package, update their
> `package` declarations and imports (including JVM tests), and set
> `android:settingsActivity` in `android/app/src/main/res/xml/method.xml` to
> the fully-qualified `MainActivity`. Easiest: don't change the org — use
> `com.example.keyboard`.

> If you upgrade Flutter far past 3.47 (e.g. 3.50+), re-run `flutter create .`
> and `flutter pub get`, then build — the generated scaffolding always tracks
> your Flutter version, and the Kotlin/Dart sources here use no
> version-sensitive APIs.

## Using the keyboard

1. Open the app → **Enable keyboard** → toggle **OneLiton Keyboard** on.
2. Focus any text field in any app.
3. Open the keyboard switcher (⌨ icon / long-press the field) → pick
   **OneLiton Keyboard**.
4. Tap the globe to switch **English ↔ বাংলা**. In বাংলা mode, type `ami` for
   `আমি`. Avro is case-sensitive for some keys: `t` → `ত`, `T` → `ট`, and
   `bhalO` → `ভালো`. Hold the globe for Android's keyboard picker. Password,
   PIN, URL and email fields temporarily use direct English input.
5. While typing, choose an offline suggestion or tap `⋯` for voice/settings.
   A candidate replaces the current composed word without adding a space.
6. Tap the mic to dictate. With more than one AI in the chain, a failing one
   is skipped automatically and the AI that worked is asked first next time.
7. Tweak haptics/sound/theme in the app — changes apply the next time the
   keyboard opens.

## How the keyboard inserts text

`KeyboardService` extends `InputMethodService`:

| Concern | API used |
|---|---|
| Key grid | `onCreateInputView()` returns a `LinearLayout` of `KeyView`s |
| Insert a word | `setComposingText()` for eligible text fields; direct `commitText()` for sensitive fields |
| Candidate | Verify the active composing range and cursor, then `commitText()` the selected word |
| Backspace | Undo one phonetic key; otherwise use ICU boundaries, or delete one code point without reading a password/PIN (repeat via `Handler`) |
| Enter | Finish composition, then `sendDefaultEditorAction(true)`, fallback to raw `KEYCODE_ENTER` |
| Field type detection | `onStartInputView(EditorInfo)` (`TYPE_CLASS_NUMBER`, `…_PASSWORD`) |
| Haptics | `performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)` |

## Voice input and the AI failover chain

Dictation is BYOK and no longer tied to one model. `AiConfigStore` keeps one
JSON document — the chain — and the keyboard, the native `AiSettingsActivity`
and the Flutter app all read and write that same document:

| Field | Meaning |
|---|---|
| `backends[]` | each AI the user added: `id`, `name`, `kind` (`gemini` / `openai_compatible`), `model`, `key`, `baseUrl`, `acceptsAudio`, `enabled` |
| `backends[].failures/parkedUntil/lastError…` | health, written by the keyboard after every message |
| `preferred` | the AI that answered last — asked first from now on |
| `failover` / `maxAttempts` / `cooldownMs` | auto-switch on/off, chain length, cool-down base |
| `savedAt` | the file-vs-prefs staleness contest: the newest write wins |

Where it lives: `ai_config.json` in the keyboard's `filesDir` (written by the
native screen — synchronous, no caching) **and** the `ai_config` preference
(written by Flutter; the plugin stores it as `flutter.ai_config`, which the IME
tries both ways). The v1/v2 keys (`gemini_api_key`, `gemini_models`,
`gemini_keys.txt`) are migrated on first read and still mirrored on save.

Per message (`KeyboardService.stopRecordingAndTranscribe` → `AiFailover`):

1. `plan()` picks the chain: `preferred` first, then the user's order, skipping
   anything disabled, keyless, audio-incapable or cooling down — up to
   `maxAttempts`.
2. `run()` sends the *same* base64 recording to each in turn; the first reply
   wins and later AIs are never called. Every attempt is guarded by the same
   `AsyncStamp` as before, so a cancelled dictation or a changed editor stops
   the chain instead of burning quota.
3. `applyOutcome()` writes health: the winner is cleared *and* promoted to
   `preferred` (the switch sticks for the next message); each failure is parked
   for `cooldownMs × parkFactor × 2^failures` (capped at 1 h), and the kind of
   error picks the factor — a network blip comes back quickly, a rejected key
   waits much longer. If the preferred AI itself died, the crown moves to a
   healthy one.
4. If *every* AI is parked, `plan()` still probes one, so the mic can never be
   locked out by a stale cooldown.

`AiErrorKind` (in `AiBackend.kt`) is what makes the messages useful: `429`
reads as "Rate limit hit", `401/403` as "API key rejected", `404` as
"Unknown model id", and so on — shown per AI when the whole chain failed.

## Customizing

- **Add a key / row** — edit `rebuild()` / the row builders in
  `KeyboardService.kt`; each key is one `makeKey(label, weight) { … }` call.
- **Colors** — `Palette.kt` (light + dark). Corner radius, row heights and
  gutters are constants in `KeyboardService.kt` (`KEY_CORNER_RADIUS_DP`,
  `KEY_ROW_DP`, `ROW_GAP_DP`, `KEY_MARGIN_DP`).
- **Shift labels / row alignment** — `KeyboardLayout.kt`; run
  `./scripts/test_keyboard_layout.sh` after changing either.
- **More languages** — add `<subtype>` entries in `res/xml/method.xml`, a
  language/engine in the native IME, and selection/sensitive-field tests.
- **Bundled dictionaries and grammar** — see `THIRD_PARTY.md` for sources,
  notices and licences; regenerate the Avro TSV with `scripts/build_avro_rules.py`.
  The dictionary lists' underlying provenance still needs independent review
  before distribution.

## Design lab (what the keyboard should look like)

[`design/keyboard-redesign.html`](design/keyboard-redesign.html) is a single
self-contained file — open it on a phone or in a desktop window and five
redesigns (plus the current build for comparison) render inside a phone frame
with the real key map, symbol pages, shift state machine and the
`q¹…p⁰` long-press numbers. Every one of them is interactive: tap, hold and
type with a hardware keyboard, switch light/dark, and switch the phone width to
360 dp to check the tightest device. Each option lists its shape tokens
(radius / gap / key height / elevation / press feedback) and the exact files
that would change to get there — `KeyView.kt` (`cornerRadiusDp`, the 1px
`setStroke`), `KeyboardService.kt` (`KEY_MARGIN_DP`, `ROW_GAP_DP`,
`KEY_ROW_DP`) and `Palette.kt` (border + tonal layers instead of outlines).

The mechanical feel the old build had came from three tokens: 6 dp corner
radius, a 1 px stroke on *every* key, and 2 dp margins (≈4 dp gutters).

**Aero is the shipped look** (since `2026.11.30+3`, tag `2026.11.30-aero`):

| lab token | in the IME |
| --- | --- |
| radius 13 dp, fn keys 15 dp, spacebar pill | `KEY_CORNER_RADIUS_DP`, `KEY_CORNER_RADIUS_FN_DP`, `makeKey(pill = true)` |
| no key outline | `Palette.keyBorder` / `wideKeyBorder` are `TRANSPARENT`; `KeyView` only strokes when a palette asks for one |
| 6 dp gutters, 58 dp rows, 44 dp toolbar | `ROW_GAP_DP`, `KEY_MARGIN_DP`, `KEY_ROW_DP`, `BOTTOM_ROW_DP`, `TOOLBAR_ROW_DP` |
| depth from shadow, not border | `KEY_ELEVATION_DP` (1.6 dp) + a 1 dp shadow gap inside each row, `clipChildren = false` |
| press = dip + shrink + shadow off | `KeyView.setPressed` (scale .955, 1 dp dive, elevation → 0) |
| frosted panel with a glass rim | `Palette.topEdge` 1 px line; panel one step darker than the keys |

One deliberate deviation: no `RenderEffect` blur on the panel. An IME window
cannot sample the app behind it (that needs a screen capture, restricted since
Android 12), so the frost is faked the way Gboard's light theme does it — a
solid panel, a step of tone between panel and keys, and a light top edge.

## Roadmap

- [x] Pick a keyboard visual design from `design/keyboard-redesign.html` and
  port its tokens (Aero, `2026.11.30+3`)
- [ ] Tonal / Ink / Pillow / Carbon still live in the lab as `themeMode`
  presets if anyone wants to switch the look at runtime
- [x] Offline, single-row English/Bengali word completions
- [x] Bengali phonetic typing and language switching
- [x] Multi-AI chain for dictation with automatic failover and health memory
- [ ] Physical-device and cross-editor verification of the new IME behavior
- [ ] Direct Bengali national/Probhat layout and next-word prediction
- [ ] Emoji page
- [ ] Additional languages, clipboard + swipe actions, custom themes

The earlier design and remaining work are in the
[Bengali typing plan](docs/keyboard-typing-plan.bn.md).

## Troubleshooting

| Symptom | Fix |
|---|---|
| Keyboard "keeps stopping" / doesn't show after enabling | The IME logs everything under one tag — run `adb logcat -s OneLitonIME` while reproducing and check the stack trace (see below) |
| Globe/switcher button in the bottom-right of the keyboard | Drawn by **Android itself** (a device setting; shown when multiple IMEs are enabled) — no IME can remove it (`shouldOfferSwitchingToNextInputMethod()` is `final` on SDK 36, and Gboard doesn't remove it either). The reserved 36dp strip below the keys gives it its own space, exactly like Gboard's bottom bar. You can disable it in system settings (System navigation → IME switcher) |
| `subtypeId is incompatible with attribute (integer)` in `method.xml` | `android:subtypeId` became an **integer** attribute on SDK 35+ (older examples use strings). Omit it — the framework derives a stable ID from locale + mode |
| Keyboard not in the list | Make sure the APK installed successfully and you look under **Languages & input → On-screen keyboard** (not a different settings page) |
| Dictation fails with the first AI every time | Open the AI screen (gear on the keyboard) and tap **Test all**. The failing AI is parked for a while, so "Reset health" plus **Save** is only needed if you want it retried immediately |
| An AI is never asked, though it is in the list | It is disabled, has no key/model, is marked text-only (`acceptsAudio` off) while dictating, is beyond `maxAttempts`, or is cooling down after failures — the app shows which |
| After moving a key to the second AI, the first one is still tried | Health and order live in `ai_config`; the app and the native screen both write it, newest `savedAt` wins. Re-save from the screen you just edited |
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
| `Uncaught exception on Thread[…], …` + stack | the crash — share this output for a fast fix |
| `flutter build` fails on Gradle | Re-run step 1 (`flutter create .`) after a major Flutter upgrade, then build |
| Settings changes don't apply | Kill and reopen the keyboard (settings are read on each `onStartInputView`) |
| IME crashes on old devices | minSdk follows the Flutter default (24 / Android 7.0+); older devices aren't supported |

## References

- [Android: Creating an Input Method](https://developer.android.com/guide/topics/text/creating-input-method)
- [InputMethodService reference](https://developer.android.com/reference/android/inputmethodservice/InputMethodService)
- Example projects: [my-flutter-ime-app](https://github.com/fengyuemoo/my-flutter-ime-app), [flutterIME](https://github.com/ziadaburas/flutterIME), [KeyFlow-IME](https://github.com/anuragkanojiya1/KeyFlow-IME)
