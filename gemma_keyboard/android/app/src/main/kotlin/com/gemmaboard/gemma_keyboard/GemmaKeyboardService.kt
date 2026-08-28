package com.gemmaboard.gemma_keyboard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterView
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor
import io.flutter.plugin.common.MethodChannel
import io.flutter.FlutterInjector

/**
 * GemmaKeyboardService
 *
 * A custom Android InputMethodService that renders its UI with a Flutter engine
 * embedded inside a FlutterView. Communication with the Flutter side is done via
 * a MethodChannel ("gemma_keyboard/text") for text actions and a separate
 * "gemma_keyboard/audio" channel for streaming raw 16 kHz mono PCM audio
 * chunks captured from the microphone.
 *
 * The audio path is owned here because the Flutter engine running inside an
 * InputMethodService does not always have reliable access to AudioRecord from
 * the Dart side; the native side streams chunks in for stability.
 */
class GemmaKeyboardService : InputMethodService() {

    companion object {
        private const val TAG = "GemmaKeyboardService"
        const val TEXT_CHANNEL = "gemma_keyboard/text"
        const val AUDIO_CHANNEL = "gemma_keyboard/audio"
        const val MODE_CHANNEL = "gemma_keyboard/mode"
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val KEYBOARD_HEIGHT_DP = 280
    }

    private lateinit var flutterEngine: FlutterEngine
    private lateinit var flutterView: FlutterView
    private var container: FrameLayout? = null
    private var textChannel: MethodChannel? = null
    private var audioChannel: MethodChannel? = null

    private var audioRecord: AudioRecord? = null
    @Volatile private var isRecording = false
    private var recordThread: Thread? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        window.window?.setBackgroundDrawableResource(android.R.color.transparent)

        // Build a Flutter engine dedicated to the keyboard. We run the
        // standard `main` entrypoint (the same one the host app uses)
        // and have the Dart side ask the [MODE_CHANNEL] which widget tree
        // to render. This avoids the need for a second Dart entrypoint
        // (which the AOT tree-shaker would otherwise eliminate) and lets
        // us reuse the host app's code and assets.
        flutterEngine = FlutterEngine(this)
        // Register the mode channel so the Dart side knows it is running
        // inside the IME service.
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, MODE_CHANNEL)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "get" -> result.success("ime")
                    else -> result.notImplemented()
                }
            }
        flutterEngine.dartExecutor.executeDartEntrypoint(
            DartExecutor.DartEntrypoint(
                FlutterInjector.instance().flutterLoader().findAppBundlePath(),
                "main"
            )
        )
    }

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
        // MATCH_PARENT x WRAP_CONTENT. Restore the exact height so
        // WRAP_CONTENT does not expand to the full screen.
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
            .apply { setMethodCallHandler(::onTextMethodCall) }

        audioChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, AUDIO_CHANNEL)
            .apply { setMethodCallHandler(::onAudioMethodCall) }
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val loc = IntArray(2)
        container?.getLocationInWindow(loc)
        val topInWindow = loc[1]
        val containerH = container?.height ?: 0
        // WRAP_CONTENT window sits at the bottom -> top is 0 and the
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

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        applyKeyboardHeight(container)
        textChannel?.invokeMethod("onStartInput", mapOf(
            "hint" to editorInfo?.hintText?.toString(),
            "inputType" to (editorInfo?.inputType ?: 0)
        ))
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        textChannel?.invokeMethod("onFinishInput", null)
    }

    override fun onDestroy() {
        stopAudioCapture()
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

    // ---------- Text MethodChannel ----------

    private fun onTextMethodCall(call: io.flutter.plugin.common.MethodCall, result: MethodChannel.Result) {
        val ic: InputConnection? = currentInputConnection
        when (call.method) {
            "commitText" -> {
                val text = call.argument<String>("text") ?: ""
                ic?.commitText(text, 1)
                result.success(null)
            }
            "deleteBackward" -> {
                val count = call.argument<Int>("count") ?: 1
                ic?.deleteSurroundingText(count, 0)
                result.success(null)
            }
            "performEnter" -> {
                ic?.performEditorAction(EditorInfo.IME_ACTION_UNSPECIFIED)
                result.success(null)
            }
            "switchToNextIme" -> {
                val ok = switchToNextInputMethod(false)
                result.success(ok)
            }
            "hideKeyboard" -> {
                requestHideSelf(0)
                result.success(null)
            }
            "getTextBeforeCursor" -> {
                val n = call.argument<Int>("count") ?: 64
                val s = ic?.getTextBeforeCursor(n, 0)?.toString() ?: ""
                result.success(s)
            }
            "getTextAfterCursor" -> {
                val n = call.argument<Int>("count") ?: 64
                val s = ic?.getTextAfterCursor(n, 0)?.toString() ?: ""
                result.success(s)
            }
            else -> result.notImplemented()
        }
    }

    // ---------- Audio MethodChannel ----------

    private fun onAudioMethodCall(call: io.flutter.plugin.common.MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "hasPermission" -> result.success(hasMicPermission())
            "requestPermission" -> {
                // IME services cannot start a permission activity directly. The
                // settings activity handles the request; from here we just report
                // the current state.
                result.success(hasMicPermission())
            }
            "start" -> {
                val started = startAudioCapture()
                result.success(started)
            }
            "stop" -> {
                stopAudioCapture()
                result.success(null)
            }
            else -> result.notImplemented()
        }
    }

    private fun hasMicPermission(): Boolean = ContextCompat.checkSelfPermission(
        this, Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    private fun startAudioCapture(): Boolean {
        if (isRecording) return true
        if (!hasMicPermission()) return false

        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (minBuf <= 0) {
            Log.e(TAG, "Invalid AudioRecord min buffer: $minBuf")
            return false
        }
        val bufSize = minBuf * 2

        val ar = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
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
                AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT, bufSize)
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Mic permission revoked at runtime", e)
            return false
        }

        if (ar.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord not initialized")
            ar.release()
            return false
        }
        audioRecord = ar
        isRecording = true
        try { ar.startRecording() } catch (e: IllegalStateException) {
            Log.e(TAG, "startRecording failed", e)
            return false
        }

        recordThread = Thread({
            val buf = ShortArray(minBuf)
            while (isRecording) {
                val n = try { ar.read(buf, 0, buf.size) } catch (e: Exception) { -1 }
                if (n > 0) {
                    // Convert short PCM to little-endian byte buffer for the wire.
                    val bytes = ByteArray(n * 2)
                    for (i in 0 until n) {
                        val v = buf[i].toInt()
                        bytes[i * 2] = (v and 0xff).toByte()
                        bytes[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
                    }
                    // Hop to main thread to send to Flutter.
                    mainHandler.post {
                        audioChannel?.invokeMethod("onAudioChunk", bytes)
                    }
                }
            }
        }, "GemmaKeyboardAudio").also { it.start() }
        return true
    }

    private fun stopAudioCapture() {
        isRecording = false
        try { recordThread?.join(200) } catch (_: InterruptedException) {}
        recordThread = null
        try {
            audioRecord?.stop()
        } catch (_: IllegalStateException) {}
        audioRecord?.release()
        audioRecord = null
    }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()
}
