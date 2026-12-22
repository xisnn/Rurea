package com.dshpocket.agent.core

import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException

/** Says what to do next when talking to the phone's own wireless debugging fails; the system's text is raw English. */
object WirelessAdbFailure {
    private val chinese = Regex("[\\u4e00-\\u9fff]")

    /** Pairing with the six digits shown in the system dialog. */
    fun pairing(error: Throwable, port: Int): String = own(error) ?: when {
        unreachable(error) ->
            "连不上配对端口 $port。系统的配对弹窗关掉后，配对码和端口会一起失效；请重新打开「使用配对码配对设备」，保持弹窗开着再填"
        // A wrong code is not reported as such: the phone just hangs up, or its answer cannot be decrypted.
        error is IOException || error is IllegalStateException ->
            "配对没有通过，请核对弹窗上当前的 6 位配对码再试；重新打开弹窗后配对码会变"
        else -> "配对没有完成，请重新打开系统的配对弹窗再试"
    }

    /** Connecting once the pairing exists. Null when there is nothing better to say than [error] itself. */
    fun connecting(error: Throwable): String? = own(error) ?: if (unreachable(error)) {
        "连不上本机的无线调试端口，请确认系统「无线调试」已经打开"
    } else {
        null
    }

    private fun own(error: Throwable): String? = error.message?.takeIf(chinese::containsMatchIn)

    private fun unreachable(error: Throwable): Boolean = error !is EOFException &&
        (error is SocketTimeoutException || error is SocketException && !error.message.orEmpty().contains("reset", ignoreCase = true))
}
