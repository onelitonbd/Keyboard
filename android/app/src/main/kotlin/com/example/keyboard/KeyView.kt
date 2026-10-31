package com.example.keyboard

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/**
 * A single keyboard key: a lightly rounded rectangular surface with normal,
 * pressed and active border states. It can show a centered label, an icon, or
 * a small superscript (for number-on-letter keys).
 *
 * ## Why the touch handling is hand-rolled
 *
 * A keyboard cannot use `setOnClickListener`, because it loses keys exactly
 * when typing gets fast:
 *
 *  - **touch slop**: `View` cancels the click as soon as the finger moves
 *    more than a few dp between down and up. A fast thumb always slides a
 *    little, so letters silently disappeared. Here a key fires while the
 *    finger is anywhere inside the key (plus a forgiving margin), however far
 *    it moved in between.
 *  - **two thumbs**: when both thumbs type at once, the second finger arrives
 *    at this view as `ACTION_POINTER_DOWN`, which the default handling
 *    ignores — the first letter of the second hand was always lost. Every
 *    pointer is tracked separately here and fires its own key.
 *  - **long press**: implemented per pointer, so slide-a-bit still types,
 *    and holding still triggers the long-press action (number superscript,
 *    shift lock, backspace repeat).
 */
class KeyView(context: Context) : FrameLayout(context) {

    /** Invoked for every completed tap (see the class comment). */
    var onTap: (() -> Unit)? = null

    /** Invoked when the last finger leaves this key (down, up or cancel). */
    var onRelease: (() -> Unit)? = null

    /** The main label view, kept so Shift can re-label in place. */
    private var labelView: TextView? = null

    /** normal color to pressed color (use 0-alpha normal for flat/toolbar keys) */
    var keyColors: Pair<Int, Int> = (Color.TRANSPARENT to Color.TRANSPARENT)
        set(value) {
            field = value
            applyBackground()
        }

    var borderColor: Int = Color.TRANSPARENT
        set(value) {
            field = value
            applyBackground()
        }

    var activeBorderColor: Int = Color.TRANSPARENT
        set(value) {
            field = value
            applyBackground()
        }

    var cornerRadiusDp: Float = 6f
        set(value) {
            field = value
            applyBackground()
        }

    /** highlighted state (shift on, symbol-shift on, recording, return) */
    var active: Boolean = false
        set(value) {
            field = value
            applyBackground()
        }

    private val normalBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
    }

    private val pressedBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
    }

    private val stateBg = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), pressedBg)
        addState(intArrayOf(), normalBg)
    }

    init {
        background = stateBg
        isClickable = true
    }

    // region Touch: forgiving, multi-touch, per-pointer long press

    private class Pointer(val downX: Float, val downY: Float) {
        var longFired = false
    }

    private val pointers = HashMap<Int, Pointer>()
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private val longPressActions = HashMap<Int, Runnable>()

    /**
     * A finger may slide this far outside the key and the tap still counts.
     * 30% of the shorter side: generous enough that a fast thumb never loses
     * a letter, small enough that it cannot steal a neighbour's tap (keys are
     * separated by gutters and neighbours' centres are further than this).
     */
    private val tapMarginPx: Float
        get() = minOf(width, height) * 0.30f

    private fun inside(x: Float, y: Float): Boolean {
        val m = tapMarginPx
        return x >= -m && y >= -m && x <= width + m && y <= height + m
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                pointers[id] = Pointer(event.getX(index), event.getY(index))
                isPressed = true
                if (isLongClickable) {
                    val action = Runnable {
                        val p = pointers[id] ?: return@Runnable
                        if (p.longFired) return@Runnable
                        p.longFired = true
                        performLongClick()
                        isPressed = pointers.values.any { !it.longFired }
                    }
                    longPressActions[id] = action
                    postDelayed(action, longPressTimeout)
                }
                // Keep this view in the gesture even if a parent is scrollable.
                parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_MOVE -> {
                var stillPressed = false
                for (i in 0 until event.pointerCount) {
                    val p = pointers[event.getPointerId(i)] ?: continue
                    if (!p.longFired && inside(event.getX(i), event.getY(i))) stillPressed = true
                }
                isPressed = stillPressed
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                longPressActions.remove(id)?.let { removeCallbacks(it) }
                val p = pointers.remove(id)
                val qualifies = p != null && !p.longFired &&
                    inside(event.getX(index), event.getY(index))
                if (qualifies) performClick()
                isPressed = pointers.values.any { !it.longFired }
                if (pointers.isEmpty()) onRelease?.invoke()
            }

            MotionEvent.ACTION_CANCEL -> {
                for (action in longPressActions.values) removeCallbacks(action)
                longPressActions.clear()
                pointers.clear()
                isPressed = false
                onRelease?.invoke()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        onTap?.invoke()
        return true
    }

    // endregion

    private fun applyBackground() {
        val radius = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, cornerRadiusDp, resources.displayMetrics
        )
        normalBg.cornerRadius = radius
        pressedBg.cornerRadius = radius
        normalBg.setColor(keyColors.first)
        pressedBg.setColor(keyColors.second)

        val strokeColor = if (active) activeBorderColor else borderColor
        val strokeWidth = dp(1)
        normalBg.setStroke(strokeWidth, strokeColor)
        pressedBg.setStroke(strokeWidth, strokeColor)

        // Re-apply so a changed `active`/colour is picked up by the state list.
        background = stateBg
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * Re-labels a key that already shows text (used by Shift: the letter
     * labels flip in place, so the key under the user's next thumb is never
     * detached — rebuilding the grid mid-burst is what swallowed fast taps).
     */
    fun setLabel(label: String) {
        labelView?.text = label
    }

    /** Update text and icon colour in place (no view rebuild). */
    fun updateTextColor(color: Int) {
        for (i in 0 until childCount) {
            when (val child = getChildAt(i)) {
                is TextView -> child.setTextColor(color)
                is ImageView -> child.setColorFilter(color)
            }
        }
    }

    fun setContent(
        label: String = "",
        sp: Float = 20f,
        bold: Boolean = false,
        superScript: String? = null,
        iconRes: Int = 0,
        iconDp: Int = 22,
        labelColor: Int,
        superColor: Int
    ) {
        removeAllViews()
        labelView = null
        if (iconRes != 0) {
            val img = ImageView(getContext()).apply {
                setImageResource(iconRes)
                setColorFilter(labelColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            addView(img, LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER))
        } else if (label.isNotEmpty()) {
            val tv = TextView(getContext()).apply {
                text = label
                textSize = sp
                typeface = Typeface.create(
                    Typeface.SANS_SERIF,
                    if (bold) Typeface.BOLD else Typeface.NORMAL
                )
                setTextColor(labelColor)
                gravity = Gravity.CENTER
                includeFontPadding = false
                maxLines = 1
            }
            labelView = tv
            addView(
                tv,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
        }
        if (superScript != null) {
            val sup = TextView(getContext()).apply {
                text = superScript
                textSize = 10f
                setTextColor(superColor)
                gravity = Gravity.CENTER
                maxLines = 1
                includeFontPadding = false
            }
            val lp = LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            )
            lp.topMargin = dp(4)
            lp.rightMargin = dp(5)
            addView(sup, lp)
        }
    }
}
