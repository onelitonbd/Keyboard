package android.graphics.drawable

class GradientDrawable {
    var shape: Int = 0
    var cornerRadius: Float = 0f
    fun setColor(color: Int) = Unit
    fun setStroke(width: Int, color: Int) = Unit

    companion object {
        const val RECTANGLE = 0
    }
}

class StateListDrawable {
    fun addState(state: IntArray, drawable: GradientDrawable) = Unit
}
