package com.example.keyboard

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.icu.text.BreakIterator
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import com.example.keyboard.KeyboardLayout.EDGE_KEY_WEIGHT
import com.example.keyboard.KeyboardLayout.LETTER_ROW1
import com.example.keyboard.KeyboardLayout.LETTER_ROW2
import com.example.keyboard.KeyboardLayout.LETTER_ROW3
import com.example.keyboard.KeyboardLayout.NUMBERS
import com.example.keyboard.KeyboardLayout.ShiftMode
import com.example.keyboard.KeyboardLayout.afterCommit
import com.example.keyboard.KeyboardLayout.autoCapitalizeMode
import com.example.keyboard.KeyboardLayout.letterLabel
import com.example.keyboard.KeyboardLayout.nextShiftTap
import com.example.keyboard.KeyboardLayout.secondRowInset
import com.example.keyboard.KeyboardLayout.shiftLongPress
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * OneLiton Keyboard — the system IME, Gboard-2026 style.
 *
 * Layout:
 *  - one top row: tools, offline suggestions, or active voice controls
 *  - letters: QWERTY with number superscripts (q¹ w² … p⁰)
 *  - symbols: two pages (1234 page included) + "=<\" alternate set
 *  - bottom row: ?123 · emoji · language switch · space · . · return icon
 *  - breathing strip below the keys (space for the system IME switcher)
 */
class KeyboardService : InputMethodService() {

    private val handler = Handler(Looper.getMainLooper())

    private var container: LinearLayout? = null
    private var enterKey: KeyView? = null

    private var shiftMode = ShiftMode.OFF
    private var symbolAlt = false
    private val isShifted: Boolean get() = shiftMode != ShiftMode.OFF
    private val letterKeyViews = mutableListOf<KeyView>()
    private var shiftKeyView: KeyView? = null
    private var page = Page.LETTERS
    private var editorPolicy = EditorPolicy.fromInputType(InputType.TYPE_CLASS_TEXT)
    private var keyboardLanguage = KeyboardLanguage.ENGLISH
    private val effectiveLanguage: KeyboardLanguage
        get() = if (editorPolicy.phonetic && phoneticEngine != null) keyboardLanguage else KeyboardLanguage.ENGLISH

    // Only the current word lives in memory; it is never logged or learned.
    private var phoneticEngine: PhoneticEngine? = null
    private val composition = ComposingSession { phoneticEngine?.convert(it) ?: it }
    private val suggestionExecutor = Executors.newSingleThreadExecutor()
    private var suggestionEngine: SuggestionEngine? = null
    @Volatile private var suggestionRevision = 0L
    @Volatile private var editorSessionId = 0L
    @Volatile private var destroyed = false
    private var typingMode = false
    private var completions = emptyList<String>()
    private var toolbarView: LinearLayout? = null
    private var renderedToolbarMode: ToolbarMode? = null
    private var renderedVoiceState: VoiceState? = null
    private val suggestionViews = mutableListOf<TextView>()
    private var selectionStart = -1
    private var selectionEnd = -1
    private var composingStart = -1
    private var composingEnd = -1

    // Voice dictation state (BYOK, with an automatic failover chain)
    private var voiceState = VoiceState.IDLE
    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var recordingMimeType = "audio/ogg"
    private var recordingStartedMs = 0L
    @Volatile private var voiceRequestId = 0L
    private var voiceStatusView: TextView? = null
    private var voiceError: String? = null
    /** Which AIs are configured, who is last-known-good, and their health. */
    @Volatile private var aiSettings: AiSettings = AiSettings.EMPTY
    /** How many of them could answer right now (cooldowns applied). */
    @Volatile private var aiReadyCount = 0
    private var voiceAttemptNote: String? = null
    private var voiceAttemptFallback = false

    private var hapticsEnabled = true
    private var soundEnabled = false
    private var themeMode = "system"

