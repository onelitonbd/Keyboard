package android.view

import android.content.Context
import android.graphics.drawable.StateListDrawable

open class View(private val context: Context) {
    val resources get() = context.resources
    var background: StateListDrawable? = null
    var translationY = 0f
    var elevation = 0f
    fun getContext(): Context = context
    open fun setPressed(pressed: Boolean) = Unit
    fun animate(): ViewPropertyAnimator = ViewPropertyAnimator()
}

/** Stand-in for the chained animator: records nothing, just has to compile. */
class ViewPropertyAnimator {
    fun scaleX(value: Float) = this
    fun scaleY(value: Float) = this
    fun setDuration(ms: Long) = this
    fun start() = Unit
}

object Gravity {
    const val CENTER = 17
    const val TOP = 48
    const val END = 0x00800005
}
