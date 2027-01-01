package com.dshpocket.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.dshpocket.AppForegroundTracker
import com.dshpocket.MainActivity
import com.dshpocket.agent.core.BackgroundPowerGuide
import com.dshpocket.agent.core.RunDoneText

/** Notices that outlive the service: a task ended, or the phone had frozen it. Progress and approvals stay in [AgentService]. */
internal object RunNotices {
    const val CHAT_SCHEME = "rurea-chat"
    private const val CHANNEL = "rurea-run-done"
    private const val DONE_ID = 4203
    private const val STALL_ID = 4204
    private const val PACK_ID = 4205

    /** Chats with a notice from this process. Empty is the usual case, so coming back to Rurea costs nothing. */
    private val waiting = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    private fun builder(context: Context): Notification.Builder {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 26) return Notification.Builder(context)
        manager(context).createNotificationChannel(NotificationChannel(CHANNEL, uiText("Rurea 任务做完"), NotificationManager.IMPORTANCE_HIGH))
        return Notification.Builder(context, CHANNEL)
    }

    private fun chat(context: Context, threadId: String) = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).setData(Uri.fromParts(CHAT_SCHEME, threadId, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Only for a user who is not looking: with Rurea in front the answer itself is the notice. */
    fun ended(context: Context, threadId: String, completed: Boolean, answer: String) {
        if (AppForegroundTracker.isForeground) return
        runCatching {
            waiting.add(threadId)
            val text = RunDoneText.of(answer).ifEmpty { uiText("点这里打开对话看结果") }
            manager(context).notify(threadId, DONE_ID, builder(context)
                .setSmallIcon(if (completed) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
                .setContentTitle(AgentService.displayName(context) + " · " + uiText(if (completed) "做完了" else "没有做完"))
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(chat(context, threadId))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build())
        }
    }

    /** A call that ends while the user is in another app used to end without a word. */
    fun callEnded(context: Context, threadId: String, reason: String) {
        if (AppForegroundTracker.isForeground || threadId.isEmpty()) return
        runCatching {
            waiting.add(threadId)
            manager(context).notify(threadId, DONE_ID, builder(context).setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(AgentService.displayName(context) + " · " + uiText("通话结束")).setContentText(uiText(reason))
                .setStyle(Notification.BigTextStyle().bigText(uiText(reason)))
                .setContentIntent(chat(context, threadId)).setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build())
        }
    }

    /** The voice pack takes minutes, nobody waits on that page. [problem] null: installed. */
    fun packEnded(context: Context, problem: String?) {
        if (AppForegroundTracker.isForeground) return
        runCatching {
            val text = uiText(problem ?: "离线语音包装好了，不联网也能听写和通话。")
            manager(context).notify(PACK_ID, builder(context).setSmallIcon(if (problem == null) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
                .setContentTitle(AgentService.displayName(context) + " · " + uiText(if (problem == null) "语音包装好了" else "语音包没有装好"))
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true).build())
        }
    }

    /** The user is looking at this chat, or a new task began in it. */
    fun seen(context: Context, threadId: String) {
        waiting.remove(threadId)
        runCatching { manager(context).cancel(threadId, DONE_ID) }
    }

    fun resumed(context: Context) {
        if (waiting.isEmpty()) return
        AgentRuntime.get(context).thread.activeSessionId()?.let { if (it in waiting) seen(context, it) }
    }

    fun stalled(context: Context, ms: Long) {
        runCatching {
            val text = uiText("系统在后台把 Rurea 停了约 ${BackgroundPowerGuide.minutes(ms)} 分钟，任务现在接着做。点这里允许后台耗电，以后就不会停。")
            manager(context).notify(STALL_ID, builder(context).setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(AgentService.displayName(context) + " · " + uiText("刚才被系统停住了"))
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(context, 1, powerPage(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true).build())
        }
    }

    /**
     * vivo keeps the deciding switch on a page of its own. Only system apps may open that page by its name; the public
     * battery action leads there too. Elsewhere the switch is part of the app details.
     */
    fun powerPage(context: Context): Intent = (if (BackgroundPowerGuide.isVivo(Build.MANUFACTURER, Build.BRAND)) Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