    private val backspaceRepeat = object : Runnable {
        override fun run() {
            deleteBackward()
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
        loadPhoneticEngine()
        loadSuggestionsInBackground()
    }

    override fun onDestroy() {
        destroyed = true
        editorSessionId++
        suggestionRevision++
        stopBackspaceRepeat()
        cancelVoice()
        composition.finish(currentInputConnection?.let(::composingEditor))
        suggestionExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        Log.d(TAG, "onCreateInputView")
        loadPrefs()
        try {
            container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(palette().background)
                // 4dp + the 3dp key margins = the 7dp inset of the Aero mock;
                // shadows are allowed to bleed into that band.
                clipChildren = false
                clipToPadding = false
                setPadding(dp(4), dp(4), dp(4), dp(4))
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
        editorSessionId++
        cancelVoice()
        loadPrefs()
        editorPolicy = EditorPolicy.fromInputType(info?.inputType ?: 0)
        // A restart in the same editor does not necessarily call onFinishInput.
        composition.startEditor(currentInputConnection?.let(::composingEditor))
        typingMode = false
        suggestionRevision++
        completions = emptyList()
        selectionStart = info?.initialSelStart ?: -1
        selectionEnd = info?.initialSelEnd ?: -1
        composingStart = -1
        composingEnd = -1
        shiftMode = ShiftMode.OFF
        symbolAlt = false
        page = if (editorPolicy.numeric) Page.SYMBOLS_1 else Page.LETTERS
        try {
            // refresh the AI chain so the toolbar status is accurate
            loadAiConfig()
            rebuild()
        } catch (t: Throwable) {
            Log.e(TAG, "rebuild failed", t)
        }
    }

    // NOTE: the globe-ish "IME switcher" button Android sometimes draws in the
    // bottom-right is SYSTEM-drawn (nav-bar level): it appears when the device
    // setting for it is on AND multiple IMEs are enabled. IMEs cannot remove
    // it — InputMethodService.shouldOfferSwitchingToNextInputMethod() is
    // `final` on SDK 36. Gboard handles it by reserving a bottom bar for it;
    // we do the same with the BREATH_BAR strip below the keys.

    override fun onFinishInputView(finishingInput: Boolean) {
        // Finish the visible word before the editor connection goes away.
        composition.finish(currentInputConnection?.let(::composingEditor))
        editorSessionId++
        suggestionRevision++
        typingMode = false
        completions = emptyList()
        stopBackspaceRepeat()
        cancelVoice()
        super.onFinishInputView(finishingInput)
    }

    override fun onFinishInput() {
        editorSessionId++
        suggestionRevision++
        composition.finish(currentInputConnection?.let(::composingEditor))
        stopBackspaceRepeat()
        cancelVoice()
        super.onFinishInput()
    }

    // SDK 35+ stubs mark the parameter @NonNull, so the override must be
    // non-null (a nullable override no longer matches the signature).
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebuild()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selectionStart = newSelStart
        selectionEnd = newSelEnd
        composingStart = candidatesStart
        composingEnd = candidatesEnd
        if (composition.active && !hasVerifiedComposingRange()) {
            val connection = currentInputConnection
            val before = connection?.let { readBeforeCursor(it, composition.displayed.length) }
            // Callbacks can arrive late while fast typing. A reported cursor
            // outside a composing span, a selection, or different current text
            // is unsafe; an older end offset alone is not enough to discard it.
            val outsideReportedSpan = candidatesStart >= 0 && candidatesEnd >= 0 && newSelEnd != candidatesEnd
            if (newSelStart != newSelEnd || outsideReportedSpan ||
                KeyboardUiState.compositionDisplaced(composition.displayed, null, before)
            ) {
                composition.finish(connection?.let(::composingEditor))
                suggestionRevision++
                completions = emptyList()
            }
        }
        refreshToolbar()
    }

    @Suppress("DEPRECATION")
    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        val requestedLanguage = KeyboardLanguage.fromCode(newSubtype.locale)
        val nextLanguage = if (requestedLanguage == KeyboardLanguage.BANGLA && phoneticEngine == null) {
            Toast.makeText(this, "Bangla typing is temporarily unavailable.", Toast.LENGTH_SHORT).show()
            KeyboardLanguage.ENGLISH
        } else requestedLanguage
        if (nextLanguage != keyboardLanguage) {
            // Android can change subtypes independently of our globe key.
            if (voiceState != VoiceState.IDLE) {
                cancelVoice()
                Toast.makeText(this, "Voice input cancelled after language change.", Toast.LENGTH_SHORT).show()
            }
            finishComposition()
            keyboardLanguage = nextLanguage
            saveLanguage()
            shiftMode = ShiftMode.OFF
            typingMode = false
            rebuild()
        }
    }

    // endregion

    // region Layout

