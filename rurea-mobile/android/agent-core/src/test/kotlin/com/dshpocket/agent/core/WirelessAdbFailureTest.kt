package com.dshpocket.agent.core

import java.io.EOFException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessAdbFailureTest {
    @Test
    fun `a closed pairing dialog asks to open it again`() {
        // A port nobody listens on any more, exactly what is left once the system dialog closes.
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val refused = runCatching {
            Socket().use { it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2_000) }
        }.exceptionOrNull()!!
        for (error in listOf(refused, ConnectException("failed to connect to /127.0.0.1 (port $port)"), SocketTimeoutException())) {
            val shown = WirelessAdbFailure.pairing(error, port)
            assertTrue(shown, shown.contains("重新打开「使用配对码配对设备」") && shown.contains(port.toString()))
            assertFalse(shown, shown.contains("failed to connect"))
        }
    }

    @Test
    fun `a wrong code asks to compare the digits`() {
        for (error in listOf(EOFException(), SocketException("Connection reset"), IllegalStateException("AES-128-GCM open failed"))) {
            assertTrue(WirelessAdbFailure.pairing(error, 40000).contains("核对弹窗上当前的 6 位配对码"))
        }
    }

    @Test
    fun `our own Chinese messages stay as they are`() {
        val own = IllegalStateException("未收到内置后台守护进程的 Binder 回传")
        assertEquals(own.message, WirelessAdbFailure.pairing(own, 1))
        assertEquals(own.message, WirelessAdbFailure.connecting(own))
    }

    @Test
    fun `an unreachable port points at the wireless debugging switch`() {
        assertTrue(WirelessAdbFailure.connecting(ConnectException("ECONNREFUSED"))!!.contains("无线调试"))
        assertNull(WirelessAdbFailure.connecting(RuntimeException("something else")))
    }
}
