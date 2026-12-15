package android.content

import android.content.res.Resources

/** Minimal JVM stand-in, used only by the KeyView regression tests. */
open class Context {
    val resources = Resources()
}
