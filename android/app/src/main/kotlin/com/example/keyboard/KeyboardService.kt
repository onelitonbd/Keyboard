package com.example.keyboard

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import com.example.keyboard.KeyboardLayout.EDGE_KEY_WEIGHT
import com.example.keyboard.KeyboardLayout.LETTER_ROW1
import com.example.keyboard.KeyboardLayout.LETTER_ROW2
import com.example.keyboard.KeyboardLayout.LETTER_ROW3
import com.example.keyboard.KeyboardLayout.NUMBERS
import com.example.keyboard.KeyboardLayout.letterLabel
import com.example.keyboard.KeyboardLayout.secondRowInset
import org.json.JSONArray
import java.util.ArrayDeque
import java.io.File

/**
 * OneLiton Keyboard — the system IME, Gboard-2026 style.
 *
 * Layout:
 *  - top toolbar: gear (Gemini key settings) · mic · live status · send
 *  - letters: QWERTY with number superscripts (q¹ w² … p⁰)
 *  - symbols: two pages (1234 page included) + "=<\" alternate set
 *  - bottom row: ?123 · emoji · globe · "English" space · . · return icon
 *  - breathing strip below the keys (space for the system IME switcher)
 */
class KeyboardService : InputMethodService() {

    private val handler = Handler(Looper.getMainLooper())

    private var container: LinearLayout? = null

    private var shift = ShiftState.OFF
    private var lastShiftTapAt = 0L

    /** True when the previous key event was a Shift tap (double-tap = lock). */
    private var lastEventWasShift = false
    private var symbolAlt = false
    private var shiftKeyView: KeyView? = null
    private var page = Page.LETTERS
    private var passwordField = false

    /**
     * True when the symbol page was forced open because the target field is a
     * number/datetime field — then a symbol tap returns to the symbol page
     * instead of the letters page (a numeric field has no letters to type).
     */
    private var numberFieldPage = false

    // ---- Fast-typing path -------------------------------------------------
    // A tap commits IMMEDIATELY: no queue, no artificial gap, no async hop.
    // (An earlier version paced taps 12 ms apart behind a queue — that added
    // visible lag and, once the queue was behind, made typing feel slow.)
    // Order is already guaranteed: InputConnection.commitText is synchronous
    // and we never do other work between commits.

    /** Last two committed characters — sentence detection without binder calls. */
    private val recentChars = ArrayDeque<Char>()

    /** Keys whose label flips with shift — updated in place, never rebuilt. */
    private val letterKeys = ArrayList<Pair<KeyView, String>>()

    // ---- Language --------------------------------------------------------
    /**
     * Banglish mode: the letters you type stay Roman, but the suggestion strip
     * shows the Bangla spelling and picking it (or pressing space) replaces
     * the word with Bangla. That is the only design that works in every app —
     * composing Bangla directly would break inside English sentences and in
     * apps that reject IME composing text.
     */
    private var banglish = false

    // ---- Suggestions -----------------------------------------------------
    private val engine = SuggestionEngine()
    private var strip: SuggestionStrip? = null

    /** The word as typed (before the last space), used to swap in a pick. */
    private val typedWord = StringBuilder()

    /**
     * Suggestions the user said "no" to. If they keep typing the same word,
     * it is not offered back — otherwise a rejected correction reappears on
     * every keystroke.
     */
    private var dismissed = ""

    // Voice dictation state (Gemini BYOK)
    private var voiceState = VoiceState.IDLE
    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var recordingStartedMs = 0L
    private var voiceStatusView: TextView? = null
    private var voiceError: String? = null
    private var hasGeminiKey = false

    private var hapticsEnabled = true
    private var soundEnabled = false
    private var themeMode = "system"

    private val backspaceRepeat = object : Runnable {
        override fun run() {
            commitCell {
                currentInputConnection?.deleteSurroundingText(1, 0)
                recentChars.pollLast()
            }
            handler.postDelayed(this, BACKSPACE_REPEAT_MS)
        }
    }

    /** Ticks while recording: updates the timer and enforces the 3:00 cap. */
    private val voiceTimer = object : Runnable {
        override fun run() {
            if (voiceState != VoiceState.RECORDING) return
            if (System.currentTimeMillis() - recordingStartedMs >= VOICE_MAX_MS) {
                Log.d(TAG, "voice: 3:00 cap reached — auto-sending")
                stopRecordingAndTranscribe()
            } else {
                updateVoiceStatus()
                handler.postDelayed(this, 250)
            }
        }
    }

    // region Lifecycle

