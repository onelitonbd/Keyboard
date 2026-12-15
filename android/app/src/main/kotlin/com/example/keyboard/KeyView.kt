package com.example.keyboard

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/**
 * A single keyboard key: a lightly rounded rectangular surface with normal,
 * pressed and active border states. It can show a centered label, an icon, or
 * a small superscript (for number-on-letter keys).
 */
class KeyView(context: Context) : FrameLayout(context) {

    private companion object {
        const val PRESS_SCALE = 0.955f
        const val PRESS_DIVE_DP = 1f
        const val PRESS_MS = 90L
    }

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

    /**
     * Shadow while at rest. A pressed key drops to zero elevation — the "key
     * went down" cue that a borderless surface otherwise has nothing for.
     */
    var keyElevation: Float = 0f
        set(value) {
            field = value
            elevation = if (pressed) 0f else value
        }

    /** Mirrors the framework's press state; kept locally so this file compiles
     *  both against the SDK and against the JVM test stubs. */
    private var pressed = false

    /** highlighted state (shift on, symbol-shift on, recording, return) */
    var active: Boolean = false
        set(value) {
            field = value
            applyBackground()
        }

    // The main label and the superscript are separate TextViews. Keep a
    // reference to the former so shift refreshes never overwrite number hints.
    private var labelView: TextView? = null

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
    }

    private fun applyBackground() {
        val radius = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, cornerRadiusDp, resources.displayMetrics
        )
        normalBg.cornerRadius = radius
        pressedBg.cornerRadius = radius
        normalBg.setColor(keyColors.first)
        pressedBg.setColor(keyColors.second)

        val strokeColor = if (active) activeBorderColor else borderColor
        // Aero: keys carry no outline — depth comes from the fill step plus the
        // view's elevation shadow. A stroke is only drawn if a palette actually
        // asks for one, so an outlined theme stays possible.
        if (strokeColor != Color.TRANSPARENT) {
            val strokeWidth = dp(1)
            normalBg.setStroke(strokeWidth, strokeColor)
            pressedBg.setStroke(strokeWidth, strokeColor)
        } else {
            normalBg.setStroke(0, Color.TRANSPARENT)
            pressedBg.setStroke(0, Color.TRANSPARENT)
        }
    }

    /**
     * The press is not just a colour swap: the key dips 1dp and shrinks a hair,
     * which is most of what makes a soft keyboard feel like it has keys at all.
     */
    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        this.pressed = pressed
        val scale = if (pressed) PRESS_SCALE else 1f
        animate().scaleX(scale).scaleY(scale).setDuration(PRESS_MS).start()
        translationY = if (pressed) PRESS_DIVE_DP * resources.displayMetrics.density else 0f
        elevation = if (pressed) 0f else keyElevation
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** Update only the main label, leaving any superscript untouched. */
    fun updateLabel(newLabel: String) {
        labelView?.text = newLabel
    }

    /** Update text/icon color without rebuilding the whole key. */
    fun updateTextColor(color: Int) {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            when (child) {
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
            lp.topMargin = dp(6)
            lp.rightMargin = dp(7)
            addView(sup, lp)
        }
    }
}
