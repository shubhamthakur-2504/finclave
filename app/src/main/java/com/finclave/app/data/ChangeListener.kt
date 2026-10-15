package com.finclave.app.data

/**
 * Told after any write that could change what's shown outside the app (home-screen widgets).
 * In-app screens don't need it: they observe Room directly.
 */
fun interface ChangeListener {
    fun onDataChanged()
}
