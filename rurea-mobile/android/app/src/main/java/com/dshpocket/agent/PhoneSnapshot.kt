package com.dshpocket.agent

import android.graphics.Rect
import android.view.Display
import com.dshpocket.agent.core.ChatHeaderContactExtractor
import com.dshpocket.agent.core.ScreenSensitivity

data class PhoneElement(
    val id: String,
    val text: String,
    val description: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val enabled: Boolean,
    val isPassword: Boolean,
    val bounds: Rect,
    val hintText: String = "",
    val resourceId: String = "",
    val textIsHint: Boolean = false,
    val browsingContent: Boolean = false,
    val paymentTarget: Boolean = false,
    val actionablePayment: Boolean = false,
    /** R27.13 stable address, w<windowId>/<childIndex>/... so a node keeps its identity across reads. */
    val path: String = "",
    val focused: Boolean = false,
    val uniqueId: String? = null,
    val chatRegion: ChatHeaderContactExtractor.Region = ChatHeaderContactExtractor.Region.UNKNOWN,
    val heading: Boolean = false,
    /** On the bar a browser puts above the keyboard. Its buttons are not part of the page. */
    val fillBar: Boolean = false,
) {
    val masked get() = ScreenSensitivity.MASK in listOf(text, description, hintText)
}

data class PhoneSnapshot(
    val screenId: Int,
    val packageName: String?,
    val elements: List<PhoneElement>,
    val sensitive: Boolean,
    val sensitiveReason: String?,
    val locked: Boolean,
    val truncated: Boolean,
    val error: String?,
    val displayId: Int = Display.DEFAULT_DISPLAY,
    val explorePageKey: String? = null,
    val windowId: Int = -1,
    val pixelsVerified: Boolean = false,
)
