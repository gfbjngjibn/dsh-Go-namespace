package io.github.ccch1mneyyy.dsh_app.phone

import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket

/** The system container's bridge gateway (dshns's dsh-br0), where [PhoneBridge]'s TCP fallback also listens. */
internal object ContainerGateway {
    /** Binding it fails while the container is off. */
    const val HOST = "10.213.0.1"

    /** A peer in the system container's subnet (10.213.0.0/16). TCP cannot fake its source and still connect. */
    fun fromContainer(address: InetAddress?): Boolean {
        val bytes = (address as? Inet4Address)?.address ?: return false
        return bytes[0] == 10.toByte() && bytes[1] == 213.toByte()
    }

    /** A listener on the gateway, or null while the container (and so its bridge) is off. */
    fun bind(port: Int): ServerSocket? = try {
        ServerSocket(port, 8, InetAddress.getByName(HOST))
    } catch (_: Exception) {
        null
    }
}
