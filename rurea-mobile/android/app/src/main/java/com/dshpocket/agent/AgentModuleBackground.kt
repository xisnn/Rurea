package com.dshpocket.agent

import android.content.Intent
import com.facebook.react.bridge.Promise
import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.agent.background.BackgroundModeStore
import com.dshpocket.agent.background.MainScreenSpillMonitor
import com.dshpocket.agent.core.AssistedVendorSetup
import com.dshpocket.agent.core.DisplayDialogGuard
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** The background screen: its state, pairing, input and the vendor setup. */
internal class AgentModuleBackground(host: AgentModule) : AgentModulePart(host) {
    /**
     * R17.2: before jumping to a sensitive system authorization entry, release
     * an idle virtual display so system dialogs land on the main screen; while
     * a task is running, block and tell the user to stop it first.
     */
    fun prepareSystemAuthorization(promise: Promise) {
        try {
            val running = AgentRuntime.get(react).anyActive()
            val controller = BackgroundDisplayController.get(react)
            val before = controller.activeDisplayId()
            val decision = DisplayDialogGuard.beforeSystemAuthorization(running, before > 0)
            val action = when (decision) {
                DisplayDialogGuard.AuthDecision.PROCEED -> "proceed"
                DisplayDialogGuard.AuthDecision.RELEASE_IDLE_DISPLAY -> {
                    controller.stop()
                    check(controller.activeDisplayId() <= 0) { DisplayDialogGuard.AUTH_BLOCK_HINT }
                    "released"
                }
                DisplayDialogGuard.AuthDecision.STOP_TASK_FIRST -> "blocked"
            }
            promise.resolve(
                JSONObject()
                    .put("action", action)
                    .put("displayIdBefore", before)
                    .put("displayIdAfter", controller.activeDisplayId())
                    .put("running", running)
                    .put(
                        "hint",
                        when (decision) {
                            DisplayDialogGuard.AuthDecision.RELEASE_IDLE_DISPLAY -> DisplayDialogGuard.AUTH_RELEASE_HINT
                            DisplayDialogGuard.AuthDecision.STOP_TASK_FIRST -> DisplayDialogGuard.AUTH_BLOCK_HINT
                            else -> ""
                        },
                    )
                    .toString(),
            )
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    /** R17 acceptance/UI: where a task lives right now (displayId 0 = main). */
    fun backgroundTaskInfo(taskId: Double, promise: Promise) {
        try {
            val controller = BackgroundDisplayController.get(react)
            val id = taskId.toInt()
            val background = controller.activeDisplayId()
            promise.resolve(
                JSONObject()
                    .put("taskId", id)
                    .put("displayId", controller.displayOfTask(id))
                    .put("packageName", controller.packageOfTask(id) ?: JSONObject.NULL)
                    .put("backgroundDisplayId", background)
                    .put("topBackgroundTaskId", if (background > 0) controller.topTaskId(background) else -1)
                    .toString(),
            )
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundSpillStatus(promise: Promise) {
        try {
            promise.resolve(MainScreenSpillMonitor.status().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundStatus(promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).status().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setBackgroundTcpKeepalive(enabled: Boolean, promise: Promise) {
        startExecutor.execute {
            try {
                val status = BackgroundDisplayController.get(react).setTcpKeepaliveEnabled(enabled)
                promise.resolve(status.toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun backgroundStart(promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).start().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundLaunch(packageName: String, promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).launch(packageName).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundRetry(promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).retryNow().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundStop(promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).stop().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundArm(promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).armAutoStart().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundOpenShizuku(promise: Promise) {
        try {
            val intent = react.packageManager
                .getLaunchIntentForPackage("moe.shizuku.privileged.api")
            if (intent == null) {
                promise.resolve(JSONObject().put("opened", false).put("installed", false).toString())
                return
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            react.startActivity(intent)
            promise.resolve(JSONObject().put("opened", true).put("installed", true).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundStartDiscovery(promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).startDiscovery().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundStopDiscovery(promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).stopDiscovery().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundStartPairingGuide(promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).startPairingGuide().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundStopPairingGuide(promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).stopPairingGuide().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundPairWireless(pairCode: String, port: Int, promise: Promise) {
        probeExecutor.execute {
            try {
                promise.resolve(
                    BackgroundDisplayController.get(react).pairWireless(pairCode, port).toString(),
                )
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun backgroundConnectBuiltin(port: Int, promise: Promise) {
        probeExecutor.execute {
            try {
                promise.resolve(
                    BackgroundDisplayController.get(react).connectBuiltin(port).toString(),
                )
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun vendorSetupState(promise: Promise) {
        probeExecutor.execute {
            try {
                promise.resolve(vendorSetupState(react).toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    private val vendorSetupRunning = AtomicBoolean(false)

    /** 用户点「自动打开」：可能要等他处理系统确认框，所以用独立线程，不占用探测线程。 */
    fun runVendorSetup(promise: Promise) {
        val service = OutpostAccessibilityService.instance
        if (service == null || !vendorSetupRunning.compareAndSet(false, true)) {
            promise.resolve(AssistedVendorSetup.outcomeCode(AssistedVendorSetup.AssistedOutcome.NeedsManual))
            return
        }
        thread(name = "dsh-vendor-setup", isDaemon = true) {
            try {
                releaseIdleDisplayForSystemAuth(react)
                val controller = BackgroundDisplayController.get(react)
                val outcome = runAssistedVendorSetup(
                    service,
                    AccessibilityOverlayUi(service),
                    pairingNeeded = !controller.status().optBoolean("builtinPaired"),
                ) {
                    controller.startPairingGuide()
                    true
                }
                promise.resolve(AssistedVendorSetup.outcomeCode(outcome))
            } catch (error: Exception) {
                fail(promise, error)
            } finally {
                vendorSetupRunning.set(false)
            }
        }
    }

    fun backgroundFrame(promise: Promise) {
        try {
            promise.resolve(BackgroundDisplayController.get(react).frameBase64())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun backgroundForegroundApp(promise: Promise) {
        probeExecutor.execute {
            try {
                promise.resolve(BackgroundDisplayController.get(react).foregroundAppInfo().toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun backgroundAudioState(promise: Promise) {
        probeExecutor.execute {
            try {
                promise.resolve(BackgroundDisplayController.get(react).audioControlState().toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun backgroundSetAudioMuted(muted: Boolean, promise: Promise) {
        probeExecutor.execute {
            try {
                promise.resolve(BackgroundDisplayController.get(react).setAudioMuted(muted).toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun backgroundInjectTap(normalizedX: Double, normalizedY: Double, displayId: Int, promise: Promise) {
        probeExecutor.execute {
            try {
                promise.resolve(
                    BackgroundDisplayController.get(react).injectDirectTap(normalizedX, normalizedY, displayId).toString(),
                )
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun backgroundInjectSwipe(
        fromX: Double,
        fromY: Double,
        toX: Double,
        toY: Double,
        durationMs: Int,
        displayId: Int,
        promise: Promise,
    ) {
        probeExecutor.execute {
            try {
                promise.resolve(
                    BackgroundDisplayController.get(react)
                        .injectDirectSwipe(fromX, fromY, toX, toY, durationMs, displayId)
                        .toString(),
                )
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun backgroundInjectKey(key: String, displayId: Int, promise: Promise) {
        probeExecutor.execute {
            try {
                promise.resolve(BackgroundDisplayController.get(react).injectDirectKey(key, displayId).toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun getBackgroundAutoStart(promise: Promise) {
        try {
            promise.resolve(JSONObject().put("enabled", BackgroundModeStore(react).enabled()).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setBackgroundAutoStart(enabled: Boolean, promise: Promise) {
        try {
            BackgroundModeStore(react).setEnabled(enabled)
            if (!enabled) {
                // Stop waiting for a grant when the user turns auto-start off;
                // an already running display is intentionally left alone.
                BackgroundDisplayController.get(react).disarmAutoStart()
            }
            promise.resolve(JSONObject().put("enabled", enabled).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setAccessibilityRepair(enabled: Boolean, promise: Promise) {
        packageExecutor.execute {
            val saved = com.dshpocket.agent.background.BackgroundDisplayBinderProvider.setAccessibilityRepairEnabled(react, enabled)
            if (saved && enabled) BackgroundDisplayController.get(react).requestAccessibilityRepair()
            promise.resolve(saved)
        }
    }

    fun setBackgroundAutoMute(enabled: Boolean, promise: Promise) {
        val saved = AgentSettingsStore(react).setBackgroundAutoMuteEnabled(enabled)
        if (saved && !enabled) BackgroundAudioController.restoreAll(react)
        promise.resolve(saved)
    }
}
