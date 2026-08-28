# Flash Keyboard

Gboard-style Android keyboard (IME) built with Flutter. Voice typing sends a
WAV recording to **Gemini 3.1 Flash-Lite** (`gemini-3.1-flash-lite`) and
inserts the transcript. Bring your own Google AI Studio API key.

বাংলা: সাধারণ কিবোর্ড (Gboard-এর মতো) + মাইক। কথা বলুন, মডেল অডিও ফাইল থেকে
ট্রান্সক্রিপ্ট করে টেক্সট বসিয়ে দেবে।

## How voice typing works

```
Tap mic  →  AudioRecord 16 kHz PCM  →  WAV file
       →  POST generateContent (inline audio/wav)
       →  gemini-3.1-flash-lite transcribes
       →  InputConnection.commitText
```

The model is used as speech-to-text, not as a chatbot. Surrounding text (when
the field is not a password) is sent as context so the transcript continues
what you were already typing.

## Setup on a phone

1. Install the APK and open **Flash Keyboard**.
2. Paste a [Google AI Studio API key](https://aistudio.google.com/apikey) and tap **Save key**.
3. Grant microphone permission.
4. Tap **Enable keyboard** and turn on **Flash Keyboard**.
5. Tap **Choose keyboard** and select **Flash Keyboard**.
6. In any text field, tap the mic, speak, tap again.

## Building

Flutter 3.27+ and JDK 17.

```bash
cd gemma_keyboard
flutter pub get
flutter analyze
flutter test
flutter build apk --release
adb install build/app/outputs/flutter-apk/app-release.apk
```

GitHub Actions (`.github/workflows/build-apk.yml`) builds the APK and AAB on
every push to `main`.

## Project layout

```
gemma_keyboard/
  lib/
    main.dart                         host vs IME switch
    screens/home_screen.dart          BYOK + setup
    keyboard/                         Gboard-like UI
    services/gemini_transcribe_client.dart
    services/settings_store.dart
  android/app/src/main/kotlin/.../
    FlashKeyboardService.kt           InputMethodService + AudioRecord
    MainActivity.kt
```

Method channels:

| Channel | Direction | Purpose |
|---|---|---|
| `flash_keyboard/mode` | Dart → native | `"ime"` or `"host"` |
| `flash_keyboard/text` | Dart → native | commit / delete / enter / IME switch |
| `flash_keyboard/audio` | both | start/stop WAV capture, RMS level |
| `flash_keyboard/main` | Dart → host | open IME settings / picker / URL |

## Notes

* The IME cannot show a runtime permission dialog. Mic access is granted in
  the host app.
* WAV bytes are written to the app cache and the path is returned on `stop`
  so we stay under the Binder 1 MB limit.
* Changing the API key while the keyboard is open: hide and show the keyboard
  once (settings reload on `onStartInput`).
