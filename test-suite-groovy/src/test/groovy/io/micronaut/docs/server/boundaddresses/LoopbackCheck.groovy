package io.micronaut.docs.server.boundaddresses

// tag::imports[]
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
// end::imports[]

// tag::class[]
@Singleton
class LoopbackCheck {

    boolean isLoopbackOnly(EmbeddedServer server) {
        Set<SocketAddress> addresses = server.boundAddresses
        return !addresses.isEmpty() && // <1>
            addresses.every { isLoopback(it) }
    }

    private static boolean isLoopback(SocketAddress address) {
        return address instanceof InetSocketAddress && // <2>
            address.address != null &&
            address.address.isLoopbackAddress() // <3>
    }
}
// end::class[]
