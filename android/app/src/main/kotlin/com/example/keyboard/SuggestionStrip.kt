package com.example.keyboard

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The suggestion strip above the keys (Gboard-style).
 *
 * Always present at a fixed height — even when it has nothing to show — so
 * the keyboard never changes height while you type (a jumping keyboard forces
 * the app below to re-lay-out, which is exactly the kind of hitch that makes
 * typing feel slow).
 *
 * Every cell is one suggestion; tapping it swaps the word being typed for the
 * suggestion and adds a space, so one tap replaces the rest of the word.
 */
class SuggestionStrip(context: Context) : LinearLayout(context) {

    private val cells = ArrayList<TextView>()

    /** Called with the chosen word. */
    var onPick: ((String) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    /** Builds [count] reusable cells once, so updates never allocate views. */
    fun prepare(count: Int, heightPx: Int) {
        if (cells.size == count) return
        removeAllViews()
        cells.clear()
        for (i in 0 until count) {
            val cell = TextView(getContext()).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                textSize = 15f
                includeFontPadding = false
                layoutParams = LayoutParams(0, heightPx, 1f)
                setOnClickListener {
                    val word = text?.toString().orEmpty()
                    if (word.isNotEmpty()) onPick?.invoke(word)
                }
            }
            cells.add(cell)
            addView(cell)
        }
    }

    /**
     * Shows [suggestions] (0–3 words). Empty cells hide themselves so the
     * visible suggestions keep an even spread across the strip.
     */
    fun render(suggestions: List<String>, textColor: Int) {
        if (cells.isEmpty()) return
        for (i in cells.indices) {
            val cell = cells[i]
            val word = suggestions.getOrNull(i)
            if (word == null) {
                cell.text = ""
                cell.visibility = View.INVISIBLE
            } else {
                cell.text = word
                cell.setTextColor(textColor)
                cell.visibility = View.VISIBLE
            }
        }
    }
}
