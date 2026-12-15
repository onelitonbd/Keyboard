package android.util

class DisplayMetrics {
    val density = 1f
}

object TypedValue {
    const val COMPLEX_UNIT_DIP = 1
    fun applyDimension(unit: Int, value: Float, metrics: DisplayMetrics): Float =
        value * metrics.density
}
