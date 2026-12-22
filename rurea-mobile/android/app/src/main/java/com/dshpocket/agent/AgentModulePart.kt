package com.dshpocket.agent

import com.facebook.react.bridge.Promise
import org.json.JSONObject

/**
 * One topic of the calls the app makes into the phone. React Native only sees methods that are
 * declared in [AgentModule] itself, so each call is declared there and answered in a part.
 */
internal abstract class AgentModulePart(private val host: AgentModule) {
    protected val react get() = host.react
    protected val packageExecutor get() = host.packageExecutor
    protected val heartbeatExecutor get() = host.heartbeatExecutor
    protected val startExecutor get() = host.startExecutor
    protected val probeExecutor get() = host.probeExecutor

    protected fun supported() = host.supported()

    protected fun unsupported(): JSONObject = host.unsupported()

    protected fun fail(promise: Promise, error: Throwable) = host.fail(promise, error)
}
