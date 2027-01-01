package com.dshpocket.agent

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import java.lang.ref.WeakReference

/** A run owns its power lease. A visible activity owns its window flag. */
internal object RunWindowPower {
    private val main = Handler(Looper.getMainLooper())
    private val active = linkedSetOf<String>()
    private var visible = WeakReference<Activity>(null)
    private var listener: ((Set<String>) -> Unit)? = null
    fun running(id: String) { synchronized(active) { active.add(id) }; main.post { refresh() } }
    fun finished(id: String) { synchronized(active) { active.remove(id) }; main.post { refresh() } }
    fun observe(callback: ((Set<String>) -> Unit)?) { listener = callback; refresh() }
    fun resume(activity: Activity) { visible = WeakReference(activity); refresh() }
    fun pause(activity: Activity) {
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (visible.get() === activity) visible.clear()
    }
    private fun prefs(context: Context) = context.getSharedPreferences("run-power", Context.MODE_PRIVATE)
    fun enabled(context: Context) = prefs(context).getBoolean("keepScreenOn", false)
    fun setEnabled(context: Context, enabled: Boolean) {
        check(prefs(context).edit().putBoolean("keepScreenOn", enabled).commit())
        main.post { refresh() }
    }
    /** What was last measured behind a locked screen: null until a task has run there long enough. */
    fun saveBackground(context: Context, finding: com.dshpocket.agent.core.StallWatch.Finding) {
        val stalled = (finding as? com.dshpocket.agent.core.StallWatch.Finding.Stalled)?.ms ?: 0L
        prefs(context).edit().putLong("backgroundAt", System.currentTimeMillis()).putLong("backgroundStalledMs", stalled).apply()
    }
    fun background(context: Context): org.json.JSONObject = org.json.JSONObject()
        .put("vivo", com.dshpocket.agent.core.BackgroundPowerGuide.isVivo(android.os.Build.MANUFACTURER, android.os.Build.BRAND))
        .put("at", prefs(context).getLong("backgroundAt", 0L)).put("stalledMs", prefs(context).getLong("backgroundStalledMs", 0L))
    private fun refresh() {
        val ids = synchronized(active) { active.toSet() }
        listener?.invoke(ids)
        visible.get()?.let { activity ->
            val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            if (ids.isNotEmpty() && enabled(activity)) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
        }
    }
}
