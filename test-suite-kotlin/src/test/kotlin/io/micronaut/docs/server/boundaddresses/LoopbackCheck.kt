package io.micronaut.docs.server.boundaddresses

// tag::imports[]
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import java.net.InetSocketAddress
import java.net.SocketAddress
// end::imports[]

// tag::class[]
@Singleton
class LoopbackCheck {

    fun isLoopbackOnly(server: EmbeddedServer): Boolean {
        val addresses = server.boundAddresses
        return addresses.isNotEmpty() && // <1>
            addresses.all { isLoopback(it) }
    }

    private fun isLoopback(address: SocketAddress): Boolean =
        address is InetSocketAddress && // <2>
            address.address != null &&
            address.address.isLoopbackAddress // <3>
}
// end::class[]
