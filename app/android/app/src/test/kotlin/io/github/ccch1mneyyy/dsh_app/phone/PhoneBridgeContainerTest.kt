package io.github.ccch1mneyyy.dsh_app.phone

import android.net.LocalServerSocket
import java.nio.file.Files
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class PhoneBridgeContainerTest {
    private val server = McpServer(emptyList(), { _, _, _ -> error("unused") })
    private val bindFailure: (String) -> LocalServerSocket = { throw IOException("bind failed") }

    @Test fun containerPublishesOnlyThePrivateSocketAndCleansUpStalePaths() {
        val root = Files.createTempDirectory("phone-root").toFile()
        try {
            val file = PhoneGuest.socketFile(root)
            file.createNewFile()
            assertEquals(file, PhoneGuest.socketFile(root))
            assertFalse(file.exists())
            assertEquals(PhoneGuest.guestFile(root, PhoneGuest.SOCKET), file)
            assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(
                Files.getPosixFilePermissions(file.parentFile.toPath())))
            val ep = PhoneGuest.Endpoint(null, null, "test", unixOnly = true)
            val config = Json.parse(PhoneGuest.config(ep)) as Map<*, *>
            assertEquals(PhoneGuest.SOCKET, config["unixPath"])
            assertNull(config["abstract"])
            assertNull(config["tcpPort"])
            file.createNewFile()
            PhoneGuest.clearConfig(root)
            assertFalse(file.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun containerNeverFallsBackToTcpWhenThePrivateSocketIsUnavailable() {
        val root = Files.createTempFile("not-a-rootfs", ".tmp").toFile()
        val bridge = PhoneBridge(server, {})
        try {
            assertThrows(IOException::class.java) { bridge.start(withTcp = true, systemRoot = root) }
            assertFalse(bridge.listening)
            assertNull(bridge.addTcp())
        } finally {
            root.delete()
            bridge.stop()
        }
    }

    @Test fun compatibleLaunchCanStillOpenLoopbackIfUnixIsUnavailable() {
        val bridge = PhoneBridge(server, {}, bindLocal = bindFailure)
        try {
            val endpoint = bridge.start(withTcp = false, systemRoot = null)
            assertNull(endpoint.abstractName)
            assertNotNull(endpoint.tcpPort)
            assertEquals(endpoint.tcpPort, bridge.addTcp()?.tcpPort)
        } finally {
            bridge.stop()
        }
    }
}
