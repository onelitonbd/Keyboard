package com.example.keyboard

/** Identifies async work belonging to one editor and one request. */
internal data class AsyncStamp(val editorSession: Long, val revision: Long) {
    fun isCurrent(session: Long, currentRevision: Long, alive: Boolean, allowed: Boolean): Boolean =
        alive && allowed && editorSession == session && revision == currentRevision
}
