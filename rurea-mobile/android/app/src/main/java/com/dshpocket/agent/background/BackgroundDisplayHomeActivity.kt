package com.dshpocket.agent.background

import com.dshpocket.agent.UiPreferences
import com.dshpocket.agent.uiText
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import com.dshpocket.agent.core.BackgroundDisplayHomePolicy
import java.lang.ref.WeakReference

/**
 * Isolated standby desktop rendered on the background virtual display. System
 * CATEGORY_SECONDARY_HOME launchers cannot be used: see [BackgroundDisplayHomePolicy].
 *
 * Isolation guarantees:
 * - Own taskAffinity + excludeFromRecents so it never touches MainActivity.
 * - Own process: opening an activity on another display moves the default display
 *   of its whole process there, and the app's overlays and toasts would follow.
 * - Immediately finishes if ever started on DEFAULT_DISPLAY (displayId <= 0).
 * - Displays zero private/user data; only clock, date, and standby status.
 */
class BackgroundDisplayHomeActivity : Activity() {
    private companion object {
        var shown: WeakReference<BackgroundDisplayHomeActivity>? = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BackgroundDisplayHomePolicy.shouldFinishStandbyHome(currentDisplayId())) {
            finish()
            return
        }
        // Each Home opens a new desktop in front, so the one left behind goes.
        shown?.get()?.takeIf { it !== this }?.finishAndRemoveTask()
        shown = WeakReference(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        setContentView(buildHomeView())
    }

    override fun onResume() {
        super.onResume()
        if (BackgroundDisplayHomePolicy.shouldFinishStandbyHome(currentDisplayId())) {
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Behave like a desktop: Back on Home stays on Home rather than leaving
        // the virtual display with no window.
    }

    private fun currentDisplayId(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display?.displayId ?: Display.DEFAULT_DISPLAY
    } else {
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay?.displayId ?: Display.DEFAULT_DISPLAY
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics,
    ).toInt()

    private fun buildHomeView(): View {
        val nightMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val bgColors = if (nightMode) {
            intArrayOf(Color.parseColor("#0F172A"), Color.parseColor("#17253B"), Color.parseColor("#0B1120"))
        } else {
            intArrayOf(Color.parseColor("#E8F0FB"), Color.parseColor("#F1F5FA"), Color.parseColor("#F8F6F1"))
        }
        val primaryText = if (nightMode) Color.parseColor("#F8FAFC") else Color.parseColor("#0F172A")
        val secondaryText = if (nightMode) Color.parseColor("#B8C7DD") else Color.parseColor("#475569")
        val pillFill = if (nightMode) Color.parseColor("#24FFFFFF") else Color.parseColor("#B8FFFFFF")
        val pillStroke = if (nightMode) Color.parseColor("#33FFFFFF") else Color.parseColor("#220F172A")
        val dockBarColor = if (nightMode) Color.parseColor("#55F8FAFC") else Color.parseColor("#330F172A")

        val root = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, bgColors)
            contentDescription = uiText("后台副屏桌面")
        }

        val centerColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(120), dp(28), dp(64))
        }

        val clock = TextClock(this).apply {
            format24Hour = "HH:mm"
            format12Hour = "HH:mm"
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 68f)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        centerColumn.addView(clock)

        val dateClock = TextClock(this).apply {
            textLocale = UiPreferences.locale
            val pattern = android.text.format.DateFormat.getBestDateTimePattern(UiPreferences.locale, "MMMMdEEEE")
            format24Hour = pattern
            format12Hour = pattern
            setTextColor(secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(6)
            }
            layoutParams = params
        }
        centerColumn.addView(dateClock)

        val badge = TextView(this).apply {
            text = uiText("后台副屏 · 桌面")
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(pillFill)
                setStroke(dp(1), pillStroke)
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(32)
            }
            layoutParams = params
        }
        centerColumn.addView(badge)

        val caption = TextView(this).apply {
            text = uiText("已就绪，执行任务时将自动打开目标应用")
            setTextColor(secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(12)
            }
            layoutParams = params
        }
        centerColumn.addView(caption)

        root.addView(
            centerColumn,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ),
        )

        val homeIndicator = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(dockBarColor)
            }
        }
        root.addView(
            homeIndicator,
            FrameLayout.LayoutParams(dp(120), dp(4), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(18)
            },
        )
        return root
    }
}
