package android.graphics

object Color {
    const val TRANSPARENT = 0
}

class Typeface {
    companion object {
        val SANS_SERIF = Typeface()
        const val NORMAL = 0
        const val BOLD = 1
        fun create(family: Typeface, style: Int): Typeface = family
    }
}
