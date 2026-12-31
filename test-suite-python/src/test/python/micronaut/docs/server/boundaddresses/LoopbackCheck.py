# tag::imports[]
from jakarta.inject import Singleton
from java.net import InetSocketAddress, SocketAddress
from micronaut.runtime.server import EmbeddedServer
# end::imports[]


# tag::class[]
@Singleton
class LoopbackCheck:

    def is_loopback_only(self, server: EmbeddedServer) -> bool:
        addresses = server.getBoundAddresses()
        return not addresses.isEmpty() and all(  # <1>
            self.is_loopback(address) for address in addresses
        )

    def is_loopback(self, address: SocketAddress) -> bool:
        return (
            isinstance(address, InetSocketAddress)  # <2>
            and address.getAddress() is not None
            and address.getAddress().isLoopbackAddress()  # <3>
        )
# end::class[]
