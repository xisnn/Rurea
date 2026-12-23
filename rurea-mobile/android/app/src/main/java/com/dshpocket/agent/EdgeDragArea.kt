package com.dshpocket.agent

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.View
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext

/**
 * Invisible patch under something that sits on the screen edge and can be dragged sideways. Without it
 * the system takes such a drag for its back swipe, which on the chat page leaves the app.
 */
class EdgeDragAreaView(context: Context) : View(context) {
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = listOf(Rect(0, 0, right - left, bottom - top))
    }
}

class EdgeDragAreaViewManager : SimpleViewManager<EdgeDragAreaView>() {
    override fun getName() = "RureaEdgeDragArea"

    override fun createViewInstance(context: ThemedReactContext) = EdgeDragAreaView(context)
}
