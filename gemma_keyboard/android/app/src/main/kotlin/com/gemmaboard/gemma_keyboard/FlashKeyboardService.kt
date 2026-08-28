package com.gemmaboard.gemma_keyboard

import android.Manifest
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import io.flutter.FlutterInjector
import io.flutter.embedding.android.FlutterView
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.sqrt

/**
 * Android IME that paints its UI with an embedded Flutter engine.
 *
 * Text: Flutter → `flash_keyboard/text` → [android.view.inputmethod.InputConnection].
 * Audio: Kotlin [AudioRecord] captures 16 kHz mono PCM, wraps it as WAV on
 * stop, and returns a cache-file path (Binder cannot carry a 1 MB+ blob).
 * Dart then POSTs that file to Gemini 3.1 Flash-Lite.
 */
class FlashKeyboardService : InputMethodService() {

    companion object {
        private const val TAG = "FlashKeyboard"
        const val TEXT_CHANNEL = "flash_keyboard/text"
        const val AUDIO_CHANNEL = "flash_keyboard/audio"
        const val MODE_CHANNEL = "flash_keyboard/mode"
        const val SAMPLE_RATE = 16_000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val KEYBOARD_HEIGHT_DP = 280
        private const val MAX_RECORD_MS = 45_000L
        private const val MIN_RECORD_BYTES = (SAMPLE_RATE * 2 * 0.35).toInt()
    }

    private lateinit var flutterEngine: FlutterEngine
    private lateinit var flutterView: FlutterView
    private var container: FrameLayout? = null
    private var textChannel: MethodChannel? = null
    private var audioChannel: MethodChannel? = null

    private var audioRecord: AudioRecord? = null
    @Volatile private var isRecording = false
    private var recordThread: Thread? = null
    private val pcmLock = Any()
    private val pcmBuffer = ByteArrayOutputStream()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastLevelPost = 0L

