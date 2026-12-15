package android.widget

import android.content.Context
import android.graphics.Typeface
import android.view.View

open class FrameLayout(context: Context) : View(context) {
    private val children = mutableListOf<View>()
    val childCount: Int get() = children.size
    fun getChildAt(index: Int): View = children[index]
    fun addView(child: View, params: LayoutParams) { children.add(child) }
    fun removeAllViews() = children.clear()

    class LayoutParams(width: Int, height: Int, gravity: Int) {
        var topMargin = 0
        var rightMargin = 0

        companion object {
            const val WRAP_CONTENT = -2
        }
    }
}

class TextView(context: Context) : View(context) {
    var text: CharSequence = ""
    var textSize = 0f
    var typeface: Typeface? = null
    var gravity = 0
    var includeFontPadding = true
    var maxLines = Int.MAX_VALUE
    fun setTextColor(color: Int) = Unit
}

class ImageView(context: Context) : View(context) {
    enum class ScaleType { FIT_CENTER }
    var scaleType = ScaleType.FIT_CENTER
    fun setImageResource(resource: Int) = Unit
    fun setColorFilter(color: Int) = Unit
}
