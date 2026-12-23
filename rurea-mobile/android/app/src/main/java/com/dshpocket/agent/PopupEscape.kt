package com.dshpocket.agent

import android.content.Context
import android.os.Build
import android.view.KeyEvent
import android.view.View
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext

/**
 * Newer Android closes a pop-up by itself as soon as Esc goes down on a real keyboard. The page never
 * hears of it, believes the pop-up is still open, and every later pop-up waits for it. Placed inside a
 * pop-up, this takes the key and does what the back key does instead.
 */
class PopupEscapeView(context: Context) : View(context) {
    init {
        if (Build.VERSION.SDK_INT >= 28) addOnUnhandledKeyEventListener { _, event -> onKey(event) }
    }

    private fun onKey(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_ESCAPE) return false
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            findViewTreeOnBackPressedDispatcherOwner()?.onBackPressedDispatcher?.onBackPressed()
        }
        return true
    }
}

class PopupEscapeViewManager : SimpleViewManager<PopupEscapeView>() {
    override fun getName() = "RureaPopupEscape"

    override fun createViewInstance(context: ThemedReactContext) = PopupEscapeView(context)
}
