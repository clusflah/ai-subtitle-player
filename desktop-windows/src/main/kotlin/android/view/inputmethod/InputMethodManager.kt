package android.view.inputmethod

import android.view.View

class InputMethodManager {
    fun showSoftInput(view: View, flags: Int): Boolean = false

    companion object {
        const val SHOW_IMPLICIT = 1
    }
}
