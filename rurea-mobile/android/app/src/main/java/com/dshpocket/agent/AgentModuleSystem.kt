package com.dshpocket.agent

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import com.facebook.react.bridge.Promise
import com.dshpocket.agent.background.BackgroundPairingSettings
import org.json.JSONObject

/** System pages, the overlay and what apps may be used for. */
internal class AgentModuleSystem(host: AgentModule) : AgentModulePart(host) {
    fun isDefaultAssistant(promise: Promise) {
        try {
            val component = ComponentName(react, RureaAssistantService::class.java)
            val selected = android.service.voice.VoiceInteractionService.isActiveService(react, component) ||
                if (Build.VERSION.SDK_INT >= 29) {
                    react.getSystemService(android.app.role.RoleManager::class.java)?.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT) == true
                } else {
                    Settings.Secure.getString(react.contentResolver, "assistant")?.let(ComponentName::unflattenFromString)?.packageName == react.packageName
                }
            promise.resolve(selected)
        } catch (e: Exception) { fail(promise, e) }
    }

    fun openAssistantSettings(promise: Promise) {
        try {
            // Android RoleManager.createRequestRoleIntent 必须走 startActivityForResult；
            // 在小米 HyperOS 上直接 startActivity 会静默吞掉点击导致页面无响应。
            // 改按可靠优先级校验 resolveActivity 后直接打开系统默认数字助理设置页。
            val candidates = listOf(
                Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", react.packageName, null),
                ),
            )
            val host = react.currentActivity
            val pm = react.packageManager
            val opened = candidates.any { candidate ->
                if (candidate.resolveActivity(pm) == null) return@any false
                runCatching {
                    if (host != null) host.startActivity(candidate)
                    else react.startActivity(candidate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
            }
            check(opened) { "无法打开默认数字助理设置" }
            promise.resolve(null)
        } catch (e: Exception) { fail(promise, e) }
    }

    fun setFloatingCapsule(enabled: Boolean, promise: Promise) {
        packageExecutor.execute {
            val saved = AgentSettingsStore(react).setCapsuleEnabled(enabled)
            if (saved) OutpostAccessibilityService.instance?.refreshCapsule()
            promise.resolve(saved)
        }
    }

    fun getCapsuleAppearance(promise: Promise) {
        packageExecutor.execute {
            try { promise.resolve(AgentSettingsStore(react).capsuleAppearance().encode()) }
            catch (error: Exception) { fail(promise, error) }
        }
    }

    fun setCapsuleAppearance(config: String, promise: Promise) {
        packageExecutor.execute {
            try {
                val parsed = com.dshpocket.agent.core.FloatingCapsuleAppearance.decodeStrict(config)
                val saved = AgentSettingsStore(react).saveCapsuleAppearance(parsed)
                check(saved) { "悬浮胶囊外观设置保存失败" }
                OutpostAccessibilityService.instance?.refreshCapsule()
                promise.resolve(parsed.encode())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun takeRureaOverlayAction(room: Int, textRoom: Int, promise: Promise) {
        packageExecutor.execute {
            try { promise.resolve(RureaOverlayInbox.take(react, room, textRoom)?.toString()) }
            catch (error: Exception) { fail(promise, error) }
        }
    }

    fun openWifiSettings(promise: Promise) {
        try {
            val candidates = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                add(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                add(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                add(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            var launched = false
            for (intent in candidates) {
                if (runCatching { react.startActivity(intent); true }.getOrDefault(false)) {
                    launched = true
                    break
                }
            }
            promise.resolve(JSONObject().put("opened", launched).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun openWirelessDebuggingSettings(promise: Promise) {
        val activity = react.currentActivity
        if (activity == null) {
            promise.resolve(JSONObject().put("opened", false).put("guideShown", false).toString())
            return
        }
        activity.runOnUiThread {
            try {
                val entry = BackgroundPairingSettings.open(activity)
                promise.resolve(JSONObject()
                    .put("opened", entry == BackgroundPairingSettings.Entry.SETTINGS_OPENED)
                    .put("guideShown", entry == BackgroundPairingSettings.Entry.GUIDE_SHOWN)
                    .toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    /** 「受限制的设置」只能在应用信息页里放开。 */
    fun openAppInfoSettings(promise: Promise) {
        try {
            releaseIdleDisplayForSystemAuth(react)
            react.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${react.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            promise.resolve(true)
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun openAccessibilitySettings(promise: Promise) {
        try {
            releaseIdleDisplayForSystemAuth(react)
            val component = ComponentName(
                react.packageName,
                OutpostAccessibilityService::class.java.name,
            ).flattenToString()
            val targeted = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(":settings:fragment_args_key", component)
                .putExtra(
                    ":settings:show_fragment_args",
                    Bundle().apply { putString(":settings:fragment_args_key", component) },
                )
            val launched = runCatching {
                react.startActivity(targeted)
                true
            }.getOrDefault(false)
            if (!launched) {
                react.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            promise.resolve(true)
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun openOverlaySettings(promise: Promise) {
        try {
            releaseIdleDisplayForSystemAuth(react)
            react.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${react.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            promise.resolve(true)
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setOverlayTheme(mode: String, brand: String, promise: Promise) {
        try {
            require(brand in setOf("rurea", "hotaru"))
            react.getSharedPreferences("outpost-brand", android.content.Context.MODE_PRIVATE)
                .edit().putString("selectedBrand", brand).apply()
            AgentOverlayController.saveThemeMode(react, mode)
            OutpostAccessibilityService.instance?.refreshCapsule()
            promise.resolve(true)
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun syncDisplayName(name: String, promise: Promise) {
        try {
            val trimmed = name.trim()
            require(trimmed.codePointCount(0, trimmed.length) in 1..24 && trimmed.none { it.isISOControl() }) { "显示名无效" }
            AgentService.setDisplayName(react, trimmed)
            promise.resolve(true)
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun openNotificationSettings(promise: Promise) {
        try {
            val opened = if (Build.VERSION.SDK_INT >= 26) {
                runCatching {
                    react.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, react.packageName)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                    true
                }.getOrDefault(false)
            } else {
                false
            }
            if (!opened) {
                react.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${react.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            promise.resolve(true)
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun openBatteryOptimizationSettings(promise: Promise) {
        try {
            var opened = false
            if (Build.VERSION.SDK_INT >= 23) {
                val ignoring = react.getSystemService(PowerManager::class.java)
                    ?.isIgnoringBatteryOptimizations(react.packageName) == true
                if (!ignoring) {
                    opened = runCatching {
                        react.startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${react.packageName}"),
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                        true
                    }.getOrDefault(false)
                }
                // Already on the whitelist, which vivo does not go by: there this action leads to the page that counts.
                if (!opened) {
                    opened = runCatching {
                        react.startActivity(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                        true
                    }.getOrDefault(false)
                }
            }
            if (!opened) {
                react.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${react.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            promise.resolve(true)
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun getAppAccess(promise: Promise) {
        packageExecutor.execute {
            try {
                val settings = AgentSettingsStore(react)
                val blocked = settings.blockedPackages()
                val rows = react.packageManager.getInstalledApplications(0).filter {
                    it.packageName != react.packageName && it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM == 0
                }.map { app -> org.json.JSONObject()
                    .put("packageName", app.packageName).put("name", react.packageManager.getApplicationLabel(app).toString())
                    .put("blocked", app.packageName in blocked)
                    .put("recommended", com.dshpocket.agent.core.AppAccessPolicy.isRecommendedBlocked(app.packageName)) }
                promise.resolve(org.json.JSONObject().put("apps", org.json.JSONArray(rows))
                    .put("repairEnabled", settings.accessibilityRepairEnabled())
                    .put("floatingCapsule", settings.capsuleEnabled())
                    .put("capsuleAppearance", JSONObject(settings.capsuleAppearance().encode()))
                    .put("autoMute", settings.backgroundAutoMuteEnabled()).toString())
            } catch (error: Exception) { promise.reject("APP_ACCESS", error) }
        }
    }

    fun setAppAccess(packageName: String, blocked: Boolean, promise: Promise) {
        promise.resolve(AgentSettingsStore(react).setPackageBlocked(packageName, blocked))
    }

    fun setWeChatFileTransferAllowed(allowed: Boolean, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentSettingsStore(react).setWeChatFileTransferAllowed(allowed))
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    // ── R27.9.8 本机系统助手 MCP ────────────────────────────────
    fun getSystemAssistantStatus(promise: Promise) = packageExecutor.execute {
        try { promise.resolve(SystemAssistantBridge.status(react).toString()) }
        catch (error: Exception) { fail(promise, error) }
    }

    fun setSystemAssistantEnabled(enabled: Boolean, promise: Promise) = packageExecutor.execute {
        try { promise.resolve(AgentSettingsStore(react).setSystemAssistantEnabled(enabled)) }
        catch (error: Exception) { fail(promise, error) }
    }

    fun setSystemAssistantForegroundFallback(enabled: Boolean, promise: Promise) = packageExecutor.execute {
        try { promise.resolve(AgentSettingsStore(react).setSystemAssistantForegroundFallback(enabled)) }
        catch (error: Exception) { fail(promise, error) }
    }

    fun setSystemAssistantCustomPackage(packageName: String, promise: Promise) = packageExecutor.execute {
        try { promise.resolve(AgentSettingsStore(react).setSystemAssistantCustomPackage(packageName)) }
        catch (error: Exception) { fail(promise, error) }
    }

    fun clearSystemAssistantLog(promise: Promise) = packageExecutor.execute {
        try { promise.resolve(SystemAssistantBridge.clearLog(react)) }
        catch (error: Exception) { fail(promise, error) }
    }
}