    private fun rebuild() {
        val root = container ?: return
        letterKeyViews.clear()
        shiftKeyView = null
        root.setBackgroundColor(palette().background)
        root.removeAllViews()
        // 1px light line where the keyboard meets the app: the frosted-glass
        // edge cue that makes the panel read as a raised surface, not a strip.
        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
            setBackgroundColor(palette().topEdge)
        })
        root.addView(toolbarRow())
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

    /** One fixed-height row: tools, word suggestions, or ongoing voice input. */
    private fun toolbarRow(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(TOOLBAR_ROW_DP)
        ).apply { bottomMargin = dp(ROW_GAP_DP) }
        toolbarView = this
        renderedToolbarMode = null
        refreshToolbar()
    }

    private fun refreshToolbar() {
        val row = toolbarView ?: return
        val mode = KeyboardUiState.toolbar(
            voiceActive = voiceState != VoiceState.IDLE,
            typing = typingMode,
            suggestionsAllowed = editorPolicy.suggestions
        )
        if (mode != renderedToolbarMode || (mode == ToolbarMode.VOICE && voiceState != renderedVoiceState)) {
            row.removeAllViews()
            voiceStatusView = null
            suggestionViews.clear()
            when (mode) {
                ToolbarMode.TOOLS -> buildToolsRow(row)
                ToolbarMode.SUGGESTIONS -> buildSuggestionRow(row)
                ToolbarMode.VOICE -> buildVoiceRow(row)
            }
            renderedToolbarMode = mode
            renderedVoiceState = voiceState
        }
        if (mode == ToolbarMode.SUGGESTIONS) updateSuggestionViews() else updateVoiceStatus()
    }

    private fun buildToolsRow(row: LinearLayout) {
        row.addView(makeKey(
            weight = 1.8f, rowHeightDp = TOOLBAR_ROW_DP, flat = true, iconDp = 20,
            iconRes = R.drawable.ic_gear, onClick = { openAiSettings() }
        ).apply { contentDescription = "AI settings" })
        if (editorPolicy.voice) {
            val mic = makeKey(
                weight = 1.8f, rowHeightDp = TOOLBAR_ROW_DP, flat = true,
                iconRes = R.drawable.ic_mic, onClick = { onMicPressed() }
            ).apply { contentDescription = "Start voice input" }
            mic.setOnLongClickListener { openAiSettings(); true }
            row.addView(mic)
        }
        addVoiceStatus(row)
    }

    private fun buildVoiceRow(row: LinearLayout) {
        val cancel = makeKey(
            weight = 1.8f, rowHeightDp = TOOLBAR_ROW_DP, flat = true,
            label = "×", sp = 24f, onClick = { cancelVoice() }
        ).apply { contentDescription = "Cancel voice input" }
        row.addView(cancel)
        addVoiceStatus(row)
        if (voiceState == VoiceState.RECORDING) {
            row.addView(makeKey(
                weight = 1.8f, rowHeightDp = TOOLBAR_ROW_DP, flat = true,
                active = true, iconRes = R.drawable.ic_send, onClick = { onSendPressed() }
            ).apply { contentDescription = "Send recording for transcription" })
        }
    }

    private fun addVoiceStatus(row: LinearLayout) {
        val status = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 8f)
        }
        voiceStatusView = status
        row.addView(status)
    }

    private fun buildSuggestionRow(row: LinearLayout) {
        row.addView(makeKey(
            weight = 0.5f, rowHeightDp = TOOLBAR_ROW_DP, flat = true,
            label = "⋯", sp = 23f, onClick = { typingMode = false; refreshToolbar() }
        ).apply { contentDescription = "Show keyboard tools" })
        repeat(3) { index ->
            val candidate = TextView(this).apply {
                gravity = Gravity.CENTER
                textSize = 16f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(4), 0, dp(4), 0)
                setTextColor(palette().keyText)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener { onKeyFeedback(this); chooseSuggestion(index) }
            }
            suggestionViews.add(candidate)
            row.addView(candidate)
        }
    }

    private fun updateSuggestionViews() {
        if (suggestionViews.size != 3) return
        val current = composition.displayed.takeIf { composition.active }
        val slots = KeyboardUiState.suggestionSlots(current, completions)
        val canChoose = current != null && hasVerifiedComposingRange()
        for (i in suggestionViews.indices) {
            val word = slots[i]
            val view = suggestionViews[i]
            val placeholder = if (effectiveLanguage == KeyboardLanguage.BANGLA) "টাইপ করুন" else "Type for suggestions"
            view.text = word ?: if (i == 1 && current == null) placeholder else ""
            view.isEnabled = word != null && canChoose
            view.alpha = if (word != null && !canChoose) 0.65f else 1f
            view.contentDescription = if (word != null) "Choose $word" else null
        }
    }

    private fun hasVerifiedComposingRange(): Boolean = KeyboardUiState.hasVerifiedComposingRange(
        composition.displayed.takeIf { composition.active }, selectionStart, selectionEnd, composingStart, composingEnd
    )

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
        return rowOf(altKey, *rest, backspaceKey())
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
        return rowOf(altKey, *rest, backspaceKey())
    }

    private fun bottomRowLetters(): LinearLayout {
        val mode = makeKey(weight = 1.3f, wide = true, label = "?123", sp = 13f, bold = true, rowHeightDp = BOTTOM_ROW_DP) {
            finishComposition()
            page = Page.SYMBOLS_1
            symbolAlt = false
            rebuild()
        }
        val emoji = makeKey(weight = 1f, wide = true, iconRes = R.drawable.ic_sticker, rowHeightDp = BOTTOM_ROW_DP) {
            Log.d(TAG, "emoji page: not implemented yet")
        }
        val globe = makeKey(weight = 1f, wide = true, iconRes = R.drawable.ic_globe, rowHeightDp = BOTTOM_ROW_DP) {
            switchLanguage()
        }.apply { contentDescription = "Switch English and Bangla; hold for keyboard picker" }
        globe.setOnLongClickListener {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            true
        }
        val space = makeKey(
            weight = 3f, label = effectiveLanguage.label, sp = 13f, pill = true,
            rowHeightDp = BOTTOM_ROW_DP
        ) {
            commitRaw(" ")
        }.apply { contentDescription = "Space, ${effectiveLanguage.label}" }
        val punctuation = if (effectiveLanguage == KeyboardLanguage.BANGLA) "।" else "."
        val dot = makeKey(weight = 1f, wide = true, label = punctuation, sp = 22f, rowHeightDp = BOTTOM_ROW_DP) {
            commitRaw(punctuation)
        }
        if (punctuation != ".") dot.setOnLongClickListener { commitRaw("."); true }
        enterKey = makeKey(weight = 1.5f, wide = true, accent = true, iconRes = R.drawable.ic_enter, rowHeightDp = BOTTOM_ROW_DP) {
            pressEnter()
        }
        return rowOf(mode, emoji, globe, space, dot, enterKey!!, heightDp = BOTTOM_ROW_DP)
    }

    private fun bottomRowSymbols(pageTarget: String): LinearLayout {
        val abc = makeKey(weight = 1.3f, wide = true, label = "ABC", sp = 13f, bold = true, rowHeightDp = BOTTOM_ROW_DP) {
            page = Page.LETTERS
            symbolAlt = false
            rebuild()
        }
        val comma = makeKey(weight = 1f, wide = true, label = ",", sp = 22f, rowHeightDp = BOTTOM_ROW_DP) {
            commitRaw(",")
            returnToLettersIfNeeded()
        }
        val pageKey = makeKey(weight = 1f, wide = true, label = pageTarget, sp = 11f, bold = true, rowHeightDp = BOTTOM_ROW_DP) {
            page = if (page == Page.SYMBOLS_1) Page.SYMBOLS_2 else Page.SYMBOLS_1
            symbolAlt = false
            rebuild()
        }
        val space = makeKey(
            weight = 3f, label = effectiveLanguage.label, sp = 13f, pill = true,
            rowHeightDp = BOTTOM_ROW_DP
        ) {
            commitRaw(" ")
        }.apply { contentDescription = "Space, ${effectiveLanguage.label}" }
        val dot = makeKey(weight = 1f, wide = true, label = ".", sp = 22f, rowHeightDp = BOTTOM_ROW_DP) {
            commitRaw(".")
            returnToLettersIfNeeded()
        }
        enterKey = makeKey(weight = 1.5f, wide = true, accent = true, iconRes = R.drawable.ic_enter, rowHeightDp = BOTTOM_ROW_DP) {
            pressEnter()
            returnToLettersIfNeeded()
        }
        return rowOf(abc, comma, pageKey, space, dot, enterKey!!, heightDp = BOTTOM_ROW_DP)
    }

    private fun letterKey(c: String, superDigit: String?): KeyView {
        // The visible label must follow shift just like the committed character.
        val label = letterLabel(c, isShifted)
        val key = makeKey(weight = 1f, label = label, sp = 22f, superScript = superDigit) { commitChar(c) }
        key.tag = c
        key.contentDescription = letterDescription(label, superDigit)
        letterKeyViews += key
        if (superDigit != null) {
            // Gboard-style: tap = letter, long-press = the superscript number
            key.setOnLongClickListener {
                commitRaw(superDigit)
                true
            }
        }
        return key
    }

    private fun letterDescription(label: String, digit: String?): String =
        if (digit == null) label else "$label; hold for $digit"

    private fun shiftKey(): KeyView {
        val key = makeKey(
            weight = EDGE_KEY_WEIGHT,
            wide = true,
            active = isShifted,
            iconRes = R.drawable.ic_shift
        ) {
            // tap: advance the shift state machine (one-shot -> caps lock -> off)
            shiftMode = nextShiftTap(shiftMode)
            refreshShift()
        }
        key.setOnLongClickListener {
            shiftMode = shiftLongPress(shiftMode)
            refreshShift()
            true
        }
        shiftKeyView = key
        // ensure colors reflect current state
        refreshShift()
        return key
    }

    private fun backspaceKey(): KeyView {
        val key = makeKey(weight = EDGE_KEY_WEIGHT, wide = true, iconRes = R.drawable.ic_backspace) {
            deleteBackward()
        }.apply { contentDescription = "Backspace" }
        key.setOnLongClickListener {
            startBackspaceRepeat()
            true
        }
        key.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP ||
                event.action == MotionEvent.ACTION_CANCEL
            ) {
                stopBackspaceRepeat()
            }
            false
        }
        return key
    }

    private fun symbols(s: String): Array<KeyView> =
        s.split(" ").map { symbolKey(it) }.toTypedArray()

    private fun symbolKey(c: String): KeyView {
        val key = makeKey(weight = 1f, label = c, sp = 18f) {
            commitRaw(c)
            returnToLettersIfNeeded()
        }
        // In Bangla text, hold a digit for its Bengali form. Numeric/PIN fields
        // stay ASCII because the target editor may reject Bengali numerals.
        if (effectiveLanguage == KeyboardLanguage.BANGLA && c.length == 1 && c[0] in '0'..'9') {
            val digit = "০১২৩৪৫৬৭৮৯"[c[0] - '0'].toString()
            key.setOnLongClickListener { commitRaw(digit); returnToLettersIfNeeded(); true }
            key.contentDescription = "$c; hold for $digit"
        }
        return key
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
        pill: Boolean = false,
        onClick: (() -> Unit)? = null
    ): KeyView {
        val p = palette()
        val highlighted = active || accent
        // Letters are the softest, function keys a touch rounder, and the
        // spacebar is a full pill — that shape contrast is what lets the eye
        // find the big keys without any outlines or labels.
        val radius = when {
            pill -> rowHeightDp / 2f
            wide || flat -> KEY_CORNER_RADIUS_FN_DP
            else -> KEY_CORNER_RADIUS_DP
        }
        val key = KeyView(this).apply {
            keyColors = when {
                highlighted -> p.accent to p.accentPressed
                flat -> 0x00000000 to p.wideKeyPressed
                wide -> p.wideKey to p.wideKeyPressed
                else -> p.key to p.keyPressed
            }
            // Borderless by design: only a palette that sets a border colour
            // gets a stroke (see KeyView), so highlighted keys use the fill.
            borderColor = when {
                highlighted || flat -> 0x00000000
                wide -> p.wideKeyBorder
                else -> p.keyBorder
            }
            activeBorderColor = borderColor
            this.active = highlighted
            cornerRadiusDp = radius
            // No border means the depth has to come from somewhere: a small
            // real shadow does it, and the toolbar's flat keys opt out.
            keyElevation = if (flat) 0f else KEY_ELEVATION_DP * resources.displayMetrics.density
            // The key stays 1dp inside the row on both sides so its shadow has
            // room without stealing the next row's touch area.
            val keyHeight = rowHeightDp - if (flat) 0 else KEY_SHADOW_GAP_DP
            layoutParams = LinearLayout.LayoutParams(0, dp(keyHeight), weight).apply {
                leftMargin = dp(KEY_MARGIN_DP)
                rightMargin = dp(KEY_MARGIN_DP)
                if (!flat) {
                    topMargin = dp(KEY_SHADOW_GAP_DP / 2)
                    bottomMargin = dp(KEY_SHADOW_GAP_DP / 2)
                }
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
        key.setOnClickListener {
            if (onClick == null) return@setOnClickListener
            onKeyFeedback(key)
            onClick()
        }
        return key
    }

    private fun rowOf(
        vararg views: View,
        heightDp: Int = KEY_ROW_DP
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // Keys are shorter than the row (shadow gap) and their elevation
            // shadow spills a little: let it, or the shadow reads as a cut.
            clipChildren = false
            clipToPadding = false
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

    // region Voice dictation (BYOK + automatic multi-AI failover)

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
        if (!editorPolicy.voice) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showVoiceStatus("Allow the microphone in the OneLiton app settings")
            return
        }
        val settings = loadAiConfig()
        val chain = AiFailover.plan(settings, System.currentTimeMillis(), needAudio = true)
        if (chain.isEmpty()) {
            openAiSettings()
            showVoiceStatus("No AI key — add one in the screen that just opened")
            return
        }
        finishComposition()
        val useOgg = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val file = File(cacheDir, "dictation_${System.currentTimeMillis()}.${if (useOgg) "ogg" else "m4a"}")
        var newRecorder: MediaRecorder? = null
        try {
            @Suppress("DEPRECATION")
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
            newRecorder = rec
            rec.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setOutputFormat(MediaRecorder.OutputFormat.OGG)
                    setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                    setAudioSamplingRate(48000)
                    setAudioEncodingBitRate(32000)
                } else {
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(44100)
                    setAudioEncodingBitRate(64000)
                }
                setAudioChannels(1)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            recorder = rec
            recordingFile = file
            recordingMimeType = if (useOgg) "audio/ogg" else "audio/mp4"
            recordingStartedMs = System.currentTimeMillis()
            voiceRequestId++
            voiceState = VoiceState.RECORDING
            voiceError = null
            voiceAttemptNote = null
            voiceAttemptFallback = false
            refreshToolbar()
            handler.post(voiceTimer)
            Log.d(
                TAG,
                "voice: recording started, chain = " +
                    chain.joinToString(" → ") { it.displayName }
            )
        } catch (t: Throwable) {
            try { newRecorder?.release() } catch (_: Throwable) { }
            recorder = null
            recordingFile = null
            voiceState = VoiceState.IDLE
            handler.removeCallbacks(voiceTimer)
            file.delete()
            Log.e(TAG, "voice: could not start recording", t)
            refreshToolbar()
            showVoiceStatus("Could not start recording")
        }
    }

    private fun stopRecordingAndTranscribe() {
        if (voiceState != VoiceState.RECORDING) return
        handler.removeCallbacks(voiceTimer)
        val file = recordingFile
        val mimeType = recordingMimeType
        try { recorder?.stop() } catch (t: Throwable) { Log.e(TAG, "voice: recorder.stop failed", t) }
        try { recorder?.release() } catch (_: Throwable) { }
        recorder = null
        recordingFile = null // the worker owns and deletes the file from here
        voiceState = VoiceState.TRANSCRIBING
        refreshToolbar()

        if (file == null || file.length() < 1024) {
            file?.delete()
            voiceState = VoiceState.IDLE
            refreshToolbar()
            showVoiceStatus("Recording was too short")
            return
        }

        val stamp = AsyncStamp(editorSessionId, ++voiceRequestId)
        val settings = loadAiConfig()
        val chain = AiFailover.plan(settings, System.currentTimeMillis(), needAudio = true)
        if (chain.isEmpty()) {
            file.delete()
            voiceState = VoiceState.IDLE
            refreshToolbar()
            showVoiceStatus("No usable AI — add a key and a model (tap the gear)")
            return
        }
        val context = applicationContext
        Thread {
            // Bail out before reading anything if this request is already stale.
            if (!stamp.isCurrent(editorSessionId, voiceRequestId, !destroyed, true)) {
                file.delete()
                return@Thread
            }
            // Encode once; every AI in the chain reuses the same payload.
            val audio = try {
                Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
            } catch (t: Throwable) {
                Log.e(TAG, "voice: could not read the recording", t)
                null
            }
            file.delete()
            if (audio == null) {
                postVoiceResult(stamp, settings, "Could not read the recording")
                return@Thread
            }
            val audioB64: String = audio
            // Skip sending if cancellation has been observed before this check.
            if (!stamp.isCurrent(editorSessionId, voiceRequestId, !destroyed, true)) return@Thread
            val result = AiFailover.run(
                planned = chain,
                isCancelled = {
                    !stamp.isCurrent(editorSessionId, voiceRequestId, !destroyed, true)
                },
                onAttempt = { backend, index ->
                    announceAttempt(backend.displayName, index + 1, chain.size)
                }
            ) { backend ->
                val startedAt = System.currentTimeMillis()
                try {
                    val text = AiClient.complete(backend, TRANSCRIBE_PROMPT, audioB64, mimeType)
                    AiOutcome.Success(text, System.currentTimeMillis() - startedAt)
                } catch (t: Throwable) {
                    if (!stamp.isCurrent(editorSessionId, voiceRequestId, !destroyed, true)) {
                        Log.d(TAG, "voice: ${backend.displayName} aborted (cancelled)")
                        AiOutcome.Failure(AiErrorKind.CANCELLED, "cancelled", 0L)
                    } else {
                        val kind = if (t is AiCallException) t.kind else AiErrorKind.UNKNOWN
                        Log.e(TAG, "voice: ${backend.displayName} failed ($kind)", t)
                        AiOutcome.Failure(
                            kind,
                            t.message ?: "${backend.displayName} did not answer",
                            System.currentTimeMillis() - startedAt
                        )
                    }
                }
            }
            // Health is recorded even if the user walked off mid-chain, so the
            // next message starts from the AI that actually works.
            val updated = AiFailover.applyOutcome(settings, result, System.currentTimeMillis())
            if (updated != settings) {
                try {
                    AiConfigStore.saveHealth(context, updated)
                } catch (t: Throwable) {
                    Log.e(TAG, "voice: could not save AI health", t)
                }
            }
            aiSettings = updated
            if (result.cancelled) {
                handler.post {
                    if (stamp.isCurrent(editorSessionId, voiceRequestId, !destroyed, true)) {
                        voiceState = VoiceState.IDLE
                        voiceAttemptNote = null
                        refreshToolbar()
                    }
                }
                return@Thread
            }
            when {
                result.succeeded -> postVoiceResult(
                    stamp,
                    updated,
                    AiFailover.fallbackNote(result) ?: "",
                    commit = result.text
                )
                else -> postVoiceResult(
                    stamp,
                    updated,
                    "Error: ${AiFailover.failureText(result)}"
                )
            }
        }.start()
    }

    /** Publishes the chain outcome on the main thread, editor-guarded. */
    private fun postVoiceResult(
        stamp: AsyncStamp,
        settings: AiSettings,
        message: String,
        commit: String? = null
    ) {
        handler.post {
            // A cancelled request or an old editor must never receive text.
            if (!stamp.isCurrent(editorSessionId, voiceRequestId, !destroyed, editorPolicy.voice)) return@post
            aiSettings = settings
            aiReadyCount = AiFailover.ready(settings, System.currentTimeMillis(), true).size
            voiceState = VoiceState.IDLE
            voiceAttemptNote = null
            voiceAttemptFallback = false
            if (commit != null) {
                finishComposition()
                currentInputConnection?.commitText(commit, 1)
                Log.d(TAG, "voice: committed ${commit.length} chars")
                refreshToolbar()
                if (message.isNotEmpty()) showVoiceStatus(message)
            } else {
                refreshToolbar()
                showVoiceStatus(message)
            }
        }
    }

    /** "Transcribing… AI 2/3 · GPT-4o" — the moment a fallback takes over. */
    private fun announceAttempt(label: String, index: Int, total: Int) {
        handler.post {
            if (voiceState != VoiceState.TRANSCRIBING) return@post
            voiceAttemptFallback = index > 1
            voiceAttemptNote = if (total > 1) {
                "Transcribing… AI $index/$total · $label"
            } else {
                "Transcribing… $label"
            }
            updateVoiceStatus()
        }
    }

    private fun cancelVoice() {
        // A request already sent over the network may still finish, but its
        // result is ignored after cancellation or an editor change.
        voiceRequestId++
        handler.removeCallbacks(voiceTimer)
        if (voiceState == VoiceState.RECORDING) {
            try { recorder?.stop() } catch (_: Throwable) { }
        }
        try { recorder?.release() } catch (_: Throwable) { }
        recorder = null
        recordingFile?.delete()
        recordingFile = null
        voiceAttemptNote = null
        voiceAttemptFallback = false
        if (voiceState != VoiceState.IDLE) {
            voiceState = VoiceState.IDLE
            refreshToolbar()
        }
    }

    private fun showVoiceStatus(msg: String) {
        voiceError = msg
        if (voiceStatusView == null) Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        else updateVoiceStatus()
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
            !editorPolicy.voice -> {
                msg = "Private field — voice off"
                color = p.superColor
            }
            voiceState == VoiceState.RECORDING -> {
                val elapsed = (System.currentTimeMillis() - recordingStartedMs) / 1000
                msg = "●  ${fmtTime(elapsed)} / 3:00"
                color = 0xFFE57373.toInt()
            }
            voiceState == VoiceState.TRANSCRIBING -> {
                msg = voiceAttemptNote ?: "Transcribing…"
                // Amber while a backup AI is answering instead of the first one.
                color = if (voiceAttemptFallback) 0xFFFFB74D.toInt() else p.superColor
            }
            voiceError != null -> {
                msg = voiceError!!
                color = 0xFFE57373.toInt()
            }
            aiReadyCount == 0 -> {
                msg = "No key — tap the gear to add an AI"
                color = 0xFFE57373.toInt()
            }
        }
        if (editorPolicy.voice && voiceState == VoiceState.IDLE &&
            aiReadyCount > 0 && voiceError == null
        ) {
            val switching = aiSettings.failoverEnabled && aiReadyCount > 1
            msg = when {
                switching -> "Ready — $aiReadyCount AIs ✓ (auto-switch)"
                aiReadyCount > 1 -> "Ready — $aiReadyCount AIs ✓"
                else -> "Ready — key ✓"
            }
        }
        v.text = msg
        v.setTextColor(color)
    }

    /**
     * The AI chain — every provider, key and health record — from the mirrors
     * the Flutter app and the keyboard's own settings screen write. Never
     * throws: a broken config falls back to the built-in Gemini entry, so the
     * mic and the gear always have something to show and to retry on.
     */
    private fun loadAiConfig(): AiSettings {
        val settings = try {
            AiConfigStore.load(this)
        } catch (t: Throwable) {
            Log.e(TAG, "loadAiConfig failed", t)
            AiSettings.EMPTY
        }.normalized()
        aiSettings = settings
        aiReadyCount = AiFailover.ready(settings, System.currentTimeMillis(), true).size
        Log.d(
            TAG,
            "ai config: ${settings.backends.size} backend(s) ready=$aiReadyCount " +
                "preferred=${settings.preferredId.ifBlank { "none" }} " +
                "failover=${settings.failoverEnabled}/x${settings.maxAttempts}"
        )
        return settings
    }

    private fun fmtTime(totalSeconds: Long): String =
        "${totalSeconds / 60}:${(totalSeconds % 60).toString().padStart(2, '0')}"

    // endregion

    // region Text input, composition, and suggestions

    private fun composingEditor(ic: InputConnection): ComposingEditor = object : ComposingEditor {
        override fun setComposing(text: String): Boolean = ic.setComposingText(text, 1)
        override fun commit(text: String): Boolean = ic.commitText(text, 1)
        override fun finishComposing(): Boolean = ic.finishComposingText()
    }

    // Some custom editors cannot provide surrounding or selected text.
    private fun readSelectedText(ic: InputConnection): CharSequence? =
        try { ic.getSelectedText(0) } catch (_: Exception) { null }

    private fun readBeforeCursor(ic: InputConnection, length: Int): String? =
        try { ic.getTextBeforeCursor(length, 0)?.toString() } catch (_: Exception) { null }

    private fun commitChar(c: String) {
        val ic = currentInputConnection ?: return
        if (composition.active) finishCompositionIfCursorMoved(ic, readSelectedText(ic))
        val out = if (isShifted) c.uppercase(Locale.ROOT) else c
        val useComposition = editorPolicy.shouldCompose(effectiveLanguage)
        val wasDirectOnly = composition.directOnly
        ic.beginBatchEdit()
        val inserted = try {
            if (useComposition) composition.type(out, effectiveLanguage, composingEditor(ic))
            else {
                composition.finish(composingEditor(ic))
                ic.commitText(out, 1)
            }
        } finally {
            ic.endBatchEdit()
        }
        if (!inserted) return
        if (!wasDirectOnly && composition.directOnly && effectiveLanguage == KeyboardLanguage.BANGLA) {
            Toast.makeText(this, "This field does not support Bangla composition; typing in English instead.", Toast.LENGTH_LONG).show()
        }
        if (editorPolicy.suggestions) typingMode = true
        requestSuggestions()
        val newMode = afterCommit(shiftMode)
        if (newMode != shiftMode) {
            shiftMode = newMode
            refreshShift()
        }
    }

    private fun commitRaw(text: String) {
        val ic = currentInputConnection ?: return
        finishComposition()
        ic.beginBatchEdit()
        try { ic.commitText(text, 1) } finally { ic.endBatchEdit() }
        if (editorPolicy.suggestions) typingMode = true
        requestSuggestions()
        if (text == " ") maybeAutoCapitalize()
    }

    private fun finishComposition() {
        composition.finish(currentInputConnection?.let(::composingEditor))
        composingStart = -1
        composingEnd = -1
        suggestionRevision++
        completions = emptyList()
        refreshToolbar()
    }

    private fun finishCompositionIfCursorMoved(ic: InputConnection, selected: CharSequence?) {
        if (!composition.active) return
        val before = readBeforeCursor(ic, composition.displayed.length)
        if (KeyboardUiState.compositionDisplaced(composition.displayed, selected, before)) {
            // finishComposingText keeps the old word; the next edit uses the
            // editor's current cursor/selection instead of replacing that word.
            finishComposition()
        }
    }

    private fun deleteBackward() {
        val ic = currentInputConnection ?: return
        val editor = composingEditor(ic)
        // A selection takes precedence over the composing buffer. Its contents
        // are inspected only transiently and are never stored or logged.
        val selected = readSelectedText(ic)
        val hasSelection = !selected.isNullOrEmpty() ||
            (selectionStart >= 0 && selectionEnd >= 0 && selectionStart != selectionEnd)
        if (hasSelection) {
            finishComposition()
            ic.commitText("", 1)
            requestSuggestions()
            return
        }
        finishCompositionIfCursorMoved(ic, selected)
        if (composition.active && composition.backspace(editor)) {
            if (editorPolicy.suggestions) typingMode = true
            requestSuggestions()
            return
        }
        if (!editorPolicy.sensitive) {
            // ICU's character iterator respects combining marks, conjuncts, and
            // surrogate pairs much better than deleting one UTF-16 code unit.
            val before = readBeforeCursor(ic, 128)
            if (!before.isNullOrEmpty()) {
                val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
                iterator.setText(before)
                val boundary = iterator.preceding(before.length)
                if (boundary >= 0) ic.deleteSurroundingText(before.length - boundary, 0)
                else ic.deleteSurroundingTextInCodePoints(1, 0)
            } else {
                ic.deleteSurroundingTextInCodePoints(1, 0)
            }
        } else {
            // Don't inspect the preceding password/PIN text.
            ic.deleteSurroundingTextInCodePoints(1, 0)
        }
        requestSuggestions()
    }

    private fun loadPhoneticEngine() {
        try {
            val rules = assets.open("avro/AvroPhonetic.tsv").bufferedReader(Charsets.UTF_8).use { it.readText() }
            phoneticEngine = PhoneticEngine(AvroGrammar.parse(rules))
        } catch (t: Throwable) {
            Log.e(TAG, "Could not load the bundled Bangla rules", t)
        }
    }

    private fun loadSuggestionsInBackground() {
        suggestionExecutor.execute {
            try {
                val english = assets.open("dictionaries/words_en.txt").bufferedReader(Charsets.UTF_8).use { it.readLines() }
                val bangla = assets.open("dictionaries/words_bn.txt").bufferedReader(Charsets.UTF_8).use { it.readLines() }
                val index = SuggestionEngine(english, bangla)
                handler.post {
                    if (!destroyed) {
                        suggestionEngine = index
                        requestSuggestions()
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Could not load offline suggestions", t)
            }
        }
    }

    private fun requestSuggestions() {
        val revision = ++suggestionRevision
        completions = emptyList()
        refreshToolbar()
        val engine = suggestionEngine ?: return
        if (!typingMode || !editorPolicy.suggestions || !composition.active) return
        val prefix = composition.displayed
        val language = composition.language ?: return
        val stamp = AsyncStamp(editorSessionId, revision)
        suggestionExecutor.execute {
            if (!stamp.isCurrent(editorSessionId, suggestionRevision, !destroyed, true)) return@execute
            val result = engine.completions(language, prefix)
            handler.post {
                if (stamp.isCurrent(editorSessionId, suggestionRevision, !destroyed, editorPolicy.suggestions) &&
                    composition.active && composition.displayed == prefix && composition.language == language
                ) {
                    completions = result
                    refreshToolbar()
                }
            }
        }
    }

    private fun chooseSuggestion(index: Int) {
        if (!editorPolicy.suggestions || !hasVerifiedComposingRange()) return
        val current = composition.displayed
        val chosen = KeyboardUiState.suggestionSlots(current, completions).getOrNull(index) ?: return
        val ic = currentInputConnection ?: return
        // Never replace a stale word or a selection after cursor/editor changes.
        if (!readSelectedText(ic).isNullOrEmpty() || readBeforeCursor(ic, current.length) != current) {
            finishComposition()
            return
        }
        ic.beginBatchEdit()
        val accepted = try { composition.accept(chosen, composingEditor(ic)) } finally { ic.endBatchEdit() }
        if (accepted) {
            composingStart = -1
            composingEnd = -1
            requestSuggestions()
        }
    }

    /** Update shift-dependent labels/active state without rebuilding the whole keyboard. */
    private fun refreshShift() {
        val shifted = isShifted
        for (key in letterKeyViews) {
            val c = key.tag as? String ?: continue
            val label = letterLabel(c, shifted)
            key.updateLabel(label)
            val digitIndex = LETTER_ROW1.indexOf(c)
            val digit = if (digitIndex >= 0) NUMBERS[digitIndex].toString() else null
            key.contentDescription = letterDescription(label, digit)
        }
        val p = palette()
        shiftKeyView?.let { key ->
            // Shift changes without rebuilding the key, so update its surface
            // as well as its icon; otherwise the active icon can lose contrast.
            key.keyColors = if (shifted) p.accent to p.accentPressed else p.wideKey to p.wideKeyPressed
            key.borderColor = p.wideKeyBorder
            key.activeBorderColor = key.borderColor
            key.active = shifted
            key.updateTextColor(if (shifted) p.onAccent else p.keyText)
        }
    }

    /** Keep numeric/date/phone fields on their numeric page after each digit. */
    private fun returnToLettersIfNeeded() {
        if (!KeyboardUiState.returnToLetters(page == Page.LETTERS, editorPolicy.numeric)) return
        page = Page.LETTERS
        symbolAlt = false
        rebuild()
    }

    private fun pressEnter() {
        val ic = currentInputConnection ?: return
        finishComposition()
        if (!sendDefaultEditorAction(true)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    /** Capitalize after a sentence boundary, never in Bangla or sensitive fields. */
    private fun maybeAutoCapitalize() {
        if (isShifted || !editorPolicy.suggestions || effectiveLanguage != KeyboardLanguage.ENGLISH || page != Page.LETTERS) return
        val before = currentInputConnection?.let { readBeforeCursor(it, 2) } ?: return
        if (before.length >= 2 && before.last() == ' ' && before[before.length - 2] in ".!?") {
            shiftMode = autoCapitalizeMode()
            refreshShift()
        }
    }

    // endregion

    // region Language, feedback, prefs, theme

    private fun switchLanguage() {
        if (voiceState != VoiceState.IDLE) {
            Toast.makeText(this, "Finish voice input before switching languages.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!editorPolicy.phonetic) {
            Toast.makeText(this, "English input is used for this field.", Toast.LENGTH_SHORT).show()
            return
        }
        val next = keyboardLanguage.next()
        if (next == KeyboardLanguage.BANGLA && phoneticEngine == null) {
            Toast.makeText(this, "Bangla typing is temporarily unavailable.", Toast.LENGTH_SHORT).show()
            return
        }
        finishComposition()
        keyboardLanguage = next
        saveLanguage()
        shiftMode = ShiftMode.OFF
        typingMode = false
        syncSystemSubtype(next)
        rebuild()
    }

    private fun saveLanguage() {
        getSharedPreferences("${packageName}_preferences", Context.MODE_PRIVATE)
            .edit().putString(kPrefLanguage, keyboardLanguage.code).apply()
    }

    /** Keep Android's selected subtype in sync when the platform permits it. */
    @Suppress("DEPRECATION")
    private fun syncSystemSubtype(language: KeyboardLanguage) {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val info = imm.enabledInputMethodList.firstOrNull {
                it.serviceInfo.packageName == packageName && it.serviceInfo.name == KeyboardService::class.java.name
            } ?: return
            val subtype = (0 until info.subtypeCount).asSequence().map { info.getSubtypeAt(it) }
                .firstOrNull { KeyboardLanguage.fromCode(it.locale) == language } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                switchInputMethod(info.id, subtype)
            } else {
                val token = window?.window?.attributes?.token ?: return
                imm.setInputMethodAndSubtype(token, info.id, subtype)
            }
        } catch (t: Throwable) {
            // Internal switching still works if an OEM refuses a subtype change.
            Log.w(TAG, "Could not synchronize the system language subtype", t)
        }
    }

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
     * Opens the native AI screen (keys, models, the failover chain). It lives
     * in the same package and process as this IME, so what it saves is
     * guaranteed to be what [loadAiConfig] reads.
     */
    private fun openAiSettings() {
        try {
            startActivity(
                Intent(this, AiSettingsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (t: Throwable) {
            Log.e(TAG, "openAiSettings failed", t)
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
            keyboardLanguage = KeyboardLanguage.fromCode(prefs.getString(kPrefLanguage, "en"))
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
        const val kPrefLanguage = "ime_language"

        /* Voice AI config (the chain plus the failover knobs) lives in
         * [AiConfigStore]; the legacy `gemini_api_key` / `gemini_models` prefs
         * and `gemini_keys.txt` are its migration sources and mirrors. */

        const val VOICE_MAX_MS = 3 * 60 * 1000L
        const val TRANSCRIBE_PROMPT =
            "Transcribe the speech in this audio exactly as spoken. Return only the " +
                "transcript text — no explanations, labels, timestamps or language names. " +
                "Keep the original language of the speech."

        // Aero geometry: airy gutters, soft corners, taller rows. The shadow
        // gap is the room each key needs inside its row so its elevation
        // shadow is not clipped by the row bounds.
        const val KEY_ROW_DP = 58
        const val BOTTOM_ROW_DP = 60
        const val TOOLBAR_ROW_DP = 44
        const val ROW_GAP_DP = 6
        const val KEY_MARGIN_DP = 3
        const val KEY_CORNER_RADIUS_DP = 13f
        const val KEY_CORNER_RADIUS_FN_DP = 15f
        const val KEY_SHADOW_GAP_DP = 2
        const val KEY_ELEVATION_DP = 1.6f
        const val BREATH_BAR_DP = 36
        const val BACKSPACE_START_MS = 400L
        const val BACKSPACE_REPEAT_MS = 55L

        private enum class Page { LETTERS, SYMBOLS_1, SYMBOLS_2 }
        private enum class VoiceState { IDLE, RECORDING, TRANSCRIBING }
    }
}
