package com.dshpocket.agent

import android.content.Context
import android.os.Build
import android.view.View
import android.view.WindowInsets
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext

/**
 * From Android 15 on a window always reaches the bottom of the screen and "adjustResize" no longer
 * makes it shorter, so the keyboard would cover every text field in the lower half. Take the keyboard
 * off the page once per window, the way the system does it on older versions.
 */
object KeyboardRoom {
    fun keepIn(page: View) {
        if (Build.VERSION.SDK_INT < 35) return
        page.setOnApplyWindowInsetsListener { _, insets ->
            val keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
            if (page.paddingBottom != keyboard) page.setPadding(0, 0, 0, keyboard)
            insets
        }
        page.requestApplyInsets()
    }
}

/** Placed inside a pop-up, which has a window of its own that no activity code can reach. */
class KeyboardRoomView(context: Context) : View(context) {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        rootView.findViewById<View>(android.R.id.content)?.let(KeyboardRoom::keepIn)
    }
}

class KeyboardRoomViewManager : SimpleViewManager<KeyboardRoomView>() {
    override fun getName() = "RureaKeyboardRoom"

    override fun createViewInstance(context: ThemedReactContext) = KeyboardRoomView(context)
}