    override fun onCreate() {
        super.onCreate()
        // Log every crash in this process so "keeps stopping" is diagnosable:
        //   adb logcat -s OneLitonIME
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e(TAG, "Uncaught exception on $thread", throwable)
            previous?.uncaughtException(thread, throwable)
        }
        loadPrefs()
    }

    override fun onDestroy() {
        stopBackspaceRepeat()
        cancelPendingTyping()
        cancelVoice()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        Log.d(TAG, "onCreateInputView")
        loadPrefs()
        try {
            container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(palette().background)
                setPadding(dp(6), dp(6), dp(6), dp(6))
            }
            rebuild()
            return container!!
        } catch (t: Throwable) {
            // Never let a layout bug take down the whole keyboard.
            Log.e(TAG, "onCreateInputView failed — showing fallback view", t)
            container = null
            return TextView(this).apply {
                text = "OneLiton Keyboard failed to start. Check: adb logcat -s OneLitonIME"
                setTextColor(palette().keyText)
                setBackgroundColor(palette().background)
                setPadding(dp(16), dp(24), dp(16), dp(24))
            }
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        Log.d(TAG, "onStartInputView inputType=${info?.inputType} restarting=$restarting")
        cancelPendingTyping()
        loadPrefs()
        val type = info?.inputType ?: 0
        // SDK 35+ moved the input-type constants into android.text.InputType
        // and re-laid-out their bits (TYPE_MASK_CLASS = 0x0f,
        // TYPE_MASK_VARIATION = 0x0ff0) — never hardcode the old values.
        val inputClass = type and InputType.TYPE_MASK_CLASS
        val numeric = inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_DATETIME
        passwordField =
            (type and InputType.TYPE_MASK_VARIATION) ==
                InputType.TYPE_TEXT_VARIATION_PASSWORD
        shift = ShiftState.OFF
        lastShiftTapAt = 0L
        lastEventWasShift = false
        recentChars.clear()
        symbolAlt = false
        numberFieldPage = numeric
        page = if (numeric) Page.SYMBOLS_1 else Page.LETTERS
        dismissed = ""
        try {
            // refresh key/model so the toolbar status is accurate
            loadGeminiConfig()
            rebuild()
        } catch (t: Throwable) {
            Log.e(TAG, "rebuild failed", t)
        }
        // A sentence usually starts with a capital: arm one-shot shift in text
        // fields (never in password fields, where it would leak the case).
        if (!numeric && !passwordField) setShift(ShiftState.ONESHOT)
    }

    // NOTE: the globe-ish "IME switcher" button Android sometimes draws in the
    // bottom-right is SYSTEM-drawn (nav-bar level): it appears when the device
    // setting for it is on AND multiple IMEs are enabled. IMEs cannot remove
    // it — InputMethodService.shouldOfferSwitchingToNextInputMethod() is
    // `final` on SDK 36. Gboard handles it by reserving a bottom bar for it;
    // we do the same with the BREATH_BAR strip below the keys.

    override fun onFinishInput() {
        super.onFinishInput()
        stopBackspaceRepeat()
        cancelPendingTyping()
        // the field went away — a half-recorded dictation is useless
        cancelVoice()
    }

    // SDK 35+ stubs mark the parameter @NonNull, so the override must be
    // non-null (a nullable override no longer matches the signature).
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebuild()
    }

    // endregion

    // region Layout

    private fun rebuild() {
        val root = container ?: return
        // Reset gesture state that belonged to the old keys (this also runs
        // mid-press when Shift/symbol keys swap the grid).
        stopBackspaceRepeat()
        root.jumpDrawablesToCurrentState()
        root.setBackgroundColor(palette().background)
        root.removeAllViews()
        // Fresh grid: forget the old key references (the views are detached).
        letterKeys.clear()
        shiftKeyView = null
        root.addView(toolbarRow())
        root.addView(suggestionStripRow())
        when (page) {
            Page.LETTERS -> {
                root.addView(letterRow1())
                root.addView(letterRow2())
                root.addView(letterRow3())
                root.addView(bottomRowLetters())
            }
            Page.SYMBOLS_1 -> {
                root.addView(symbolRow1())
                root.addView(if (symbolAlt) altSymbolRow2() else symbolRow2())
                root.addView(symbolRow3())
                root.addView(bottomRowSymbols("1234"))
            }
            Page.SYMBOLS_2 -> {
                root.addView(symbols2Row1())
                root.addView(symbols2Row2())
                root.addView(symbols2Row3())
                root.addView(bottomRowSymbols("123"))
            }
        }
        // Gboard-style "breathing" strip: keeps the keys off the screen edge
        // and gives the system-drawn IME switcher button (bottom-right, when
        // the device setting shows it) its own strip instead of overlapping
        // the keys — exactly what Gboard's bottom bar does.
        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(BREATH_BAR_DP)
            )
        })
    }

    /**
     * Toolbar: mic · live recording status · send.
     * The mic starts (and cancels) a dictation; send stops the recording and
     * transcribes it with the user's own Gemini API key (BYOK — configured
     * in the app).
     */
    private fun toolbarRow(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(TOOLBAR_ROW_DP)
            ).apply { bottomMargin = dp(ROW_GAP_DP) }
        }
        row.addView(
            makeKey(
                weight = 1.8f,
                rowHeightDp = TOOLBAR_ROW_DP,
                flat = true,
                iconDp = 20,
                iconRes = R.drawable.ic_gear,
                onClick = { openGeminiSettings() }
            )
        )
        val micKey = makeKey(
            weight = 1.8f,
            rowHeightDp = TOOLBAR_ROW_DP,
            flat = true,
            active = voiceState == VoiceState.RECORDING,
            iconRes = R.drawable.ic_mic,
            onClick = { onMicPressed() }
        )
        // Hold the mic any time = open the Gemini key/model screen too.
        micKey.setOnLongClickListener {
            if (voiceState == VoiceState.RECORDING) cancelVoice()
            openGeminiSettings()
            true
        }
        row.addView(micKey)
        val status = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            maxLines = 1
        }
        status.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 8f
        ).apply {
            leftMargin = dp(KEY_MARGIN_DP)
            rightMargin = dp(KEY_MARGIN_DP)
        }
        voiceStatusView = status
        row.addView(status)
        row.addView(
            makeKey(
                weight = 1.8f,
                rowHeightDp = TOOLBAR_ROW_DP,
                flat = true,
                active = voiceState == VoiceState.RECORDING,
                iconRes = R.drawable.ic_send,
                onClick = { onSendPressed() }
            )
        )
        updateVoiceStatus()
        return row
    }

    /**
     * The suggestion strip. Fixed height, rebuilt with the grid, updated in
     * place on every commit (never re-creating views while typing).
     */
    private fun suggestionStripRow(): View {
        val p = palette()
        val row = SuggestionStrip(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(SUGGESTION_ROW_DP)
            ).apply {
                bottomMargin = dp(ROW_GAP_DP)
                leftMargin = dp(KEY_MARGIN_DP)
                rightMargin = dp(KEY_MARGIN_DP)
            }
            setBackgroundColor(p.wideKey)
            onPick = { word -> acceptSuggestion(word) }
        }
        strip = row
        return row.apply { refresh() }
    }

    /** Re-renders the strip from the engine (no-op when it has no strip). */
    private fun refresh() {
        val row = strip ?: return
        val p = palette()
        row.prepare(SUGGESTION_MAX, dp(SUGGESTION_ROW_DP))
        val suggestions = if (banglish) {
            BanglaTransliterator.candidates(typedWord.toString(), SUGGESTION_MAX)
        } else {
            engine.suggestions().filter { it != dismissed }
        }
        row.render(suggestions, p.keyText)
        row.isClickable = false
    }

    /**
     * A suggestion was tapped: replace the partial word in the field with it.
     *
     * The deletion length comes from what we typed ourselves (no binder read),
     * so it also works in fields that do not expose text. A trailing space is
     * added immediately — the tap is a complete word, like Gboard.
     */
    private fun acceptSuggestion(word: String) {
        val ic = currentInputConnection ?: return
        // Replace the word being typed. The count is what THIS keyboard typed,
        // but the field also sees the word the cursor sits in when the keyboard
        // opened mid-word — deleting less than what is shown is better than
        // deleting characters that were never ours, so ask the field first.
        val before = ic.getTextBeforeCursor(TYPED_WORD_PROBE, 0)?.toString().orEmpty()
        val typed = minOf(typedWord.length, before.length)
        if (typed > 0) ic.deleteSurroundingText(typed, 0)

        // A completion completes the word (and adds the space you would have
        // typed). A mid-word correction ("teh" -> "the") or a next-word
        // prediction ("how " -> "are") must NOT append one — otherwise
        // correcting "teh" gave you "the " in the middle of your sentence.
        val completion = word.startsWith(before.take(typed), ignoreCase = true) && typed > 0
        val needsSpace = completion && typed > 0
        ic.commitText(if (needsSpace) "$word " else word, 1)

        // Teach the engine what the field now holds: picking a suggestion of
        // the typed prefix means "this is the word I wanted" — learn it as
        // typed text so it ranks higher next time.
        resetWordTracking()
        if (!isBangla(word)) {
            // Roman suggestion (English mode): teach the word engine normally.
            engine.onCommitted(if (needsSpace) "$word " else "$word")
        }
        if (!needsSpace) {
            // Still inside the word (a correction): keep it as the current
            // typed word so the strip replaces it correctly next time.
            trackTyped(word)
        }
        lastEventWasShift = false
        dismissed = ""
        refresh()
        Log.d(TAG, "suggestion accepted '$word' (replaced $typed chars)")
    }

    /** Typed-word tracking + the engine, in one call. */
    private fun trackTyped(text: String) {
        for (c in text) {
            if (c.isLetter() || c == '\'' || c == '’') typedWord.append(c) else typedWord.setLength(0)
        }
        engine.onCommitted(text)
    }

    private fun isBangla(text: String): Boolean =
        text.any { it.code in 0x0980..0x09FF }

    private fun resetWordTracking() {
        typedWord.setLength(0)
    }

    private fun letterRow1(): LinearLayout =
        rowOf(*LETTER_ROW1.indices.map { i -> letterKey(LETTER_ROW1[i].toString(), NUMBERS[i].toString()) }.toTypedArray())

    private fun letterRow2(): LinearLayout =
        rowOf(
            spacer(secondRowInset()),
            *LETTER_ROW2.map { c -> letterKey(c.toString(), null) }.toTypedArray(),
            spacer(secondRowInset())
        )

    private fun letterRow3(): LinearLayout =
        rowOf(shiftKey(), *LETTER_ROW3.map { c -> letterKey(c.toString(), null) }.toTypedArray(), backspaceKey())

    private fun symbolRow1(): LinearLayout =
        rowOf(*symbols("1 2 3 4 5 6 7 8 9 0"))

    private fun symbolRow2(): LinearLayout =
        rowOf(*symbols("@ # \$ _ & - + ( ) /"))

    private fun altSymbolRow2(): LinearLayout =
        rowOf(*symbols("! \" # \$ % & ' ( ) *"))

    private fun symbolRow3(): LinearLayout {
        val altKey = makeKey(weight = 1.6f, wide = true, active = symbolAlt, label = "=<\\", sp = 13f, bold = true) {
            symbolAlt = !symbolAlt
            rebuild()
        }
        val rest = if (symbolAlt) symbols("~ ^ [ { | } ]") else symbols("* \" ' : ; ! ?")
        return rowOf(altKey, *rest)
    }

    private fun symbols2Row1(): LinearLayout =
        rowOf(*symbols("- = < > | \\ _ ` ~ ÷"))

    private fun symbols2Row2(): LinearLayout =
        rowOf(*symbols("[ ] { } ^ & # % × ©"))

    private fun symbols2Row3(): LinearLayout {
        val altKey = makeKey(weight = 1.6f, wide = true, active = symbolAlt, label = "=<\\", sp = 13f, bold = true) {
            symbolAlt = !symbolAlt
            rebuild()
        }
        val rest = if (symbolAlt) symbols("± ≈ ≠ ∞ µ ∆ Ω") else symbols("€ £ ¥ ¢ § ¶ °")
        return rowOf(altKey, *rest)
    }

    private fun bottomRowLetters(): LinearLayout {
        val mode = makeKey(weight = 1.3f, wide = true, label = "?123", sp = 13f, bold = true, rowHeightDp = BOTTOM_ROW_DP) {
            // Not a number field: the symbol page closes after one tap.
            numberFieldPage = false
            openSymbols()
        }
        val emoji = makeKey(weight = 1f, wide = true, iconRes = R.drawable.ic_sticker, rowHeightDp = BOTTOM_ROW_DP) {
            Log.d(TAG, "emoji page: not implemented yet")
        }
        val globe = makeKey(weight = 1f, wide = true, iconRes = R.drawable.ic_globe, rowHeightDp = BOTTOM_ROW_DP) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showInputMethodPicker()
        }
        val space = makeKey(
            weight = 3f,
            label = if (banglish) "বাংলা" else "English",
            sp = 13f,
            rowHeightDp = BOTTOM_ROW_DP
        ) {
            commitCell { commitSpace() }
        }
        val dot = makeKey(weight = 1f, wide = true, label = ".", sp = 22f, rowHeightDp = BOTTOM_ROW_DP) {
            commitCell { convertWordIfBanglish(); commitSymbol(".") }
        }
        val enterKey = makeKey(weight = 1.5f, wide = true, accent = true, iconRes = R.drawable.ic_enter, rowHeightDp = BOTTOM_ROW_DP) {
            pressEnter()
        }
        return rowOf(mode, emoji, globe, space, dot, enterKey, heightDp = BOTTOM_ROW_DP)
    }

    private fun bottomRowSymbols(pageTarget: String): LinearLayout {
        val abc = makeKey(weight = 1.3f, wide = true, label = "ABC", sp = 13f, bold = true, rowHeightDp = BOTTOM_ROW_DP) {
            returnToLetters()
        }
        val comma = makeKey(weight = 1f, wide = true, label = ",", sp = 22f, rowHeightDp = BOTTOM_ROW_DP) {
            commitCell(returnAfterSymbol = true) { commitSymbol(",") }
        }
        val pageKey = makeKey(weight = 1f, wide = true, label = pageTarget, sp = 11f, bold = true, rowHeightDp = BOTTOM_ROW_DP) {
            page = if (page == Page.SYMBOLS_1) Page.SYMBOLS_2 else Page.SYMBOLS_1
            symbolAlt = false
            rebuild()
        }
        val space = makeKey(
            weight = 3f,
            label = if (banglish) "বাংলা" else "English",
            sp = 13f,
            rowHeightDp = BOTTOM_ROW_DP
        ) {
            commitCell(returnAfterSymbol = true) { commitSpace() }
        }
        val dot = makeKey(weight = 1f, wide = true, label = ".", sp = 22f, rowHeightDp = BOTTOM_ROW_DP) {
            commitCell(returnAfterSymbol = true) { convertWordIfBanglish(); commitSymbol(".") }
        }
        val enterKey = makeKey(weight = 1.5f, wide = true, accent = true, iconRes = R.drawable.ic_enter, rowHeightDp = BOTTOM_ROW_DP) {
            pressEnter()
        }
        return rowOf(abc, comma, pageKey, space, dot, enterKey, heightDp = BOTTOM_ROW_DP)
    }

    private fun letterKey(c: String, superDigit: String?): KeyView {
        // The visible label must follow shift just like the committed character.
        val label = letterLabel(c, shift.isUpper)
        val key = makeKey(weight = 1f, label = label, sp = 21f, superScript = superDigit) {
            typeLetter(c)
        }
        // Shift changes the label, not the layout: label in place, no rebuild.
        letterKeys.add(key to c)
        if (superDigit != null) {
            // Gboard-style: tap = letter, long-press = the superscript number
            key.setOnLongClickListener {
                commitCell(returnAfterSymbol = true) { commitSymbol(superDigit) }
                true
            }
        }
        return key
    }

    private fun shiftKey(): KeyView {
        val key = makeKey(
            weight = EDGE_KEY_WEIGHT,
            wide = true,
            active = shift.isUpper,
            iconRes = R.drawable.ic_shift
        ) {
            onShiftTap()
        }
        // Long-press = lock upper-case until the next Shift tap. (Same end
        // state as a double tap, for users who reach for the hold instead.)
        key.setOnLongClickListener {
            setShift(ShiftState.LOCKED)
            true
        }
        shiftKeyView = key
        return key
    }

    /**
     * A Shift tap is a double tap when the *previous* key event was also a
     * Shift tap and it came within [ShiftState.DOUBLE_TAP_MS]. Typing any
     * other key clears that, so a stale first tap can never pair with a new
     * one. The decision is made when the tap is serviced, so it works whether
     * the taps arrive one per frame or two while the queue is busy.
     */
    private fun onShiftTap() {
        val now = SystemClock.uptimeMillis()
        val doubleTap =
            lastEventWasShift && now - lastShiftTapAt <= ShiftState.DOUBLE_TAP_MS
        lastShiftTapAt = now
        lastEventWasShift = true
        setShift(resolveShiftTap(shift, doubleTap))
        refresh()
    }

    private fun backspaceKey(): KeyView {
        val key = makeKey(weight = EDGE_KEY_WEIGHT, wide = true, iconRes = R.drawable.ic_backspace) {
            commitCell {
                currentInputConnection?.deleteSurroundingText(1, 0)
                recentChars.pollLast()
            }
        }
        // KeyView handles the finger; we only need to know the moment it
        // leaves this key so the repeat stops exactly then.
        key.onRelease = { stopBackspaceRepeat() }
        key.setOnLongClickListener {
            startBackspaceRepeat()
            true
        }
        return key
    }

    private fun symbols(s: String): Array<KeyView> =
        s.split(" ").map { symbolKey(it) }.toTypedArray()

    private fun symbolKey(c: String): KeyView =
        makeKey(weight = 1f, label = c, sp = 18f) {
            // One symbol (or number) and the symbol page closes by itself —
            // you asked for a number, you get back to typing immediately.
            commitCell(returnAfterSymbol = true) { commitSymbol(c) }
        }

    private fun makeKey(
        weight: Float,
        rowHeightDp: Int = KEY_ROW_DP,
        wide: Boolean = false,
        flat: Boolean = false,
        active: Boolean = false,
        accent: Boolean = false,
        label: String = "",
        sp: Float = 20f,
        bold: Boolean = false,
        superScript: String? = null,
        iconRes: Int = 0,
        iconDp: Int = 22,
        onClick: (() -> Unit)? = null
    ): KeyView {
        val p = palette()
        val highlighted = active || accent
        val key = KeyView(this).apply {
            keyColors = when {
                highlighted -> p.accent to p.accentPressed
                flat -> 0x00000000 to p.wideKeyPressed
                wide -> p.wideKey to p.wideKeyPressed
                else -> p.key to p.keyPressed
            }
            borderColor = when {
                highlighted -> p.accentPressed
                flat -> 0x00000000
                wide -> p.wideKeyBorder
                else -> p.keyBorder
            }
            activeBorderColor = borderColor
            this.active = highlighted
            cornerRadiusDp = KEY_CORNER_RADIUS_DP
            layoutParams = LinearLayout.LayoutParams(0, dp(rowHeightDp), weight).apply {
                // Equal horizontal/vertical gutters keep the grid rectangular.
                leftMargin = dp(KEY_MARGIN_DP)
                rightMargin = dp(KEY_MARGIN_DP)
            }
        }
        key.setContent(
            label = label,
            sp = sp,
            bold = bold,
            superScript = superScript,
            iconRes = iconRes,
            iconDp = iconDp,
            labelColor = if (highlighted) p.onAccent else p.keyText,
            superColor = if (highlighted) p.onAccent else p.superColor
        )
        key.onTap = {
            if (onClick != null) {
                onKeyFeedback(key)
                onClick.invoke()
            }
        }
        return key
    }

    private fun rowOf(
        vararg views: View,
        heightDp: Int = KEY_ROW_DP
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)
            ).apply {
                // gap between the main rows, none before the bottom row
                if (heightDp == KEY_ROW_DP) bottomMargin = dp(ROW_GAP_DP)
            }
        }
        views.forEach { row.addView(it) }
        return row
    }

    private fun spacer(weight: Float): Space = Space(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, weight)
    }

    // endregion

    // region Voice dictation (Gemini BYOK)

    private fun onMicPressed() {
        when (voiceState) {
            VoiceState.IDLE -> startRecording()
            VoiceState.RECORDING -> {
                Log.d(TAG, "voice: cancelled")
                cancelVoice()
            }
            VoiceState.TRANSCRIBING -> Unit
        }
    }

    private fun onSendPressed() {
        if (voiceState == VoiceState.RECORDING) stopRecordingAndTranscribe()
    }

    private fun startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            showVoiceStatus("Allow the microphone in the OneLiton app settings")
            return
        }
        val (apiKey, modelId) = loadGeminiConfig()
        if (apiKey.isBlank()) {
            // Fastest path: open the key screen right away.
            openGeminiSettings()
            showVoiceStatus("No Gemini key — add it in the screen that just opened")
            return
        }
        try {
            val file = File(cacheDir, "dictation_${System.currentTimeMillis()}.ogg")
            @Suppress("DEPRECATION")
            val rec = MediaRecorder(this)
            rec.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.OGG)
                setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                setAudioSamplingRate(48000)
                setAudioChannels(1)
                setAudioEncodingBitRate(32000)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            recorder = rec
            recordingFile = file
            recordingStartedMs = System.currentTimeMillis()
            voiceState = VoiceState.RECORDING
            voiceError = null
            rebuild()
            handler.post(voiceTimer)
            Log.d(TAG, "voice: recording started (model $modelId)")
        } catch (t: Throwable) {
            Log.e(TAG, "voice: could not start recording", t)
            showVoiceStatus("Could not start recording")
        }
    }

    private fun stopRecordingAndTranscribe() {
        if (voiceState != VoiceState.RECORDING) return
        handler.removeCallbacks(voiceTimer)
        val file = recordingFile
        try {
            recorder?.stop()
        } catch (t: Throwable) {
            Log.e(TAG, "voice: recorder.stop failed", t)
        }
        try {
            recorder?.release()
        } catch (t: Throwable) {
            // ignore
        }
        recorder = null
        voiceState = VoiceState.TRANSCRIBING
        rebuild()

        if (file == null || file.length() < 1024) {
            file?.delete()
            voiceState = VoiceState.IDLE
            showVoiceStatus("Recording was too short")
            return
        }

        val ic = currentInputConnection
        val (apiKey, modelId) = loadGeminiConfig()
        Thread {
            var text: String? = null
            var error: String? = null
            try {
                val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                text = GeminiApi.generateText(apiKey, modelId, TRANSCRIBE_PROMPT, b64, "audio/ogg")
            } catch (t: Throwable) {
                Log.e(TAG, "voice: transcription failed", t)
                error = t.message ?: "Transcription failed"
            }
            file.delete()
            handler.post {
                voiceState = VoiceState.IDLE
                if (text != null) {
                    ic?.commitText(text, 1)
                    rememberCommitted(text)
                    Log.d(TAG, "voice: committed ${text.length} chars")
                    updateVoiceStatus()
                } else {
                    showVoiceStatus("Error: $error")
                }
            }
        }.start()
    }

    private fun cancelVoice() {
        handler.removeCallbacks(voiceTimer)
        if (voiceState == VoiceState.RECORDING) {
            try {
                recorder?.stop()
            } catch (t: Throwable) {
                // ignore
            }
        }
        try {
            recorder?.release()
        } catch (t: Throwable) {
            // ignore
        }
        recorder = null
        recordingFile?.delete()
        recordingFile = null
        if (voiceState != VoiceState.IDLE) {
            voiceState = VoiceState.IDLE
            rebuild()
        }
    }

    private fun showVoiceStatus(msg: String) {
        voiceError = msg
        updateVoiceStatus()
        handler.postDelayed({
            if (voiceState == VoiceState.IDLE && voiceError == msg) {
                voiceError = null
                updateVoiceStatus()
            }
        }, 5000)
    }

    private fun updateVoiceStatus() {
        val v = voiceStatusView ?: return
        val p = palette()
        var msg = "Tap the mic to dictate"
        var color = p.superColor
        when {
            voiceState == VoiceState.RECORDING -> {
                val elapsed = (System.currentTimeMillis() - recordingStartedMs) / 1000
                msg = "●  ${fmtTime(elapsed)} / 3:00"
                color = 0xFFE57373.toInt()
            }
            voiceState == VoiceState.TRANSCRIBING -> {
                msg = "Transcribing…"
                color = p.superColor
            }
            voiceError != null -> {
                msg = voiceError!!
                color = 0xFFE57373.toInt()
            }
            !hasGeminiKey -> {
                msg = "No key — tap the gear to add it"
                color = 0xFFE57373.toInt()
            }
        }
        if (voiceState == VoiceState.IDLE && hasGeminiKey && voiceError == null) {
            msg = "Ready — key ✓"
        }
        v.text = msg
        v.setTextColor(color)
    }

    private fun fmtTime(totalSeconds: Long): String =
        "${totalSeconds / 60}:${(totalSeconds % 60).toString().padStart(2, '0')}"

    /**
     * (API key, model id) from the prefs the Flutter app writes.
     *
     * The shared_preferences plugin prefixes keys ("flutter.*"); if the known
     * names miss (different plugin version, different process in-memory copy,
     * …), fall back to scanning the file for anything that looks like a
     * Gemini key / model list, and finally to reading the XML straight from
     * disk.
     */
    private fun loadGeminiConfig(): Pair<String, String> {
        var apiKey = ""
        var defaultModel: String? = null
        var firstModel: String? = null
        // 1) Plain file written by the keyboard's own settings screen — the
        //    most direct source: no SharedPreferences caching, no key naming
        //    schemes, just two lines on disk.
        try {
            val f = File(filesDir, GEMINI_KEYS_FILE)
            if (f.exists()) {
                val lines = f.readLines()
                if (lines.isNotEmpty() && lines[0].isNotBlank()) apiKey = lines[0].trim()
                if (lines.size > 1 && lines[1].isNotBlank()) defaultModel = lines[1].trim()
                if (!apiKey.isBlank()) Log.d(TAG, "gemini config: from key file")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "gemini key file read failed", t)
        }
        // 2) Prefs (the Flutter app writes these; plugin prefixes keys).
        try {
            val prefs =
                getSharedPreferences("${packageName}_preferences", Context.MODE_PRIVATE)
            if (apiKey.isBlank()) {
                apiKey = prefs.getString("flutter.$kPrefGeminiKey", null)
                    ?: prefs.getString(kPrefGeminiKey, null)
                    ?: ""
                if (apiKey.isBlank()) {
                    for ((name, value) in prefs.all) {
                        if (value is String && value.length >= 20 &&
                            (name.contains("gemini", ignoreCase = true) ||
                                value.trimStart().startsWith("AIza"))
                        ) {
                            apiKey = value
                            Log.w(TAG, "gemini key found under unexpected pref: $name")
                            break
                        }
                    }
                }
                if (apiKey.isBlank()) {
                    apiKey = prefsFromDisk("flutter.$kPrefGeminiKey")
                        ?: prefsFromDisk(kPrefGeminiKey) ?: ""
                    if (!apiKey.isBlank()) Log.w(TAG, "gemini key read from disk file")
                }
            }
            if (defaultModel == null) {
                var raw = prefs.getString("flutter.$kPrefModels", null)
                    ?: prefs.getString(kPrefModels, null)
                if (raw.isNullOrBlank()) {
                    for ((name, value) in prefs.all) {
                        if (name.contains("model", ignoreCase = true) &&
                            value is String &&
                            value.trimStart().startsWith("[") &&
                            value.contains("\"id\"")
                        ) {
                            raw = value
                            Log.w(TAG, "models found under unexpected pref: $name")
                            break
                        }
                    }
                }
                if (raw.isNullOrBlank()) {
                    raw = prefsFromDisk("flutter.$kPrefModels")
                        ?: prefsFromDisk(kPrefModels)
                }
                if (!raw.isNullOrBlank()) {
                    val arr = JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("id").trim()
                        if (id.isEmpty()) continue
                        if (obj.optBoolean("default", false)) {
                            defaultModel = id
                            break
                        }
                        if (firstModel == null) firstModel = id
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "loadGeminiConfig failed", t)
        }
        val modelId = defaultModel ?: firstModel ?: GeminiApi.DEFAULT_MODEL_ID
        hasGeminiKey = !apiKey.isBlank()
        Log.d(
            TAG,
            "gemini config: key=" +
                (if (apiKey.isBlank()) "MISSING" else "ok (${apiKey.length} chars)") +
                " model=$modelId"
        )
        return apiKey to modelId
    }

    /**
     * Last resort: read the prefs XML straight from disk. Immune to any
     * in-memory staleness if the IME ever runs in a different process than
     * the settings app.
     */
    private fun prefsFromDisk(key: String): String? {
        return try {
            val file = File(filesDir, "../shared_prefs/${packageName}_preferences.xml")
            if (!file.exists()) return null
            Regex("""<string name="${Regex.escape(key)}">([^<]*)</string>""")
                .find(file.readText())
                ?.groupValues?.get(1)
                ?.let {
                    it.replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&quot;", "\"")
                        .replace("&amp;", "&")
                }
        } catch (t: Throwable) {
            null
        }
    }

    // endregion

    // region Text output

    /**
     * A tap that types something. Runs straight away — the whole point of the
     * fix is that nothing stands between your thumb and commitText().
     */
    private fun commitCell(returnAfterSymbol: Boolean = false, commit: () -> Unit) {
        try {
            lastEventWasShift = false
            commit()
            if (returnAfterSymbol) closeSymbolsAfterTap()
            refresh()
        } catch (t: Throwable) {
            Log.e(TAG, "commit failed", t)
        }
    }

    private fun typeLetter(letter: String) {
        commitCell {
            val upper = shift.isUpper
            var out = letter
            if (upper && out.length == 1 && out[0].isLetter()) out = out.uppercase()
            currentInputConnection?.commitText(out, 1)
            rememberCommitted(out)
            trackTyped(out)
            Log.d(TAG, "commit '$out' shift=$shift")
            // One-shot shift is consumed by the letter it capitalised. The
            // label flips in place — rebuilding the grid here would detach the
            // key the next thumb is already pressing (the "fast typing drops
            // letters" bug).
            if (upper && shift == ShiftState.ONESHOT) {
                shift = ShiftState.OFF
                applyShiftUi()
            }
        }
    }

    /**
     * Banglish: convert the Roman word just typed into Bangla in the field.
     *
     * Called when you type a space, press enter, or pick a symbol — the same
     * moment a phonetic keyboard finalises a word. If the Roman text is not
     * there any more (the app replaced it, the field is read-only, …) nothing
     * is touched: we never delete characters we cannot see.
     */
    private fun convertWordIfBanglish() {
        if (!banglish || typedWord.isEmpty()) return
        val ic = currentInputConnection ?: return
        val roman = typedWord.toString()
        val bangla = BanglaTransliterator.translate(roman) ?: return
        if (bangla == roman) return // letters/digits/y/x pass through unchanged

        // Only rewrite if the field still ends with exactly what we typed.
        val before = ic.getTextBeforeCursor(roman.length + 1, 0)?.toString().orEmpty()
        if (!before.endsWith(roman)) {
            Log.d(TAG, "banglish: field no longer ends with '$roman' — skipping convert")
            return
        }
        ic.deleteSurroundingText(roman.length, 0)
        ic.commitText(bangla, 1)
        typedWord.setLength(0)
        Log.d(TAG, "banglish: $roman -> $bangla")
    }

    /** The spacebar: finalise a Banglish word, then insert the space. */
    private fun commitSpace() {
        convertWordIfBanglish()
        commitSymbol(" ")
    }

    /** A symbol, number, space or dot — committed exactly as shown. */
    private fun commitSymbol(text: String) {
        currentInputConnection?.commitText(text, 1)
        rememberCommitted(text)
        trackTyped(text)
        maybeAutoCapitalize()
    }

    /**
     * The last (up to) two characters this keyboard committed.
     *
     * Auto-capitalisation used to ask the target app for the text before the
     * cursor on every single letter — a second binder round-trip per key, on
     * the very path that has to keep up with a fast typist. Tracking our own
     * output locally gives the same "after `. ` `! ` `? `" rule for free.
     */
    private fun rememberCommitted(text: String) {
        for (c in text) {
            recentChars.addLast(c)
            while (recentChars.size > 2) recentChars.removeFirst()
        }
    }

    /** Arm one-shot shift when the field is at the end of a sentence. */
    private fun maybeAutoCapitalize() {
        if (passwordField || page != Page.LETTERS || shift != ShiftState.OFF) return
        if (recentChars.size < 2) return
        val last = recentChars.last()
        val before = recentChars.first()
        if (last == ' ' && before in ".!?") setShift(ShiftState.ONESHOT)
    }

    /**
     * The symbol page is **single-shot**: pick one number/symbol and the
     * letter grid comes straight back, so you never have to hunt for ABC
     * between a `:` and the next word. It stays only when the field itself is
     * a number/datetime field (there are no letters to go back to).
     */
    private fun closeSymbolsAfterTap() {
        if (page == Page.LETTERS) return
        page = if (numberFieldPage) Page.SYMBOLS_1 else Page.LETTERS
        symbolAlt = false
        rebuild()
    }

    private fun openSymbols() {
        page = Page.SYMBOLS_1
        symbolAlt = false
        rebuild()
    }

    private fun returnToLetters() {
        numberFieldPage = false
        page = Page.LETTERS
        symbolAlt = false
        rebuild()
    }

    private fun pressEnter() {
        val ic = currentInputConnection ?: return
        // Banglish: a sentence you send with enter should be Bangla as well.
        convertWordIfBanglish()
        closeSymbolsAfterTap()
        if (!sendDefaultEditorAction(true)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    // ---- Shift -----------------------------------------------------------

    private fun setShift(next: ShiftState) {
        if (shift == next) return
        shift = next
        applyShiftUi()
    }

    /** Updates the Shift key + every letter label in place (no re-layout). */
    private fun applyShiftUi() {
        val upper = shift.isUpper
        shiftKeyView?.active = upper
        for ((key, letter) in letterKeys) {
            key.setLabel(letterLabel(letter, upper))
        }
    }

    /**
     * Everything a half-typed burst would have done is dropped, not replayed:
     * used when the field changes/disappears or the keyboard is torn down, so
     * queued letters can never land in the wrong app.
     */
    private fun cancelPendingTyping() {
        lastEventWasShift = false
        lastShiftTapAt = 0L
    }

    // endregion

    // region Feedback, prefs, theme

    private fun onKeyFeedback(key: View) {
        if (hapticsEnabled) {
            key.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        if (soundEnabled) {
            val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            playKeyClick(audio)
        }
    }

    @Suppress("DEPRECATION")
    private fun playKeyClick(audio: AudioManager) {
        audio.playSoundEffect(AudioManager.FX_KEY_CLICK, 0.3f)
    }

    /**
     * Opens the native Gemini key/model screen. It lives in the same package
     * and process as this IME, so its saved key is guaranteed to be what
     * [loadGeminiConfig] reads.
     */
    private fun openGeminiSettings() {
        try {
            startActivity(
                Intent(this, GeminiSettingsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (t: Throwable) {
            Log.e(TAG, "openGeminiSettings failed", t)
        }
    }

    private fun startBackspaceRepeat() {
        stopBackspaceRepeat()
        handler.postDelayed(backspaceRepeat, BACKSPACE_START_MS)
    }

    private fun stopBackspaceRepeat() {
        handler.removeCallbacks(backspaceRepeat)
    }

    /** Reads the same prefs the Flutter settings app writes. */
    private fun loadPrefs() {
        try {
            val prefs =
                getSharedPreferences("${packageName}_preferences", Context.MODE_PRIVATE)
            // The Flutter shared_preferences plugin stores keys with a
            // "flutter." prefix; fall back to the bare key for safety.
            hapticsEnabled =
                prefs.getBoolean("flutter.$kPrefHaptics", prefs.getBoolean(kPrefHaptics, true))
            soundEnabled =
                prefs.getBoolean("flutter.$kPrefSound", prefs.getBoolean(kPrefSound, false))
            themeMode =
                prefs.getString(
                    "flutter.$kPrefTheme",
                    prefs.getString(kPrefTheme, "system") ?: "system"
                ) ?: "system"
            val lang = prefs.getString(
                "flutter.$kPrefLanguage",
                prefs.getString(kPrefLanguage, "english") ?: "english"
            ) ?: "english"
            banglish = lang.equals("banglish", ignoreCase = true)
            Log.d(TAG, "prefs: haptics=$hapticsEnabled sound=$soundEnabled theme=$themeMode")
        } catch (t: Throwable) {
            Log.e(TAG, "loadPrefs failed", t)
        }
    }

    private fun palette(): Palette {
        val night = when (themeMode) {
            "light" -> false
            "dark" -> true
            else -> (resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
        return if (night) Palette.dark else Palette.light
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    // endregion

    companion object {
        const val TAG = "OneLitonIME"

        const val kPrefHaptics = "haptics"
        const val kPrefSound = "sound"
        const val kPrefTheme = "theme"
        const val kPrefLanguage = "language"
        const val kPrefGeminiKey = "gemini_api_key"
        const val kPrefModels = "gemini_models"

        /** Plain file (key\nmodel\n) written by [GeminiSettingsActivity]
         *  and read first by [loadGeminiConfig]. */
        const val GEMINI_KEYS_FILE = "gemini_keys.txt"

        const val VOICE_MAX_MS = 3 * 60 * 1000L
        const val TRANSCRIBE_PROMPT =
            "Transcribe the speech in this audio exactly as spoken. Return only the " +
                "transcript text — no explanations, labels, timestamps or language names. " +
                "Keep the original language of the speech."

        /** How far back we look to replace the word being typed (chars). */
        const val TYPED_WORD_PROBE = 32
        const val SUGGESTION_ROW_DP = 38
        const val SUGGESTION_MAX = 3
        const val KEY_ROW_DP = 54
        const val BOTTOM_ROW_DP = 58
        const val TOOLBAR_ROW_DP = 42
        const val ROW_GAP_DP = 4
        const val KEY_MARGIN_DP = 2
        const val KEY_CORNER_RADIUS_DP = 6f
        const val BREATH_BAR_DP = 36
        const val BACKSPACE_START_MS = 400L
        const val BACKSPACE_REPEAT_MS = 55L

        private enum class VoiceState { IDLE, RECORDING, TRANSCRIBING }
    }
}