    override fun onCreate() {
        super.onCreate()
        val loader = FlutterInjector.instance().flutterLoader()
        loader.startInitialization(applicationContext)
        loader.ensureInitializationComplete(applicationContext, null)

        flutterEngine = FlutterEngine(this)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, MODE_CHANNEL)
            .setMethodCallHandler { call, result ->
                if (call.method == "get") result.success("ime")
                else result.notImplemented()
            }
        flutterEngine.dartExecutor.executeDartEntrypoint(
            DartExecutor.DartEntrypoint.createDefault()
        )
        flutterEngine.lifecycleChannel.appIsResumed()
        window.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    /**
     * FlutterView measures itself to the max constraint when height is
     * MATCH_PARENT, which makes a WRAP_CONTENT IME window grow to the
     * whole screen. Pin both the container and the FlutterView to an
     * exact pixel height so the IME stays a bottom strip like Gboard.
     */
    override fun onCreateInputView(): View {
        val heightPx = keyboardHeightPx()
        val existing = container
        if (existing != null) {
            if (::flutterView.isInitialized) {
                flutterView.detachFromFlutterEngine()
                flutterView.attachToFlutterEngine(flutterEngine)
            }
            applyKeyboardHeight(existing)
            wireChannels()
            return existing
        }

        val box = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx,
                Gravity.BOTTOM
            )
            minimumHeight = heightPx
            setBackgroundColor(0x00000000)
        }
        flutterView = FlutterView(this).also { v ->
            v.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            )
            v.attachToFlutterEngine(flutterEngine)
        }
        box.addView(flutterView)
        container = box
        wireChannels()
        return box
    }

    override fun setInputView(view: View?) {
        super.setInputView(view)
        // InputMethodService.addView() overwrites LayoutParams to
        // MATCH_PARENT × WRAP_CONTENT. Restore the exact height so
        // WRAP_CONTENT does not expand to the screen.
        applyKeyboardHeight(view)
    }

    override fun onConfigureWindow(win: Window?, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        super.onConfigureWindow(win, isFullscreen, isCandidatesOnly)
        win ?: return
        val lp = win.attributes
        lp.width = WindowManager.LayoutParams.MATCH_PARENT
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT
        lp.gravity = Gravity.BOTTOM
        win.attributes = lp
    }

    override fun onCreateCandidatesView(): View? = null

    private fun applyKeyboardHeight(view: View?) {
        val h = keyboardHeightPx()
        view?.let {
            val lp = it.layoutParams ?: FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                h
            )
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            lp.height = h
            it.layoutParams = lp
            it.minimumHeight = h
        }
        if (::flutterView.isInitialized) {
            flutterView.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                h
            )
        }
        container?.minimumHeight = h
    }

    private fun keyboardHeightPx(): Int = dp(KEYBOARD_HEIGHT_DP)

    private fun wireChannels() {
        textChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, TEXT_CHANNEL)
            .apply { setMethodCallHandler(::onTextCall) }
        audioChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, AUDIO_CHANNEL)
            .apply { setMethodCallHandler(::onAudioCall) }
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val loc = IntArray(2)
        (container ?: inputView)?.getLocationInWindow(loc)
        val topInWindow = loc[1]
        val containerH = container?.height ?: 0
        // WRAP_CONTENT window sits at the bottom → top is 0 and the
        // whole IME window is the keyboard. A leftover fullscreen
        // window still reports a large top; only that strip is covered.
        val top = if (topInWindow > 0) topInWindow else 0
        outInsets.contentTopInsets = top
        outInsets.visibleTopInsets = top
        if (top > 0) {
            val screenW = resources.displayMetrics.widthPixels
            val screenH = resources.displayMetrics.heightPixels
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
            outInsets.touchableRegion.set(0, top, screenW, screenH)
        } else {
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_FRAME
        }
        if (top == 0 && containerH > keyboardHeightPx() * 2) {
            val screenH = resources.displayMetrics.heightPixels
            val fallbackTop = (screenH - keyboardHeightPx()).coerceAtLeast(0)
            outInsets.contentTopInsets = fallbackTop
            outInsets.visibleTopInsets = fallbackTop
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
            outInsets.touchableRegion.set(
                0,
                fallbackTop,
                resources.displayMetrics.widthPixels,
                screenH
            )
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onEvaluateInputViewShown(): Boolean = true

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        applyKeyboardHeight(container ?: inputView)
        flutterEngine.lifecycleChannel.appIsResumed()
        textChannel?.invokeMethod(
            "onStartInput",
            mapOf(
                "hint" to info?.hintText?.toString(),
                "inputType" to (info?.inputType ?: 0),
                "imeAction" to (info?.imeOptions ?: 0)
            )
        )
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        stopCapture()
        textChannel?.invokeMethod("onFinishInput", null)
    }

    override fun onWindowHidden() {
        stopCapture()
        if (::flutterEngine.isInitialized) {
            flutterEngine.lifecycleChannel.appIsInactive()
        }
        super.onWindowHidden()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        if (::flutterEngine.isInitialized) {
            flutterEngine.lifecycleChannel.appIsResumed()
        }
    }

    override fun onDestroy() {
        stopCapture()
        textChannel?.setMethodCallHandler(null)
        audioChannel?.setMethodCallHandler(null)
        textChannel = null
        audioChannel = null
        if (::flutterView.isInitialized) {
            flutterView.detachFromFlutterEngine()
        }
        if (::flutterEngine.isInitialized) {
            flutterEngine.destroy()
        }
        super.onDestroy()
    }

    private fun onTextCall(call: MethodCall, result: MethodChannel.Result) {
        val ic = currentInputConnection
        when (call.method) {
            "commitText" -> {
                ic?.commitText(call.argument<String>("text") ?: "", 1)
                result.success(null)
            }
            "deleteBackward" -> {
                val count = call.argument<Int>("count") ?: 1
                if (Build.VERSION.SDK_INT >= 24) {
                    ic?.deleteSurroundingTextInCodePoints(count, 0)
                } else {
                    ic?.deleteSurroundingText(count, 0)
                }
                result.success(null)
            }
            "performEnter" -> {
                val options = currentInputEditorInfo?.imeOptions ?: 0
                val action = options and EditorInfo.IME_MASK_ACTION
                if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0 ||
                    action == EditorInfo.IME_ACTION_NONE ||
                    action == EditorInfo.IME_ACTION_UNSPECIFIED
                ) {
                    ic?.commitText("\n", 1)
                } else {
                    ic?.performEditorAction(action)
                }
                result.success(null)
            }
            "switchToNextIme" -> {
                result.success(switchToNextInputMethod(false))
            }
            "showImePicker" -> {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
                result.success(null)
            }
            "hideKeyboard" -> {
                requestHideSelf(0)
                result.success(null)
            }
            "getTextBeforeCursor" -> {
                val n = call.argument<Int>("count") ?: 64
                result.success(ic?.getTextBeforeCursor(n, 0)?.toString() ?: "")
            }
            "getTextAfterCursor" -> {
                val n = call.argument<Int>("count") ?: 64
                result.success(ic?.getTextAfterCursor(n, 0)?.toString() ?: "")
            }
            else -> result.notImplemented()
        }
    }

    private fun onAudioCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "hasPermission" -> result.success(hasMicPermission())
            "start" -> result.success(startCapture())
            "stop" -> result.success(stopAndWriteWav() ?: "")
            "cancel" -> {
                stopCapture()
                result.success(null)
            }
            else -> result.notImplemented()
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun startCapture(): Boolean {
        if (isRecording) return true
        if (!hasMicPermission()) return false
        cleanupOldWavs()

        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (minBuf <= 0) {
            Log.e(TAG, "Invalid AudioRecord min buffer: $minBuf")
            return false
        }
        val bufSize = minBuf * 2
        val ar = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AUDIO_FORMAT)
                            .setChannelMask(CHANNEL_CONFIG)
                            .build()
                    )
                    .setBufferSizeInBytes(bufSize)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT,
                    bufSize
                )
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Mic permission revoked", e)
            return false
        }

        if (ar.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord not initialized")
            ar.release()
            return false
        }

        synchronized(pcmLock) { pcmBuffer.reset() }
        audioRecord = ar
        isRecording = true
        try {
            ar.startRecording()
        } catch (e: IllegalStateException) {
            Log.e(TAG, "startRecording failed", e)
            isRecording = false
            ar.release()
            audioRecord = null
            return false
        }

        val startedAt = SystemClock.elapsedRealtime()
        recordThread = Thread({
            val buf = ByteArray(minBuf)
            while (isRecording) {
                if (SystemClock.elapsedRealtime() - startedAt > MAX_RECORD_MS) {
                    mainHandler.post { audioChannel?.invokeMethod("onMaxDuration", null) }
                    break
                }
                val n = try {
                    ar.read(buf, 0, buf.size)
                } catch (_: Exception) {
                    -1
                }
                if (n > 0) {
                    synchronized(pcmLock) { pcmBuffer.write(buf, 0, n) }
                    maybePostLevel(buf, n)
                }
            }
        }, "FlashKeyboardAudio").also { it.start() }
        return true
    }

    private fun maybePostLevel(buf: ByteArray, n: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLevelPost < 50) return
        lastLevelPost = now
        var sum = 0.0
        var samples = 0
        var i = 0
        while (i + 1 < n) {
            val lo = buf[i].toInt() and 0xff
            val hi = buf[i + 1].toInt()
            val v = ((hi shl 8) or lo).toShort().toInt()
            sum += v * v.toDouble()
            samples++
            i += 2
        }
        if (samples == 0) return
        val rms = (sqrt(sum / samples) / 32768.0).coerceIn(0.0, 1.0)
        mainHandler.post { audioChannel?.invokeMethod("onLevel", rms) }
    }

    private fun stopAndWriteWav(): String? {
        val pcm = stopCapture() ?: return null
        if (pcm.size < MIN_RECORD_BYTES) return null
        return try {
            val file = File(cacheDir, "flash_voice_${System.currentTimeMillis()}.wav")
            file.writeBytes(pcmToWav(pcm))
            file.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write wav", e)
            null
        }
    }

    private fun stopCapture(): ByteArray? {
        isRecording = false
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            recordThread?.join(400)
        } catch (_: InterruptedException) {
        }
        recordThread = null
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
        return synchronized(pcmLock) { pcmBuffer.toByteArray() }
    }

    private fun cleanupOldWavs() {
        cacheDir.listFiles { f ->
            f.isFile && f.name.startsWith("flash_voice_") && f.name.endsWith(".wav")
        }?.forEach { it.delete() }
    }

    private fun pcmToWav(pcm: ByteArray): ByteArray {
        val dataSize = pcm.size
        val out = ByteArrayOutputStream(44 + dataSize)
        fun str(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun i32(v: Int) {
            out.write(v and 0xff)
            out.write((v ushr 8) and 0xff)
            out.write((v ushr 16) and 0xff)
            out.write((v ushr 24) and 0xff)
        }
        fun i16(v: Int) {
            out.write(v and 0xff)
            out.write((v ushr 8) and 0xff)
        }
        str("RIFF")
        i32(36 + dataSize)
        str("WAVE")
        str("fmt ")
        i32(16)
        i16(1)
        i16(1)
        i32(SAMPLE_RATE)
        i32(SAMPLE_RATE * 2)
        i16(2)
        i16(16)
        str("data")
        i32(dataSize)
        out.write(pcm)
        return out.toByteArray()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
