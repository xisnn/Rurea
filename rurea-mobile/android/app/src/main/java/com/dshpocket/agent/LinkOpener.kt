package com.dshpocket.agent

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.view.Display
import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.agent.background.appLabelForPackage
import com.dshpocket.agent.background.appsInUse
import com.dshpocket.agent.core.AppAccessPolicy
import com.dshpocket.agent.core.AppCatalog
import com.dshpocket.agent.core.LinkOpening
import com.dshpocket.agent.core.ToolOutput
import com.dshpocket.agent.core.ToolStatus

/** Opens a link on the screen the run works on, so that work in the background never takes over the user's screen. */
internal object LinkOpener {
    private const val SEEN_WITHIN_MS = 3_000L

    /** [url] has passed LocalActionUrlPolicy. */
    fun open(context: Context, url: String, displayId: Int = PhoneBridge.runDisplayId()): ToolOutput {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (displayId == Display.DEFAULT_DISPLAY) {
            context.startActivity(intent)
            return ToolOutput(ToolStatus.OK, "已请求系统在手机主屏打开链接：$url")
        }
        if (displayId < 0) return failed("BACKGROUND_DISPLAY_LOST")
        if (PhoneBridge.isDeviceLocked(context)) return failed("SCREEN_LOCKED: unlock the phone first")
        val controller = BackgroundDisplayController.get(context)
        val handler = when (val choice = choose(context, controller, intent)) {
            is LinkOpening.Choice.Open -> choice.handler
            is LinkOpening.Choice.Refused -> return ToolOutput(
                if (choice.code.startsWith("LINK_")) ToolStatus.ERROR else ToolStatus.DENIED, choice.code)
        }
        val result = controller.openLink("${handler.packageName}/${handler.activity}", url, displayId)
        if (result != "OK") return failed(result)
        val end = SystemClock.elapsedRealtime() + SEEN_WITHIN_MS
        var front: String?
        do {
            SystemClock.sleep(200)
            if (PhoneBridge.isCancelled()) return failed("CANCELLED")
            if (PhoneBridge.runDisplayId() != displayId) return failed("BACKGROUND_DISPLAY_LOST")
            front = controller.topTaskId(displayId).takeIf { it > 0 }?.let(controller::packageOfTask)
        } while (front != handler.packageName && SystemClock.elapsedRealtime() < end)
        return LinkOpening.receipt(url, handler.packageName, controller.appLabelForPackage(handler.packageName).orEmpty(), front)
    }

    @Suppress("DEPRECATION")
    private fun choose(context: Context, controller: BackgroundDisplayController, intent: Intent): LinkOpening.Choice {
        fun handler(info: ActivityInfo?) = info?.takeIf { it.exported && it.enabled }?.let { LinkOpening.Handler(it.packageName, it.name) }
        val manager = context.packageManager
        val able = manager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).mapNotNull { handler(it.activityInfo) }
        val default = handler(manager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo)
        val blocked = AgentSettingsStore(context).blockedPackages()
        val inUse = controller.appsInUse()
        return LinkOpening.choose(default, able) { target ->
            when {
                AppCatalog.isPaymentRestricted(target) -> "PAYMENT_HARD_DENIED: payment or banking action is hard-denied"
                target in blocked -> AppAccessPolicy.blockedMessage(target)
                PhoneBridge.isSensitivePackage(target) || target == context.packageName -> "SENSITIVE_PACKAGE: $target"
                target in inUse -> LinkOpening.inUse(controller.appLabelForPackage(target).orEmpty())
                else -> null
            }
        }
    }

    private fun failed(code: String) = ToolOutput(ToolStatus.ERROR, code)
}
