from typing import Annotated

from jakarta.inject import Inject
from micronaut.context.annotation import Property
from micronaut.http.server.netty import NettyEmbeddedServerFactory
from micronaut.http.server.netty.configuration import NettyHttpServerConfiguration
from micronaut.runtime.server import EmbeddedServer
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test

from .LoopbackCheck import LoopbackCheck


@MicronautTest
@Property(name="micronaut.server.host", value="127.0.0.1")
class LoopbackCheckTest:
    check: Annotated[LoopbackCheck, Inject]
    server: Annotated[EmbeddedServer, Inject]
    server_factory: Annotated[NettyEmbeddedServerFactory, Inject]

    @Test
    def server_bound_to_loopback(self) -> None:
        assert self.check.is_loopback_only(self.server)

    @Test
    def server_bound_to_wildcard_address(self) -> None:
        configuration = NettyHttpServerConfiguration()
        configuration.setHost("0.0.0.0")
        configuration.setPort(-1)
        server = self.server_factory.build(configuration)
        server.start()
        try:
            assert not server.getBoundAddresses().isEmpty()
            assert not self.check.is_loopback_only(server)
        finally:
            server.stop()

    @Test
    def server_with_unknown_addresses(self) -> None:
        server = self.server_factory.build(NettyHttpServerConfiguration())  # not started
        assert server.getBoundAddresses().isEmpty()
        assert not self.check.is_loopback_only(server)
