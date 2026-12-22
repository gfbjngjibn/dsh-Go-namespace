package io.github.ccch1mneyyy.dsh_app.phone

import android.net.LocalServerSocket
import android.net.LocalSocket
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class PhoneBridgeContainerTest {
    private val server = McpServer(emptyList(), { _, _, _ -> error("unused") })
    private val bindFailure: (String) -> LocalServerSocket = { throw IOException("bind failed") }

    @Test fun containerOffersOnlyUnixAtLaunchAndAfterTheReachabilityCheck() {
        var bound = ""
        val bridge = PhoneBridge(server, {}, bindLocal = { name ->
            bound = name
            object : LocalServerSocket(name) {
                override fun accept(): LocalSocket = throw IOException("test listener closed")
            }
        })
        try {
            val endpoint = bridge.start(withTcp = true, unixOnly = true)
            assertNotNull(endpoint.abstractName)
            assertEquals("${endpoint.abstractName}.app", bound)
            assertNull(endpoint.tcpPort)
            assertNull(bridge.addTcp())
        } finally {
            bridge.stop()
        }
    }

    @Test fun containerRequiresUnixEvenWithASavedTcpPreference() {
        val bridge = PhoneBridge(server, {}, bindLocal = bindFailure)
        try {
            assertThrows(IOException::class.java) { bridge.start(withTcp = true, unixOnly = true) }
            assertFalse(bridge.listening)
            assertNull(bridge.endpoint)
            assertNull(bridge.addTcp())
        } finally {
            bridge.stop()
        }
    }

    @Test fun compatibleLaunchCanStillOpenLoopbackIfUnixIsUnavailable() {
        val bridge = PhoneBridge(server, {}, bindLocal = bindFailure)
        try {
            val endpoint = bridge.start(withTcp = false, unixOnly = false)
            assertNull(endpoint.abstractName)
            assertNotNull(endpoint.tcpPort)
            assertEquals(endpoint.tcpPort, bridge.addTcp()?.tcpPort)
        } finally {
            bridge.stop()
        }
    }
}
